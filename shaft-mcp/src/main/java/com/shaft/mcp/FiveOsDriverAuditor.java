package com.shaft.mcp;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Package-private auditor for the 6 cross-OS Appium drivers ({@code wincore}, {@code mac2},
 * {@code linux}, {@code uiautomator2}, {@code espresso}, {@code xcuitest}) and host OS
 * accessibility/input prerequisites.
 */
final class FiveOsDriverAuditor {
    static final List<String> FIVE_OS_DRIVERS = List.of(
            "wincore", "mac2", "linux", "uiautomator2", "espresso", "xcuitest");
    private static final Duration QUICK_TIMEOUT = Duration.ofSeconds(12);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern REG_DWORD_VALUE = Pattern.compile(
            "AllowDevelopmentWithoutDevLicense\\s+REG_DWORD\\s+(0x[0-9a-fA-F]+|\\d+)",
            Pattern.CASE_INSENSITIVE);

    private FiveOsDriverAuditor() {
    }

    static McpMobileToolchainService.FiveOsDriverAudit audit(
            McpProcessRunner commandRunner,
            @Nullable String osName,
            @Nullable Map<String, String> environment) {
        String safeOs = osName == null ? "" : osName.trim();
        String lowerOs = safeOs.toLowerCase(Locale.ROOT);
        Map<String, String> env = environment == null ? Map.of() : Map.copyOf(environment);
        boolean mac = lowerOs.contains("mac") || lowerOs.contains("darwin");
        boolean windows = !mac && lowerOs.contains("win");
        Set<String> installed = queryInstalledAppiumDrivers(commandRunner, windows, env);
        Map<String, Boolean> driverMap = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        List<McpMobileToolchainDiagnostic> diagnostics = new ArrayList<>();
        for (String driver : FIVE_OS_DRIVERS) {
            boolean present = installed.contains(driver);
            driverMap.put(driver, present);
            if (!present) {
                missing.add(driver);
            }
            diagnostics.add(new McpMobileToolchainDiagnostic(
                    "appium-driver-" + driver,
                    present,
                    "",
                    "",
                    present ? "" : "Appium driver '" + driver + "' was not reported by `appium driver list --installed --json`.",
                    present ? "" : "Run `appium driver install " + driver + "`."));
        }
        addOsPrerequisiteDiagnostics(diagnostics, commandRunner, lowerOs, env);
        return new McpMobileToolchainService.FiveOsDriverAudit(
                safeOs, Map.copyOf(driverMap), List.copyOf(diagnostics), List.copyOf(missing));
    }

    private static Set<String> queryInstalledAppiumDrivers(
            McpProcessRunner commandRunner, boolean windows, Map<String, String> env) {
        String executable = windows ? "appium.cmd" : "appium";
        try {
            McpProcessRunner.ProcessResult res = commandRunner.run(
                    McpMobileToolchainService.buildToolInvocation(
                            windows, executable, List.of("driver", "list", "--installed", "--json")),
                    null, env, QUICK_TIMEOUT);
            if (res.exitCode() != 0 || res.timedOut() || res.stdout() == null || res.stdout().isBlank()) {
                return Set.of();
            }
            return parseInstalledDriverNames(res.stdout());
        } catch (RuntimeException ignored) {
            return Set.of();
        }
    }

    private static Set<String> parseInstalledDriverNames(String jsonOutput) {
        try {
            JsonNode root = JSON.readTree(jsonOutput);
            if (!root.isObject()) {
                return Set.of();
            }
            Set<String> installed = new LinkedHashSet<>();
            var fields = root.properties().iterator();
            while (fields.hasNext()) {
                var entry = fields.next();
                JsonNode meta = entry.getValue();
                if (meta != null && meta.path("installed").asBoolean(true)) {
                    installed.add(entry.getKey().trim().toLowerCase(Locale.ROOT));
                }
            }
            return installed;
        } catch (RuntimeException ignored) {
            return Set.of();
        }
    }

    private static void addOsPrerequisiteDiagnostics(
            List<McpMobileToolchainDiagnostic> diagnostics,
            McpProcessRunner commandRunner,
            String lowerOs,
            Map<String, String> env) {
        boolean mac = lowerOs.contains("mac") || lowerOs.contains("darwin");
        if (mac) {
            diagnostics.add(new McpMobileToolchainDiagnostic(
                    "macos-tcc-accessibility-screen-recording",
                    true,
                    "",
                    "",
                    "",
                    "Verify System Settings -> Privacy & Security grants Accessibility and Screen Recording to the host terminal/JVM for mac2."));
        } else if (lowerOs.contains("win")) {
            diagnostics.add(windowsPrerequisiteDiagnostic(commandRunner, env));
        } else if (lowerOs.contains("linux")) {
            diagnostics.add(linuxAccessibilityDiagnostic(commandRunner, env));
            diagnostics.add(linuxWaylandPortalDiagnostic(commandRunner, env));
        }
    }

    static McpMobileToolchainDiagnostic windowsPrerequisiteDiagnostic(
            McpProcessRunner commandRunner, Map<String, String> env) {
        boolean devModeEnabled = isWindowsDeveloperModeEnabled(commandRunner, env);
        return new McpMobileToolchainDiagnostic(
                "windows-developer-mode-uipi",
                devModeEnabled,
                "",
                "",
                devModeEnabled ? "" : "Windows Developer Mode is disabled or could not be verified (expected AllowDevelopmentWithoutDevLicense != 0).",
                devModeEnabled
                        ? "Ensure target app integrity level matches runner (UIPI blocks lower-to-higher input injection)."
                        : "Enable Developer Mode in Windows Settings and run at matching integrity level (UIPI).");
    }

    static boolean isWindowsDeveloperModeEnabled(McpProcessRunner commandRunner, Map<String, String> env) {
        try {
            McpProcessRunner.ProcessResult res = commandRunner.run(List.of(
                    "reg", "query",
                    "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\AppModelUnlock",
                    "/v", "AllowDevelopmentWithoutDevLicense"), null, env, QUICK_TIMEOUT);
            if (res.exitCode() != 0 || res.timedOut() || res.stdout() == null) {
                return false;
            }
            return parseRegDwordEnabled(res.stdout());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static boolean parseRegDwordEnabled(String stdout) {
        Matcher matcher = REG_DWORD_VALUE.matcher(stdout);
        if (!matcher.find()) {
            return false;
        }
        String raw = matcher.group(1).trim();
        try {
            long value = raw.startsWith("0x") || raw.startsWith("0X")
                    ? Long.parseLong(raw.substring(2), 16)
                    : Long.parseLong(raw);
            return value != 0L;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static McpMobileToolchainDiagnostic linuxAccessibilityDiagnostic(
            McpProcessRunner commandRunner, Map<String, String> env) {
        boolean enabled = false;
        try {
            McpProcessRunner.ProcessResult res = commandRunner.run(
                    List.of("gsettings", "get", "org.gnome.desktop.interface", "toolkit-accessibility"),
                    null, env, QUICK_TIMEOUT);
            enabled = res.exitCode() == 0 && !res.timedOut() && "true".equalsIgnoreCase(res.stdout().trim());
        } catch (RuntimeException ignored) {
            enabled = false;
        }
        return new McpMobileToolchainDiagnostic(
                "linux-toolkit-accessibility",
                enabled,
                "",
                "",
                enabled ? "" : "Linux AT-SPI2 toolkit-accessibility is disabled or unavailable.",
                enabled ? "" : "Run `gsettings set org.gnome.desktop.interface toolkit-accessibility true`.");
    }

    private static McpMobileToolchainDiagnostic linuxWaylandPortalDiagnostic(
            McpProcessRunner commandRunner, Map<String, String> env) {
        boolean wayland = LinuxDisplayServerBridge.isWaylandEnvironment(env);
        if (!wayland) {
            return new McpMobileToolchainDiagnostic(
                    "linux-wayland-portal-ydotool",
                    true,
                    "",
                    "x11",
                    "",
                    "X11 session detected; Wayland XDG portal and ydotool are not required.");
        }
        boolean ydotoolOk = runProbeExitZero(commandRunner, env, List.of("which", "ydotool"));
        return new McpMobileToolchainDiagnostic(
                "linux-wayland-portal-ydotool",
                ydotoolOk,
                "",
                "wayland",
                ydotoolOk ? "" : "Wayland session detected without ydotool on PATH for input dispatch.",
                ydotoolOk
                        ? "Ensure xdg-desktop-portal ScreenCast backend and ydotoold are running."
                        : "Install ydotool + xdg-desktop-portal and start ydotoold for Wayland capture/input.");
    }

    private static boolean runProbeExitZero(
            McpProcessRunner commandRunner, Map<String, String> env, List<String> command) {
        try {
            McpProcessRunner.ProcessResult res = commandRunner.run(command, null, env, QUICK_TIMEOUT);
            return res.exitCode() == 0 && !res.timedOut();
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
