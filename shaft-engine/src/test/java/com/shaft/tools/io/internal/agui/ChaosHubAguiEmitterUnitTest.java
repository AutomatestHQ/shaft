package com.shaft.tools.io.internal.agui;

import com.shaft.driver.SHAFT;
import com.shaft.properties.internal.Properties;
import com.sun.net.httpserver.HttpServer;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Default-off, INV-03, and fail-open coverage for the ChaosHub AG-UI emitter.
 */
public class ChaosHubAguiEmitterUnitTest {

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        ChaosHubAguiEmitter.resetForTests();
        Properties.clearForCurrentThread();
    }

    @Test
    public void defaultOffAllocatesNoNetworkResources() {
        SHAFT.Properties.flags.set().chaosHubAguiEnabled(false);
        ChaosHubAguiEmitter.runStarted();
        ChaosHubAguiEmitter.stepStarted("login");
        ChaosHubAguiEmitter.stepFinished("login");
        ChaosHubAguiEmitter.stageBlastRadius(10, 4, 2, "scip", 1, 5L);
        ChaosHubAguiEmitter.autoHeal("LoginTest.java:42", "<html>secret-dom</html>", "#healed", 0.9);
        ChaosHubAguiEmitter.runFinished();
        Assert.assertFalse(ChaosHubAguiEmitter.enabled());
        Assert.assertEquals(ChaosHubAguiEmitter.allocationCount(), 0);
        Assert.assertFalse(ChaosHubAguiEmitter.hasRunIdOnCurrentThread());
    }

    @Test
    public void inv03SanitizerDropsSourceLocationAndDom() {
        Map<String, Object> value = ChaosHubAguiSanitizer.autoHealValue(
                "run-1", "main", "LoginTest.java:42",
                "<html><body>password=hunter2</body></html>", "#user",
                "self-heal", 0.8, 0.1, 1, false, 12);
        String json = ChaosHubAguiEmitter.toJson(Map.of(
                "type", "CUSTOM",
                "name", "chaoshub:shaft_autoheal",
                "value", value));
        Assert.assertFalse(json.contains("LoginTest.java:42"), json);
        Assert.assertFalse(json.contains("<html>"), json);
        Assert.assertFalse(json.contains("secret-dom"), json);
        Assert.assertFalse(json.contains("password=hunter2"), json);
        Assert.assertTrue(json.contains("originalLocatorHash"), json);
        Assert.assertTrue(json.contains("healedLocatorHash"), json);
        Assert.assertTrue(json.contains("\"type\":\"CUSTOM\""), json);
        Assert.assertTrue(json.contains("\"name\":\"chaoshub:shaft_autoheal\""), json);
        Assert.assertTrue(json.contains("healingStrategy"), json);
        Assert.assertTrue(json.contains("confidenceScore"), json);
        Assert.assertTrue(json.contains("runId"), json);
        Assert.assertTrue(json.contains("threadId"), json);
        Assert.assertTrue(json.contains("stepName"), json);
    }

    @Test
    public void enabledWithBlankEndpointDoesNotAllocate() {
        SHAFT.Properties.flags.set().chaosHubAguiEnabled(true).chaosHubAguiEndpoint("  ");
        ChaosHubAguiEmitter.runStarted();
        ChaosHubAguiEmitter.runFinished();
        ChaosHubAguiEmitter.stepStarted("login");
        ChaosHubAguiEmitter.stepFinished("login");
        Assert.assertTrue(ChaosHubAguiEmitter.enabled());
        Assert.assertEquals(ChaosHubAguiEmitter.allocationCount(), 0);
    }

    @Test
    public void sanitizerBlankInputsAndJsonEscapesStaySafe() {
        Assert.assertEquals(ChaosHubAguiSanitizer.hash(null), "");
        Assert.assertEquals(ChaosHubAguiSanitizer.hash("  "), "");
        Assert.assertEquals(ChaosHubAguiSanitizer.scrub(null), "");
        Assert.assertEquals(ChaosHubAguiSanitizer.scrub(" "), "");
        Assert.assertFalse(ChaosHubAguiSanitizer.hash("locator").isBlank());
        String json = ChaosHubAguiEmitter.toJson(Map.of(
                "missing", "",
                "flag", true,
                "count", 2,
                "note", "say \"hi\" \\ path"));
        Assert.assertTrue(json.contains("\"flag\":true"), json);
        Assert.assertTrue(json.contains("\"count\":2"), json);
        Assert.assertTrue(json.contains("\\\""), json);
        Assert.assertTrue(json.contains("\\\\"), json);
        String nullJson = ChaosHubAguiEmitter.toJson(java.util.Collections.singletonMap("empty", null));
        Assert.assertTrue(nullJson.contains("\"empty\":null"), nullJson);
    }

    @Test
    public void enabledEmitterPostsLifecycleAndHealEvents() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/agui", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            SHAFT.Properties.flags.set()
                    .chaosHubAguiEnabled(true)
                    .chaosHubAguiEndpoint("http://127.0.0.1:" + server.getAddress().getPort() + "/agui");
            ChaosHubAguiEmitter.runStarted();
            ChaosHubAguiEmitter.stepStarted("checkout");
            ChaosHubAguiEmitter.autoHeal("Pay.java:9", "#old", "#new", 0.7);
            ChaosHubAguiEmitter.stepFinished("checkout");
            ChaosHubAguiEmitter.runFinished();
            long deadline = System.currentTimeMillis() + 2_000;
            while (hits.get() < 5 && System.currentTimeMillis() < deadline) {
                Thread.sleep(25);
            }
            Assert.assertTrue(hits.get() >= 5, "expected lifecycle posts, hits=" + hits.get());
            Assert.assertTrue(ChaosHubAguiEmitter.allocationCount() >= 1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void http5xxFailsOpen() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/agui", exchange -> {
            hits.incrementAndGet();
            byte[] body = "nope".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            SHAFT.Properties.flags.set()
                    .chaosHubAguiEnabled(true)
                    .chaosHubAguiEndpoint("http://127.0.0.1:" + server.getAddress().getPort() + "/agui");
            ChaosHubAguiEmitter.runStarted();
            Thread.sleep(250);
            Assert.assertTrue(ChaosHubAguiEmitter.enabled());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void inv03ScrubsBearerTokensEmailPiiAndControlCharsAndEmitsBlastRadius() throws Exception {
        String scrubbed = ChaosHubAguiSanitizer.scrub(
                "user alice@example.com Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig "
                        + "Authorization: Basic dXNlcjpzZWNyZXQ= password=\"hunter 2\" LoginTest.java:19 <b>dom</b>");
        Assert.assertFalse(scrubbed.contains("alice@example.com"), scrubbed);
        Assert.assertFalse(scrubbed.contains("eyJhbGciOiJIUzI1NiJ9"), scrubbed);
        Assert.assertFalse(scrubbed.contains("dXNlcjpzZWNyZXQ="), scrubbed);
        Assert.assertFalse(scrubbed.contains("hunter 2"), scrubbed);
        Assert.assertFalse(scrubbed.contains("LoginTest.java:19"), scrubbed);
        Assert.assertFalse(scrubbed.contains("<b>"), scrubbed);

        String escapedJson = ChaosHubAguiEmitter.toJson(Map.of(
                "msg", "line1\nline2\r\t\u0007end",
                "nan", Double.NaN,
                "inf", Float.POSITIVE_INFINITY));
        Assert.assertTrue(escapedJson.contains("\\n"), escapedJson);
        Assert.assertTrue(escapedJson.contains("\\r"), escapedJson);
        Assert.assertTrue(escapedJson.contains("\\t"), escapedJson);
        Assert.assertTrue(escapedJson.contains("\\u0007"), escapedJson);
        Assert.assertTrue(escapedJson.contains("\"nan\":null"), escapedJson);
        Assert.assertTrue(escapedJson.contains("\"inf\":null"), escapedJson);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        StringBuilder captured = new StringBuilder();
        java.util.concurrent.CountDownLatch received = new java.util.concurrent.CountDownLatch(4);
        server.createContext("/agui", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            synchronized (captured) {
                captured.append(new String(body, StandardCharsets.UTF_8)).append('\n');
            }
            received.countDown();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            SHAFT.Properties.flags.set()
                    .chaosHubAguiEnabled(true)
                    .chaosHubAguiEndpoint("http://127.0.0.1:" + server.getAddress().getPort() + "/agui");
            com.shaft.tools.io.internal.ExecutionSummaryReport.recordHealedLocator(
                    "CheckoutTest.java:77", "#old-pay", "#new-pay", 0.94, 14, 5, 3, "scip");
            ChaosHubAguiEmitter.stageBlastRadius(9, 4, 2, "scip", 2, 40L);
            com.shaft.tools.io.internal.ExecutionSummaryReport.recordHealedLocator(
                    "CheckoutTest.java:78", "#old-btn", "#new-btn", 0.88);
            com.shaft.tools.io.internal.ExecutionSummaryReport.recordHealedLocator(
                    "CheckoutTest.java:79", "#old-next", "#new-next", 0.88);
            ChaosHubAguiEmitter.stageBlastRadius(22, 6, 4, "scip", 2, 50L);
            ChaosHubAguiEmitter.clearStagedBlastRadius();
            com.shaft.tools.io.internal.ExecutionSummaryReport.recordHealedLocator(
                    "CheckoutTest.java:80", "#old-cleared", "#new-cleared", 0.88);
            com.shaft.tools.io.internal.ExecutionSummaryReport.recordHealedLocator(
                    "CheckoutTest.java:81", "", "#new-btn", 0.88);
            Assert.assertTrue(received.await(2, java.util.concurrent.TimeUnit.SECONDS), "expected AG-UI POSTs");
            String sent = captured.toString();
            Assert.assertTrue(sent.contains("\"impactedTestCount\":14"), sent);
            Assert.assertTrue(sent.contains("\"directCallersCount\":5"), sent);
            Assert.assertTrue(sent.contains("\"blastRadiusDepth\":3"), sent);
            Assert.assertTrue(sent.contains("\"graphProvenance\":\"scip\""), sent);
            Assert.assertTrue(sent.contains("\"impactedTestCount\":9"), sent);
            Assert.assertTrue(sent.contains("\"impactedTestCount\":1"), sent);
            Assert.assertFalse(sent.contains("\"impactedTestCount\":22"), sent);
            Assert.assertFalse(sent.contains("CheckoutTest.java:77"), sent);
            ChaosHubAguiEmitter.runFinished();
            Assert.assertFalse(ChaosHubAguiEmitter.hasRunIdOnCurrentThread());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void sanitizerHandlesLeadingAtStackedAtAndLinearLargeInput() {
        String leadingAt = ChaosHubAguiSanitizer.scrub("@" + "Tag contact alice@example.com now");
        Assert.assertFalse(leadingAt.contains("alice@example.com"), leadingAt);
        Assert.assertTrue(leadingAt.contains("@" + "Tag"), leadingAt);

        String stackedAt = ChaosHubAguiSanitizer.scrub("x@y.com@z.org");
        Assert.assertFalse(stackedAt.contains("x@y.com"), stackedAt);

        String adversarial = "a@b".repeat(33_333);
        long startNanos = System.nanoTime();
        String result = ChaosHubAguiSanitizer.scrub(adversarial);
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        Assert.assertEquals(result.length(), adversarial.length());
        Assert.assertTrue(elapsedMs < 500L, "stripEmails took too long: " + elapsedMs + "ms");
    }
}
