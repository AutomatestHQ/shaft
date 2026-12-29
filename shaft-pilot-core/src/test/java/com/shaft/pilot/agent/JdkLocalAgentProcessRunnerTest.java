package com.shaft.pilot.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Package-visible coverage for {@link JdkLocalAgentProcessRunner} (issue #7081).
 */
class JdkLocalAgentProcessRunnerTest {

    @TempDir
    Path temp;

    @Test
    void runShouldCaptureStdoutExitCodeAndRespectWorkingDirectory() {
        JdkLocalAgentProcessRunner runner = new JdkLocalAgentProcessRunner();
        LocalAgentProcessResult result = runner.run(
                List.of("bash", "-lc", "pwd; printf 'out'; echo err 1>&2; exit 3"),
                temp,
                Map.of(),
                "",
                Duration.ofSeconds(10));

        assertEquals(3, result.exitCode());
        assertTrue(result.stdout().contains(temp.toAbsolutePath().normalize().toString())
                || result.stdout().contains(temp.toString()), result.stdout());
        assertTrue(result.stdout().contains("out"), result.stdout());
        assertTrue(result.stderr().contains("err"), result.stderr());
        assertFalse(result.timedOut());
        assertTrue(result.duration().toMillis() >= 0);
    }

    @Test
    void runShouldFeedStdinAndTimeOutLongCommands() {
        JdkLocalAgentProcessRunner runner = new JdkLocalAgentProcessRunner();
        LocalAgentProcessResult echoed = runner.run(
                List.of("bash", "-lc", "cat"),
                temp,
                Map.of("COVERAGE_ENV", "1"),
                "stdin-payload",
                Duration.ofSeconds(5));
        assertEquals(0, echoed.exitCode());
        assertTrue(echoed.stdout().contains("stdin-payload"), echoed.stdout());

        LocalAgentProcessResult timedOut = runner.run(
                List.of("bash", "-lc", "sleep 30"),
                temp,
                Map.of(),
                "",
                Duration.ofMillis(200));
        assertTrue(timedOut.timedOut());
        assertEquals(-1, timedOut.exitCode());
    }

    @Test
    void timeoutShouldStopChildProcesses() throws Exception {
        LocalAgentProcessResult result = new JdkLocalAgentProcessRunner().run(
                List.of("bash", "-c", "sleep 30 & echo $! > child.pid; wait"),
                temp,
                Map.of(),
                "",
                Duration.ofSeconds(2));

        assertTrue(result.timedOut());
        Optional<ProcessHandle> child = ProcessHandle.of(
                Long.parseLong(Files.readString(temp.resolve("child.pid")).trim()));
        if (child.isPresent()) {
            child.get().onExit().get(5, TimeUnit.SECONDS);
        }
        assertEquals(0, JdkLocalAgentProcessRunner.activeShutdownHooks());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void timeoutShouldKillGrandchildBeforeDelayedSentinelWrite() throws Exception {
        Path pidFile = temp.resolve("grandchild.pid");
        Path sentinel = temp.resolve("sentinel.txt");
        String script = "bash -c 'echo $$ > \"$1\"; sleep 1.5; echo leaked > \"$2\"' _ "
                + shellQuote(pidFile.toString()) + " " + shellQuote(sentinel.toString()) + " & "
                + "while [ ! -s " + shellQuote(pidFile.toString()) + " ]; do sleep 0.02; done; "
                + "sleep 30";

        LocalAgentProcessResult result = new JdkLocalAgentProcessRunner().run(
                List.of("bash", "-c", script),
                temp,
                Map.of(),
                "",
                Duration.ofMillis(700));

        assertTrue(result.timedOut());
        assertEquals(-1, result.exitCode());
        assertEquals(0, JdkLocalAgentProcessRunner.activeShutdownHooks());
        assertTrue(Files.exists(pidFile), "Grandchild PID file must exist before timeout assertion.");
        long grandchildPid = Long.parseLong(Files.readString(pidFile).trim());
        Optional<ProcessHandle> grandchild = ProcessHandle.of(grandchildPid);
        assertTrue(grandchild.isEmpty() || !grandchild.get().isAlive(),
                "Grandchild process must be dead immediately after timeout returns.");

        // Wait past the grandchild's delayed write window to verify zero orphan writers survived.
        Thread.sleep(1_900);
        assertFalse(Files.exists(sentinel), "Killed grandchild must never create sentinel file.");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void interruptShouldKillProcessTreeAndPreventSentinelWrite() throws Exception {
        Path pidFile = temp.resolve("interrupt-grandchild.pid");
        Path sentinel = temp.resolve("interrupt-sentinel.txt");
        String script = "bash -c 'echo $$ > \"$1\"; sleep 1.4; echo leaked > \"$2\"' _ "
                + shellQuote(pidFile.toString()) + " " + shellQuote(sentinel.toString()) + " & "
                + "while [ ! -s " + shellQuote(pidFile.toString()) + " ]; do sleep 0.02; done; "
                + "sleep 30";

        AtomicReference<LocalAgentProcessResult> resultRef = new AtomicReference<>();
        AtomicBoolean interruptPreserved = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            LocalAgentProcessResult res = new JdkLocalAgentProcessRunner().run(
                    List.of("bash", "-c", script),
                    temp,
                    Map.of(),
                    "",
                    Duration.ofSeconds(10));
            resultRef.set(res);
            interruptPreserved.set(Thread.currentThread().isInterrupted());
        }, "test-interrupt-runner");
        worker.start();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!Files.exists(pidFile) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(Files.exists(pidFile), "Grandchild must start before interrupting runner thread.");
        long grandchildPid = Long.parseLong(Files.readString(pidFile).trim());

        worker.interrupt();
        worker.join(5_000);
        assertFalse(worker.isAlive(), "Interrupted runner thread must terminate promptly.");
        assertTrue(interruptPreserved.get(), "Interrupted runner thread must preserve interrupt status.");
        assertEquals(0, JdkLocalAgentProcessRunner.activeShutdownHooks());

        LocalAgentProcessResult result = resultRef.get();
        assertEquals(-1, result.exitCode());
        assertFalse(result.timedOut());
        assertTrue(result.stderr().contains("Interrupted"), result.stderr());

        Optional<ProcessHandle> grandchild = ProcessHandle.of(grandchildPid);
        assertTrue(grandchild.isEmpty() || !grandchild.get().isAlive(),
                "Grandchild process must be dead immediately after interrupt returns.");

        Thread.sleep(1_800);
        assertFalse(Files.exists(sentinel), "Interrupted grandchild must never create sentinel file.");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void brokenPipeOnImmediateExitPreservesExitCodeAndStderr() {
        String largePayload = "x".repeat(256 * 1024);
        LocalAgentProcessResult result = new JdkLocalAgentProcessRunner().run(
                List.of("bash", "-c", "exec <&-; echo 'unknown option --legacy' 1>&2; exit 2"),
                temp,
                Map.of(),
                largePayload,
                Duration.ofSeconds(5));

        assertFalse(result.timedOut());
        assertEquals(2, result.exitCode());
        assertTrue(result.stderr().contains("unknown option --legacy"), result.stderr());
        assertEquals(0, JdkLocalAgentProcessRunner.activeShutdownHooks());
    }

    @Test
    void runShouldReturnFailedResultForMissingExecutable() {
        JdkLocalAgentProcessRunner runner = new JdkLocalAgentProcessRunner();
        LocalAgentProcessResult result = runner.run(
                List.of(temp.resolve("missing-binary-for-coverage").toString()),
                temp,
                Map.of(),
                "",
                Duration.ofSeconds(2));
        assertEquals(-1, result.exitCode());
        assertFalse(result.timedOut());
        assertFalse(result.stderr().isBlank());
        assertEquals(0, JdkLocalAgentProcessRunner.activeShutdownHooks());
    }

    @Test
    void timeoutShouldKillPureJavaGrandchildTreeCrossPlatform() throws Exception {
        String javaBin = ProcessHandle.current().info().command()
                .orElseThrow(() -> new IllegalStateException("Current java executable path unavailable"));
        String classpath = System.getProperty("java.class.path");
        Path pidFile = temp.resolve("java-grandchild.pid");
        Path sentinel = temp.resolve("java-sentinel.txt");

        List<String> command = List.of(
                javaBin, "-cp", classpath,
                TreeTestHelper.class.getName(),
                "parent",
                pidFile.toAbsolutePath().toString(),
                sentinel.toAbsolutePath().toString());

        LocalAgentProcessResult result = new JdkLocalAgentProcessRunner().run(
                command,
                temp,
                Map.of(),
                "",
                Duration.ofMillis(2_200));

        assertTrue(result.timedOut(), "Expected timeout; stderr=" + result.stderr());
        assertEquals(-1, result.exitCode());
        assertEquals(0, JdkLocalAgentProcessRunner.activeShutdownHooks());
        assertTrue(Files.exists(pidFile), "Grandchild JVM must have booted and written PID file.");
        long grandchildPid = Long.parseLong(Files.readString(pidFile).trim());
        Optional<ProcessHandle> grandchild = ProcessHandle.of(grandchildPid);
        assertTrue(grandchild.isEmpty() || !grandchild.get().isAlive(),
                "Grandchild JVM must be dead immediately after timeout returns.");

        assertFalse(awaitSentinelAppears(sentinel, Duration.ofMillis(3_800)),
                "Killed grandchild JVM must never create sentinel file.");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void timeoutShouldKillReparentedGrandchildViaProcessGroup() throws Exception {
        Path pidFile = temp.resolve("reparented-grandchild.pid");
        Path sentinel = temp.resolve("reparented-sentinel.txt");
        // Intermediate bash child spawns the grandchild then exits immediately so the grandchild
        // is reparented away from the root tree while remaining in the isolated setsid process group.
        String script = "bash -c 'bash -c \"echo \\$\\$ > \\\"$1\\\"; sleep 1.8; echo leaked > \\\"$2\\\"\" _ \"$1\" \"$2\" &' _ "
                + shellQuote(pidFile.toString()) + " " + shellQuote(sentinel.toString()) + "; "
                + "while [ ! -s " + shellQuote(pidFile.toString()) + " ]; do sleep 0.02; done; "
                + "sleep 30";

        LocalAgentProcessResult result = new JdkLocalAgentProcessRunner().run(
                List.of("bash", "-c", script),
                temp,
                Map.of(),
                "",
                Duration.ofMillis(800));

        assertTrue(result.timedOut(), "Expected timeout; stderr=" + result.stderr());
        assertEquals(-1, result.exitCode());
        assertEquals(0, JdkLocalAgentProcessRunner.activeShutdownHooks());
        assertTrue(Files.exists(pidFile), "Reparented grandchild PID file must exist.");
        long grandchildPid = Long.parseLong(Files.readString(pidFile).trim());
        Optional<ProcessHandle> grandchild = ProcessHandle.of(grandchildPid);
        assertTrue(grandchild.isEmpty() || !grandchild.get().isAlive(),
                "Reparented grandchild must be dead immediately after timeout returns.");

        assertFalse(awaitSentinelAppears(sentinel, Duration.ofMillis(2_100)),
                "Reparented grandchild must never create sentinel file.");
    }

    @Test
    void helperGuardsCoverPidValidationSetsidDiscoveryTimeoutOverflowAndBoundedDrain() throws Exception {
        assertFalse(JdkLocalAgentProcessRunner.isSafeTargetPid(-5L));
        assertFalse(JdkLocalAgentProcessRunner.isSafeTargetPid(0L));
        assertFalse(JdkLocalAgentProcessRunner.isSafeTargetPid(1L));
        assertFalse(JdkLocalAgentProcessRunner.isSafeTargetPid(ProcessHandle.current().pid()));
        assertTrue(JdkLocalAgentProcessRunner.isSafeTargetPid(ProcessHandle.current().pid() + 10_000L));

        // Safe-guard no-ops when PID is invalid/self
        JdkLocalAgentProcessRunner.signalProcessGroup(1L, false);
        JdkLocalAgentProcessRunner.signalProcessGroup(ProcessHandle.current().pid(), true);
        JdkLocalAgentProcessRunner.runWindowsTaskkill(1L);
        JdkLocalAgentProcessRunner.runWindowsTaskkill(ProcessHandle.current().pid());

        // prepareLaunch on simulated Windows skips setsid; on POSIX checks relative/empty commands
        JdkLocalAgentProcessRunner.LaunchSpec winSpec = JdkLocalAgentProcessRunner.prepareLaunch(
                List.of("echo", "hi"), temp, null, true);
        assertFalse(winSpec.useSetsid());
        assertEquals(List.of("echo", "hi"), winSpec.command());

        assertFalse(JdkLocalAgentProcessRunner.executableExistsForSetsid(List.of(), temp, null));
        assertFalse(JdkLocalAgentProcessRunner.executableExistsForSetsid(List.of("./missing-script.sh"), temp, null));
        Path relExec = temp.resolve("rel-exec.sh");
        Files.writeString(relExec, "#!/bin/sh\nexit 0\n");
        assertTrue(relExec.toFile().setExecutable(true));
        assertTrue(JdkLocalAgentProcessRunner.executableExistsForSetsid(List.of("./rel-exec.sh"), temp, null));

        assertEquals(relExec.toString(),
                JdkLocalAgentProcessRunner.findPosixBinary("nonexistent-bin-xyz", "", relExec.toString()));
        assertEquals(null, JdkLocalAgentProcessRunner.findPosixBinary("nonexistent-bin-xyz", "", "/no/such/path"));

        // Timeout overflow and zero clamping
        assertEquals(1L, JdkLocalAgentProcessRunner.safeTimeoutNanos(Duration.ZERO));
        assertEquals(Long.MAX_VALUE, JdkLocalAgentProcessRunner.safeTimeoutNanos(Duration.ofDays(365_000L)));

        // Bounded stream truncation drains excess bytes without throwing
        String bounded = JdkLocalAgentProcessRunner.readBounded(
                new java.io.ByteArrayInputStream("abcdefghij".getBytes(java.nio.charset.StandardCharsets.UTF_8)), 4);
        assertEquals("abcd", bounded);

        // Drain handles timeout cleanly and cancels the pending future
        java.util.concurrent.CompletableFuture<String> stuck = new java.util.concurrent.CompletableFuture<>();
        assertEquals("", JdkLocalAgentProcessRunner.drain(stuck, 10L));
        assertTrue(stuck.isCancelled());
    }

    private static boolean awaitSentinelAppears(Path sentinel, Duration window) throws InterruptedException {
        CountDownLatch never = new CountDownLatch(1);
        long deadline = System.nanoTime() + window.toNanos();
        while (System.nanoTime() < deadline) {
            if (Files.exists(sentinel)) {
                return true;
            }
            long remainingMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
            never.await(Math.min(50L, remainingMs), TimeUnit.MILLISECONDS);
        }
        return Files.exists(sentinel);
    }

    /**
     * Pure-Java parent/grandchild helper for cross-platform process-tree termination testing.
     */
    public static final class TreeTestHelper {
        private TreeTestHelper() {
        }

        public static void main(String[] args) throws Exception {
            String role = args[0];
            Path pidFile = Path.of(args[1]);
            Path sentinel = Path.of(args[2]);
            CountDownLatch waitLatch = new CountDownLatch(1);
            if ("parent".equals(role)) {
                String javaBin = ProcessHandle.current().info().command().orElseThrow();
                String classpath = System.getProperty("java.class.path");
                Process grandchild = new ProcessBuilder(
                        javaBin, "-cp", classpath,
                        TreeTestHelper.class.getName(),
                        "grandchild",
                        pidFile.toString(),
                        sentinel.toString())
                        .start();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!Files.exists(pidFile) && System.nanoTime() < deadline) {
                    waitLatch.await(20, TimeUnit.MILLISECONDS);
                }
                waitLatch.await(30, TimeUnit.SECONDS);
                grandchild.destroyForcibly();
            } else {
                Files.writeString(pidFile, Long.toString(ProcessHandle.current().pid()));
                waitLatch.await(3_500, TimeUnit.MILLISECONDS);
                Files.writeString(sentinel, "leaked");
            }
        }
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
