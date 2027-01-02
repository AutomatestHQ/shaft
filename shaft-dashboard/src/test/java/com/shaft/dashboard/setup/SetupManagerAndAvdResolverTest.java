package com.shaft.dashboard.setup;

import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.probe.SystemProbe;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SetupManagerAndAvdResolverTest {

    @Test
    void resolvesCompatibleAvdsWithApiCapAndSelfHealsTargetAndroidZero(@TempDir Path avdHome) throws Exception {
        // Unusable API 37 AVD skipped
        Files.writeString(avdHome.resolve("Pixel_API_37.ini"), "path=" + avdHome.resolve("Pixel_API_37.avd") + "\ntarget=android-37\n", StandardCharsets.UTF_8);
        Path avd37 = Files.createDirectories(avdHome.resolve("Pixel_API_37.avd"));
        Files.writeString(avd37.resolve("config.ini"), "image.sysdir.1=system-images/android-37/google_apis/arm64-v8a/\n", StandardCharsets.UTF_8);

        // Broken target=android-0 AVD self-healed to API 36 (4KB image preferred over ps16k)
        Path avd36 = Files.createDirectories(avdHome.resolve("Pixel_API_36.avd"));
        Files.writeString(avdHome.resolve("Pixel_API_36.ini"), "path=" + avd36 + "\ntarget=android-0\n", StandardCharsets.UTF_8);
        Files.writeString(avd36.resolve("config.ini"), "image.sysdir.1=system-images/android-36/google_apis_playstore/arm64-v8a/\n", StandardCharsets.UTF_8);

        // 16KB page-size AVD ranked below 4KB
        Path avd16k = Files.createDirectories(avdHome.resolve("Pixel_API_35_16K.avd"));
        Files.writeString(avdHome.resolve("Pixel_API_35_16K.ini"), "path=" + avd16k + "\ntarget=android-35\n", StandardCharsets.UTF_8);
        Files.writeString(avd16k.resolve("config.ini"), "image.sysdir.1=system-images/android-35/google_apis_ps16k/arm64-v8a/\n", StandardCharsets.UTF_8);

        AndroidAvdResolver.AvdCandidate best = AndroidAvdResolver.selectBestCompatibleAvd(avdHome, null);
        assertNotNull(best);
        assertEquals("Pixel_API_36", best.name());
        assertEquals(36, best.apiLevel());
        assertTrue(best.fourKbImage());
        assertTrue(best.healedTarget());
        assertTrue(Files.readString(avdHome.resolve("Pixel_API_36.ini"), StandardCharsets.UTF_8).contains("target=android-36"));

        List<AndroidAvdResolver.AvdCandidate> compatible = AndroidAvdResolver.listCompatibleAvds(avdHome);
        assertEquals(2, compatible.size());

        AndroidAvdResolver.AvdCandidate requested = AndroidAvdResolver.selectBestCompatibleAvd(avdHome, "Pixel_API_35_16K");
        assertNotNull(requested);
        assertEquals("Pixel_API_35_16K", requested.name());
        assertFalse(requested.fourKbImage());

        assertNull(AndroidAvdResolver.selectBestCompatibleAvd(avdHome.resolve("missing"), null));
        assertEquals(avdHome.resolve(".android/avd"), AndroidAvdResolver.resolveAvdHome(Map.of(), avdHome.toString()));
        assertEquals(avdHome, AndroidAvdResolver.resolveAvdHome(Map.of("ANDROID_AVD_HOME", avdHome.toString()), "/tmp"));
    }

    @Test
    void guidesSetupAndValidatesAllowlistedSetupActions(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
        SystemProbe probe = new SystemProbe(repo);
        SetupManager mgr = new SetupManager(repo, streamer, probe);

        Map<String, Object> guide = mgr.getSetupGuide();
        assertNotNull(guide.get("osFamily"));
        assertTrue(((List<?>) guide.get("availableActions")).containsAll(
                List.of("auto-prepare", "start-appium", "stop-appium", "boot-emulator", "kill-emulator",
                        "boot-simulator", "shutdown-simulator", "install-playwright")));

        assertThrows(IllegalArgumentException.class, () -> mgr.executeAction(null));
        assertThrows(IllegalArgumentException.class, () -> mgr.executeAction(Map.of("action", "rm-rf-root")));
        assertThrows(IllegalArgumentException.class, () -> mgr.executeAction(Map.of(
                "action", "boot-emulator", "avdName", "bad;avd")));

        // Register custom test action to exercise async task launch cleanly
        mgr.register(new SetupAction() {
            @Override
            public String actionId() {
                return "custom-noop";
            }

            @Override
            public int execute(Path r, Map<String, Object> req, java.util.function.Consumer<String> log) {
                log.accept("custom action ok");
                return 0;
            }
        });
        Map<String, Object> res = mgr.executeAction(Map.of("action", "custom-noop"));
        assertEquals(true, res.get("accepted"));
        assertEquals("custom-noop", res.get("action"));

        // Emulator command builder, headless resolution & SetupAction dry-paths
        assertTrue(EmulatorSetupAction.resolveEmulatorHeadless(Map.of(), "linux", Map.of()));
        assertFalse(EmulatorSetupAction.resolveEmulatorHeadless(Map.of(), "linux", Map.of("DISPLAY", ":0")));
        assertTrue(EmulatorSetupAction.resolveEmulatorHeadless(Map.of("headless", false), "linux", Map.of()));
        assertTrue(EmulatorSetupAction.resolveEmulatorHeadless(Map.of(), "macos", Map.of("CI", "true")));
        List<String> linuxEmu = EmulatorSetupAction.buildEmulatorCommand("emulator", "Pixel_API_36", "linux", true);
        assertTrue(linuxEmu.contains("swiftshader_indirect"));
        assertTrue(linuxEmu.contains("-no-window"));
        List<String> macEmu = EmulatorSetupAction.buildEmulatorCommand("emulator", "Pixel_API_36", "macos", false);
        assertTrue(macEmu.contains("auto"));
        assertFalse(macEmu.contains("-no-window"));

        List<String> defaultAppium = AppiumSetupAction.buildStartCommand("linux", "/usr/bin/appium");
        assertTrue(defaultAppium.contains("4723"));
        assertTrue(defaultAppium.contains("--log-timestamp"));
        assertTrue(defaultAppium.contains("info:info"));
        List<String> verboseAppium = AppiumSetupAction.buildStartCommand("linux", "/usr/bin/appium", true);
        assertTrue(verboseAppium.contains("--log-timestamp"));
        assertTrue(verboseAppium.contains("debug"));
        assertTrue(AppiumSetupAction.buildStartCommand("windows", "appium.cmd").stream().anyMatch(s -> s.contains("cmd")));

        List<String> logs = new java.util.ArrayList<>();
        IosSimulatorSetupAction simAction = new IosSimulatorSetupAction(false);
        if (!"macos".equals(com.shaft.dashboard.internal.HostEnvSupport.detectOsFamily())) {
            assertEquals(1, simAction.execute(repo, Map.of(), logs::add));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new IosSimulatorSetupAction(true).execute(repo, Map.of("simDevice", "bad;id"), logs::add));
        assertThrows(IllegalArgumentException.class,
                () -> new EmulatorSetupAction(true).execute(repo, Map.of("avd", "bad;avd"), logs::add));
        AutoPrepareSetupAction autoPrep = new AutoPrepareSetupAction(probe);
        assertEquals("auto-prepare", autoPrep.actionId());
        assertEquals(0, autoPrep.execute(repo, Map.of("platform", "unknown-os"), logs::add));
        assertFalse(logs.isEmpty());

        assertEquals("boot-emulator", new EmulatorSetupAction(true).actionId());
        assertEquals("kill-emulator", new EmulatorSetupAction(false).actionId());
        assertEquals("start-appium", new AppiumSetupAction(true, probe).actionId());
        assertEquals("stop-appium", new AppiumSetupAction(false, probe).actionId());
        assertEquals("install-playwright", new PlaywrightSetupAction().actionId());
        // Exercise Playwright with isolated fake ./mvnw wrapper + non-daemon missing-bin guards cleanly
        Path fakeMvnw = repo.resolve("mvnw");
        Files.writeString(fakeMvnw, "#!/bin/sh\nexit 0\n", StandardCharsets.UTF_8);
        fakeMvnw.toFile().setExecutable(true);
        Files.writeString(repo.resolve("mvnw.cmd"), "@echo off\r\nexit /b 0\r\n", StandardCharsets.UTF_8);
        assertEquals(0, autoPrep.execute(repo, Map.of("platform", "web"), logs::add));
        String os = com.shaft.dashboard.internal.HostEnvSupport.detectOsFamily();
        if (com.shaft.dashboard.internal.HostEnvSupport.resolveExecutable(os, "emulator") == null) {
            assertEquals(1, new EmulatorSetupAction(true).execute(repo, Map.of(), logs::add));
        }
        if (com.shaft.dashboard.internal.HostEnvSupport.resolveExecutable(os, "appium") == null
                && !Objects.equals(true, probe.probeAppiumStatus("http://127.0.0.1:1").get("ready"))) {
            assertEquals(1, new AppiumSetupAction(true, probe, "http://127.0.0.1:1").execute(repo, Map.of(), logs::add));
        }

        // Action aliases, MobileRemediationActions.tuneAvdConfigIni (target=android-0 heal + RAM/CPU), and iOS Simulator UDID resolver
        mgr.register(new SetupAction() {
            @Override
            public String actionId() {
                return "start-appium";
            }

            @Override
            public int execute(Path r, Map<String, Object> req, java.util.function.Consumer<String> log) {
                return 0;
            }
        });
        assertEquals(true, mgr.executeAction(Map.of("action", "appium-start")).get("accepted"));
        assertEquals("appium-start", mgr.executeAction(Map.of("action", "appium-start")).get("action"));
        for (String id : List.of("boot-emulator", "boot-simulator")) {
            mgr.register(new SetupAction() {
                @Override
                public String actionId() {
                    return id;
                }

                @Override
                public int execute(Path r, Map<String, Object> req, java.util.function.Consumer<String> log) {
                    return 0;
                }
            });
        }
        assertEquals(true, mgr.executeAction(Map.of("action", "boot-emulator")).get("accepted"));
        assertEquals(true, mgr.executeAction(Map.of("action", "start-emulator")).get("accepted"));
        assertEquals(true, mgr.executeAction(Map.of("action", "boot-simulator")).get("accepted"));
        assertEquals(true, mgr.executeAction(Map.of("action", "start-ios-sim")).get("accepted"));
        assertTrue(((List<?>) mgr.getSetupGuide().get("availableActions")).containsAll(
                List.of("install-appium", "install-appium-drivers", "create-default-avd",
                        "xcode-first-launch", "download-ios-runtime", "reset-host-proxy", "device-reset")));
        Path avdHome = Files.createDirectories(repo.resolve(".android/avd"));
        Path avdDir = Files.createDirectories(avdHome.resolve("Pixel.avd"));
        Files.writeString(avdHome.resolve("Pixel.ini"), "target=android-0\n", StandardCharsets.UTF_8);
        Files.writeString(avdDir.resolve("config.ini"),
                "image.sysdir.1=system-images/android-34/google_apis/arm64-v8a/\nhw.ramSize=1536\n",
                StandardCharsets.UTF_8);
        MobileRemediationActions.tuneAvdConfigIni(avdHome, "Pixel", logs::add);
        String tunedIni = Files.readString(avdDir.resolve("config.ini"), StandardCharsets.UTF_8);
        assertTrue(tunedIni.contains("hw.keyboard=yes"));
        assertTrue(tunedIni.contains("hw.ramSize=3072"));
        assertTrue(tunedIni.contains("disk.dataPartition.size=6144M"));
        AndroidAvdResolver.AvdCandidate healed = AndroidAvdResolver.selectBestCompatibleAvd(avdHome, "Pixel");
        assertNotNull(healed);
        assertFalse(Files.readString(avdHome.resolve("Pixel.ini"), StandardCharsets.UTF_8).contains("target=android-0"));

        assertNull(IosSimulatorSetupAction.resolveBootTarget(repo, "", "99.9"));
        assertEquals("CUSTOM_UDID", IosSimulatorSetupAction.resolveBootTarget(repo, "CUSTOM_UDID", ""));
        assertEquals("IPH16-BOOTED", IosSimulatorSetupAction.parseBootTargetFromSimctlJson(
                "{\"devices\":{\"com.apple.CoreSimulator.SimRuntime.iOS-18-2\":[{\"name\":\"iPhone 16 Pro\",\"udid\":\"IPH16-BOOTED\",\"state\":\"Booted\",\"isAvailable\":true}]}}",
                "", ""));
        assertNull(IosSimulatorSetupAction.parseBootTargetFromSimctlJson("{\"devices\":{\"truncated\":", "", ""));
        assertEquals("booted", IosSimulatorSetupAction.parseBootTargetFromSimctlJson("{\"devices\":{\"truncated\":", "booted", ""));

        // IosSimulatorSetupAction simulator picker, shutdown, non-macOS executeForOs, and Appium/Emulator helpers
        Map<String, Object> simDevices = Map.of(
                "com.apple.CoreSimulator.SimRuntime.iOS-17-5", List.of(
                        Map.of("name", "iPad Pro", "udid", "IPAD1", "state", "Booted", "isAvailable", true),
                        Map.of("name", "iPhone 15", "udid", "IPH15", "state", "Shutdown", "isAvailable", true)),
                "com.apple.CoreSimulator.SimRuntime.iOS-18-2", List.of(
                        Map.of("name", "iPhone 16", "udid", "IPH16-UNAVAIL", "state", "Shutdown", "isAvailable", false),
                        Map.of("name", "iPhone 16 Pro", "udid", "IPH16-BOOTED", "state", "Booted", "isAvailable", true)));
        assertEquals("IPH16-BOOTED", IosSimulatorSetupAction.pickBestIphoneSimulatorUdid(simDevices, ""));
        assertEquals("IPH15", IosSimulatorSetupAction.pickBestIphoneSimulatorUdid(simDevices, "17.5"));
        assertEquals(1, new IosSimulatorSetupAction(true).executeForOs(repo, "linux", Map.of(), logs::add));
        assertEquals(1, new IosSimulatorSetupAction(false).executeForOs(
                repo, "macos", Map.of("simDevice", "NONEXISTENT_UDID"), logs::add));
        assertEquals(1, IosSimulatorSetupAction.bootSimulator(repo, "NONEXISTENT", logs::add));

        // MobileRemediationActions & AppiumSetupAction & EmulatorSetupAction coverage
        assertEquals(1, MobileRemediationActions.installAppiumWith(repo, "linux", null, logs::add));
        assertEquals(1, MobileRemediationActions.installAppiumDriversWith(repo, "linux", null, logs::add));
        assertEquals(1, MobileRemediationActions.createDefaultAvdWith(repo, null, null, avdHome, Map.of(), logs::add));
        assertEquals(1, MobileRemediationActions.xcodeFirstLaunchWith(repo, "linux", logs::add));
        assertEquals(1, MobileRemediationActions.downloadIosRuntimeWith(repo, "linux", logs::add));
        assertEquals(1, MobileRemediationActions.deviceResetWith(repo, null, logs::add));
        assertEquals(1, EmulatorSetupAction.killEmulatorWith(repo, null, logs::add));
        assertEquals("Pixel", EmulatorSetupAction.resolveAvdNameForBoot(avdHome, "", logs::add));
        assertNull(EmulatorSetupAction.resolveAvdNameForBoot(repo.resolve("empty-avd-home"), "", logs::add));
        assertTrue(AppiumSetupAction.buildStartCommand("linux", "/opt/appium/main.js").contains("--base-path"));
        assertEquals(List.of("pkill", "-f", "appium.*4723"), AppiumSetupAction.buildStopCommand("linux"));
        assertEquals("powershell", AppiumSetupAction.buildStopCommand("windows").get(0));
        java.util.concurrent.atomic.AtomicReference<List<String>> capturedStopCmd =
                new java.util.concurrent.atomic.AtomicReference<>();
        assertEquals(0, AppiumSetupAction.stopAppium(repo, "linux", logs::add, (dir, cmd) -> {
            assertEquals(repo, dir);
            capturedStopCmd.set(cmd);
            return new DashboardProcessStreamer.CommandResult(0, "", false);
        }));
        assertEquals(List.of("pkill", "-f", "appium.*4723"), capturedStopCmd.get());

        if (!"windows".equals(os)) {
            Path okBin = repo.resolve("fake-ok.sh");
            Files.writeString(okBin, "#!/bin/sh\necho 'already installed'\nexit 0\n", StandardCharsets.UTF_8);
            okBin.toFile().setExecutable(true);
            assertEquals(0, MobileRemediationActions.installAppiumWith(repo, "linux", okBin.toString(), logs::add));
            assertEquals(0, MobileRemediationActions.installAppiumDriversWith(repo, "linux", okBin.toString(), logs::add));
            assertEquals(0, MobileRemediationActions.createDefaultAvdWith(
                    repo, okBin.toString(), okBin.toString(), avdHome, Map.of("avdName", "  "), logs::add));
            assertEquals(0, MobileRemediationActions.deviceResetWith(repo, okBin.toString(), logs::add));
            assertEquals(0, EmulatorSetupAction.killEmulatorWith(repo, okBin.toString(), logs::add));

            HttpServer appiumMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            appiumMock.createContext("/status", ex -> {
                byte[] b = "{\"value\":{\"ready\":true}}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            appiumMock.start();
            try {
                String url = "http://127.0.0.1:" + appiumMock.getAddress().getPort();
                AppiumSetupAction act = new AppiumSetupAction(true, probe);
                assertEquals(0, act.startAppiumWithUrl(repo, "linux", url, null, logs::add));
                Path exitFailBin = repo.resolve("fake-exit1.sh");
                Files.writeString(exitFailBin, "#!/bin/sh\nexit 1\n", StandardCharsets.UTF_8);
                exitFailBin.toFile().setExecutable(true);
                assertEquals(1, act.startAppiumWithUrl(repo, "linux", "http://127.0.0.1:1",
                        exitFailBin.toString(), logs::add));
            } finally {
                appiumMock.stop(0);
            }
        }
    }

    @Test
    void resolvesDynamicAvdImageAndPixelGuardsProxyResetAndValidatesApkIntegrity(@TempDir Path temp) throws Exception {
        String sdkList = """
                Installed packages:
                  system-images;android-37;google_apis;arm64-v8a | 1
                  system-images;android-36;google_apis_ps16k;arm64-v8a | 1
                  system-images;android-36;google_apis_playstore;arm64-v8a | 2
                  system-images;android-36;google_apis;arm64-v8a | 3
                  system-images;android-35;google_apis;arm64-v8a | 4
                """;
        assertEquals("system-images;android-36;google_apis;arm64-v8a",
                MobileRemediationActions.selectLatestSystemImage(sdkList, "arm64-v8a"));
        assertEquals("system-images;android-35;google_apis;x86_64",
                MobileRemediationActions.selectLatestSystemImage("no images", "x86_64"));

        String devList = """
                pixel_7
                pixel_8_pro
                pixel_9_pro_fold
                pixel_9_pro
                pixel_9
                pixel_tablet
                """;
        assertEquals("pixel_9", MobileRemediationActions.selectLatestPixelDevice(devList));
        assertEquals("pixel_7", MobileRemediationActions.selectLatestPixelDevice(""));

        List<String> logs = new java.util.ArrayList<>();
        assertEquals(1, MobileRemediationActions.resetHostProxyWith(temp, "macos", Map.of(), logs::add));
        assertEquals(1, MobileRemediationActions.resetHostProxyWith(
                temp, "macos", Map.of("confirm", "yes"), logs::add));
        assertEquals(1, MobileRemediationActions.resetHostProxyWith(
                temp, "linux", Map.of("confirm", "RESET"), logs::add));
        assertFalse(logs.isEmpty());
        assertEquals(List.of("Wi-Fi", "USB 10/100/1000 LAN"),
                MobileRemediationActions.parseMacNetworkServices(
                        "An asterisk (*) denotes that a network service is disabled.\nWi-Fi\n*Bluetooth PAN\nUSB 10/100/1000 LAN\n"));

        // APK ZIP integrity & forbidden package ID check
        Path validApk = temp.resolve("valid.apk");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(validApk))) {
            zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            zos.write("manifest-bytes".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        assertTrue(MobileRemediationActions.verifyZipIntegrity(validApk));

        Path corruptApk = temp.resolve("corrupt.apk");
        Files.writeString(corruptApk, "not-a-valid-zip", StandardCharsets.UTF_8);
        assertFalse(MobileRemediationActions.verifyZipIntegrity(corruptApk));

        assertEquals("com.prod.forbidden",
                MobileRemediationActions.checkForbiddenPackageId(
                        "package: name='com.prod.forbidden' versionCode='10'",
                        List.of("com.prod.forbidden", "com.other.prod")));
        assertNull(MobileRemediationActions.checkForbiddenPackageId(
                "package: name='com.staging.app' versionCode='10'",
                List.of("com.prod.forbidden")));

        assertEquals(1, MobileRemediationActions.stageApkWith(
                temp, "adb", corruptApk, null, List.of(), logs::add));
        assertEquals(1, MobileRemediationActions.stageApkWith(
                temp, "adb", validApk, null, List.of("com.prod.forbidden"), logs::add));

        if (!"windows".equals(com.shaft.dashboard.internal.HostEnvSupport.detectOsFamily())) {
            Path fakeAapt = temp.resolve("fake-aapt.sh");
            Files.writeString(fakeAapt, "#!/bin/sh\necho \"package: name='com.prod.forbidden' versionCode='1'\"\n",
                    StandardCharsets.UTF_8);
            assertTrue(fakeAapt.toFile().setExecutable(true));
            Path fakeAdb = temp.resolve("fake-adb.sh");
            Files.writeString(fakeAdb, "#!/bin/sh\nexit 0\n", StandardCharsets.UTF_8);
            assertTrue(fakeAdb.toFile().setExecutable(true));

            assertEquals(1, MobileRemediationActions.stageApkWith(
                    temp, fakeAdb.toString(), validApk, fakeAapt.toString(),
                    List.of("com.prod.forbidden"), logs::add));
            assertEquals(0, MobileRemediationActions.stageApkWith(
                    temp, fakeAdb.toString(), validApk, fakeAapt.toString(),
                    List.of("com.other.prod"), logs::add));
        }
    }

    @Test
    void executesConfiguredServicesHooksAndMobileBuildSetupActions(@TempDir Path repo) throws Exception {
        String os = com.shaft.dashboard.internal.HostEnvSupport.detectOsFamily();
        if ("windows".equals(os)) {
            return;
        }
        try (ServerSocket listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            int openPort = listener.getLocalPort();
            int closedPort;
            try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                closedPort = tmp.getLocalPort();
            }

            Path androidDir = Files.createDirectories(repo.resolve("android-app"));
            Path fakeGradle = androidDir.resolve("gradlew");
            Files.writeString(fakeGradle, "#!/bin/sh\necho 'Gradle build OK'\nexit 0\n", StandardCharsets.UTF_8);
            assertTrue(fakeGradle.toFile().setExecutable(true));

            Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                    version: 1
                    project:
                      name: SetupActionsTest
                    mobile:
                      androidBuildDir: android-app
                      androidBuildTask: assembleDebug
                      iosBuildWorkspace: ios/App.xcworkspace
                      iosBuildSchemes:
                        - Staging
                    services:
                      - id: mock-open
                        label: Open Service
                        tcpPort: %d
                        startCommand: ["sh", "-c", "exit 0"]
                        stopCommand: ["sh", "-c", "exit 0"]
                      - id: mock-cli
                        label: CLI Service
                        tcpPort: %d
                        startCommand: ["java", "-version"]
                        stopCommand: ["java", "-version"]
                      - id: mock-fail
                        label: Failing Service
                        tcpPort: %d
                        startCommand: ["sh", "-c", "exit 2"]
                      - id: mock-nocmd
                        label: No Cmd Service
                        tcpPort: %d
                    hooks:
                      preflight:
                        - id: ok-hook
                          type: command
                          command: ["java", "-version"]
                          timeoutSeconds: 10
                          severity: warn
                    """.formatted(openPort, openPort, closedPort, closedPort), StandardCharsets.UTF_8);

            DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
            SystemProbe probe = new SystemProbe(repo);
            com.shaft.dashboard.secrets.SecretsStore secrets = new com.shaft.dashboard.secrets.SecretsStore(repo);
            SetupManager mgr = new SetupManager(repo, streamer, probe, secrets);

            Map<String, Object> svcStatus = mgr.getServicesStatus();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> svcs = (List<Map<String, Object>>) svcStatus.get("services");
            assertEquals(4, svcs.size());
            assertEquals(true, svcs.get(0).get("running"));
            assertEquals(false, svcs.get(2).get("running"));

            java.util.function.Function<Map<String, Object>, DashboardProcessStreamer.TaskInfo> runAndWait = body -> {
                Map<String, Object> ack = mgr.executeAction(body);
                String tid = String.valueOf(ack.get("taskId"));
                DashboardProcessStreamer.TaskInfo info = streamer.getTask(tid);
                assertNotNull(info);
                Thread wt = info.workerThread;
                if (wt != null) {
                    try {
                        wt.join(15_000L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return info;
            };

            // service-start: already open, cli (tcpPort 0), early exit, missing startCommand, unknown
            assertEquals(0, runAndWait.apply(Map.of("action", "service-start", "serviceId", "mock-open")).exitCode);
            assertEquals(0, runAndWait.apply(Map.of("action", "service-start", "serviceId", "mock-cli")).exitCode);
            assertEquals(1, runAndWait.apply(Map.of("action", "service-start", "serviceId", "mock-fail")).exitCode);
            assertEquals(1, runAndWait.apply(Map.of("action", "service-start", "serviceId", "mock-nocmd")).exitCode);
            assertEquals(1, runAndWait.apply(Map.of("action", "service-start", "serviceId", "unknown-svc")).exitCode);

            // service-stop: valid, missing stopCommand, unknown
            assertEquals(0, runAndWait.apply(Map.of("action", "service-stop", "serviceId", "mock-cli")).exitCode);
            assertEquals(1, runAndWait.apply(Map.of("action", "service-stop", "serviceId", "mock-nocmd")).exitCode);
            assertEquals(1, runAndWait.apply(Map.of("action", "service-stop", "serviceId", "unknown-svc")).exitCode);

            // run-hook: valid, unknown, blank
            assertEquals(0, runAndWait.apply(Map.of("action", "run-hook", "hookId", "ok-hook")).exitCode);
            assertEquals(1, runAndWait.apply(Map.of("action", "run-hook", "hookId", "no-such-hook")).exitCode);
            assertEquals(1, runAndWait.apply(Map.of("action", "run-hook")).exitCode);

            // build-mobile-app: android success, unsupported platform, ios guard
            assertEquals(0, runAndWait.apply(Map.of("action", "build-mobile-app", "platform", "android")).exitCode);
            assertEquals(1, runAndWait.apply(Map.of("action", "build-mobile-app", "platform", "web")).exitCode);
            assertEquals(1, runAndWait.apply(Map.of("action", "build-mobile-app", "platform", "ios", "scheme", "Forbidden")).exitCode);

            // simDevice validation allows human simulator names with spaces and rejects traversal
            assertEquals(true, mgr.executeAction(Map.of("action", "shutdown-simulator", "simDevice", "iPhone 16")).get("accepted"));
            assertThrows(IllegalArgumentException.class,
                    () -> mgr.executeAction(Map.of("action", "shutdown-simulator", "simDevice", "../bad")));
            streamer.stopAllRunningTasks();
        }
    }

    @Test
    void coversMobileRemediationApkStagingZipIntegrityAndSelectorsEdgeCases(@TempDir Path temp) throws Exception {
        // verifyZipIntegrity edge cases: null, directory, missing file, empty zip (0 entries), symlink
        assertFalse(MobileRemediationActions.verifyZipIntegrity(null));
        assertFalse(MobileRemediationActions.verifyZipIntegrity(temp));
        assertFalse(MobileRemediationActions.verifyZipIntegrity(temp.resolve("nonexistent.apk")));

        Path emptyZip = temp.resolve("empty.apk");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(emptyZip))) {
            zos.finish();
        }
        assertFalse(MobileRemediationActions.verifyZipIntegrity(emptyZip));

        Path repo = Files.createDirectories(temp.resolve("apk-repo"));
        Path validApk = Files.createDirectories(repo.resolve("app")).resolve("valid.apk");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(validApk))) {
            zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            zos.write("manifest".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        assertTrue(MobileRemediationActions.verifyZipIntegrity(validApk));

        Path symApk = repo.resolve("link.apk");
        try {
            Files.createSymbolicLink(symApk, validApk);
            assertFalse(MobileRemediationActions.verifyZipIntegrity(symApk));
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            // Symlink creation may require elevated privilege on some Windows hosts.
        }

        // selectLatestSystemImage edge cases: null/blank, playstore-only, ps16k excluded, API > 36 & <= 0 excluded
        assertEquals("system-images;android-35;google_apis;arm64-v8a",
                MobileRemediationActions.selectLatestSystemImage(null, "arm64-v8a"));
        assertEquals("system-images;android-35;google_apis;arm64-v8a",
                MobileRemediationActions.selectLatestSystemImage("   ", "arm64-v8a"));
        assertEquals("system-images;android-36;google_apis_playstore;arm64-v8a",
                MobileRemediationActions.selectLatestSystemImage("""
                        system-images;android-0;google_apis;arm64-v8a
                        system-images;android-37;google_apis;arm64-v8a
                        system-images;android-36;google_apis_ps16k;arm64-v8a
                        system-images;android-36;google_apis_playstore;arm64-v8a
                        """, "arm64-v8a"));
        assertEquals("system-images;android-36;google_apis;x86_64",
                MobileRemediationActions.selectLatestSystemImage("""
                        system-images;android-34;google_apis;x86_64
                        system-images;android-36;google_apis;x86_64
                        system-images;android-36;google_apis_playstore;x86_64
                        """, "x86_64"));

        // selectLatestPixelDevice edge cases: null/blank, fold/tablet/watch/tv/pixel_c/pixel_xl/6a/10_pro
        assertEquals("pixel_7", MobileRemediationActions.selectLatestPixelDevice(null));
        assertEquals("pixel_7", MobileRemediationActions.selectLatestPixelDevice("   "));
        assertEquals("pixel_7", MobileRemediationActions.selectLatestPixelDevice(
                "pixel_fold\npixel_c\npixel_xl\npixel_tablet\npixel_watch\npixel_tv\nnexus_5\n"));
        assertEquals("pixel_10_pro", MobileRemediationActions.selectLatestPixelDevice(
                "pixel_fold\npixel_c\npixel_xl\npixel_6a\npixel_9\npixel_10_pro\n"));
        assertEquals("pixel_10", MobileRemediationActions.selectLatestPixelDevice(
                "pixel_10_pro\npixel_10\npixel_6a\n"));

        // parseMacNetworkServices null/blank
        assertEquals(List.of(), MobileRemediationActions.parseMacNetworkServices(null));
        assertEquals(List.of(), MobileRemediationActions.parseMacNetworkServices("   "));

        // checkForbiddenPackageId: null/blank, double-quoted package, unmatched, null/blank entries in list
        assertNull(MobileRemediationActions.checkForbiddenPackageId(null, List.of("com.bad")));
        assertNull(MobileRemediationActions.checkForbiddenPackageId("  ", List.of("com.bad")));
        assertNull(MobileRemediationActions.checkForbiddenPackageId("package: name='com.bad'", List.of()));
        assertNull(MobileRemediationActions.checkForbiddenPackageId("no package token here", List.of("com.bad")));
        assertEquals("com.bad.prod", MobileRemediationActions.checkForbiddenPackageId(
                "manifest package=\"com.bad.prod\" versionCode=\"1\"",
                Arrays.asList(null, "  ", "COM.BAD.PROD")));
        assertNull(MobileRemediationActions.checkForbiddenPackageId(
                "manifest package=\"com.safe.staging\"",
                List.of("com.bad.prod")));

        if (!"windows".equals(com.shaft.dashboard.internal.HostEnvSupport.detectOsFamily())) {
            List<String> logs = new java.util.ArrayList<>();
            Path fakeAdbOk = temp.resolve("fake-adb-ok.sh");
            Files.writeString(fakeAdbOk, "#!/bin/sh\nexit 0\n", StandardCharsets.UTF_8);
            assertTrue(fakeAdbOk.toFile().setExecutable(true));

            Path fakeAdbFail = temp.resolve("fake-adb-fail.sh");
            Files.writeString(fakeAdbFail, "#!/bin/sh\nexit 1\n", StandardCharsets.UTF_8);
            assertTrue(fakeAdbFail.toFile().setExecutable(true));

            Path fakeAaptDouble = temp.resolve("fake-aapt-double.sh");
            Files.writeString(fakeAaptDouble, "#!/bin/sh\necho 'package=\"com.bad.prod\"'\n", StandardCharsets.UTF_8);
            assertTrue(fakeAaptDouble.toFile().setExecutable(true));

            Path fakeAaptEmpty = temp.resolve("fake-aapt-empty.sh");
            Files.writeString(fakeAaptEmpty, "#!/bin/sh\necho ''\nexit 0\n", StandardCharsets.UTF_8);
            assertTrue(fakeAaptEmpty.toFile().setExecutable(true));

            Path fakeAaptFail = temp.resolve("fake-aapt-fail.sh");
            Files.writeString(fakeAaptFail, "#!/bin/sh\nexit 1\n", StandardCharsets.UTF_8);
            assertTrue(fakeAaptFail.toFile().setExecutable(true));

            // deviceResetWith: explicit valid repo APK & rejected invalid/missing/escape apkPath values
            assertEquals(0, MobileRemediationActions.deviceResetWith(
                    repo, fakeAdbOk.toString(), Map.of("apkPath", "app/valid.apk"), logs::add));
            assertEquals(1, MobileRemediationActions.deviceResetWith(
                    repo, fakeAdbOk.toString(), Map.of("apkPath", "../outside.apk"), logs::add));
            assertEquals(1, MobileRemediationActions.deviceResetWith(
                    repo, fakeAdbOk.toString(), Map.of("apkPath", "app\\valid.apk"), logs::add));
            assertEquals(1, MobileRemediationActions.deviceResetWith(
                    repo, fakeAdbOk.toString(), Map.of("apkPath", "app\0valid.apk"), logs::add));
            assertEquals(1, MobileRemediationActions.deviceResetWith(
                    repo, fakeAdbOk.toString(), Map.of("apkPath", "/etc/passwd"), logs::add));
            assertEquals(1, MobileRemediationActions.deviceResetWith(
                    repo, fakeAdbOk.toString(), Map.of("apkPath", "app/missing.apk"), logs::add));
            if (Files.isSymbolicLink(symApk)) {
                assertEquals(1, MobileRemediationActions.deviceResetWith(
                        repo, fakeAdbOk.toString(), Map.of("apkPath", "link.apk"), logs::add));
            }

            // deviceResetWith: YAML-configured androidAppPaths fallback
            Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                    version: 1
                    mobile:
                      androidAppPaths:
                        - app/not-there.apk
                        - app/valid.apk
                    """, StandardCharsets.UTF_8);
            assertEquals(0, MobileRemediationActions.deviceResetWith(
                    repo, fakeAdbOk.toString(), Map.of(), logs::add));

            // stageApkWith: double-quoted forbidden package, empty aapt output, non-zero aapt exit, failing adb
            assertEquals(1, MobileRemediationActions.stageApkWith(
                    repo, fakeAdbOk.toString(), validApk, fakeAaptDouble.toString(),
                    List.of("com.bad.prod"), logs::add));
            assertEquals(1, MobileRemediationActions.stageApkWith(
                    repo, fakeAdbOk.toString(), validApk, fakeAaptEmpty.toString(),
                    List.of("com.bad.prod"), logs::add));
            assertEquals(1, MobileRemediationActions.stageApkWith(
                    repo, fakeAdbOk.toString(), validApk, fakeAaptFail.toString(),
                    List.of("com.bad.prod"), logs::add));
            assertEquals(1, MobileRemediationActions.stageApkWith(
                    repo, fakeAdbFail.toString(), validApk, null,
                    List.of(), logs::add));
            assertFalse(logs.isEmpty());
        }
    }

    @Test
    void coversSetupManagerValidationBuildErrorsCliServiceAndDaemonReady(@TempDir Path temp) throws Exception {
        String os = com.shaft.dashboard.internal.HostEnvSupport.detectOsFamily();
        if ("windows".equals(os)) {
            return;
        }

        // Validation errors for scheme, hookId, serviceId, simDevice
        Path valRepo = Files.createDirectories(temp.resolve("val-repo"));
        DashboardProcessStreamer valStreamer = new DashboardProcessStreamer(valRepo);
        SetupManager valMgr = new SetupManager(valRepo, valStreamer, new SystemProbe(valRepo));
        assertThrows(IllegalArgumentException.class,
                () -> valMgr.executeAction(Map.of("action", "build-mobile-app", "platform", "ios", "scheme", "bad;scheme")));
        assertThrows(IllegalArgumentException.class,
                () -> valMgr.executeAction(Map.of("action", "build-mobile-app", "platform", "ios", "scheme", "../bad")));
        assertThrows(IllegalArgumentException.class,
                () -> valMgr.executeAction(Map.of("action", "run-hook", "hookId", "bad;hook")));
        assertThrows(IllegalArgumentException.class,
                () -> valMgr.executeAction(Map.of("action", "service-start", "serviceId", "bad;svc")));
        assertThrows(IllegalArgumentException.class,
                () -> valMgr.executeAction(Map.of("action", "shutdown-simulator", "simDevice", "bad;name")));

        // Helper to launch an action and join its worker thread
        java.util.function.BiFunction<SetupManager, Map<String, Object>, DashboardProcessStreamer.TaskInfo> runAndWait =
                (manager, body) -> {
                    Map<String, Object> ack = manager.executeAction(body);
                    return valStreamer.getTask(String.valueOf(ack.get("taskId")));
                };

        // Android build with missing config (no androidBuildDir/androidBuildTask) via buildTarget fallback
        DashboardProcessStreamer.TaskInfo missingCfgTask = runAndWait.apply(
                valMgr, Map.of("action", "build-mobile-app", "buildTarget", "android", "scheme", ""));
        assertNotNull(missingCfgTask);
        if (missingCfgTask.workerThread != null) {
            missingCfgTask.workerThread.join(15_000L);
        }
        assertEquals(1, missingCfgTask.exitCode);
        valStreamer.stopAllRunningTasks();

        // Android build with missing build directory on disk + CLI service (tcpPort=0) + live daemon service
        Path svcRepo = Files.createDirectories(temp.resolve("svc-repo"));
        int daemonPort;
        try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            daemonPort = tmp.getLocalPort();
        }
        Files.writeString(svcRepo.resolve("MockTcpListener.java"), """
                import java.net.InetAddress;
                import java.net.InetSocketAddress;
                import java.net.ServerSocket;
                public class MockTcpListener {
                    public static void main(String[] args) throws Exception {
                        int port = Integer.parseInt(args[0]);
                        try (ServerSocket ss = new ServerSocket()) {
                            ss.setReuseAddress(true);
                            ss.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5);
                            ss.setSoTimeout(10000);
                            try {
                                ss.accept().close();
                            } catch (Exception ignored) {
                                // Exit cleanly if accept times out.
                            }
                        }
                    }
                }
                """, StandardCharsets.UTF_8);

        Files.writeString(svcRepo.resolve("shaft-dashboard.yaml"), """
                version: 1
                mobile:
                  androidBuildDir: missing-android-dir
                  androidBuildTask: assembleDebug
                services:
                  - id: cli-oneshot
                    label: CLI One-Shot
                    startCommand: ["java", "-version"]
                  - id: live-daemon
                    label: Live Daemon
                    tcpPort: %d
                    startCommand: ["java", "MockTcpListener.java", "%d"]
                """.formatted(daemonPort, daemonPort), StandardCharsets.UTF_8);

        DashboardProcessStreamer svcStreamer = new DashboardProcessStreamer(svcRepo);
        SetupManager svcMgr = new SetupManager(svcRepo, svcStreamer, new SystemProbe(svcRepo));

        java.util.function.Function<Map<String, Object>, DashboardProcessStreamer.TaskInfo> execSvc = body -> {
            Map<String, Object> ack = svcMgr.executeAction(body);
            DashboardProcessStreamer.TaskInfo info = svcStreamer.getTask(String.valueOf(ack.get("taskId")));
            assertNotNull(info);
            if (info.workerThread != null) {
                try {
                    info.workerThread.join(15_000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return info;
        };

        // Missing Android build directory returns 1
        assertEquals(1, execSvc.apply(Map.of("action", "build-mobile-app", "platform", "android")).exitCode);
        // CLI service (tcpPort=0) executes runCaptureAndLog and returns 0
        assertEquals(0, execSvc.apply(Map.of("action", "service-start", "serviceId", "cli-oneshot")).exitCode);
        // Live daemon service binds ephemeral port and awaitServiceReady succeeds with 0
        assertEquals(0, execSvc.apply(Map.of("action", "service-start", "serviceId", "live-daemon")).exitCode);
        svcStreamer.stopAllRunningTasks();
    }
}
