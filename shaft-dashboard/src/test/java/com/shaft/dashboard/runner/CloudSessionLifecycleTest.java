package com.shaft.dashboard.runner;

import com.shaft.dashboard.hooks.PreflightHookRunner;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.results.ResultInspector;
import com.shaft.dashboard.secrets.SecretsStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CloudSessionLifecycleTest {

    @Test
    void extractsOnlyAllowlistedOwnedSessionIdsFromBrowserStackAndDriverLogs() {
        assertEquals(Set.of("9f8e7d6c5b4a3210"), CloudSessionLifecycle.extractSessionIds(
                "Session URL: https://app-automate.browserstack.com/dashboard/v2/builds/build123/sessions/9f8e7d6c5b4a3210"));
        assertEquals(Set.of("abc123def4567890"), CloudSessionLifecycle.extractSessionIds(
                "See https://automate.browserstack.com/sessions/abc123def4567890?view=logs"));
        assertEquals(Set.of("deadbeef12345678"), CloudSessionLifecycle.extractSessionIds(
                "INFO Session ID is deadbeef12345678"));
        assertEquals(Set.of("cafebabe87654321"), CloudSessionLifecycle.extractSessionIds(
                "sessionId" + "=" + "cafebabe87654321"));
        assertEquals(Set.of("0123456789abcdef"), CloudSessionLifecycle.extractSessionIds(
                "org.openqa.selenium.remote.RemoteWebDriver: chrome on linux (0123456789abcdef)"));

        assertTrue(CloudSessionLifecycle.extractSessionIds(null).isEmpty());
        assertTrue(CloudSessionLifecycle.extractSessionIds("   ").isEmpty());
        assertTrue(CloudSessionLifecycle.extractSessionIds("sessionId" + "=short").isEmpty());
        assertTrue(CloudSessionLifecycle.extractSessionIds("sessionId" + "=../evil12345").isEmpty());
        assertTrue(CloudSessionLifecycle.extractSessionIds(
                "RemoteWebDriver (Session info: chrome=120.0.0.0)").isEmpty());
    }

    @Test
    void terminatesOnlyOwnedBrowserStackSessionsWithBasicAuth(@TempDir Path repo) throws Exception {
        writeBrowserStackSecrets(repo, "demoUser", "example-key-123");
        SecretsStore secrets = new SecretsStore(repo);
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        List<String> authHeaders = Collections.synchronizedList(new ArrayList<>());

        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            requests.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (auth != null) {
                authHeaders.add(auth);
            }
            byte[] body = "{\"status\":\"stopped\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            CloudSessionLifecycle lifecycle = new CloudSessionLifecycle(
                    secrets, baseUrl, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
            List<String> logs = new ArrayList<>();

            assertEquals(1, lifecycle.terminateOwnedCloudSessions(
                    "browserstack", "android", Set.of("owned11223344"), logs::add));
            assertEquals(1, lifecycle.terminateOwnedCloudSessions(
                    "browserstack", "web", Set.of("web5566778899"), logs::add));
            assertEquals(0, lifecycle.terminateOwnedCloudSessions(
                    "browserstack", "android", Set.of(), logs::add));
            assertEquals(0, lifecycle.terminateOwnedCloudSessions(
                    "saucelabs", "android", Set.of("other11223344"), logs::add));

            assertEquals(List.of(
                    "DELETE /app-automate/sessions/owned11223344.json",
                    "DELETE /automate/sessions/web5566778899.json"), requests);
            String expectedAuth = "Basic " + Base64.getEncoder()
                    .encodeToString("demoUser:example-key-123".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of(expectedAuth, expectedAuth), authHeaders);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stopsOwnedCloudSessionOnStoppedRunAndSkipsDeleteOnNormalCompletion(@TempDir Path repo) throws Exception {
        if ("windows".equals(com.shaft.dashboard.internal.HostEnvSupport.detectOsFamily())) {
            return;
        }
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        writeBrowserStackSecrets(repo, "ownerUser", "example-owner-key");

        Path mvnw = repo.resolve("mvnw");
        Files.writeString(mvnw, String.join("\n",
                "#!/bin/sh",
                "echo 'https://app-automate.browserstack.com/dashboard/v2/builds/b1/sessions/owned9988776655'",
                "mkdir -p allure-results",
                "printf '{\"uuid\":\"r1\",\"name\":\"cloudTest\",\"status\":\"passed\"}' > allure-results/r1-result.json",
                "exit 0") + "\n", StandardCharsets.UTF_8);
        assertTrue(mvnw.toFile().setExecutable(true));

        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        HttpServer mockBs = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        mockBs.createContext("/", ex -> {
            requests.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        mockBs.start();
        try {
            String baseUrl = "http://127.0.0.1:" + mockBs.getAddress().getPort();
            SecretsStore secrets = new SecretsStore(repo);
            DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
            ResultInspector inspector = new ResultInspector(repo);
            CloudSessionLifecycle lifecycle = new CloudSessionLifecycle(
                    secrets, baseUrl, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
            TargetProvider readyCloudTargets = new TargetProvider() {
                @Override
                public Map<String, Object> resolveTarget(Path r, String platform, String target) {
                    return Map.of("ready", true, "target", target);
                }

                @Override
                public List<String> targetSystemProperties(
                        Path r, String platform, String target, Map<String, Object> params) {
                    return List.of();
                }
            };
            TestRunner runner = new TestRunner(
                    repo, streamer, inspector, readyCloudTargets,
                    new DefaultExecutionPlanBuilder(inspector),
                    new PreflightHookRunner(repo, secrets),
                    "linux",
                    "http://127.0.0.1:1",
                    lifecycle);

            // Normal completion: MUST NOT send DELETE
            CountDownLatch normalDone = latchForTaskEnd(streamer);
            Map<String, Object> okRun = runner.startRun(Map.of(
                    "targetPlatform", "android", "target", "browserstack", "autoAllure", false));
            assertTrue(normalDone.await(15, TimeUnit.SECONDS));
            assertEquals("succeeded", streamer.getTask(String.valueOf(okRun.get("taskId"))).status);
            assertTrue(requests.isEmpty(), "Completed cloud run must not delete its session");

            // Rewrite wrapper to stay alive until stopTask triggers termination of ONLY the owned session
            Files.writeString(mvnw, String.join("\n",
                    "#!/bin/sh",
                    "echo 'https://app-automate.browserstack.com/dashboard/v2/builds/b1/sessions/owned9988776655'",
                    "sleep 30",
                    "exit 0") + "\n", StandardCharsets.UTF_8);
            assertTrue(mvnw.toFile().setExecutable(true));

            CountDownLatch stoppedDone = latchForTaskEnd(streamer);
            java.util.function.Consumer<DashboardProcessStreamer.LogEntry> stopOnSession = entry -> {
                if (entry.line().contains("owned9988776655") && entry.taskId() != null) {
                    streamer.stopTask(entry.taskId());
                }
            };
            streamer.addListener(stopOnSession);
            try {
                Map<String, Object> stoppedRun = runner.startRun(Map.of(
                        "targetPlatform", "android", "target", "browserstack", "autoAllure", false));
                assertTrue(stoppedDone.await(15, TimeUnit.SECONDS));
                assertEquals("stopped", streamer.getTask(String.valueOf(stoppedRun.get("taskId"))).status);
            } finally {
                streamer.removeListener(stopOnSession);
            }
            assertEquals(List.of("DELETE /app-automate/sessions/owned9988776655.json"), requests);
        } finally {
            mockBs.stop(0);
        }
    }

    private static void writeBrowserStackSecrets(Path repo, String user, String key) throws Exception {
        Path secretsFile = repo.resolve("src/main/resources/properties/secrets.properties");
        Files.createDirectories(secretsFile.getParent());
        Files.writeString(secretsFile,
                "browserStack.userName=" + user + "\nbrowserStack.accessKey=" + key + "\n",
                StandardCharsets.UTF_8);
    }

    private static CountDownLatch latchForTaskEnd(DashboardProcessStreamer streamer) {
        CountDownLatch latch = new CountDownLatch(1);
        streamer.addListener(entry -> {
            if ("end".equals(entry.eventType()) && "test-run".equals(entry.taskKind())) {
                latch.countDown();
            }
        });
        return latch;
    }
}
