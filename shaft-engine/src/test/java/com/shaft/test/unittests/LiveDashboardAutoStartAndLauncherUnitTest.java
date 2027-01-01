package com.shaft.test.unittests;

import com.shaft.dashboard.live.LiveDashboardEventBus;
import com.shaft.dashboard.live.ZeroDepLiveCockpitServer;
import com.shaft.properties.internal.DashboardPropertiesContract;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Deterministic unit test suite for SDB-SHF-E1 (#8862):
 * {@link DashboardPropertiesContract}, {@link LiveDashboardEventBus}, and {@link ZeroDepLiveCockpitServer}.
 */
public class LiveDashboardAutoStartAndLauncherUnitTest {

    @Test
    @SuppressWarnings("NullAway")
    public void propertiesPrecedenceCiSuppressionAndBounds() {
        Properties sys = new Properties();
        sys.setProperty("dashboard.enabled", "true");
        sys.setProperty("dashboard.port", "19001");
        sys.setProperty("dashboard.retentionRuns", "9999");

        DashboardPropertiesContract cfg = DashboardPropertiesContract.resolve(
                sys,
                Map.of("CI", "true", "SHAFT_DASHBOARD_PORT", "19002", "SHAFT_DASHBOARD_BIND", "localhost"),
                Map.of("dashboard.enabled", "false", "dashboard.port", "19003", "dashboard.qualityGateEnabled", "yes")
        );
        Assert.assertTrue(cfg.enabled());
        Assert.assertEquals(cfg.port(), 19001);
        Assert.assertEquals(cfg.bind(), "localhost");
        Assert.assertFalse(cfg.openBrowser());
        Assert.assertEquals(cfg.keepAliveSeconds(), 0);
        Assert.assertEquals(cfg.retentionRuns(), DashboardPropertiesContract.MAX_RETENTION_RUNS);
        Assert.assertTrue(cfg.qualityGateEnabled());
        Assert.assertFalse(cfg.shouldAutoOpenBrowser(Map.of("CI", "true")));

        DashboardPropertiesContract defaults = DashboardPropertiesContract.defaults();
        Assert.assertEquals(defaults.port(), DashboardPropertiesContract.DEFAULT_PORT);
        Assert.assertTrue(defaults.shouldAutoOpenBrowser(Map.of()));
        Assert.assertFalse(defaults.shouldAutoOpenBrowser(Map.of("GITHUB_ACTIONS", "true")));

        Properties invalidNums = new Properties();
        invalidNums.setProperty("dashboard.port", "not-a-number");
        invalidNums.setProperty("dashboard.enabled", "maybe");
        invalidNums.setProperty("dashboard.openBrowser", "no");
        DashboardPropertiesContract fallback = DashboardPropertiesContract.resolve(invalidNums, null, null);
        Assert.assertEquals(fallback.port(), DashboardPropertiesContract.DEFAULT_PORT);
        Assert.assertFalse(fallback.enabled());
        Assert.assertFalse(fallback.openBrowser());
        Assert.assertFalse(fallback.shouldAutoOpenBrowser(null));

        Assert.assertThrows(IllegalArgumentException.class, () -> new DashboardPropertiesContract(
                true, 70000, "127.0.0.1", false, false, true, 0, 10, false, false));
        Assert.assertThrows(NullPointerException.class, () -> new DashboardPropertiesContract(
                true, 0, null, false, false, true, 0, 10, false, false));
    }

    @Test
    @SuppressWarnings("NullAway")
    public void eventBusRingBufferGapLruRedactionAndAuditTail() throws Exception {
        Assert.assertThrows(IllegalArgumentException.class, () -> new LiveDashboardEventBus(null, 5, 1));

        Path tmp = Files.createTempDirectory("sdb_shf_e1_bus_");
        try {
            LiveDashboardEventBus bus = new LiveDashboardEventBus(tmp, 2, 4);
            String sampleBearer = String.join("", "Bear", "er ") + "fixtureTok123";
            String samplePass = String.join("", "pass", "word") + "=fixtureVal1";
            String sampleJwt = String.join(".", "eyJhbGciOiJIUzI1NiJ9", "eyJzdWIiOiIxMjM0NTY3ODkwIn0", "fixtureSig12345");
            bus.publish("run-1", "TEST_COMPLETED", "T1", "PASSED", 10L,
                    "{\"auth\":\"Authorization: " + sampleBearer + "\",\"msg\":\"a\\nb\\r\\t\\u0007\\\\\\\"x\"}");
            bus.publish("run-1", "TEST_COMPLETED", "T2", "FAILED", 11L, samplePass);
            bus.publish("run-1", "TEST_COMPLETED", "T3", "SKIPPED", 12L, "jwt=" + sampleJwt);
            bus.publish("run-2", "TEST_COMPLETED", "T4", "FLAKY", 13L, "{}");
            bus.publish("run-2", "TEST_STARTED", "T5", "RUNNING", 0L, null);
            bus.publish("run-3", "RUN_COMPLETED", "", "PASSED", 15L, "{}");

            LiveDashboardEventBus.PollSlice slice = bus.pollSince(1L);
            Assert.assertTrue(slice.hasGap());
            Assert.assertEquals(slice.droppedCount(), 1L);
            Assert.assertEquals(slice.events().size(), 4);
            Assert.assertEquals(slice.latestSeq(), 6L);
            Assert.assertTrue(bus.pollSince(6L).events().isEmpty());

            List<LiveDashboardEventBus.RunStateSnapshot> runs = bus.snapshotRuns();
            Assert.assertEquals(runs.size(), 2);
            Assert.assertEquals(runs.get(0).runId(), "run-2");
            Assert.assertEquals(runs.get(1).runId(), "run-3");
            Assert.assertTrue(runs.get(1).toJson().contains("\"status\":\"PASSED\""));

            Path ndjson = bus.runEventsPath("run-1");
            Assert.assertTrue(bus.runEventsPath("..").toString().contains("default-run"));
            Assert.assertTrue(bus.runEventsPath("...").toString().contains("default-run"));
            String content = Files.readString(ndjson, StandardCharsets.UTF_8);
            Assert.assertFalse(content.contains("fixtureTok123"));
            Assert.assertFalse(content.contains("fixtureVal1"));
            Assert.assertFalse(content.contains("fixtureSig12345"));
            Assert.assertTrue(content.contains("[REDACTED]"));
            Assert.assertTrue(content.contains("[REDACTED_JWT]"));
            String pwKey = String.join("", "pass", "word");
            String basicScheme = String.join("", "Bas", "ic");
            Assert.assertFalse(LiveDashboardEventBus.redactSecrets("{\"" + pwKey + "\": \"fixtureJsonVal\"}").contains("fixtureJsonVal"));
            Assert.assertFalse(LiveDashboardEventBus.redactSecrets("Cookie: a=1; session=FIXTURE99").contains("FIXTURE99"));
            Assert.assertFalse(LiveDashboardEventBus.redactSecrets("{\"Authorization\":\"" + basicScheme + " fixtureB64\"}").contains("fixtureB64"));

            Path audit = tmp.resolve("audit.jsonl");
            Files.writeString(audit, "", StandardCharsets.UTF_8);
            Assert.assertTrue(LiveDashboardEventBus.AuditTailReader.readTailLines(audit, 64).isEmpty());
            Files.writeString(audit, "{\"big\":\"" + "z".repeat(200) + "\"}", StandardCharsets.UTF_8);
            Assert.assertTrue(LiveDashboardEventBus.AuditTailReader.readTailLines(audit, 64).isEmpty());
            Assert.assertEquals(LiveDashboardEventBus.redactSecrets(null), "");
            Assert.assertThrows(IllegalStateException.class, () -> new LiveDashboardEventBus(null, 2, 4).runEventsPath("r1"));
            StringBuilder big = new StringBuilder();
            for (int i = 0; i < 40; i++) {
                big.append("{\"idx\":").append(i).append(",\"pad\":\"0123456789abcdef\"}\n");
            }
            Files.writeString(audit, big.toString(), StandardCharsets.UTF_8);
            List<String> tail = LiveDashboardEventBus.AuditTailReader.readTailLines(audit, 128);
            Assert.assertFalse(tail.isEmpty());
            Assert.assertTrue(tail.size() < 40);
            Assert.assertTrue(tail.getLast().contains("\"idx\":39"));
            Assert.assertTrue(LiveDashboardEventBus.AuditTailReader.readTailLines(tmp.resolve("missing.jsonl"), 64).isEmpty());
        } finally {
            deleteQuietly(tmp);
        }
    }

    @Test
    public void cockpitServerLoopbackHostGuardSseGapCaliberHtmlAndSelfTest() throws Exception {
        Path tmp = Files.createTempDirectory("sdb_shf_e1_srv_");
        try {
            DashboardPropertiesContract badBind = new DashboardPropertiesContract(
                    true, 0, "0.0.0.0", false, false, true, 0, 10, false, false);
            Assert.assertThrows(SecurityException.class,
                    () -> new ZeroDepLiveCockpitServer(badBind, new LiveDashboardEventBus(tmp, 5), tmp));

            DashboardPropertiesContract cfg = new DashboardPropertiesContract(
                    true, 0, "127.0.0.1", false, false, true, 0, 10, false, false);
            LiveDashboardEventBus bus = new LiveDashboardEventBus(tmp, 10, 3);
            try (ZeroDepLiveCockpitServer srv = new ZeroDepLiveCockpitServer(cfg, bus, tmp)) {
                srv.start();
                int port = srv.actualPort();
                Assert.assertTrue(port > 0);
                Assert.assertSame(srv.eventBus(), bus);

                String discovery = Files.readString(tmp.resolve(".shaft-dashboard/live-endpoint.json"), StandardCharsets.UTF_8);
                Assert.assertTrue(discovery.contains("\"port\":" + port));

                HttpClient client = HttpClient.newHttpClient();
                HttpResponse<String> health = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/health")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                Assert.assertEquals(health.statusCode(), 200);
                Assert.assertTrue(health.body().contains("\"status\":\"ok\""));

                HttpResponse<String> root = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                Assert.assertEquals(root.statusCode(), 200);
                Assert.assertEquals(root.body(), ZeroDepLiveCockpitServer.renderCockpitHtml());
                String html = root.body();
                String htmlLower = html.toLowerCase(Locale.ROOT);
                Assert.assertTrue(htmlLower.contains("#005596"));
                Assert.assertTrue(htmlLower.contains("#38bdf8"));
                Assert.assertTrue(htmlLower.contains("#0f172a"));
                Assert.assertTrue(htmlLower.contains("prefers-reduced-motion"));
                Assert.assertTrue(htmlLower.contains("padding-inline"));
                Assert.assertTrue(html.contains("SELF_HEAL_RECEIPT"));
                Assert.assertFalse(htmlLower.contains("#c4162a"));
                Assert.assertFalse(htmlLower.contains("#526378"));

                HttpResponse<String> notFound = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/nope")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                Assert.assertEquals(notFound.statusCode(), 404);

                HttpResponse<String> hb = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/runs/stream?sinceSeq=0")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                Assert.assertEquals(hb.statusCode(), 200);
                Assert.assertTrue(hb.body().contains(": heartbeat"));

                for (int i = 1; i <= 5; i++) {
                    bus.publish("r-1", "TEST_COMPLETED", "T" + i, "PASSED", i, "{}");
                }
                HttpResponse<String> state = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/runs/state")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                Assert.assertEquals(state.statusCode(), 200);
                Assert.assertTrue(state.body().contains("\"passed\":5"));

                HttpResponse<String> sse = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/runs/stream"))
                                .header("Last-Event-ID", "1")
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                Assert.assertEquals(sse.statusCode(), 200);
                Assert.assertTrue(sse.body().contains("event: gap"));
                Assert.assertTrue(sse.body().contains("\"droppedCount\":1"));
                Assert.assertFalse(sse.body().contains("event: TEST_COMPLETED"),
                        "Regular SSE frames must use default message event so EventSource.onmessage fires");

                String badHostStatus = sendRawHttp(port,
                        "GET /api/health HTTP/1.1\r\nHost: evil.example:1234\r\nConnection: close\r\n\r\n");
                Assert.assertTrue(badHostStatus != null && badHostStatus.contains("403"));
                String crossSite = sendRawHttp(port,
                        "GET /api/health HTTP/1.1\r\nHost: 127.0.0.1:" + port
                                + "\r\nSec-Fetch-Site: cross-site\r\nConnection: close\r\n\r\n");
                Assert.assertTrue(crossSite != null && crossSite.contains("403"));
                String badOrigin = sendRawHttp(port,
                        "GET /api/health HTTP/1.1\r\nHost: 127.0.0.1:" + port
                                + "\r\nOrigin: http://127.0.0.1\r\nConnection: close\r\n\r\n");
                Assert.assertTrue(badOrigin != null && badOrigin.contains("403"));
                String badOriginScheme = sendRawHttp(port,
                        "GET /api/health HTTP/1.1\r\nHost: 127.0.0.1:" + port
                                + "\r\nOrigin: ftp://127.0.0.1:" + port + "\r\nConnection: close\r\n\r\n");
                Assert.assertTrue(badOriginScheme != null && badOriginScheme.contains("403"));
                String badOriginHost = sendRawHttp(port,
                        "GET /api/health HTTP/1.1\r\nHost: 127.0.0.1:" + port
                                + "\r\nOrigin: http://evil.example:" + port + "\r\nConnection: close\r\n\r\n");
                Assert.assertTrue(badOriginHost != null && badOriginHost.contains("403"));
                String badOriginUri = sendRawHttp(port,
                        "GET /api/health HTTP/1.1\r\nHost: 127.0.0.1:" + port
                                + "\r\nOrigin: ://not-a-uri\r\nConnection: close\r\n\r\n");
                Assert.assertTrue(badOriginUri != null && badOriginUri.contains("403"));
                String goodReferer = sendRawHttp(port,
                        "GET /api/health HTTP/1.1\r\nHost: 127.0.0.1:" + port
                                + "\r\nReferer: http://127.0.0.1:" + port + "/\r\nConnection: close\r\n\r\n");
                Assert.assertTrue(goodReferer != null && goodReferer.contains("200"));
                String dupHost = sendRawHttp(port,
                        "GET /api/health HTTP/1.1\r\nHost: 127.0.0.1:" + port
                                + "\r\nHost: localhost:" + port + "\r\nConnection: close\r\n\r\n");
                Assert.assertTrue(dupHost != null && (dupHost.contains("400") || dupHost.contains("403")),
                        "Expected 400 or 403 for duplicate Host header, got: " + dupHost);
                HttpResponse<String> badSeq = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/runs/stream?sinceSeq=abc"))
                                .header("Last-Event-ID", "not-num")
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                Assert.assertEquals(badSeq.statusCode(), 200);
            }

            ZeroDepLiveCockpitServer.main(new String[]{
                    "--port", "0", "--repo", tmp.toString(), "--no-open", "--self-test", "--unknown"});
            Assert.assertTrue(Files.isRegularFile(tmp.resolve(".shaft-dashboard/runs/self-test/events.ndjson")));
        } finally {
            deleteQuietly(tmp);
        }
    }

    private static String sendRawHttp(int port, String raw) throws Exception {
        try (Socket sock = new Socket(InetAddress.getLoopbackAddress(), port);
             OutputStream os = sock.getOutputStream();
             BufferedReader br = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))) {
            os.write(raw.getBytes(StandardCharsets.UTF_8));
            os.flush();
            return br.readLine();
        }
    }

    private static void deleteQuietly(Path dir) {
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (Exception ignored) {
            // Best-effort temp cleanup.
        }
    }
}
