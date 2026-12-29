package com.shaft.pilot.agent;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class JdkLocalAgentProcessRunner implements LocalAgentProcessRunner {
    private static final int MAX_STREAM_BYTES = 8 * 1024 * 1024;
    private static final long DESTROY_GRACE_NANOS = TimeUnit.MILLISECONDS.toNanos(250);
    private static final long FORCE_WAIT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long WAIT_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
    private static final long POLL_INTERVAL_MILLIS = 15L;
    private static final long NORMAL_DRAIN_MILLIS = 2_000L;
    private static final long KILLED_DRAIN_MILLIS = 500L;
    private static final long HELPER_WAIT_MILLIS = 1_000L;
    private static final long SELF_PID = ProcessHandle.current().pid();
    private static final AtomicInteger ACTIVE_SHUTDOWN_HOOKS = new AtomicInteger();

    static int activeShutdownHooks() {
        return ACTIVE_SHUTDOWN_HOOKS.get();
    }

    private record LaunchSpec(List<String> command, boolean useSetsid) {
    }

    @Override
    public LocalAgentProcessResult run(
            List<String> command,
            Path workingDirectory,
            Map<String, String> environment,
            String stdin,
            Duration timeout) {
        Instant started = Instant.now();
        @Nullable Process process = null;
        @Nullable Thread shutdownHook = null;
        @Nullable CompletableFuture<String> stdout = null;
        @Nullable CompletableFuture<String> stderr = null;
        Set<ProcessHandle> tracked = ConcurrentHashMap.newKeySet();
        boolean windows = isWindows();
        long ownProcessGroupId = -1L;
        try {
            LaunchSpec launch = prepareLaunch(command, workingDirectory, environment, windows);
            ProcessBuilder builder = new ProcessBuilder(launch.command());
            builder.directory(workingDirectory.toFile());
            AutobotGitProcessSanitizer.sanitizeEnvironment(builder.environment(), environment);
            process = builder.start();
            ownProcessGroupId = launch.useSetsid() && isSafeTargetPid(process.pid()) ? process.pid() : -1L;
            shutdownHook = registerShutdownHook(process, tracked, ownProcessGroupId, windows);
            if (shutdownHook == null) {
                destroyTree(process, tracked, ownProcessGroupId, windows);
                return failed("JVM is shutting down; local agent command aborted.", started);
            }
            stdout = readAsync(process.getInputStream());
            stderr = readAsync(process.getErrorStream());
            writeStdinQuietly(process, stdin);
            return awaitResult(process, tracked, ownProcessGroupId, windows, stdout, stderr, timeout, started);
        } catch (InterruptedException e) {
            cleanupOnInterrupt(process, tracked, ownProcessGroupId, windows, stdout, stderr);
            return failed("Interrupted while running local agent command.", started);
        } catch (IOException | RuntimeException e) {
            return failed(e.getMessage(), started);
        } finally {
            cleanupFinally(process, shutdownHook, tracked, ownProcessGroupId, windows, stdout, stderr);
        }
    }

    private static LaunchSpec prepareLaunch(
            List<String> command,
            Path workingDirectory,
            @Nullable Map<String, String> environment,
            boolean windows) {
        List<String> safeCommand = AutobotGitProcessSanitizer.hardenCommand(command);
        @Nullable String effectivePath = environment == null ? System.getenv("PATH")
                : Objects.requireNonNullElse(environment.get("PATH"), System.getenv("PATH"));
        @Nullable String setsidBinary = windows ? null : findPosixBinary("setsid", effectivePath,
                "/usr/bin/setsid", "/bin/setsid");
        boolean useSetsid = setsidBinary != null
                && executableExistsForSetsid(safeCommand, workingDirectory, effectivePath);
        List<String> launchCommand = (useSetsid && setsidBinary != null)
                ? wrapWithSetsid(setsidBinary, safeCommand)
                : safeCommand;
        return new LaunchSpec(launchCommand, useSetsid);
    }

    private static @Nullable Thread registerShutdownHook(
            Process process,
            Set<ProcessHandle> tracked,
            long pgid,
            boolean windows) {
        Thread hook = new Thread(
                () -> destroyTree(process, tracked, pgid, windows),
                "shaft-local-agent-cleanup-" + process.pid());
        try {
            Runtime.getRuntime().addShutdownHook(hook);
            ACTIVE_SHUTDOWN_HOOKS.incrementAndGet();
            return hook;
        } catch (IllegalStateException shuttingDown) {
            return null;
        }
    }

    private static void writeStdinQuietly(Process process, @Nullable String stdin) {
        byte[] payload = (stdin == null ? "" : stdin).getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = process.getOutputStream()) {
            if (payload.length > 0) {
                os.write(payload);
            }
        } catch (IOException ignored) {
            // Process may have closed stdin early (e.g. rejected unsupported CLI flags).
        }
    }

    private static LocalAgentProcessResult awaitResult(
            Process process,
            Set<ProcessHandle> tracked,
            long ownProcessGroupId,
            boolean windows,
            CompletableFuture<String> stdout,
            CompletableFuture<String> stderr,
            Duration timeout,
            Instant started) throws InterruptedException {
        boolean finished = awaitWithSnapshots(process, tracked, safeTimeoutNanos(timeout));
        if (!finished) {
            destroyTree(process, tracked, ownProcessGroupId, windows);
            return new LocalAgentProcessResult(-1,
                    drain(stdout, KILLED_DRAIN_MILLIS),
                    drain(stderr, KILLED_DRAIN_MILLIS),
                    true,
                    Duration.between(started, Instant.now()));
        }
        return new LocalAgentProcessResult(process.exitValue(),
                drain(stdout, NORMAL_DRAIN_MILLIS),
                drain(stderr, NORMAL_DRAIN_MILLIS),
                false,
                Duration.between(started, Instant.now()));
    }

    private static void cleanupOnInterrupt(
            @Nullable Process process,
            Set<ProcessHandle> tracked,
            long ownProcessGroupId,
            boolean windows,
            @Nullable CompletableFuture<String> stdout,
            @Nullable CompletableFuture<String> stderr) {
        if (process != null) {
            destroyTree(process, tracked, ownProcessGroupId, windows);
        }
        cancelQuietly(stdout);
        cancelQuietly(stderr);
        Thread.currentThread().interrupt();
    }

    private static void cleanupFinally(
            @Nullable Process process,
            @Nullable Thread shutdownHook,
            Set<ProcessHandle> tracked,
            long ownProcessGroupId,
            boolean windows,
            @Nullable CompletableFuture<String> stdout,
            @Nullable CompletableFuture<String> stderr) {
        if (process != null && needsCleanup(process, tracked)) {
            destroyTree(process, tracked, ownProcessGroupId, windows);
        }
        unregisterShutdownHook(shutdownHook);
        cancelQuietly(stdout);
        cancelQuietly(stderr);
    }

    private static void unregisterShutdownHook(@Nullable Thread shutdownHook) {
        if (shutdownHook == null) {
            return;
        }
        try {
            if (Runtime.getRuntime().removeShutdownHook(shutdownHook)) {
                ACTIVE_SHUTDOWN_HOOKS.decrementAndGet();
            }
        } catch (IllegalStateException ignored) {
            // JVM shutdown is already in progress; hook is executing or completed.
        }
    }

    static void destroyTree(Process process) {
        destroyTree(process, ConcurrentHashMap.newKeySet(), -1L, isWindows());
    }

    private static boolean awaitWithSnapshots(
            Process process, Set<ProcessHandle> tracked, long timeoutNanos) throws InterruptedException {
        long remaining = timeoutNanos;
        long deadline = timeoutNanos == Long.MAX_VALUE ? Long.MAX_VALUE : System.nanoTime() + timeoutNanos;
        while (true) {
            collectDescendantsDeepestFirst(process, tracked);
            long slice = Math.min(remaining, WAIT_SLICE_NANOS);
            if (process.waitFor(slice, TimeUnit.NANOSECONDS)) {
                return true;
            }
            if (deadline != Long.MAX_VALUE) {
                remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    return false;
                }
            }
        }
    }

    private static void destroyTree(
            Process process,
            Set<ProcessHandle> tracked,
            long ownProcessGroupId,
            boolean windows) {
        boolean wasInterrupted = Thread.interrupted();
        try {
            signalTree(process, tracked, ownProcessGroupId, false, false);
            long graceDeadline = System.nanoTime() + DESTROY_GRACE_NANOS;
            while (!isTreeDead(process, tracked) && System.nanoTime() < graceDeadline) {
                // Re-signal newly spawned descendants during the grace window.
                signalNewDescendants(process, tracked, false);
                sleepQuietly(POLL_INTERVAL_MILLIS);
            }
            if (windows && isSafeTargetPid(process.pid())) {
                runWindowsTaskkill(process.pid());
            }
            long forceDeadline = System.nanoTime() + FORCE_WAIT_NANOS;
            while (!isTreeDead(process, tracked) && System.nanoTime() < forceDeadline) {
                signalTree(process, tracked, ownProcessGroupId, true, windows);
                sleepQuietly(POLL_INTERVAL_MILLIS);
            }
            if (!isTreeDead(process, tracked)) {
                signalTree(process, tracked, ownProcessGroupId, true, windows);
            } else if (ownProcessGroupId > 0L) {
                // Final group signal covers grandchildren reparented to PID 1 inside our isolated session.
                signalProcessGroup(ownProcessGroupId, true);
            }
        } finally {
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void signalTree(
            Process process,
            Set<ProcessHandle> tracked,
            long ownProcessGroupId,
            boolean force,
            boolean windows) {
        signalHandles(collectDescendantsDeepestFirst(process, tracked), force);
        signalAliveTracked(tracked, force);
        if (ownProcessGroupId > 0L) {
            signalProcessGroup(ownProcessGroupId, force);
        }
        if (windows && force && isSafeTargetPid(process.pid())) {
            runWindowsTaskkill(process.pid());
        }
        terminateRootProcess(process, force);
    }

    private static void signalHandles(List<ProcessHandle> handles, boolean force) {
        for (ProcessHandle handle : handles) {
            terminateHandle(handle, force);
        }
    }

    private static void signalAliveTracked(Set<ProcessHandle> tracked, boolean force) {
        for (ProcessHandle handle : tracked) {
            if (handle.isAlive()) {
                terminateHandle(handle, force);
            }
        }
    }

    private static void terminateRootProcess(Process process, boolean force) {
        if (!process.isAlive()) {
            return;
        }
        if (force) {
            process.destroyForcibly();
        } else {
            process.destroy();
        }
    }

    private static void signalProcessGroup(long pgid, boolean force) {
        if (!isSafeTargetPid(pgid)) {
            return;
        }
        String target = Long.toString(-pgid);
        ProcessBuilder builder = force
                ? new ProcessBuilder("kill", "-KILL", "--", target)
                : new ProcessBuilder("kill", "-TERM", "--", target);
        awaitHelper(builder);
    }

    private static void runWindowsTaskkill(long pid) {
        if (!isSafeTargetPid(pid)) {
            return;
        }
        awaitHelper(new ProcessBuilder("taskkill", "/T", "/F", "/PID", Long.toString(pid)));
    }

    private static void awaitHelper(ProcessBuilder builder) {
        @Nullable Process helper = null;
        try {
            helper = builder.redirectErrorStream(true).start();
            boolean done = helper.waitFor(HELPER_WAIT_MILLIS, TimeUnit.MILLISECONDS);
            if (!done) {
                helper.destroyForcibly();
            }
        } catch (IOException ignored) {
            // Helper unavailable or process group / PID already gone.
        } catch (InterruptedException ignored) {
            if (helper != null) {
                helper.destroyForcibly();
            }
            // Caller saves and restores interrupt status in destroyTree().
        }
    }

    private static List<String> wrapWithSetsid(String setsidBinary, List<String> command) {
        List<String> wrapped = new ArrayList<>(command.size() + 1);
        wrapped.add(setsidBinary);
        wrapped.addAll(command);
        return List.copyOf(wrapped);
    }

    private static boolean executableExistsForSetsid(
            List<String> command, Path workingDirectory, @Nullable String pathEnv) {
        if (command.isEmpty()) {
            return false;
        }
        String executable = command.getFirst();
        if (executable.contains("/")) {
            Path candidate = Path.of(executable);
            if (!candidate.isAbsolute()) {
                candidate = workingDirectory.resolve(candidate);
            }
            return Files.isRegularFile(candidate) && Files.isExecutable(candidate);
        }
        return LocalAgentService.resolveExecutablePath(executable, false, pathEnv, null) != null;
    }

    private static @Nullable String findPosixBinary(String name, @Nullable String pathEnv, String... fallbacks) {
        @Nullable Path fromPath = LocalAgentService.resolveExecutablePath(name, false, pathEnv, null);
        if (fromPath != null) {
            return fromPath.toString();
        }
        for (String fallback : fallbacks) {
            Path candidate = Path.of(fallback);
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        return null;
    }

    private static boolean isSafeTargetPid(long pid) {
        return pid > 1L && pid != SELF_PID;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static void signalNewDescendants(Process process, Set<ProcessHandle> tracked, boolean force) {
        for (ProcessHandle handle : collectDescendantsDeepestFirst(process, tracked)) {
            if (handle.isAlive()) {
                terminateHandle(handle, force);
            }
        }
    }

    private static void terminateHandle(ProcessHandle handle, boolean force) {
        if (!handle.isAlive()) {
            return;
        }
        if (force) {
            handle.destroyForcibly();
        } else {
            handle.destroy();
        }
    }

    private static List<ProcessHandle> collectDescendantsDeepestFirst(
            Process process, Set<ProcessHandle> tracked) {
        try {
            List<ProcessHandle> descendants = new ArrayList<>(process.descendants().toList());
            tracked.addAll(descendants);
            Collections.reverse(descendants);
            return descendants;
        } catch (UnsupportedOperationException ignored) {
            return List.of();
        }
    }

    private static boolean needsCleanup(Process process, Set<ProcessHandle> tracked) {
        return !isTreeDead(process, tracked);
    }

    private static boolean isTreeDead(Process process, Set<ProcessHandle> tracked) {
        collectDescendantsDeepestFirst(process, tracked);
        if (process.isAlive()) {
            return false;
        }
        for (ProcessHandle handle : tracked) {
            if (handle.isAlive()) {
                return false;
            }
        }
        return true;
    }

    private static void sleepQuietly(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException ignored) {
            // Caller saves and restores interrupt status in destroyTree().
        }
    }

    private static long safeTimeoutNanos(Duration timeout) {
        try {
            return Math.max(1L, timeout.toNanos());
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private static CompletableFuture<String> readAsync(InputStream stream) {
        return CompletableFuture.supplyAsync(() -> {
            try (InputStream in = stream) {
                return readBounded(in, MAX_STREAM_BYTES);
            } catch (IOException e) {
                return "";
            }
        });
    }

    private static String readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (total < maxBytes) {
                int toWrite = Math.min(n, maxBytes - total);
                out.write(buf, 0, toWrite);
                total += toWrite;
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String drain(CompletableFuture<String> future, long timeoutMillis) {
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return "";
        } catch (Exception e) {
            future.cancel(true);
            return "";
        }
    }

    private static void cancelQuietly(@Nullable CompletableFuture<String> future) {
        if (future != null && !future.isDone()) {
            future.cancel(true);
        }
    }

    private static LocalAgentProcessResult failed(@Nullable String reason, Instant started) {
        return new LocalAgentProcessResult(-1, "", Objects.requireNonNullElse(reason, "Local agent command failed."),
                false, Duration.between(started, Instant.now()));
    }
}
