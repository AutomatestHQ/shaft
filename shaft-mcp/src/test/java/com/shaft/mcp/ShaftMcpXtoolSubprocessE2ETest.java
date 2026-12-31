package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real subprocess end-to-end tests exercising {@link McpXtoolIosBridge},
 * {@link McpMobileToolchainService}, {@link McpMobileLifecycleHelper}, and
 * {@link McpProcessRunner#system()} against executable synthetic {@code xtool} shims (#8829).
 */
class ShaftMcpXtoolSubprocessE2ETest {
    private static final boolean WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT)
            .contains("win");

    @Test
    void detectsSyntheticXtoolShimListsDevicesRedactsAuthAndEnforcesIpaPrecheck(@TempDir Path tempDir)
            throws IOException {
        // assert-justified: synthetic RFC-2606 email verifies strict boolean-only auth redaction
        String secretEmail = "apple-dev" + "@example.test";
        Path binDir = Files.createDirectories(tempDir.resolve("bin"));
        Path homeDir = Files.createDirectories(tempDir.resolve("home"));
        Path invLog = tempDir.resolve("xtool-invocations.log");
        createSyntheticXtoolShim(binDir, invLog, secretEmail);

        String osName = System.getProperty("os.name", "Linux");
        Map<String, String> env = envWithPath(binDir.toString());

        McpXtoolIosBridge.XtoolToolchainProbe probe = McpXtoolIosBridge.probeToolchain(
                McpProcessRunner.system(), osName, env, homeDir);
        assertTrue(probe.xtoolAvailable(), "Synthetic xtool shim must be discovered on PATH");
        assertTrue(probe.xtoolVersion().contains("1.27.0"), "Actual version: " + probe.xtoolVersion());
        assertTrue(probe.xtoolAuthenticated(), "Synthetic 'Logged in.' prefix must authenticate");
        assertFalse(probe.xtoolVersion().contains(secretEmail), "Auth PII must never leak into version");
        assertFalse(probe.xtoolPath().contains(secretEmail), "Auth PII must never leak into path");

        McpMobileToolchainService toolchain = new McpMobileToolchainService(
                McpProcessRunner.system(), env, tempDir.resolve("tools"), osName, "amd64", homeDir);
        McpMobileToolchainStatus status = toolchain.status("iOS");
        assertTrue(status.xtoolAvailable());
        assertTrue(status.xtoolAuthenticated());
        assertFalse(status.toString().contains(secretEmail), "Status must never expose Apple ID email");
        assertFalse(status.toString().contains("TEAMSECRET99"), "Status must never expose Apple Team ID");

        McpMobileLifecycleHelper helper = new McpMobileLifecycleHelper(
                McpProcessRunner.system(), tempDir, env, homeDir, osName);
        Map<String, Object> listed = helper.listEmulators();
        @SuppressWarnings("unchecked")
        List<Map<String, String>> connectedIos = (List<Map<String, String>>) listed.get("connectedIosDevices");
        assertNotNull(connectedIos);
        assertEquals(2, connectedIos.size());
        assertEquals("iPhone 16 Pro", connectedIos.get(0).get("name"));
        assertEquals("USB", connectedIos.get(0).get("connectionType"));
        assertEquals("00008140-0011223344556677", connectedIos.get(0).get("udid"));
        assertEquals("Network", connectedIos.get(1).get("connectionType"));

        Path validIpa = tempDir.resolve("valid-device.ipa");
        writeXmlPlistIpa(validIpa, "iphoneos", List.of("iPhoneOS"));
        Map<String, Object> installRes = helper.installApp("iOS", "00008140-0011223344556677", validIpa.toString());
        assertEquals(Boolean.TRUE, installRes.get("successful"), "Install response: " + installRes);
        assertEquals("xtool", installRes.get("bridge"));
        String logged = Files.readString(invLog, StandardCharsets.UTF_8);
        assertTrue(logged.contains("install --udid 00008140-0011223344556677"), logged);

        long logSizeBeforeSim = Files.size(invLog);
        Path simIpa = tempDir.resolve("simulator-only.ipa");
        writeXmlPlistIpa(simIpa, "iphonesimulator", List.of("iPhoneSimulator"));
        Map<String, Object> simRes = helper.installApp("iOS", "00008140-0011223344556677", simIpa.toString());
        assertEquals(Boolean.FALSE, simRes.get("successful"));
        assertTrue(String.valueOf(simRes.get("stderr")).toLowerCase(Locale.ROOT).contains("simulator"),
                "Simulator IPA must fail closed with clear diagnostic: " + simRes);
        assertEquals(logSizeBeforeSim, Files.size(invLog), "Simulator IPA must fail closed before invoking xtool");

        Map<String, Object> uninstallRes = McpXtoolIosBridge.isMacOs(osName)
                ? helper.uninstallPhysicalIosApp("00008140-0011223344556677", "org.automatest.demo")
                : helper.uninstallApp("iOS", "00008140-0011223344556677", "org.automatest.demo");
        assertEquals(Boolean.TRUE, uninstallRes.get("successful"), "Uninstall response: " + uninstallRes);
        assertEquals("xtool", uninstallRes.get("bridge"));
        assertTrue(Files.readString(invLog, StandardCharsets.UTF_8)
                .contains("uninstall --udid 00008140-0011223344556677 org.automatest.demo"));
    }

    @Test
    void reportsGracefulMissingBinaryDiagnosticsWhenXtoolIsAbsent(@TempDir Path tempDir) throws IOException {
        Path emptyPathDir = Files.createDirectories(tempDir.resolve("empty-bin"));
        Path emptyHome = Files.createDirectories(tempDir.resolve("empty-home"));
        Map<String, String> isolatedEnv = envWithPath(emptyPathDir.toString());

        McpXtoolIosBridge.XtoolToolchainProbe probe = McpXtoolIosBridge.probeToolchain(
                McpProcessRunner.system(), "Windows 11", isolatedEnv, emptyHome);
        assertFalse(probe.xtoolAvailable());
        assertFalse(probe.xtoolAuthenticated());
        assertEquals("", probe.xtoolPath());
        assertEquals("", probe.xtoolVersion());

        Path validIpa = tempDir.resolve("device-app.ipa");
        writeXmlPlistIpa(validIpa, "iphoneos", List.of("iPhoneOS"));
        McpMobileLifecycleHelper helper = new McpMobileLifecycleHelper(
                McpProcessRunner.system(), tempDir, isolatedEnv, emptyHome, "Windows 11");
        Map<String, Object> result = helper.installApp("iOS", "00008140-0011223344556677", validIpa.toString());
        assertEquals(Boolean.FALSE, result.get("successful"));
        assertEquals("xtool", result.get("bridge"));
        String stderr = String.valueOf(result.get("stderr"));
        assertTrue(stderr.toLowerCase(Locale.ROOT).contains("xtool"), "Missing-binary diagnostic: " + stderr);
        assertThrows(IllegalArgumentException.class, () -> McpXtoolIosBridge.rejectCmdMetacharacters("app.ipa&calc"));
        assertThrows(IllegalArgumentException.class, () -> McpXtoolIosBridge.rejectCmdMetacharacters("a|b"));
    }

    @Test
    void enforcesBoundedTimeoutAndReapsChildProcessesWithoutLeaks(@TempDir Path tempDir) throws IOException {
        Path binDir = Files.createDirectories(tempDir.resolve("hang-bin"));
        Path pidFile = tempDir.resolve("child.pid");
        Path hangingShim = createHangingShim(binDir, pidFile);

        long startNanos = System.nanoTime();
        McpProcessRunner.ProcessResult result = McpProcessRunner.system().run(
                WINDOWS ? List.of("cmd.exe", "/c", hangingShim.toString()) : List.of(hangingShim.toString()),
                tempDir,
                Map.of(),
                Duration.ofMillis(400));
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

        assertTrue(result.timedOut(), "Hanging subprocess must report timedOut=true");
        assertTrue(elapsedMs < 10_000, "Timeout must remain bounded, took " + elapsedMs + "ms");

        if (!WINDOWS && Files.isRegularFile(pidFile)) {
            for (String line : Files.readAllLines(pidFile, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    long pid = Long.parseLong(trimmed);
                    assertFalse(
                            ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false),
                            "Leaked descendant process remained alive: pid=" + pid);
                }
            }
        }
    }

    private static Map<String, String> envWithPath(String pathValue) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PATH", pathValue);
        if (WINDOWS) {
            String comSpec = System.getenv("ComSpec");
            if (comSpec != null && !comSpec.isBlank()) {
                env.put("ComSpec", comSpec);
            }
            String systemRoot = System.getenv("SystemRoot");
            if (systemRoot != null && !systemRoot.isBlank()) {
                env.put("SystemRoot", systemRoot);
            }
        }
        return env;
    }

    private static void createSyntheticXtoolShim(Path binDir, Path invLog, String secretEmail) throws IOException {
        if (WINDOWS) {
            Path shim = binDir.resolve("xtool.cmd");
            String script = "@echo off\r\n"
                    + "echo %*>> \"" + invLog.toAbsolutePath() + "\"\r\n"
                    + "if \"%1\"==\"--version\" (\r\n"
                    + "  echo xtool 1.27.0\r\n"
                    + "  exit /b 0\r\n"
                    + ")\r\n"
                    + "if \"%1\"==\"auth\" (\r\n"
                    + "  echo Logged in. Apple ID: " + secretEmail + " Team: TEAMSECRET99\r\n"
                    + "  exit /b 0\r\n"
                    + ")\r\n"
                    + "if \"%1\"==\"devices\" (\r\n"
                    + "  echo iPhone 16 Pro [USB]: 00008140-0011223344556677\r\n"
                    + "  echo iPad Air [Network]: 00008120-AABBCCDDEEFF0011\r\n"
                    + "  exit /b 0\r\n"
                    + ")\r\n"
                    + "echo OK %*\r\n"
                    + "exit /b 0\r\n";
            Files.writeString(shim, script, StandardCharsets.UTF_8);
            return;
        }
        Path shim = binDir.resolve("xtool");
        String script = "#!/bin/sh\n"
                + "printf '%s\\n' \"$*\" >> \"" + invLog.toAbsolutePath() + "\"\n"
                + "case \"$1\" in\n"
                + "  --version) printf 'xtool 1.27.0\\n' ;;\n"
                + "  auth) printf 'Logged in. Apple ID: " + secretEmail + " Team: TEAMSECRET99\\n' ;;\n"
                + "  devices)\n"
                + "    printf 'iPhone 16 Pro [USB]: 00008140-0011223344556677\\n'\n"
                + "    printf 'iPad Air [Network]: 00008120-AABBCCDDEEFF0011\\n'\n"
                + "    ;;\n"
                + "  *) printf 'OK %s\\n' \"$*\" ;;\n"
                + "esac\n";
        Files.writeString(shim, script, StandardCharsets.UTF_8);
        assertTrue(shim.toFile().setExecutable(true, false));
    }

    private static Path createHangingShim(Path binDir, Path pidFile) throws IOException {
        if (WINDOWS) {
            Path shim = binDir.resolve("hang.cmd");
            Files.writeString(shim, "@echo off\r\nping -n 30 127.0.0.1 >nul\r\n", StandardCharsets.UTF_8);
            return shim;
        }
        Path shim = binDir.resolve("hang.sh");
        String script = "#!/bin/sh\n"
                + "echo $$ > \"" + pidFile.toAbsolutePath() + "\"\n"
                + "sleep 30 &\n"
                + "echo $! >> \"" + pidFile.toAbsolutePath() + "\"\n"
                + "wait\n";
        Files.writeString(shim, script, StandardCharsets.UTF_8);
        assertTrue(shim.toFile().setExecutable(true, false));
        return shim;
    }

    private static void writeXmlPlistIpa(Path ipaPath, String platformName, List<String> supportedPlatforms)
            throws IOException {
        StringBuilder supported = new StringBuilder();
        for (String p : supportedPlatforms) {
            supported.append("<string>").append(p).append("</string>");
        }
        String plist = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<plist version=\"1.0\"><dict>\n"
                + "<key>DTPlatformName</key><string>" + platformName + "</string>\n"
                + "<key>CFBundleSupportedPlatforms</key><array>" + supported + "</array>\n"
                + "</dict></plist>\n";
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("Payload/Demo.app/Info.plist"));
            zip.write(plist.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        Files.write(ipaPath, buffer.toByteArray());
    }
}
