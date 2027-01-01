package com.shaft.commandline.dashboard;

import com.shaft.commandline.ShaftCli;
import com.shaft.commandline.command.DashboardCommand;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic JUnit 5 assertion suite for SDB-SHF-E4 (#8865) {@link AgentDashboardInspector}
 * and {@code shaft-cli dashboard inspect}.
 */
class AgentDashboardInspectorTest {

    @Test
    void inspectsAllModesInMarkdownAndJson(@TempDir Path dir) throws Exception {
        Path ndjson = dir.resolve("events.ndjson");
        Files.writeString(ndjson,
                "{\"eventType\":\"TEST_COMPLETED\",\"testId\":\"TC-1\",\"status\":\"PASSED\"}\n"
                        + "{\"eventType\":\"TEST_COMPLETED\",\"testId\":\"TC-2\",\"status\":\"FAILED\"}\n"
                        + "{\"eventType\":\"SELF_HEAL_APPLIED\",\"testId\":\"TC-1\",\"status\":\"HEALED\"}\n",
                StandardCharsets.UTF_8);

        var summary = AgentDashboardInspector.inspectFile(ndjson, "summary");
        assertEquals(3, summary.totalEvents());
        assertEquals(1, summary.passed());
        assertEquals(1, summary.failed());
        assertEquals(1, summary.heals());
        assertTrue(summary.markdown().contains("- heals: 1"));

        var failures = AgentDashboardInspector.inspectFile(ndjson, "failures");
        assertEquals(List.of("TC-2"), failures.failedTests());
        assertTrue(failures.markdown().contains("TC-2"));
        assertTrue(failures.json().contains("\"failedTests\":[\"TC-2\"]"));
        assertTrue(!failures.gatePassed());

        var heals = AgentDashboardInspector.inspectFile(ndjson, "heals");
        assertTrue(heals.markdown().contains("- count: 1"));

        var diff = AgentDashboardInspector.inspectFile(ndjson, "diff");
        assertTrue(diff.markdown().contains("events: 3, failed: 1"));

        var gate = AgentDashboardInspector.inspectFile(ndjson, "gate");
        assertTrue(gate.json().contains("\"gate\":\"FAIL\""));

        var empty = AgentDashboardInspector.inspectLines(null, null);
        assertEquals("summary", empty.mode());
        assertEquals(0, empty.totalEvents());

        var escaped = AgentDashboardInspector.inspectLines(
                java.util.Arrays.asList(
                        "",
                        null,
                        "{\"eventType\":\"TEST_COMPLETED\",\"testId\":\"TC\\\"1\\\\a\\nb\\rc\\td\\x\",\"status\":\"FAILED\"}",
                        "{\"eventType\":\"TEST_COMPLETED\",\"testId\":\"TC\u00072\",\"status\":\"FAILED\"}"),
                "failures");
        assertEquals(2, escaped.failed());
        assertTrue(escaped.json().contains("\"failedTests\":["));
        assertTrue(escaped.json().contains("\\u0007"));
    }

    @Test
    void cliDashboardInspectSubcommandHandlesPassFailJsonAndMissingFile(@TempDir Path dir) throws Exception {
        StringWriter errInvalid = new StringWriter();
        int rcInvalid = new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(new StringWriter()))
                .setErr(new PrintWriter(errInvalid))
                .execute("dashboard", "inspect", "--file", "bad\u0000path");
        assertEquals(2, rcInvalid);
        Path failing = dir.resolve("fail.ndjson");
        Files.writeString(failing,
                "{\"eventType\":\"TEST_COMPLETED\",\"testId\":\"TC-1\",\"status\":\"FAILED\"}\n",
                StandardCharsets.UTF_8);

        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int rcFail = new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(out))
                .setErr(new PrintWriter(err))
                .execute("dashboard", "inspect", "--file", failing.toString(), "--mode", "gate", "--json");
        assertEquals(1, rcFail);
        assertTrue(out.toString().contains("\"gate\":\"FAIL\""));

        Path passing = dir.resolve("pass.ndjson");
        Files.writeString(passing,
                "{\"eventType\":\"TEST_COMPLETED\",\"testId\":\"TC-1\",\"status\":\"PASSED\"}\n",
                StandardCharsets.UTF_8);
        StringWriter outPass = new StringWriter();
        int rcPass = new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(outPass))
                .setErr(new PrintWriter(new StringWriter()))
                .execute("dashboard", "inspect", "--file", passing.toString(), "--mode", "gate");
        assertEquals(0, rcPass);
        assertTrue(outPass.toString().contains("### Gate: PASS"));

        StringWriter errMissing = new StringWriter();
        int rcMissing = new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(new StringWriter()))
                .setErr(new PrintWriter(errMissing))
                .execute("dashboard", "inspect", "--file", dir.resolve("missing.ndjson").toString());
        assertEquals(2, rcMissing);
        assertTrue(errMissing.toString().contains("not found"));
        assertEquals(DashboardCommand.InspectSubcommand.class, new DashboardCommand.InspectSubcommand().getClass());
    }
}
