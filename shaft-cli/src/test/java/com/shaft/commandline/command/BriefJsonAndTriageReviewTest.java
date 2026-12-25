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
