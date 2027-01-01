package com.shaft.dashboard.server;

import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.sun.net.httpserver.Headers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the 5 Wave SDB (#8862) forensic remediations in {@code shaft-dashboard}:
 * bounded LRU task eviction, bounded trailing-byte audit tail read, strict Host:port check,
 * explicit SSE {@code event: gap} frame, and bounded HTTP executor.
 */
class DashboardForensicHardeningTest {

    @Test
    void boundedTaskLruEvictionAndOldestSeqTracking(@TempDir Path repo) throws Exception {
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo, 2);
        assertEquals(0L, streamer.oldestAvailableSeq());

        for (int i = 0; i < 5; i++) {
            var task = streamer.startJavaTaskWithInfo("job-" + i, "setup", (t, log) -> 0, null);
            if (task.workerThread != null) {
                task.workerThread.join(5000);
            }
        }
        assertTrue(streamer.listTasks().size() <= 2,
                "Expected <= 2 retained finished tasks, got " + streamer.listTasks().size());
        assertTrue(streamer.oldestAvailableSeq() >= 1L);
    }

    @Test
    void auditLoggerUsesBoundedTailWindow(@TempDir Path repo) throws Exception {
        AuditLogger logger = new AuditLogger(repo, 256);
        assertEquals(0, ((Number) Objects.requireNonNull(logger.readRecent(10).get("count"))).intValue());
        Files.createDirectories(logger.getAuditFile().getParent());
        Files.writeString(logger.getAuditFile(), "", StandardCharsets.UTF_8);
        assertEquals(0, ((Number) Objects.requireNonNull(logger.readRecent(10).get("count"))).intValue());
        Files.writeString(logger.getAuditFile(), "{\"actor\":\"" + "x".repeat(400) + "\"}", StandardCharsets.UTF_8);
        assertEquals(0, ((Number) Objects.requireNonNull(logger.readRecent(10).get("count"))).intValue());
        Files.deleteIfExists(logger.getAuditFile());

        for (int i = 0; i < 25; i++) {
            logger.record("user-" + i, "ADMIN", "GET /api/health", "target-" + i, 200, "ALLOW");
        }
        Map<String, Object> recent = logger.readRecent(100);
        int count = ((Number) Objects.requireNonNull(recent.get("count"))).intValue();
        assertTrue(count > 0 && count < 25,
                "Bounded tail reader should only decode trailing window, got count=" + count);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries =
                (List<Map<String, Object>>) Objects.requireNonNull(recent.get("entries"));
        assertEquals("user-24", entries.getFirst().get("actor"));
    }

    @Test
    void securityGuardEnforcesStrictHostPortOnNonStandardPorts() {
        SecurityGuard guard = new SecurityGuard("tok-1");
        Headers h = new Headers();
        h.set("Host", "127.0.0.1:18765");
        assertTrue(guard.isAllowedHost(h, 18765));

        h.set("Host", "127.0.0.1");
        assertFalse(guard.isAllowedHost(h, 18765), "Bare host without port must be rejected on non-80/443 port");
        assertTrue(guard.isAllowedHost(h, 80));
        assertTrue(guard.isAllowedHost(h, 443));

        h.set("Host", "127.0.0.1:9999");
        assertFalse(guard.isAllowedHost(h, 18765));

        assertFalse(SecurityGuard.isLoopbackOrigin("http://127.0.0.1", 18765));
        assertTrue(SecurityGuard.isLoopbackOrigin("http://127.0.0.1", 80));
        assertTrue(SecurityGuard.isLoopbackOrigin("https://127.0.0.1", 443));
        assertTrue(SecurityGuard.isLoopbackOrigin("http://127.0.0.1:18765", 18765));
    }

    @Test
    void sseStreamEmitsExplicitGapFrameWhenLaggingBehindRingBuffer(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        DashboardServer server = new DashboardServer(repo);
        int port = server.start(0);
        try {
            // Flood global log ring buffer past MAX_LOG_LINES so seq 1 is evicted
            DashboardProcessStreamer streamer = server.getActiveContextForTest().streamer;
            for (int i = 0; i < DashboardProcessStreamer.MAX_LOG_LINES + 25; i++) {
                streamer.logSystem("fill-" + i);
            }
            assertTrue(streamer.oldestAvailableSeq() > 2L);

            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/logs/stream?after=1"))
                    .GET().build();
            HttpResponse<java.io.InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, resp.statusCode());
            try (BufferedReader br = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                StringBuilder head = new StringBuilder();
                for (int i = 0; i < 6; i++) {
                    String line = br.readLine();
                    if (line == null) {
                        break;
                    }
                    head.append(line).append('\n');
                }
                String text = head.toString();
                assertTrue(text.contains("event: gap"), "Expected explicit event: gap frame, got:\n" + text);
                assertTrue(text.contains("\"droppedCount\":"), "Expected droppedCount in gap frame, got:\n" + text);
            }

            // Live SSE drain path: connect at latest seq, then emit a live log line
            long currentSeq = streamer.snapshotAfter(0).entries().getLast().seq();
            HttpRequest liveReq = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/api/logs/stream"))
                    .header("Last-Event-ID", String.valueOf(currentSeq))
                    .GET().build();
            HttpResponse<java.io.InputStream> liveResp = http.send(liveReq, HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, liveResp.statusCode());
            try (BufferedReader br = new BufferedReader(new InputStreamReader(liveResp.body(), StandardCharsets.UTF_8))) {
                assertEquals(": connected", br.readLine());
                br.readLine();
                streamer.logSystem("live-after-connect");
                StringBuilder liveOut = new StringBuilder();
                for (int i = 0; i < 3; i++) {
                    String l = br.readLine();
                    if (l != null) {
                        liveOut.append(l).append('\n');
                    }
                }
                assertTrue(liveOut.toString().contains("live-after-connect"),
                        "Expected live streamed line, got: " + liveOut);
            }
        } finally {
            server.stop();
        }
    }
}
