package com.shaft.dashboard.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D10: {@link DashboardServer#stop()} must quiesce HTTP, scheduler, and streamer
 * workers so nothing writes into {@code .shaft-dashboard} after {@code stop()} returns.
 */
class DashboardServerStopQuiescenceTest {

    @Test
    void stopQuiescesBackgroundWritersBeforeTempDirTeardown(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path mvnw = repo.resolve("mvnw");
        Files.writeString(mvnw,
                "#!/bin/sh\nsleep 20\necho 'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0'\nexit 0\n",
                StandardCharsets.UTF_8);
        mvnw.toFile().setExecutable(true);

        Set<Long> preexisting = liveOwnedThreadIds();
        DashboardServer server = new DashboardServer(repo);
        int port = server.start(0);
        String token = server.getSessionToken();
        HttpClient http = HttpClient.newHttpClient();
        Set<Long> owned = Set.of();
        try {
            assertEquals(200, get(http, port, "/api/health").statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules",
                    "{\"id\":\"d10-pipe\",\"name\":\"D10 Pipe\",\"scheduleType\":\"cron\","
                            + "\"cronExpression\":\"0 4 * * *\",\"runConfig\":{\"testScope\":\"all\"}}")
                    .statusCode());
            assertEquals(200, get(http, port, "/api/schedules").statusCode());
            assertEquals(200, get(http, port, "/api/system?fast=1").statusCode());
            assertEquals(200, post(http, port, token, "/api/runner/matrix/preview",
                    "{\"browsers\":[\"chrome\"],\"targets\":[\"local\"],\"testScope\":\"all\"}").statusCode());
            HttpResponse<String> started = post(http, port, token, "/api/runner/start",
                    "{\"testScope\":\"all\",\"autoAllure\":false}");
            assertEquals(200, started.statusCode(), started.body());
            assertTrue(started.body().contains("\"accepted\":true") || started.body().contains("\"accepted\": true"),
                    started.body());
            assertTrue(waitForOwnedStreamer(preexisting, 3000),
                    "streamer worker must be running before stop()");
            owned = liveOwnedThreadIds();
            owned.removeAll(preexisting);
            assertFalse(owned.isEmpty(), "this server must own dashboard worker threads");
        } finally {
            server.stop();
        }

        List<String> stillAlive = new ArrayList<>();
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.isAlive() && owned.contains(thread.threadId())) {
                stillAlive.add(thread.threadId() + ":" + thread.getName());
            }
        }
        assertTrue(stillAlive.isEmpty(),
                "this server's HTTP, scheduler, and streamer threads must be gone after stop(): " + stillAlive);

        Path dashboardDir = repo.resolve(".shaft-dashboard");
        assertTrue(Files.isDirectory(dashboardDir), "routes under test persist .shaft-dashboard state");
        Map<String, FileTime> before = snapshotTree(dashboardDir);
        TimeUnit.MILLISECONDS.sleep(400);
        Map<String, FileTime> after = snapshotTree(dashboardDir);
        assertEquals(before, after, "no .shaft-dashboard writes after stop() returns");

        deleteRecursively(repo);
        assertFalse(Files.exists(repo), "temp workspace must delete cleanly after stop()");
        assertFalse(Files.exists(dashboardDir));
    }

    @Test
    void isLoopbackHttpUrlAcceptsIpv4LocalhostIpv6AndRejectsOthers() {
        assertTrue(DashboardServer.isLoopbackHttpUrl("http://127.0.0.1:8080/"));
        assertTrue(DashboardServer.isLoopbackHttpUrl("https://localhost:8443/"));
        assertTrue(DashboardServer.isLoopbackHttpUrl("http://[::1]:8080/"));
        assertFalse(DashboardServer.isLoopbackHttpUrl("http://example.com:8080/"));
        assertFalse(DashboardServer.isLoopbackHttpUrl("http://evil.com:80@127.0.0.1:8080/"));
        assertFalse(DashboardServer.isLoopbackHttpUrl("http://user:pass@localhost:8080/"));
        assertFalse(DashboardServer.isLoopbackHttpUrl("ftp://127.0.0.1:21/"));
        assertFalse(DashboardServer.isLoopbackHttpUrl("http://[::1"));
    }

    private static boolean waitForOwnedStreamer(Set<Long> preexisting, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            if (hasNewStreamer(preexisting)) {
                return true;
            }
            TimeUnit.MILLISECONDS.sleep(20);
        }
        return hasNewStreamer(preexisting);
    }

    private static boolean hasNewStreamer(Set<Long> preexisting) {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.isAlive()
                    && thread.getName() != null
                    && thread.getName().startsWith("shaft-dash-task-")
                    && !preexisting.contains(thread.threadId())) {
                return true;
            }
        }
        return false;
    }

    private static Set<Long> liveOwnedThreadIds() {
        Set<Long> ids = new HashSet<>();
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            String name = thread.getName();
            if (!thread.isAlive() || name == null) {
                continue;
            }
            if (name.equals("shaft-dash-scheduler")
                    || name.startsWith("shaft-dash-http-")
                    || name.startsWith("shaft-dash-task-")) {
                ids.add(thread.threadId());
            }
        }
        return ids;
    }

    private static Map<String, FileTime> snapshotTree(Path root) throws Exception {
        Map<String, FileTime> snapshot = new LinkedHashMap<>();
        if (!Files.exists(root)) {
            return snapshot;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = walk.sorted().toList();
            for (Path path : paths) {
                snapshot.put(root.relativize(path).toString(), Files.getLastModifiedTime(path));
            }
        }
        return snapshot;
    }

    private static void deleteRecursively(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = new ArrayList<>(walk.sorted(Comparator.reverseOrder()).toList());
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static HttpResponse<String> get(HttpClient http, int port, String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient http, int port, String token, String path, String body)
            throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("X-SHAFT-Token", token)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
