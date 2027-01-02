package com.shaft.driver.internal.DriverFactory;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.appium.java_client.AppiumDriver;
import org.mockito.Mockito;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WrapsDriver;
import org.openqa.selenium.remote.HttpCommandExecutor;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.remote.SessionId;
import org.openqa.selenium.remote.service.DriverCommandExecutor;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import javax.annotation.Nullable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Test(singleThreaded = true)
public class RemoteSessionShutdownHookUnitTest {
    @Nullable
    private HttpServer server;
    private String baseUrl = "";
    private List<RecordedRequest> recordedRequests = new CopyOnWriteArrayList<>();
    private AtomicBoolean blockResponse = new AtomicBoolean(false);
    private CountDownLatch releaseSlowResponse = new CountDownLatch(1);

    private record RecordedRequest(String method, String path, String authorization) {
    }

    @BeforeMethod(alwaysRun = true)
    public void setUp() throws IOException {
        RemoteSessionShutdownHook.resetForTests();
        recordedRequests = new CopyOnWriteArrayList<>();
        blockResponse = new AtomicBoolean(false);
        releaseSlowResponse = new CountDownLatch(1);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handleRequest);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/wd/hub";
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        releaseSlowResponse.countDown();
        RemoteSessionShutdownHook.resetForTests();
        if (server != null) {
            server.stop(0);
        }
    }

    @Test(description = "#8957: owned RemoteWebDriver session receives DELETE /session/<id> on shutdown")
    public void registeredOwnedRemoteSessionIsDeletedOnShutdown() {
        RemoteWebDriver owned = mockRemoteDriver("sess-owned-1", null);
        RemoteSessionShutdownHook.register(owned, baseUrl);
        Assert.assertEquals(RemoteSessionShutdownHook.registeredCount(), 1);

        int deleted = RemoteSessionShutdownHook.runShutdownCleanup();

        Assert.assertEquals(deleted, 1);
        Assert.assertEquals(RemoteSessionShutdownHook.registeredCount(), 0);
        Assert.assertEquals(recordedRequests.size(), 1);
        Assert.assertEquals(recordedRequests.getFirst().method(), "DELETE");
        Assert.assertEquals(recordedRequests.getFirst().path(), "/wd/hub/session/sess-owned-1");
        Assert.assertNull(recordedRequests.getFirst().authorization());
    }

    @Test(description = "#8957: wrapped AppiumDriver session receives DELETE /session/<id> on shutdown")
    public void registeredWrappedAppiumSessionIsDeletedOnShutdown() throws Exception {
        AppiumDriver appium = Mockito.mock(AppiumDriver.class);
        Mockito.when(appium.getSessionId()).thenReturn(new io.appium.java_client.remote.SessionId("appium-42"));
        Mockito.when(appium.getRemoteAddress()).thenReturn(URI.create(baseUrl).toURL());
        WebDriver wrapped = Mockito.mock(WebDriver.class, Mockito.withSettings().extraInterfaces(WrapsDriver.class));
        Mockito.when(((WrapsDriver) wrapped).getWrappedDriver()).thenReturn(appium);

        RemoteSessionShutdownHook.register(wrapped, null);
        int deleted = RemoteSessionShutdownHook.runShutdownCleanup();

        Assert.assertEquals(deleted, 1);
        Assert.assertEquals(recordedRequests.size(), 1);
        Assert.assertEquals(recordedRequests.getFirst().method(), "DELETE");
        Assert.assertEquals(recordedRequests.getFirst().path(), "/wd/hub/session/appium-42");
    }

    @Test(description = "#8957: unregistered/closed session is NOT deleted on shutdown")
    public void unregisteredSessionIsNotDeleted() {
        RemoteWebDriver closed = mockRemoteDriver("sess-closed", null);
        RemoteSessionShutdownHook.register(closed, baseUrl);
        RemoteSessionShutdownHook.unregister(closed);

        Assert.assertEquals(RemoteSessionShutdownHook.registeredCount(), 0);
        int deleted = RemoteSessionShutdownHook.runShutdownCleanup();

        Assert.assertEquals(deleted, 0);
        Assert.assertTrue(recordedRequests.isEmpty());
    }

    @Test(description = "#8957: Basic Auth header is sent when hub URI carries credentials without leaking them in path")
    public void basicAuthHeaderIsSentFromHubUriCredentials() {
        RemoteWebDriver authed = mockRemoteDriver("sess-auth-9", null);
        String authedBaseUrl = "http://alice:s3cr3t@127.0.0.1:" + server.getAddress().getPort() + "/wd/hub";
        RemoteSessionShutdownHook.register(authed, authedBaseUrl);

        int deleted = RemoteSessionShutdownHook.runShutdownCleanup();

        Assert.assertEquals(deleted, 1);
        Assert.assertEquals(recordedRequests.size(), 1);
        String expectedAuth = "Basic " + Base64.getEncoder()
                .encodeToString("alice:s3cr3t".getBytes(StandardCharsets.UTF_8));
        Assert.assertEquals(recordedRequests.getFirst().authorization(), expectedAuth);
        Assert.assertEquals(recordedRequests.getFirst().path(), "/wd/hub/session/sess-auth-9");
    }

    @Test(description = "#8957: slow/hanging server is bounded by configured timeout and never throws")
    public void slowServerIsBoundedByTimeout() {
        blockResponse.set(true);
        RemoteSessionShutdownHook.configureForTests(
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(200)).build(),
                Duration.ofMillis(200));
        RemoteWebDriver slow = mockRemoteDriver("sess-slow", null);
        RemoteSessionShutdownHook.register(slow, baseUrl);

        long startNanos = System.nanoTime();
        int deleted = RemoteSessionShutdownHook.runShutdownCleanup();
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

        Assert.assertEquals(deleted, 0);
        Assert.assertTrue(elapsedMs < 1500, "Shutdown cleanup should time out promptly, took " + elapsedMs + "ms");
    }

    @Test(description = "#8957: local DriverCommandExecutor drivers and live-attached drivers are not registered")
    public void localAndLiveAttachedDriversAreIgnored() {
        RemoteWebDriver local = Mockito.mock(RemoteWebDriver.class);
        Mockito.when(local.getCommandExecutor()).thenReturn(Mockito.mock(DriverCommandExecutor.class));
        Mockito.when(local.getSessionId()).thenReturn(new SessionId("local-1"));
        RemoteSessionShutdownHook.register(local, baseUrl);

        RemoteWebDriver live = mockRemoteDriver("live-1", null);
        BrowserLiveAttachResolver.markAttachMode(live, BrowserLiveAttachResolver.AttachMode.LIVE_CDP_ENDPOINT);
        try {
            RemoteSessionShutdownHook.register(live, baseUrl);
            Assert.assertEquals(RemoteSessionShutdownHook.registeredCount(), 0);
            Assert.assertEquals(RemoteSessionShutdownHook.runShutdownCleanup(), 0);
            Assert.assertTrue(recordedRequests.isEmpty());
        } finally {
            BrowserLiveAttachResolver.clearAttachMode(live);
        }
    }

    @Test(description = "#8957: second runShutdownCleanup call does not double-delete already-drained sessions")
    public void runShutdownCleanupDrainsRegistryOnce() {
        RemoteWebDriver owned = mockRemoteDriver("sess-once", null);
        RemoteSessionShutdownHook.register(owned, baseUrl);

        Assert.assertEquals(RemoteSessionShutdownHook.runShutdownCleanup(), 1);
        Assert.assertEquals(RemoteSessionShutdownHook.runShutdownCleanup(), 0);
        Assert.assertEquals(recordedRequests.size(), 1);
    }

    private static RemoteWebDriver mockRemoteDriver(String sessionId, URL executorUrl) {
        RemoteWebDriver driver = Mockito.mock(RemoteWebDriver.class);
        Mockito.when(driver.getSessionId()).thenReturn(new SessionId(sessionId));
        if (executorUrl != null) {
            HttpCommandExecutor executor = Mockito.mock(HttpCommandExecutor.class);
            Mockito.when(executor.getAddressOfRemoteServer()).thenReturn(executorUrl);
            Mockito.when(driver.getCommandExecutor()).thenReturn(executor);
        }
        return driver;
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        recordedRequests.add(new RecordedRequest(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("Authorization")));
        if (blockResponse.get()) {
            try {
                releaseSlowResponse.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        byte[] body = "{\"value\":null}".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
