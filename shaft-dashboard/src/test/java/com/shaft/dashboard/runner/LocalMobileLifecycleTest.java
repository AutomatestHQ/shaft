package com.shaft.dashboard.runner;

import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.internal.DashboardRunValidator;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalMobileLifecycleTest {

    @Test
    void cleansOrphanAppiumSessionsWithFallbackUrlEncodingAndOfflineFailSoft() throws Exception {
        List<String> deletedPaths = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/appium/sessions", ex -> {
            byte[] b = "not-allowed".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(404, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.createContext("/sessions", ex -> {
            byte[] b = ("{\"value\":["
                    + "{\"id\":\"abc+123\"},"
                    + "{\"sessionId\":\"..\"},"
                    + "{\"sessionId\":\".\"},"
                    + "{\"id\":\"bad/id\"},"
                    + "{\"id\":\"ctrl\\u0007id\"},"
                    + "{\"sessionId\":\"ok-session-2\"}"
                    + "]}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.createContext("/session/", ex -> {
            deletedPaths.add(ex.getRequestURI().getRawPath());
            byte[] b = "{}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            List<String> logs = new ArrayList<>();
            int remaining = LocalMobileLifecycle.cleanupOrphanAppiumSessions(
                    HttpClient.newHttpClient(), baseUrl, logs::add);
            assertEquals(0, remaining);
            assertEquals(List.of("/session/abc%2B123", "/session/ok-session-2"), deletedPaths);
            assertTrue(logs.stream().anyMatch(l -> l.contains("Cleaned 2 orphan Appium session")));
        } finally {
            server.stop(0);
        }

        // Non-200 DELETE keeps session counted as remaining
        HttpServer stickyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stickyServer.createContext("/appium/sessions", ex -> {
            byte[] b = "[{\"id\":\"sticky-1\"}]".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        stickyServer.createContext("/session/", ex -> {
            byte[] b = "busy".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(500, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        stickyServer.start();
        try {
            String url = "http://127.0.0.1:" + stickyServer.getAddress().getPort();
            assertEquals(1, LocalMobileLifecycle.cleanupOrphanAppiumSessions(
                    HttpClient.newHttpClient(), url, s -> { }));
        } finally {
            stickyServer.stop(0);
        }

        // Offline Appium fails soft silently
        assertEquals(0, LocalMobileLifecycle.cleanupOrphanAppiumSessions(
                HttpClient.newHttpClient(), "http://127.0.0.1:1", s -> { }));

        assertFalse(LocalMobileLifecycle.isValidSessionId("."));
        assertFalse(LocalMobileLifecycle.isValidSessionId(".."));
        assertFalse(LocalMobileLifecycle.isValidSessionId("   "));
        assertFalse(LocalMobileLifecycle.isValidSessionId("a\nb"));
        assertTrue(LocalMobileLifecycle.isValidSessionId("sess-1234"));
    }

    @Test
    void enforcesStrictWdaKillAllowlistAndSkipsWhenSessionsActiveOrNonMac(@TempDir Path temp) {
        assertTrue(LocalMobileLifecycle.isKillableWdaProcess(
                "/Applications/Xcode.app/Contents/Developer/usr/bin/xcodebuild\n"));
        assertTrue(LocalMobileLifecycle.isKillableWdaProcess("/opt/homebrew/bin/iproxy"));
        assertTrue(LocalMobileLifecycle.isKillableWdaProcess("WebDriverAgentRunner-Runner"));
        assertFalse(LocalMobileLifecycle.isKillableWdaProcess("/usr/local/bin/node"));
        assertFalse(LocalMobileLifecycle.isKillableWdaProcess("/usr/bin/java"));
        assertFalse(LocalMobileLifecycle.isKillableWdaProcess("/opt/homebrew/bin/appium"));
        assertFalse(LocalMobileLifecycle.isKillableWdaProcess(""));
        assertFalse(LocalMobileLifecycle.isKillableWdaProcess(null));

        assertEquals(0, LocalMobileLifecycle.cleanupStaleWdaPort(temp, "linux", 0, s -> { }));
        assertEquals(0, LocalMobileLifecycle.cleanupStaleWdaPort(temp, "macos", 1, s -> { }));
    }

    @Test
    void validatesPrebuiltWdaSdkMajorBoundaryAndLocalMobileProperties(@TempDir Path temp) throws Exception {
        Path dd = temp.resolve("wda-dd");
        Path products = Files.createDirectories(dd.resolve("Build/Products/Debug-iphonesimulator"));
        Files.createDirectories(products.resolve("WebDriverAgentRunner-Runner.app"));
        Path xctestrun18 = dd.resolve("Build/Products/WebDriverAgentRunner_iphonesimulator18.2-arm64.xctestrun");
        Files.writeString(xctestrun18, "<plist/>", StandardCharsets.UTF_8);

        assertTrue(LocalMobileLifecycle.hasPrebuiltWda(dd, "18.2"));
        assertTrue(LocalMobileLifecycle.hasPrebuiltWda(dd, "18"));
        assertTrue(LocalMobileLifecycle.hasPrebuiltWda(dd, null));
        assertFalse(LocalMobileLifecycle.hasPrebuiltWda(dd, "17.5"));
        assertFalse(LocalMobileLifecycle.hasPrebuiltWda(dd, "1"));

        // Verify (?!\d) boundary: iphonesimulator180 must NOT match simOs "18"
        Path dd180 = temp.resolve("wda-dd-180");
        Path prod180 = Files.createDirectories(dd180.resolve("Build/Products/Debug-iphonesimulator"));
        Files.createDirectories(prod180.resolve("WebDriverAgentRunner-Runner.app"));
        Files.writeString(
                dd180.resolve("Build/Products/WebDriverAgentRunner_iphonesimulator180-arm64.xctestrun"),
                "<plist/>", StandardCharsets.UTF_8);
        assertFalse(LocalMobileLifecycle.hasPrebuiltWda(dd180, "18"));
        assertTrue(LocalMobileLifecycle.hasPrebuiltWda(dd180, "180.1"));

        // Missing Runner.app returns false
        Path ddNoApp = temp.resolve("wda-dd-no-app");
        Files.createDirectories(ddNoApp.resolve("Build/Products"));
        Files.writeString(
                ddNoApp.resolve("Build/Products/WebDriverAgentRunner_iphonesimulator18.2-arm64.xctestrun"),
                "<plist/>", StandardCharsets.UTF_8);
        assertFalse(LocalMobileLifecycle.hasPrebuiltWda(ddNoApp, "18.2"));

        // DefaultTargetProvider emits usePrebuiltWDA only when SDK-matched, plus safe empty clears
        List<String> iosFresh = DefaultTargetProvider.buildLocalMobileProperties(
                temp, "ios", Map.of(
                        "simDevice", "iPhone 16 Pro",
                        "simOs", "18.2",
                        "iosBundleId", "com.example.app",
                        "derivedDataPath", dd.toString()));
        assertTrue(iosFresh.contains("-DremoteServerConnectionAttemptTimeout=240"));
        assertTrue(iosFresh.contains("-Dmobile_usePrebuiltWDA=true"));
        assertTrue(iosFresh.contains("-Dmobile_wdaLocalPort=8100"));
        assertTrue(iosFresh.contains("-Dmobile_wdaLaunchTimeout=120000"));
        assertTrue(iosFresh.contains("-Dmobile_wdaStartupRetries=4"));
        assertTrue(iosFresh.contains("-Dmobile_wdaStartupRetryInterval=10000"));
        assertTrue(iosFresh.contains("-Dmobile_simulatorStartupTimeout=180000"));
        assertTrue(iosFresh.contains("-Dmobile_appPackage="));
        assertTrue(iosFresh.contains("-Dmobile_appActivity="));
        assertTrue(iosFresh.contains("-Dmobile_avd="));
        assertTrue(iosFresh.stream().allMatch(arg -> DashboardRunValidator.SAFE_CLI_ARG.matcher(arg).matches()));

        List<String> iosStale = DefaultTargetProvider.buildLocalMobileProperties(
                temp, "ios", Map.of("simOs", "17.5", "derivedDataPath", dd.toString()));
        assertFalse(iosStale.contains("-Dmobile_usePrebuiltWDA=true"));

        List<String> androidProps = DefaultTargetProvider.buildLocalMobileProperties(temp, "android", Map.of());
        assertTrue(androidProps.contains("-Dmobile_bundleId="));
        assertTrue(androidProps.stream().allMatch(arg -> DashboardRunValidator.SAFE_CLI_ARG.matcher(arg).matches()));
    }

    @Test
    void waitsForActiveAutoPrepareAndRespectsStopSignal(@TempDir Path temp) throws Exception {
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(temp);
        List<String> logs = new ArrayList<>();
        assertTrue(LocalMobileLifecycle.waitForActiveAutoPrepare(streamer, () -> false, 5, 20, logs::add));
        assertTrue(logs.isEmpty());

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        streamer.startJavaTaskWithInfo("Setup: auto-prepare", "setup", (info, log) -> {
            started.countDown();
            release.await(5, TimeUnit.SECONDS);
            return 0;
        }, null);
        assertTrue(started.await(5, TimeUnit.SECONDS));

        AtomicBoolean stopped = new AtomicBoolean(true);
        assertFalse(LocalMobileLifecycle.waitForActiveAutoPrepare(streamer, stopped::get, 5, 20, logs::add));

        // Release and verify wait completes cleanly
        Thread releaser = new Thread(() -> {
            try {
                TimeUnit.MILLISECONDS.sleep(80);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            release.countDown();
        });
        releaser.start();
        assertTrue(LocalMobileLifecycle.waitForActiveAutoPrepare(streamer, () -> false, 5, 20, logs::add));
        releaser.join(2000);
        streamer.stopAllRunningTasks();
    }

    @Test
    void validatesPostRunRestorePathsAndSimulatorSelectionAndCaffeinate(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Path tracked = Files.createDirectories(repo.resolve("src/test/resources")).resolve("data.json");
        Files.writeString(tracked, "{}", StandardCharsets.UTF_8);

        assertEquals("src/test/resources/data.json",
                LocalMobileLifecycle.validateSafeRestorePath(repo, "src/test/resources/data.json"));
        assertNull(LocalMobileLifecycle.validateSafeRestorePath(repo, "../outside.txt"));
        assertNull(LocalMobileLifecycle.validateSafeRestorePath(repo, "src\\bad.json"));
        assertNull(LocalMobileLifecycle.validateSafeRestorePath(repo, "bad\0name"));
        assertNull(LocalMobileLifecycle.validateSafeRestorePath(repo, "/etc/passwd"));
        assertNull(LocalMobileLifecycle.validateSafeRestorePath(repo, "-rf"));
        assertNull(LocalMobileLifecycle.validateSafeRestorePath(repo, "does/not/exist.txt"));

        Path outside = temp.resolve("outside.txt");
        Files.writeString(outside, "secret", StandardCharsets.UTF_8);
        Path link = repo.resolve("escape-link.txt");
        try {
            Files.createSymbolicLink(link, outside);
            assertNull(LocalMobileLifecycle.validateSafeRestorePath(repo, "escape-link.txt"));
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            // Symlink creation may require elevated privilege on some Windows hosts.
        }

        List<String> restoreLogs = new ArrayList<>();
        assertTrue(LocalMobileLifecycle.restorePostRunPaths(
                repo, List.of("../escape", "/etc/hosts"), restoreLogs::add).isEmpty());
        assertEquals(2, restoreLogs.size());

        String simJson = "{\"devices\":{"
                + "\"com.apple.CoreSimulator.SimRuntime.iOS-17-5\":["
                + "{\"name\":\"iPhone 15\",\"udid\":\"U-17\",\"state\":\"Shutdown\",\"isAvailable\":true},"
                + "{\"name\":\"iPad Pro\",\"udid\":\"U-IPAD\",\"state\":\"Booted\",\"isAvailable\":true}"
                + "],"
                + "\"com.apple.CoreSimulator.SimRuntime.iOS-18-2\":["
                + "{\"name\":\"iPhone 16 Pro\",\"udid\":\"U-18\",\"state\":\"Booted\",\"isAvailable\":true}"
                + "]}}";
        assertEquals("U-18", LocalMobileLifecycle.selectBootedSimulatorUdid(simJson, null, null));
        assertEquals("U-18", LocalMobileLifecycle.selectBootedSimulatorUdid(simJson, "iPhone 16 Pro", "18.2"));
        assertEquals("U-17", LocalMobileLifecycle.selectAvailableSimulatorUdid(simJson, "iPhone 15", "17.5"));

        Path fakeCaff = temp.resolve("caffeinate");
        Files.writeString(fakeCaff, "#!/bin/sh\nexit 0\n", StandardCharsets.UTF_8);
        assertTrue(fakeCaff.toFile().setExecutable(true));
        List<String> wrapped = TestRunner.maybeWrapWithCaffeinate(List.of("mvn", "test"), "macos", fakeCaff);
        assertNotNull(wrapped);
        assertEquals(List.of(fakeCaff.toString(), "-i", "--", "mvn", "test"), wrapped);
        assertEquals(List.of("mvn", "test"),
                TestRunner.maybeWrapWithCaffeinate(List.of("mvn", "test"), "linux", fakeCaff));
    }
}
