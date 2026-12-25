package com.shaft.doctor.ai;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CalibratedDecisionTriageClientTest {

    @Test
    void disabledConfigAbstainsWithoutNetworkCall() {
        CalibratedDecisionTriageClient.TriageConfig cfg = new CalibratedDecisionTriageClient.TriageConfig(
                false, URI.create("http://127.0.0.1:1/decide"), "AIzaSyFakeKey1234567890",
                Duration.ofSeconds(1), Duration.ofSeconds(1), 0.70d);
        CalibratedDecisionTriageClient.TriageVerdict verdict =
                CalibratedDecisionTriageClient.classifyHttp("NoSuchElementException", cfg);
        assertTrue(verdict.abstained());
        assertEquals(CalibratedDecisionTriageClient.TriageChoice.UNCLASSIFIED_REVIEW_REQUIRED, verdict.choice());
        assertTrue(verdict.diagnostic().contains("AI_TRIAGE_DISABLED"));

        CalibratedDecisionTriageClient.TriageConfig missingKey = new CalibratedDecisionTriageClient.TriageConfig(
                true, URI.create("http://127.0.0.1:1/decide"), " ",
                Duration.ZERO, Duration.ZERO, Double.NaN);
        assertTrue(CalibratedDecisionTriageClient.classifyHttp("err", missingKey).abstained());
        assertEquals("shaft.doctor.ai.enabled", CalibratedDecisionTriageClient.AI_ENABLED_PROPERTY);
        assertEquals(0.70d, CalibratedDecisionTriageClient.DEFAULT_MIN_CONFIDENCE, 1e-6);
        assertEquals(25L * 1024L * 1024L, CalibratedDecisionTriageClient.MAX_INLINE_VIDEO_BYTES);
        assertEquals("", CalibratedDecisionTriageClient.scrubSecrets(null));
        assertFalse(CalibratedDecisionTriageClient.scrubSecrets("Bearer tok123 Basic dXNlcjpwYXNz AIzaSyKey9876543210").contains("dXNlcjpwYXNz"));
        String quotedScrub = CalibratedDecisionTriageClient.scrubSecrets("{\"api_key\":\"super secret with spaces 123\"}");
        assertFalse(quotedScrub.contains("super secret with spaces 123"));

        CalibratedDecisionTriageClient.TriageConfig defaultProps = CalibratedDecisionTriageClient.fromSystemProperties();
        assertFalse(defaultProps.enabled());

        CalibratedDecisionTriageClient.TriageConfig badScheme = new CalibratedDecisionTriageClient.TriageConfig(
                true, URI.create("file:///etc/passwd"), "k", Duration.ofSeconds(1), Duration.ofSeconds(1), 0.70d);
        assertTrue(CalibratedDecisionTriageClient.classifyHttp("err", badScheme).diagnostic().contains("http or https"));

        CalibratedDecisionTriageClient.TriageConfig queryLeak = new CalibratedDecisionTriageClient.TriageConfig(
                true, URI.create("https://example.org/decide?key=secret"), "k",
                Duration.ofSeconds(1), Duration.ofSeconds(1), 0.70d);
        assertTrue(CalibratedDecisionTriageClient.classifyHttp("err", queryLeak).diagnostic().contains("query string"));

        CalibratedDecisionTriageClient.TriageConfig fragLeak = new CalibratedDecisionTriageClient.TriageConfig(
                true, URI.create("https://example.org/decide#frag"), "k",
                Duration.ofSeconds(1), Duration.ofSeconds(1), 0.70d);
        assertTrue(CalibratedDecisionTriageClient.classifyHttp("err", fragLeak).diagnostic().contains("fragments"));

        CalibratedDecisionTriageClient.TriageConfig userInfoLeak = new CalibratedDecisionTriageClient.TriageConfig(
                true, URI.create("https://user:pass@example.org/decide"), "k",
                Duration.ofSeconds(1), Duration.ofSeconds(1), 0.70d);
        assertTrue(CalibratedDecisionTriageClient.classifyHttp("err", userInfoLeak).diagnostic().contains("userinfo"));
    }

    @Test
    void classifiesCalibratedProbabilitiesAbstainsLowConfidenceAndScrubsErrors() throws Exception {
        AtomicReference<String> seenHeader = new AtomicReference<>();
        AtomicReference<String> mode = new AtomicReference<>("ok");
        CountDownLatch releaseSlow = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/decide", exchange -> {
            seenHeader.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            int status;
            String body;
            String currentMode = String.valueOf(mode.get());
            switch (currentMode) {
                case "low" -> {
                    status = 200;
                    body = "{\"scores\":{\"PRODUCT_DEFECT\":0.42,\"LOCATOR_DRIFT\":0.39,\"ENVIRONMENT_TIMING_FLAKE\":0.19}}";
                }
                case "401" -> {
                    status = 401;
                    body = "Unauthorized for AIzaSySecretLeak999999999 Bearer tok_secret_xyz";
                }
                case "429" -> {
                    status = 429;
                    body = "Quota exceeded {\"api_key\":\"my_secret_val\"} literal=CustomKey98765";
                }
                case "oversized" -> {
                    status = 200;
                    body = "A".repeat(CalibratedDecisionTriageClient.MAX_RESPONSE_BYTES + 128);
                }
                case "ok_with_token_field" -> {
                    status = 200;
                    body = "{\"next_page_token\":\"abc123\",\"scores\":{\"PRODUCT_DEFECT\":0.05,\"LOCATOR_DRIFT\":0.91,\"ENVIRONMENT_TIMING_FLAKE\":0.03,\"VISUAL_RENDER_SHIFT\":0.01},\"confidence\":0.90}";
                }
                case "malformed_200_secret" -> {
                    status = 200;
                    body = "{bad CustomKey98765";
                }
                case "500" -> {
                    status = 500;
                    body = "Internal failure";
                }
                case "timeout" -> {
                    try {
                        releaseSlow.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    status = 200;
                    body = "{}";
                }
                default -> {
                    status = 200;
                    body = "{\"scores\":{\"PRODUCT_DEFECT\":0.05,\"LOCATOR_DRIFT\":0.91,\"ENVIRONMENT_TIMING_FLAKE\":0.03,\"VISUAL_RENDER_SHIFT\":0.01},\"confidence\":0.90}";
                }
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        try {
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/decide");
            CalibratedDecisionTriageClient.TriageConfig cfg = new CalibratedDecisionTriageClient.TriageConfig(
                    true, uri, "CustomKey98765",
                    Duration.ofSeconds(2), Duration.ofSeconds(2), 0.70d);

            CalibratedDecisionTriageClient.TriageVerdict ok =
                    CalibratedDecisionTriageClient.classifyHttp("element #submit not found", cfg);
            assertFalse(ok.abstained());
            assertEquals(CalibratedDecisionTriageClient.TriageChoice.LOCATOR_DRIFT, ok.choice());
            assertEquals(0.90d, ok.confidence(), 0.001d);
            assertEquals("CustomKey98765", seenHeader.get());

            mode.set("ok_with_token_field");
            CalibratedDecisionTriageClient.TriageVerdict withTokenField =
                    CalibratedDecisionTriageClient.classifyHttp("element #submit not found", cfg);
            assertFalse(withTokenField.abstained());
            assertEquals(CalibratedDecisionTriageClient.TriageChoice.LOCATOR_DRIFT, withTokenField.choice());

            CalibratedDecisionTriageClient.TriageConfig shortKeyOkCfg = new CalibratedDecisionTriageClient.TriageConfig(
                    true, uri, "s", Duration.ofSeconds(2), Duration.ofSeconds(2), 0.70d);
            CalibratedDecisionTriageClient.TriageVerdict shortKeyOk =
                    CalibratedDecisionTriageClient.classifyHttp("element #submit not found", shortKeyOkCfg);
            assertFalse(shortKeyOk.abstained());
            assertEquals(CalibratedDecisionTriageClient.TriageChoice.LOCATOR_DRIFT, shortKeyOk.choice());

            mode.set("malformed_200_secret");
            CalibratedDecisionTriageClient.TriageVerdict malformed200 =
                    CalibratedDecisionTriageClient.classifyHttp("bad json", cfg);
            assertTrue(malformed200.abstained());
            assertTrue(malformed200.diagnostic().contains("PARSE_ERROR"));
            assertFalse(malformed200.diagnostic().contains("CustomKey98765"));

            mode.set("low");
            CalibratedDecisionTriageClient.TriageVerdict low =
                    CalibratedDecisionTriageClient.classifyHttp("ambiguous trace", cfg);
            assertTrue(low.abstained());
            assertEquals(CalibratedDecisionTriageClient.TriageChoice.UNCLASSIFIED_REVIEW_REQUIRED, low.choice());

            mode.set("401");
            CalibratedDecisionTriageClient.TriageConfig shortKeyCfg = new CalibratedDecisionTriageClient.TriageConfig(
                    true, uri, "A", Duration.ofSeconds(2), Duration.ofSeconds(2), 0.70d);
            CalibratedDecisionTriageClient.TriageVerdict authErr =
                    CalibratedDecisionTriageClient.classifyHttp("err", shortKeyCfg);
            assertTrue(authErr.abstained());
            assertTrue(authErr.diagnostic().contains("AUTH_UNAUTHORIZED"));
            assertFalse(authErr.diagnostic().contains("AIzaSySecretLeak999999999"));
            assertFalse(authErr.diagnostic().contains("tok_secret_xyz"));

            mode.set("429");
            CalibratedDecisionTriageClient.TriageVerdict rateErr =
                    CalibratedDecisionTriageClient.classifyHttp("err", cfg);
            assertTrue(rateErr.diagnostic().contains("RATE_LIMITED"));
            assertFalse(rateErr.diagnostic().contains("my_secret_val"));
            assertFalse(rateErr.diagnostic().contains("CustomKey98765"));

            mode.set("oversized");
            CalibratedDecisionTriageClient.TriageVerdict tooBig =
                    CalibratedDecisionTriageClient.classifyHttp("err", cfg);
            assertTrue(tooBig.abstained());
            assertTrue(tooBig.diagnostic().contains("NETWORK_OR_TIMEOUT_ERROR"));

            mode.set("500");
            assertTrue(CalibratedDecisionTriageClient.classifyHttp("err", cfg)
                    .diagnostic().contains("UPSTREAM_SERVER_ERROR"));

            mode.set("timeout");
            CalibratedDecisionTriageClient.TriageConfig shortTimeout = new CalibratedDecisionTriageClient.TriageConfig(
                    true, uri, "AIzaSyTestHeaderOnly12345",
                    Duration.ofSeconds(1), Duration.ofMillis(80), 0.70d);
            CalibratedDecisionTriageClient.TriageVerdict timedOut =
                    CalibratedDecisionTriageClient.classifyHttp("slow", shortTimeout);
            assertTrue(timedOut.abstained());
            assertTrue(timedOut.diagnostic().contains("NETWORK_OR_TIMEOUT_ERROR"));
        } finally {
            releaseSlow.countDown();
            server.stop(0);
        }
    }

    @Test
    void plansFailureTailClipCliAndErrorClassification() {
        List<String> cli = CalibratedDecisionTriageClient.buildCliCommand(Path.of("evidence.json"));
        assertTrue(cli.contains("gemini-api"));
        assertTrue(cli.contains("--jq"));

        CalibratedDecisionTriageClient.FailureTailClipPlan small = CalibratedDecisionTriageClient.planFailureTailClip(
                Path.of("in.mp4"), Path.of("out.mp4"), 45.0d, 15.0d, 10_000_000L);
        assertFalse(small.trimRequired());
        assertTrue(small.ffmpegCommand().isEmpty());
        assertEquals(30.0d, small.startSeconds(), 0.001d);

        CalibratedDecisionTriageClient.FailureTailClipPlan large = CalibratedDecisionTriageClient.planFailureTailClip(
                Path.of("in.mp4"), Path.of("out.mp4"), 12.0d, 20.0d, 30_000_000L);
        assertTrue(large.trimRequired());
        assertEquals(0.0d, large.startSeconds(), 0.001d);
        assertEquals(12.0d, large.durationSeconds(), 0.001d);
        assertTrue(large.ffmpegCommand().contains("-protocol_whitelist"));
        assertTrue(large.ffmpegCommand().contains("file"));
        assertTrue(large.ffmpegCommand().contains("yuv420p"));
        IllegalArgumentException protoEx = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> CalibratedDecisionTriageClient.planFailureTailClip(
                        Path.of("http://evil.example/a.mp4"), Path.of("out.mp4"), 10.0d, 5.0d, 30_000_000L));
        assertTrue(protoEx.getMessage().contains("Protocol-prefixed"));

        assertTrue(CalibratedDecisionTriageClient.classifyHttpError(400, "").contains("BAD_REQUEST"));
        assertTrue(CalibratedDecisionTriageClient.classifyHttpError(403, "").contains("AUTH_FORBIDDEN"));
        assertTrue(CalibratedDecisionTriageClient.classifyHttpError(404, "").contains("ENDPOINT_NOT_FOUND"));
        assertTrue(CalibratedDecisionTriageClient.classifyHttpError(408, "").contains("REQUEST_TIMEOUT"));
        assertTrue(CalibratedDecisionTriageClient.parseDecisionJson("", 0.7).abstained());
        assertTrue(CalibratedDecisionTriageClient.parseDecisionJson("{invalid", 0.7).abstained());
        assertTrue(CalibratedDecisionTriageClient.parseDecisionJson("{\"scores\":{}}", 0.7).abstained());
    }
}
