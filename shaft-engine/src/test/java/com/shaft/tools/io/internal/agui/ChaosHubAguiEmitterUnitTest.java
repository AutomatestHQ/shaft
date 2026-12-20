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
        ChaosHubAguiEmitter.autoHeal("LoginTest.java:42", "<html>secret-dom</html>", "#healed", 0.9);
        Assert.assertFalse(ChaosHubAguiEmitter.enabled());
        Assert.assertEquals(ChaosHubAguiEmitter.allocationCount(), 0);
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
}
