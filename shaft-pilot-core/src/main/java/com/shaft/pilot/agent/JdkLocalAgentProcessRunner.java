package com.shaft.pilot.agent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class JdkLocalAgentProcessRunner implements LocalAgentProcessRunner {
    private static final int MAX_STREAM_BYTES = 8 * 1024 * 1024;

    @Override
    public LocalAgentProcessResult run(
            List<String> command,
            Path workingDirectory,
            Map<String, String> environment,
            String stdin,
            Duration timeout) {
        Instant started = Instant.now();
        Process process = null;
        try {
            List<String> safeCommand = AutobotGitProcessSanitizer.hardenCommand(command);
            ProcessBuilder builder = new ProcessBuilder(safeCommand);
            builder.directory(workingDirectory.toFile());
            AutobotGitProcessSanitizer.sanitizeEnvironment(builder.environment(), environment);
            process = builder.start();
            CompletableFuture<String> stdout = readAsync(process.getInputStream());
            CompletableFuture<String> stderr = readAsync(process.getErrorStream());
            try (OutputStream os = process.getOutputStream()) {
                os.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
            boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                destroyTree(process);
                return new LocalAgentProcessResult(-1, stdoutNow(stdout), stdoutNow(stderr), true,
                        Duration.between(started, Instant.now()));
            }
            return new LocalAgentProcessResult(process.exitValue(), stdoutNow(stdout), stdoutNow(stderr), false,
                    Duration.between(started, Instant.now()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed("Interrupted while running local agent command.", started);
        } catch (IOException | RuntimeException e) {
            return failed(e.getMessage(), started);
        } finally {
            if (process != null && process.isAlive()) {
                destroyTree(process);
            }
        }
    }

    private static void destroyTree(Process process) {
        List<ProcessHandle> children = process.descendants().toList();
        process.destroyForcibly();
        children.forEach(ProcessHandle::destroyForcibly);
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

    private static String stdoutNow(CompletableFuture<String> future) {
        try {
            return future.get(2, TimeUnit.SECONDS);
        } catch (Exception e) {
            return "";
        }
    }

    private static LocalAgentProcessResult failed(String reason, Instant started) {
        return new LocalAgentProcessResult(-1, "", Objects.requireNonNullElse(reason, "Local agent command failed."),
                false, Duration.between(started, Instant.now()));
    }
}
