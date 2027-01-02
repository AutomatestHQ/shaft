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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void capturesSessionIdsWithCapAndSupportsSnakeCasePattern() {
        Set<String> sink = new LinkedHashSet<>();
        CloudSessionLifecycle.captureSessionIds(null, sink);
        CloudSessionLifecycle.captureSessionIds("   ", sink);
        assertTrue(sink.isEmpty());

        CloudSessionLifecycle.captureSessionIds("session_id" + "=snake_case_1234", sink);
        assertEquals(Set.of("snake_case_1234"), sink);

        StringBuilder bulk = new StringBuilder();
        for (int i = 0; i < 70; i++) {
            bulk.append("session_id").append('=').append(String.format("sess_%04d_abcd", i)).append(' ');
        }
        CloudSessionLifecycle.captureSessionIds(bulk.toString(), sink);
        assertEquals(64, sink.size());
        assertTrue(sink.contains("snake_case_1234"));

        // Already-full set is a no-op
        CloudSessionLifecycle.captureSessionIds("session_id" + "=extra99999999", sink);
        assertEquals(64, sink.size());
        assertFalse(sink.contains("extra99999999"));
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
            assertEquals(List.of(
                    "[cloud] Terminated owned BrowserStack session owned11223344 (HTTP 200).",
                    "[cloud] Terminated owned BrowserStack session web5566778899 (HTTP 200)."), logs);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void handlesMissingCredentialsInvalidIdsStatusesIoErrorsAndPreInterruptedThread(@TempDir Path temp)
            throws Exception {
        Path emptyRepo = Files.createDirectories(temp.resolve("empty-secrets"));
        SecretsStore emptySecrets = new SecretsStore(emptyRepo);
        List<String> missingLogs = new ArrayList<>();
        CloudSessionLifecycle noCredLifecycle = new CloudSessionLifecycle(
                emptySecrets, "http://127.0.0.1:1/", HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
        assertEquals(0, noCredLifecycle.terminateOwnedCloudSessions(
                "browserstack", "android", Set.of("nocred11223344"), missingLogs::add));
        assertTrue(missingLogs.stream().anyMatch(l -> l.contains("credentials unavailable")));

        Path partialRepo = Files.createDirectories(temp.resolve("partial-secrets"));
        Path partialFile = partialRepo.resolve("src/main/resources/properties/secrets.properties");
        Files.createDirectories(partialFile.getParent());
        Files.writeString(partialFile, "browserStack.username=onlyUser\n", StandardCharsets.UTF_8);
        CloudSessionLifecycle partialLifecycle = new CloudSessionLifecycle(
                new SecretsStore(partialRepo), "http://127.0.0.1:1",
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
        List<String> partialLogs = new ArrayList<>();
        assertEquals(0, partialLifecycle.terminateOwnedCloudSessions(
                "browserstack", "android", Set.of("partial11223344"), partialLogs::add));
        assertTrue(partialLogs.stream().anyMatch(l -> l.contains("credentials unavailable")));

        Path repo = Files.createDirectories(temp.resolve("edge-secrets"));
        writeBrowserStackSecrets(repo, "edgeUser", "example-edge-key");
        SecretsStore secrets = new SecretsStore(repo);

        // Unreachable server catches IOException and returns 0
        CloudSessionLifecycle unreachable = new CloudSessionLifecycle(
                secrets, "http://127.0.0.1:1",
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
        List<String> ioLogs = new ArrayList<>();
        assertEquals(0, unreachable.terminateOwnedCloudSessions(
                "browserstack", "android", Set.of("iofail11223344"), ioLogs::add));
        assertTrue(ioLogs.stream().anyMatch(l -> l.contains("Failed to terminate owned BrowserStack session")));

        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger responseStatus = new AtomicInteger(200);
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            requests.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(responseStatus.get(), body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            String baseUrlWithSlash = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            CloudSessionLifecycle lifecycle = new CloudSessionLifecycle(
                    secrets, baseUrlWithSlash, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
            List<String> logs = new ArrayList<>();

            // Invalid session IDs are skipped without making HTTP requests
            assertEquals(0, lifecycle.terminateOwnedCloudSessions(
                    "browserstack", "ios", Set.of("../bad", "short"), logs::add));
            assertTrue(requests.isEmpty());

            // HTTP 404 counts as already terminated (1)
            responseStatus.set(404);
            assertEquals(1, lifecycle.terminateOwnedCloudSessions(
                    "browserstack", "ios", Set.of("gone404112233"), logs::add));
            assertEquals(List.of("DELETE /app-automate/sessions/gone404112233.json"), requests);

            // HTTP 500 logs warning and returns 0
            requests.clear();
            responseStatus.set(500);
            assertEquals(0, lifecycle.terminateOwnedCloudSessions(
                    "browserstack", "android", Set.of("err5001122334"), logs::add));
            assertEquals(List.of("DELETE /app-automate/sessions/err5001122334.json"), requests);
            assertTrue(logs.stream().anyMatch(l -> l.contains("returned HTTP 500")));

            // Pre-interrupted thread: clears interrupt for bounded DELETE, then restores it on return
            requests.clear();
            responseStatus.set(200);
            Thread.currentThread().interrupt();
            try {
                assertEquals(1, lifecycle.terminateOwnedCloudSessions(
                        "browserstack", "ios", Set.of("iosint11223344"), logs::add));
                assertTrue(Thread.currentThread().isInterrupted(),
                        "terminateOwnedCloudSessions must restore caller interrupt status");
            } finally {
                Thread.interrupted();
            }
            assertEquals(List.of("DELETE /app-automate/sessions/iosint11223344.json"), requests);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stopsOwnedCloudSessionOnStoppedBatchRunAndSkipsDeleteOnNormalBatchCompletion(@TempDir Path repo)
            throws Exception {
        if ("windows".equals(com.shaft.dashboard.internal.HostEnvSupport.detectOsFamily())) {
            return;
        }
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        writeBrowserStackSecrets(repo, "batchUser", "example-batch-key");

        Path mvnw = repo.resolve("mvnw");
        Files.writeString(mvnw, String.join("\n",
                "#!/bin/sh",
                "echo 'https://app-automate.browserstack.com/dashboard/v2/builds/b2/sessions/batchowned112233'",
                "mkdir -p allure-results",
                "printf '{\"uuid\":\"r1\",\"name\":\"batchCloud\",\"status\":\"passed\"}' > allure-results/r1-result.json",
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
            TestRunner runner = createCloudRunner(repo, streamer, secrets, baseUrl);

            // Normal batch completion: MUST NOT send DELETE
            awaitBatchCompletion(streamer, runner, requests, false);

            // Stopped batch run: captures session ID from batch item output and sends DELETE
            Files.writeString(mvnw, String.join("\n",
                    "#!/bin/sh",
                    "echo 'https://app-automate.browserstack.com/dashboard/v2/builds/b2/sessions/batchowned112233'",
                    "sleep 30",
                    "exit 0") + "\n", StandardCharsets.UTF_8);
            assertTrue(mvnw.toFile().setExecutable(true));
            awaitBatchCompletion(streamer, runner, requests, true);
            assertEquals(List.of("DELETE /app-automate/sessions/batchowned112233.json"), requests);
        } finally {
            mockBs.stop(0);
        }
    }

    private static TestRunner createCloudRunner(
            Path repo, DashboardProcessStreamer streamer, SecretsStore secrets, String baseUrl) {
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
        return new TestRunner(
                repo, streamer, inspector, readyCloudTargets,
                new DefaultExecutionPlanBuilder(inspector),
                new PreflightHookRunner(repo, secrets),
                "linux",
                "http://127.0.0.1:1",
                lifecycle);
    }

    private static void awaitBatchCompletion(
            DashboardProcessStreamer streamer, TestRunner runner, List<String> requests, boolean stopOnSession)
            throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        Consumer<DashboardProcessStreamer.LogEntry> listener = entry -> {
            if (stopOnSession && entry.line().contains("batchowned112233") && entry.taskId() != null) {
                streamer.stopTask(entry.taskId());
            }
            if ("end".equals(entry.eventType()) && "test-run".equals(entry.taskKind())) {
                done.countDown();
            }
        };
        streamer.addListener(listener);
        try {
            Map<String, Object> run = runner.startBatchRun(Map.of(
                    "batchItems", List.of("com.example.BatchCloudTest"),
                    "targetPlatform", "android",
                    "target", "browserstack",
                    "autoAllure", false));
            assertTrue(done.await(15, TimeUnit.SECONDS));
            assertEquals(stopOnSession ? "stopped" : "succeeded",
                    streamer.getTask(String.valueOf(run.get("taskId"))).status);
            if (!stopOnSession) {
                assertTrue(requests.isEmpty(), "Completed batch cloud run must not delete its session");
            }
        } finally {
            streamer.removeListener(listener);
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
            Consumer<DashboardProcessStreamer.LogEntry> stopOnSession = entry -> {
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
