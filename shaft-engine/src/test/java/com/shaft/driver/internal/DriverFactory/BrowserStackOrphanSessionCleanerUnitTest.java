package com.shaft.driver.internal.DriverFactory;

import com.shaft.driver.SHAFT;
import com.shaft.properties.internal.Properties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import javax.annotation.Nullable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@Test(singleThreaded = true)
public class BrowserStackOrphanSessionCleanerUnitTest {
    @Nullable
    private HttpServer server;
    private String baseUrl = "";
    private List<RecordedRequest> recordedRequests = new CopyOnWriteArrayList<>();
    private String buildsResponse = "[]";
    private String matchingSessionsResponse = "[]";

    private record RecordedRequest(String method, String pathAndQuery, String authorization) {
    }

    @BeforeMethod(alwaysRun = true)
    public void setUp() throws IOException {
        recordedRequests = new CopyOnWriteArrayList<>();
        buildsResponse = "[]";
        matchingSessionsResponse = "[]";
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handleRequest);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        Properties.clearForCurrentThread();
        if (server != null) {
            server.stop(0);
        }
    }

    @Test(description = "#8957: default cleanupOrphanSessions=false is an immediate no-op")
    public void disabledByDefaultIsNoOp() {
        Properties.clearForCurrentThread();
        Assert.assertFalse(SHAFT.Properties.browserStack.cleanupOrphanSessions());
        Assert.assertEquals(BrowserStackOrphanSessionCleaner.cleanupIfEnabled(true), 0);
        Assert.assertEquals(BrowserStackOrphanSessionCleaner.cleanupIfEnabled(false), 0);
        Assert.assertTrue(recordedRequests.isEmpty());
    }

    @Test(description = "#8957: blank projectName or buildName refuses cleanup with zero HTTP calls")
    public void blankProjectOrBuildNameRefusesCleanup() {
        HttpClient client = HttpClient.newHttpClient();

        Assert.assertEquals(BrowserStackOrphanSessionCleaner.cleanupOrphanSessions(
                baseUrl, client, Duration.ofSeconds(2), true, "user", "key", "", "build-1"), 0);
        Assert.assertEquals(BrowserStackOrphanSessionCleaner.cleanupOrphanSessions(
                baseUrl, client, Duration.ofSeconds(2), true, "user", "key", "proj-1", "   "), 0);
        Assert.assertEquals(BrowserStackOrphanSessionCleaner.cleanupOrphanSessions(
                baseUrl, client, Duration.ofSeconds(2), false, "user", "key", null, "build-1"), 0);

        Assert.assertTrue(recordedRequests.isEmpty());
    }

    @Test(description = "#8957: App Automate deletes ONLY running sessions in builds matching BOTH projectName and buildName")
    public void appAutomateDeletesOnlyMatchingRunningBuildSessions() {
        buildsResponse = """
                [
                  {"automation_build":{"hashed_id":"build-match","name":"nightly-42","project_name":"acme-mobile","status":"running"}},
                  {"automation_build":{"hashed_id":"build-other-project","name":"nightly-42","project_name":"other-team","status":"running"}},
                  {"automation_build":{"hashed_id":"build-other-name","name":"nightly-99","project_name":"acme-mobile","status":"running"}},
                  {"automation_build":{"hashed_id":"build-done","name":"nightly-42","project_name":"acme-mobile","status":"done"}}
                ]
                """;
        matchingSessionsResponse = """
                [
                  {"automation_session":{"hashed_id":"sess-run-1","status":"running","project_name":"acme-mobile","build_name":"nightly-42"}},
                  {"automation_session":{"hashed_id":"sess-done-2","status":"done","project_name":"acme-mobile","build_name":"nightly-42"}},
                  {"automation_session":{"hashed_id":"sess-other-proj","status":"running","project_name":"other-team","build_name":"nightly-42"}},
                  {"automation_session":{"hashed_id":"sess-other-build","status":"running","project_name":"acme-mobile","build_name":"nightly-99"}}
                ]
                """;

        int deleted = BrowserStackOrphanSessionCleaner.cleanupOrphanSessions(
                baseUrl, HttpClient.newHttpClient(), Duration.ofSeconds(2),
                true, "bsUser", "bsKey", "acme-mobile", "nightly-42");

        Assert.assertEquals(deleted, 1);
        String expectedAuth = "Basic " + Base64.getEncoder()
                .encodeToString("bsUser:bsKey".getBytes(StandardCharsets.UTF_8));
        Assert.assertEquals(recordedRequests.size(), 3);
        Assert.assertEquals(recordedRequests.get(0).method(), "GET");
        Assert.assertEquals(recordedRequests.get(0).pathAndQuery(), "/app-automate/builds.json?status=running");
        Assert.assertEquals(recordedRequests.get(0).authorization(), expectedAuth);
        Assert.assertEquals(recordedRequests.get(1).method(), "GET");
        Assert.assertEquals(recordedRequests.get(1).pathAndQuery(), "/app-automate/builds/build-match/sessions.json?status=running");
        Assert.assertEquals(recordedRequests.get(2).method(), "DELETE");
        Assert.assertEquals(recordedRequests.get(2).pathAndQuery(), "/app-automate/sessions/sess-run-1.json");
    }

    @Test(description = "#8957: Automate path targets /automate endpoints cleanly")
    public void automateUsesAutomateEndpoints() {
        buildsResponse = """
                [{"automation_build":{"hashed_id":"web-b1","name":"web-ci","project_name":"acme-web","status":"running"}}]
                """;
        matchingSessionsResponse = """
                [{"automation_session":{"hashed_id":"web-s1","status":"running"}}]
                """;

        int deleted = BrowserStackOrphanSessionCleaner.cleanupOrphanSessions(
                baseUrl, HttpClient.newHttpClient(), Duration.ofSeconds(2),
                false, "u", "k", "acme-web", "web-ci");

        Assert.assertEquals(deleted, 1);
        Assert.assertEquals(recordedRequests.get(0).pathAndQuery(), "/automate/builds.json?status=running");
        Assert.assertEquals(recordedRequests.get(1).pathAndQuery(), "/automate/builds/web-b1/sessions.json?status=running");
        Assert.assertEquals(recordedRequests.get(2).method(), "DELETE");
        Assert.assertEquals(recordedRequests.get(2).pathAndQuery(), "/automate/sessions/web-s1.json");
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getQuery();
        String pathAndQuery = query == null ? path : path + "?" + query;
        recordedRequests.add(new RecordedRequest(
                exchange.getRequestMethod(),
                pathAndQuery,
                exchange.getRequestHeaders().getFirst("Authorization")));

        String responseBody;
        if (path.endsWith("/builds.json")) {
            responseBody = buildsResponse;
        } else if (path.contains("/builds/build-match/sessions.json")
                || path.contains("/builds/web-b1/sessions.json")) {
            responseBody = matchingSessionsResponse;
        } else if ("DELETE".equals(exchange.getRequestMethod())) {
            responseBody = "{\"status\":\"stopped\"}";
        } else {
            responseBody = "[]";
        }
        byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
