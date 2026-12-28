package com.shaft.mcp;

import com.shaft.capture.desktop.WaylandPipeWireFrameSource;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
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
import java.util.function.Function;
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
    private static final String OWNER_READ_WRITE_EXEC = "rwx------";
    private static final int MAX_RESTORE_TOKEN_BYTES = 2048;
    private static final Pattern VALID_RESTORE_TOKEN = Pattern.compile("^[A-Za-z0-9._:+/=-]{1,1024}$");
    private static final Pattern RESTORE_TOKEN_PATTERN =
            Pattern.compile("restore_token['\"]?\\s*[:=,]\\s*[<'\"]*([A-Za-z0-9._:+/=-]{1,1024})(?![A-Za-z0-9._:+/=-])");
    private static final Map<String, Integer> YDOTOOL_MODIFIERS = Map.of(
            "ctrl", 29, "control", 29,
            "shift", 42,
            "alt", 56,
            "meta", 125, "super", 125, "win", 125, "cmd", 125);
    private static final Map<String, Integer> YDOTOOL_KEYS = buildYdotoolKeyMap();

    private final McpProcessRunner processRunner;
    private final Path workingDirectory;
    private final Map<String, String> environment;
    private final Path restoreTokenPath;
    private final PortalProvider portalProvider;
    private final ThreadLocal<String> lastDiagnostic = ThreadLocal.withInitial(() -> "");

    /** Structured outcome of a display-server input dispatch operation. */
    public record BridgeResult(boolean ok, String backend, String diagnostic) {
    }

    /** Injectable Wayland portal / input backend for deterministic testing. */
    public interface PortalProvider {
        boolean isWayland();

        Optional<String> createScreenCastSession(@Nullable String restoreToken);

        byte[] captureFramePng(String sessionHandle);

        boolean sendInput(String action, Map<String, Object> payload);

        /**
         * Reports whether a RemoteDesktop portal session can accept input.
         *
         * @return {@code true} when RemoteDesktop input is available
         */
        default boolean remoteDesktopAvailable() {
            return isWayland();
        }

        /**
         * Reports whether libei / ConnectToEIS input injection is available.
         *
         * @return {@code true} when libei is available
         */
        default boolean libeiAvailable() {
            return false;
        }

        /** Returns the newest {@code restore_token} minted by the last session request, if any. */
        default Optional<String> currentRestoreToken() {
            return Optional.empty();
        }

        /**
         * Returns an honest diagnostic describing the most recent failure, if any.
         *
         * @return diagnostic message or empty string
         */
        default String lastDiagnostic() {
            return "";
        }

        /**
         * Returns the capture backend used for the most recent frame capture, if any.
         *
         * @return {@code "pipewire"}, {@code "grim"}, or empty string
         */
        default String lastCaptureBackend() {
            return "";
        }
    }

    /** Outcome of an automatic PipeWire ScreenCast portal discovery and capture attempt. */
    static final class PipeWireCaptureResult {
        static final PipeWireCaptureResult EMPTY = new PipeWireCaptureResult(new byte[0], null);

        private final byte[] png;
        private final @Nullable String restoreToken;

        PipeWireCaptureResult(byte @Nullable [] png, @Nullable String restoreToken) {
            this.png = png == null ? new byte[0] : png.clone();
            this.restoreToken = restoreToken;
        }

        byte[] png() {
            return png.length == 0 ? new byte[0] : png.clone();
        }

        @Nullable String restoreToken() {
            return restoreToken;
        }
    }

    /** Injectable PipeWire portal discovery/capture backend for deterministic testing. */
    @FunctionalInterface
    interface PipeWirePortalBridge {
        PipeWireCaptureResult discoverAndCapture(Map<String, String> environment);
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
                new SystemPortalProvider(processRunner, workingDirectory, environment, restoreTokenPath));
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

    String lastDiagnostic() {
        String value = lastDiagnostic.get();
        return value == null ? "" : value;
    }

    String lastCaptureBackend() {
        String value = portalProvider.lastCaptureBackend();
        return value == null ? "" : value;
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
            boolean ok = WaylandLiveInputDelegate.inject(
                    portalProvider, restoreTokenPath, "click", Map.of("x", x, "y", y));
            return waylandResult(ok, "click");
        }
        return dispatchX11Click(x, y, xvfbDisplay);
    }

    /** Dispatches text typing without exposing typed characters in diagnostics. */
    public BridgeResult dispatchType(String text, @Nullable String xvfbDisplay) {
        Objects.requireNonNull(text, "text");
        if (isWaylandSession()) {
            boolean ok = WaylandLiveInputDelegate.inject(
                    portalProvider, restoreTokenPath, "type", Map.of("text", text));
            return waylandResult(ok, "type");
        }
        return dispatchX11Type(text, xvfbDisplay);
    }

    /** Dispatches a keyboard chord such as {@code CTRL+C} or {@code ALT+F4}. */
    public BridgeResult dispatchHotkey(String keys, @Nullable String xvfbDisplay) {
        if (keys == null || keys.isBlank()) {
            throw new IllegalArgumentException("keys must not be blank.");
        }
        String rawKeys = keys.trim();
        if (isWaylandSession()) {
            boolean ok = WaylandLiveInputDelegate.inject(
                    portalProvider, restoreTokenPath, "hotkey", Map.of("keys", rawKeys));
            return waylandResult(ok, "hotkey");
        }
        return dispatchX11Hotkey(rawKeys, xvfbDisplay);
    }

    byte[] captureX11Png(@Nullable String xvfbDisplay) {
        lastDiagnostic.set("");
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
            lastDiagnostic.set("X11/Xvfb screenshot via import failed (exit " + res.exitCode() + ").");
            return new byte[0];
        } catch (RuntimeException | IOException ignored) {
            lastDiagnostic.set("X11/Xvfb screenshot via import is unavailable.");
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

    BridgeResult dispatchX11Click(int x, int y, @Nullable String xvfbDisplay) {
        return runX11Command(List.of("xdotool", "mousemove", "--", String.valueOf(x), String.valueOf(y), "click", "1"),
                xvfbDisplay, "X11 click dispatch failed");
    }

    BridgeResult dispatchX11Type(String text, @Nullable String xvfbDisplay) {
        return runX11Command(List.of("xdotool", "type", "--clearmodifiers", "--", text),
                xvfbDisplay, "X11 text dispatch failed");
    }

    BridgeResult dispatchX11Hotkey(String rawKeys, @Nullable String xvfbDisplay) {
        String xdotKeys = formatXdotoolChord(rawKeys);
        return runX11Command(List.of("xdotool", "key", "--", xdotKeys),
                xvfbDisplay, "X11 hotkey dispatch failed");
    }

    /** Persists a validated portal {@code restore_token} atomically with {@code 0600} permissions in a {@code 0700} dir, rejecting symlinks. */
    static void saveRestoreToken(Path tokenFile, String token) throws IOException {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("restore_token must not be blank.");
        }
        String trimmed = token.trim();
        if (!VALID_RESTORE_TOKEN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("restore_token contains unsupported characters.");
        }
        Path normalized = tokenFile.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(tokenFile) || Files.isSymbolicLink(normalized)) {
            throw new IOException("Refusing to write restore_token through symlink: " + tokenFile);
        }
        LinuxNoFollowTokenStore nativeStore = LinuxNoFollowTokenStore.defaultInstance();
        if (nativeStore != null) {
            nativeStore.saveToken(normalized, trimmed);
            return;
        }
        saveRestoreTokenWithFiles(tokenFile, normalized, trimmed);
    }

    private static void saveRestoreTokenWithFiles(Path tokenFile, Path normalized, String trimmed)
            throws IOException {
        Path targetDir = prepareRestoreTokenDirectory(normalized);
        Path temp = createOwnerOnlyTempFile(targetDir);
        try {
            Files.writeString(temp, trimmed, StandardCharsets.UTF_8,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            if (Files.isSymbolicLink(tokenFile) || Files.isSymbolicLink(normalized)
                    || hasSymlinkDirectoryComponent(targetDir)) {
                throw new IOException("Refusing to replace symlink restore_token target: " + tokenFile);
            }
            moveAtomically(temp, normalized);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // Best-effort temp cleanup.
            }
        }
    }

    private static Path prepareRestoreTokenDirectory(Path normalizedTokenFile) throws IOException {
        Path parent = normalizedTokenFile.getParent();
        Path targetDir = parent != null ? parent : Path.of(".").toAbsolutePath().normalize();
        if (hasSymlinkDirectoryComponent(targetDir)) {
            throw new IOException("Refusing to write restore_token inside symlink directory: " + targetDir);
        }
        boolean existed = Files.exists(targetDir, LinkOption.NOFOLLOW_LINKS);
        createOwnerOnlyDirectory(targetDir);
        if (!existed) {
            setOwnerOnlyDirPermsQuietly(targetDir);
        }
        return targetDir;
    }

    static boolean hasSymlinkDirectoryComponent(Path normalizedDir) {
        Path root = normalizedDir.getRoot();
        int count = normalizedDir.getNameCount();
        Path current = root != null ? root : Path.of("");
        for (int i = 0; i < count; i++) {
            current = current.resolve(normalizedDir.getName(i));
            if (Files.isSymbolicLink(current) && !isSystemPrivateRootLink(current, i + 1)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSystemPrivateRootLink(Path prefix, int depth) {
        if (depth != 1) {
            return false;
        }
        try {
            Path root = prefix.getRoot();
            Path name = prefix.getFileName();
            return root != null && name != null
                    && prefix.toRealPath().equals(root.resolve("private").resolve(name));
        } catch (IOException ignored) {
            return false;
        }
    }

    private static void createOwnerOnlyDirectory(Path dir) throws IOException {
        try {
            Files.createDirectories(dir,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(OWNER_READ_WRITE_EXEC)));
        } catch (UnsupportedOperationException ignored) {
            Files.createDirectories(dir);
        }
    }

    private static void setOwnerOnlyDirPermsQuietly(Path dir) {
        try {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString(OWNER_READ_WRITE_EXEC));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best-effort on non-POSIX filesystems.
        }
    }

    private static Path createOwnerOnlyTempFile(Path targetDir) throws IOException {
        try {
            return Files.createTempFile(
                    targetDir, ".restore-token-", ".tmp",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(OWNER_READ_WRITE)));
        } catch (UnsupportedOperationException ignored) {
            return Files.createTempFile(targetDir, ".restore-token-", ".tmp");
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static @Nullable String loadRestoreToken(Path tokenFile) {
        Path normalized = tokenFile.toAbsolutePath().normalize();
        LinuxNoFollowTokenStore nativeStore = LinuxNoFollowTokenStore.defaultInstance();
        if (nativeStore != null) {
            if (Files.isSymbolicLink(tokenFile)) {
                return null;
            }
            String value = nativeStore.loadToken(normalized, MAX_RESTORE_TOKEN_BYTES);
            return value != null && VALID_RESTORE_TOKEN.matcher(value).matches() ? value : null;
        }
        return loadRestoreTokenWithFiles(tokenFile, normalized);
    }

    private static @Nullable String loadRestoreTokenWithFiles(Path tokenFile, Path normalized) {
        Path parent = normalized.getParent();
        if (parent != null && hasSymlinkDirectoryComponent(parent)) {
            return null;
        }
        if (Files.isSymbolicLink(tokenFile) || Files.isSymbolicLink(normalized)
                || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try (InputStream in = Files.newInputStream(normalized, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(MAX_RESTORE_TOKEN_BYTES + 1);
            if (bytes.length > MAX_RESTORE_TOKEN_BYTES) {
                return null;
            }
            String value = new String(bytes, StandardCharsets.UTF_8).trim();
            return VALID_RESTORE_TOKEN.matcher(value).matches() ? value : null;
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
                case "meta", "super", "win", "cmd" -> "Super_L";
                default -> trimmed.length() == 1 ? lower : trimmed;
            });
        }
        return String.join("+", mapped);
    }

    static Optional<List<String>> translateYdotoolKeyArgs(String rawKeys) {
        if (rawKeys == null || rawKeys.isBlank()) {
            return Optional.empty();
        }
        String trimmed = rawKeys.trim();
        boolean trailingPlus = trimmed.endsWith("++");
        String core = trailingPlus ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        List<Integer> codes = parseYdotoolCodes(core, trailingPlus);
        return codes.isEmpty() ? Optional.empty() : Optional.of(formatYdotoolPressRelease(codes));
    }

    private static List<Integer> parseYdotoolCodes(String core, boolean trailingPlus) {
        String[] parts = core.split("\\+", -1);
        List<Integer> codes = new ArrayList<>(parts.length + 1);
        for (String part : parts) {
            String token = part.trim().toLowerCase(Locale.ROOT);
            if (token.isEmpty()) {
                continue;
            }
            Integer code = lookupYdotoolKeycode(token);
            if (code == null) {
                return List.of();
            }
            codes.add(code);
        }
        if (trailingPlus) {
            codes.add(13); // KEY_EQUAL
        }
        return codes;
    }

    private static List<String> formatYdotoolPressRelease(List<Integer> codes) {
        List<String> args = new ArrayList<>(codes.size() * 2);
        for (Integer code : codes) {
            args.add(code + ":1");
        }
        for (int i = codes.size() - 1; i >= 0; i--) {
            args.add(codes.get(i) + ":0");
        }
        return List.copyOf(args);
    }

    private static @Nullable Integer lookupYdotoolKeycode(String lowerToken) {
        Integer mod = YDOTOOL_MODIFIERS.get(lowerToken);
        return mod != null ? mod : YDOTOOL_KEYS.get(lowerToken);
    }

    private static Map<String, Integer> buildYdotoolKeyMap() {
        Map<String, Integer> map = new HashMap<>();
        map.put("a", 30); map.put("b", 48); map.put("c", 46); map.put("d", 32); map.put("e", 18);
        map.put("f", 33); map.put("g", 34); map.put("h", 35); map.put("i", 23); map.put("j", 36);
        map.put("k", 37); map.put("l", 38); map.put("m", 50); map.put("n", 49); map.put("o", 24);
        map.put("p", 25); map.put("q", 16); map.put("r", 19); map.put("s", 31); map.put("t", 20);
        map.put("u", 22); map.put("v", 47); map.put("w", 17); map.put("x", 45); map.put("y", 21);
        map.put("z", 44);
        map.put("1", 2); map.put("2", 3); map.put("3", 4); map.put("4", 5); map.put("5", 6);
        map.put("6", 7); map.put("7", 8); map.put("8", 9); map.put("9", 10); map.put("0", 11);
        map.put("esc", 1); map.put("escape", 1);
        map.put("backspace", 14); map.put("bs", 14);
        map.put("tab", 15);
        map.put("enter", 28); map.put("return", 28);
        map.put("space", 57);
        map.put("capslock", 58);
        map.put("f1", 59); map.put("f2", 60); map.put("f3", 61); map.put("f4", 62); map.put("f5", 63);
        map.put("f6", 64); map.put("f7", 65); map.put("f8", 66); map.put("f9", 67); map.put("f10", 68);
        map.put("f11", 87); map.put("f12", 88);
        map.put("home", 102); map.put("up", 103); map.put("pgup", 104); map.put("pageup", 104); map.put("page_up", 104);
        map.put("left", 105); map.put("right", 106); map.put("end", 107); map.put("down", 108);
        map.put("pgdn", 109); map.put("pagedown", 109); map.put("page_down", 109);
        map.put("insert", 110); map.put("ins", 110); map.put("delete", 111); map.put("del", 111);
        map.put("minus", 12); map.put("-", 12); map.put("equal", 13); map.put("=", 13);
        map.put("leftbrace", 26); map.put("[", 26); map.put("rightbrace", 27); map.put("]", 27);
        map.put("semicolon", 39); map.put(";", 39); map.put("apostrophe", 40); map.put("'", 40);
        map.put("grave", 41); map.put("`", 41); map.put("backslash", 43); map.put("\\", 43);
        map.put("comma", 51); map.put(",", 51); map.put("dot", 52); map.put(".", 52);
        map.put("slash", 53); map.put("/", 53);
        return Map.copyOf(map);
    }

    private byte[] captureWaylandPng() {
        lastDiagnostic.set("");
        String existingToken = loadRestoreToken(restoreTokenPath);
        Optional<String> handle = portalProvider.createScreenCastSession(existingToken);
        if (handle.isEmpty() || handle.get().isBlank()) {
            recordProviderFailure("Wayland ScreenCast portal session could not be established.");
            return new byte[0];
        }
        persistRestoreTokenIfPresent();
        byte[] png = portalProvider.captureFramePng(handle.get());
        persistRestoreTokenIfPresent();
        if (png == null || png.length == 0) {
            recordProviderFailure("Wayland frame capture returned no image bytes.");
            return new byte[0];
        }
        return png;
    }

    private void recordProviderFailure(String fallbackMessage) {
        String providerDiag = portalProvider.lastDiagnostic();
        lastDiagnostic.set(providerDiag.isBlank() ? fallbackMessage : providerDiag);
    }

    private void persistRestoreTokenIfPresent() {
        portalProvider.currentRestoreToken().filter(t -> !t.isBlank()).ifPresent(token -> {
            try {
                saveRestoreToken(restoreTokenPath, token);
            } catch (IOException | IllegalArgumentException ignored) {
                // Best-effort restore_token persistence.
            }
        });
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

    private BridgeResult waylandResult(boolean ok, String action) {
        if (ok) {
            return new BridgeResult(true, "wayland-portal", "");
        }
        String providerDiag = portalProvider.lastDiagnostic();
        if (!providerDiag.isBlank()) {
            return new BridgeResult(false, "wayland-ydotool", providerDiag);
        }
        return new BridgeResult(false, "wayland-ydotool",
                "Wayland " + action + " dispatch failed; ensure ydotool (ydotoold) or XDG RemoteDesktop portal is available.");
    }

    static Path defaultRestoreTokenPath() {
        return McpRuntimePaths.applicationDataRoot().resolve("wayland-restore-token");
    }

    static String buildSessionOptions(String handleToken, @Nullable String restoreToken) {
        String safeHandle = escapeGVariantString(handleToken);
        if (restoreToken != null && !restoreToken.isBlank()) {
            String safeToken = escapeGVariantString(restoreToken);
            return "{'handle_token': <'" + safeHandle + "'>, 'session_handle_token': <'"
                    + safeHandle + "'>, 'restore_token': <'" + safeToken + "'>}";
        }
        return "{'handle_token': <'" + safeHandle + "'>, 'session_handle_token': <'" + safeHandle + "'>}";
    }

    static String escapeGVariantString(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < 0x20 || ch == 0x7F) {
                throw new IllegalArgumentException("GVariant string contains control characters.");
            }
        }
        return value.replace("\\", "\\\\").replace("'", "\\'");
    }

    static boolean hasPortalBusEnv(@Nullable Map<String, String> environment) {
        if (environment == null || environment.isEmpty()) {
            return false;
        }
        String dbus = environment.get("DBUS_SESSION_BUS_ADDRESS");
        if (dbus != null && !dbus.isBlank()) {
            return true;
        }
        String runtimeDir = environment.get("XDG_RUNTIME_DIR");
        return runtimeDir != null && !runtimeDir.isBlank();
    }

    static PipeWireCaptureResult captureFromDiscovery(
            WaylandPipeWireFrameSource.ScreenCastDiscovery discovery,
            Function<String, byte @Nullable []> pngCapturer) {
        String nodeId = discovery.nodeId();
        if (nodeId == null || !nodeId.matches("\\d+")) {
            return PipeWireCaptureResult.EMPTY;
        }
        byte[] png = pngCapturer.apply(nodeId);
        if (png == null || png.length == 0) {
            return PipeWireCaptureResult.EMPTY;
        }
        return new PipeWireCaptureResult(png, discovery.restoreToken());
    }

    static PipeWireCaptureResult captureWithDefaultPipeWire(Map<String, String> environment) {
        return captureWithDefaultPipeWire(environment, null);
    }

    static PipeWireCaptureResult captureWithDefaultPipeWire(
            Map<String, String> environment, @Nullable Path restoreTokenPath) {
        if (!hasPortalBusEnv(environment)) {
            return PipeWireCaptureResult.EMPTY;
        }
        try (WaylandPipeWireFrameSource source = WaylandPipeWireFrameSource.forEnvironment(
                null, restoreTokenPath, () -> {
                    throw new IllegalStateException("FrameSource fallback unused during PipeWire discovery");
                }, environment)) {
            return captureFromDiscovery(
                    source.discoverPortalStream(), WaylandPipeWireFrameSource::capturePipeWirePng);
        }
    }

    static final class SystemPortalProvider implements PortalProvider {
        private final McpProcessRunner processRunner;
        private final Path workingDirectory;
        private final Map<String, String> environment;
        private final PipeWirePortalBridge pipeWireBridge;
        private final ThreadLocal<@Nullable String> latestRestoreToken = new ThreadLocal<>();
        private final ThreadLocal<String> lastDiagnostic = ThreadLocal.withInitial(() -> "");
        private final ThreadLocal<String> lastCaptureBackend = ThreadLocal.withInitial(() -> "");

        SystemPortalProvider(McpProcessRunner processRunner, Path workingDirectory, Map<String, String> environment) {
            this(processRunner, workingDirectory, environment, (Path) null);
        }

        SystemPortalProvider(
                McpProcessRunner processRunner,
                Path workingDirectory,
                Map<String, String> environment,
                @Nullable Path restoreTokenPath) {
            this(processRunner, workingDirectory, environment,
                    env -> captureWithDefaultPipeWire(env, restoreTokenPath));
        }

        SystemPortalProvider(
                McpProcessRunner processRunner,
                Path workingDirectory,
                Map<String, String> environment,
                PipeWirePortalBridge pipeWireBridge) {
            this.processRunner = processRunner;
            this.workingDirectory = workingDirectory;
            this.environment = environment;
            this.pipeWireBridge = Objects.requireNonNull(pipeWireBridge, "pipeWireBridge");
        }

        @Override
        public boolean isWayland() {
            return isWaylandEnvironment(environment);
        }

        @Override
        public boolean remoteDesktopAvailable() {
            return WaylandRemoteDesktopInput.remoteDesktopAvailable(processRunner, workingDirectory, environment);
        }

        @Override
        public boolean libeiAvailable() {
            return WaylandRemoteDesktopInput.libeiAvailable(processRunner, workingDirectory, environment);
        }

        @Override
        public String lastDiagnostic() {
            String value = lastDiagnostic.get();
            return value == null ? "" : value;
        }

        @Override
        public String lastCaptureBackend() {
            String value = lastCaptureBackend.get();
            return value == null ? "" : value;
        }

        @Override
        public Optional<String> createScreenCastSession(@Nullable String restoreToken) {
            latestRestoreToken.remove();
            lastDiagnostic.set("");
            lastCaptureBackend.set("");
            String token = UUID.randomUUID().toString().replace("-", "");
            String options = buildSessionOptions(token, restoreToken);
            McpProcessRunner.ProcessResult res;
            WaylandPortalRequestWait.ResolvedSession resolved;
            try (WaylandPortalRequestWait.Subscription subscription = WaylandPortalRequestWait.subscribe(
                    processRunner, workingDirectory, environment)) {
                res = runQuiet(List.of(
                        "gdbus", "call", "--session",
                        "--dest", "org.freedesktop.portal.Desktop",
                        "--object-path", "/org/freedesktop/portal/desktop",
                        "--method", "org.freedesktop.portal.ScreenCast.CreateSession",
                        options));
                if (res.exitCode() != 0 || res.stdout().isBlank()) {
                    lastDiagnostic.set("XDG ScreenCast CreateSession failed (exit " + res.exitCode()
                            + "); async portal Response/PipeWire capture is unavailable.");
                    return Optional.empty();
                }
                resolved = WaylandPortalRequestWait.resolveSession(
                        processRunner, workingDirectory, environment, res.stdout(), COMMAND_TIMEOUT, subscription);
            }
            Optional<String> sessionHandle = resolved.handle();
            if (sessionHandle.isPresent()) {
                Matcher tokenMatcher = RESTORE_TOKEN_PATTERN.matcher(resolved.evidence());
                if (tokenMatcher.find()) {
                    latestRestoreToken.set(tokenMatcher.group(1));
                }
                return sessionHandle;
            }
            if (portalHandle(res.stdout(), "/request/").isPresent()) {
                lastDiagnostic.set("XDG ScreenCast CreateSession returned an async Request handle and the portal Response did not include a Session handle.");
            } else {
                lastDiagnostic.set("XDG ScreenCast CreateSession did not return an active Session handle.");
            }
            return Optional.empty();
        }

        @Override
        public Optional<String> currentRestoreToken() {
            return Optional.ofNullable(latestRestoreToken.get());
        }

        @Override
        public byte[] captureFramePng(String sessionHandle) {
            lastDiagnostic.set("");
            lastCaptureBackend.set("");
            if (sessionHandle == null || sessionHandle.isBlank()) {
                lastDiagnostic.set("Wayland ScreenCast session handle is missing.");
                return new byte[0];
            }
            byte[] pipeWirePng = captureViaPipeWire();
            if (pipeWirePng.length > 0) {
                lastCaptureBackend.set("pipewire");
                return pipeWirePng;
            }
            byte[] grimPng = captureViaGrim();
            if (grimPng.length > 0) {
                lastCaptureBackend.set("grim");
            }
            return grimPng;
        }

        private byte[] captureViaPipeWire() {
            String nodeId = environment.get("SHAFT_PIPEWIRE_NODE_ID");
            if (nodeId != null && nodeId.matches("\\d+")) {
                return WaylandPipeWireFrameSource.capturePipeWirePng(nodeId);
            }
            if (nodeId != null && !nodeId.isBlank()) {
                return new byte[0];
            }
            PipeWireCaptureResult discovered = pipeWireBridge.discoverAndCapture(environment);
            if (discovered == null) {
                return new byte[0];
            }
            byte[] png = discovered.png();
            String discoveredToken = discovered.restoreToken();
            if (png.length > 0 && discoveredToken != null && !discoveredToken.isBlank()) {
                latestRestoreToken.set(discoveredToken);
            }
            return png;
        }

        private byte[] captureViaGrim() {
            Path tmp = null;
            try {
                tmp = Files.createTempFile("shaft-wayland-", ".png");
                McpProcessRunner.ProcessResult res = runQuiet(List.of("grim", tmp.toString()));
                if (res.exitCode() == 0 && Files.isRegularFile(tmp)) {
                    return Files.readAllBytes(tmp);
                }
                lastDiagnostic.set("Wayland capture via grim failed (exit " + res.exitCode()
                        + "); wlroots compositor with grim or PipeWire portal capture is required.");
                return new byte[0];
            } catch (IOException ignored) {
                lastDiagnostic.set("Wayland capture via grim failed due to an I/O error.");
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
            lastDiagnostic.set("");
            if (WaylandRemoteDesktopInput.tryInject(
                    processRunner, workingDirectory, environment, action, payload)) {
                return true;
            }
            if ("click".equals(action)) {
                List<String> moveCmd = buildYdotoolCommand(action, payload);
                if (moveCmd.isEmpty() || runQuiet(moveCmd).exitCode() != 0) {
                    return false;
                }
                return runQuiet(List.of("ydotool", "click", "0xC0")).exitCode() == 0;
            }
            if ("hotkey".equals(action)) {
                Object keys = payload.get("keys");
                String rawKeys = keys == null ? "" : String.valueOf(keys);
                Optional<List<String>> translated = translateYdotoolKeyArgs(rawKeys);
                if (translated.isEmpty()) {
                    lastDiagnostic.set("Unmapped ydotool hotkey chord: " + rawKeys + ".");
                    return false;
                }
                List<String> command = new ArrayList<>(translated.get().size() + 2);
                command.add("ydotool");
                command.add("key");
                command.addAll(translated.get());
                return runQuiet(List.copyOf(command)).exitCode() == 0;
            }
            List<String> command = buildYdotoolCommand(action, payload);
            if (command.isEmpty()) {
                return false;
            }
            return runQuiet(command).exitCode() == 0;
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

    static Optional<String> portalHandle(String text, String marker) {
        if (text == null || marker == null || marker.isEmpty()) {
            return Optional.empty();
        }
        int from = 0;
        while (from < text.length()) {
            int markerAt = text.indexOf(marker, from);
            if (markerAt < 0) {
                return Optional.empty();
            }
            Optional<String> handle = handleAround(text, markerAt, marker.length());
            if (handle.isPresent()) {
                return handle;
            }
            from = markerAt + marker.length();
        }
        return Optional.empty();
    }

    private static Optional<String> handleAround(String text, int markerAt, int markerLength) {
        int start = markerAt;
        while (start > 0 && portalHandleChar(text.charAt(start - 1))) {
            start--;
        }
        int end = markerAt + markerLength;
        while (end < text.length() && portalHandleChar(text.charAt(end))) {
            end++;
        }
        if (start < markerAt && text.charAt(start) == '/' && end > markerAt + markerLength) {
            return Optional.of(text.substring(start, end));
        }
        return Optional.empty();
    }

    private static boolean portalHandleChar(char ch) {
        return !Character.isWhitespace(ch) && ch != '\'' && ch != '"' && ch != ',' && ch != ')';
    }
}
