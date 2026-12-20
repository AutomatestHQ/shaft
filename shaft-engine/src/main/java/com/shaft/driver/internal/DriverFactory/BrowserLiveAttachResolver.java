package com.shaft.driver.internal.DriverFactory;

import org.openqa.selenium.WebDriver;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves live browser attachment endpoints, persistent profile directories, and detach-only
 * lifecycle state for WebDriver sessions without probing {@code /json/version} (Chrome M144+).
 */
public final class BrowserLiveAttachResolver {
    /** Default timeout in milliseconds when waiting for interactive browser attach consent. */
    public static final int DEFAULT_ATTACH_CONSENT_TIMEOUT_MS = 15_000;
    /** Maximum allowed timeout in milliseconds when waiting for interactive browser attach consent. */
    public static final int MAX_ATTACH_CONSENT_TIMEOUT_MS = 300_000;

    private static final int MIN_PORT = 1;
    private static final int MAX_PORT = 65_535;
    private static final long MAX_ACTIVE_PORT_FILE_BYTES = 8_192L;
    private static final String ACTIVE_PORT_FILE_NAME = "DevToolsActivePort";
    private static final String DEVTOOLS_WS_PREFIX = "/devtools/";
    private static final Set<String> ALLOWED_CDP_SCHEMES = Set.of("ws", "wss", "http", "https");
    private static final Pattern PORT_PATTERN = Pattern.compile("^[1-9][0-9]{0,4}$");
    private static final Pattern PROFILE_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]+$");
    private static final Pattern IPV4_PATTERN = Pattern.compile(
            "^(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})$");
    private static final Pattern IPV6_LITERAL_PATTERN = Pattern.compile("^[0-9a-f:.]+$");
    private static final Set<PosixFilePermission> OWNER_ONLY_DIR_PERMISSIONS =
            PosixFilePermissions.fromString("rwx------");
    private static final Map<WebDriver, AttachMode> DRIVER_ATTACH_MODES =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private static final ThreadLocal<Path> PERSISTENT_USER_DATA_DIR = new ThreadLocal<>();
    private static final ThreadLocal<LiveCdpTarget> LIVE_CDP_TARGET = new ThreadLocal<>();

    /**
     * Thread-local live CDP attachment used while SHAFT connects to an operator-owned browser.
     *
     * @param mode              live attach mode
     * @param cdpEndpoint       validated CDP WebSocket or HTTP endpoint
     * @param debuggerAddress   Selenium {@code debuggerAddress} {@code host:port}
     */
    public record LiveCdpTarget(AttachMode mode, String cdpEndpoint, String debuggerAddress) {
    }

    private BrowserLiveAttachResolver() {
    }

    /**
     * Browser session ownership and attachment mode.
     */
    public enum AttachMode {
        /** SHAFT launches and owns the browser process (default). */
        LAUNCH,
        /** SHAFT attaches to an existing Chrome/Chromium browser discovered via {@code DevToolsActivePort}. */
        LIVE_CHROME_AUTO_CONNECT,
        /** SHAFT attaches to an existing browser through an explicit CDP endpoint URI. */
        LIVE_CDP_ENDPOINT,
        /** SHAFT launches a browser backed by an isolated persistent profile directory. */
        PERSISTENT_PROFILE;

        /**
         * Returns {@code true} when SHAFT attaches to a browser process it does not own and must
         * detach without quitting the browser.
         *
         * @return {@code true} for live attach modes, {@code false} for launched modes
         */
        public boolean isLive() {
            return this == LIVE_CHROME_AUTO_CONNECT || this == LIVE_CDP_ENDPOINT;
        }
    }

    /**
     * Parsed contents of a Chromium {@code DevToolsActivePort} file.
     *
     * @param port         TCP port in {@code 1..65535}
     * @param wsPath       DevTools WebSocket path beginning with {@code /devtools/}
     * @param webSocketUrl direct loopback WebSocket URL ({@code ws://127.0.0.1:<port><wsPath>})
     * @param sourceFile   path from which the file was read
     */
    public record DevToolsActivePort(int port, String wsPath, String webSocketUrl, Path sourceFile) {
        /**
         * Validates parsed {@code DevToolsActivePort} fields.
         */
        public DevToolsActivePort {
            if (port < MIN_PORT || port > MAX_PORT) {
                throw new IllegalArgumentException("DevToolsActivePort port out of range: " + port);
            }
            wsPath = validateWsPath(wsPath);
            Objects.requireNonNull(webSocketUrl, "webSocketUrl must not be null");
            if (webSocketUrl.isBlank()) {
                throw new IllegalArgumentException("webSocketUrl must not be blank");
            }
            Objects.requireNonNull(sourceFile, "sourceFile must not be null");
        }
    }

    /**
     * Parses a Chromium {@code DevToolsActivePort} file directly into a loopback WebSocket URL
     * without probing {@code /json/version}.
     *
     * @param activePortFile path to the {@code DevToolsActivePort} file
     * @return the validated {@link DevToolsActivePort}
     * @throws IOException              if the file is missing or unreadable
     * @throws IllegalArgumentException if the file contents or port/path are invalid
     */
    public static DevToolsActivePort parseDevToolsActivePort(Path activePortFile) throws IOException {
        Objects.requireNonNull(activePortFile, "activePortFile must not be null");
        if (!Files.isRegularFile(activePortFile)) {
            throw new NoSuchFileException("DevToolsActivePort file not found: " + activePortFile);
        }
        if (Files.size(activePortFile) > MAX_ACTIVE_PORT_FILE_BYTES) {
            throw new IllegalArgumentException("DevToolsActivePort file exceeds maximum allowed size: " + activePortFile);
        }
        String portLine;
        String wsPathLine;
        try (BufferedReader reader = Files.newBufferedReader(activePortFile, StandardCharsets.UTF_8)) {
            portLine = reader.readLine();
            wsPathLine = reader.readLine();
        }
        int port = parsePortLine(portLine);
        String wsPath = validateWsPath(wsPathLine);
        String webSocketUrl = "ws://127.0.0.1:" + port + wsPath;
        return new DevToolsActivePort(port, wsPath, webSocketUrl, activePortFile);
    }

    /**
     * Returns default OS-specific {@code DevToolsActivePort} candidate paths for the current host.
     *
     * @return ordered list of candidate {@code DevToolsActivePort} paths
     */
    public static List<Path> defaultDevToolsActivePortCandidates() {
        return defaultDevToolsActivePortCandidates(
                System.getProperty("os.name", ""),
                Path.of(System.getProperty("user.home", "")),
                System.getenv("LOCALAPPDATA"));
    }

    static List<Path> defaultDevToolsActivePortCandidates(String osName, Path userHome, String localAppData) {
        String normalizedOs = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (normalizedOs.contains("win")) {
            if (localAppData == null || localAppData.isBlank() || localAppData.indexOf('\0') >= 0) {
                return List.of();
            }
            return List.of(Path.of(localAppData, "Google", "Chrome", "User Data", ACTIVE_PORT_FILE_NAME));
        }
        if (userHome == null) {
            return List.of();
        }
        if (normalizedOs.contains("mac") || normalizedOs.contains("darwin")) {
            return List.of(userHome.resolve(
                    Path.of("Library", "Application Support", "Google", "Chrome", ACTIVE_PORT_FILE_NAME)));
        }
        return List.of(
                userHome.resolve(Path.of(".config", "google-chrome", ACTIVE_PORT_FILE_NAME)),
                userHome.resolve(Path.of(".config", "chromium", ACTIVE_PORT_FILE_NAME)),
                userHome.resolve(Path.of(".config", "microsoft-edge", ACTIVE_PORT_FILE_NAME)));
    }

    /**
     * Resolves the {@code DevToolsActivePort} path inside an explicit browser user data directory.
     *
     * @param userDataDir browser user data directory path
     * @return path to {@code <userDataDir>/DevToolsActivePort}
     * @throws IllegalArgumentException if {@code userDataDir} is null, blank, or contains NUL bytes
     */
    public static Path resolveActivePortFile(String userDataDir) {
        if (userDataDir == null || userDataDir.isBlank()) {
            throw new IllegalArgumentException("userDataDir must not be null or blank");
        }
        if (userDataDir.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("userDataDir must not contain NUL bytes");
        }
        return Path.of(userDataDir).resolve(ACTIVE_PORT_FILE_NAME);
    }

    /**
     * Discovers and parses a {@code DevToolsActivePort} file from an explicit {@code userDataDir}
     * when provided, or from default OS candidate locations otherwise.
     *
     * @param userDataDir optional explicit browser user data directory override
     * @return parsed active port when found, or {@link Optional#empty()} when no file exists
     * @throws IOException              if an existing candidate file cannot be read
     * @throws IllegalArgumentException if {@code userDataDir} contains NUL bytes or a found file is malformed
     */
    public static Optional<DevToolsActivePort> discoverDevToolsActivePort(String userDataDir) throws IOException {
        if (userDataDir != null && !userDataDir.isBlank()) {
            Path candidate = resolveActivePortFile(userDataDir);
            return Files.isRegularFile(candidate)
                    ? Optional.of(parseDevToolsActivePort(candidate))
                    : Optional.empty();
        }
        for (Path candidate : defaultDevToolsActivePortCandidates()) {
            if (Files.isRegularFile(candidate)) {
                return Optional.of(parseDevToolsActivePort(candidate));
            }
        }
        return Optional.empty();
    }

    /**
     * Validates a CDP endpoint URI, allowing only {@code ws}, {@code wss}, {@code http}, or
     * {@code https} schemes with a non-empty host. Non-loopback hosts are rejected unless
     * {@code allowNonLoopback} is {@code true}.
     *
     * @param endpoint         endpoint URI string
     * @param allowNonLoopback whether non-loopback hosts are explicitly permitted
     * @return validated {@link URI}
     * @throws IllegalArgumentException if the endpoint is malformed, uses a disallowed scheme,
     *                                  lacks a host, or targets a non-loopback host without opt-in
     */
    public static URI validateCdpEndpoint(String endpoint, boolean allowNonLoopback) {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("CDP endpoint must not be null or blank");
        }
        if (containsControlOrWhitespace(endpoint)) {
            throw new IllegalArgumentException("CDP endpoint must not contain whitespace or control characters");
        }
        URI uri = parseCdpUri(endpoint);
        String scheme = requireAllowedCdpScheme(uri.getScheme());
        String host = requireCdpHost(uri.getHost());
        validateCdpPort(uri.getPort());
        if (!allowNonLoopback && !isLoopbackHost(host)) {
            throw new IllegalArgumentException(
                    "Non-loopback CDP endpoint is not allowed unless explicitly enabled: "
                            + scheme + "://" + host);
        }
        return uri;
    }

    private static URI parseCdpUri(String endpoint) {
        try {
            return new URI(endpoint);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Malformed CDP endpoint URI", e);
        }
    }

    private static String requireAllowedCdpScheme(String scheme) {
        if (scheme == null) {
            throw new IllegalArgumentException("CDP endpoint scheme must be one of ws, wss, http, https");
        }
        String normalized = scheme.toLowerCase(Locale.ROOT);
        if (!ALLOWED_CDP_SCHEMES.contains(normalized)) {
            throw new IllegalArgumentException("CDP endpoint scheme must be one of ws, wss, http, https");
        }
        return normalized;
    }

    private static String requireCdpHost(String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("CDP endpoint must include a non-empty host");
        }
        return host;
    }

    private static void validateCdpPort(int port) {
        if (port != -1 && (port < MIN_PORT || port > MAX_PORT)) {
            throw new IllegalArgumentException("CDP endpoint port out of range: " + port);
        }
    }

    /**
     * Resolves and creates {@code ~/.shaft/browser-profiles/<profileName>} with owner-only
     * {@code 0700} POSIX permissions when supported by the filesystem.
     *
     * @param profileName strict profile name matching {@code [A-Za-z0-9._-]+} without {@code ..}
     * @return normalized path to the persistent profile directory
     * @throws IOException              if the directory cannot be created or secured
     * @throws IllegalArgumentException if {@code profileName} fails validation
     */
    public static Path resolvePersistentProfileDir(String profileName) throws IOException {
        String userHome = System.getProperty("user.home", "");
        if (userHome == null || userHome.isBlank()) {
            throw new IllegalStateException("System property 'user.home' is not set");
        }
        return resolvePersistentProfileDir(Path.of(userHome, ".shaft", "browser-profiles"), profileName);
    }

    static Path resolvePersistentProfileDir(Path baseDir, String profileName) throws IOException {
        Objects.requireNonNull(baseDir, "baseDir must not be null");
        validateProfileName(profileName);
        Path normalizedBase = baseDir.toAbsolutePath().normalize();
        Path profileDir = normalizedBase.resolve(profileName).normalize();
        if (!normalizedBase.equals(profileDir.getParent())) {
            throw new IllegalArgumentException("Profile directory escapes base directory: " + profileName);
        }
        createOwnerOnlyDirectory(normalizedBase);
        createOwnerOnlyDirectory(profileDir);
        return profileDir;
    }

    /**
     * Validates an attach-consent timeout value in milliseconds.
     *
     * @param timeoutMs timeout in milliseconds; must be in {@code 1..MAX_ATTACH_CONSENT_TIMEOUT_MS}
     * @return the validated timeout in milliseconds
     * @throws IllegalArgumentException if {@code timeoutMs} is non-positive or exceeds the maximum bound
     */
    public static int validateAttachConsentTimeoutMs(int timeoutMs) {
        if (timeoutMs <= 0 || timeoutMs > MAX_ATTACH_CONSENT_TIMEOUT_MS) {
            throw new IllegalArgumentException(
                    "attachConsentTimeoutMs must be between 1 and " + MAX_ATTACH_CONSENT_TIMEOUT_MS
                            + ", got: " + timeoutMs);
        }
        return timeoutMs;
    }

    /**
     * Records the attachment mode for a WebDriver instance. Passing {@code null} or
     * {@link AttachMode#LAUNCH} removes any tracked entry.
     *
     * @param driver WebDriver instance (must not be {@code null})
     * @param mode   attachment mode to associate with {@code driver}
     */
    public static void markAttachMode(WebDriver driver, AttachMode mode) {
        Objects.requireNonNull(driver, "driver must not be null");
        if (mode == null || mode == AttachMode.LAUNCH) {
            DRIVER_ATTACH_MODES.remove(driver);
        } else {
            DRIVER_ATTACH_MODES.put(driver, mode);
        }
    }

    /**
     * Returns the recorded attachment mode for {@code driver}, defaulting to {@link AttachMode#LAUNCH}.
     *
     * @param driver WebDriver instance, or {@code null}
     * @return tracked {@link AttachMode}, or {@link AttachMode#LAUNCH} when absent
     */
    public static AttachMode getAttachMode(WebDriver driver) {
        if (driver == null) {
            return AttachMode.LAUNCH;
        }
        AttachMode mode = DRIVER_ATTACH_MODES.get(driver);
        return mode == null ? AttachMode.LAUNCH : mode;
    }

    /**
     * Returns {@code true} when {@code driver} is marked with a live attach mode and must not be
     * quit by SHAFT teardown.
     *
     * @param driver WebDriver instance, or {@code null}
     * @return {@code true} when {@link #getAttachMode(WebDriver)} is live
     */
    public static boolean isLiveAttached(WebDriver driver) {
        return getAttachMode(driver).isLive();
    }

    /**
     * Removes any tracked attachment mode entry for {@code driver}. Safe to call with {@code null}.
     *
     * @param driver WebDriver instance, or {@code null}
     */
    public static void clearAttachMode(WebDriver driver) {
        if (driver != null) {
            DRIVER_ATTACH_MODES.remove(driver);
        }
    }

    static int trackedDriverCount() {
        return DRIVER_ATTACH_MODES.size();
    }

    private static int parsePortLine(String portLine) {
        if (portLine == null || !PORT_PATTERN.matcher(portLine).matches()) {
            throw new IllegalArgumentException("Invalid DevToolsActivePort port line");
        }
        int port = Integer.parseInt(portLine);
        if (port < MIN_PORT || port > MAX_PORT) {
            throw new IllegalArgumentException("DevToolsActivePort port out of range: " + port);
        }
        return port;
    }

    private static String validateWsPath(String wsPath) {
        if (wsPath == null || !wsPath.startsWith(DEVTOOLS_WS_PREFIX)
                || wsPath.length() <= DEVTOOLS_WS_PREFIX.length()) {
            throw new IllegalArgumentException("DevToolsActivePort wsPath must start with /devtools/");
        }
        if (containsControlOrWhitespace(wsPath)
                || wsPath.indexOf('\\') >= 0
                || wsPath.contains("://")
                || wsPath.indexOf('?') >= 0
                || wsPath.indexOf('#') >= 0
                || wsPath.contains("..")) {
            throw new IllegalArgumentException("DevToolsActivePort wsPath contains disallowed characters");
        }
        return wsPath;
    }

    private static void validateProfileName(String profileName) {
        if (profileName == null || profileName.isEmpty()
                || !PROFILE_NAME_PATTERN.matcher(profileName).matches()
                || ".".equals(profileName)
                || profileName.contains("..")) {
            throw new IllegalArgumentException("Invalid persistent profile name");
        }
    }

    private static void createOwnerOnlyDirectory(Path dir) throws IOException {
        boolean supportsPosix = dir.getFileSystem().supportedFileAttributeViews().contains("posix");
        if (supportsPosix) {
            try {
                Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(OWNER_ONLY_DIR_PERMISSIONS));
                Files.setPosixFilePermissions(dir, OWNER_ONLY_DIR_PERMISSIONS);
                return;
            } catch (UnsupportedOperationException ignored) {
                // Fall back to plain directory creation on non-POSIX filesystems.
            }
        }
        Files.createDirectories(dir);
    }

    private static boolean containsControlOrWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch <= 0x20 || ch == 0x7F || Character.isWhitespace(ch)) {
                return true;
            }
        }
        return false;
    }

    static boolean isLoopbackHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String normalized = stripIpv6Brackets(host.toLowerCase(Locale.ROOT));
        if ("localhost".equals(normalized)) {
            return true;
        }
        Matcher ipv4Matcher = IPV4_PATTERN.matcher(normalized);
        if (ipv4Matcher.matches()) {
            return isLoopbackIpv4(ipv4Matcher);
        }
        return isLoopbackIpv6(normalized);
    }

    private static String stripIpv6Brackets(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static boolean isLoopbackIpv6(String normalized) {
        if (normalized.indexOf(':') < 0 || !IPV6_LITERAL_PATTERN.matcher(normalized).matches()) {
            return false;
        }
        if (!hasValidMappedIpv4Tail(normalized)) {
            return false;
        }
        try {
            return InetAddress.getByName(normalized).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private static boolean hasValidMappedIpv4Tail(String normalized) {
        int lastColon = normalized.lastIndexOf(':');
        String tail = normalized.substring(lastColon + 1);
        if (tail.indexOf('.') < 0) {
            return true;
        }
        Matcher mappedIpv4 = IPV4_PATTERN.matcher(tail);
        return mappedIpv4.matches() && isLoopbackIpv4(mappedIpv4);
    }

    /**
     * Runs {@code action} with a thread-local Chromium {@code --user-data-dir} override so
     * concurrent session launches never race on a JVM-global system property.
     *
     * @param userDataDir validated persistent profile directory
     * @param action      browser launch action executed on the current thread
     */
    public static void withPersistentUserDataDir(Path userDataDir, Runnable action) {
        Objects.requireNonNull(userDataDir, "userDataDir must not be null");
        Objects.requireNonNull(action, "action must not be null");
        Path previous = PERSISTENT_USER_DATA_DIR.get();
        PERSISTENT_USER_DATA_DIR.set(userDataDir);
        try {
            action.run();
        } finally {
            if (previous == null) {
                PERSISTENT_USER_DATA_DIR.remove();
            } else {
                PERSISTENT_USER_DATA_DIR.set(previous);
            }
        }
    }

    /**
     * Returns the current thread's persistent Chromium {@code --user-data-dir} override, if any.
     *
     * @return the override path or {@code null} when unset
     */
    public static Path currentPersistentUserDataDir() {
        return PERSISTENT_USER_DATA_DIR.get();
    }

    /**
     * Runs {@code action} with a thread-local live CDP endpoint so Playwright {@code connectOverCDP}
     * and Selenium {@code debuggerAddress} attach without launching a new browser process.
     */
    public static void withLiveCdp(AttachMode mode, String cdpEndpoint, Runnable action) {
        Objects.requireNonNull(mode, "mode must not be null");
        Objects.requireNonNull(cdpEndpoint, "cdpEndpoint must not be null");
        Objects.requireNonNull(action, "action must not be null");
        if (!mode.isLive()) {
            throw new IllegalArgumentException("withLiveCdp requires a live attach mode, got: " + mode);
        }
        LiveCdpTarget previous = LIVE_CDP_TARGET.get();
        LIVE_CDP_TARGET.set(new LiveCdpTarget(mode, cdpEndpoint.trim(), debuggerAddressFromEndpoint(cdpEndpoint)));
        try {
            action.run();
        } finally {
            if (previous == null) {
                LIVE_CDP_TARGET.remove();
            } else {
                LIVE_CDP_TARGET.set(previous);
            }
        }
    }

    /** Returns the current thread live CDP target, or {@code null} when SHAFT owns the browser. */
    public static LiveCdpTarget currentLiveCdpTarget() {
        return LIVE_CDP_TARGET.get();
    }

    /** Returns the current live CDP endpoint, or {@code null} when unset. */
    public static String currentLiveCdpEndpoint() {
        LiveCdpTarget target = LIVE_CDP_TARGET.get();
        return target == null ? null : target.cdpEndpoint();
    }

    /** Returns the current Selenium {@code debuggerAddress}, or {@code null} when unset. */
    public static String currentLiveDebuggerAddress() {
        LiveCdpTarget target = LIVE_CDP_TARGET.get();
        return target == null ? null : target.debuggerAddress();
    }

    /** Returns the current live attach mode, or {@link AttachMode#LAUNCH} when unset. */
    public static AttachMode currentLiveAttachMode() {
        LiveCdpTarget target = LIVE_CDP_TARGET.get();
        return target == null ? AttachMode.LAUNCH : target.mode();
    }

    static String debuggerAddressFromEndpoint(String endpoint) {
        URI uri = URI.create(endpoint.trim());
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("CDP endpoint must include a host: " + endpoint);
        }
        int port = uri.getPort();
        if (port < 0) {
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            port = ("wss".equals(scheme) || "https".equals(scheme)) ? 443 : 80;
        }
        return host + ":" + port;
    }

    private static boolean isLoopbackIpv4(Matcher matcher) {
        int first = Integer.parseInt(matcher.group(1));
        for (int group = 1; group <= 4; group++) {
            int octet = Integer.parseInt(matcher.group(group));
            if (octet > 255) {
                return false;
            }
        }
        return first == 127;
    }
}
