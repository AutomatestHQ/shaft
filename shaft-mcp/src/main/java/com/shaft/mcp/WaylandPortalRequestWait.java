package com.shaft.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Waits for an XDG portal {@code Request.Response} after a method returns an async handle.
 * Subscribe before the portal call so a fast Response is not missed.
 */
final class WaylandPortalRequestWait {
    private WaylandPortalRequestWait() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Starts a session-bus monitor for portal {@code Request.Response} signals.
     *
     * @param runner process runner
     * @param workingDirectory working directory
     * @param environment process environment
     * @return an open subscription, or a closed no-op when the monitor cannot start
     */
    static Subscription subscribe(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment) {
        try {
            Process process = runner.start(List.of(
                    "gdbus", "monitor", "--session",
                    "--dest", "org.freedesktop.portal.Desktop"), workingDirectory, environment);
            return new Subscription(process);
        } catch (RuntimeException exception) {
            return Subscription.unavailable();
        }
    }

    /**
     * Resolves a session handle from an immediate reply or a later portal Response.
     *
     * @param runner process runner
     * @param workingDirectory working directory
     * @param environment process environment
     * @param callStdout CreateSession stdout
     * @param timeout wait budget
     * @param subscription monitor started before the portal call, or {@code null}
     * @return session object path, or empty when the portal stays unavailable
     */
    static Optional<String> sessionHandle(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String callStdout,
            Duration timeout,
            Subscription subscription) {
        Optional<String> immediate = LinuxDisplayServerBridge.portalHandle(callStdout, "/session/");
        if (immediate.isPresent()) {
            return immediate;
        }
        Optional<String> request = LinuxDisplayServerBridge.portalHandle(callStdout, "/request/");
        if (request.isEmpty()) {
            return Optional.empty();
        }
        return resolveSession(runner, workingDirectory, environment, callStdout, timeout, subscription).handle();
    }

    /**
     * Resolves a session handle and keeps the portal evidence used for restore-token parsing.
     *
     * @param runner process runner
     * @param workingDirectory working directory
     * @param environment process environment
     * @param callStdout CreateSession stdout
     * @param timeout wait budget
     * @param subscription monitor started before the portal call, or {@code null}
     * @return session handle plus the reply and Response text
     */
    static ResolvedSession resolveSession(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String callStdout,
            Duration timeout,
            Subscription subscription) {
        Optional<String> immediate = LinuxDisplayServerBridge.portalHandle(callStdout, "/session/");
        if (immediate.isPresent()) {
            return new ResolvedSession(immediate, callStdout == null ? "" : callStdout);
        }
        Optional<String> request = LinuxDisplayServerBridge.portalHandle(callStdout, "/request/");
        if (request.isEmpty()) {
            return new ResolvedSession(Optional.empty(), callStdout == null ? "" : callStdout);
        }
        String response = await(runner, workingDirectory, environment, request.get(), timeout, subscription);
        String evidence = (callStdout == null ? "" : callStdout) + "\n" + response;
        if (!responseSucceeded(response)) {
            return new ResolvedSession(Optional.empty(), evidence);
        }
        return new ResolvedSession(LinuxDisplayServerBridge.portalHandle(response, "/session/"), evidence);
    }

    /**
     * Session handle resolved from a portal call, plus the text that may carry {@code restore_token}.
     *
     * @param handle session object path
     * @param evidence CreateSession reply and portal Response text
     */
    record ResolvedSession(Optional<String> handle, String evidence) {
    }

    /**
     * Reports whether a portal call completed, waiting when the reply is an async Request handle.
     *
     * @param runner process runner
     * @param workingDirectory working directory
     * @param environment process environment
     * @param callStdout method-call stdout
     * @param timeout wait budget
     * @param subscription monitor started before the portal call, or {@code null}
     * @return {@code true} when the call succeeded without a pending Request, or the Response code is 0
     */
    static boolean callCompleted(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String callStdout,
            Duration timeout,
            Subscription subscription) {
        Optional<String> request = LinuxDisplayServerBridge.portalHandle(callStdout, "/request/");
        if (request.isEmpty()) {
            return true;
        }
        return responseSucceeded(await(
                runner, workingDirectory, environment, request.get(), timeout, subscription));
    }

    static boolean responseSucceeded(String monitorStdout) {
        if (monitorStdout == null || !monitorStdout.contains("Response")) {
            return false;
        }
        return monitorStdout.contains("uint32 0")
                || monitorStdout.contains("(0,")
                || monitorStdout.contains("(uint32 0");
    }

    private static String await(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String requestPath,
            Duration timeout,
            Subscription subscription) {
        if (subscription != null && subscription.alive()) {
            return subscription.readUntilResponse(requestPath, timeout);
        }
        return monitor(runner, workingDirectory, environment, requestPath, timeout);
    }

    private static String monitor(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String requestPath,
            Duration timeout) {
        Process process;
        try {
            process = runner.start(List.of(
                    "gdbus", "monitor", "--session",
                    "--dest", "org.freedesktop.portal.Desktop",
                    "--object-path", requestPath), workingDirectory, environment);
        } catch (RuntimeException exception) {
            return "";
        }
        try {
            return readUntilResponse(process, requestPath, timeout);
        } finally {
            process.destroy();
        }
    }

    private static String readUntilResponse(Process process, String requestPath, Duration timeout) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(timeout.toMillis(), 1));
        StringBuilder collected = new StringBuilder();
        try (InputStream stdout = process.getInputStream()) {
            byte[] buffer = new byte[512];
            while (System.nanoTime() < deadline) {
                if (stdout.available() > 0) {
                    int read = stdout.read(buffer);
                    if (read < 0) {
                        break;
                    }
                    collected.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
                    if (matched(collected, requestPath)) {
                        break;
                    }
                } else if (!process.isAlive()) {
                    int read = stdout.read(buffer);
                    if (read < 0) {
                        break;
                    }
                    if (read > 0) {
                        collected.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
                    }
                } else {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            if (!process.isAlive()) {
                byte[] rest = stdout.readAllBytes();
                if (rest.length > 0) {
                    collected.append(new String(rest, StandardCharsets.UTF_8));
                }
            }
        } catch (IOException ignored) {
            return collected.toString();
        }
        return collected.toString();
    }

    private static boolean matched(StringBuilder collected, String requestPath) {
        String text = collected.toString();
        if (!text.contains("Response")) {
            return false;
        }
        if (requestPath == null || requestPath.isBlank() || text.contains(requestPath)) {
            return true;
        }
        return !text.contains("/request/");
    }

    /**
     * Open {@code gdbus monitor} process, or a no-op when subscribe failed.
     */
    static final class Subscription implements AutoCloseable {
        private final Process process;

        private Subscription(Process process) {
            this.process = process;
        }

        static Subscription unavailable() {
            return new Subscription(null);
        }

        boolean alive() {
            return process != null;
        }

        String readUntilResponse(String requestPath, Duration timeout) {
            if (process == null) {
                return "";
            }
            return WaylandPortalRequestWait.readUntilResponse(process, requestPath, timeout);
        }

        @Override
        public void close() {
            if (process != null) {
                process.destroy();
            }
        }
    }
}
