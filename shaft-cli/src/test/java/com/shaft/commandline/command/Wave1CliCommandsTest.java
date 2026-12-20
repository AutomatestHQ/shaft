package com.shaft.commandline.command;

import com.shaft.commandline.mcp.CallToolResult;
import com.shaft.commandline.mcp.Content;
import com.shaft.commandline.mcp.InitializeResult;
import com.shaft.commandline.mcp.McpClient;
import com.shaft.commandline.mcp.Tool;
import com.shaft.commandline.runtime.McpConnector;
import com.shaft.commandline.runtime.ToolInvoker;
import com.shaft.commandline.runtime.ToolOptions;
import com.shaft.commandline.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Wave1CliCommandsTest {

    private record CallRecord(String toolName, ObjectNode arguments, boolean requiresSession) {
    }

    private static final class RecordingConnector implements McpConnector {
        final List<CallRecord> calls = new ArrayList<>();

        @Override
        public McpClient connect(boolean requiresSession, boolean stdioOk) {
            return new McpClient() {
                @Override
                public InitializeResult initialize() {
                    return new InitializeResult("shaft-mcp", "test", "2025-03-26");
                }

                @Override
                public List<Tool> listTools() {
                    return List.of();
                }

                @Override
                public CallToolResult callTool(String name, ObjectNode args) {
                    calls.add(new CallRecord(name, args.deepCopy(), requiresSession));
                    return new CallToolResult(List.of(new Content("text", "ok:" + name)), false);
                }

                @Override
                public JsonNode listToolsRaw() {
                    return Json.newObject();
                }

                @Override
                public JsonNode callToolRaw(String name, ObjectNode args) {
                    calls.add(new CallRecord(name, args.deepCopy(), requiresSession));
                    return Json.newObject().put("isError", false);
                }

                @Override
                public void close() {
                }
            };
        }

        CallRecord single() {
            assertEquals(1, calls.size(), "Expected exactly one MCP call, got: " + calls);
            return calls.getFirst();
        }
    }

    private record ExecResult(int exitCode, String out, String err) {
    }

    private static ExecResult execute(Callable<Integer> command, String... args) {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int exit = new CommandLine(command)
                .setOut(new PrintWriter(out, true))
                .setErr(new PrintWriter(err, true))
                .execute(args);
        return new ExecResult(exit, out.toString(), err.toString());
    }

    @Test
    void desktopFocusAndExistingOcrMatchActionsDispatchCorrectly() {
        RecordingConnector rec = new RecordingConnector();
        ExecResult focusRes = execute(new DesktopCommand(rec),
                "focus", "applicationName=Calc", "windowTitleRegex=.*Calculator.*", "pid=4321", "sessionId=d1");
        assertEquals(0, focusRes.exitCode(), focusRes.err());
        CallRecord focus = rec.single();
        assertEquals("desktop_window_focus", focus.toolName());
        assertTrue(focus.requiresSession());
        assertEquals("Calc", focus.arguments().path("applicationName").asText());
        assertEquals(".*Calculator.*", focus.arguments().path("windowTitleRegex").asText());
        assertEquals(4321, focus.arguments().path("pid").asInt());
        assertEquals("d1", focus.arguments().path("sessionId").asText());

        RecordingConnector ocrRec = new RecordingConnector();
        ExecResult ocrRes = execute(new DesktopCommand(ocrRec), "ocr", "region=0,0,100,100");
        assertEquals(0, ocrRes.exitCode(), ocrRes.err());
        assertEquals("desktop_ocr_read", ocrRec.single().toolName());
        assertFalse(ocrRec.single().requiresSession());

        RecordingConnector matchRec = new RecordingConnector();
        ExecResult matchRes = execute(new DesktopCommand(matchRec), "match", "templatePath=btn.png");
        assertEquals(0, matchRes.exitCode(), matchRes.err());
        assertEquals("desktop_visual_click", matchRec.single().toolName());
        assertTrue(matchRec.single().requiresSession());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "click", "double_click", "right_click", "hover", "drag_and_drop",
            "type", "type_append", "type_secure", "wait_vanish", "find_all"
    })
    void desktopVisualSupportsAllTenActionsAndParameters(String visualAction) {
        RecordingConnector rec = new RecordingConnector();
        String argsJson = """
                {
                  "action": "%s",
                  "templatePath": "btn.png",
                  "templateBase64": "YWJj",
                  "ocrText": "Submit",
                  "similarityThreshold": 0.9,
                  "monitorId": 1,
                  "region": "1,2,30,40",
                  "textToType": "hello",
                  "secureText": "secret-val",
                  "targetTemplatePath": "drop.png",
                  "sessionId": "desk-1"
                }
                """.formatted(visualAction);
        ExecResult res = execute(new DesktopCommand(rec), "visual", "--args", argsJson);
        assertEquals(0, res.exitCode(), res.err());
        CallRecord call = rec.single();
        assertEquals("desktop_visual_action", call.toolName());
        assertTrue(call.requiresSession());
        assertEquals(visualAction, call.arguments().path("action").asText());
        assertEquals("btn.png", call.arguments().path("templatePath").asText());
        assertEquals("YWJj", call.arguments().path("templateBase64").asText());
        assertEquals("Submit", call.arguments().path("ocrText").asText());
        assertEquals(0.9, call.arguments().path("similarityThreshold").asDouble());
        assertEquals(1, call.arguments().path("monitorId").asInt());
        assertEquals("1,2,30,40", call.arguments().path("region").asText());
        assertEquals("hello", call.arguments().path("textToType").asText());
        assertEquals("secret-val", call.arguments().path("secureText").asText());
        assertEquals("drop.png", call.arguments().path("targetTemplatePath").asText());
        assertEquals("desk-1", call.arguments().path("sessionId").asText());
    }

    @Test
    void desktopVisualRejectsMissingUnknownAndMalformedArgs() {
        RecordingConnector rec = new RecordingConnector();
        ExecResult missing = execute(new DesktopCommand(rec), "visual", "templatePath=btn.png");
        assertEquals(2, missing.exitCode());
        assertTrue(missing.err().contains("Valid visual actions:"), missing.err());

        ExecResult badAction = execute(new DesktopCommand(rec), "visual", "action=swipe");
        assertEquals(2, badAction.exitCode());
        assertTrue(badAction.err().contains("swipe"), badAction.err());

        ExecResult badJson = execute(new DesktopCommand(rec), "visual", "--args", "{broken");
        assertEquals(2, badJson.exitCode());
        assertTrue(rec.calls.isEmpty());
    }

    @Test
    void browserInitMapsAllLiveAttachFlagsAndMergesExistingArgs() {
        RecordingConnector autoRec = new RecordingConnector();
        ExecResult autoRes = execute(new BrowserCommand(autoRec),
                "init", "--args", "{\"targetBrowser\":\"CHROME\",\"liveAttachOptions\":{\"userDataDir\":\"/base\"}}",
                "--attach-auto");
        assertEquals(0, autoRes.exitCode(), autoRes.err());
        CallRecord autoCall = autoRec.single();
        assertEquals("driver_initialize", autoCall.toolName());
        assertTrue(autoCall.requiresSession());
        assertEquals("CHROME", autoCall.arguments().path("targetBrowser").asText());
        JsonNode autoOpts = autoCall.arguments().path("liveAttachOptions");
        assertEquals("LIVE_CHROME_AUTO_CONNECT", autoOpts.path("attachMode").asText());
        assertEquals("/base", autoOpts.path("userDataDir").asText());

        RecordingConnector cdpRec = new RecordingConnector();
        ExecResult cdpRes = execute(new BrowserCommand(cdpRec),
                "init",
                "--cdp-url", "ws://127.0.0.1:9222/devtools/browser/abc",
                "--user-data-dir", "/tmp/chrome-ud",
                "--allow-non-loopback-cdp",
                "--attach-consent-timeout-ms", "25000");
        assertEquals(0, cdpRes.exitCode(), cdpRes.err());
        JsonNode cdpOpts = cdpRec.single().arguments().path("liveAttachOptions");
        assertEquals("LIVE_CDP_ENDPOINT", cdpOpts.path("attachMode").asText());
        assertEquals("ws://127.0.0.1:9222/devtools/browser/abc", cdpOpts.path("cdpEndpoint").asText());
        assertEquals("/tmp/chrome-ud", cdpOpts.path("userDataDir").asText());
        assertTrue(cdpOpts.path("allowNonLoopbackCdp").asBoolean());
        assertEquals(25000, cdpOpts.path("attachConsentTimeoutMs").asInt());

        RecordingConnector profileRec = new RecordingConnector();
        ExecResult profileRes = execute(new BrowserCommand(profileRec),
                "init", "--profile", "work-profile", "--user-data-dir", "/tmp/work");
        assertEquals(0, profileRes.exitCode(), profileRes.err());
        JsonNode profileOpts = profileRec.single().arguments().path("liveAttachOptions");
        assertEquals("PERSISTENT_PROFILE", profileOpts.path("attachMode").asText());
        assertEquals("work-profile", profileOpts.path("profileName").asText());
        assertEquals("/tmp/work", profileOpts.path("userDataDir").asText());

        RecordingConnector plainRec = new RecordingConnector();
        ExecResult plainRes = execute(new BrowserCommand(plainRec), "init");
        assertEquals(0, plainRes.exitCode(), plainRes.err());
        assertFalse(plainRec.single().arguments().has("liveAttachOptions"));
    }

    @Test
    void browserInitRejectsMutuallyExclusiveAndInvalidAttachFlags() {
        RecordingConnector rec = new RecordingConnector();
        for (String[] combo : List.of(
                new String[]{"init", "--attach-auto", "--cdp-url", "ws://127.0.0.1:9222/devtools/browser/1"},
                new String[]{"init", "--attach-auto", "--profile", "p1"},
                new String[]{"init", "--cdp-url", "ws://127.0.0.1:9222/devtools/browser/1", "--profile", "p1"},
                new String[]{"init", "--attach-auto", "--cdp-url", "ws://127.0.0.1:9222/devtools/browser/1", "--profile", "p1"})) {
            ExecResult res = execute(new BrowserCommand(rec), combo);
            assertEquals(2, res.exitCode(), res.err());
            assertTrue(res.err().contains("mutually exclusive"), res.err());
        }

        assertEquals(2, execute(new BrowserCommand(rec), "navigate", "--attach-auto").exitCode());
        assertEquals(2, execute(new BrowserCommand(rec), "init", "--cdp-url", "   ").exitCode());
        assertEquals(2, execute(new BrowserCommand(rec), "init", "--profile", "").exitCode());
        assertEquals(2, execute(new BrowserCommand(rec), "init", "--user-data-dir", " ").exitCode());
        assertEquals(2, execute(new BrowserCommand(rec), "init", "--attach-consent-timeout-ms", "0").exitCode());
        assertEquals(2, execute(new BrowserCommand(rec), "init", "--args", "{\"liveAttachOptions\":\"bad\"}", "--attach-auto").exitCode());
        assertEquals(2, execute(new BrowserCommand(rec), "init", "--args", "{bad", "--attach-auto").exitCode());
        assertTrue(rec.calls.isEmpty());
    }

    @Test
    void terminalSshActionsDispatchExactNamesParamsAndRejectRawPasswords() {
        RecordingConnector connectRec = new RecordingConnector();
        ExecResult connectRes = execute(new TerminalCommand(connectRec),
                "ssh-connect",
                "host=10.0.0.5", "port=2222", "username=tester",
                "privateKeyPath=keys/id_ed25519", "--password-env-var", "SSH_PASS",
                "alias=ci-box", "strictHostKeyChecking=true");
        assertEquals(0, connectRes.exitCode(), connectRes.err());
        CallRecord connect = connectRec.single();
        assertEquals("ssh_connect", connect.toolName());
        assertTrue(connect.requiresSession());
        assertEquals("10.0.0.5", connect.arguments().path("host").asText());
        assertEquals(2222, connect.arguments().path("port").asInt());
        assertEquals("tester", connect.arguments().path("username").asText());
        assertEquals("keys/id_ed25519", connect.arguments().path("privateKeyPath").asText());
        assertEquals("SSH_PASS", connect.arguments().path("passwordEnvVar").asText());
        assertEquals("ci-box", connect.arguments().path("alias").asText());
        assertTrue(connect.arguments().path("strictHostKeyChecking").asBoolean());

        RecordingConnector execRec = new RecordingConnector();
        assertEquals(0, execute(new TerminalCommand(execRec),
                "ssh-exec", "sshSessionId=ci-box", "command=uname -a", "timeoutSeconds=15").exitCode());
        assertEquals("ssh_exec", execRec.single().toolName());
        assertTrue(execRec.single().requiresSession());
        assertEquals("ci-box", execRec.single().arguments().path("sshSessionId").asText());
        assertEquals("uname -a", execRec.single().arguments().path("command").asText());
        assertEquals(15, execRec.single().arguments().path("timeoutSeconds").asInt());

        RecordingConnector sftpRec = new RecordingConnector();
        assertEquals(0, execute(new TerminalCommand(sftpRec),
                "sftp-transfer", "sshSessionId=ci-box", "direction=upload",
                "localPath=a.txt", "remotePath=/tmp/a.txt").exitCode());
        assertEquals("sftp_transfer", sftpRec.single().toolName());
        assertTrue(sftpRec.single().requiresSession());
        assertEquals("upload", sftpRec.single().arguments().path("direction").asText());
        assertEquals("a.txt", sftpRec.single().arguments().path("localPath").asText());
        assertEquals("/tmp/a.txt", sftpRec.single().arguments().path("remotePath").asText());

        RecordingConnector fwdRec = new RecordingConnector();
        assertEquals(0, execute(new TerminalCommand(fwdRec),
                "ssh-port-forward", "sshSessionId=ci-box", "direction=local",
                "localPort=8080", "remoteHost=127.0.0.1", "remotePort=80").exitCode());
        assertEquals("ssh_port_forward", fwdRec.single().toolName());
        assertTrue(fwdRec.single().requiresSession());
        assertEquals(8080, fwdRec.single().arguments().path("localPort").asInt());
        assertEquals("127.0.0.1", fwdRec.single().arguments().path("remoteHost").asText());
        assertEquals(80, fwdRec.single().arguments().path("remotePort").asInt());

        RecordingConnector discRec = new RecordingConnector();
        assertEquals(0, execute(new TerminalCommand(discRec), "ssh-disconnect", "sshSessionId=ci-box").exitCode());
        assertEquals("ssh_disconnect", discRec.single().toolName());
        assertTrue(discRec.single().requiresSession());
        assertEquals("ci-box", discRec.single().arguments().path("sshSessionId").asText());

        // Reject raw --password flag, raw password= key/value, raw password in --args, blank/misplaced --password-env-var.
        RecordingConnector deniedRec = new RecordingConnector();
        assertEquals(2, execute(new TerminalCommand(deniedRec), "ssh-connect", "--password", "hunter2").exitCode());
        ExecResult rawKv = execute(new TerminalCommand(deniedRec), "ssh-connect", "host=h", "password=hunter2");
        assertEquals(2, rawKv.exitCode());
        assertFalse(rawKv.err().contains("hunter2"), rawKv.err());
        ExecResult rawJson = execute(new TerminalCommand(deniedRec), "ssh-connect", "--args", "{\"password\":\"hunter2\"}");
        assertEquals(2, rawJson.exitCode());
        assertFalse(rawJson.err().contains("hunter2"), rawJson.err());
        assertEquals(2, execute(new TerminalCommand(deniedRec), "ssh-connect", "--password-env-var", " ").exitCode());
        assertEquals(2, execute(new TerminalCommand(deniedRec), "ssh-exec", "--password-env-var", "SSH_PASS").exitCode());
        assertEquals(2, execute(new TerminalCommand(deniedRec), "ssh-connect", "--args", "{bad").exitCode());
        ExecResult conflictingKv = execute(new TerminalCommand(deniedRec),
                "ssh-connect", "--password-env-var", "SSH_PASS_A", "passwordEnvVar=SSH_PASS_B");
        assertEquals(2, conflictingKv.exitCode());
        assertTrue(conflictingKv.err().contains("Conflicting"), conflictingKv.err());
        ExecResult conflictingJson = execute(new TerminalCommand(deniedRec),
                "ssh-connect", "--password-env-var", "SSH_PASS_A", "--args", "{\"passwordEnvVar\":\"SSH_PASS_B\"}");
        assertEquals(2, conflictingJson.exitCode());
        assertTrue(conflictingJson.err().contains("Conflicting"), conflictingJson.err());
        assertTrue(deniedRec.calls.isEmpty());

        RecordingConnector matchingRec = new RecordingConnector();
        ExecResult matchingRes = execute(new TerminalCommand(matchingRec),
                "ssh-connect", "--password-env-var", "SSH_PASS", "passwordEnvVar=SSH_PASS");
        assertEquals(0, matchingRes.exitCode(), matchingRes.err());
        assertEquals("SSH_PASS", matchingRec.single().arguments().path("passwordEnvVar").asText());
    }

    @Test
    void toolInvokerMapsIllegalArgumentExceptionFromStatelessEngineToExitTwo() {
        ToolOptions opts = new ToolOptions();
        opts.stateless = true;
        StringWriter err = new StringWriter();
        int exit = ToolInvoker.invoke(
                (r, s) -> {
                    throw new AssertionError("Should run in-process");
                },
                "api_assert_schema",
                opts,
                List.of("schemaJson={}"),
                false,
                new PrintWriter(new StringWriter(), true),
                new PrintWriter(err, true));
        assertEquals(2, exit);
        assertTrue(err.toString().contains("payloadJson or payloadPath must be provided."), err.toString());
    }
}
