package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Display-server abstraction for Linux desktop capture and input dispatch.
 * Prefers XDG ScreenCast portal ({@code restore_token}) and {@code ydotool} on Wayland sessions
 * instead of AWT {@code Robot} (which returns black frames or dropped input), falling back cleanly
 * to X11/Xvfb ({@code import} / {@code xdotool}) when not running under Wayland.
 */
public final class LinuxDisplayServerBridge {
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(10);
    private static final String OWNER_READ_WRITE = "rw-------";
    private static final Pattern PORTAL_HANDLE_PATTERN =
            Pattern.compile("(/[^\\s'\",)]+/(?:session|request)/[^\\s'\",)]+)");
    private static final Pattern RESTORE_TOKEN_PATTERN =
            Pattern.compile("restore_token['\"]?\\s*[:=,]\\s*['\"]?([A-Za-z0-9_.:-]+)");

    private final McpProcessRunner processRunner;
    private final Path workingDirectory;
    private final Map<String, String> environment;
    private final Path restoreTokenPath;
    private final PortalProvider portalProvider;

    /** Structured outcome of a display-server input dispatch operation. */
    public record BridgeResult(boolean ok, String backend, String diagnostic) {
    }

    /** Injectable Wayland portal / input backend for deterministic testing. */
    public interface PortalProvider {
        boolean isWayland();

        Optional<String> createScreenCastSession(@Nullable String restoreToken);

        byte[] captureFramePng(String sessionHandle);

        boolean sendInput(String action, Map<String, Object> payload);

        /** Returns the newest {@code restore_token} minted by the last session request, if any. */
        default Optional<String> currentRestoreToken() {
            return Optional.empty();
        }
    }

    /** Creates a bridge wired to the host process runner, environment, and default token path. */
    public LinuxDisplayServerBridge() {
        this(McpProcessRunner.system(), McpWorkspacePolicy.current().root(),
                System.getenv(), defaultRestoreTokenPath());
    }

    LinuxDisplayServerBridge(
            McpProcessRunner processRunner,
            Path workingDirectory,
            Map<String, String> environment,
            Path restoreTokenPath) {
        this(processRunner, workingDirectory, environment, restoreTokenPath,
                new SystemPortalProvider(processRunner, workingDirectory, environment));
    }

    LinuxDisplayServerBridge(
            McpProcessRunner processRunner,
            Path workingDirectory,
            Map<String, String> environment,
            Path restoreTokenPath,
            PortalProvider portalProvider) {
        this.processRunner = Objects.requireNonNull(processRunner, "processRunner");
        this.workingDirectory = Objects.requireNonNull(workingDirectory, "workingDirectory");
        this.environment = environment == null ? Map.of() : Map.copyOf(environment);
        this.restoreTokenPath = Objects.requireNonNull(restoreTokenPath, "restoreTokenPath");
        this.portalProvider = Objects.requireNonNull(portalProvider, "portalProvider");
    }

    /** Returns {@code true} when the active Linux session is running under Wayland. */
    public boolean isWaylandSession() {
        return portalProvider.isWayland();
    }

    /** Captures a PNG screenshot via XDG Portal on Wayland or {@code import} on X11/Xvfb. */
    public byte[] captureScreenshotPng(@Nullable String xvfbDisplay) {
        if (isWaylandSession()) {
            return captureWaylandPng();
        }
        return captureX11Png(xvfbDisplay);
    }

    /** Dispatches a left mouse click at {@code (x, y)}. */
    public BridgeResult dispatchClick(int x, int y, @Nullable String xvfbDisplay) {
        if (isWaylandSession()) {
            boolean ok = portalProvider.sendInput("click", Map.of("x", x, "y", y));
            return waylandResult(ok, "click");
        }
        return runX11Command(List.of("xdotool", "mousemove", String.valueOf(x), String.valueOf(y), "click", "1"),
                xvfbDisplay, "X11 click dispatch failed");
    }

    /** Dispatches text typing without exposing typed characters in diagnostics. */
    public BridgeResult dispatchType(String text, @Nullable String xvfbDisplay) {
        Objects.requireNonNull(text, "text");
        if (isWaylandSession()) {
            boolean ok = portalProvider.sendInput("type", Map.of("text", text));
            return waylandResult(ok, "type");
        }
        return runX11Command(List.of("xdotool", "type", "--clearmodifiers", "--", text),
                xvfbDisplay, "X11 text dispatch failed");
    }

    /** Dispatches a keyboard chord such as {@code CTRL+C} or {@code ALT+F4}. */
    public BridgeResult dispatchHotkey(String keys, @Nullable String xvfbDisplay) {
        if (keys == null || keys.isBlank()) {
            throw new IllegalArgumentException("keys must not be blank.");
        }
        String rawKeys = keys.trim();
        if (isWaylandSession()) {
            boolean ok = portalProvider.sendInput("hotkey", Map.of("keys", rawKeys));
            return waylandResult(ok, "hotkey");
        }
        String xdotKeys = formatXdotoolChord(rawKeys);
        return runX11Command(List.of("xdotool", "key", xdotKeys),
                xvfbDisplay, "X11 hotkey dispatch failed");
    }

    /** Persists a portal {@code restore_token} with owner-only ({@code 0600}) permissions when POSIX is supported. */
    static void saveRestoreToken(Path tokenFile, String token) throws IOException {
        Path parent = tokenFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(tokenFile, token.trim(), StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(tokenFile, PosixFilePermissions.fromString(OWNER_READ_WRITE));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem; skip chmod cleanly.
        }
    }

    static @Nullable String loadRestoreToken(Path tokenFile) {
        if (!Files.isRegularFile(tokenFile)) {
            return null;
        }
        try {
            String value = Files.readString(tokenFile, StandardCharsets.UTF_8).trim();
            return value.isEmpty() ? null : value;
        } catch (IOException ignored) {
            return null;
        }
    }

    static boolean isWaylandEnvironment(Map<String, String> env) {
        String sessionType = env.get("XDG_SESSION_TYPE");
        if (sessionType != null && "wayland".equalsIgnoreCase(sessionType.trim())) {
            return true;
        }
        String waylandDisplay = env.get("WAYLAND_DISPLAY");
        return waylandDisplay != null && !waylandDisplay.isBlank();
    }

    static String formatXdotoolChord(String rawKeys) {
        String[] parts = rawKeys.split("\\+", -1);
        List<String> mapped = new ArrayList<>(parts.length);
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String lower = trimmed.toLowerCase(Locale.ROOT);
            mapped.add(switch (lower) {
                case "ctrl", "control" -> "Control_L";
                case "alt" -> "Alt_L";
                case "shift" -> "Shift_L";
                case "meta", "super" -> "Super_L";
                default -> trimmed.length() == 1 ? lower : trimmed;
            });
        }
        return String.join("+", mapped);
    }

    private byte[] captureWaylandPng() {
        String existingToken = loadRestoreToken(restoreTokenPath);
        Optional<String> handle = portalProvider.createScreenCastSession(existingToken);
        if (handle.isEmpty() || handle.get().isBlank()) {
            return new byte[0];
        }
        portalProvider.currentRestoreToken().filter(t -> !t.isBlank()).ifPresent(token -> {
            try {
                saveRestoreToken(restoreTokenPath, token);
            } catch (IOException ignored) {
                // Best-effort restore_token persistence.
            }
        });
        byte[] png = portalProvider.captureFramePng(handle.get());
        return png == null ? new byte[0] : png;
    }

    private byte[] captureX11Png(@Nullable String xvfbDisplay) {
        Path tmp = null;
        try {
            tmp = Files.createTempFile("shaft-x11-", ".png");
            McpProcessRunner.ProcessResult res = processRunner.run(
                    List.of("import", "-window", "root", tmp.toString()),
                    workingDirectory,
                    displayEnv(xvfbDisplay),
                    COMMAND_TIMEOUT);
            if (res.exitCode() == 0 && Files.isRegularFile(tmp)) {
                return Files.readAllBytes(tmp);
            }
            return new byte[0];
        } catch (RuntimeException | IOException ignored) {
            return new byte[0];
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            }
        }
    }

    private BridgeResult runX11Command(List<String> command, @Nullable String xvfbDisplay, String failurePrefix) {
        try {
            McpProcessRunner.ProcessResult res = processRunner.run(
                    command, workingDirectory, displayEnv(xvfbDisplay), COMMAND_TIMEOUT);
            if (res.exitCode() == 0) {
                return new BridgeResult(true, "xdotool", "");
            }
            return new BridgeResult(false, "xdotool", failurePrefix + " (exit " + res.exitCode() + ").");
        } catch (RuntimeException ex) {
            return new BridgeResult(false, "xdotool", failurePrefix + " (" + ex.getClass().getSimpleName() + ").");
        }
    }

    private Map<String, String> displayEnv(@Nullable String xvfbDisplay) {
        if (xvfbDisplay == null || xvfbDisplay.isBlank()) {
            return environment;
        }
        Map<String, String> merged = new HashMap<>(environment);
        merged.put("DISPLAY", xvfbDisplay);
        return Map.copyOf(merged);
    }

    private static BridgeResult waylandResult(boolean ok, String action) {
        if (ok) {
            return new BridgeResult(true, "wayland-portal", "");
        }
        return new BridgeResult(false, "wayland-ydotool",
                "Wayland " + action + " dispatch failed; ensure ydotool (ydotoold) or XDG RemoteDesktop portal is available.");
    }

    static Path defaultRestoreTokenPath() {
        return McpRuntimePaths.applicationDataRoot().resolve("wayland-restore-token");
    }

    static final class SystemPortalProvider implements PortalProvider {
        private final McpProcessRunner processRunner;
        private final Path workingDirectory;
        private final Map<String, String> environment;
        private volatile @Nullable String latestRestoreToken;

        SystemPortalProvider(McpProcessRunner processRunner, Path workingDirectory, Map<String, String> environment) {
            this.processRunner = processRunner;
            this.workingDirectory = workingDirectory;
            this.environment = environment;
        }

        @Override
        public boolean isWayland() {
            return isWaylandEnvironment(environment);
        }

        @Override
        public Optional<String> createScreenCastSession(@Nullable String restoreToken) {
            String token = UUID.randomUUID().toString().replace("-", "");
            String options = buildSessionOptions(token, restoreToken);
            McpProcessRunner.ProcessResult res = runQuiet(List.of(
                    "gdbus", "call", "--session",
                    "--dest", "org.freedesktop.portal.Desktop",
                    "--object-path", "/org/freedesktop/portal/desktop",
                    "--method", "org.freedesktop.portal.ScreenCast.CreateSession",
                    options));
            if (res.exitCode() != 0 || res.stdout().isBlank()) {
                return Optional.empty();
            }
            Matcher tokenMatcher = RESTORE_TOKEN_PATTERN.matcher(res.stdout());
            if (tokenMatcher.find()) {
                latestRestoreToken = tokenMatcher.group(1);
            }
            Matcher handleMatcher = PORTAL_HANDLE_PATTERN.matcher(res.stdout());
            return handleMatcher.find() ? Optional.of(handleMatcher.group(1)) : Optional.empty();
        }

        @Override
        public Optional<String> currentRestoreToken() {
            return Optional.ofNullable(latestRestoreToken);
        }

        @Override
        public byte[] captureFramePng(String sessionHandle) {
            if (sessionHandle == null || sessionHandle.isBlank()) {
                return new byte[0];
            }
            Path tmp = null;
            try {
                tmp = Files.createTempFile("shaft-wayland-", ".png");
                McpProcessRunner.ProcessResult res = runQuiet(List.of("grim", tmp.toString()));
                if (res.exitCode() == 0 && Files.isRegularFile(tmp)) {
                    return Files.readAllBytes(tmp);
                }
                return new byte[0];
            } catch (IOException ignored) {
                return new byte[0];
            } finally {
                if (tmp != null) {
                    try {
                        Files.deleteIfExists(tmp);
                    } catch (IOException ignored) {
                        // Best-effort temp cleanup.
                    }
                }
            }
        }

        @Override
        public boolean sendInput(String action, Map<String, Object> payload) {
            if ("click".equals(action)) {
                List<String> moveCmd = buildYdotoolCommand(action, payload);
                if (moveCmd.isEmpty() || runQuiet(moveCmd).exitCode() != 0) {
                    return false;
                }
                return runQuiet(List.of("ydotool", "click", "0xC0")).exitCode() == 0;
            }
            List<String> command = buildYdotoolCommand(action, payload);
            if (command.isEmpty()) {
                return false;
            }
            return runQuiet(command).exitCode() == 0;
        }

        private static String buildSessionOptions(String handleToken, @Nullable String restoreToken) {
            if (restoreToken != null && !restoreToken.isBlank()) {
                String safeToken = restoreToken.replace("'", "");
                return "{'handle_token': <'" + handleToken + "'>, 'session_handle_token': <'"
                        + handleToken + "'>, 'restore_token': <'" + safeToken + "'>}";
            }
            return "{'handle_token': <'" + handleToken + "'>, 'session_handle_token': <'" + handleToken + "'>}";
        }

        private static List<String> buildYdotoolCommand(String action, Map<String, Object> payload) {
            return switch (action) {
                case "click" -> {
                    Object x = payload.get("x");
                    Object y = payload.get("y");
                    if (x == null || y == null) {
                        yield List.of();
                    }
                    yield List.of("ydotool", "mousemove", "--absolute",
                            "-x", String.valueOf(x), "-y", String.valueOf(y));
                }
                case "type" -> {
                    Object text = payload.get("text");
                    yield text == null ? List.of() : List.of("ydotool", "type", "--", String.valueOf(text));
                }
                case "hotkey" -> {
                    Object keys = payload.get("keys");
                    yield keys == null ? List.of() : List.of("ydotool", "key", String.valueOf(keys));
                }
                default -> List.of();
            };
        }

        private McpProcessRunner.ProcessResult runQuiet(List<String> command) {
            try {
                return processRunner.run(command, workingDirectory, environment, COMMAND_TIMEOUT);
            } catch (RuntimeException ex) {
                return new McpProcessRunner.ProcessResult(-1, "", ex.getClass().getSimpleName(), false);
            }
        }
    }
}
