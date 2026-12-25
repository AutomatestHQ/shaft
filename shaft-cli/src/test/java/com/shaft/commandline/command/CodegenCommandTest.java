package com.shaft.commandline.command;

import com.shaft.commandline.runtime.CaptureDelegate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@code shaft-cli codegen} delegates to the standalone, deterministic {@code CaptureCli generate}
 * engine (Decision 6: CLI-first for single-session actions, no MCP server). Covers only the new
 * dispatch wiring this command adds -- {@code CaptureGenerator}'s own behavior is shaft-capture's
 * test responsibility.
 */
class CodegenCommandTest {

    @TempDir
    Path temp;

    @Test
    void explicitSessionIsForwardedUnchanged() {
        RecordingDelegate delegate = new RecordingDelegate(0);
        int exit = new CommandLine(new CodegenCommand(delegate, temp.resolve("recordings")))
                .execute("--session", "capture.json", "--backend", "playwright");

        assertEquals(0, exit);
        assertEquals(
                List.of("generate", "--session", "capture.json", "--backend", "playwright"),
                delegate.lastArgs);
    }

    @Test
    void missingSessionDefaultsToTheNewestRecording() throws Exception {
        Path recordings = Files.createDirectories(temp.resolve("recordings"));
        Path older = recordings.resolve("capture-1.json");
        Path newer = recordings.resolve("capture-2.json");
        Files.writeString(older, "{}");
        Files.setLastModifiedTime(older, java.nio.file.attribute.FileTime.fromMillis(1_000));
        Files.writeString(newer, "{}");
        Files.setLastModifiedTime(newer, java.nio.file.attribute.FileTime.fromMillis(2_000));

        RecordingDelegate delegate = new RecordingDelegate(0);
        int exit = new CommandLine(new CodegenCommand(delegate, recordings))
                .execute("--backend", "webdriver");

        assertEquals(0, exit);
        assertEquals(
                List.of("generate", "--backend", "webdriver", "--session", newer.toString()),
                delegate.lastArgs);
    }

    @Test
    void missingSessionAndNoRecordingsFailsFastWithoutDelegating() {
        Path recordings = temp.resolve("recordings-that-do-not-exist");
        CaptureDelegate refusesToRun = (args, launchPrefix) -> {
            fail("codegen must not delegate when no --session can be resolved.");
            return 1;
        };

        StringWriter err = new StringWriter();
        int exit = new CommandLine(new CodegenCommand(refusesToRun, recordings))
                .setErr(new PrintWriter(err, true))
                .execute();

        assertEquals(2, exit);
        assertTrue(err.toString().contains("--session"), "error should mention --session");
        assertFalse(err.toString().isBlank());
    }

    @Test
    void exitCodePassesThroughFromTheDelegate() {
        RecordingDelegate delegate = new RecordingDelegate(1);
        int exit = new CommandLine(new CodegenCommand(delegate, temp.resolve("recordings")))
                .execute("--session", "capture.json");

        assertEquals(1, exit);
    }

    @Test
    void defaultCommandWiresCaptureCliWithoutMcp() throws Exception {
        // Issue #5966 / S2-10 FR-001 / SC-001: shaft-cli codegen stays offline (CaptureCli, no MCP).
        CodegenCommand command = new CodegenCommand();
        var field = CodegenCommand.class.getDeclaredField("delegate");
        field.setAccessible(true);
        CaptureDelegate delegate = (CaptureDelegate) field.get(command);
        assertNotNull(delegate);
        assertFalse(delegate.getClass().getName().toLowerCase().contains("mcp"),
                "default codegen delegate must not be an MCP connector");
        String description = String.join(" ",
                new CommandLine(command).getCommandSpec().usageMessage().description());
        assertTrue(description.toLowerCase().contains("no mcp"),
                "codegen --help must advertise offline / no MCP session");
    }

    @Test
    void defaultRecordingsDirectoryPointsToTargetShaftCaptureRecordings() {
        CodegenCommand command = new CodegenCommand();
        assertEquals(Path.of("target", "shaft-capture", "recordings"), command.recordingsDir());
    }

    @Test
    void ecrCheckCompilesAValidTraceTwice() throws Exception {
        Path trace = temp.resolve("trace.json");
        Files.writeString(trace, """
                {"schema":"shaft.ecr.trace/v1","steps":[{"action":"click","locator":"login","matchCount":1,"value":""}],"auth":{"vaultKey":"vault:password","otpVaultKey":"vault:otp"}}
                """);
        StringWriter out = new StringWriter();
        int exit = new CommandLine(new CodegenCommand(new RecordingDelegate(0), temp.resolve("recordings")))
                .setOut(new PrintWriter(out, true))
                .execute("--check", "--ecr", trace.toString());
        assertEquals(0, exit);
        assertTrue(out.toString().contains("GeneratedEcrTest"));
        assertTrue(out.toString().contains("vault:password"));
    }

    @Test
    void ecrCheckRequiresATracePath() {
        StringWriter err = new StringWriter();
        int exit = new CommandLine(new CodegenCommand(new RecordingDelegate(0), temp.resolve("recordings")))
                .setErr(new PrintWriter(err, true))
                .execute("--check");
        assertEquals(2, exit);
        assertTrue(err.toString().contains("--ecr"));
    }

    @Test
    void ecrCheckReportsInvalidTrace() throws Exception {
        Path trace = temp.resolve("bad.json");
        Files.writeString(trace, "{");
        StringWriter err = new StringWriter();
        int exit = new CommandLine(new CodegenCommand(new RecordingDelegate(0), temp.resolve("recordings")))
                .setErr(new PrintWriter(err, true))
                .execute("--ecr=" + trace);
        assertEquals(1, exit);
        assertTrue(err.toString().contains("ECR check failed"));
    }

    @Test
    void ecrOutWritesAndCheckDetectsOnDiskDrift() throws Exception {
        Path work = temp.toRealPath();
        Path trace = work.resolve("trace.json");
        Path outDir = work.resolve("gen-out");
        Files.writeString(trace, """
                {"schema":"shaft.ecr.trace/v1","steps":[{"action":"click","locator":"login","matchCount":1,"value":""}],"auth":{"vaultKey":"vault:password","otpVaultKey":"vault:otp"}}
                """);
        StringWriter missingErr = new StringWriter();
        int missingExit = new CommandLine(new CodegenCommand(new RecordingDelegate(0), work.resolve("recordings")))
                .setErr(new PrintWriter(missingErr, true))
                .execute("--check", "--ecr", trace.toString(), "--out", outDir.toString());
        assertEquals(1, missingExit);
        assertTrue(missingErr.toString().contains("missing"));

        StringWriter writeOut = new StringWriter();
        int writeExit = new CommandLine(new CodegenCommand(new RecordingDelegate(0), work.resolve("recordings")))
                .setOut(new PrintWriter(writeOut, true))
                .execute("--ecr", trace.toString(), "--out=" + outDir);
        assertEquals(0, writeExit);
        assertTrue(Files.isRegularFile(outDir.resolve("GeneratedEcrTest.java")));
        assertTrue(Files.isRegularFile(outDir.resolve("GeneratedEcrPage.java")));

        StringWriter okOut = new StringWriter();
        int checkOk = new CommandLine(new CodegenCommand(new RecordingDelegate(0), work.resolve("recordings")))
                .setOut(new PrintWriter(okOut, true))
                .execute("--check", "--ecr", trace.toString(), "--out", outDir.toString());
        assertEquals(0, checkOk);
        assertTrue(okOut.toString().contains("ECR_UP_TO_DATE"));

        Files.writeString(outDir.resolve("GeneratedEcrTest.java"), "// drifted\n");
        StringWriter driftErr = new StringWriter();
        int checkDrift = new CommandLine(new CodegenCommand(new RecordingDelegate(0), work.resolve("recordings")))
                .setErr(new PrintWriter(driftErr, true))
                .execute("--check", "--ecr", trace.toString(), "--out", outDir.toString());
        assertEquals(1, checkDrift);
        assertTrue(driftErr.toString().contains("ECR drift detected"));

        StringWriter flagErr = new StringWriter();
        int flagValueExit = new CommandLine(new CodegenCommand(new RecordingDelegate(0), work.resolve("recordings")))
                .setErr(new PrintWriter(flagErr, true))
                .execute("--ecr", "--check");
        assertEquals(2, flagValueExit);

        StringWriter bogusOutErr = new StringWriter();
        int bogusOutExit = new CommandLine(new CodegenCommand(new RecordingDelegate(0), work.resolve("recordings")))
                .setErr(new PrintWriter(bogusOutErr, true))
                .execute("--check", "--ecr", trace.toString(), "--out", "--bogus");
        assertEquals(2, bogusOutExit);
        assertTrue(bogusOutErr.toString().contains("--out"));

        Path symlinkOut = work.resolve("symlink-out");
        Path outside = Files.createDirectories(work.resolve("outside"));
        Path symlinkAncestor = work.resolve("sym-ancestor");
        try {
            Files.createSymbolicLink(symlinkOut, outDir);
            StringWriter symErr = new StringWriter();
            int symExit = new CommandLine(new CodegenCommand(new RecordingDelegate(0), work.resolve("recordings")))
                    .setErr(new PrintWriter(symErr, true))
                    .execute("--ecr", trace.toString(), "--out", symlinkOut.toString());
            assertEquals(1, symExit);
            assertTrue(symErr.toString().contains("symlink"));

            Files.createSymbolicLink(symlinkAncestor, outside);
            StringWriter nestedSymErr = new StringWriter();
            int nestedSymExit = new CommandLine(new CodegenCommand(new RecordingDelegate(0), work.resolve("recordings")))
                    .setErr(new PrintWriter(nestedSymErr, true))
                    .execute("--ecr", trace.toString(), "--out", symlinkAncestor.resolve("nested").toString());
            assertEquals(1, nestedSymExit);
            assertTrue(nestedSymErr.toString().contains("symlink"));
            assertFalse(Files.exists(outside.resolve("nested")));
        } catch (UnsupportedOperationException ignored) {
            // Non-symlink filesystem.
        }
    }

    private static final class RecordingDelegate implements CaptureDelegate {
        private final int exitCode;
        private List<String> lastArgs;

        private RecordingDelegate(int exitCode) {
            this.exitCode = exitCode;
        }

        @Override
        public int run(String[] args, List<String> launchPrefix) {
            this.lastArgs = new ArrayList<>(List.of(args));
            return exitCode;
        }
    }
}
