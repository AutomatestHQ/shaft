package com.shaft.dashboard.server;

import com.shaft.dashboard.config.BrandPack;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.internal.DashboardProcessStreamer.LogEntry;
import com.shaft.dashboard.reporting.AllureBrander;
import com.shaft.dashboard.results.ResultInspector;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Shared HTTP serialization, static asset, brand asset, attachment, and SSE helpers
 * for the dashboard HTTP server.
 */
final class ApiRouteSupport {

    static final String WEB_RESOURCE_ROOT = "/com/shaft/dashboard/web";

    static final class PayloadTooLargeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PayloadTooLargeException(String message) {
            super(message);
        }
    }

    private ApiRouteSupport() {
        throw new IllegalStateException("Utility class");
    }

    static @Nullable String normalizeStaticPath(@Nullable String rawPath) {
        String path = (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath)) ? "/index.html" : rawPath;
        if (path.contains("..") || path.contains("\\") || path.indexOf('\0') >= 0) {
            return null;
        }
        return path;
    }

    static void serveStaticResource(HttpExchange ex, String path, String sessionToken) throws IOException {
        serveStaticResource(ex, path, sessionToken, "loopback");
    }

    static void serveStaticResource(
            HttpExchange ex, String path, String sessionToken, String authMode) throws IOException {
        serveStaticResource(ex, path, sessionToken, authMode, null);
    }

    static void serveStaticResource(
            HttpExchange ex,
            String path,
            String sessionToken,
            String authMode,
            @Nullable BrandPack brand) throws IOException {
        if ("/favicon.ico".equals(path)) {
            if (brand != null && (brand.faviconPath() != null || brand.logoPath() != null)) {
                serveBrandFavicon(ex, brand);
                return;
            }
            sendText(ex, 404, "text/plain", "Not Found");
            return;
        }
        String effectivePath = path;
        String resource = WEB_RESOURCE_ROOT + effectivePath;
        try (InputStream is = ApiRouteSupport.class.getResourceAsStream(resource)) {
            if (is == null) {
                sendText(ex, 404, "text/plain", "Not Found");
                return;
            }
            byte[] bytes = is.readAllBytes();
            boolean isIndex = "/index.html".equals(effectivePath);
            if (isIndex) {
                String html = new String(bytes, StandardCharsets.UTF_8)
                        .replace("{{SHAFT_TOKEN}}", sessionToken)
                        .replace("{{SHAFT_AUTH_MODE}}", authMode);
                bytes = html.getBytes(StandardCharsets.UTF_8);
            }
            Headers h = ex.getResponseHeaders();
            h.set("Content-Type", contentType(effectivePath));
            SecurityGuard.applyStandardHeaders(h, isIndex);
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    static void serveBrandLogo(HttpExchange ex, BrandPack brand) throws IOException {
        serveBrandLogo(ex, brand, null);
    }

    static void serveBrandLogo(HttpExchange ex, BrandPack brand, @Nullable String mode) throws IOException {
        boolean darkRequested = "dark".equalsIgnoreCase(mode);
        Path logo = (darkRequested && brand.darkLogoPath() != null) ? brand.darkLogoPath() : brand.logoPath();
        String mime = (darkRequested && brand.darkLogoPath() != null) ? brand.darkLogoMimeType() : brand.logoMimeType();
        serveBrandBinaryAsset(ex, logo, mime, "No custom brand logo configured");
    }

    static void serveBrandFavicon(HttpExchange ex, BrandPack brand) throws IOException {
        Path icon = brand.faviconPath() != null ? brand.faviconPath() : brand.logoPath();
        String mime = brand.faviconPath() != null ? brand.faviconMimeType() : brand.logoMimeType();
        serveBrandBinaryAsset(ex, icon, mime, "No custom brand favicon configured");
    }

    private static void serveBrandBinaryAsset(
            HttpExchange ex, @Nullable Path asset, @Nullable String mime, String missingMsg) throws IOException {
        if (asset == null || mime == null || !Files.isRegularFile(asset) || Files.isSymbolicLink(asset)) {
            sendJson(ex, 404, Map.of("error", missingMsg));
            return;
        }
        long size = Files.size(asset);
        if (size > SecurityGuard.MAX_ATTACHMENT_IMAGE_BYTES) {
            sendJson(ex, 413, Map.of("error", "Brand asset exceeds 25 MB limit"));
            return;
        }
        Headers h = ex.getResponseHeaders();
        SecurityGuard.applySandboxImageHeaders(h);
        h.set("Content-Type", mime);
        ex.sendResponseHeaders(200, size);
        try (InputStream is = Files.newInputStream(asset); OutputStream os = ex.getResponseBody()) {
            is.transferTo(os);
        }
    }

    static void serveAllureReportZip(
            HttpExchange ex, Path repoRoot, @Nullable String archiveFolder, @Nullable Path themeConfigPath)
            throws IOException {
        Path tempZip = Files.createTempFile("shaft-allure-http-", ".zip");
        try {
            long size;
            try (OutputStream os = Files.newOutputStream(tempZip)) {
                size = AllureBrander.writeReportArchiveZip(
                        repoRoot, archiveFolder, os, AllureBrander.MAX_EXPORT_ZIP_BYTES, themeConfigPath);
            }
            String safeSource = (archiveFolder == null || archiveFolder.isBlank())
                    ? "current"
                    : archiveFolder.trim().replaceAll("[^A-Za-z0-9._-]", "_");
            if (safeSource.isEmpty()) {
                safeSource = "current";
            }
            Headers h = ex.getResponseHeaders();
            SecurityGuard.applyStandardHeaders(h, false);
            h.set("Content-Type", "application/zip");
            h.set("Content-Disposition", "attachment; filename=\"allure-report-" + safeSource + ".zip\"");
            h.set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, size);
            try (InputStream is = Files.newInputStream(tempZip); OutputStream os = ex.getResponseBody()) {
                is.transferTo(os);
            }
        } finally {
            Files.deleteIfExists(tempZip);
        }
    }

    static void serveAttachment(HttpExchange ex, ResultInspector.AttachmentFile att) throws IOException {
        Headers h = ex.getResponseHeaders();
        SecurityGuard.applySandboxImageHeaders(h);
        long size = Files.size(att.path());
        if (att.isImage()) {
            if (size > SecurityGuard.MAX_ATTACHMENT_IMAGE_BYTES) {
                sendJson(ex, 413, Map.of("error", "Image attachment exceeds 25 MB limit"));
                return;
            }
            h.set("Content-Type", att.contentType());
            ex.sendResponseHeaders(200, size);
            try (InputStream is = Files.newInputStream(att.path()); OutputStream os = ex.getResponseBody()) {
                is.transferTo(os);
            }
            return;
        }
        sendTextAttachment(ex, h, att, size);
    }

    private static void sendTextAttachment(
            HttpExchange ex, Headers h, ResultInspector.AttachmentFile att, long size) throws IOException {
        byte[] buf = new byte[SecurityGuard.MAX_ATTACHMENT_TEXT_BYTES + 1];
        int totalRead = 0;
        try (InputStream is = Files.newInputStream(att.path())) {
            while (totalRead < buf.length) {
                int n = is.read(buf, totalRead, buf.length - totalRead);
                if (n < 0) {
                    break;
                }
                totalRead += n;
            }
        }
        boolean truncated = totalRead > SecurityGuard.MAX_ATTACHMENT_TEXT_BYTES;
        int len = Math.min(totalRead, SecurityGuard.MAX_ATTACHMENT_TEXT_BYTES);
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        CharBuffer cb = dec.decode(ByteBuffer.wrap(buf, 0, len));
        String text = cb.toString();
        if (truncated) {
            h.set("X-Attachment-Truncated", "true");
            text = text + "\n\n--- [Preview truncated at 128 KB; full size: " + (size / 1024) + " KB] ---\n";
        }
        byte[] outBytes = text.getBytes(StandardCharsets.UTF_8);
        h.set("Content-Type", att.contentType());
        ex.sendResponseHeaders(200, outBytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(outBytes);
        }
    }

    static void serveAllureReportHtml(
            HttpExchange ex, Path repoRoot, ResultInspector resultInspector) throws IOException {
        Path html = resultInspector.findExistingAllureHtml();
        if (html == null || !Files.isRegularFile(html) || Files.isSymbolicLink(html)) {
            sendText(ex, 404, "text/plain", "No Allure report found yet");
            return;
        }
        Path realRoot = repoRoot.toRealPath();
        Path realHtml = html.toRealPath();
        if (!realHtml.startsWith(realRoot)) {
            sendText(ex, 403, "text/plain", "Forbidden report path");
            return;
        }
        byte[] bytes = Files.readAllBytes(realHtml);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", "text/html; charset=utf-8");
        SecurityGuard.applyStandardHeaders(h, false);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    static void streamSse(
            HttpExchange ex,
            @Nullable String query,
            DashboardProcessStreamer streamer,
            BooleanSupplier serverRunning) throws IOException {
        long afterSeq = resolveSseAfterSeq(ex, query);
        Headers h = ex.getResponseHeaders();
        SecurityGuard.applyStandardHeaders(h, false);
        h.set("Content-Type", "text/event-stream; charset=utf-8");
        h.set("Cache-Control", "no-cache");
        h.set("Connection", "keep-alive");
        ex.sendResponseHeaders(200, 0);

        BlockingQueue<LogEntry> queue = new LinkedBlockingQueue<>(500);
        java.util.concurrent.atomic.AtomicLong queueDropped = new java.util.concurrent.atomic.AtomicLong(0L);
        Consumer<LogEntry> listener = entry -> enqueueSseEntry(queue, entry, queueDropped);
        streamer.addListener(listener);
        try (OutputStream os = ex.getResponseBody()) {
            long lastSentSeq = writeInitialSseBacklog(os, streamer, afterSeq);
            drainLiveSseLoop(os, queue, queueDropped, serverRunning, lastSentSeq);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // Client disconnected from SSE stream.
        } finally {
            streamer.removeListener(listener);
        }
    }

    private static long resolveSseAfterSeq(HttpExchange ex, @Nullable String query) {
        Map<String, String> qp = parseQueryParams(query);
        long afterSeq = parseLongParam(qp.get("after"), -1L);
        return afterSeq >= 0L ? afterSeq : parseLongParam(ex.getRequestHeaders().getFirst("Last-Event-ID"), 0L);
    }

    private static void enqueueSseEntry(
            BlockingQueue<LogEntry> queue, LogEntry entry, java.util.concurrent.atomic.AtomicLong queueDropped) {
        if (!queue.offer(entry)) {
            if (queue.poll() != null) {
                queueDropped.incrementAndGet();
            }
            if (!queue.offer(entry)) {
                queueDropped.incrementAndGet();
            }
        }
    }

    private static long writeInitialSseBacklog(
            OutputStream os, DashboardProcessStreamer streamer, long afterSeq) throws IOException {
        os.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
        DashboardProcessStreamer.LogSlice snapshot = streamer.snapshotAfter(afterSeq);
        long oldestSeq = snapshot.oldestAvailableSeq();
        if (afterSeq > 0L && oldestSeq > afterSeq + 1L) {
            writeSseGap(os, oldestSeq - afterSeq - 1L, oldestSeq);
        }
        long lastSentSeq = afterSeq;
        for (LogEntry existing : snapshot.entries()) {
            writeSseEntry(os, existing);
            lastSentSeq = Math.max(lastSentSeq, existing.seq());
        }
        os.flush();
        return lastSentSeq;
    }

    private static void drainLiveSseLoop(
            OutputStream os,
            BlockingQueue<LogEntry> queue,
            java.util.concurrent.atomic.AtomicLong queueDropped,
            BooleanSupplier serverRunning,
            long initialLastSentSeq) throws IOException, InterruptedException {
        long lastSentSeq = initialLastSentSeq;
        long keepaliveDeadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (serverRunning.getAsBoolean()) {
            LogEntry next = queue.poll(500, TimeUnit.MILLISECONDS);
            if (next == null) {
                keepaliveDeadlineNanos = maybeWriteKeepalive(os, serverRunning, keepaliveDeadlineNanos);
            } else if (next.seq() > lastSentSeq) {
                long dropped = queueDropped.getAndSet(0L);
                if (dropped > 0L) {
                    writeSseGap(os, dropped, next.seq());
                }
                writeSseEntry(os, next);
                lastSentSeq = next.seq();
                os.flush();
                keepaliveDeadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            }
        }
    }

    private static long maybeWriteKeepalive(
            OutputStream os, BooleanSupplier serverRunning, long deadlineNanos) throws IOException {
        if (serverRunning.getAsBoolean() && System.nanoTime() - deadlineNanos >= 0) {
            os.write(": keepalive\n\n".getBytes(StandardCharsets.UTF_8));
            os.flush();
            return System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        }
        return deadlineNanos;
    }

    private static void writeSseGap(OutputStream os, long droppedCount, long oldestAvailableSeq) throws IOException {
        String gapFrame = "event: gap\ndata: "
                + DashboardJson.stringify(Map.of(
                        "droppedCount", droppedCount,
                        "oldestAvailableSeq", oldestAvailableSeq))
                + "\n\n";
        os.write(gapFrame.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeSseEntry(OutputStream os, LogEntry entry) throws IOException {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("seq", entry.seq());
        data.put("line", entry.line());
        if (entry.eventType() != null) {
            data.put("eventType", entry.eventType());
        }
        if (entry.taskId() != null) {
            data.put("taskId", entry.taskId());
        }
        if (entry.taskName() != null) {
            data.put("taskName", entry.taskName());
        }
        if (entry.taskKind() != null) {
            data.put("taskKind", entry.taskKind());
        }
        if (entry.taskStatus() != null) {
            data.put("taskStatus", entry.taskStatus());
        }
        String payload = "id: " + entry.seq() + "\ndata: " + DashboardJson.stringify(data) + "\n\n";
        os.write(payload.getBytes(StandardCharsets.UTF_8));
    }

    static Map<String, Object> readJsonBody(HttpExchange ex) throws IOException {
        byte[] buf = new byte[SecurityGuard.MAX_JSON_BODY_BYTES + 1];
        int total = 0;
        try (InputStream in = ex.getRequestBody()) {
            while (total < buf.length) {
                int n = in.read(buf, total, buf.length - total);
                if (n < 0) {
                    break;
                }
                total += n;
            }
        }
        if (total > SecurityGuard.MAX_JSON_BODY_BYTES) {
            throw new PayloadTooLargeException("JSON request body exceeds 1 MB limit");
        }
        return DashboardJson.parseObject(new String(buf, 0, total, StandardCharsets.UTF_8));
    }

    static Map<String, String> parseQueryParams(@Nullable String rawQuery) {
        Map<String, String> map = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&", -1)) {
            if (pair.isEmpty()) {
                continue;
            }
            int idx = pair.indexOf('=');
            String key = idx >= 0 ? pair.substring(0, idx) : pair;
            String val = idx >= 0 ? pair.substring(idx + 1) : "";
            map.put(URLDecoder.decode(key, StandardCharsets.UTF_8), URLDecoder.decode(val, StandardCharsets.UTF_8));
        }
        return map;
    }

    static int parseIntParam(@Nullable String val, int fallback) {
        if (val == null || val.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static long parseLongParam(@Nullable String val, long fallback) {
        if (val == null || val.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(val.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = DashboardJson.stringify(payload).getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", "application/json; charset=utf-8");
        SecurityGuard.applyStandardHeaders(h, false);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    static void sendText(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", contentType + "; charset=utf-8");
        SecurityGuard.applyStandardHeaders(h, false);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String contentType(String path) {
        if (path.endsWith(".html")) {
            return "text/html; charset=utf-8";
        }
        if (path.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (path.endsWith(".js")) {
            return "application/javascript; charset=utf-8";
        }
        if (path.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (path.endsWith(".png")) {
            return "image/png";
        }
        if (path.endsWith(".jpg") || path.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (path.endsWith(".webp")) {
            return "image/webp";
        }
        return "application/octet-stream";
    }
}
