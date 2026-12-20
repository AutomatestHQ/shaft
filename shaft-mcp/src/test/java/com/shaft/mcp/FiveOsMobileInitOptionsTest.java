package com.shaft.mcp;

import com.shaft.driver.MobileLiveAttachFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
        List<List<String>> winCommands = new ArrayList<>();
        McpProcessRunner winRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory, Map<String, String> environment, Duration timeout) {
                winCommands.add(command);
                if (!command.isEmpty() && "cmd".equals(command.getFirst())) {
                    return new ProcessResult(0, "{\"wincore\":{\"installed\":true},\"uiautomator2\":{\"installed\":true}}", "", false);
                }
                if (!command.isEmpty() && "reg".equals(command.getFirst())) {
                    return new ProcessResult(0,
                            "HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\AppModelUnlock\n"
                                    + "    AllowDevelopmentWithoutDevLicense    REG_DWORD    0x0\n",
                            "", false);
                }
                return new ProcessResult(127, "", "not found", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new IllegalStateException("spawn unused");
            }
        };
        var winAudit = McpMobileToolchainService.auditFiveOsDrivers(winRunner, "Windows 11", Map.of());
        assertEquals(List.of("cmd", "/c", "appium.cmd", "driver", "list", "--installed", "--json"), winCommands.getFirst());
        assertTrue(Boolean.TRUE.equals(winAudit.driversInstalled().get("wincore")));
        assertTrue(Boolean.TRUE.equals(winAudit.driversInstalled().get("uiautomator2")));
        assertTrue(winAudit.diagnostics().stream().anyMatch(
                d -> "windows-developer-mode-uipi".equals(d.dependencyId()) && !d.available()));

        McpProcessRunner winEnabledRunner = commandStub(Map.of(
                "cmd", new McpProcessRunner.ProcessResult(0, "{\"wincore\":{\"installed\":true}}", "", false),
                "reg", new McpProcessRunner.ProcessResult(0,
                        "    AllowDevelopmentWithoutDevLicense    REG_DWORD    0x1\n", "", false)));
        var winEnabledAudit = McpMobileToolchainService.auditFiveOsDrivers(winEnabledRunner, "Windows 11", Map.of());
        assertTrue(winEnabledAudit.diagnostics().stream().anyMatch(
                d -> "windows-developer-mode-uipi".equals(d.dependencyId()) && d.available()));

        assertFalse(FiveOsDriverAuditor.parseRegDwordEnabled("REG_DWORD 0x0"));
        assertFalse(FiveOsDriverAuditor.parseRegDwordEnabled("AllowDevelopmentWithoutDevLicense REG_DWORD 0"));
        assertFalse(FiveOsDriverAuditor.parseRegDwordEnabled("AllowDevelopmentWithoutDevLicense REG_DWORD 0x00000000"));
        assertTrue(FiveOsDriverAuditor.parseRegDwordEnabled("AllowDevelopmentWithoutDevLicense REG_DWORD 0x00000001"));
        assertTrue(FiveOsDriverAuditor.parseRegDwordEnabled("AllowDevelopmentWithoutDevLicense REG_DWORD 1"));

        McpProcessRunner macRunner = commandStub(Map.of(
                "appium", new McpProcessRunner.ProcessResult(0, "{\"mac2\":{\"installed\":true},\"xcuitest\":{\"installed\":true}}", "", false)));
        var macAudit = McpMobileToolchainService.auditFiveOsDrivers(macRunner, "Mac OS X", Map.of());
        assertTrue(Boolean.TRUE.equals(macAudit.driversInstalled().get("mac2")));
        assertTrue(Boolean.TRUE.equals(macAudit.driversInstalled().get("xcuitest")));
        assertTrue(macAudit.diagnostics().stream().anyMatch(
                d -> "macos-tcc-accessibility-screen-recording".equals(d.dependencyId())));

        // "darwin" contains "win" — must still audit as macOS, never Windows.
        var darwinAudit = McpMobileToolchainService.auditFiveOsDrivers(macRunner, "Darwin", Map.of());
        assertTrue(Boolean.TRUE.equals(darwinAudit.driversInstalled().get("mac2")));
        assertTrue(darwinAudit.diagnostics().stream().anyMatch(
                d -> "macos-tcc-accessibility-screen-recording".equals(d.dependencyId())));
        assertFalse(darwinAudit.diagnostics().stream().anyMatch(
                d -> "windows-developer-mode-uipi".equals(d.dependencyId())));
        assertTrue(DesktopOsInputBridge.isMac("darwin"));
        assertFalse(DesktopOsInputBridge.isWindows("darwin"));
        assertTrue(DesktopOsInputBridge.isWindows("windows 11"));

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

    @Test
    void initializeNativeBindsAllSevenLiveAttachOptionsDuringInitAndClearsAfterward() {
        McpMobileInitOptions full = new McpMobileInitOptions(
                null, null, "iPhone 16", null, null, null, null, null,
                "iOS", "http://127.0.0.1:4723", "XCUITest", "18", "SIM-1",
                null, null, null, "com.example.ios",
                "LIVE", "http://127.0.0.1:8100", Boolean.TRUE, 8201, 8102, 9515, 2);

        AtomicReference<MobileLiveAttachFacade.LiveAttachOptions> captured = new AtomicReference<>();
        MobileService mobileService = mock(MobileService.class);
        McpMobileSessionResult expected = new McpMobileSessionResult(
                "native", "iOS", "iPhone 16", "", true, List.of(), List.of());
        when(mobileService.initializeNative(
                anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    captured.set(MobileLiveAttachFacade.currentLiveAttachOptions());
                    return expected;
                });

        assertNull(MobileLiveAttachFacade.currentLiveAttachOptions());
        McpMobileSessionResult result = full.initializeNative(mobileService);
        assertEquals(expected, result);
        assertNull(MobileLiveAttachFacade.currentLiveAttachOptions());

        MobileLiveAttachFacade.LiveAttachOptions bound = captured.get();
        assertNotNull(bound);
        assertTrue(bound.isLive());
        assertEquals("LIVE", bound.attachMode());
        assertEquals("http://127.0.0.1:8100", bound.webDriverAgentUrl());
        assertEquals(Boolean.TRUE, bound.usePreinstalledWDA());
        assertEquals(8201, bound.systemPort());
        assertEquals(8102, bound.wdaLocalPort());
        assertEquals(9515, bound.chromedriverPort());
        assertEquals(2, bound.displayId());

        // Also clears thread-local when initializer throws.
        MobileService throwing = mock(MobileService.class);
        when(throwing.initializeNative(
                anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("boom"));
        assertThrows(IllegalStateException.class, () -> full.initializeNative(throwing));
        assertNull(MobileLiveAttachFacade.currentLiveAttachOptions());

        // Legacy options leave thread-local untouched.
        assertNull(McpMobileInitOptions.EMPTY.toLiveAttachOptions());
        captured.set(null);
        McpMobileInitOptions.EMPTY.initializeNative(mobileService);
        assertNull(captured.get());
        assertNull(MobileLiveAttachFacade.currentLiveAttachOptions());
    }

    private static McpProcessRunner throwingRunner(RuntimeException ex) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory, Map<String, String> environment, Duration timeout) {
                throw ex;
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new IllegalStateException("spawn unused");
            }
        };
    }

    @Test
    void auditHandlesNullOsNonObjectMalformedAndFailingAppiumOutput() {
        var nullOsAudit = FiveOsDriverAuditor.audit(
                commandStub(Map.of("appium", new McpProcessRunner.ProcessResult(0, "{\"linux\":{}}", "", false))),
                null, null);
        assertEquals("", nullOsAudit.osName());
        assertEquals(true, nullOsAudit.driversInstalled().get("linux"));
        assertEquals(5, nullOsAudit.missingDrivers().size());
        assertEquals(6, nullOsAudit.diagnostics().size());

        for (String badJson : List.of("[]", "{broken", "   ")) {
            var audit = FiveOsDriverAuditor.audit(
                    commandStub(Map.of("appium", new McpProcessRunner.ProcessResult(0, badJson, "", false))),
                    "FreeBSD", Map.of());
            assertEquals(6, audit.missingDrivers().size());
        }
        var timedOut = FiveOsDriverAuditor.audit(
                commandStub(Map.of("appium", new McpProcessRunner.ProcessResult(0, "{\"linux\":{}}", "", true))),
                "FreeBSD", Map.of());
        assertEquals(6, timedOut.missingDrivers().size());
        var nullStdout = FiveOsDriverAuditor.audit(
                commandStub(Map.of("appium", new McpProcessRunner.ProcessResult(0, null, "", false))),
                "FreeBSD", Map.of());
        assertEquals(6, nullStdout.missingDrivers().size());
        var exitFail = FiveOsDriverAuditor.audit(
                commandStub(Map.of("appium", new McpProcessRunner.ProcessResult(1, "{\"linux\":{}}", "", false))),
                "FreeBSD", Map.of());
        assertEquals(6, exitFail.missingDrivers().size());
        var thrown = FiveOsDriverAuditor.audit(throwingRunner(new IllegalStateException("boom")), "FreeBSD", Map.of());
        assertEquals(6, thrown.missingDrivers().size());
    }

    @Test
    void windowsPrerequisiteDiagnosticCoversExitFailureTimeoutNullAndOverflow() {
        var exitFail = commandStub(Map.of("reg", new McpProcessRunner.ProcessResult(1, "AllowDevelopmentWithoutDevLicense REG_DWORD 0x1", "", false)));
        var timedOut = commandStub(Map.of("reg", new McpProcessRunner.ProcessResult(0, "AllowDevelopmentWithoutDevLicense REG_DWORD 0x1", "", true)));
        var nullOut = commandStub(Map.of("reg", new McpProcessRunner.ProcessResult(0, null, "", false)));
        var boom = throwingRunner(new IllegalStateException("reg missing"));

        assertFalse(FiveOsDriverAuditor.isWindowsDeveloperModeEnabled(exitFail, Map.of()));
        assertFalse(FiveOsDriverAuditor.isWindowsDeveloperModeEnabled(timedOut, Map.of()));
        assertFalse(FiveOsDriverAuditor.isWindowsDeveloperModeEnabled(nullOut, Map.of()));
        assertFalse(FiveOsDriverAuditor.isWindowsDeveloperModeEnabled(boom, Map.of()));
        assertFalse(FiveOsDriverAuditor.windowsPrerequisiteDiagnostic(exitFail, Map.of()).available());
        assertFalse(FiveOsDriverAuditor.parseRegDwordEnabled("no matching value here"));
        assertFalse(FiveOsDriverAuditor.parseRegDwordEnabled("AllowDevelopmentWithoutDevLicense REG_DWORD 99999999999999999999999"));
        assertTrue(FiveOsDriverAuditor.parseRegDwordEnabled("AllowDevelopmentWithoutDevLicense REG_DWORD 0X2"));
    }

    @Test
    void linuxAccessibilityAndWaylandPortalDiagnosticsCoverFailureTimeoutAndException() {
        Map<String, String> waylandEnv = Map.of("XDG_SESSION_TYPE", "wayland");
        var failAudit = FiveOsDriverAuditor.audit(commandStub(Map.of(
                "gsettings", new McpProcessRunner.ProcessResult(1, "true\n", "", false),
                "which", new McpProcessRunner.ProcessResult(1, "", "", false))), "Linux", waylandEnv);
        assertTrue(failAudit.diagnostics().stream().anyMatch(
                d -> "linux-toolkit-accessibility".equals(d.dependencyId()) && !d.available()));
        assertTrue(failAudit.diagnostics().stream().anyMatch(
                d -> "linux-wayland-portal-ydotool".equals(d.dependencyId()) && !d.available()));

        var timeoutAudit = FiveOsDriverAuditor.audit(commandStub(Map.of(
                "gsettings", new McpProcessRunner.ProcessResult(0, "true\n", "", true),
                "which", new McpProcessRunner.ProcessResult(0, "/usr/bin/ydotool", "", true))), "Linux", waylandEnv);
        assertTrue(timeoutAudit.diagnostics().stream().anyMatch(
                d -> "linux-toolkit-accessibility".equals(d.dependencyId()) && !d.available()));
        assertTrue(timeoutAudit.diagnostics().stream().anyMatch(
                d -> "linux-wayland-portal-ydotool".equals(d.dependencyId()) && !d.available()));

        var boomAudit = FiveOsDriverAuditor.audit(throwingRunner(new IllegalStateException("missing")), "Linux", waylandEnv);
        assertTrue(boomAudit.diagnostics().stream().anyMatch(
                d -> "linux-toolkit-accessibility".equals(d.dependencyId()) && !d.available()));
        assertTrue(boomAudit.diagnostics().stream().anyMatch(
                d -> "linux-wayland-portal-ydotool".equals(d.dependencyId()) && !d.available()));
    }
}
