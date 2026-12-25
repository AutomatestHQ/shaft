package com.shaft.capture.desktop;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs short-lived host commands with asynchronous bounded stdout/stderr draining,
 * strict timeout termination, and deterministic stream cleanup.
 */
final class BoundedProcessRunner {
    static final int DEFAULT_MAX_STDERR_BYTES = 65_536;

    record Outcome(int exitCode, String stdout, boolean timedOut) {
    }

    private BoundedProcessRunner() {
        throw new IllegalStateException("Utility class");
    }

    static Outcome run(ProcessBuilder builder, long timeoutMillis, int maxStdoutBytes) {
        Process proc = null;
        CompletableFuture<byte[]> stdoutFuture = null;
        CompletableFuture<byte[]> stderrFuture = null;
        try {
            proc = builder.redirectErrorStream(false).start();
            Process started = proc;
            stdoutFuture = CompletableFuture.supplyAsync(() -> drainBounded(started.getInputStream(), maxStdoutBytes));
            stderrFuture = CompletableFuture.supplyAsync(
                    () -> drainBounded(started.getErrorStream(), DEFAULT_MAX_STDERR_BYTES));
            if (!started.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                started.destroyForcibly();
                cancelQuietly(stdoutFuture, stderrFuture);
                return new Outcome(-1, "", true);
            }
            byte[] out = stdoutFuture.get(1, TimeUnit.SECONDS);
            stderrFuture.get(1, TimeUnit.SECONDS);
            return new Outcome(started.exitValue(), new String(out, StandardCharsets.UTF_8), false);
        } catch (IOException | ExecutionException | TimeoutException ex) {
            destroyAndCancel(proc, stdoutFuture, stderrFuture);
            return new Outcome(-1, "", ex instanceof TimeoutException);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            destroyAndCancel(proc, stdoutFuture, stderrFuture);
            return new Outcome(-1, "", true);
        } finally {
            closeStreamsAndDestroyIfAlive(proc);
        }
    }

    static byte[] drainBounded(InputStream stream, int maxBytes) {
        ByteArrayOutputStream retained = new ByteArrayOutputStream();
        byte[] chunk = new byte[4_096];
        try {
            int read;
            while ((read = stream.read(chunk)) != -1) {
                int remaining = maxBytes - retained.size();
                if (remaining > 0) {
                    retained.write(chunk, 0, Math.min(read, remaining));
                }
            }
        } catch (IOException ignored) {
            // Stream closed on process termination.
        }
        return retained.toByteArray();
    }

    private static void destroyAndCancel(
            Process proc,
            CompletableFuture<byte[]> stdoutFuture,
            CompletableFuture<byte[]> stderrFuture) {
        if (proc != null) {
            proc.destroyForcibly();
        }
        cancelQuietly(stdoutFuture, stderrFuture);
    }

    private static void cancelQuietly(
            CompletableFuture<byte[]> stdoutFuture,
            CompletableFuture<byte[]> stderrFuture) {
        if (stdoutFuture != null) {
            stdoutFuture.cancel(true);
        }
        if (stderrFuture != null) {
            stderrFuture.cancel(true);
        }
    }

    private static void closeStreamsAndDestroyIfAlive(Process proc) {
        if (proc == null) {
            return;
        }
        if (proc.isAlive()) {
            proc.destroyForcibly();
        }
        for (Closeable c : List.<Closeable>of(proc.getInputStream(), proc.getOutputStream(), proc.getErrorStream())) {
            try {
                c.close();
            } catch (IOException ignored) {
                // Best-effort FD cleanup.
            }
        }
    }
}
