package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FiveOsMobileInitOptionsTest {

    private static McpProcessRunner commandStub(Map<String, McpProcessRunner.ProcessResult> responses) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory, Map<String, String> environment, Duration timeout) {
                String key = command.isEmpty() ? "" : command.getFirst();
                return responses.getOrDefault(key, new ProcessResult(127, "", "not found", false));
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new IllegalStateException("spawn unused");
            }
        };
    }

    @Test
    void backwardCompatible17ArgConstructorDefaultsSevenNewFieldsToNull() {
        McpMobileInitOptions legacy = new McpMobileInitOptions(
                "https://example.test", "CHROME", "Pixel 8", 412, 915, 2.6, "ua", true,
                "Android", "http://127.0.0.1:4723", "UiAutomator2", "15", "emulator-5554",
                "/app.apk", "com.example", ".Main", null);

        assertNull(legacy.attachMode());
        assertNull(legacy.webDriverAgentUrl());
        assertNull(legacy.usePreinstalledWDA());
        assertNull(legacy.systemPort());
        assertNull(legacy.wdaLocalPort());
        assertNull(legacy.chromedriverPort());
        assertNull(legacy.displayId());
        assertNull(McpMobileInitOptions.EMPTY.attachMode());
        assertNull(McpMobileInitOptions.EMPTY.displayId());
    }

    @Test
    void canonical24ArgConstructorAndEngineServicePreserveAllSevenNewFields() {
        McpMobileInitOptions full = new McpMobileInitOptions(
                null, null, "iPhone 16", null, null, null, null, null,
                "iOS", "http://127.0.0.1:4723", "XCUITest", "18", "SIM-1",
                null, null, null, "com.example.ios",
                "LIVE", "http://127.0.0.1:8100", Boolean.TRUE, 8201, 8102, 9515, 2);

        assertEquals("LIVE", full.attachMode());
        assertEquals("http://127.0.0.1:8100", full.webDriverAgentUrl());
        assertEquals(true, full.usePreinstalledWDA());
        assertEquals(8201, full.systemPort());
        assertEquals(8102, full.wdaLocalPort());
        assertEquals(9515, full.chromedriverPort());
        assertEquals(2, full.displayId());
    }

    @Test
    void auditFiveOsDriversCoversAllSixDriversAndLinuxWaylandPrerequisites() {
        String installedJson = """
                {
                  "uiautomator2": {"installed": true},
                  "linux": {"installed": true},
                  "espresso": {"installed": false}
                }
                """;
        McpProcessRunner linuxRunner = commandStub(Map.of(
                "appium", new McpProcessRunner.ProcessResult(0, installedJson, "", false),
                "gsettings", new McpProcessRunner.ProcessResult(0, "true\n", "", false),
                "which", new McpProcessRunner.ProcessResult(0, "/usr/bin/ydotool\n", "", false)));

        McpMobileToolchainService.FiveOsDriverAudit audit = McpMobileToolchainService.auditFiveOsDrivers(
                linuxRunner, "Linux", Map.of("XDG_SESSION_TYPE", "wayland"));

        assertEquals("Linux", audit.osName());
        assertEquals(List.of("wincore", "mac2", "linux", "uiautomator2", "espresso", "xcuitest"),
                McpMobileToolchainService.FIVE_OS_DRIVERS);
        assertTrue(Boolean.TRUE.equals(audit.driversInstalled().get("uiautomator2")));
        assertTrue(Boolean.TRUE.equals(audit.driversInstalled().get("linux")));
        assertFalse(Boolean.TRUE.equals(audit.driversInstalled().get("espresso")));
        assertFalse(Boolean.TRUE.equals(audit.driversInstalled().get("wincore")));
        assertFalse(Boolean.TRUE.equals(audit.driversInstalled().get("mac2")));
        assertFalse(Boolean.TRUE.equals(audit.driversInstalled().get("xcuitest")));
        assertEquals(List.of("wincore", "mac2", "espresso", "xcuitest"), audit.missingDrivers());

        assertTrue(audit.diagnostics().stream().anyMatch(
                d -> "linux-toolkit-accessibility".equals(d.dependencyId()) && d.available()));
        assertTrue(audit.diagnostics().stream().anyMatch(
                d -> "linux-wayland-portal-ydotool".equals(d.dependencyId()) && d.available()));
    }

    @Test
    void auditFiveOsDriversReportsWindowsMacOsAndLinuxX11Diagnostics(@TempDir Path tempDir) {
        McpProcessRunner winRunner = commandStub(Map.of(
                "cmd", new McpProcessRunner.ProcessResult(0, "{}", "", false),
                "reg", new McpProcessRunner.ProcessResult(1, "", "missing", false)));
        var winAudit = McpMobileToolchainService.auditFiveOsDrivers(winRunner, "Windows 11", Map.of());
        assertTrue(winAudit.diagnostics().stream().anyMatch(
                d -> "windows-developer-mode-uipi".equals(d.dependencyId()) && !d.available()));

        McpProcessRunner macRunner = commandStub(Map.of(
                "appium", new McpProcessRunner.ProcessResult(0, "{\"mac2\":{\"installed\":true},\"xcuitest\":{\"installed\":true}}", "", false)));
        var macAudit = McpMobileToolchainService.auditFiveOsDrivers(macRunner, "Mac OS X", Map.of());
        assertTrue(Boolean.TRUE.equals(macAudit.driversInstalled().get("mac2")));
        assertTrue(Boolean.TRUE.equals(macAudit.driversInstalled().get("xcuitest")));
        assertTrue(macAudit.diagnostics().stream().anyMatch(
                d -> "macos-tcc-accessibility-screen-recording".equals(d.dependencyId())));

        McpMobileToolchainService svc = new McpMobileToolchainService(
                commandStub(Map.of(
                        "appium", new McpProcessRunner.ProcessResult(0, "not-json", "", false),
                        "gsettings", new McpProcessRunner.ProcessResult(0, "false\n", "", false))),
                Map.of("XDG_SESSION_TYPE", "x11"),
                tempDir,
                "Linux",
                "amd64");
        var x11Audit = svc.auditFiveOsDrivers();
        assertEquals(6, x11Audit.missingDrivers().size());
        assertTrue(x11Audit.diagnostics().stream().anyMatch(
                d -> "linux-toolkit-accessibility".equals(d.dependencyId()) && !d.available()));
        assertTrue(x11Audit.diagnostics().stream().anyMatch(
                d -> "linux-wayland-portal-ydotool".equals(d.dependencyId()) && "x11".equals(d.detectedVersion())));
    }
}
