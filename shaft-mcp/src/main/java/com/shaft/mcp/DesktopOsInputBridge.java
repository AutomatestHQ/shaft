package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Package-private OS window enumeration and input dispatch helper for {@link DesktopMcpService}.
 * Passes untrusted Windows inputs exclusively via {@code $env:SHAFT_INPUT} (zero string interpolation
 * into PowerShell command text), escapes SendKeys metacharacters, gates OS branches explicitly,
 * and scopes Windows UIA clicks to the foreground window while refusing {@code [REDACTED]} labels.
 */
final class DesktopOsInputBridge {
    static final String POWERSHELL_INPUT_ENV = "SHAFT_INPUT";
    private static final int MAX_ATSPI_CHILDREN = 64;
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(10);

    private static final String PS_SEND_KEYS_SCRIPT =
            "Add-Type -AssemblyName System.Windows.Forms; "
                    + "[System.Windows.Forms.SendKeys]::SendWait($env:SHAFT_INPUT)";

    private static final String PS_UIA_CLICK_SCRIPT =
            "Add-Type -AssemblyName UIAutomationClient; "
                    + "Add-Type -Namespace Shaft -Name Win32 -MemberDefinition "
                    + "'[DllImport(\"user32.dll\")] public static extern IntPtr GetForegroundWindow();'; "
                    + "$hwnd = [Shaft.Win32]::GetForegroundWindow(); "
                    + "if ($hwnd -eq [IntPtr]::Zero) { exit 3 }; "
                    + "$root = [System.Windows.Automation.AutomationElement]::FromHandle($hwnd); "
                    + "if ($null -eq $root) { exit 3 }; "
                    + "$c = New-Object System.Windows.Automation.PropertyCondition("
                    + "[System.Windows.Automation.AutomationElement]::NameProperty, $env:SHAFT_INPUT); "
                    + "$e = $root.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $c); "
                    + "if ($null -eq $e) { exit 2 }; "
                    + "$p = $e.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern); "
                    + "$p.Invoke()";

    private static final Pattern DBUS_STRING_PATTERN =
            Pattern.compile("<'([^']*)'>|<\"([^\"]*)\">|'([^']*)'");
    private static final Pattern FUNCTION_KEY_PATTERN = Pattern.compile("f([1-9]|1[0-6])");

    private final McpWorkspacePolicy workspacePolicy;
    private final McpProcessRunner processRunner;
    private final Supplier<List<Map<String, Object>>> windowsEnumerator;

    DesktopOsInputBridge(
            McpWorkspacePolicy workspacePolicy,
            McpProcessRunner processRunner,
            Supplier<List<Map<String, Object>>> windowsEnumerator) {
        this.workspacePolicy = workspacePolicy;
        this.processRunner = processRunner;
        this.windowsEnumerator = windowsEnumerator;
    }

    static boolean isLinux(String os) {
        return os.contains("linux");
    }

    static boolean isMac(String os) {
        return os.contains("mac") || os.contains("darwin");
    }

    static boolean isWindows(String os) {
        return !isMac(os) && os.contains("win");
    }

    static boolean hasXvfbDisplay(@Nullable String xvfbDisplay) {
        return xvfbDisplay != null && !xvfbDisplay.isBlank();
    }

    static String unsupportedOsDiagnostic(String os) {
        return "Unsupported operating system: " + (os == null || os.isBlank() ? "unknown" : os) + ".";
    }

    String collectLinuxWindows(List<String> windows, boolean wayland, @Nullable String xvfbDisplay) {
        if (!hasXvfbDisplay(xvfbDisplay) && wayland) {
            collectWaylandAtspiWindowTitles(windows);
        }
        if (windows.isEmpty()) {
            appendLines(windows, runSafe(List.of("wmctrl", "-l"), Map.of()));
        }
        if (windows.isEmpty()) {
            appendLines(windows, runSafe(List.of("xdotool", "search", "--onlyvisible", "--name", "."), Map.of()));
        }
        if (!windows.isEmpty()) {
            return "";
        }
        return !hasXvfbDisplay(xvfbDisplay) && wayland
                ? "Wayland session detected; enable AT-SPI2 / XDG portal or install wmctrl/xdotool for XWayland windows."
                : "Install wmctrl or xdotool, or set DISPLAY/Xvfb to enumerate X11 windows.";
    }

    private void collectWaylandAtspiWindowTitles(List<String> windows) {
        var childrenResult = runSafe(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.a11y.atspi.Registry",
                "--object-path", "/org/a11y/atspi/accessible/root",
                "--method", "org.a11y.atspi.Accessible.GetChildren"), Map.of());
        if (childrenResult.exitCode() != 0 || childrenResult.stdout().isBlank()) {
            return;
        }
        List<String[]> children = parseAtspiChildren(childrenResult.stdout());
        int limit = Math.min(children.size(), MAX_ATSPI_CHILDREN);
        for (int i = 0; i < limit; i++) {
            String dest = children.get(i)[0];
            String path = children.get(i)[1];
            var nameResult = runSafe(List.of(
                    "gdbus", "call", "--session",
                    "--dest", dest,
                    "--object-path", path,
                    "--method", "org.freedesktop.DBus.Properties.Get",
                    "org.a11y.atspi.Accessible", "Name"), Map.of());
            if (nameResult.exitCode() == 0 && !nameResult.stdout().isBlank()) {
                String title = parseDbusPropertyString(nameResult.stdout());
                if (!title.isEmpty()) {
                    windows.add(title);
                }
            }
        }
    }

    static List<String[]> parseAtspiChildren(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            return List.of();
        }
        List<String[]> parsed = new ArrayList<>();
        int from = 0;
        while (from < rawOutput.length()) {
            AtspiScan next = nextAtspiChild(rawOutput, from);
            from = next.nextFrom();
            if (next.dest() != null) {
                parsed.add(new String[]{next.dest(), next.path()});
            }
            if (next.done()) {
                break;
            }
        }
        return parsed;
    }

    private static AtspiScan nextAtspiChild(String rawOutput, int from) {
        int at = rawOutput.indexOf("objectpath", from);
        if (at < 0) {
            return new AtspiScan(rawOutput.length(), null, null, true);
        }
        int cursor = skipWhitespace(rawOutput, at + "objectpath".length());
        if (cursor >= rawOutput.length() || rawOutput.charAt(cursor) != '\'') {
            return new AtspiScan(at + 1, null, null, false);
        }
        int pathEnd = rawOutput.indexOf('\'', cursor + 1);
        if (pathEnd < 0) {
            return new AtspiScan(rawOutput.length(), null, null, true);
        }
        String path = rawOutput.substring(cursor + 1, pathEnd);
        if (!path.startsWith("/")) {
            return new AtspiScan(pathEnd + 1, null, null, false);
        }
        String dest = destinationBefore(rawOutput, at);
        String safeDest = (dest == null || dest.isBlank()) ? "org.a11y.atspi.Registry" : dest.trim();
        return new AtspiScan(pathEnd + 1, safeDest, path.trim(), false);
    }

    private static int skipWhitespace(String rawOutput, int cursor) {
        int index = cursor;
        while (index < rawOutput.length() && Character.isWhitespace(rawOutput.charAt(index))) {
            index++;
        }
        return index;
    }

    private record AtspiScan(int nextFrom, String dest, String path, boolean done) {
    }

    private static String destinationBefore(String rawOutput, int objectpathAt) {
        int cursor = objectpathAt - 1;
        while (cursor >= 0 && Character.isWhitespace(rawOutput.charAt(cursor))) {
            cursor--;
        }
        if (cursor < 0 || rawOutput.charAt(cursor) != ',') {
            return null;
        }
        cursor--;
        while (cursor >= 0 && Character.isWhitespace(rawOutput.charAt(cursor))) {
            cursor--;
        }
        if (cursor < 1 || rawOutput.charAt(cursor) != '\'') {
            return null;
        }
        int destEnd = cursor;
        int destStart = rawOutput.lastIndexOf('\'', destEnd - 1);
        if (destStart < 0) {
            return null;
        }
        return rawOutput.substring(destStart + 1, destEnd);
    }

    static String parseDbusPropertyString(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            return "";
        }
        String trimmed = rawOutput.trim();
        if (trimmed.contains("objectpath ") || trimmed.startsWith("([")) {
            return "";
        }
        Matcher matcher = DBUS_STRING_PATTERN.matcher(trimmed);
        if (matcher.find()) {
            String value = matcher.group(1) != null ? matcher.group(1)
                    : (matcher.group(2) != null ? matcher.group(2) : matcher.group(3));
            return value == null ? "" : value.trim();
        }
        return "";
    }

    void collectMacWindows(List<String> windows) {
        var osa = runSafe(List.of("osascript", "-e",
                "tell application \"System Events\" to get name of every process whose visible is true"), Map.of());
        if (osa.exitCode() == 0 && !osa.stdout().isBlank()) {
            for (String part : osa.stdout().split(",", -1)) {
                if (!part.isBlank()) {
                    windows.add(part.trim());
                }
            }
        }
    }

    void collectWindowsTitles(List<String> windows) {
        List<Map<String, Object>> enumerated = windowsEnumerator.get();
        if (enumerated != null && !enumerated.isEmpty()) {
            for (Map<String, Object> entry : enumerated) {
                String label = extractWindowLabel(entry);
                if (!label.isEmpty()) {
                    windows.add(label);
                }
            }
            if (!windows.isEmpty()) {
                return;
            }
        }
        appendLines(windows, runSafe(List.of("powershell", "-NoProfile", "-Command",
                "Get-Process | Where-Object {$_.MainWindowTitle -ne ''} | Select-Object -ExpandProperty MainWindowTitle"),
                Map.of()));
    }

    static String extractWindowLabel(Map<String, Object> entry) {
        Object rawTitle = entry.get("title");
        String label = rawTitle == null ? "" : rawTitle.toString().trim();
        if (label.isEmpty()) {
            Object rawName = entry.get("name");
            label = rawName == null ? "" : rawName.toString().trim();
        }
        return label;
    }

    Map<String, Object> clickMacRef(McpSessionContext.ElementRefEntry entry) {
        if (HybridDesktopGrounder.REDACTED_LABEL.equals(entry.name())) {
            return refResult(false, "macos-osascript", entry,
                    "Refusing to click a redacted sensitive accessibility label.");
        }
        String escaped = escapeAppleScript(entry.name());
        var res = runSafe(List.of("osascript", "-e",
                "tell application \"System Events\" to click UI element \"" + escaped
                        + "\" of front window of first process whose frontmost is true"), Map.of());
        return refResult(res.exitCode() == 0, "macos-osascript", entry,
                res.exitCode() == 0 ? "" : "macOS accessibility click failed (exit " + res.exitCode() + ").");
    }

    Map<String, Object> clickWindowsUiaRef(McpSessionContext.ElementRefEntry entry) {
        if (HybridDesktopGrounder.REDACTED_LABEL.equals(entry.name())) {
            return refResult(false, "windows-uia", entry,
                    "Refusing to click a redacted sensitive accessibility label.");
        }
        var res = runSafe(
                List.of("powershell", "-NoProfile", "-Command", PS_UIA_CLICK_SCRIPT),
                Map.of(POWERSHELL_INPUT_ENV, entry.name()));
        if (res.exitCode() == 0) {
            return refResult(true, "windows-uia", entry, "");
        }
        String diagnostic = switch (res.exitCode()) {
            case 3 -> "No active foreground window available for Windows UIA click.";
            case 2 -> "Windows UIA target not found in foreground window.";
            default -> "Windows UIA invoke failed (exit " + res.exitCode() + ").";
        };
        return refResult(false, "windows-uia", entry, diagnostic);
    }

    Map<String, Object> typeMac(String text) {
        String escaped = escapeAppleScript(text);
        var res = runSafe(List.of("osascript", "-e",
                "tell application \"System Events\" to keystroke \"" + escaped + "\""), Map.of());
        return Map.of("typed", res.exitCode() == 0, "backend", "macos-osascript", "length", text.length(),
                "diagnostic", res.exitCode() == 0 ? "" : "macOS keystroke dispatch failed (exit " + res.exitCode() + ").");
    }

    Map<String, Object> typeWindows(String text) {
        String sendKeysPayload = escapeWindowsSendKeys(text);
        var res = runSafe(
                List.of("powershell", "-NoProfile", "-Command", PS_SEND_KEYS_SCRIPT),
                Map.of(POWERSHELL_INPUT_ENV, sendKeysPayload));
        return Map.of("typed", res.exitCode() == 0, "backend", "windows-sendkeys", "length", text.length(),
                "diagnostic", res.exitCode() == 0 ? "" : "Windows SendKeys dispatch failed (exit " + res.exitCode() + ").");
    }

    Map<String, Object> sendMacHotkey(String originalKeys, String rawKeys) {
        String keyChar = rawKeys.contains("+") ? rawKeys.substring(rawKeys.lastIndexOf('+') + 1).trim() : rawKeys;
        String escaped = escapeAppleScript(keyChar);
        var res = runSafe(List.of("osascript", "-e",
                "tell application \"System Events\" to keystroke \"" + escaped + "\""), Map.of());
        return Map.of("keys", originalKeys, "dispatched", res.exitCode() == 0, "backend", "macos-osascript",
                "diagnostic", res.exitCode() == 0 ? "" : "Hotkey dispatch failed (exit " + res.exitCode() + ").");
    }

    Map<String, Object> sendWindowsHotkey(String originalKeys, String rawKeys) {
        String sendKeysPayload = formatWindowsSendKeysChord(rawKeys);
        var res = runSafe(
                List.of("powershell", "-NoProfile", "-Command", PS_SEND_KEYS_SCRIPT),
                Map.of(POWERSHELL_INPUT_ENV, sendKeysPayload));
        return Map.of("keys", originalKeys, "dispatched", res.exitCode() == 0, "backend", "windows-sendkeys",
                "diagnostic", res.exitCode() == 0 ? "" : "Hotkey dispatch failed (exit " + res.exitCode() + ").");
    }

    static String escapeWindowsSendKeys(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '{', '}', '+', '^', '%', '~', '(', ')', '[', ']' -> out.append('{').append(ch).append('}');
                case '\r' -> {
                    // Normalize CRLF / CR cleanly via LF handling.
                }
                case '\n' -> out.append("{ENTER}");
                case '\t' -> out.append("{TAB}");
                default -> out.append(ch);
            }
        }
        return out.toString();
    }

    static String formatWindowsSendKeysChord(String rawKeys) {
        String trimmed = rawKeys.trim();
        boolean trailingPlus = trimmed.endsWith("++");
        String core = trailingPlus ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        String[] parts = core.split("\\+", -1);
        StringBuilder modifiers = new StringBuilder();
        List<String> keys = new ArrayList<>();
        for (String part : parts) {
            String token = part.trim();
            if (token.isEmpty()) {
                continue;
            }
            String modifier = sendKeysModifier(token.toLowerCase(Locale.ROOT));
            if (modifier != null) {
                modifiers.append(modifier);
            } else {
                keys.add(token);
            }
        }
        if (trailingPlus) {
            keys.add("+");
        }
        StringBuilder out = new StringBuilder(modifiers);
        for (String key : keys) {
            out.append(formatSendKeysKeyToken(key));
        }
        return out.toString();
    }

    private static @Nullable String sendKeysModifier(String lowerToken) {
        // System.Windows.Forms.SendKeys has no native Win modifier; map META/WIN/CMD to '^'.
        return switch (lowerToken) {
            case "ctrl", "control", "meta", "win", "cmd", "super" -> "^";
            case "alt" -> "%";
            case "shift" -> "+";
            default -> null;
        };
    }

    private static final Map<String, String> SEND_KEYS_SPECIAL_TOKENS = Map.ofEntries(
            Map.entry("enter", "{ENTER}"), Map.entry("return", "{ENTER}"),
            Map.entry("tab", "{TAB}"),
            Map.entry("esc", "{ESC}"), Map.entry("escape", "{ESC}"),
            Map.entry("space", " "),
            Map.entry("backspace", "{BS}"), Map.entry("bs", "{BS}"),
            Map.entry("delete", "{DEL}"), Map.entry("del", "{DEL}"),
            Map.entry("home", "{HOME}"), Map.entry("end", "{END}"),
            Map.entry("pgup", "{PGUP}"), Map.entry("pageup", "{PGUP}"), Map.entry("page_up", "{PGUP}"),
            Map.entry("pgdn", "{PGDN}"), Map.entry("pagedown", "{PGDN}"), Map.entry("page_down", "{PGDN}"),
            Map.entry("up", "{UP}"), Map.entry("down", "{DOWN}"),
            Map.entry("left", "{LEFT}"), Map.entry("right", "{RIGHT}"));

    private static String formatSendKeysKeyToken(String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        if (FUNCTION_KEY_PATTERN.matcher(lower).matches()) {
            return "{" + lower.toUpperCase(Locale.ROOT) + "}";
        }
        String special = SEND_KEYS_SPECIAL_TOKENS.get(lower);
        if (special != null) {
            return special;
        }
        return escapeWindowsSendKeys(token.length() == 1 ? lower : token);
    }

    static String escapeAppleScript(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    static Map<String, Object> refResult(
            boolean clicked, String backend, McpSessionContext.ElementRefEntry entry, String diagnostic) {
        return Map.of(
                "clicked", clicked,
                "mode", "a11y-ref",
                "backend", backend,
                "ref", entry.ref(),
                "name", entry.name(),
                "diagnostic", diagnostic);
    }

    McpProcessRunner.ProcessResult runSafe(List<String> command, Map<String, String> extraEnv) {
        try {
            String display = McpSessionRegistry.currentSession().xvfbDisplay();
            Map<String, String> env = new LinkedHashMap<>();
            if (display != null && !display.isBlank()) {
                env.put("DISPLAY", display);
            }
            if (extraEnv != null && !extraEnv.isEmpty()) {
                env.putAll(extraEnv);
            }
            return processRunner.run(command, workspacePolicy.root(), env.isEmpty() ? Map.of() : Map.copyOf(env), COMMAND_TIMEOUT);
        } catch (RuntimeException ex) {
            return new McpProcessRunner.ProcessResult(
                    -1, "", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(), false);
        }
    }

    private static void appendLines(List<String> target, McpProcessRunner.ProcessResult result) {
        if (result.exitCode() == 0 && !result.stdout().isBlank()) {
            result.stdout().lines().filter(l -> !l.isBlank()).map(String::trim).forEach(target::add);
        }
    }
}
