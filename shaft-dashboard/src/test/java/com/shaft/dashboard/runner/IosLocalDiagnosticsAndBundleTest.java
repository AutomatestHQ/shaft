package com.shaft.dashboard.runner;

import com.shaft.dashboard.cloud.CloudTargetResolver;
import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.hooks.PreflightHookRunner;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.results.ResultInspector;
import com.shaft.dashboard.results.RunArchiver;
import com.shaft.dashboard.secrets.SecretsStore;
import com.shaft.dashboard.server.DashboardServer;
import com.shaft.dashboard.setup.AppiumSetupAction;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic unit &amp; contract tests for Issues #8942 and #8943:
 * WDA vs AUT DerivedData separation, DerivedData {@code .app} discovery,
 * booted simulator UDID propagation, Appium log flags/slicing, archiving,
 * verbose mobile log flags, and {@code /api/results/diagnostic-bundle}.
 */
class IosLocalDiagnosticsAndBundleTest {

    @Test
    void separatesWdaDerivedDataFromAutDerivedDataPrefixAndScansNewestApp(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("ios repo"));
        Path derivedRoot = Files.createDirectories(temp.resolve("Library/Developer/Xcode/DerivedData"));
        Path oldApp = Files.createDirectories(
                derivedRoot.resolve("DemoApp-oldhash/Build/Products/Debug-Staging-iphonesimulator/DemoApp.app"));
        Path newApp = Files.createDirectories(
                derivedRoot.resolve("DemoApp-newhash/Build/Products/Debug-Preprod-iphonesimulator/DemoApp.app"));
        Files.writeString(oldApp.resolve("Info.plist"), "<plist/>", StandardCharsets.UTF_8);
        Files.writeString(newApp.resolve("Info.plist"), "<plist/>", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(oldApp, FileTime.from(Instant.parse("2026-12-01T00:00:00Z")));
        Files.setLastModifiedTime(newApp, FileTime.from(Instant.parse("2026-12-31T00:00:00Z")));

        String autPrefix = derivedRoot.resolve("DemoApp").toString();
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                mobile:
                  iosSimAppPaths:
                    - missing/DemoApp.app
                  iosBundleId: com.example.demo
                  iosDerivedDataPrefix: "%s"
                """.formatted(autPrefix), StandardCharsets.UTF_8);

        List<String> props = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of(), (sim, bundle) -> false);
        assertTrue(props.contains("-Dmobile_derivedDataPath=target/wda-derived"),
                "AUT DerivedData prefix must never be passed as WDA derivedDataPath: " + props);
        assertTrue(props.contains("-Dmobile_app=" + newApp.toAbsolutePath().normalize()),
                "Newest simulator .app under iosDerivedDataPrefix must be discovered: " + props);
        assertFalse(props.contains("-Dmobile_showXcodeLog=true"));
        assertFalse(props.contains("-Dmobile_showIOSLog=true"));

        // Explicit verboseMobileLogs enables Xcode and iOS logs
        List<String> verboseProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of("verboseMobileLogs", true), (sim, bundle) -> false);
        assertTrue(verboseProps.contains("-Dmobile_showXcodeLog=true"));
        assertTrue(verboseProps.contains("-Dmobile_showIOSLog=true"));

        // Explicit mobile.iosWdaDerivedDataPath overrides default
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                mobile:
                  iosBundleId: com.example.demo
                  iosDerivedDataPrefix: "%s"
                  iosWdaDerivedDataPath: "target/custom-wda"
                """.formatted(autPrefix), StandardCharsets.UTF_8);
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repo);
        assertEquals("target/custom-wda", cfg.mobile().iosWdaDerivedDataPath());
        List<String> customWdaProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of(), (sim, bundle) -> false);
        assertTrue(customWdaProps.contains("-Dmobile_derivedDataPath=target/custom-wda"));
    }

    @Test
    void injectsBootedUdidAndEnsuresAppiumRunning(@TempDir Path temp) throws Exception {
        // Booted UDID appended only when missing and safe
        List<String> base = List.of("mvn", "test", "-DtargetOperatingSystem=IOS");
        List<String> injected = TestRunner.injectBootedSimulatorUdid(base, "38010B4A-1EE8-461E-BF07-E895430CE42D");
        assertTrue(injected.contains("-Dmobile_udid=38010B4A-1EE8-461E-BF07-E895430CE42D"));
        assertEquals(base, TestRunner.injectBootedSimulatorUdid(base, null));
        assertEquals(base, TestRunner.injectBootedSimulatorUdid(base, "   "));
        List<String> alreadySet = List.of("mvn", "test", "-Dmobile_udid=EXISTING-UDID");
        assertEquals(alreadySet, TestRunner.injectBootedSimulatorUdid(alreadySet, "OTHER-UDID"));
        assertEquals(base, TestRunner.injectBootedSimulatorUdid(base, "bad;udid"));

        // Directly call public AppiumSetupAction.ensureRunning against an ephemeral loopback stub (never touches port 4723)
        assertTrue(AppiumSetupAction.APPIUM_LOG_REL_PATH.endsWith("appium-4723.log"));
        HttpServer stub = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        try {
            stub.createContext("/status", exchange -> {
                byte[] body = "{\"value\":{\"ready\":true}}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            });
            stub.start();
            String stubUrl = "http://127.0.0.1:" + stub.getAddress().getPort();
            List<String> verboseLogs = new java.util.ArrayList<>();
            assertEquals(0, AppiumSetupAction.ensureRunning(temp, stubUrl, null, true, verboseLogs::add));
            assertTrue(verboseLogs.stream().anyMatch(line -> line.contains("already listening")), verboseLogs.toString());

            List<String> quietLogs = new java.util.ArrayList<>();
            assertEquals(0, AppiumSetupAction.ensureRunning(temp, stubUrl, null, false, quietLogs::add));
            assertTrue(quietLogs.stream().anyMatch(line -> line.contains("already listening")), quietLogs.toString());
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void coversDerivedDataEdgeCasesAndPreflightLogHelpers(@TempDir Path temp) throws Exception {
        assertEquals("", DefaultTargetProvider.scanDerivedDataForSimulatorApp(null));
        assertEquals("", DefaultTargetProvider.scanDerivedDataForSimulatorApp("   "));
        assertEquals("", DefaultTargetProvider.scanDerivedDataForSimulatorApp(temp.resolve("missing/Demo").toString()));

        Path derivedRoot = Files.createDirectories(temp.resolve("Library/Developer/Xcode/DerivedData"));
        Files.createDirectories(derivedRoot.resolve("Unrelated-hash/Build/Products/Debug-iphonesimulator/No.app"));
        Files.createDirectories(derivedRoot.resolve("Demo-hash/Build/Products/Debug-iphoneos/DeviceOnly.app"));
        assertEquals("", DefaultTargetProvider.scanDerivedDataForSimulatorApp(derivedRoot.resolve("Demo").toString()));

        // Backward-compatible 10-arg MobileConfig constructor defaults iosWdaDerivedDataPath to empty
        ShaftDashboardConfig.MobileConfig legacy = new ShaftDashboardConfig.MobileConfig(
                List.of(), "com.example.android", List.of(), List.of(), "com.example.ios",
                "wda-rel", "", List.of(), "", "");
        assertEquals("", legacy.iosWdaDerivedDataPath());

        // currentFileSize & sliceAppiumLog edge cases
        Path missing = temp.resolve("does-not-exist.log");
        assertEquals(0L, TestRunner.currentFileSize(missing));
        Path dest = temp.resolve("out/sliced.log");
        TestRunner.sliceAppiumLog(missing, 0L, dest, s -> s, 64);
        assertFalse(Files.exists(dest));

        Path src = temp.resolve("appium.log");
        Files.writeString(src, "0123456789abcdefghijklmnopqrstuvwxyz", StandardCharsets.UTF_8);
        TestRunner.sliceAppiumLog(src, Files.size(src), dest, s -> s, 64);
        assertFalse(Files.exists(dest), "Zero-delta slice should write nothing");
        TestRunner.sliceAppiumLog(src, 9999L, dest, s -> s, 10);
        String truncated = Files.readString(dest, StandardCharsets.UTF_8);
        assertTrue(truncated.contains("[truncated to last 10 bytes]"), truncated);
        assertTrue(truncated.endsWith("qrstuvwxyz"), truncated);

        // writeMobilePreflightLog filters relevant flags and redacts secrets
        String secretVal = "preflight_" + "tok_" + "88";
        Path preflight = temp.resolve("out/mobile-preflight.log");
        TestRunner.writeMobilePreflightLog(
                preflight,
                new TestRunner.RunContext("ios", "local", Map.of("verboseMobileLogs", true)),
                null,
                List.of("mvn", "test", "-DtargetOperatingSystem=IOS",
                        "-DexecutionAddress=127.0.0.1:4723",
                        "-Dmobile_token=" + secretVal,
                        "-DignoredProp=nope"),
                s -> s.replace(secretVal, "***"));
        String pfText = Files.readString(preflight, StandardCharsets.UTF_8);
        assertTrue(pfText.contains("platform=ios"));
        assertTrue(pfText.contains("verboseMobileLogs=true"));
        assertTrue(pfText.contains("resolvedUdid=\n"));
        assertTrue(pfText.contains("-DtargetOperatingSystem=IOS"));
        assertTrue(pfText.contains("-DexecutionAddress=127.0.0.1:4723"));
        assertTrue(pfText.contains("-Dmobile_token=***"));
        assertFalse(pfText.contains(secretVal));
        assertFalse(pfText.contains("-DignoredProp"));

        // finalizeLocalMobileDiagnostics copies appium-server.log to allure-results on skipped/failure/verbose
        Path repo = Files.createDirectories(temp.resolve("finalize-repo"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path allureDir = Files.createDirectories(repo.resolve("allure-results"));
        Path appiumLog = repo.resolve(AppiumSetupAction.APPIUM_LOG_REL_PATH);
        Files.createDirectories(appiumLog.getParent());
        Files.writeString(appiumLog, "line1\n", StandardCharsets.UTF_8);
        TestRunner runner = new TestRunner(repo, new DashboardProcessStreamer(repo));
        ResultInspector.RunOutcome skippedOutcome = new ResultInspector.RunOutcome(0, 0, 0, 1, 0);
        runner.finalizeLocalMobileDiagnostics(
                appiumLog, 0L, new TestRunner.RunContext("ios", "local", Map.of()),
                "SIM-1", 0, skippedOutcome, line -> {});
        assertTrue(Files.isRegularFile(allureDir.resolve("appium-server.log")));

        // Clean run without verboseMobileLogs does not overwrite/create appium-server.log in allure-results
        Files.deleteIfExists(allureDir.resolve("appium-server.log"));
        ResultInspector.RunOutcome cleanOutcome = new ResultInspector.RunOutcome(1, 0, 0, 0, 0);
        runner.finalizeLocalMobileDiagnostics(
                appiumLog, 0L, new TestRunner.RunContext("ios", "local", Map.of()),
                "SIM-1", 0, cleanOutcome, line -> {});
        assertFalse(Files.exists(allureDir.resolve("appium-server.log")));

        // Verbose failure triggers device-log-tail path (no-op off macOS for iOS) and still copies appium-server.log
        runner.finalizeLocalMobileDiagnostics(
                appiumLog, 0L, new TestRunner.RunContext("ios", "local", Map.of("verboseMobileLogs", true)),
                "SIM-1", 1, cleanOutcome, line -> {});
        assertTrue(Files.isRegularFile(allureDir.resolve("appium-server.log")));

        // Direct checks on resolveWdaDerivedDataRaw & looksLikeAppDerivedDataPrefix branches
        assertTrue(DefaultTargetProvider.looksLikeAppDerivedDataPrefix("/Users/a/Library/Developer/Xcode/DerivedData/HRSD/"));
        assertFalse(DefaultTargetProvider.looksLikeAppDerivedDataPrefix("/Users/a/Library/Developer/Xcode/DerivedData/WDA"));
        assertFalse(DefaultTargetProvider.looksLikeAppDerivedDataPrefix("/Users/a/Library/Developer/Xcode/DerivedData/WebDriverAgentRunner"));
        assertFalse(DefaultTargetProvider.looksLikeAppDerivedDataPrefix("wda-rel"));
        assertEquals("param-wda", DefaultTargetProvider.resolveWdaDerivedDataRaw(legacy, Map.of("derivedDataPath", "param-wda")));
        assertEquals("wda-rel", DefaultTargetProvider.resolveWdaDerivedDataRaw(legacy, Map.of()));
        assertEquals("target/wda-derived", DefaultTargetProvider.resolveWdaDerivedDataRaw(ShaftDashboardConfig.MobileConfig.empty(), Map.of()));

        // buildLocalMobileProperties with invalid wdaLocalPort & unsafe derivedDataPath falls back cleanly
        List<String> iosFallbackProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of("wdaLocalPort", 80, "derivedDataPath", "../bad", "simOs", "18.2", "simDevice", "iPhone 16", "mobileUdid", "SIM-1"),
                (sim, bundle) -> false);
        assertTrue(iosFallbackProps.contains("-Dmobile_wdaLocalPort=8100"), iosFallbackProps.toString());
        assertFalse(iosFallbackProps.stream().anyMatch(p -> p.startsWith("-Dmobile_derivedDataPath=")));

        // findLocalMobileArtifact for android & ios (missing vs present) + resolveArtifactPath
        assertEquals("", DefaultTargetProvider.findLocalMobileArtifact(repo, "android"));
        Path apk = Files.createDirectories(repo.resolve("target/apk")).resolve("app-under-test.apk");
        Files.writeString(apk, "apk", StandardCharsets.UTF_8);
        assertEquals("target/apk/app-under-test.apk", DefaultTargetProvider.findLocalMobileArtifact(repo, "android"));
        assertEquals("", DefaultTargetProvider.findLocalMobileArtifact(repo, "ios"));
        Path iosApp = Files.createDirectories(repo.resolve("target/ios/app.app"));
        assertEquals("target/ios/app.app", DefaultTargetProvider.findLocalMobileArtifact(repo, "ios"));
        assertEquals(iosApp.toAbsolutePath().normalize(), runner.resolveArtifactPath("target/ios/app.app"));
        assertEquals(iosApp.toAbsolutePath().normalize(), runner.resolveArtifactPath(iosApp.toAbsolutePath().toString()));

        // finalizeLocalMobileDiagnostics covers broken, hasFailures, exitCode != 0, and appendDeviceLogTailOnFailure branches
        Files.deleteIfExists(allureDir.resolve("appium-server.log"));
        runner.finalizeLocalMobileDiagnostics(
                appiumLog, 0L, new TestRunner.RunContext("ios", "local", Map.of()),
                "SIM-1", 0, new ResultInspector.RunOutcome(0, 0, 1, 0, 0), line -> {});
        assertTrue(Files.isRegularFile(allureDir.resolve("appium-server.log")));
        Files.deleteIfExists(allureDir.resolve("appium-server.log"));
        runner.finalizeLocalMobileDiagnostics(
                appiumLog, 0L, new TestRunner.RunContext("ios", "local", Map.of()),
                "SIM-1", 0, new ResultInspector.RunOutcome(0, 1, 0, 0, 0), line -> {});
        assertTrue(Files.isRegularFile(allureDir.resolve("appium-server.log")));
        Files.deleteIfExists(allureDir.resolve("appium-server.log"));
        runner.finalizeLocalMobileDiagnostics(
                appiumLog, 0L, new TestRunner.RunContext("ios", "local", Map.of()),
                "SIM-1", 2, cleanOutcome, line -> {});
        assertTrue(Files.isRegularFile(allureDir.resolve("appium-server.log")));
        runner.appendDeviceLogTailOnFailure(
                new TestRunner.RunContext("web", "local", Map.of("verboseMobileLogs", true)),
                null, repo.resolve("target/shaft-dashboard/noop.log"), line -> {});
        assertFalse(Files.exists(repo.resolve("target/shaft-dashboard/noop.log")));
        runner.appendDeviceLogTailOnFailure(
                new TestRunner.RunContext("android", "local", Map.of("verboseMobileLogs", true)),
                null, repo.resolve("target/shaft-dashboard/android-tail.log"), line -> {});

        // expandHomePrefix branch via iosDerivedDataPrefix starting with ~/
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                mobile:
                  iosBundleId: com.example.demo
                  iosDerivedDataPrefix: "~/Library/Developer/Xcode/DerivedData/NonExistentDemo"
                """, StandardCharsets.UTF_8);
        List<String> homePrefixProps = DefaultTargetProvider.buildLocalMobileProperties(
                repo, "ios", Map.of(), (sim, bundle) -> false);
        assertTrue(homePrefixProps.contains("-Dmobile_derivedDataPath=target/wda-derived"), homePrefixProps.toString());

        // Additional branch coverage for scanDerivedDataForSimulatorApp & helper edge cases
        assertEquals("", DefaultTargetProvider.scanDerivedDataForSimulatorApp(derivedRoot.resolve("../escape").toString()));
        Path exactDir = Files.createDirectories(derivedRoot.resolve("ExactDemo/Build/Products/Debug-iphonesimulator"));
        Path olderExact = Files.createDirectories(exactDir.resolve("Older.app"));
        Path newerExact = Files.createDirectories(exactDir.resolve("Newer.app"));
        Files.setLastModifiedTime(olderExact, FileTime.from(Instant.parse("2026-10-01T00:00:00Z")));
        Files.setLastModifiedTime(newerExact, FileTime.from(Instant.parse("2026-11-01T00:00:00Z")));
        Files.writeString(exactDir.resolve("NotADir.app"), "x", StandardCharsets.UTF_8);
        Files.writeString(exactDir.resolve("PlainFile.txt"), "x", StandardCharsets.UTF_8);
        Files.writeString(derivedRoot.resolve("ExactDemo-file"), "x", StandardCharsets.UTF_8);
        Files.createDirectories(derivedRoot.resolve("ExactDemo-noproducts/Build"));
        assertEquals(newerExact.toAbsolutePath().normalize().toString(),
                DefaultTargetProvider.scanDerivedDataForSimulatorApp(derivedRoot.resolve("ExactDemo").toString()));
        assertTrue(DefaultTargetProvider.looksLikeAppDerivedDataPrefix("/tmp/DerivedData/MyApp"));
        assertEquals("target/wda-derived",
                DefaultTargetProvider.resolveWdaDerivedDataRaw(
                        new ShaftDashboardConfig.MobileConfig(
                                List.of(), "a", List.of(), List.of(), "b",
                                "/Users/a/Library/Developer/Xcode/DerivedData/HRSD", "", List.of(), "", ""),
                        Map.of()));
        assertEquals("target/wda-derived",
                DefaultTargetProvider.resolveWdaDerivedDataRaw(
                        new ShaftDashboardConfig.MobileConfig(
                                List.of(), "a", List.of(), List.of(), "b",
                                "", "", List.of(), "", ""),
                        Map.of("derivedDataPath", "   ")));
        assertEquals("explicit-wda",
                DefaultTargetProvider.resolveWdaDerivedDataRaw(
                        new ShaftDashboardConfig.MobileConfig(
                                List.of(), "a", List.of(), List.of(), "b",
                                "", "explicit-wda", "", List.of(), "", ""),
                        Map.of()));

        // Additional TestRunner sliceAppiumLog, writeMobilePreflightLog, currentFileSize & finalize branches
        assertEquals(0L, TestRunner.currentFileSize(exactDir));
        Path negOffsetOut = temp.resolve("neg-offset.log");
        TestRunner.sliceAppiumLog(src, -5L, negOffsetOut, s -> s, 1024);
        assertEquals("0123456789abcdefghijklmnopqrstuvwxyz", Files.readString(negOffsetOut, StandardCharsets.UTF_8));
        Path pfWithUdid = temp.resolve("pf-udid.log");
        TestRunner.writeMobilePreflightLog(
                pfWithUdid,
                new TestRunner.RunContext("android", "local", Map.of()),
                "emulator-5554",
                List.of("mvn", "-Dmobile_udid=emulator-5554"),
                s -> s);
        assertTrue(Files.readString(pfWithUdid, StandardCharsets.UTF_8).contains("resolvedUdid=emulator-5554"));

        // Non-existent allure dir and missing appium log branches in finalizeLocalMobileDiagnostics
        Path bareRepo = Files.createDirectories(temp.resolve("bare-finalize-repo"));
        Files.writeString(bareRepo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        TestRunner bareRunner = new TestRunner(bareRepo, new DashboardProcessStreamer(bareRepo));
        bareRunner.finalizeLocalMobileDiagnostics(
                bareRepo.resolve("missing.log"), 0L,
                new TestRunner.RunContext("ios", "local", Map.of()),
                null, 0, new ResultInspector.RunOutcome(1, 0, 0, 0, 0), line -> {});
        bareRunner.finalizeLocalMobileDiagnostics(
                appiumLog, 0L,
                new TestRunner.RunContext("ios", "local", Map.of("verboseMobileLogs", true)),
                "SIM-1", 0, new ResultInspector.RunOutcome(1, 0, 0, 0, 0), line -> {});
        // Exercise ios device-log-tail path off macOS and android with empty adb fallback
        Path tailTarget = bareRepo.resolve("target/shaft-dashboard/tail-check.log");
        bareRunner.appendDeviceLogTailOnFailure(
                new TestRunner.RunContext("ios", "local", Map.of("verboseMobileLogs", true)),
                "", tailTarget, line -> {});
        // Exercise archive fallback & empty/oversized console snapshot in ApiRouteSupport
        Files.createDirectories(bareRepo.resolve("target/run-archive/empty-arch"));
        Files.createDirectories(bareRepo.resolve("target/shaft-dashboard"));
        Files.writeString(bareRepo.resolve("target/shaft-dashboard/appium-4723.log"), "fallback-appium\n", StandardCharsets.UTF_8);
        DashboardProcessStreamer bigStreamer = new DashboardProcessStreamer(bareRepo);
        bigStreamer.logSystem("c".repeat(1024 * 1024 + 64));
        DashboardServer bareServer = new DashboardServer(bareRepo);
        int barePort = bareServer.start(0);
        try {
            HttpClient http2 = HttpClient.newHttpClient();
            HttpResponse<byte[]> fbResp = http2.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + barePort + "/api/results/diagnostic-bundle?archive=empty-arch"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, fbResp.statusCode());
            Set<String> fbEntries = new HashSet<>();
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(fbResp.body()))) {
                ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    fbEntries.add(ze.getName());
                }
            }
            assertTrue(fbEntries.contains("appium-server.log"), fbEntries.toString());
            assertTrue(fbEntries.contains("dashboard-console.log"), fbEntries.toString());
            // RunArchiver archives diagnostic-only runs when last-run-appium.log exists, and returns null when empty
            assertNotNull(new RunArchiver().archiveRunResults(bareRepo, "diag-only", "ios", null));
            Path trulyEmpty = Files.createDirectories(temp.resolve("truly-empty-repo"));
            assertEquals(null, new RunArchiver().archiveRunResults(trulyEmpty, "none", "ios", null));

            // Additional branch coverage for ApiRouteSupport validation/symlinks
            assertEquals(200, http2.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + barePort + "/api/results/diagnostic-bundle?archive=%20%20"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()).statusCode());
            assertEquals(403, http2.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + barePort + "/api/results/diagnostic-bundle?archive=a%5Cb"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            Path symArch = Files.createDirectories(bareRepo.resolve("target/run-archive/sym-arch"));
            Files.createSymbolicLink(symArch.resolve("appium-server.log"), bareRepo.resolve("target/shaft-dashboard/appium-4723.log"));
            assertEquals(200, http2.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + barePort + "/api/results/diagnostic-bundle?archive=sym-arch"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()).statusCode());
        } finally {
            bareServer.stop();
        }

        // Additional branch coverage for TestRunner null redactor, IOException guards, macOS tail command, and DefaultTargetProvider
        assertTrue(DefaultTargetProvider.looksLikeAppDerivedDataPrefix("/tmp/DerivedData/MyApp///"));
        assertFalse(DefaultTargetProvider.looksLikeAppDerivedDataPrefix("just-a-relative-name"));
        TestRunner.sliceAppiumLog(src, 0L, exactDir, s -> s, 1024);
        TestRunner.writeMobilePreflightLog(
                exactDir,
                new TestRunner.RunContext("ios", "local", Map.of()),
                "SIM-1",
                List.of("mvn"),
                s -> s);
        Path copyErrRepo = Files.createDirectories(temp.resolve("copy-err-repo"));
        Files.writeString(copyErrRepo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path copyErrAllure = Files.createDirectories(copyErrRepo.resolve("allure-results"));
        Path blockingDir = Files.createDirectories(copyErrAllure.resolve("appium-server.log"));
        Files.writeString(blockingDir.resolve("keep"), "x", StandardCharsets.UTF_8);
        SecretsStore copySecrets = new SecretsStore(copyErrRepo);
        ResultInspector copyInspector = new ResultInspector(copyErrRepo);
        TestRunner macNullRedactorRunner = new TestRunner(
                copyErrRepo,
                new DashboardProcessStreamer(copyErrRepo),
                copyInspector,
                new DefaultTargetProvider(new CloudTargetResolver(copySecrets), copySecrets),
                new DefaultExecutionPlanBuilder(copyInspector),
                new PreflightHookRunner(copyErrRepo, copySecrets),
                "macos",
                null);
        macNullRedactorRunner.finalizeLocalMobileDiagnostics(
                appiumLog, 0L,
                new TestRunner.RunContext("ios", "local", Map.of("verboseMobileLogs", true)),
                "", 1, new ResultInspector.RunOutcome(0, 0, 1, 0, 0), line -> {});
        macNullRedactorRunner.finalizeLocalMobileDiagnostics(
                appiumLog, 0L,
                new TestRunner.RunContext("ios", "local", Map.of("verboseMobileLogs", true)),
                "SIM-42", 1, new ResultInspector.RunOutcome(0, 0, 1, 0, 0), line -> {});
    }

    @Test
    void slicesRedactedAppiumLogArchivesAndServesDiagnosticBundleZip(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("diag-repo"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);

        SecretsStore secrets = new SecretsStore(repo);
        String secretVal = "fixture_" + "redact_" + "val99";
        secrets.updateSecrets(Map.of("test.redactKey", secretVal));

        Path appiumLog = repo.resolve(AppiumSetupAction.APPIUM_LOG_REL_PATH);
        Files.createDirectories(appiumLog.getParent());
        Files.writeString(appiumLog, "old-run-line\n", StandardCharsets.UTF_8);
        long offset = TestRunner.currentFileSize(appiumLog);
        String synAppiumTok = "fixture_" + "appium_" + "tok987";
        String synBearerTok = "fixture_" + "bearer_" + "diag654";
        String synSessionId = "fixture_" + "sid_" + "321";
        String synDirectTok = "fixture_" + "archive_" + "tok42";
        Files.writeString(appiumLog,
                "old-run-line\n2027-01-01 12:00:00 [Appium] session created with " + secretVal
                        + "\n2027-01-02 Appium started --session-override token=" + synAppiumTok
                        + " Authorization: Bearer " + synBearerTok + " session_id=" + synSessionId + "\n",
                StandardCharsets.UTF_8);

        Path lastRun = repo.resolve(TestRunner.LAST_RUN_APPIUM_LOG_REL);
        TestRunner.sliceAppiumLog(appiumLog, offset, lastRun, secrets::redact, 64 * 1024);
        String sliced = Files.readString(lastRun, StandardCharsets.UTF_8);
        assertFalse(sliced.contains("old-run-line"), "Delta slice must omit prior run lines");
        assertFalse(sliced.contains(secretVal), "Delta slice must redact secrets");
        assertFalse(sliced.contains(synAppiumTok), "Delta slice must redact generic token= values");
        assertFalse(sliced.contains(synBearerTok), "Delta slice must redact generic Bearer tokens");
        assertFalse(sliced.contains(synSessionId), "Delta slice must redact generic session_id values");
        assertTrue(sliced.contains("session created"));

        // Write preflight log & archive
        Path preflightLog = repo.resolve(TestRunner.MOBILE_PREFLIGHT_LOG_REL);
        Files.writeString(preflightLog, "platform=ios\nresolvedUdid=SIM-1\n", StandardCharsets.UTF_8);
        String archived = new RunArchiver().archiveRunResults(repo, "ios-diag", "ios", null);
        assertNotNull(archived);
        Path archivedDir = repo.resolve("target/run-archive").resolve(archived);
        assertTrue(Files.isRegularFile(archivedDir.resolve("appium-server.log")));
        assertTrue(Files.isRegularFile(archivedDir.resolve("mobile-preflight.log")));
        // Also append a synthetic unredacted line directly to archived appium-server.log to prove ZIP export redacts on read
        Files.writeString(archivedDir.resolve("appium-server.log"),
                Files.readString(archivedDir.resolve("appium-server.log"), StandardCharsets.UTF_8)
                        + "2027-01-02 Appium started --session-override token=" + synDirectTok + "\n",
                StandardCharsets.UTF_8);

        // Verify /api/results/diagnostic-bundle returns valid ZIP even with no Allure results
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
        streamer.logSystem("dashboard booted");
        DashboardServer server = new DashboardServer(repo);
        int port = server.start(0);
        try {
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<byte[]> resp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/results/diagnostic-bundle?archive=" + archived))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, resp.statusCode());
            assertTrue(resp.headers().firstValue("Content-Type").orElse("").contains("application/zip"));

            Set<String> entries = new HashSet<>();
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(resp.body()))) {
                ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    entries.add(ze.getName());
                    if ("appium-server.log".equals(ze.getName())) {
                        String body = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                        assertFalse(body.contains(secretVal));
                        assertFalse(body.contains(synDirectTok));
                        assertTrue(body.contains("--session-override token=***"));
                        assertTrue(body.contains("session created"));
                    }
                }
            }
            assertTrue(entries.contains("appium-server.log"), entries.toString());
            assertTrue(entries.contains("mobile-preflight.log"), entries.toString());
            assertTrue(entries.contains("dashboard-console.log"), entries.toString());

            // Also exercise workspace fallback (no ?archive= query), oversized log truncation, and missing archive (404)
            Files.writeString(repo.resolve(TestRunner.LAST_RUN_APPIUM_LOG_REL), "x".repeat(2 * 1024 * 1024 + 32), StandardCharsets.UTF_8);
            HttpResponse<byte[]> currentResp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/results/diagnostic-bundle"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, currentResp.statusCode());
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(currentResp.body()))) {
                ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    if ("appium-server.log".equals(ze.getName())) {
                        String body = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                        assertTrue(body.startsWith("[truncated to last "), "Oversized diagnostic log must be truncated");
                    }
                }
            }

            HttpResponse<String> missingResp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/results/diagnostic-bundle?archive=nonexistent-run"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(404, missingResp.statusCode());

            // Reject traversal
            HttpResponse<String> bad = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/results/diagnostic-bundle?archive=..%2Fetc"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, bad.statusCode());

            // Also cover null-log path (missing appium/preflight logs) and present allure-results export path
            Path emptyRepo = Files.createDirectories(temp.resolve("empty-diag-repo"));
            Files.writeString(emptyRepo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
            Path emptyAllure = Files.createDirectories(emptyRepo.resolve("allure-results"));
            Files.writeString(emptyAllure.resolve("one-result.json"),
                    "{\"uuid\":\"u1\",\"name\":\"t1\",\"status\":\"passed\",\"stage\":\"finished\",\"start\":1,\"stop\":2}",
                    StandardCharsets.UTF_8);
            DashboardServer emptyServer = new DashboardServer(emptyRepo);
            int emptyPort = emptyServer.start(0);
            try {
                HttpResponse<byte[]> emptyResp = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + emptyPort + "/api/results/diagnostic-bundle"))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, emptyResp.statusCode());
                Set<String> emptyEntries = new HashSet<>();
                try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(emptyResp.body()))) {
                    ZipEntry ze;
                    while ((ze = zis.getNextEntry()) != null) {
                        emptyEntries.add(ze.getName());
                    }
                }
                assertTrue(emptyEntries.contains("dashboard-console.log"), emptyEntries.toString());
                assertFalse(emptyEntries.contains("appium-server.log"), emptyEntries.toString());
                assertFalse(emptyEntries.contains("mobile-preflight.log"), emptyEntries.toString());
            } finally {
                emptyServer.stop();
            }
        } finally {
            server.stop();
        }
    }
}
