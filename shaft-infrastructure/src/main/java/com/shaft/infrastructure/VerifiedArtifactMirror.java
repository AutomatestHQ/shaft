package com.shaft.infrastructure;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.StandardSocketOptions;
import java.net.URI;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Ephemeral loopback-only HTTP mirror for already verified setup artifacts. */
final class VerifiedArtifactMirror implements AutoCloseable {
    private static final int MAXIMUM_HTTP_LINE_BYTES = 8 * 1024;
    private static final int MAXIMUM_HTTP_HEADERS = 100;
    private final ServerSocketChannel server;
    private final int localPort;
    private final ExecutorService executor;
    private final Map<String, Path> artifacts;
    private final AtomicBoolean closed = new AtomicBoolean();

    private VerifiedArtifactMirror(
            ServerSocketChannel server, int localPort, ExecutorService executor, Map<String, Path> artifacts) {
        this.server = server;
        this.localPort = localPort;
        this.executor = executor;
        this.artifacts = artifacts;
    }

    static VerifiedArtifactMirror open(Map<String, Path> artifacts) throws IOException {
        Objects.requireNonNull(artifacts, "artifacts");
        Map<String, Path> verified = new LinkedHashMap<>();
        for (Map.Entry<String, Path> entry : artifacts.entrySet()) {
            String requestPath = Objects.requireNonNull(entry.getKey(), "request path");
            if (!requestPath.startsWith("/") || requestPath.contains("%") || requestPath.contains("?")
                    || requestPath.contains("#") || requestPath.contains("..")) {
                throw new IllegalArgumentException("Unsafe artifact mirror request path: " + requestPath);
            }
            Path file = Objects.requireNonNull(entry.getValue(), "artifact path").toAbsolutePath().normalize();
            VerifiedArtifactStore.requireUnlinkedAncestors(file);
            if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Verified artifact mirror input is not a regular file: " + file);
            }
            if (verified.put(requestPath, file) != null) {
                throw new IllegalArgumentException("Duplicate artifact mirror request path: " + requestPath);
            }
        }
        if (verified.isEmpty()) throw new IllegalArgumentException("Artifact mirror must not be empty.");

        InetAddress loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        return openWithChannel(Map.copyOf(verified), ServerSocketChannel.open(), loopback, () ->
                Executors.newSingleThreadExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "shaft-playwright-artifact-mirror");
                    thread.setDaemon(true);
                    return thread;
                }));
    }

    static VerifiedArtifactMirror openWithChannel(
            Map<String, Path> verified,
            ServerSocketChannel server,
            InetAddress loopback,
            Supplier<ExecutorService> executorFactory) throws IOException {
        try {
            server.setOption(StandardSocketOptions.SO_REUSEADDR, true);
            server.bind(new InetSocketAddress(loopback, 0));
            int localPort = ((InetSocketAddress) server.getLocalAddress()).getPort();
            ExecutorService executor = executorFactory.get();
            VerifiedArtifactMirror mirror = new VerifiedArtifactMirror(server, localPort, executor, verified);
            try {
                executor.execute(mirror::serve);
            } catch (Throwable failure) {
                executor.shutdownNow();
                throw failure;
            }
            return mirror;
        } catch (Throwable failure) {
            try {
                server.close();
            } catch (IOException suppressed) {
                failure.addSuppressed(suppressed);
            }
            throw failure;
        }
    }

    URI baseUri() {
        return URI.create("http://127.0.0.1:" + localPort);
    }

    private void serve() {
        while (!closed.get()) {
            try (SocketChannel channel = server.accept();
                 Socket connection = channel.socket()) {
                connection.setSoTimeout(30_000);
                handle(connection);
            } catch (IOException failure) {
                if (!closed.get()) throw new IllegalStateException("Playwright artifact mirror request failed.", failure);
            }
        }
    }

    private void handle(Socket connection) throws IOException {
        try (BufferedInputStream input = new BufferedInputStream(connection.getInputStream());
             BufferedOutputStream output = new BufferedOutputStream(connection.getOutputStream())) {
            handle(input, output);
        }
    }

    private void handle(BufferedInputStream input, BufferedOutputStream output) throws IOException {
        String[] request = readRequest(input);
        if (request == null) {
            respond(output, 400, null);
            return;
        }
        if (!readHeaders(input)) {
            respond(output, 431, null);
            return;
        }
        if (!"GET".equals(request[0])) {
            respond(output, 405, null);
            return;
        }
        Path artifact = requestedArtifact(request[1]);
        if (artifact == null) {
            respond(output, 404, null);
            return;
        }
        VerifiedArtifactStore.requireUnlinkedAncestors(artifact);
        if (!Files.isRegularFile(artifact, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            respond(output, 404, null);
            return;
        }
        respond(output, 200, artifact);
    }

    private static String[] readRequest(BufferedInputStream input) throws IOException {
        String[] request = readLine(input).split(" ", 3);
        return request.length == 3 && request[2].startsWith("HTTP/1.") ? request : null;
    }

    private static boolean readHeaders(BufferedInputStream input) throws IOException {
        int headerCount = 0;
        while (!readLine(input).isEmpty()) {
            headerCount++;
            if (headerCount > MAXIMUM_HTTP_HEADERS) return false;
        }
        return true;
    }

    private Path requestedArtifact(String requestTarget) {
        try {
            URI target = URI.create(requestTarget);
            if (target.getRawQuery() != null || target.getRawFragment() != null
                    || target.getRawPath() == null || target.getRawPath().contains("%")) return null;
            return artifacts.get(canonicalRequestPath(target));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static String readLine(BufferedInputStream input) throws IOException {
        byte[] line = new byte[MAXIMUM_HTTP_LINE_BYTES];
        int length = 0;
        while (length < line.length) {
            int value = input.read();
            if (value < 0) throw new IOException("Unexpected end of HTTP request.");
            if (value == '\n') {
                if (length > 0 && line[length - 1] == '\r') length--;
                return new String(line, 0, length, StandardCharsets.US_ASCII);
            }
            line[length++] = (byte) value;
        }
        throw new IOException("Playwright artifact mirror HTTP line is too long.");
    }

    private static void respond(BufferedOutputStream output, int status, Path artifact) throws IOException {
        long size = artifact == null ? 0 : Files.size(artifact);
        String reason = switch (status) {
            case 200 -> "OK";
            case 400 -> "Bad Request";
            case 405 -> "Method Not Allowed";
            case 431 -> "Request Header Fields Too Large";
            default -> "Not Found";
        };
        String headers = "HTTP/1.1 " + status + ' ' + reason + "\r\nContent-Length: " + size
                + "\r\nConnection: close\r\n" + (artifact == null ? "" :
                "Content-Type: application/octet-stream\r\nCache-Control: no-store\r\n") + "\r\n";
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
        if (artifact != null) {
            try (var file = Files.newInputStream(artifact)) {
                file.transferTo(output);
            }
        }
        output.flush();
    }

    static String canonicalRequestPath(URI request) {
        String rawPath = request.getRawPath();
        if (request.getScheme() == null && request.getRawAuthority() != null) {
            rawPath = '/' + request.getRawAuthority() + rawPath;
        }
        if (rawPath.startsWith("//") && !rawPath.startsWith("///")) return rawPath.substring(1);
        return rawPath;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try {
            server.close();
        } catch (IOException ignored) {
            // Closing an already failed ephemeral mirror is best-effort.
        }
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Playwright artifact mirror did not stop after close.");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while stopping Playwright artifact mirror.", interrupted);
        }
    }
}
