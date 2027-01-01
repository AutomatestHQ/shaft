package com.shaft.cli;

import com.shaft.driver.SHAFT;
import com.shaft.tools.io.internal.CheckpointStatus;
import com.shaft.tools.io.internal.ReportManagerHelper;
import org.apache.commons.lang3.SystemUtils;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.SkipException;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Package-private unit and end-to-end tests for {@link TerminalActions} local process stream
 * cleanup, buffer synchronization, and interruption handling (#8821).
 */
public class TerminalActionsStreamUnitTest {
    private static final Path TEMP_ROOT = Path.of("target", "temp", "terminal-actions-stream-unit");
    private final ThreadLocal<Path> createdTempDir = new ThreadLocal<>();

    @AfterMethod(alwaysRun = true)
    public void cleanup() throws Exception {
        Path directory = createdTempDir.get();
        createdTempDir.remove();
        if (directory != null && Files.exists(directory)) {
            FileActions.getInstance(true).deleteFolder(directory.toString());
        }
    }

    private Path createTempDir(String prefix) throws Exception {
        Files.createDirectories(TEMP_ROOT);
        Path directory = Files.createTempDirectory(TEMP_ROOT, prefix + "-");
        createdTempDir.set(directory);
        return directory;
    }

    @Test(description = "background child keeping stdout open should not leak the stream reader thread")
    public void executeSynchronousLocalCommandShouldTerminateReaderThreadWhenBackgroundChildHoldsStdoutOpen()
            throws Exception {
        if (SystemUtils.IS_OS_WINDOWS) {
            throw new SkipException("Uses a POSIX shell background sleeper holding stdout open");
        }
        TerminalActions terminal = TerminalActions.getInstance(false, false, true);
        ExecutorService streamReader = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "test-bg-stdout-reader");
            t.setDaemon(true);
            return t;
        });
        StringBuilder logs = new StringBuilder();
        StringBuilder exitStatuses = new StringBuilder();
        String command = "sleep 20 & pid=$!; echo BG_PID=$pid; echo started; sleep 0.1";
        ProcessBuilder pb = new ProcessBuilder("sh", "-c", command);
        Long bgPid = null;
        try {
            long startNanos = System.nanoTime();
            terminal.executeSynchronousLocalCommand(command, command, logs, exitStatuses, pb, streamReader);
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

            String captured = logs.toString();
            for (String line : captured.split("\\R")) {
                if (line.startsWith("BG_PID=")) {
                    bgPid = Long.parseLong(line.substring("BG_PID=".length()).trim());
                }
            }
            Assert.assertTrue(captured.contains("started"), "Expected foreground output; got: " + captured);
            Assert.assertTrue(elapsedMillis < 8_000L,
                    "Command should not wait for 20s background sleeper; elapsedMs=" + elapsedMillis);
            Assert.assertTrue(streamReader.awaitTermination(2, TimeUnit.SECONDS),
                    "Stream reader executor must terminate promptly after closing process stream");
        } finally {
            streamReader.shutdownNow();
            if (bgPid != null) {
                ProcessHandle.of(bgPid).ifPresent(ProcessHandle::destroyForcibly);
            }
        }
    }

    @Test(description = "timed-out command with background child holding stdout open should close stream and terminate reader")
    public void executeSynchronousLocalCommandShouldCloseStreamAndTerminateReaderOnTimeout() throws Exception {
        if (SystemUtils.IS_OS_WINDOWS) {
            throw new SkipException("Uses a POSIX shell background sleeper holding stdout open");
        }
        long originalTimeout = SHAFT.Properties.timeouts.shellSessionTimeout();
        Path pidFile = createTempDir("bg-timeout").resolve("child.pid");
        ExecutorService streamReader = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "test-timeout-stdout-reader");
            t.setDaemon(true);
            return t;
        });
        try {
            SHAFT.Properties.timeouts.set().shellSessionTimeout(0);
            TerminalActions terminal = TerminalActions.getInstance(false, false, true);
            StringBuilder logs = new StringBuilder();
            StringBuilder exitStatuses = new StringBuilder();
            String command = "sleep 20 & echo $! > \"" + pidFile.toAbsolutePath() + "\"; echo partial-before-timeout; sleep 20";
            ProcessBuilder pb = new ProcessBuilder("sh", "-c", command);

            RuntimeException failure = Assert.expectThrows(RuntimeException.class,
                    () -> terminal.executeSynchronousLocalCommand(command, command, logs, exitStatuses, pb, streamReader));
            Assert.assertTrue(failure.getMessage().contains("timed out"),
                    "Expected timeout failure; got: " + failure);
            Assert.assertTrue(streamReader.awaitTermination(2, TimeUnit.SECONDS),
                    "Stream reader executor must terminate promptly on command timeout");
        } finally {
            SHAFT.Properties.timeouts.set().shellSessionTimeout(originalTimeout);
            streamReader.shutdownNow();
            if (Files.isRegularFile(pidFile)) {
                String rawPid = Files.readString(pidFile).trim();
                if (!rawPid.isEmpty()) {
                    ProcessHandle.of(Long.parseLong(rawPid)).ifPresent(ProcessHandle::destroyForcibly);
                }
            }
        }
    }

    @Test(description = "the output captured before a timeout should be attached to the failure")
    public void timedOutCommandShouldReportTheOutputCapturedSoFar() {
        long originalTimeout = SHAFT.Properties.timeouts.shellSessionTimeout();
        ExecutorService streamReader = Mockito.mock(ExecutorService.class);
        Mockito.when(streamReader.submit(Mockito.<Callable<String>>any()))
                .thenReturn(CompletableFuture.completedFuture("second"));
        String command = SystemUtils.IS_OS_WINDOWS ? "Start-Sleep -Seconds 20" : "sleep 20";
        ProcessBuilder pb = SystemUtils.IS_OS_WINDOWS
                ? new ProcessBuilder("powershell.exe", "-Command", command)
                : new ProcessBuilder("sh", "-c", command);
        List<Object> attachments = new ArrayList<>();
        try (MockedStatic<ReportManagerHelper> report = Mockito.mockStatic(ReportManagerHelper.class)) {
            report.when(() -> ReportManagerHelper.log(Mockito.anyString(), Mockito.anyList(), Mockito.eq(CheckpointStatus.FAIL)))
                    .thenAnswer(call -> attachments.addAll(call.<List<Object>>getArgument(1)));
            SHAFT.Properties.timeouts.set().shellSessionTimeout(0);

            Assert.assertThrows(RuntimeException.class, () -> TerminalActions.getInstance(false, false, true)
                    .executeSynchronousLocalCommand(command, command, new StringBuilder("first"), new StringBuilder(), pb, streamReader));
        } finally {
            SHAFT.Properties.timeouts.set().shellSessionTimeout(originalTimeout);
        }
        Assert.assertTrue(attachments.contains(List.of("Terminal Action Actual Result", "Command Log",
                "first" + System.lineSeparator() + "second")), "Reported attachments: " + attachments);
    }

    @Test(description = "the exit status of each local command should be readable in the report")
    public void exitStatusesOfLocalCommandsShouldBeSeparated() {
        List<String> messages = new ArrayList<>();
        try (MockedStatic<ReportManagerHelper> report = Mockito.mockStatic(ReportManagerHelper.class)) {
            report.when(() -> ReportManagerHelper.log(Mockito.anyString(), Mockito.any(), Mockito.eq(CheckpointStatus.PASS)))
                    .thenAnswer(call -> messages.add(call.getArgument(0)));
            new TerminalActions().performTerminalCommands(List.of("exit 1", "exit 0"));
        }
        Assert.assertEquals(messages.size(), 1);
        Assert.assertTrue(messages.getFirst().contains("Exit Status: \"1, 0\""), messages.getFirst());
    }

    @Test(description = "local output should keep its indentation and inner blank lines, without the blank lines around it")
    public void localOutputShouldKeepIndentationAndInnerBlankLines() {
        if (SystemUtils.IS_OS_WINDOWS) {
            throw new SkipException("Uses POSIX shell commands");
        }
        TerminalActions terminal = TerminalActions.getInstance(false, false, true);
        Assert.assertEquals(terminal.performTerminalCommand("printf '\\n  a:\\n    b: 1\\n\\n  c: 2\\n\\n'"),
                String.join(System.lineSeparator(), "  a:", "    b: 1", "", "  c: 2"));
        Assert.assertEquals(terminal.performTerminalCommand("printf '\\n     3\\n'"), "3");
        Assert.assertEquals(terminal.performTerminalCommand("printf '\\n\\n'"), "");
    }

    @Test(description = "public performTerminalCommand with background sleeper should return promptly without leaking reader threads")
    public void performTerminalCommandWithBackgroundSleeperShouldReturnPromptly() throws Exception {
        if (SystemUtils.IS_OS_WINDOWS) {
            throw new SkipException("Uses a POSIX shell background sleeper holding stdout open");
        }
        Path pidFile = createTempDir("bg-e2e").resolve("child.pid");
        try {
            long startNanos = System.nanoTime();
            String output = TerminalActions.getInstance(false, false, true)
                    .performTerminalCommand("sleep 20 & echo $! > \"" + pidFile.toAbsolutePath() + "\"; printf 'line-a\\r\\nline-b'");
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

            Assert.assertEquals(output, "line-a" + System.lineSeparator() + "line-b");
            Assert.assertTrue(elapsedMillis < 8_000L,
                    "performTerminalCommand should not hang on background sleeper; elapsedMs=" + elapsedMillis);
        } finally {
            if (Files.isRegularFile(pidFile)) {
                String rawPid = Files.readString(pidFile).trim();
                if (!rawPid.isEmpty()) {
                    ProcessHandle.of(Long.parseLong(rawPid)).ifPresent(ProcessHandle::destroyForcibly);
                }
            }
        }
    }

    @Test(description = "reading the output should not wait after the command has ended")
    public void readingShouldNotWaitAfterTheCommandHasEnded() throws Exception {
        Process ended = Mockito.mock(Process.class);
        long startNanos = System.nanoTime();
        for (int i = 0; i < 40; i++) {
            StringWriter output = new StringWriter();
            LocalProcessStreamReader.read(ended, new ByteArrayInputStream("done".getBytes(StandardCharsets.UTF_8)),
                    output, new AtomicBoolean(false), output::append);
            Assert.assertEquals(output.toString(), "done");
        }
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        Assert.assertTrue(elapsedMillis < 500, "Reading 40 ended commands took " + elapsedMillis + " ms");
    }

    @Test(description = "an interrupted reader should stop and keep the output it has read", timeOut = 5_000)
    public void interruptedReaderShouldKeepTheOutputItHasRead() throws Exception {
        Process running = Mockito.mock(Process.class);
        Mockito.when(running.isAlive()).thenReturn(true);
        Mockito.when(running.waitFor(Mockito.anyLong(), Mockito.any())).thenThrow(new InterruptedException());
        StringWriter output = new StringWriter();
        LocalProcessStreamReader.read(running, new ByteArrayInputStream("partial".getBytes(StandardCharsets.UTF_8)),
                output, new AtomicBoolean(false), output::append);
        Assert.assertTrue(Thread.interrupted(), "The interrupt flag should be kept");
        Assert.assertEquals(output.toString(), "partial");
    }

    @Test(description = "getCompletedOutput should preserve partial output and restore interrupt flag on InterruptedException")
    public void getCompletedOutputShouldPreservePartialOutputWhenInterrupted() {
        TerminalActions terminal = TerminalActions.getInstance(false, false, true);
        StringWriter receivedOutput = new StringWriter();
        String expectedPartial = "line-one" + System.lineSeparator() + "line-two";
        receivedOutput.append(expectedPartial);
        CompletableFuture<String> pending = new CompletableFuture<>();

        try {
            Thread.currentThread().interrupt();
            String result = terminal.getCompletedOutput(pending, receivedOutput);
            Assert.assertTrue(Thread.currentThread().isInterrupted(),
                    "Interrupt flag must remain set after InterruptedException");
            Assert.assertTrue(pending.isCancelled(),
                    "Pending stream reader future should be cancelled after InterruptedException");
            Assert.assertEquals(result, expectedPartial,
                    "Partial output captured before interruption must be preserved");
        } finally {
            Thread.interrupted();
        }
    }

    @Test(description = "LocalProcessStreamReader.LineDecoder should handle split multi-byte UTF-8, malformed bytes, CR/CRLF/LF, and unterminated trailing lines")
    public void localStreamLineDecoderShouldHandleUtf8SplitChunksMalformedBytesAndLineEndings() {
        TerminalActions terminal = TerminalActions.getInstance(false, false, true);
        StringWriter logs = new StringWriter();
        LocalProcessStreamReader.LineDecoder decoder = new LocalProcessStreamReader.LineDecoder(
                line -> terminal.appendConsoleLine(logs, line));

        String multiByte = "مرحبا🚀";
        byte[] utf8 = ("first\r\nsecond\r" + multiByte + "\n" + "tail-no-newline").getBytes(StandardCharsets.UTF_8);
        // Feed 1 byte at a time to force every multi-byte UTF-8 character and CRLF across chunk boundaries.
        for (byte b : utf8) {
            decoder.accept(new byte[]{b}, 1);
        }
        // Feed an invalid UTF-8 lead byte followed by finish() to verify replacement instead of throwing.
        decoder.accept(new byte[]{(byte) 0xFF}, 1);
        decoder.finish();

        String expected = String.join(System.lineSeparator(),
                "first",
                "second",
                multiByte,
                "tail-no-newline\uFFFD");
        Assert.assertEquals(TerminalActions.snapshotOutput(logs), expected);
    }

    @Test(description = "interrupted waitFor in executeSynchronousLocalCommand should terminate process and reader cleanly")
    public void executeSynchronousLocalCommandShouldDestroyProcessAndTerminateReaderWhenInterrupted() throws Exception {
        if (SystemUtils.IS_OS_WINDOWS) {
            throw new SkipException("Uses a POSIX shell sleeper");
        }
        TerminalActions terminal = TerminalActions.getInstance(false, false, true);
        ExecutorService streamReader = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "test-interrupted-reader");
            t.setDaemon(true);
            return t;
        });
        StringBuilder logs = new StringBuilder();
        StringBuilder exitStatuses = new StringBuilder();
        ProcessBuilder pb = new ProcessBuilder("sh", "-c", "sleep 20");
        try {
            Thread.currentThread().interrupt();
            Assert.expectThrows(InterruptedException.class,
                    () -> terminal.executeSynchronousLocalCommand("sleep 20", "sleep 20", logs, exitStatuses, pb, streamReader));
            Assert.assertTrue(streamReader.awaitTermination(2, TimeUnit.SECONDS),
                    "Stream reader executor must terminate promptly after InterruptedException");
        } finally {
            Thread.interrupted();
            streamReader.shutdownNow();
        }
    }

    @Test(description = "concurrent StringWriter snapshots during readConsoleLogs should never observe torn lines")
    public void readConsoleLogsAndSnapshotOutputShouldBeSynchronizedUnderConcurrentReads() throws Exception {
        TerminalActions terminal = TerminalActions.getInstance(false, false, true);
        final int totalLines = 200;
        PipedOutputStream out = new PipedOutputStream();
        PipedInputStream in = new PipedInputStream(out, 65536);
        StringWriter receivedOutput = new StringWriter();
        AtomicBoolean done = new AtomicBoolean(false);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> readerFuture = pool.submit(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    return terminal.readConsoleLogs(reader, receivedOutput);
                } finally {
                    done.set(true);
                }
            });
            Future<Integer> observerFuture = pool.submit(() -> {
                int observations = 0;
                String sep = System.lineSeparator();
                while (!done.get() || observations == 0) {
                    String snapshot = TerminalActions.snapshotOutput(receivedOutput);
                    if (!snapshot.isEmpty()) {
                        Assert.assertFalse(snapshot.endsWith(sep),
                                "Snapshot must never observe a trailing separator without its line: " + snapshot);
                        for (String line : snapshot.split("\\R", -1)) {
                            Assert.assertTrue(line.matches("line-\\d+"),
                                    "Observed torn or unexpected line in concurrent snapshot: " + line);
                        }
                    }
                    observations++;
                }
                return observations;
            });

            for (int i = 0; i < totalLines; i++) {
                out.write(("line-" + i + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            out.close();

            String finalOutput = readerFuture.get(10, TimeUnit.SECONDS);
            int snapshots = observerFuture.get(10, TimeUnit.SECONDS);
            Assert.assertTrue(snapshots > 0, "Observer should have taken at least one snapshot");
            String[] lines = finalOutput.split("\\R");
            Assert.assertEquals(lines.length, totalLines, "All lines must be preserved");
            Assert.assertEquals(lines[0], "line-0");
            Assert.assertEquals(lines[totalLines - 1], "line-" + (totalLines - 1));
        } finally {
            pool.shutdownNow();
        }
    }
}
