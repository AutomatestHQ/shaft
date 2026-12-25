package com.shaft.commandline.command;

import com.shaft.commandline.ShaftCli;
import com.shaft.commandline.runtime.BriefJsonEnvelope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BriefJsonAndTriageReviewTest {

    @Test
    void briefJsonEnvelopeStaysUnderBudgetAndTriageReviewGeneratesOfflineHtml(@TempDir Path temp) throws Exception {
        Path runDir = Files.createDirectories(temp.resolve("run-brief"));
        Path summary = runDir.resolve("execution-summary.json");
        Files.writeString(summary, """
                {
                  "summary": {"total": 1, "passed": 1, "failed": 0, "skipped": 0, "healedCount": 0},
                  "cases": [{"status": "PASSED", "methodName": "smoke", "timestamp": "00:00.500"}]
                }
                """, StandardCharsets.UTF_8);

        String id = BriefJsonEnvelope.outputIdentity(summary);
        assertTrue(id.contains(":"), id);
        String green = BriefJsonEnvelope.okOrFailed(true, "PASS total=1", id, List.of(), List.of());
        assertTrue(green.getBytes(StandardCharsets.UTF_8).length <= BriefJsonEnvelope.MAX_GREEN_BRIEF_BYTES);

        String err = BriefJsonEnvelope.errorEnvelope("validation", "E1", "bad", "line1\nline2", "shaft-cli triage", false);
        assertFalse(err.contains("\n"));
        assertTrue(err.contains("\"retryable\":false"));

        // triage --json-brief on passing run
        StringWriter out = new StringWriter();
        StringWriter errOut = new StringWriter();
        int code = new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(out))
                .setErr(new PrintWriter(errOut))
                .execute("triage", "--dir", runDir.toString(), "--json-brief");
        assertEquals(0, code);
        assertTrue(out.toString().trim().getBytes(StandardCharsets.UTF_8).length <= BriefJsonEnvelope.MAX_GREEN_BRIEF_BYTES);
        assertTrue(out.toString().contains("\"status\":\"ok\""));

        // triage --json-brief validation failure emits structured envelope with no stack trace
        StringWriter invalidOut = new StringWriter();
        int badCode = new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(invalidOut))
                .setErr(new PrintWriter(new StringWriter()))
                .execute("triage", "--max-clusters", "0", "--json-brief");
        assertEquals(2, badCode);
        assertTrue(invalidOut.toString().contains("\"tryCommand\":\"shaft-cli triage --max-clusters 10\""));

        // triage review --run <dir> --json-brief
        StringWriter revOut = new StringWriter();
        int revCode = new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(revOut))
                .setErr(new PrintWriter(new StringWriter()))
                .execute("triage", "review", "--run", runDir.toString(), "--overwrite", "--json-brief");
        assertEquals(0, revCode);
        assertTrue(revOut.toString().contains("\"status\":\"ok\""));
        assertTrue(Files.isRegularFile(runDir.resolve("run-brief-evidence-review.html")));

        // triage review missing dir fails with structured envelope
        StringWriter missOut = new StringWriter();
        int missCode = new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(missOut))
                .setErr(new PrintWriter(new StringWriter()))
                .execute("triage", "review", "--run", temp.resolve("absent").toString(), "--json-brief");
        assertEquals(1, missCode);
        assertTrue(missOut.toString().contains("REVIEW_GENERATION_FAILED"));

        // Plain human output for triage review (success & error)
        StringWriter plainOut = new StringWriter();
        assertEquals(0, new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(plainOut))
                .setErr(new PrintWriter(new StringWriter()))
                .execute("triage", "review", "--run", runDir.toString(), "--overwrite"));
        assertTrue(plainOut.toString().contains("evidence-review.html"));
        assertEquals(1, new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(new StringWriter()))
                .setErr(new PrintWriter(new StringWriter()))
                .execute("triage", "review", "--run", temp.resolve("absent").toString()));

        // BriefJsonEnvelope edge cases (long summary, null path, directory path)
        assertEquals("", BriefJsonEnvelope.outputIdentity(null));
        assertEquals("", BriefJsonEnvelope.outputIdentity(runDir));
        String longSummary = BriefJsonEnvelope.okOrFailed(false, "x".repeat(250), null, List.of("c1"), List.of("u1"));
        assertTrue(longSummary.contains("..."));
        assertTrue(BriefJsonEnvelope.errorEnvelope("policy", "P1", "denied", null, "shaft-cli tools", true).contains("\"retryable\":true"));

        // ToolInvoker --json-brief over mock McpConnector (success, error, invalid args)
        com.shaft.commandline.runtime.ToolOptions briefOpts = new com.shaft.commandline.runtime.ToolOptions();
        briefOpts.jsonBrief = true;
        StringWriter invOk = new StringWriter();
        com.shaft.commandline.runtime.McpConnector okConn = (req, stdio) -> stubClient("done", false);
        assertEquals(0, com.shaft.commandline.runtime.ToolInvoker.invoke(
                okConn, "browser_navigate", briefOpts, List.of("url=https://example.com"), false,
                new PrintWriter(invOk), new PrintWriter(new StringWriter())));
        assertTrue(invOk.toString().contains("\"status\":\"ok\""));

        StringWriter invErr = new StringWriter();
        com.shaft.commandline.runtime.McpConnector failConn = (req, stdio) -> stubClient("boom", true);
        assertEquals(1, com.shaft.commandline.runtime.ToolInvoker.invoke(
                failConn, "browser_navigate", briefOpts, List.of(), false,
                new PrintWriter(invErr), new PrintWriter(new StringWriter())));
        assertTrue(invErr.toString().contains("TOOL_FAILED"));

        briefOpts.argsJson = "{not-valid-json";
        StringWriter invBadArgs = new StringWriter();
        assertEquals(2, com.shaft.commandline.runtime.ToolInvoker.invoke(
                okConn, "browser_navigate", briefOpts, List.of(), false,
                new PrintWriter(invBadArgs), new PrintWriter(new StringWriter())));
        assertTrue(invBadArgs.toString().contains("INVALID_ARGUMENTS"));

        // Additional ToolInvoker branches: raw JSON, text/refsOnly/compact truncation, api_request fail, buildArguments, stateless
        com.shaft.commandline.runtime.ToolOptions rawOpts = new com.shaft.commandline.runtime.ToolOptions();
        rawOpts.json = true;
        StringWriter rawOut = new StringWriter();
        assertEquals(0, com.shaft.commandline.runtime.ToolInvoker.invoke(
                okConn, "browser_navigate", rawOpts, List.of(), false,
                new PrintWriter(rawOut), new PrintWriter(new StringWriter())));

        com.shaft.commandline.runtime.ToolOptions refsOpts = new com.shaft.commandline.runtime.ToolOptions();
        refsOpts.refsOnly = true;
        StringWriter refsOut = new StringWriter();
        com.shaft.commandline.runtime.McpConnector refsConn = (req, stdio) -> stubClient("header\n@e1 button\nother", false);
        assertEquals(0, com.shaft.commandline.runtime.ToolInvoker.invoke(
                refsConn, "browser_aria_snapshot", refsOpts, List.of(), false,
                new PrintWriter(refsOut), new PrintWriter(new StringWriter())));
        assertEquals("@e1 button", refsOut.toString().trim());

        StringWriter noRefsOut = new StringWriter();
        assertEquals(0, com.shaft.commandline.runtime.ToolInvoker.invoke(
                okConn, "browser_aria_snapshot", refsOpts, List.of(), false,
                new PrintWriter(noRefsOut), new PrintWriter(new StringWriter())));
        assertEquals("done", noRefsOut.toString().trim());

        com.shaft.commandline.runtime.ToolOptions compactOpts = new com.shaft.commandline.runtime.ToolOptions();
        compactOpts.compact = true;
        StringWriter compactOut = new StringWriter();
        com.shaft.commandline.runtime.McpConnector bigConn = (req, stdio) -> stubClient("x".repeat(1800) + " token=abc", false);
        assertEquals(0, com.shaft.commandline.runtime.ToolInvoker.invoke(
                bigConn, "browser_navigate", compactOpts, List.of(), false,
                new PrintWriter(compactOut), new PrintWriter(new StringWriter())));
        assertTrue(compactOut.toString().contains("truncated"));

        // api_request payload failure detection
        com.shaft.commandline.runtime.ToolOptions apiOpts = new com.shaft.commandline.runtime.ToolOptions();
        com.shaft.commandline.runtime.McpConnector apiFailConn = (req, stdio) -> stubClient("{\"status\":\"FAIL\"}", false);
        assertEquals(1, com.shaft.commandline.runtime.ToolInvoker.invoke(
                apiFailConn, "api_request", apiOpts, List.of(), false,
                new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter())));
        com.shaft.commandline.runtime.McpConnector apiErrConn = (req, stdio) -> stubClient("{\"assertionError\":\"bad\"}", false);
        assertEquals(1, com.shaft.commandline.runtime.ToolInvoker.invoke(
                apiErrConn, "api_request", apiOpts, List.of(), false,
                new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter())));
        com.shaft.commandline.runtime.McpConnector apiBadJson = (req, stdio) -> stubClient("{broken", false);
        assertEquals(0, com.shaft.commandline.runtime.ToolInvoker.invoke(
                apiBadJson, "api_request", apiOpts, List.of(), false,
                new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter())));

        // buildArguments with sessionName, stateless, headed, headless
        com.shaft.commandline.runtime.ToolOptions argOpts = new com.shaft.commandline.runtime.ToolOptions();
        argOpts.sessionName = "sess-1";
        argOpts.stateless = true;
        argOpts.headed = true;
        tools.jackson.databind.node.ObjectNode built =
                com.shaft.commandline.runtime.ToolInvoker.buildArguments("browser_navigate", argOpts, List.of("url=https://a.test"));
        assertEquals("https://a.test", built.path("url").asText());
        argOpts.headed = false;
        argOpts.headless = Boolean.TRUE;
        com.shaft.commandline.runtime.ToolInvoker.buildArguments("browser_open", argOpts, List.of());

        // Non-JSON invalid arguments throws rather than emitting brief envelope
        com.shaft.commandline.runtime.ToolOptions plainBad = new com.shaft.commandline.runtime.ToolOptions();
        plainBad.argsJson = "{broken";
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                () -> com.shaft.commandline.runtime.ToolInvoker.invoke(
                        okConn, "browser_navigate", plainBad, List.of(), false,
                        new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter())));

        // In-process stateless execution via ToolInvoker (brief + compact)
        com.shaft.commandline.runtime.ToolOptions statelessBrief = new com.shaft.commandline.runtime.ToolOptions();
        statelessBrief.stateless = true;
        statelessBrief.jsonBrief = true;
        StringWriter statelessOut = new StringWriter();
        assertEquals(0, com.shaft.commandline.runtime.ToolInvoker.invoke(
                okConn, "file_read", statelessBrief, List.of("path=pom.xml"), false,
                new PrintWriter(statelessOut), new PrintWriter(new StringWriter())));
        assertTrue(statelessOut.toString().contains("\"status\":\"ok\""));

        StringWriter statelessFailOut = new StringWriter();
        int statelessFailCode = com.shaft.commandline.runtime.ToolInvoker.invoke(
                okConn, "file_read", statelessBrief, List.of("path=no-such-stateless-file-xyz.txt"), false,
                new PrintWriter(statelessFailOut), new PrintWriter(new StringWriter()));
        assertTrue(statelessFailCode != 0);
        assertTrue(statelessFailOut.toString().contains("TOOL_FAILED"));

        com.shaft.commandline.runtime.ToolOptions statelessCompact = new com.shaft.commandline.runtime.ToolOptions();
        statelessCompact.stateless = true;
        statelessCompact.compact = true;
        StringWriter statelessCompactOut = new StringWriter();
        assertEquals(0, com.shaft.commandline.runtime.ToolInvoker.invoke(
                okConn, "file_read", statelessCompact, List.of("path=pom.xml"), false,
                new PrintWriter(statelessCompactOut), new PrintWriter(new StringWriter())));
        assertFalse(statelessCompactOut.toString().isBlank());

        // TriageCommand plain invalid max-clusters & failing run --json-brief
        assertEquals(2, new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(new StringWriter()))
                .setErr(new PrintWriter(new StringWriter()))
                .execute("triage", "--max-clusters", "0"));
        Path failRun = Files.createDirectories(temp.resolve("run-fail"));
        Files.writeString(failRun.resolve("execution-summary.json"),
                "{\"summary\":{\"total\":1,\"passed\":0,\"failed\":1,\"skipped\":0,\"healedCount\":0},\"cases\":[{\"status\":\"FAILED\",\"methodName\":\"m1\",\"failureHeadline\":\"boom\"}]}",
                StandardCharsets.UTF_8);
        StringWriter failBrief = new StringWriter();
        assertEquals(1, new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(failBrief))
                .setErr(new PrintWriter(new StringWriter()))
                .execute("triage", "--dir", failRun.toString(), "--json-brief"));
        assertTrue(failBrief.toString().contains("\"status\":\"failed\""));
    }

    private static com.shaft.commandline.mcp.McpClient stubClient(String text, boolean isError) {
        return new com.shaft.commandline.mcp.McpClient() {
            @Override
            public com.shaft.commandline.mcp.InitializeResult initialize() {
                return new com.shaft.commandline.mcp.InitializeResult("2025-03-26", "shaft-mcp", "test");
            }

            @Override
            public List<com.shaft.commandline.mcp.Tool> listTools() {
                return List.of();
            }

            @Override
            public com.shaft.commandline.mcp.CallToolResult callTool(
                    String name, tools.jackson.databind.node.ObjectNode args) {
                return new com.shaft.commandline.mcp.CallToolResult(
                        List.of(new com.shaft.commandline.mcp.Content("text", text)), isError);
            }

            @Override
            public tools.jackson.databind.JsonNode listToolsRaw() {
                return com.shaft.commandline.util.Json.MAPPER.createObjectNode();
            }

            @Override
            public tools.jackson.databind.JsonNode callToolRaw(
                    String name, tools.jackson.databind.node.ObjectNode args) {
                return com.shaft.commandline.util.Json.MAPPER.createObjectNode();
            }

            @Override
            public void close() {
            }
        };
    }
}
