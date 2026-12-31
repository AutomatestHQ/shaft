package com.shaft.dashboard.runner;

import com.shaft.dashboard.cloud.CloudTargetResolver;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.internal.DashboardRunValidator;
import com.shaft.dashboard.internal.HostEnvSupport;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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

    @Test
    void coversWaitForActiveAutoPrepareTimeoutInterruptAndNonMatchingTasks(@TempDir Path temp) throws Exception {
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(temp);
        List<String> logs = new ArrayList<>();
        assertTrue(LocalMobileLifecycle.waitForActiveAutoPrepare(streamer, () -> false, logs::add));
        assertTrue(logs.isEmpty());

        CountDownLatch otherStarted = new CountDownLatch(2);
        CountDownLatch releaseOthers = new CountDownLatch(1);
        streamer.startJavaTaskWithInfo("Run: suite", "run", (info, log) -> {
            otherStarted.countDown();
            releaseOthers.await(5, TimeUnit.SECONDS);
            return 0;
        }, null);
        streamer.startJavaTaskWithInfo("Setup: other-tool", "setup", (info, log) -> {
            otherStarted.countDown();
            releaseOthers.await(5, TimeUnit.SECONDS);
            return 0;
        }, null);
        assertTrue(otherStarted.await(5, TimeUnit.SECONDS));
        assertFalse(LocalMobileLifecycle.hasRunningAutoPrepareTask(streamer));
        assertTrue(LocalMobileLifecycle.waitForActiveAutoPrepare(streamer, () -> false, logs::add));

        CountDownLatch apStarted = new CountDownLatch(1);
        CountDownLatch releaseAp = new CountDownLatch(1);
        streamer.startJavaTaskWithInfo("Setup: Auto-Prepare", "setup", (info, log) -> {
            apStarted.countDown();
            releaseAp.await(10, TimeUnit.SECONDS);
            return 0;
        }, null);
        assertTrue(apStarted.await(5, TimeUnit.SECONDS));

        // Timeout path (maxWaitSeconds=0 clamps to 1s)
        List<String> timeoutLogs = new ArrayList<>();
        assertFalse(LocalMobileLifecycle.waitForActiveAutoPrepare(streamer, () -> false, 0, 20, timeoutLogs::add));
        assertTrue(timeoutLogs.stream().anyMatch(l -> l.contains("Timed out waiting for Auto-Prepare")));

        // Already-interrupted thread check in loop guard
        AtomicBoolean preInterruptedResult = new AtomicBoolean(true);
        Thread preInterrupted = new Thread(() -> {
            Thread.currentThread().interrupt();
            preInterruptedResult.set(
                    LocalMobileLifecycle.waitForActiveAutoPrepare(streamer, () -> false, 5, 20, s -> { }));
        });
        preInterrupted.start();
        preInterrupted.join(5000);
        assertFalse(preInterruptedResult.get());

        // Interrupted during poll sleep
        CountDownLatch enteredWait = new CountDownLatch(1);
        AtomicBoolean sleepInterruptResult = new AtomicBoolean(true);
        AtomicBoolean sawInterruptedFlag = new AtomicBoolean(false);
        Thread sleepingWaiter = new Thread(() -> {
            boolean res = LocalMobileLifecycle.waitForActiveAutoPrepare(streamer, () -> false, 10, 500, msg -> {
                if (msg.startsWith("Waiting")) {
                    enteredWait.countDown();
                }
            });
            sleepInterruptResult.set(res);
            sawInterruptedFlag.set(Thread.currentThread().isInterrupted());
        });
        sleepingWaiter.start();
        assertTrue(enteredWait.await(5, TimeUnit.SECONDS));
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            scheduler.schedule(sleepingWaiter::interrupt, 50, TimeUnit.MILLISECONDS);
            sleepingWaiter.join(5000);
        } finally {
            scheduler.shutdownNow();
            releaseAp.countDown();
            releaseOthers.countDown();
            streamer.stopAllRunningTasks();
        }
        assertFalse(sleepInterruptResult.get());
        assertTrue(sawInterruptedFlag.get());
    }

    @Test
    void coversAppiumCleanupEdgeCasesAndSessionIdValidation() throws Exception {
        // 405 fallback to /sessions, trailing slash, {"sessions":[...]}, non-map item, 404 delete & IO error delete
        HttpServer fallbackServer = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        fallbackServer.createContext("/appium/sessions", ex -> {
            byte[] b = "method-not-allowed".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(405, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        fallbackServer.createContext("/sessions", ex -> {
            byte[] b = "{\"sessions\":[\"not-a-map\",{\"sessionId\":\"gone-404\"},{\"id\":\"io-err\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        fallbackServer.createContext("/session/", ex -> {
            if (ex.getRequestURI().getRawPath().endsWith("gone-404")) {
                byte[] b = "{}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(404, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            } else {
                // Close without response headers to trigger IOException on DELETE
                ex.close();
            }
        });
        fallbackServer.start();
        try {
            String baseWithSlash = "http://127.0.0.1:" + fallbackServer.getAddress().getPort() + "/";
            List<String> logs = new ArrayList<>();
            int remaining = LocalMobileLifecycle.cleanupOrphanAppiumSessions(baseWithSlash, logs::add);
            assertEquals(1, remaining);
            assertTrue(logs.stream().anyMatch(l -> l.contains("Cleaned 1 orphan Appium session")));
        } finally {
            fallbackServer.stop(0);
        }

        // HTTP 500 on /appium/sessions returns 0
        HttpServer err500 = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        err500.createContext("/appium/sessions", ex -> {
            byte[] b = "err".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(500, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        err500.start();
        try {
            String url = "http://127.0.0.1:" + err500.getAddress().getPort();
            assertEquals(0, LocalMobileLifecycle.cleanupOrphanAppiumSessions(
                    HttpClient.newHttpClient(), url, s -> { }));
        } finally {
            err500.stop(0);
        }

        // Empty session list & non-JSON body return 0
        HttpServer emptyListServer = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        emptyListServer.createContext("/appium/sessions", ex -> {
            byte[] b = "{\"value\":[]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        emptyListServer.start();
        try {
            String url = "http://127.0.0.1:" + emptyListServer.getAddress().getPort();
            assertEquals(0, LocalMobileLifecycle.cleanupOrphanAppiumSessions(
                    HttpClient.newHttpClient(), url, s -> { }));
        } finally {
            emptyListServer.stop(0);
        }

        // Direct extractSessionIds & isValidSessionId branch coverage
        assertEquals(List.of(), LocalMobileLifecycle.extractSessionIds(null));
        assertEquals(List.of(), LocalMobileLifecycle.extractSessionIds(""));
        assertEquals(List.of(), LocalMobileLifecycle.extractSessionIds("   "));
        assertEquals(List.of(), LocalMobileLifecycle.extractSessionIds("{not-json"));
        assertEquals(List.of(), LocalMobileLifecycle.extractSessionIds("42"));
        assertEquals(List.of(), LocalMobileLifecycle.extractSessionIds("{\"other\":123}"));
        assertEquals(List.of("s-1"), LocalMobileLifecycle.extractSessionIds(
                "{\"sessions\":[{\"sessionId\":\"s-1\"}]}"));
        assertEquals(List.of("s-2"), LocalMobileLifecycle.extractSessionIds(
                "[\"bad\",{\"id\":\"s-2\"},{\"id\":\"s-2\"}]"));

        assertFalse(LocalMobileLifecycle.isValidSessionId(null));
        assertFalse(LocalMobileLifecycle.isValidSessionId(""));
        assertFalse(LocalMobileLifecycle.isValidSessionId("a b"));
        assertFalse(LocalMobileLifecycle.isValidSessionId("a/b"));
        assertFalse(LocalMobileLifecycle.isValidSessionId("a\\b"));
        assertFalse(LocalMobileLifecycle.isValidSessionId("a\u007fb"));
        assertFalse(LocalMobileLifecycle.isValidSessionId("a\u0001b"));
        assertTrue(LocalMobileLifecycle.isValidSessionId("session_01-ok"));
    }

    @Test
    void coversWdaCleanupPrebuiltWdaAndSimulatorSelectionEdgeCases(@TempDir Path temp) throws Exception {
        // WDA killable process edge cases (leading blank lines, backslashes, bare binary names)
        assertTrue(LocalMobileLifecycle.isKillableWdaProcess("\n  \n/usr/bin/xcodebuild\n"));
        assertTrue(LocalMobileLifecycle.isKillableWdaProcess("C:\\tools\\iproxy"));
        assertTrue(LocalMobileLifecycle.isKillableWdaProcess("xcodebuild"));
        assertTrue(LocalMobileLifecycle.isKillableWdaProcess("iproxy"));
        assertTrue(LocalMobileLifecycle.isKillableWdaProcess("MyWebDriverAgentRunner"));
        assertFalse(LocalMobileLifecycle.isKillableWdaProcess("   \n  "));

        if (!"macos".equals(HostEnvSupport.detectOsFamily())) {
            assertEquals(0, LocalMobileLifecycle.cleanupStaleWdaPort(temp, "macos", 0, s -> { }));
        }

        // hasPrebuiltWda & extractMajorVersion edge cases
        assertFalse(LocalMobileLifecycle.hasPrebuiltWda(null, "18.2"));
        assertFalse(LocalMobileLifecycle.hasPrebuiltWda(temp.resolve("does-not-exist"), "18.2"));
        Path emptyDd = Files.createDirectories(temp.resolve("empty-dd"));
        assertFalse(LocalMobileLifecycle.hasPrebuiltWda(emptyDd, "18.2"));

        Path productsOnlyApp = Files.createDirectories(temp.resolve("only-app/Build/Products"));
        Files.createDirectories(productsOnlyApp.resolve("WebDriverAgentRunner-Runner.app"));
        Files.createDirectories(productsOnlyApp.resolve("dir-named.xctestrun"));
        Files.writeString(productsOnlyApp.resolve("readme.txt"), "hi", StandardCharsets.UTF_8);
        assertFalse(LocalMobileLifecycle.hasPrebuiltWda(temp.resolve("only-app"), "18.2"));
        assertFalse(LocalMobileLifecycle.hasPrebuiltWda(temp.resolve("only-app"), ""));

        assertNull(LocalMobileLifecycle.extractMajorVersion(null));
        assertNull(LocalMobileLifecycle.extractMajorVersion(""));
        assertNull(LocalMobileLifecycle.extractMajorVersion("   "));
        assertNull(LocalMobileLifecycle.extractMajorVersion("ios-latest"));
        assertEquals("18", LocalMobileLifecycle.extractMajorVersion(" 18.4"));

        // ensureIosSimulatorReady on non-macos (and macos when running on non-macos host)
        assertNull(LocalMobileLifecycle.ensureIosSimulatorReady(temp, "linux", "iPhone 16", "18.2", null, s -> { }));
        if (!"macos".equals(HostEnvSupport.detectOsFamily())) {
            assertNull(LocalMobileLifecycle.ensureIosSimulatorReady(
                    temp, "macos", "iPhone 16", "18.2", null, s -> { }));
        }

        // Simulator JSON selection edge cases
        assertNull(LocalMobileLifecycle.selectBootedSimulatorUdid("", null, null));
        assertNull(LocalMobileLifecycle.selectAvailableSimulatorUdid("   ", "iPhone 16", "18.2"));
        assertNull(LocalMobileLifecycle.selectAvailableSimulatorUdid("{broken-json", null, null));
        assertNull(LocalMobileLifecycle.selectBootedSimulatorUdid("{\"devices\":{}}", "iPhone 16", "18.2"));

        String richSimJson = "{\"devices\":{"
                + "\"non-list-runtime\":\"ignored\","
                + "\"custom-runtime-16\":["
                + "\"non-map-entry\","
                + "{\"name\":\"iPhone 14\",\"udid\":\"U-14\",\"state\":\"Shutdown\",\"isAvailable\":true}"
                + "],"
                + "\"com.apple.CoreSimulator.SimRuntime.iOS-17-5\":["
                + "{\"name\":\"iPhone 15\",\"udid\":\"\",\"state\":\"Booted\",\"isAvailable\":true},"
                + "{\"name\":\"iPhone 15 Pro\",\"udid\":\"U-UNAVAIL\",\"state\":\"Booted\",\"isAvailable\":false},"
                + "{\"name\":\"iPhone 15\",\"udid\":\"U-15\",\"state\":\"Shutdown\",\"isAvailable\":true}"
                + "],"
                + "\"com.apple.CoreSimulator.SimRuntime.iOS-18-2\":["
                + "{\"name\":\"iPhone 16\",\"udid\":\"U-16\",\"state\":\"Booted\",\"isAvailable\":true}"
                + "]}}";
        // Exact match by UDID + major OS prefix ("17" matches "17.5")
        assertEquals("U-15", LocalMobileLifecycle.selectAvailableSimulatorUdid(richSimJson, "U-15", "17"));
        // Partial match by device only (simOs blank)
        assertEquals("U-14", LocalMobileLifecycle.selectAvailableSimulatorUdid(richSimJson, "iPhone 14", null));
        // Partial match by OS only (simDevice blank or unmatched)
        assertEquals("U-15", LocalMobileLifecycle.selectAvailableSimulatorUdid(richSimJson, null, "17.5"));
        assertEquals("U-15", LocalMobileLifecycle.selectAvailableSimulatorUdid(richSimJson, "NoSuchPhone", "17"));
        // Fallback to top-ranked booted candidate when neither device nor OS matches
        assertEquals("U-16", LocalMobileLifecycle.selectAvailableSimulatorUdid(richSimJson, "NoSuchPhone", "99.0"));
    }

    @Test
    void restoresModifiedTrackedFileInRealGitRepoAndCoversValidateEdgeCases(@TempDir Path temp) throws Exception {
        Path gitRepo = Files.createDirectories(temp.resolve("git-repo"));
        assertTrue(LocalMobileLifecycle.restorePostRunPaths(gitRepo, null, s -> { }).isEmpty());
        assertTrue(LocalMobileLifecycle.restorePostRunPaths(gitRepo, List.of(), s -> { }).isEmpty());

        assertNull(LocalMobileLifecycle.validateSafeRestorePath(gitRepo, null));
        assertNull(LocalMobileLifecycle.validateSafeRestorePath(gitRepo, "   "));
        assertNull(LocalMobileLifecycle.validateSafeRestorePath(gitRepo, "."));

        Path outsideDir = Files.createDirectories(temp.resolve("outside-dir"));
        Files.writeString(outsideDir.resolve("nested.txt"), "x", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(gitRepo.resolve("linkdir"), outsideDir);
            assertNull(LocalMobileLifecycle.validateSafeRestorePath(gitRepo, "linkdir/nested.txt"));
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            // Symlink creation may require elevated privilege on some Windows hosts.
        }

        DashboardProcessStreamer.CommandResult initRes = DashboardProcessStreamer.execCapture(
                gitRepo, List.of("git", "init"), 10);
        if (initRes.exitCode() == 0) {
            DashboardProcessStreamer.execCapture(
                    gitRepo, List.of("git", "config", "user.email", "test@example.com"), 5);
            DashboardProcessStreamer.execCapture(
                    gitRepo, List.of("git", "config", "user.name", "Test User"), 5);
            Path tracked = gitRepo.resolve("config.json");
            Files.writeString(tracked, "{\"clean\":true}", StandardCharsets.UTF_8);
            DashboardProcessStreamer.execCapture(gitRepo, List.of("git", "add", "config.json"), 5);
            DashboardProcessStreamer.CommandResult commitRes = DashboardProcessStreamer.execCapture(
                    gitRepo, List.of("git", "commit", "-m", "initial"), 10);
            if (commitRes.exitCode() == 0) {
                Files.writeString(tracked, "{\"dirty\":true}", StandardCharsets.UTF_8);
                Path untracked = gitRepo.resolve("untracked.txt");
                Files.writeString(untracked, "temp", StandardCharsets.UTF_8);

                List<String> logs = new ArrayList<>();
                List<String> restored = LocalMobileLifecycle.restorePostRunPaths(
                        gitRepo, List.of("config.json", "untracked.txt", "  "), logs::add);
                assertEquals(List.of("config.json"), restored);
                assertEquals("{\"clean\":true}", Files.readString(tracked, StandardCharsets.UTF_8));
                assertTrue(logs.stream().anyMatch(l -> l.contains("Restored post-run path")));
                assertTrue(logs.stream().anyMatch(l -> l.contains("Warning: git checkout -- untracked.txt")));
            }
        }
    }

    @Test
    void coversDefaultTargetProviderPropertiesAndArtifactResolution(@TempDir Path temp) throws Exception {
        Path parent = Files.createDirectories(temp.resolve("workspace"));
        Path repo = Files.createDirectories(parent.resolve("main-repo"));
        Path sibling = Files.createDirectories(parent.resolve("sibling-app"));
        Files.writeString(sibling.resolve("demo.apk"), "apk-bytes", StandardCharsets.UTF_8);
        Path iosApp = Files.createDirectories(repo.resolve("build/Demo.app"));
        Files.writeString(iosApp.resolve("Info.plist"), "<plist/>", StandardCharsets.UTF_8);

        Path relDd = repo.resolve("wda-rel");
        Path relProd = Files.createDirectories(relDd.resolve("Build/Products/Debug-iphonesimulator"));
        Files.createDirectories(relProd.resolve("WebDriverAgentRunner-Runner.app"));
        Files.writeString(
                relDd.resolve("Build/Products/WebDriverAgentRunner_iphonesimulator18.2-arm64.xctestrun"),
                "<plist/>", StandardCharsets.UTF_8);

        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                mobile:
                  androidAppPaths:
                    - missing/first.apk
                    - ../sibling-app/demo.apk
                  iosSimAppPaths:
                    - missing/first.app
                    - build/Demo.app
                  iosBundleId: com.example.yaml.bundle
                  iosDerivedDataPrefix: wda-rel
                """, StandardCharsets.UTF_8);

        assertEquals("../sibling-app/demo.apk", DefaultTargetProvider.findLocalMobileArtifact(repo, "android"));
        assertEquals("build/Demo.app", DefaultTargetProvider.findLocalMobileArtifact(repo, "ios"));

        // Invalid wdaLocalPort (too low, too high) clamps to 8100; valid port passes through;
        // YAML iosBundleId & relative derivedDataPath with empty simOs emits usePrebuiltWDA=true
        List<String> iosLowPort = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of(
                        "wdaLocalPort", 80,
                        "mobileUdid", "SIM-UDID-1"));
        assertTrue(iosLowPort.contains("-Dmobile_wdaLocalPort=8100"));
        assertTrue(iosLowPort.contains("-Dmobile_udid=SIM-UDID-1"));
        assertTrue(iosLowPort.contains("-Dmobile_bundleId=com.example.yaml.bundle"));
        assertTrue(iosLowPort.contains("-Dmobile_derivedDataPath=wda-rel"));
        assertTrue(iosLowPort.contains("-Dmobile_usePrebuiltWDA=true"));
        assertTrue(iosLowPort.contains("-Dmobile_app=build/Demo.app"));

        // wdaLocalPort > 65535 -> 8100; ~/... derivedDataPath expansion; bundleId param fallback
        List<String> iosHighPort = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of(
                        "wdaLocalPort", 99999,
                        "bundleId", "com.example.param.bundle",
                        "derivedDataPath", "~/shaft-wda-dd"));
        assertTrue(iosHighPort.contains("-Dmobile_wdaLocalPort=8100"));
        assertTrue(iosHighPort.contains("-Dmobile_bundleId=com.example.param.bundle"));
        String expectedHome = System.getProperty("user.home", "");
        if (!expectedHome.isBlank()) {
            assertTrue(iosHighPort.contains("-Dmobile_derivedDataPath=" + expectedHome + "/shaft-wda-dd"));
        }

        // Valid custom port & unsafe derivedDataPath rejected
        List<String> iosCustomPort = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of(
                        "wdaLocalPort", 8200,
                        "derivedDataPath", "../escape-dd"));
        assertTrue(iosCustomPort.contains("-Dmobile_wdaLocalPort=8200"));
        assertTrue(iosCustomPort.stream().noneMatch(p -> p.startsWith("-Dmobile_derivedDataPath=")));

        // Android mobileUdid & explicit emulatorAvd (valid vs invalid)
        List<String> androidExplicit = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "android", Map.of(
                        "mobileUdid", "emulator-5554",
                        "emulatorAvd", "Pixel_API_36"));
        assertTrue(androidExplicit.contains("-Dmobile_udid=emulator-5554"));
        assertTrue(androidExplicit.contains("-Dmobile_deviceName=Pixel_API_36"));
        assertTrue(androidExplicit.contains("-Dmobile_app=../sibling-app/demo.apk"));

        List<String> androidBadInputs = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "android", Map.of(
                        "mobileUdid", "bad;udid",
                        "emulatorAvd", "bad;avd"));
        assertTrue(androidBadInputs.stream().noneMatch(p -> p.startsWith("-Dmobile_udid=")));
        assertTrue(androidBadInputs.stream().noneMatch(p -> p.startsWith("-Dmobile_deviceName=")));

        // Instance methods on DefaultTargetProvider
        SecretsStore secrets = new SecretsStore(repo);
        CloudTargetResolver resolver = new CloudTargetResolver(secrets);
        DefaultTargetProvider provider = new DefaultTargetProvider(resolver, secrets);
        assertEquals("../sibling-app/demo.apk", provider.resolveTarget(repo, "android", "local").get("stagedArtifact"));
        assertEquals("build/Demo.app", provider.resolveTarget(repo, "ios", "local").get("stagedArtifact"));
        assertNull(provider.resolveTarget(repo, "web", "local").get("stagedArtifact"));
        assertEquals(List.of(), provider.targetSystemProperties(repo, "web", "local", Map.of()));
        assertFalse(provider.targetSystemProperties(repo, "android", "local", Map.of()).isEmpty());
        assertNotNull(provider.targetSystemProperties(repo, "web", "browserstack", Map.of()));
        assertNotNull(provider.resolveRecommendedTarget(repo, "web").get("statusText"));
        assertNotNull(provider.resolveRecommendedTarget(repo, "android").get("statusText"));
        assertNotNull(provider.resolveRecommendedTarget(repo, "ios").get("statusText"));
    }
}
