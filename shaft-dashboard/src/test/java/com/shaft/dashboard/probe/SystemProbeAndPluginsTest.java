package com.shaft.dashboard.probe;

import com.shaft.dashboard.internal.HostEnvSupport;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SystemProbeAndPluginsTest {

    @Test
    void probesWorkspaceHidesMobileClutterForWebOnlyRepoAndProbesAppiumAndGridHttp(@TempDir Path temp)
            throws Exception {
        Path webRepo = Files.createDirectories(temp.resolve("web-only-repo"));
        Files.writeString(webRepo.resolve("pom.xml"), """
                <project>
                  <dependencies>
                    <dependency>
                      <artifactId>playwright</artifactId>
                    </dependency>
                  </dependencies>
                </project>
                """, StandardCharsets.UTF_8);
        Files.writeString(webRepo.resolve("mvnw"), "#!/bin/sh\necho Apache Maven 3.9\n", StandardCharsets.UTF_8);
        Files.writeString(webRepo.resolve("mvnw.cmd"), "@echo Apache Maven 3.9\r\n", StandardCharsets.UTF_8);

        SystemProbe probe = new SystemProbe(webRepo);
        Map<String, Object> fast = probe.probe(true);
        assertNotNull(fast.get("host"));
        assertNotNull(fast.get("checks"));
        assertNotNull(fast.get("runtime"));
        assertNotNull(fast.get("summary"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fastChecks = (List<Map<String, Object>>) fast.get("checks");
        assertTrue(fastChecks.stream()
                .filter(c -> "android".equals(c.get("id")))
                .allMatch(c -> Objects.equals(false, c.get("applicable"))));

        // Slow probe + grid + docker plugins
        Map<String, Object> slow = probe.probe(false);
        assertNotNull(slow.get("summary"));
        assertFalse(new DockerProbe().probe(webRepo, "linux", true).isEmpty());
        assertFalse(new WebBrowserProbe().probe(webRepo, "linux", false).isEmpty());

        SeleniumGridProbe gridProbe = new SeleniumGridProbe(java.net.http.HttpClient.newHttpClient());
        assertFalse(gridProbe.probe(webRepo, "linux", false).isEmpty());
        assertTrue(gridProbe.isApplicable(webRepo, Set.of("grid")));

        // Mobile repo marks mobile probes applicable=true
        Path mobileRepo = Files.createDirectories(temp.resolve("mobile-repo"));
        Files.writeString(mobileRepo.resolve("pom.xml"),
                "<project>\n  <description>Android Appium</description>\n</project>", StandardCharsets.UTF_8);
        Path propsDir = Files.createDirectories(mobileRepo.resolve("src/test/resources/properties"));
        Files.writeString(propsDir.resolve("MobileCapabilities.properties"),
                "mobile_platformName=Android\n", StandardCharsets.UTF_8);
        Map<String, Object> mobileFast = new SystemProbe(mobileRepo).probe(true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mobileChecks = (List<Map<String, Object>>) mobileFast.get("checks");
        assertTrue(mobileChecks.stream()
                .anyMatch(c -> "android".equals(c.get("id")) && Objects.equals(true, c.get("applicable"))));

        // Appium HTTP probe (200 vs closed port)
        HttpServer okServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        okServer.createContext("/status", ex -> {
            byte[] b = "{\"value\":{\"ready\":true}}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        okServer.start();
        int closedPort = okServer.getAddress().getPort();
        try {
            assertEquals(true, probe.probeAppiumStatus("http://127.0.0.1:" + closedPort + "/").get("ready"));
        } finally {
            okServer.stop(0);
        }
        assertEquals(false, probe.probeAppiumStatus("http://127.0.0.1:" + closedPort).get("ready"));

        List<Map<String, Object>> sims = new ArrayList<>();
        ProbeSupport.collectSimulators("iOS-26", List.of("bad",
                Map.of("name", "iPhone 17", "udid", "U1", "state", "Booted", "isAvailable", true)), sims);
        assertEquals(1, sims.size());

        Path pwCache = Files.createDirectories(temp.resolve("ms-playwright"));
        Files.createDirectories(pwCache.resolve("chromium-1140"));
        Files.createDirectories(pwCache.resolve("ffmpeg-1000"));
        assertEquals(List.of("chromium-1140"), ProbeSupport.listPlaywrightBrowsers(pwCache));
        assertFalse(HostEnvSupport.detectOsFamily().isBlank());

        // Stack detection across build.gradle.kts, properties, feature files, and Java test files
        Path fullRepo = Files.createDirectories(temp.resolve("full-stack-repo"));
        Files.writeString(fullRepo.resolve("build.gradle.kts"),
                "dependencies { testImplementation(\"io.appium:java-client:9.0\"); implementation(\"io.rest-assured:rest-assured\") }\n",
                StandardCharsets.UTF_8);
        Path fullProps = Files.createDirectories(fullRepo.resolve("src/main/resources/properties"));
        Files.writeString(fullProps.resolve("custom.properties"),
                "targetBrowserName=chrome\nbaseURI=https://example.org\nmobile_platformName=Android\n",
                StandardCharsets.UTF_8);
        Path features = Files.createDirectories(fullRepo.resolve("src/test/resources/features"));
        Files.writeString(features.resolve("smoke.feature"), "Feature: Smoke\n", StandardCharsets.UTF_8);
        Path javaDir = Files.createDirectories(fullRepo.resolve("src/test/java/com/acme"));
        Files.writeString(javaDir.resolve("MobileTest.java"),
                "import io.appium.java_client.ios.IOSDriver; class MobileTest { SHAFT.GUI.Web d; }",
                StandardCharsets.UTF_8);
        Files.writeString(fullRepo.resolve("gradlew"), "#!/bin/sh\necho Gradle 8.10\n", StandardCharsets.UTF_8);
        Set<String> detected = SystemProbe.detectRepoStacks(fullRepo);
        assertTrue(detected.containsAll(Set.of("mobile", "cucumber", "api", "web", "android", "ios")));
        assertEquals(Set.of("web", "api"), SystemProbe.detectRepoStacks(temp.resolve("nonexistent-repo")));

        Map<String, Object> gradleFast = new SystemProbe(fullRepo).probe(true);
        assertNotNull(gradleFast.get("capabilities"));

        // Non-200 Appium status + SystemProbe helper methods
        HttpServer errServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        errServer.createContext("/status", ex -> {
            byte[] b = "error".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(500, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        errServer.start();
        try {
            Map<String, Object> bad = probe.probeAppiumStatus("http://127.0.0.1:" + errServer.getAddress().getPort());
            assertEquals(false, bad.get("ready"));
            assertTrue(String.valueOf(bad.get("message")).contains("500"));
        } finally {
            errServer.stop(0);
        }

        List<Map<String, Object>> sampleChecks = List.of(
                ProbeSupport.checkItem("jdk", "JDK", true, "ok", "JDK 25", ""),
                ProbeSupport.checkItem("docker", "Docker", false, "warn", "Not running", ""));
        assertTrue(SystemProbe.hasStatus(sampleChecks, "jdk", "ok"));
        assertFalse(SystemProbe.hasStatus(sampleChecks, "jdk", "warn"));
        assertFalse(SystemProbe.hasStatus(sampleChecks, "missing", "ok"));
        assertEquals(1, SystemProbe.summarizeChecks(sampleChecks).get("ready"));
        assertEquals("hello", SystemProbe.firstNonEmptyLine("\n  hello \nworld"));
        assertEquals(List.of(), SystemProbe.listPlaywrightBrowsers(null));
        assertFalse(HostEnvSupport.detectArch().isBlank());
        assertEquals(null, HostEnvSupport.resolveExecutable(HostEnvSupport.detectOsFamily(), "nonexistent_tool_xyz_12345"));

        // Explicit shaft-dashboard.yaml project.platforms override heuristic stack scan
        Path yamlRepo = Files.createDirectories(temp.resolve("yaml-platforms-repo"));
        Files.writeString(yamlRepo.resolve("shaft-dashboard.yaml"),
                "version: 1\nproject:\n  platforms:\n    - Android\n    - API\n", StandardCharsets.UTF_8);
        assertEquals(Set.of("android", "api"), SystemProbe.detectRepoStacks(yamlRepo));

        // pom.xml cucumber + rest-assured + AndroidDriver/SHAFT.API java scan
        Path mavenStackRepo = Files.createDirectories(temp.resolve("maven-stack-repo"));
        Files.writeString(mavenStackRepo.resolve("pom.xml"), """
                <project>
                  <dependencies>
                    <dependency>
                      <artifactId>cucumber-testng</artifactId>
                    </dependency>
                    <dependency>
                      <artifactId>rest-assured</artifactId>
                    </dependency>
                  </dependencies>
                </project>
                """, StandardCharsets.UTF_8);
        Path mJava = Files.createDirectories(mavenStackRepo.resolve("src/test/java/demo"));
        Files.writeString(mJava.resolve("AndroidApiTest.java"),
                "class AndroidApiTest { AndroidDriver d; SHAFT.API api; }", StandardCharsets.UTF_8);
        assertTrue(SystemProbe.detectRepoStacks(mavenStackRepo).containsAll(Set.of("cucumber", "api", "android")));

        // diagnostics[], ProbeSupport.parseMacVmStatAvailableMb & sortSimulators, and Appium ready=true branch
        Map<String, Object> fullProbe = new SystemProbe(fullRepo).probe(false);
        assertTrue(fullProbe.get("diagnostics") instanceof List<?>);
        long freeMb = ProbeSupport.parseMacVmStatAvailableMb(
                "Mach Virtual Memory Statistics: (page size of 16384 bytes)\n"
                        + "Pages free: 1000.\n"
                        + "Pages inactive: 2000.\n"
                        + "Pages speculative: 1000.\n");
        assertTrue(freeMb > 0L);

        List<Map<String, Object>> unsorted = new ArrayList<>(List.of(
                Map.of("name", "iPhone 15", "osVersion", "17.5", "booted", false),
                Map.of("name", "iPhone 16 Pro", "osVersion", "18.2", "booted", true)));
        ProbeSupport.sortSimulators(unsorted);
        assertEquals(true, unsorted.getFirst().get("booted"));

        HttpServer okAppium = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        okAppium.createContext("/status", ex -> {
            byte[] b = "{\"value\":{\"ready\":true}}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        okAppium.start();
        try {
            Map<String, Object> ready = probe.probeAppiumStatus("http://127.0.0.1:" + okAppium.getAddress().getPort());
            assertEquals(true, ready.get("ready"));
        } finally {
            okAppium.stop(0);
        }

        // MobileToolchainProbe & SystemProbe cross-OS branches, diagnostics[], ADB/simctl parsers, and tool roots
        MobileToolchainProbe mobileProbe = new MobileToolchainProbe();
        assertFalse(mobileProbe.probe(fullRepo, "macos", true).isEmpty());
        assertFalse(mobileProbe.probe(fullRepo, "macos", false).isEmpty());
        assertFalse(mobileProbe.probe(fullRepo, "windows", true).isEmpty());
        assertFalse(MobileToolchainProbe.checkAndroidSdk("windows", true).isEmpty());
        assertFalse(MobileToolchainProbe.checkIosXcode(fullRepo, "macos", true, true).isEmpty());
        assertFalse(MobileToolchainProbe.checkIosXcode(fullRepo, "macos", true, false).isEmpty());
        assertFalse(MobileToolchainProbe.checkIosXcode(fullRepo, "macos", false, true).isEmpty());
        assertFalse(MobileToolchainProbe.checkIosXcode(fullRepo, "macos", false, false).isEmpty());
        assertTrue(Set.of("ok", "warn").contains(
                String.valueOf(MobileToolchainProbe.checkAppium(fullRepo, "linux", true, true).get("status"))));

        Path toolsHome = Files.createDirectories(temp.resolve("tools-home"));
        Path appiumBin = toolsHome.resolve(".local/share/shafthq/shaft/tools/appium/2.11.0/node_modules/.bin/appium");
        Files.createDirectories(appiumBin.getParent());
        Files.writeString(appiumBin, "#!/bin/sh\nif [ \"$1\" = \"-v\" ]; then echo 2.11.0; exit 0; fi\necho '{}'\n",
                StandardCharsets.UTF_8);
        appiumBin.toFile().setExecutable(true);
        assertEquals(appiumBin.toString(),
                MobileToolchainProbe.resolveAppiumFromRoots("linux", toolsHome.toString(), null));

        if (!"windows".equals(HostEnvSupport.detectOsFamily())) {
            Map<String, Object> missingDrv = MobileToolchainProbe.checkAppiumDrivers(
                    fullRepo, "macos", appiumBin.toString(), "2.11.0", true);
            assertEquals("install-appium-drivers", missingDrv.get("fixAction"));
            Path ui2Only = temp.resolve("ui2-appium");
            Files.writeString(ui2Only, "#!/bin/sh\necho '{\"uiautomator2\":{}}'\n", StandardCharsets.UTF_8);
            ui2Only.toFile().setExecutable(true);
            assertEquals("warn", MobileToolchainProbe.checkAppiumDrivers(
                    fullRepo, "macos", ui2Only.toString(), "2.11.0", true).get("status"));
            assertEquals("ok", MobileToolchainProbe.checkAppiumDrivers(
                    fullRepo, "linux", ui2Only.toString(), "2.11.0", true).get("status"));
        }

        List<Map<String, Object>> adbDevs = SystemProbe.parseAdbDevicesOutput(
                "List of devices attached\nemulator-5554\tdevice model:Pixel\noffline-1\toffline\nbadline\n",
                serial -> "35");
        assertEquals(2, adbDevs.size());
        assertEquals("35", adbDevs.getFirst().get("sdkApi"));

        List<Map<String, Object>> parsedSims = SystemProbe.parseSimulatorsOutput(
                "{\"devices\":{\"com.apple.CoreSimulator.SimRuntime.iOS-18-2\":[{\"name\":\"iPhone 16\",\"udid\":\"U1\",\"state\":\"Booted\",\"isAvailable\":true}]}}");
        assertEquals(1, parsedSims.size());
        assertTrue(SystemProbe.parseSimulatorsOutput("{broken").isEmpty());

        SystemProbe sp = new SystemProbe(fullRepo);
        assertFalse(sp.checkNode("linux", true, true).isEmpty());
        assertFalse(sp.checkPython("windows", true).isEmpty());
        assertFalse(sp.checkVirtualization("macos", true).isEmpty());
        assertFalse(sp.checkVirtualization("windows", false).isEmpty());
        List<Map<String, Object>> diags = SystemProbe.buildDiagnostics(
                "macos",
                false,
                List.of(
                        ProbeSupport.checkItem("a", "A", true, "missing", "missing", "", "install-appium", "Fix", null),
                        ProbeSupport.checkItem("b", "B", true, "warn", "warn", "", null, null, "echo fix")),
                Map.of("simulators", List.of()),
                Set.of("ios"));
        assertEquals(3, diags.size());
        assertEquals("download-ios-runtime", diags.get(2).get("fixAction"));
    }

    @Test
    void detectsStaleMacHostProxyAndExposesExtendedAppiumCapabilities(@TempDir Path temp) throws Exception {
        String scutilOut = """
                <dictionary> {
                  HTTPEnable : 1
                  HTTPProxy : 127.0.0.1
                  HTTPPort : 8888
                  HTTPSEnable : 1
                  HTTPSProxy : proxy.corp.internal
                  HTTPSPort : 3128
                  SOCKSEnable : 1
                  SOCKSProxy : ::1
                  SOCKSPort : 1080
                }
                """;
        List<SystemProbe.HostProxyEndpoint> all = SystemProbe.parseMacScutilProxyOutput(scutilOut);
        assertEquals(3, all.size());
        assertTrue(SystemProbe.isLoopbackProxyHost("127.0.0.1"));
        assertTrue(SystemProbe.isLoopbackProxyHost("localhost"));
        assertTrue(SystemProbe.isLoopbackProxyHost("::1"));
        assertFalse(SystemProbe.isLoopbackProxyHost("proxy.corp.internal"));

        List<SystemProbe.HostProxyEndpoint> stale = SystemProbe.findStaleLoopbackProxies(
                scutilOut, (host, port) -> port == 1080);
        assertEquals(1, stale.size());
        assertEquals("HTTP", stale.get(0).protocol());
        assertEquals(8888, stale.get(0).port());

        Map<String, Object> staleDiag = SystemProbe.buildStaleProxyDiagnostic(stale);
        assertNotNull(staleDiag);
        assertEquals("host_proxy_stale", staleDiag.get("id"));
        assertEquals("warn", staleDiag.get("severity"));
        assertEquals("network", staleDiag.get("scope"));
        assertEquals("action", staleDiag.get("fixType"));
        assertEquals("reset-host-proxy", staleDiag.get("fixAction"));
        assertEquals("Reset Host Proxy", staleDiag.get("fixLabel"));
        assertEquals("RESET", staleDiag.get("requiresConfirm"));

        List<Map<String, Object>> diagsWithProxy = SystemProbe.buildDiagnostics(
                "macos", false, List.of(),
                Map.of("staleHostProxies", List.of("HTTP 127.0.0.1:8888")),
                Set.of("web"));
        assertEquals(1, diagsWithProxy.size());
        assertEquals("host_proxy_stale", diagsWithProxy.get(0).get("id"));

        // Extended capabilities: appiumPort, appiumRunning, uiautomator2Installed, xcuitestInstalled
        Map<String, Object> appiumCheck = ProbeSupport.checkItem(
                "appium", "Appium Server & Drivers", true, "ok", "Appium 2.11", "");
        appiumCheck.put("uiautomator2Installed", true);
        appiumCheck.put("xcuitestInstalled", true);
        SystemProbe sp = new SystemProbe(temp);
        Map<String, Object> caps = sp.buildCapabilities(
                "macos", false, List.of(appiumCheck),
                Map.of("appium", Map.of("ready", true, "running", true, "port", 4725)),
                Set.of("ios", "android"));
        assertEquals(true, caps.get("appiumReady"));
        assertEquals(true, caps.get("appiumRunning"));
        assertEquals(4725, caps.get("appiumPort"));
        assertEquals(true, caps.get("uiautomator2Installed"));
        assertEquals(true, caps.get("xcuitestInstalled"));

        Map<String, Object> offlineAppium = sp.probeAppiumStatus("http://127.0.0.1:4729");
        assertEquals(4729, offlineAppium.get("port"));
        assertEquals(false, offlineAppium.get("running"));

        // iOS .app Info.plist DTPlatformName parsing
        Path simApp = Files.createDirectories(temp.resolve("Demo.app"));
        Files.writeString(simApp.resolve("Info.plist"), """
                <plist>
                  <dict>
                    <key>DTPlatformName</key>
                    <string>iphonesimulator</string>
                  </dict>
                </plist>
                """, StandardCharsets.UTF_8);
        assertEquals("iphonesimulator", SystemProbe.readIosAppPlatformName(temp, "linux", simApp));
    }

    @Test
    void coversScutilProxyParsingLoopbackChecksLivePortAndIosPlistEdgeCases(@TempDir Path temp) throws Exception {
        // parseMacScutilProxyOutput edge cases: null, blank, malformed lines, disabled proxy, invalid ports
        assertEquals(List.of(), SystemProbe.parseMacScutilProxyOutput(null));
        assertEquals(List.of(), SystemProbe.parseMacScutilProxyOutput(""));
        assertEquals(List.of(), SystemProbe.parseMacScutilProxyOutput("   "));

        String edgeScutil = """
                <dictionary> {
                  no-colon-line
                  :leading-colon
                  EmptyVal :
                  HTTPEnable : 0
                  HTTPProxy : 127.0.0.1
                  HTTPPort : 8080
                  HTTPSEnable : 1
                  HTTPSProxy : 127.0.0.1
                  HTTPSPort : 0
                  SOCKSEnable : 1
                  SOCKSProxy : localhost
                  SOCKSPort : 99999
                }
                """;
        assertEquals(List.of(), SystemProbe.parseMacScutilProxyOutput(edgeScutil));

        String missingHostScutil = """
                HTTPSEnable : 1
                HTTPSProxy :
                HTTPSPort : 8443
                SOCKSEnable : 1
                SOCKSProxy : 127.0.0.1
                SOCKSPort : 1080
                """;
        List<SystemProbe.HostProxyEndpoint> parsed = SystemProbe.parseMacScutilProxyOutput(missingHostScutil);
        assertEquals(1, parsed.size());
        assertEquals("SOCKS", parsed.get(0).protocol());
        assertEquals(1080, parsed.get(0).port());

        // isLoopbackProxyHost branches
        assertFalse(SystemProbe.isLoopbackProxyHost(null));
        assertFalse(SystemProbe.isLoopbackProxyHost(""));
        assertFalse(SystemProbe.isLoopbackProxyHost("   "));
        assertFalse(SystemProbe.isLoopbackProxyHost("[]"));
        assertFalse(SystemProbe.isLoopbackProxyHost("10.0.0.1"));
        assertFalse(SystemProbe.isLoopbackProxyHost("proxy.corp.local"));
        assertTrue(SystemProbe.isLoopbackProxyHost("127.0.0.1"));
        assertTrue(SystemProbe.isLoopbackProxyHost("LOCALHOST"));
        assertTrue(SystemProbe.isLoopbackProxyHost("::1"));
        assertTrue(SystemProbe.isLoopbackProxyHost("[::1]"));
        assertTrue(SystemProbe.isLoopbackProxyHost("[127.0.0.1]"));
        assertTrue(SystemProbe.isLoopbackProxyHost("0:0:0:0:0:0:0:1"));
        assertTrue(SystemProbe.isLoopbackProxyHost("127.0.1.1"));

        assertNull(SystemProbe.buildStaleProxyDiagnostic(List.of()));

        // Live reachable loopback port vs closed loopback port vs non-loopback proxy
        int closedPort;
        try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = tmp.getLocalPort();
        }
        try (ServerSocket openListener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            int openPort = openListener.getLocalPort();
            String liveScutil = """
                    HTTPEnable : 1
                    HTTPProxy : 127.0.0.1
                    HTTPPort : %d
                    HTTPSEnable : 1
                    HTTPSProxy : 127.0.0.1
                    HTTPSPort : %d
                    SOCKSEnable : 1
                    SOCKSProxy : 10.0.0.1
                    SOCKSPort : 3128
                    """.formatted(openPort, closedPort);

            List<SystemProbe.HostProxyEndpoint> stale = SystemProbe.findStaleLoopbackProxies(
                    liveScutil, (host, port) -> {
                        try (Socket s = new Socket()) {
                            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 300);
                            return true;
                        } catch (IOException e) {
                            return false;
                        }
                    });
            assertEquals(1, stale.size());
            assertEquals("HTTPS", stale.get(0).protocol());
            assertEquals(closedPort, stale.get(0).port());
            Map<String, Object> diag = SystemProbe.buildStaleProxyDiagnostic(stale);
            assertNotNull(diag);
            assertTrue(String.valueOf(diag.get("detail")).contains(String.valueOf(closedPort)));
        }

        // readIosAppPlatformName: missing plist, symlink plist, plist without DTPlatformName, iphoneos, macos fallback
        Path emptyApp = Files.createDirectories(temp.resolve("Empty.app"));
        assertEquals("", SystemProbe.readIosAppPlatformName(temp, "linux", emptyApp));

        Path noDtApp = Files.createDirectories(temp.resolve("NoDt.app"));
        Files.writeString(noDtApp.resolve("Info.plist"),
                "<plist><dict><key>CFBundleName</key><string>Demo</string></dict></plist>",
                StandardCharsets.UTF_8);
        assertEquals("", SystemProbe.readIosAppPlatformName(temp, "linux", noDtApp));

        Path deviceApp = Files.createDirectories(temp.resolve("Device.app"));
        Files.writeString(deviceApp.resolve("Info.plist"),
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                        + "<plist version=\"1.0\"><dict><key>DTPlatformName</key>"
                        + "<string>iphoneos</string></dict></plist>",
                StandardCharsets.UTF_8);
        assertEquals("iphoneos", SystemProbe.readIosAppPlatformName(temp, "linux", deviceApp));
        assertEquals("iphoneos", SystemProbe.readIosAppPlatformName(temp, "macos", deviceApp));

        Path symApp = Files.createDirectories(temp.resolve("Sym.app"));
        try {
            Files.createSymbolicLink(symApp.resolve("Info.plist"), deviceApp.resolve("Info.plist"));
            assertEquals("", SystemProbe.readIosAppPlatformName(temp, "linux", symApp));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Symlink creation may require elevated privilege on some Windows hosts.
        }

        // probeAppiumStatus: default port fallback when URL omits port + spaced ready: true/false
        SystemProbe sp = new SystemProbe(temp);
        assertEquals(4723, sp.probeAppiumStatus("http://127.0.0.1").get("port"));

        HttpServer spacedTrue = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        spacedTrue.createContext("/status", ex -> {
            byte[] b = "{\"value\":{\"ready\": true}}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        spacedTrue.start();
        try {
            Map<String, Object> st = sp.probeAppiumStatus(
                    "http://127.0.0.1:" + spacedTrue.getAddress().getPort());
            assertEquals(true, st.get("ready"));
            assertEquals(true, st.get("running"));
        } finally {
            spacedTrue.stop(0);
        }

        HttpServer spacedFalse = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        spacedFalse.createContext("/status", ex -> {
            byte[] b = "{\"value\":{\"ready\": false}}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        spacedFalse.start();
        try {
            Map<String, Object> st = sp.probeAppiumStatus(
                    "http://127.0.0.1:" + spacedFalse.getAddress().getPort());
            assertEquals(false, st.get("ready"));
            assertEquals(false, st.get("running"));
        } finally {
            spacedFalse.stop(0);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void probesMobileBinariesViaFullProbeAndCoversCapabilitiesAndDiagnosticsBranches(@TempDir Path temp)
            throws Exception {
        String prevSkipAdb = System.getProperty("shaft.dashboard.skipLiveAdb");
        System.setProperty("shaft.dashboard.skipLiveAdb", "true");
        try {
            // Repo with configured android APK, androidPackageId, iOS .app with DTPlatformName, and iosBundleId
            Path repoWithBins = Files.createDirectories(temp.resolve("mobile-bins-repo"));
            Path apkDir = Files.createDirectories(repoWithBins.resolve("app"));
            Files.writeString(apkDir.resolve("demo.apk"), "fake-apk", StandardCharsets.UTF_8);
            Path iosAppDir = Files.createDirectories(repoWithBins.resolve("ios/Demo.app"));
            Files.writeString(iosAppDir.resolve("Info.plist"), """
                    <plist>
                      <dict>
                        <key>DTPlatformName</key>
                        <string>iphonesimulator</string>
                      </dict>
                    </plist>
                    """, StandardCharsets.UTF_8);
            Files.writeString(repoWithBins.resolve("shaft-dashboard.yaml"), """
                    version: 1
                    project:
                      platforms:
                        - android
                        - ios
                    mobile:
                      androidAppPaths:
                        - missing/first.apk
                        - app/demo.apk
                      androidPackageId: com.example.demo
                      iosSimAppPaths:
                        - missing/first.app
                        - ios/Demo.app
                      iosBundleId: com.example.ios.demo
                    """, StandardCharsets.UTF_8);

            Map<String, Object> fullRes = new SystemProbe(repoWithBins).probe(false);
            Map<String, Object> runtime = (Map<String, Object>) fullRes.get("runtime");
            assertNotNull(runtime);
            Map<String, Object> binaries = (Map<String, Object>) runtime.get("mobileBinaries");
            assertNotNull(binaries);
            assertEquals(true, binaries.get("androidApkExists"));
            assertNotNull(binaries.get("androidApkPath"));
            assertEquals("com.example.demo", binaries.get("androidPackageId"));
            assertEquals(true, binaries.get("iosAppExists"));
            assertNotNull(binaries.get("iosAppPath"));
            assertEquals("iphonesimulator", binaries.get("iosPlatformName"));
            assertEquals(true, binaries.get("iosSimulatorCompatible"));

            // Repo with no APK and an iOS .app missing DTPlatformName
            Path repoNoDt = Files.createDirectories(temp.resolve("mobile-nodt-repo"));
            Path noDtApp = Files.createDirectories(repoNoDt.resolve("ios/NoDt.app"));
            Files.writeString(noDtApp.resolve("Info.plist"), "<plist><dict/></plist>", StandardCharsets.UTF_8);
            Files.writeString(repoNoDt.resolve("shaft-dashboard.yaml"), """
                    version: 1
                    project:
                      platforms:
                        - android
                        - ios
                    mobile:
                      iosSimAppPaths:
                        - ios/NoDt.app
                    """, StandardCharsets.UTF_8);

            Map<String, Object> noDtRes = new SystemProbe(repoNoDt).probe(false);
            Map<String, Object> noDtRt = (Map<String, Object>) noDtRes.get("runtime");
            Map<String, Object> noDtBins = (Map<String, Object>) noDtRt.get("mobileBinaries");
            assertNotNull(noDtBins);
            assertEquals(false, noDtBins.get("androidApkExists"));
            assertNull(noDtBins.get("androidPackageId"));
            assertEquals(true, noDtBins.get("iosAppExists"));
            assertNull(noDtBins.get("iosPlatformName"));
        } finally {
            if (prevSkipAdb == null) {
                System.clearProperty("shaft.dashboard.skipLiveAdb");
            } else {
                System.setProperty("shaft.dashboard.skipLiveAdb", prevSkipAdb);
            }
        }

        // buildCapabilities branches: appium drivers false, appium missing, ios ok on macos vs linux
        SystemProbe sp = new SystemProbe(temp);
        Map<String, Object> appiumDriversFalse = ProbeSupport.checkItem(
                "appium", "Appium", true, "warn", "Missing drivers", "");
        appiumDriversFalse.put("uiautomator2Installed", false);
        appiumDriversFalse.put("xcuitestInstalled", false);
        Map<String, Object> iosOk = ProbeSupport.checkItem("ios", "Xcode", true, "ok", "Xcode ready", "");

        Map<String, Object> capsMac = sp.buildCapabilities(
                "macos", false, List.of(appiumDriversFalse, iosOk),
                Map.of("appium", Map.of("ready", false)),
                Set.of("ios", "android"));
        assertEquals(false, capsMac.get("appiumReady"));
        assertEquals(false, capsMac.get("appiumRunning"));
        assertEquals(4723, capsMac.get("appiumPort"));
        assertEquals(false, capsMac.get("uiautomator2Installed"));
        assertEquals(false, capsMac.get("xcuitestInstalled"));
        assertEquals(true, capsMac.get("iosSupported"));

        Map<String, Object> capsLinuxNoAppium = sp.buildCapabilities(
                "linux", true, List.of(iosOk), Map.of(), Set.of("ios"));
        assertEquals(false, capsLinuxNoAppium.get("uiautomator2Installed"));
        assertEquals(false, capsLinuxNoAppium.get("xcuitestInstalled"));
        assertEquals(false, capsLinuxNoAppium.get("iosSupported"));

        // buildDiagnostics branches: warn with no fixAction/fixCommand, non-applicable skipped, ios-runtime guards
        List<Map<String, Object>> plainDiags = SystemProbe.buildDiagnostics(
                "macos", false,
                List.of(
                        ProbeSupport.checkItem("plain", "Plain Warn", true, "warn", "details", "hint"),
                        ProbeSupport.checkItem("ignored", "Ignored", false, "missing", "details", ""),
                        ProbeSupport.checkItem("ok-item", "OK", true, "ok", "details", "")),
                Map.of("simulators", List.of(Map.of("udid", "U1"))),
                Set.of("ios"));
        assertEquals(1, plainDiags.size());
        assertNull(plainDiags.get(0).get("fixType"));

        assertTrue(SystemProbe.buildDiagnostics(
                "macos", true, List.of(), Map.of("simulators", List.of()), Set.of("ios")).isEmpty());
        assertTrue(SystemProbe.buildDiagnostics(
                "linux", false, List.of(), Map.of("simulators", List.of()), Set.of("ios")).isEmpty());
        assertTrue(SystemProbe.buildDiagnostics(
                "macos", false, List.of(), Map.of("simulators", "not-a-list"), Set.of("ios")).isEmpty());

        assertEquals(true, SystemProbe.summarizeChecks(List.of()).get("overallReady"));
        assertEquals(false, SystemProbe.summarizeChecks(List.of(
                ProbeSupport.checkItem("x", "X", true, "warn", "d", ""))).get("overallReady"));
    }

    @Test
    void relativizeRepoPathHandlesSymlinkedAndNonExistentRoots(@TempDir Path base) throws Exception {
        Path missingRoot = base.resolve("not-created-yet");
        Path missingChild = missingRoot.resolve("target/apk/app-under-test.apk");
        assertEquals("target/apk/app-under-test.apk",
                SystemProbe.relativizeRepoPath(missingRoot, missingChild));

        Path realRepo = Files.createDirectories(base.resolve("private/repo"));
        Files.writeString(realRepo.resolve("shaft-dashboard.yaml"), """
                version: 1
                project:
                  name: MobileSymlinkTest
                  platforms:
                    - android
                    - ios
                """, StandardCharsets.UTF_8);
        Path apk = Files.createDirectories(realRepo.resolve("target/apk")).resolve("app-under-test.apk");
        Files.writeString(apk, "fake-apk", StandardCharsets.UTF_8);
        Path iosApp = Files.createDirectories(realRepo.resolve("target/ios/app.app"));
        Files.writeString(iosApp.resolve("Info.plist"), """
                <plist>
                  <dict>
                    <key>DTPlatformName</key>
                    <string>iphonesimulator</string>
                  </dict>
                </plist>
                """, StandardCharsets.UTF_8);
        Path linkRepo = base.resolve("var-repo-link");
        try {
            Files.createSymbolicLink(linkRepo, realRepo);
        } catch (UnsupportedOperationException | SecurityException ignored) {
            return;
        }
        assertEquals("target/apk/app-under-test.apk",
                SystemProbe.relativizeRepoPath(linkRepo, apk.toRealPath()));
        Map<String, Object> probe = new SystemProbe(linkRepo).probe(false);
        @SuppressWarnings("unchecked")
        Map<String, Object> runtime = (Map<String, Object>) probe.get("runtime");
        @SuppressWarnings("unchecked")
        Map<String, Object> mobileBinaries = (Map<String, Object>) runtime.get("mobileBinaries");
        assertEquals(true, mobileBinaries.get("androidApkExists"));
        assertEquals("target/apk/app-under-test.apk", mobileBinaries.get("androidApkPath"));
        assertEquals(true, mobileBinaries.get("iosAppExists"));
        assertEquals("target/ios/app.app", mobileBinaries.get("iosAppPath"));
    }
}
