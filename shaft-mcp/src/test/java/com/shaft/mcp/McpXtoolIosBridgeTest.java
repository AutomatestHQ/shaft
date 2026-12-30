package com.shaft.mcp;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpXtoolIosBridgeTest {

    @TempDir
    Path temp;

    @Test
    void resolveXtoolBinarySearchesPathUserLocalAndWindowsExtensions() throws Exception {
        if (java.io.File.pathSeparatorChar == ':') {
            Path pathDir = Files.createDirectories(temp.resolve("bin"));
            Path xtoolLinux = Files.writeString(pathDir.resolve("xtool"), "#!/bin/sh\n");
            String resolved = McpMobileLifecycleHelper.resolveXtoolBinary(
                    "Linux", Map.of("PATH", "\"" + pathDir + "\"::\0bad"), temp.resolve("empty-home"));
            assertEquals(xtoolLinux.toAbsolutePath().normalize().toString(), resolved);
        }

        Path home = Files.createDirectories(temp.resolve("home"));
        Path localXtool = Files.createDirectories(home.resolve(".local/bin")).resolve("xtool");
        Files.writeString(localXtool, "#!/bin/sh\n");
        assertEquals(localXtool.toAbsolutePath().normalize().toString(),
                McpMobileLifecycleHelper.resolveXtoolBinary("Mac OS X", Map.of("PATH", ""), home));

        Path winDir = Files.createDirectories(temp.resolve("win-bin"));
        Path winExe = Files.writeString(winDir.resolve("xtool.exe"), "");
        assertEquals(winExe.toAbsolutePath().normalize().toString(),
                McpMobileLifecycleHelper.resolveXtoolBinary("Windows 11", Map.of("Path", winDir.toString()), null));

        assertNull(McpMobileLifecycleHelper.resolveXtoolBinary("Windows 11", Map.of("PATH", ""), null));
    }

    @Test
    void parseConnectedIosDevicesHandlesUsbWifiSpecialNamesAndNoise() {
        String output = """
                Mohab's iPhone 15 Pro [USB]: 00008130-001234567890001E
                Lab iPad (Gen 10) [Network]: 00008120-00ABCDEF12345678
                malformed line without brackets
                 [USB]: missing-name
                NoUdid [USB]:
                EmptyConn []: 12345
                """;
        List<Map<String, String>> devices = McpXtoolIosBridge.parseConnectedIosDevices(output);
        assertEquals(2, devices.size());
        assertEquals("Mohab's iPhone 15 Pro", devices.get(0).get("name"));
        assertEquals("USB", devices.get(0).get("connectionType"));
        assertEquals("00008130-001234567890001E", devices.get(0).get("udid"));
        assertEquals("Lab iPad (Gen 10)", devices.get(1).get("name"));
        assertEquals("Network", devices.get(1).get("connectionType"));
        assertEquals("00008120-00ABCDEF12345678", devices.get(1).get("udid"));
        assertTrue(McpXtoolIosBridge.parseConnectedIosDevices("").isEmpty());
        assertTrue(McpXtoolIosBridge.parseConnectedIosDevices(null).isEmpty());
    }

    @Test
    void listEmulatorsExposesConnectedIosDevicesWithNoWaitAndGracefulFallback() throws Exception {
        Path binDir = Files.createDirectories(temp.resolve("xtool-bin"));
        Path xtool = Files.writeString(binDir.resolve("xtool"), "#!/bin/sh\n");

        List<List<String>> recorded = new ArrayList<>();
        McpProcessRunner runner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory,
                                     Map<String, String> environment, Duration timeout) {
                recorded.add(command);
                if (command.get(0).endsWith("xtool")) {
                    return new ProcessResult(0,
                            "iPhone 16 Pro [USB]: UDID-USB-1\niPad Air [Wi-Fi]: UDID-WIFI-2\n", "", false);
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new UnsupportedOperationException();
            }
        };

        McpMobileLifecycleHelper linuxHelper = new McpMobileLifecycleHelper(
                runner, temp, Map.of("PATH", binDir.toString()), temp, "Linux");
        Map<String, Object> listed = linuxHelper.listEmulators();
        @SuppressWarnings("unchecked")
        List<Map<String, String>> connected = (List<Map<String, String>>) listed.get("connectedIosDevices");
        assertNotNull(connected);
        assertEquals(2, connected.size());
        assertEquals("UDID-USB-1", connected.get(0).get("udid"));
        assertTrue(recorded.stream().anyMatch(cmd -> cmd.equals(
                List.of(xtool.toAbsolutePath().normalize().toString(), "devices", "--no-wait"))));

        // Non-zero exit records diagnostic cleanly
        McpProcessRunner failingRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory,
                                     Map<String, String> environment, Duration timeout) {
                return new ProcessResult(1, "", "usbmuxd socket unavailable\ndetail", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new UnsupportedOperationException();
            }
        };
        McpMobileLifecycleHelper errHelper = new McpMobileLifecycleHelper(
                failingRunner, temp, Map.of("PATH", binDir.toString()), temp, "Linux");
        Map<String, Object> errList = errHelper.listEmulators();
        List<?> errConnected = (List<?>) errList.get("connectedIosDevices");
        List<?> errDiagnostics = (List<?>) errList.get("diagnostics");
        assertNotNull(errConnected);
        assertNotNull(errDiagnostics);
        assertTrue(errConnected.isEmpty());
        assertTrue(errDiagnostics.stream()
                .anyMatch(d -> d.toString().contains("xtool devices --no-wait")));

        // Timed-out xtool devices --no-wait emits timeout diagnostic
        McpProcessRunner timeoutRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory,
                                     Map<String, String> environment, Duration timeout) {
                return new ProcessResult(-1, "", "", true);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new UnsupportedOperationException();
            }
        };
        McpMobileLifecycleHelper timeoutHelper = new McpMobileLifecycleHelper(
                timeoutRunner, temp, Map.of("PATH", binDir.toString()), temp, "Linux");
        List<?> timeoutDiagnostics = (List<?>) timeoutHelper.listEmulators().get("diagnostics");
        assertNotNull(timeoutDiagnostics);
        assertTrue(timeoutDiagnostics.stream().anyMatch(d -> d.toString().contains("timed out")));

        // Absent xtool degrades cleanly on Windows with empty PATH
        McpMobileLifecycleHelper absentHelper = new McpMobileLifecycleHelper(
                runner, temp, Map.of("PATH", ""), null, "Windows 11");
        assertTrue(absentHelper.collectConnectedIosDevices().isEmpty());
    }

    @Test
    void installUninstallAndLaunchRouteBetweenXtoolAndSimctlAcrossOs() throws Exception {
        Path binDir = Files.createDirectories(temp.resolve("route-bin"));
        Path xtool = Files.writeString(binDir.resolve("xtool"), "#!/bin/sh\n");
        String xtoolStr = xtool.toAbsolutePath().normalize().toString();

        Path validIpa = writeSyntheticIpa(temp.resolve("ValidDevice.ipa"), "Payload/Demo.app/Info.plist",
                xmlPlist("iphoneos", List.of("iPhoneOS")));
        Path simulatorIpa = writeSyntheticIpa(temp.resolve("SimBuild.ipa"), "Payload/Demo.app/Info.plist",
                xmlPlist("iphonesimulator", List.of("iPhoneSimulator")));

        List<List<String>> recorded = new ArrayList<>();
        McpProcessRunner runner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory,
                                     Map<String, String> environment, Duration timeout) {
                recorded.add(command);
                return new ProcessResult(0, "ok", "", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new UnsupportedOperationException();
            }
        };

        // 1. Linux + simulator .ipa -> fail closed BEFORE invoking xtool
        McpMobileLifecycleHelper linuxHelper = new McpMobileLifecycleHelper(
                runner, temp, Map.of("PATH", binDir.toString()), temp, "Linux");
        Map<String, Object> rejected = linuxHelper.installApp("iOS", "00008130-UDID", simulatorIpa.toString());
        assertEquals(false, rejected.get("successful"));
        assertEquals("xtool", rejected.get("bridge"));
        assertTrue(String.valueOf(rejected.get("stderr")).contains("iphonesimulator"));
        assertTrue(recorded.isEmpty());

        // 2. Linux + valid iphoneos .ipa with explicit UDID -> xtool install --udid ...
        Map<String, Object> installed = linuxHelper.installApp("iOS", "00008130-UDID", validIpa.toString());
        assertEquals(true, installed.get("successful"));
        assertEquals("xtool", installed.get("bridge"));
        assertEquals(List.of(xtoolStr, "install", "--udid", "00008130-UDID", validIpa.toString()), recorded.get(0));

        // 3. Linux + target="booted" omits --udid
        linuxHelper.installApp("iOS", "booted", validIpa.toString());
        assertEquals(List.of(xtoolStr, "install", validIpa.toString()), recorded.get(1));

        // 4. Linux uninstall routes to xtool uninstall
        Map<String, Object> uninstalled = linuxHelper.uninstallApp("iOS", "00008130-UDID", "com.example.app");
        assertEquals(true, uninstalled.get("successful"));
        assertEquals(List.of(xtoolStr, "uninstall", "--udid", "00008130-UDID", "com.example.app"), recorded.get(2));

        // 5. Launch physical iOS app with args
        Map<String, Object> launched = linuxHelper.launchPhysicalIosApp(
                "00008130-UDID", "com.example.app", List.of("--env", "staging", " "));
        assertEquals(true, launched.get("successful"));
        assertEquals(List.of(xtoolStr, "launch", "--udid", "00008130-UDID", "com.example.app", "--env", "staging"),
                recorded.get(3));

        // 6. macOS + .app preserves xcrun simctl 100%, macOS + .ipa uses xtool
        McpMobileLifecycleHelper macHelper = new McpMobileLifecycleHelper(
                runner, temp, Map.of("PATH", binDir.toString()), temp, "Mac OS X");
        macHelper.installApp("iOS", "booted", "/tmp/Demo.app");
        assertEquals(List.of("xcrun", "simctl", "install", "booted", "/tmp/Demo.app"), recorded.get(4));
        macHelper.uninstallApp("iOS", "SIM-1", "com.example.sim");
        assertEquals(List.of("xcrun", "simctl", "uninstall", "SIM-1", "com.example.sim"), recorded.get(5));
        macHelper.installApp("iOS", null, validIpa.toString());
        assertEquals(List.of(xtoolStr, "install", validIpa.toString()), recorded.get(6));

        // 7. Missing xtool fails closed cleanly for install/uninstall/launch
        McpMobileLifecycleHelper noXtool = new McpMobileLifecycleHelper(
                runner, temp, Map.of("PATH", ""), null, "Windows 11");
        assertEquals(false, noXtool.installApp("iOS", "", validIpa.toString()).get("successful"));
        assertEquals(false, noXtool.uninstallApp("iOS", "", "com.example.app").get("successful"));
        assertEquals(false, noXtool.launchPhysicalIosApp("", "com.example.app", null).get("successful"));

        // 8. Invalid path chars fail closed & leading-dash option injection rejected
        assertEquals(false, linuxHelper.installPhysicalIosApp("00008130-UDID", "bad\0path.ipa").get("successful"));
        assertThrows(IllegalArgumentException.class,
                () -> McpXtoolIosBridge.xtoolInstallCommand(xtoolStr, "--help", validIpa.toString()));
        assertThrows(IllegalArgumentException.class,
                () -> McpXtoolIosBridge.xtoolInstallCommand(xtoolStr, "UDID-1", "--evil.ipa"));
        assertThrows(IllegalArgumentException.class,
                () -> McpXtoolIosBridge.xtoolUninstallCommand(xtoolStr, "UDID-1", "-flag"));
        assertThrows(IllegalArgumentException.class,
                () -> McpXtoolIosBridge.xtoolLaunchCommand(xtoolStr, "UDID-1", "--bad", List.of()));
    }

    @Test
    void ipaValidationCoversXmlBinaryPlistAndFailClosedEdgeCases() throws Exception {
        // XML with xtool-style CFBundleSupportedPlatforms=[iPhoneOS] and no DTPlatformName -> valid
        Path xtoolPacked = writeSyntheticIpa(temp.resolve("XtoolPacked.ipa"), "Payload/MyApp.app/Info.plist",
                xmlPlist(null, List.of("iPhoneOS")));
        assertTrue(McpXtoolIosBridge.validateIpaForDeviceInstall(xtoolPacked).valid());

        // XML with CFBundleSupportedPlatforms=[iPhoneSimulator] and no DTPlatformName -> rejected
        Path simSupported = writeSyntheticIpa(temp.resolve("SimSupported.ipa"), "Payload/MyApp.app/Info.plist",
                xmlPlist(null, List.of("iPhoneSimulator")));
        assertFalse(McpXtoolIosBridge.validateIpaForDeviceInstall(simSupported).valid());

        // XML with DTPlatformName=iphoneos but contradicting simulator-only supported platforms -> rejected
        Path contradicted = writeSyntheticIpa(temp.resolve("Contradicted.ipa"), "Payload/MyApp.app/Info.plist",
                xmlPlist("iphoneos", List.of("iPhoneSimulator")));
        assertFalse(McpXtoolIosBridge.validateIpaForDeviceInstall(contradicted).valid());

        // XML with neither platform field -> fail closed
        Path neither = writeSyntheticIpa(temp.resolve("EmptyDict.ipa"), "Payload/MyApp.app/Info.plist",
                xmlPlist(null, List.of()));
        assertFalse(McpXtoolIosBridge.validateIpaForDeviceInstall(neither).valid());

        // XML with nested dict + comment + entities -> still reads top-level DTPlatformName
        String nestedXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                <plist version="1.0">
                <!-- header comment -->
                <dict>
                  <key>Nested</key>
                  <dict>
                    <key>DTPlatformName</key>
                    <string>iphonesimulator</string>
                  </dict>
                  <key>Flag</key>
                  <true/>
                  <key>DTPlatformName</key>
                  <string>iphoneos</string>
                </dict>
                </plist>
                """;
        assertTrue(McpXtoolIosBridge.evaluateInfoPlistBytes(nestedXml.getBytes(StandardCharsets.UTF_8)).valid());

        // Binary plist (bplist00): valid iphoneos and rejected iphonesimulator
        Path validBplist = writeSyntheticIpa(temp.resolve("ValidBplist.ipa"), "Payload/Bin.app/Info.plist",
                buildBinaryPlist("iphoneos", List.of("iPhoneOS")));
        assertTrue(McpXtoolIosBridge.validateIpaForDeviceInstall(validBplist).valid());

        Path simBplist = writeSyntheticIpa(temp.resolve("SimBplist.ipa"), "Payload/Bin.app/Info.plist",
                buildBinaryPlist("iphonesimulator", List.of("iPhoneSimulator")));
        assertFalse(McpXtoolIosBridge.validateIpaForDeviceInstall(simBplist).valid());

        // Missing file, missing Info.plist, malformed XML, truncated/corrupt bplist00
        assertFalse(McpXtoolIosBridge.validateIpaForDeviceInstall(temp.resolve("missing.ipa")).valid());
        assertFalse(McpXtoolIosBridge.validateIpaForDeviceInstall(null).valid());
        Path noPlistIpa = writeSyntheticIpa(temp.resolve("NoPlist.ipa"),
                "Payload/Bin.app/PlugIns/Ext.app/Info.plist", xmlPlist("iphoneos", List.of("iPhoneOS")));
        assertFalse(McpXtoolIosBridge.validateIpaForDeviceInstall(noPlistIpa).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes("not a plist".getBytes(StandardCharsets.UTF_8)).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes("bplist00short".getBytes(StandardCharsets.US_ASCII)).valid());
        byte[] badBplist = new byte[48];
        System.arraycopy("bplist00".getBytes(StandardCharsets.US_ASCII), 0, badBplist, 0, 8);
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(badBplist).valid());

        // R1 hardening: binary plist signed-long overflow & 8-byte MSB-set extended length fail closed
        byte[] overflowOffsetBplist = buildBinaryPlist("iphoneos", List.of("iPhoneOS"));
        writeBeLongAt(overflowOffsetBplist, overflowOffsetBplist.length - 8, Long.MAX_VALUE - 5L);
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(overflowOffsetBplist).valid());

        byte[] negativeExtLenBplist = buildBinaryPlistWithNegativeExtLen();
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(negativeExtLenBplist).valid());

        // R1 hardening: XML CDATA spoofing, attributes, comments inside array, DTD internal subset
        String spoofCdataXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE plist [ <!ENTITY x "y"> ]>
                <plist version="1.0">
                <dict id="root">
                  <key>Notes</key>
                  <string><![CDATA[<key>DTPlatformName</key><string>iphoneos</string>]]></string>
                  <key>DTPlatformName</key>
                  <string xml:space="preserve">iphonesimulator</string>
                </dict>
                </plist>
                """;
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(spoofCdataXml.getBytes(StandardCharsets.UTF_8)).valid());

        String commentedArrayXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <plist version="1.0">
                <dict id="1">
                  <key>DTPlatformName</key>
                  <string xml:space="preserve">iphoneos</string>
                  <key>CFBundleSupportedPlatforms</key>
                  <array>
                    <!-- <string>iPhoneOS</string> -->
                    <string>iPhoneSimulator</string>
                  </array>
                </dict>
                </plist>
                """;
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(commentedArrayXml.getBytes(StandardCharsets.UTF_8)).valid());

        String cdataValidXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <plist version="1.0">
                <dict id="1">
                  <key>DTPlatformName</key>
                  <string><![CDATA[iphone]]><![CDATA[os]]></string>
                </dict>
                </plist>
                """;
        assertTrue(McpXtoolIosBridge.evaluateInfoPlistBytes(cdataValidXml.getBytes(StandardCharsets.UTF_8)).valid());

        // R2 hardening: CDATA inside <array> cannot spoof iPhoneOS; comment containing <![CDATA[ cannot break closing tag
        String arrayCdataSpoofXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <plist version="1.0">
                <dict>
                  <key>CFBundleSupportedPlatforms</key>
                  <array>
                    <![CDATA[<x/><string>iPhoneOS</string>]]>
                    <string>iPhoneSimulator</string>
                  </array>
                </dict>
                </plist>
                """;
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(arrayCdataSpoofXml.getBytes(StandardCharsets.UTF_8)).valid());

        String commentBeforeCdataXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <plist version="1.0">
                <dict>
                  <key>DTPlatformName</key>
                  <string><!-- <![CDATA[ -->iphonesimulator</string>
                </dict>
                </plist>
                """;
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(commentBeforeCdataXml.getBytes(StandardCharsets.UTF_8)).valid());

        // R2 hardening: .app bundle directory validation on non-macOS rejects simulator builds
        Path simAppDir = Files.createDirectories(temp.resolve("SimDir.app"));
        Files.write(simAppDir.resolve("Info.plist"), xmlPlist("iphonesimulator", List.of("iPhoneSimulator")));
        assertFalse(McpXtoolIosBridge.validateAppBundleInfoPlist(simAppDir).valid());
        Path devAppDir = Files.createDirectories(temp.resolve("DevDir.app"));
        Files.write(devAppDir.resolve("Info.plist"), xmlPlist("iphoneos", List.of("iPhoneOS")));
        assertTrue(McpXtoolIosBridge.validateAppBundleInfoPlist(devAppDir).valid());

        // R1 hardening: multiple top-level Payload/*.app/Info.plist entries rejected fail-closed
        Path ambiguousIpa = temp.resolve("Ambiguous.ipa");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(ambiguousIpa))) {
            zos.putNextEntry(new ZipEntry("Payload/A.app/Info.plist"));
            zos.write(xmlPlist("iphoneos", List.of("iPhoneOS")));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("Payload/Real.app/Info.plist"));
            zos.write(xmlPlist("iphonesimulator", List.of("iPhoneSimulator")));
            zos.closeEntry();
        }
        assertFalse(McpXtoolIosBridge.validateIpaForDeviceInstall(ambiguousIpa).valid());
    }

    @Test
    void toolchainStatusIosRedactsXtoolAuthPiiAndReportsLinuxPrerequisites() throws Exception {
        Path binDir = Files.createDirectories(temp.resolve("linux-bin"));
        Files.writeString(binDir.resolve("xtool"), "#!/bin/sh\n");
        Files.writeString(binDir.resolve("usbmuxd"), "#!/bin/sh\n");
        Files.writeString(binDir.resolve("zip"), "#!/bin/sh\n");
        Files.writeString(binDir.resolve("unzip"), "#!/bin/sh\n");

        String sensitiveAppleId = "mohab.private.appleid@example.org";
        String sensitiveTeamId = "TEAM99SECRET";
        String sensitiveKeyId = "ASCKEY77ZZZ";
        String rawAuthOutput = "Logged in.\nApple ID: " + sensitiveAppleId
                + "\nTeam ID: " + sensitiveTeamId + "\nKey ID: " + sensitiveKeyId + "\n";

        McpProcessRunner authRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory,
                                     Map<String, String> environment, Duration timeout) {
                String joined = String.join(" ", command);
                if (joined.contains("xtool") && joined.contains("--version")) {
                    return new ProcessResult(0, "1.27.0\n", "", false);
                }
                if (joined.contains("xtool") && joined.contains("auth status")) {
                    return new ProcessResult(0, rawAuthOutput, "stderr-" + sensitiveTeamId, false);
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new UnsupportedOperationException();
            }
        };

        McpMobileToolchainService toolchain = new McpMobileToolchainService(
                authRunner, Map.of("PATH", binDir.toString()), temp.resolve("tools"), "Linux", "amd64", temp);
        McpMobileInspectorRecordingService inspector = new McpMobileInspectorRecordingService(
                McpWorkspacePolicy.of(temp), new McpMobileRecordingService(McpWorkspacePolicy.of(temp)), toolchain);

        McpMobileToolchainStatus status = inspector.toolchainStatus("iOS");

        assertTrue(status.xtoolAvailable());
        assertEquals("1.27.0", status.xtoolVersion());
        assertTrue(status.xtoolAuthenticated());
        assertTrue(status.usbmuxdAvailable());
        assertTrue(status.zipAvailable());
        assertTrue(status.unzipAvailable());

        String serialized = new ObjectMapper().writeValueAsString(status);
        assertFalse(serialized.contains(sensitiveAppleId), "Apple ID leaked into toolchainStatus JSON");
        assertFalse(serialized.contains(sensitiveTeamId), "Team ID leaked into toolchainStatus JSON");
        assertFalse(serialized.contains(sensitiveKeyId), "ASC Key ID leaked into toolchainStatus JSON");

        // Unauthenticated xtool reports false and non-PII diagnostic
        McpProcessRunner loggedOutRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory,
                                     Map<String, String> environment, Duration timeout) {
                String joined = String.join(" ", command);
                if (joined.contains("auth status")) {
                    return new ProcessResult(0, "Logged out\n", "", false);
                }
                if (joined.contains("--version")) {
                    return new ProcessResult(1, "", "err", false);
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new UnsupportedOperationException();
            }
        };
        McpMobileToolchainService loggedOutService = new McpMobileToolchainService(
                loggedOutRunner, Map.of("PATH", binDir.toString()), temp.resolve("tools2"), "Linux", "amd64", temp);
        McpMobileToolchainStatus loggedOutStatus = loggedOutService.status("iOS");
        assertTrue(loggedOutStatus.xtoolAvailable());
        assertFalse(loggedOutStatus.xtoolAuthenticated());
        assertTrue(loggedOutStatus.diagnostics().stream()
                .anyMatch(d -> "xtool-auth".equals(d.dependencyId()) && !d.available()));
    }

    @Test
    void deterministicScreenshotVideoAndAnimatedGifHelpersWorkPureJdk() throws Exception {
        byte[] redPng = pngBytes(Color.RED);
        byte[] bluePng = pngBytes(Color.BLUE);
        byte[] greenPng = pngBytes(Color.GREEN);
        List<byte[]> frameQueue = List.of(redPng, bluePng, greenPng);
        final int[] frameIdx = {0};

        McpMobileMediaCaptureHelper.BinaryCaptureRunner binaryRunner = (cmd, wd, env, timeout) -> {
            byte[] next = frameQueue.get(Math.min(frameIdx[0]++, frameQueue.size() - 1));
            return new McpMobileMediaCaptureHelper.BinaryProcessResult(0, next, "", false);
        };
        McpProcessRunner processRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory,
                                     Map<String, String> environment, Duration timeout) {
                if (command.contains("screenshot")) {
                    try {
                        Files.write(Path.of(command.get(command.size() - 1)), bluePng);
                    } catch (IOException ex) {
                        throw new RuntimeException(ex);
                    }
                }
                return new ProcessResult(0, "recorded", "", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new UnsupportedOperationException();
            }
        };

        McpMobileLifecycleHelper helper = new McpMobileLifecycleHelper(
                processRunner, temp, Map.of("PATH", ""), temp, "Linux", binaryRunner);

        // Command builders
        List<String> androidShotCmd = McpMobileLifecycleHelper.screenshotCommand("Android", "emu-5554", null);
        assertTrue(androidShotCmd.contains("exec-out"));
        assertTrue(androidShotCmd.contains("screencap"));
        assertTrue(androidShotCmd.contains("-p"));
        List<String> iosShotCmd = McpMobileLifecycleHelper.screenshotCommand("iOS", null, temp.resolve("ios.png"));
        assertEquals(List.of("xcrun", "simctl", "io", "booted", "screenshot", temp.resolve("ios.png").toString()),
                iosShotCmd);
        List<String> androidRecCmd = McpMobileLifecycleHelper.recordVideoCommand("Android", "emu-5554", "/sdcard/v.mp4", 999);
        assertTrue(androidRecCmd.contains("180"));
        List<String> iosRecCmd = McpMobileLifecycleHelper.recordVideoCommand("iOS", "SIM-1", "/tmp/v.mp4", 0);
        assertEquals(List.of("xcrun", "simctl", "io", "SIM-1", "recordVideo", "--codec=h264", "--force", "/tmp/v.mp4"),
                iosRecCmd);

        // Android & iOS screenshots
        Path androidShot = temp.resolve("shots/android.png");
        Map<String, Object> androidRes = helper.captureScreenshot("Android", "emu-5554", androidShot);
        assertEquals(true, androidRes.get("successful"));
        assertTrue(McpMobileMediaCaptureHelper.hasPngSignature(Files.readAllBytes(androidShot)));

        Path iosShot = temp.resolve("shots/ios.png");
        Map<String, Object> iosRes = helper.captureScreenshot("iOS", "booted", iosShot);
        assertEquals(true, iosRes.get("successful"));
        assertNotEquals(0L, Files.size(iosShot));

        // Video recording
        Map<String, Object> recRes = helper.recordVideo("Android", "emu-5554", "/sdcard/demo.mp4", 10);
        assertEquals(true, recRes.get("successful"));
        assertEquals(10, recRes.get("durationSeconds"));

        // Deterministic animated GIF capture (3 frames)
        frameIdx[0] = 0;
        Path gifPath = temp.resolve("shots/flow.gif");
        Map<String, Object> gifRes = helper.captureAnimatedGif("Android", "emu-5554", gifPath, 3, 120);
        assertEquals(true, gifRes.get("successful"));
        assertEquals(3, gifRes.get("frameCount"));
        byte[] gifBytes = Files.readAllBytes(gifPath);
        assertTrue(new String(gifBytes, 0, 6, StandardCharsets.US_ASCII).startsWith("GIF89a"));
        assertTrue(new String(gifBytes, StandardCharsets.ISO_8859_1).contains("NETSCAPE2.0"));
        assertEquals(3, countGifFrames(gifPath));

        // Failure & validation branches
        McpMobileLifecycleHelper failingBinary = new McpMobileLifecycleHelper(
                processRunner, temp, Map.of("PATH", ""), temp, "Linux",
                (cmd, wd, env, timeout) -> new McpMobileMediaCaptureHelper.BinaryProcessResult(1, new byte[0], "adb err", false));
        assertEquals(false, failingBinary.captureScreenshot("Android", "", temp.resolve("fail.png")).get("successful"));
        assertEquals(false, failingBinary.captureAnimatedGif("Android", "", temp.resolve("fail.gif"), 2, 100).get("successful"));
        assertThrows(IllegalArgumentException.class,
                () -> McpMobileMediaCaptureHelper.writeAnimatedGif(List.of(), 100, temp.resolve("empty.gif")));
        assertFalse(McpMobileMediaCaptureHelper.hasPngSignature(null));
        assertFalse(McpMobileMediaCaptureHelper.hasPngSignature(new byte[]{1, 2, 3}));
        assertFalse(McpMobileMediaCaptureHelper.hasPngSignature(new byte[]{0, 0, 0, 0, 0, 0, 0, 0}));

        // Exercise BinaryCaptureRunner.via(McpProcessRunner) success, timeout, and start-error paths
        Process okProc = org.mockito.Mockito.mock(Process.class);
        org.mockito.Mockito.when(okProc.getInputStream()).thenReturn(new java.io.ByteArrayInputStream(redPng));
        org.mockito.Mockito.when(okProc.getErrorStream())
                .thenReturn(new java.io.ByteArrayInputStream("warn".getBytes(StandardCharsets.UTF_8)));
        org.mockito.Mockito.when(okProc.waitFor(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(true);
        org.mockito.Mockito.when(okProc.exitValue()).thenReturn(0);
        McpProcessRunner okStartRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                return okProc;
            }
        };
        McpMobileMediaCaptureHelper.BinaryProcessResult viaOk =
                McpMobileMediaCaptureHelper.BinaryCaptureRunner.via(okStartRunner)
                        .runBinary(List.of("adb", "exec-out", "screencap", "-p"), temp, Map.of(), Duration.ofSeconds(5));
        assertEquals(0, viaOk.exitCode());
        assertFalse(viaOk.timedOut());
        assertTrue(McpMobileMediaCaptureHelper.hasPngSignature(viaOk.stdout()));
        assertEquals("warn", viaOk.stderr());

        Process timeoutProc = org.mockito.Mockito.mock(Process.class);
        java.io.InputStream blockingStream = new java.io.InputStream() {
            @Override
            public int read() throws IOException {
                try {
                    Thread.sleep(60_000L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return -1;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return read();
            }
        };
        org.mockito.Mockito.when(timeoutProc.getInputStream()).thenReturn(blockingStream);
        org.mockito.Mockito.when(timeoutProc.getErrorStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        org.mockito.Mockito.when(timeoutProc.waitFor(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(false);
        McpProcessRunner timeoutStartRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                return timeoutProc;
            }
        };
        McpMobileMediaCaptureHelper.BinaryProcessResult viaTimeout =
                McpMobileMediaCaptureHelper.BinaryCaptureRunner.via(timeoutStartRunner)
                        .runBinary(List.of("adb"), temp, Map.of(), Duration.ofMillis(20));
        assertTrue(viaTimeout.timedOut());

        // R2 hardening: iOS Simulator recordVideo stops cleanly via graceful SIGINT
        Process iosRecProc = org.mockito.Mockito.mock(Process.class);
        org.mockito.Mockito.when(iosRecProc.getInputStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        org.mockito.Mockito.when(iosRecProc.getErrorStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        org.mockito.Mockito.when(iosRecProc.pid()).thenReturn(4242L);
        org.mockito.Mockito.when(iosRecProc.waitFor(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(false, true);
        org.mockito.Mockito.when(iosRecProc.exitValue()).thenReturn(0);
        List<List<String>> sigintCommands = new ArrayList<>();
        McpProcessRunner iosRecRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                sigintCommands.add(c);
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                return iosRecProc;
            }
        };
        McpMobileLifecycleHelper iosRecHelper = new McpMobileLifecycleHelper(
                iosRecRunner, temp, Map.of("PATH", ""), temp, "Mac OS X", binaryRunner);
        Map<String, Object> iosRecRes = iosRecHelper.recordVideo("iOS", "booted", temp.resolve("sim.mp4").toString(), 2);
        assertEquals(true, iosRecRes.get("successful"));
        assertTrue(sigintCommands.stream().anyMatch(c -> c.equals(List.of("kill", "-INT", "4242"))));

        // Exercise indexed-color BufferedImage in writeAnimatedGif & leading-dash rejection in media commands
        BufferedImage indexed = new BufferedImage(4, 4, BufferedImage.TYPE_BYTE_INDEXED);
        Path indexedGif = temp.resolve("shots/indexed.gif");
        assertNotEquals(0L, McpMobileMediaCaptureHelper.writeAnimatedGif(List.of(indexed), 100, indexedGif));
        assertThrows(IllegalArgumentException.class,
                () -> McpMobileLifecycleHelper.screenshotCommand("Android", "--evil", null));
        assertThrows(IllegalArgumentException.class,
                () -> McpMobileLifecycleHelper.screenshotCommand("iOS", "booted", Path.of("-evil.png")));
        assertThrows(IllegalArgumentException.class,
                () -> McpMobileLifecycleHelper.recordVideoCommand("iOS", "booted", "--evil.mp4", 5));

        McpMobileMediaCaptureHelper.BinaryProcessResult viaFail =
                McpMobileMediaCaptureHelper.BinaryCaptureRunner.via(processRunner)
                        .runBinary(List.of("adb"), temp, Map.of(), Duration.ofSeconds(1));
        assertEquals(-1, viaFail.exitCode());

        // Exercise 20-arg and 19-arg McpMobileToolchainStatus compatibility constructors
        McpMobileToolchainStatus compat20 = new McpMobileToolchainStatus(
                "iOS", true, true, true, false, false, false, false, false,
                temp, temp, temp, temp, "3.8.0", "1.0.0",
                List.of(), List.of(), List.of(), List.of(), List.of());
        assertFalse(compat20.xtoolAvailable());
        assertFalse(compat20.xtoolAuthenticated());
        assertEquals("", compat20.xtoolVersion());
        McpMobileToolchainStatus compat19 = new McpMobileToolchainStatus(
                "iOS", true, true, true, false, false, false, false, false,
                temp, temp, temp, temp, "3.8.0", "1.0.0",
                List.of(), List.of(), List.of(), List.of());
        assertFalse(compat19.xtoolAvailable());

        // Exercise remaining error/validation branches in McpMobileMediaCaptureHelper for >90% coverage
        assertThrows(IllegalArgumentException.class,
                () -> helper.captureScreenshot("Android", "", null));
        assertThrows(IllegalArgumentException.class,
                () -> helper.captureScreenshot("WindowsPhone", "", temp.resolve("bad.png")));
        assertThrows(IllegalArgumentException.class,
                () -> helper.captureAnimatedGif("Android", "", null, 2, 100));
        assertThrows(IllegalArgumentException.class,
                () -> McpMobileLifecycleHelper.recordVideoCommand("Android", "", " ", 5));

        McpMobileLifecycleHelper throwingBinary = new McpMobileLifecycleHelper(
                processRunner, temp, Map.of("PATH", ""), temp, "Linux",
                (cmd, wd, env, timeout) -> {
                    throw new IllegalStateException("binary boom");
                });
        assertEquals(false, throwingBinary.captureScreenshot("Android", "", temp.resolve("throw.png")).get("successful"));

        McpProcessRunner throwingRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                throw new IllegalStateException("runner boom");
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                throw new IllegalStateException("start boom");
            }
        };
        McpMobileLifecycleHelper throwingIos = new McpMobileLifecycleHelper(
                throwingRunner, temp, Map.of("PATH", ""), temp, "Mac OS X", binaryRunner);
        assertEquals(false, throwingIos.captureScreenshot("iOS", "booted", temp.resolve("ios-err.png")).get("successful"));
        assertEquals(false, throwingIos.recordVideo("Android", "", "/sdcard/a.mp4", 5).get("successful"));
        assertEquals(false, throwingIos.recordVideo("iOS", "booted", temp.resolve("ios-err.mp4").toString(), 5).get("successful"));

        // iOS screenshot writing non-PNG bytes fails closed
        McpProcessRunner nonPngIosRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                try {
                    Files.writeString(Path.of(c.get(c.size() - 1)), "not-a-png");
                } catch (IOException ex) {
                    throw new RuntimeException(ex);
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                throw new UnsupportedOperationException();
            }
        };
        McpMobileLifecycleHelper badPngIos = new McpMobileLifecycleHelper(
                nonPngIosRunner, temp, Map.of("PATH", ""), temp, "Mac OS X", binaryRunner);
        assertEquals(false, badPngIos.captureScreenshot("iOS", "booted", temp.resolve("bad-ios.png")).get("successful"));

        // iOS recordVideo hanging past SIGINT reaps and returns failure cleanly
        Process hungRecProc = org.mockito.Mockito.mock(Process.class);
        org.mockito.Mockito.when(hungRecProc.getInputStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        org.mockito.Mockito.when(hungRecProc.getErrorStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        org.mockito.Mockito.when(hungRecProc.pid()).thenReturn(0L);
        org.mockito.Mockito.when(hungRecProc.waitFor(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(false, false);
        McpProcessRunner hungRecRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                return hungRecProc;
            }
        };
        McpMobileLifecycleHelper hungRecHelper = new McpMobileLifecycleHelper(
                hungRecRunner, temp, Map.of("PATH", ""), temp, "Mac OS X", binaryRunner);
        assertEquals(false, hungRecHelper.recordVideo("iOS", "booted", temp.resolve("hung.mp4").toString(), 1).get("successful"));
    }

    @Test
    void xtoolBridgeFullBranchAndMalformedPlistCoverage() throws Exception {
        // Record normalization & OS/path helpers
        McpXtoolIosBridge.IpaValidationResult trimmedRes =
                new McpXtoolIosBridge.IpaValidationResult(false, " iphoneos ", List.of("iPhoneOS"), " err ");
        assertEquals("iphoneos", trimmedRes.platformName());
        assertEquals(List.of("iPhoneOS"), trimmedRes.supportedPlatforms());
        assertEquals("err", trimmedRes.errorMessage());

        assertFalse(McpXtoolIosBridge.isMacOs(null));
        assertTrue(McpXtoolIosBridge.isMacOs("Darwin"));
        assertFalse(McpXtoolIosBridge.isLinuxOs(null));
        assertFalse(McpXtoolIosBridge.isWindowsOs(null));
        assertFalse(McpXtoolIosBridge.isIpaPath(null));
        assertFalse(McpXtoolIosBridge.isXtoolAuthenticatedOutput(null));

        // Command builder null/blank/arg branches
        assertEquals(List.of("xtool", "launch", "com.a"),
                McpXtoolIosBridge.xtoolLaunchCommand("xtool", "", "com.a", null));
        List<String> mixedArgs = new ArrayList<>();
        mixedArgs.add("a");
        mixedArgs.add(null);
        mixedArgs.add("  ");
        assertEquals(List.of("xtool", "launch", "com.a", "a"),
                McpXtoolIosBridge.xtoolLaunchCommand("xtool", " ", "com.a", mixedArgs));
        assertThrows(IllegalArgumentException.class,
                () -> McpXtoolIosBridge.xtoolInstallCommand("xtool", "", " "));
        assertThrows(IllegalArgumentException.class,
                () -> McpXtoolIosBridge.xtoolUninstallCommand("xtool", "", ""));

        // probeToolchain error, timeout, long-version, blank-version, null env/home, missing Linux deps
        Path xtoolOnlyBin = Files.createDirectories(temp.resolve("xtool-only-bin"));
        Files.writeString(xtoolOnlyBin.resolve("xtool"), "#!/bin/sh\n");
        McpProcessRunner throwingProbe = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                throw new IllegalStateException("boom");
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                throw new UnsupportedOperationException();
            }
        };
        McpXtoolIosBridge.XtoolToolchainProbe errProbe =
                McpXtoolIosBridge.probeToolchain(throwingProbe, "Linux", Map.of("PATH", xtoolOnlyBin.toString()), null);
        assertTrue(errProbe.xtoolAvailable());
        assertEquals("", errProbe.xtoolVersion());
        assertFalse(errProbe.xtoolAuthenticated());
        assertFalse(McpXtoolIosBridge.buildDiagnostics(errProbe, true).isEmpty());

        McpProcessRunner longAndTimeoutProbe = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                if (c.contains("--version")) {
                    return new ProcessResult(0, "\n" + "1".repeat(120) + "\n", "", false);
                }
                return new ProcessResult(0, "Logged in.", "", true);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                throw new UnsupportedOperationException();
            }
        };
        McpXtoolIosBridge.XtoolToolchainProbe longProbe = McpXtoolIosBridge.probeToolchain(
                longAndTimeoutProbe, "Mac OS X", Map.of("PATH", xtoolOnlyBin.toString()), temp);
        assertEquals(80, longProbe.xtoolVersion().length());
        assertFalse(longProbe.xtoolAuthenticated());

        McpProcessRunner blankVersionProbe = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                return new ProcessResult(0, "   \n  ", "", false);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                throw new UnsupportedOperationException();
            }
        };
        McpXtoolIosBridge.XtoolToolchainProbe blankProbe = McpXtoolIosBridge.probeToolchain(
                blankVersionProbe, "Mac OS X", Map.of("PATH", xtoolOnlyBin.toString()), temp.resolve("no-such-home"));
        assertEquals("", blankProbe.xtoolVersion());
        assertFalse(McpXtoolIosBridge.probeToolchain(blankVersionProbe, "Windows 11", null, null).xtoolAvailable());
        assertFalse(McpXtoolIosBridge.resolveSystemBinary("missing-bin", "Windows 11", Map.of("OTHER", "1"), List.of()).isPresent());

        // .app bundle edge cases & empty stem IPA entry
        assertFalse(McpXtoolIosBridge.validateAppBundleInfoPlist(null).valid());
        assertFalse(McpXtoolIosBridge.validateAppBundleInfoPlist(temp.resolve("no-dir.app")).valid());
        Path emptyAppDir = Files.createDirectories(temp.resolve("NoPlistDir.app"));
        assertFalse(McpXtoolIosBridge.validateAppBundleInfoPlist(emptyAppDir).valid());

        Path emptyStemIpa = temp.resolve("EmptyStem.ipa");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(emptyStemIpa))) {
            zos.putNextEntry(new ZipEntry("Payload/"));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("Payload/.app/Info.plist"));
            zos.write(xmlPlist("iphoneos", List.of("iPhoneOS")));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("Other/App.app/Info.plist"));
            zos.write(xmlPlist("iphoneos", List.of("iPhoneOS")));
            zos.closeEntry();
        }
        assertFalse(McpXtoolIosBridge.validateIpaForDeviceInstall(emptyStemIpa).valid());

        // XML edge cases: both iPhoneOS+iPhoneSimulator, unterminated key, CDATA/DOCTYPE/comment/array edges
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(
                xmlPlist(null, List.of("iPhoneOS", "iPhoneSimulator"))).valid());
        assertTrue(McpXtoolIosBridge.evaluateInfoPlistBytes(
                xmlPlist("iphoneos", List.of("iPhoneOS", "iPhoneSimulator"))).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(
                "<plist>\n<dict>\n<key>unterminated".getBytes(StandardCharsets.UTF_8)).valid());
        String xmlEdges = """
                <?xml version="1.0"?>
                <!DOCTYPE plist [ <!ENTITY a "b"> ]>
                <plist version="1.0">
                <![CDATA[top-level-ignored]]>
                <dict>
                  <key>EmptyDict</key>
                  <dict/>
                  <key>Data</key>
                  <data>AAAA</data>
                  <key>DTPlatformName</key>
                  <string>ip<!--mid-->honeos</string>
                  <key>CFBundleSupportedPlatforms</key>
                  <array>
                    <string/>
                    <string>iPhoneOS</string>
                  </array>
                </dict>
                </plist>
                """;
        assertTrue(McpXtoolIosBridge.evaluateInfoPlistBytes(xmlEdges.getBytes(StandardCharsets.UTF_8)).valid());
        String xmlUnclosed = """
                <plist>
                <dict>
                  <key>DTPlatformName</key>
                  <string>iphoneos</string>
                  <key>CFBundleSupportedPlatforms</key>
                  <array>
                    <string>unclosed
                """;
        assertTrue(McpXtoolIosBridge.evaluateInfoPlistBytes(xmlUnclosed.getBytes(StandardCharsets.UTF_8)).valid());
        String xmlUnclosedCdata = """
                <plist>
                <dict>
                  <key>DTPlatformName</key>
                  <string><![CDATA[unclosed
                """;
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(xmlUnclosedCdata.getBytes(StandardCharsets.UTF_8)).valid());
        String xmlUnclosedComment = """
                <plist>
                <dict>
                  <key>DTPlatformName</key>
                  <string>iphoneos<!--unclosed
                """;
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(xmlUnclosedComment.getBytes(StandardCharsets.UTF_8)).valid());
        String xmlUnclosedDoctype = """
                <!DOCTYPE plist [
                <plist>
                <dict>
                  <key>DTPlatformName</key>
                  <string>iphoneos</string>
                </dict>
                </plist>
                """;
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(xmlUnclosedDoctype.getBytes(StandardCharsets.UTF_8)).valid());

        // Binary plist malformed/edge branches: UTF-16BE string, non-dict root, OOB offset/ref/len, non-array/non-string
        assertTrue(McpXtoolIosBridge.evaluateInfoPlistBytes(buildUtf16BinaryPlist("iphoneos")).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(buildCustomBplist(new byte[]{0x50}, 1, 0)).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(buildCustomBplist(new byte[]{(byte) 0xD1, 0, 99}, 1, 0)).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(buildCustomBplist(new byte[]{(byte) 0xD5, 0}, 1, 0)).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(buildCustomBplist(new byte[]{(byte) 0xDF}, 1, 0)).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(buildCustomBplist(new byte[]{(byte) 0xDF, 0x20}, 1, 0)).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(buildCustomBplist(new byte[]{(byte) 0xDF, 0x13, 0}, 1, 0)).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(buildCustomBplist(new byte[]{0x50}, 0, 0)).valid());
        assertFalse(McpXtoolIosBridge.evaluateInfoPlistBytes(buildCustomBplistWithNonStringAndBadArray()).valid());
    }

    @Test
    void mediaCaptureFullBranchCoverage() throws Exception {
        McpMobileMediaCaptureHelper.BinaryProcessResult emptyBin =
                new McpMobileMediaCaptureHelper.BinaryProcessResult(0, null, null, false);
        assertEquals(0, emptyBin.stdout().length);
        assertEquals("", emptyBin.stderr());

        assertEquals(List.of("xcrun", "simctl", "io", "SIM", "screenshot", "screenshot.png"),
                McpMobileLifecycleHelper.screenshotCommand("iOS", "SIM", null));
        assertTrue(McpMobileLifecycleHelper.screenshotCommand(null, null, null).contains("screencap"));

        // Android screenshot failures: timedOut, blank stderr non-PNG
        McpProcessRunner noopRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                return new ProcessResult(1, "", "", true);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                throw new UnsupportedOperationException();
            }
        };
        McpMobileLifecycleHelper timedOutBin = new McpMobileLifecycleHelper(
                noopRunner, temp, Map.of("PATH", ""), temp, "Linux",
                (cmd, wd, env, timeout) -> new McpMobileMediaCaptureHelper.BinaryProcessResult(0, pngBytesUnchecked(), "", true));
        assertEquals(false, timedOutBin.captureScreenshot("Android", "", temp.resolve("to.png")).get("successful"));

        McpMobileLifecycleHelper nonPngBlankErr = new McpMobileLifecycleHelper(
                noopRunner, temp, Map.of("PATH", ""), temp, "Linux",
                (cmd, wd, env, timeout) -> new McpMobileMediaCaptureHelper.BinaryProcessResult(0, new byte[]{1, 2}, "", false));
        assertEquals(false, nonPngBlankErr.captureScreenshot("Android", "", temp.resolve("np.png")).get("successful"));
        assertEquals(false, nonPngBlankErr.captureAnimatedGif("Android", "", temp.resolve("np.gif"), 1, 100).get("successful"));

        // Corrupt PNG (valid 8-byte header + invalid payload) causes ImageIO.read == null in captureAnimatedGif
        byte[] fakeHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
        McpMobileLifecycleHelper corruptPngHelper = new McpMobileLifecycleHelper(
                noopRunner, temp, Map.of("PATH", ""), temp, "Linux",
                (cmd, wd, env, timeout) -> new McpMobileMediaCaptureHelper.BinaryProcessResult(0, fakeHeader, "", false));
        assertEquals(false, corruptPngHelper.captureAnimatedGif("Android", "", temp.resolve("corrupt.gif"), 1, 100).get("successful"));

        // iOS screenshot failure cases: non-zero exit, missing file, short <8 byte file
        assertEquals(false, timedOutBin.captureScreenshot("iOS", "booted", temp.resolve("ios-fail.png")).get("successful"));
        McpProcessRunner shortFileRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                try {
                    Files.write(Path.of(c.get(c.size() - 1)), new byte[]{1, 2});
                } catch (IOException ex) {
                    throw new RuntimeException(ex);
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                throw new UnsupportedOperationException();
            }
        };
        McpMobileLifecycleHelper shortIos = new McpMobileLifecycleHelper(
                shortFileRunner, temp, Map.of("PATH", ""), temp, "Mac OS X",
                (cmd, wd, env, timeout) -> emptyBin);
        assertEquals(false, shortIos.captureScreenshot("iOS", "booted", temp.resolve("short.png")).get("successful"));

        // Android recordVideo failure / default duration / timeout
        assertEquals(false, timedOutBin.recordVideo("Android", "", "/sdcard/v.mp4", 0).get("successful"));

        // iOS recordVideo early exit (0), SIGINT exit (130), kill-throws fallback, interrupted waitFor
        Process earlyProc = org.mockito.Mockito.mock(Process.class);
        org.mockito.Mockito.when(earlyProc.getOutputStream()).thenReturn(new ByteArrayOutputStream());
        org.mockito.Mockito.when(earlyProc.getInputStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        org.mockito.Mockito.when(earlyProc.getErrorStream()).thenReturn(new java.io.ByteArrayInputStream(new byte[0]));
        org.mockito.Mockito.when(earlyProc.waitFor(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(true);
        org.mockito.Mockito.when(earlyProc.exitValue()).thenReturn(0);
        McpProcessRunner earlyRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                throw new IllegalStateException("kill failed");
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                return earlyProc;
            }
        };
        McpMobileLifecycleHelper earlyIos = new McpMobileLifecycleHelper(
                earlyRunner, temp, Map.of("PATH", ""), temp, "Mac OS X", (c, w, e, t) -> emptyBin);
        assertEquals(true, earlyIos.recordVideo("iOS", "booted", temp.resolve("early.mp4").toString(), 1).get("successful"));

        Process sigint130Proc = org.mockito.Mockito.mock(Process.class);
        org.mockito.Mockito.when(sigint130Proc.getInputStream()).thenReturn(null);
        org.mockito.Mockito.when(sigint130Proc.getErrorStream()).thenReturn(null);
        org.mockito.Mockito.when(sigint130Proc.pid()).thenReturn(999L);
        org.mockito.Mockito.when(sigint130Proc.waitFor(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(false, true);
        org.mockito.Mockito.when(sigint130Proc.exitValue()).thenReturn(130);
        McpProcessRunner fallbackDestroyRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                throw new IllegalStateException("kill unavailable");
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                return sigint130Proc;
            }
        };
        McpMobileLifecycleHelper sigint130Helper = new McpMobileLifecycleHelper(
                fallbackDestroyRunner, temp, Map.of("PATH", ""), temp, "Mac OS X", (c, w, e, t) -> emptyBin);
        assertEquals(true, sigint130Helper.recordVideo("iOS", "booted", temp.resolve("s130.mp4").toString(), 1).get("successful"));

        // drainBounded truncation & null stream + writeAnimatedGif null guards + InterruptedException
        McpMobileMediaCaptureHelper.DrainOutcome nullDrain = McpMobileMediaCaptureHelper.drainBounded(null, 16);
        assertFalse(nullDrain.truncated());
        assertEquals(0, nullDrain.bytes().length);
        McpMobileMediaCaptureHelper.DrainOutcome truncDrain = McpMobileMediaCaptureHelper.drainBounded(
                new java.io.ByteArrayInputStream(new byte[64]), 10);
        assertTrue(truncDrain.truncated());
        assertEquals(10, truncDrain.bytes().length);

        assertThrows(IllegalArgumentException.class,
                () -> McpMobileMediaCaptureHelper.writeAnimatedGif(null, 100, temp.resolve("n.gif")));
        assertThrows(IllegalArgumentException.class,
                () -> McpMobileMediaCaptureHelper.writeAnimatedGif(List.of(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)), 100, null));

        Process intProc = org.mockito.Mockito.mock(Process.class);
        org.mockito.Mockito.when(intProc.getInputStream()).thenReturn(null);
        org.mockito.Mockito.when(intProc.getErrorStream()).thenReturn(null);
        org.mockito.Mockito.when(intProc.waitFor(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new InterruptedException("stop"));
        McpProcessRunner intRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> c, Path wd, Map<String, String> env, Duration t) {
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> c, Path wd, Map<String, String> env) {
                return intProc;
            }
        };
        assertTrue(McpMobileMediaCaptureHelper.runBinaryViaProcessRunner(
                intRunner, List.of("adb"), temp, Map.of(), Duration.ofSeconds(1)).timedOut());
        assertTrue(Thread.interrupted());
    }

    private static byte[] pngBytesUnchecked() {
        try {
            return pngBytes(Color.WHITE);
        } catch (IOException ex) {
            throw new RuntimeException(ex);
        }
    }

    private static byte[] buildUtf16BinaryPlist(String dtPlatformName) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("bplist00".getBytes(StandardCharsets.US_ASCII));
        List<Integer> offsets = new ArrayList<>();
        offsets.add(out.size());
        out.write(0xD1);
        out.write(1);
        out.write(2);
        offsets.add(out.size());
        writeBplistAscii(out, "DTPlatformName");
        offsets.add(out.size());
        byte[] utf16 = dtPlatformName.getBytes(StandardCharsets.UTF_16BE);
        out.write(0x60 | dtPlatformName.length());
        out.write(utf16);
        int tableOffset = out.size();
        for (int off : offsets) {
            out.write(off);
        }
        out.write(new byte[6]);
        out.write(1);
        out.write(1);
        writeBeLong(out, offsets.size());
        writeBeLong(out, 0L);
        writeBeLong(out, tableOffset);
        return out.toByteArray();
    }

    private static byte[] buildCustomBplist(byte[] rootObjBytes, long numObjects, long topObject) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("bplist00".getBytes(StandardCharsets.US_ASCII));
        int rootOffset = out.size();
        out.write(rootObjBytes);
        int tableOffset = out.size();
        out.write(rootOffset);
        out.write(new byte[6]);
        out.write(1);
        out.write(1);
        writeBeLong(out, numObjects);
        writeBeLong(out, topObject);
        writeBeLong(out, tableOffset);
        return out.toByteArray();
    }

    private static byte[] buildCustomBplistWithNonStringAndBadArray() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("bplist00".getBytes(StandardCharsets.US_ASCII));
        List<Integer> offsets = new ArrayList<>();
        offsets.add(out.size());
        out.write(0xD2);
        out.write(1);
        out.write(3);
        out.write(2);
        out.write(4);
        offsets.add(out.size());
        writeBplistAscii(out, "DTPlatformName");
        offsets.add(out.size());
        out.write(0x10);
        out.write(42);
        offsets.add(out.size());
        writeBplistAscii(out, "CFBundleSupportedPlatforms");
        offsets.add(out.size());
        out.write(0x50); // string instead of array
        int tableOffset = out.size();
        for (int off : offsets) {
            out.write(off);
        }
        out.write(new byte[6]);
        out.write(1);
        out.write(1);
        writeBeLong(out, offsets.size());
        writeBeLong(out, 0L);
        writeBeLong(out, tableOffset);
        return out.toByteArray();
    }

    private static byte[] xmlPlist(@Nullable String dtPlatformName, List<String> supportedPlatforms) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n");
        sb.append("<plist version=\"1.0\">\n<dict>\n");
        if (dtPlatformName != null) {
            sb.append("  <key>DTPlatformName</key>\n  <string>").append(dtPlatformName).append("</string>\n");
        }
        if (supportedPlatforms != null && !supportedPlatforms.isEmpty()) {
            sb.append("  <key>CFBundleSupportedPlatforms</key>\n  <array>\n");
            for (String p : supportedPlatforms) {
                sb.append("    <string>").append(p).append("</string>\n");
            }
            sb.append("  </array>\n");
        }
        sb.append("</dict>\n</plist>\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Path writeSyntheticIpa(Path ipaPath, String entryName, byte[] content) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(ipaPath))) {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(content);
            zos.closeEntry();
        }
        return ipaPath;
    }

    /** Builds a valid minimal Apple bplist00 with root dict containing DTPlatformName and CFBundleSupportedPlatforms. */
    private static byte[] buildBinaryPlist(String dtPlatformName, List<String> supportedPlatforms) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("bplist00".getBytes(StandardCharsets.US_ASCII));
        List<Integer> offsets = new ArrayList<>();

        // Object 0: root dict with 2 entries: key1->val2, key3->arr4
        offsets.add(out.size());
        out.write(0xD2);
        out.write(1);
        out.write(3);
        out.write(2);
        out.write(4);

        // Object 1: "DTPlatformName" (14 chars, < 15)
        offsets.add(out.size());
        writeBplistAscii(out, "DTPlatformName");

        // Object 2: dtPlatformName (may be >= 15 chars, exercises extended length!)
        offsets.add(out.size());
        writeBplistAscii(out, dtPlatformName);

        // Object 3: "CFBundleSupportedPlatforms" (26 chars, exercises extended length!)
        offsets.add(out.size());
        writeBplistAscii(out, "CFBundleSupportedPlatforms");

        // Object 4: array of supportedPlatforms (refs 5 .. 5+n-1)
        offsets.add(out.size());
        out.write(0xA0 | supportedPlatforms.size());
        for (int i = 0; i < supportedPlatforms.size(); i++) {
            out.write(5 + i);
        }

        // Objects 5..: platform strings
        for (String p : supportedPlatforms) {
            offsets.add(out.size());
            writeBplistAscii(out, p);
        }

        int offsetTableOffset = out.size();
        for (int off : offsets) {
            out.write((off >> 8) & 0xFF);
            out.write(off & 0xFF);
        }

        // 32-byte trailer: 6 unused + offsetIntSize(2) + objectRefSize(1) + numObjects(8) + topObject(8) + offsetTableOffset(8)
        out.write(new byte[6]);
        out.write(2);
        out.write(1);
        writeBeLong(out, offsets.size());
        writeBeLong(out, 0L);
        writeBeLong(out, offsetTableOffset);
        return out.toByteArray();
    }

    private static void writeBplistAscii(ByteArrayOutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        if (bytes.length < 15) {
            out.write(0x50 | bytes.length);
        } else {
            out.write(0x5F);
            out.write(0x10);
            out.write(bytes.length & 0xFF);
        }
        out.write(bytes);
    }

    private static void writeBeLong(ByteArrayOutputStream out, long value) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((value >>> shift) & 0xFF));
        }
    }

    private static void writeBeLongAt(byte[] data, int offset, long value) {
        for (int i = 0; i < 8; i++) {
            data[offset + i] = (byte) ((value >>> (56 - i * 8)) & 0xFF);
        }
    }

    private static byte[] buildBinaryPlistWithNegativeExtLen() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("bplist00".getBytes(StandardCharsets.US_ASCII));
        int rootOffset = out.size();
        // Root dict with extended length marker 0xDF, 8-byte int 0x13, value with MSB set
        out.write(0xDF);
        out.write(0x13);
        writeBeLong(out, 0xFFFF_FFFF_0000_0001L);
        out.write(0);
        out.write(0);
        int tableOffset = out.size();
        out.write(rootOffset);
        out.write(new byte[6]);
        out.write(1);
        out.write(1);
        writeBeLong(out, 1L);
        writeBeLong(out, 0L);
        writeBeLong(out, tableOffset);
        return out.toByteArray();
    }

    private static byte[] pngBytes(Color color) throws IOException {
        BufferedImage img = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, 4, 4);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static int countGifFrames(Path gifPath) throws IOException {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
        assertTrue(readers.hasNext());
        ImageReader reader = readers.next();
        try (ImageInputStream iis = ImageIO.createImageInputStream(gifPath.toFile())) {
            reader.setInput(iis, false);
            return reader.getNumImages(true);
        } finally {
            reader.dispose();
        }
    }
}
