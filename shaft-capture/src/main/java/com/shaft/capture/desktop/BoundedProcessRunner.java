package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs short-lived host commands with asynchronous virtual-thread bounded stdout/stderr draining,
 * strict timeout termination, bounded reap wait, and deterministic stream cleanup.
 */
final class BoundedProcessRunner {
    static final int DEFAULT_MAX_STDERR_BYTES = 65_536;
    private static final long REAP_WAIT_MILLIS = 250L;

    record Outcome(int exitCode, String stdout, boolean timedOut) {
    }

    private BoundedProcessRunner() {
        throw new IllegalStateException("Utility class");
    }

    static Outcome run(ProcessBuilder builder, long timeoutMillis, int maxStdoutBytes) {
        Process proc = null;
        Thread stdoutThread = null;
        Thread stderrThread = null;
        AtomicReference<byte[]> outRef = new AtomicReference<>(new byte[0]);
        try {
            proc = builder.redirectErrorStream(false).start();
            Process started = proc;
            stdoutThread = Thread.ofVirtual().start(
                    () -> outRef.set(drainBounded(started.getInputStream(), maxStdoutBytes)));
            stderrThread = Thread.ofVirtual().start(
                    () -> drainBounded(started.getErrorStream(), DEFAULT_MAX_STDERR_BYTES));
            if (!started.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                terminateAndReap(started);
                interruptThreads(stdoutThread, stderrThread);
                return new Outcome(-1, "", true);
            }
            stdoutThread.join(1_000L);
            stderrThread.join(1_000L);
            return new Outcome(started.exitValue(), new String(outRef.get(), StandardCharsets.UTF_8), false);
        } catch (IOException ex) {
            terminateAndReap(proc);
            interruptThreads(stdoutThread, stderrThread);
            return new Outcome(-1, "", false);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            terminateAndReap(proc);
            interruptThreads(stdoutThread, stderrThread);
            return new Outcome(-1, "", true);
        } finally {
            closeStreamsAndReapIfAlive(proc);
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

    private static void terminateAndReap(@Nullable Process proc) {
        if (proc == null) {
            return;
        }
        proc.destroyForcibly();
        try {
            proc.waitFor(REAP_WAIT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void interruptThreads(@Nullable Thread t1, @Nullable Thread t2) {
        if (t1 != null) {
            t1.interrupt();
        }
        if (t2 != null) {
            t2.interrupt();
        }
    }

    private static void closeStreamsAndReapIfAlive(@Nullable Process proc) {
        if (proc == null) {
            return;
        }
        if (proc.isAlive()) {
            terminateAndReap(proc);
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
