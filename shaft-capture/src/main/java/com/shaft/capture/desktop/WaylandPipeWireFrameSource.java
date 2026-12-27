package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wayland ScreenCast PipeWire frame source preferring PipeWire portal node capture
 * ({@code gst-launch-1.0 pipewiresrc}) with automatic {@code xdg-desktop-portal} ScreenCast
 * {@code CreateSession}/{@code SelectSources}/{@code Start} {@code node_id} discovery over a
 * retained persistent D-Bus Unix-socket connection, persisting the portal {@code restore_token}
 * with owner-only {@code 0600} permissions in a {@code 0700} dir.
 */
public final class WaylandPipeWireFrameSource implements DesktopFrameCapturer.FrameSource, AutoCloseable {
    private static final Logger LOG = Logger.getLogger(WaylandPipeWireFrameSource.class.getName());
    private static final Pattern VALID_TOKEN = Pattern.compile("^[A-Za-z0-9._:+/=-]{1,1024}$");
    private static final Pattern SESSION_HANDLE_PATTERN =
            Pattern.compile("(/org/freedesktop/portal/desktop/session/[A-Za-z0-9_/-]+)");
    private static final Pattern STREAM_NODE_ID_PATTERN =
            Pattern.compile("streams['\"]?\\s*[:=,]?\\s*<?\\[\\s*\\((?:uint32\\s+)?(\\d+)");
    private static final Pattern RESTORE_TOKEN_EXTRACT =
            Pattern.compile("restore_token['\"]?\\s*[:=,]\\s*[<'\"]*([A-Za-z0-9._:+/=-]{1,1024})(?![A-Za-z0-9._:+/=-])");
    private static final long MAX_PNG_BYTES = 32L * 1024L * 1024L;
    private static final long MAX_TOKEN_BYTES = 4_096L;
    private static final long DEFAULT_DISCOVERY_BACKOFF_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final Set<PosixFilePermission> OWNER_RW = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
    private static final Set<PosixFilePermission> OWNER_RWX = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);

    /**
     * Outcome of an automatic {@code xdg-desktop-portal} ScreenCast discovery handshake.
     *
     * @param sessionHandle active ScreenCast session object path
     * @param nodeId discovered PipeWire stream {@code node_id}, or {@code null}
     * @param restoreToken newly minted {@code restore_token}, or {@code null}
     * @param pipeWireRemoteOpened whether an SCM_RIGHTS PipeWire remote FD was opened
     *     (always {@code false} on pure-JDK sockets without {@code NEGOTIATE_UNIX_FD})
     */
    public record ScreenCastDiscovery(
            @Nullable String sessionHandle,
            @Nullable String nodeId,
            @Nullable String restoreToken,
            boolean pipeWireRemoteOpened) {
    }

    @FunctionalInterface
    interface PipeWirePngCapturer {
        byte[] capture(String nodeId);
    }

    private final @Nullable String pipeWireNodeId;
    private final @Nullable Path restoreTokenFile;
    private final DesktopFrameCapturer.FrameSource fallback;
    private final Supplier<@Nullable PortalDbusClient> dbusClientFactory;
    private final PipeWirePngCapturer pngCapturer;
    private final long discoveryBackoffNanos;
    private final AtomicLong lastCaptureNanos = new AtomicLong(-1L);
    private final Object sessionLock = new Object();
    private @Nullable PortalDbusClient retainedDbus;
    private volatile @Nullable String discoveredNodeId;
    private volatile long nextDiscoveryAllowedNanos;
    private volatile String activeBackend = "fallback";

    /** Creates a PipeWire source reading optional node id from {@code SHAFT_PIPEWIRE_NODE_ID}. */
    public WaylandPipeWireFrameSource() {
        this(System.getenv("SHAFT_PIPEWIRE_NODE_ID"), defaultRestoreTokenPath(), new RobotFrameSource());
    }

    /**
     * Creates a PipeWire frame source with explicit node id, restore token file, and fallback.
     *
     * @param pipeWireNodeId PipeWire ScreenCast node identifier, or {@code null}
     * @param restoreTokenFile path used to persist the portal restore token, or {@code null}
     * @param fallback fallback frame source when PipeWire capture is unavailable
     */
    public WaylandPipeWireFrameSource(
            @Nullable String pipeWireNodeId,
            @Nullable Path restoreTokenFile,
            DesktopFrameCapturer.FrameSource fallback) {
        this(pipeWireNodeId, restoreTokenFile, fallback,
                PortalDbusClient::connectDefault, WaylandPipeWireFrameSource::capturePipeWirePng,
                DEFAULT_DISCOVERY_BACKOFF_NANOS);
    }

    /**
     * Creates a PipeWire frame source whose D-Bus session bus lookup reads {@code environment}
     * instead of the process-wide environment map.
     *
     * @param pipeWireNodeId PipeWire ScreenCast node identifier, or {@code null}
     * @param restoreTokenFile path used to persist the portal restore token, or {@code null}
     * @param fallback fallback frame source when PipeWire capture is unavailable
     * @param environment environment map providing D-Bus session bus variables, or {@code null}
     * @return configured PipeWire frame source
     */
    public static WaylandPipeWireFrameSource forEnvironment(
            @Nullable String pipeWireNodeId,
            @Nullable Path restoreTokenFile,
            DesktopFrameCapturer.FrameSource fallback,
            @Nullable Map<String, String> environment) {
        Map<String, String> dbusEnv = snapshotDbusEnv(environment);
        return new WaylandPipeWireFrameSource(
                pipeWireNodeId,
                restoreTokenFile,
                fallback,
                () -> PortalDbusClient.connectForEnvironment(dbusEnv),
                WaylandPipeWireFrameSource::capturePipeWirePng,
                DEFAULT_DISCOVERY_BACKOFF_NANOS);
    }

    private static Map<String, String> snapshotDbusEnv(@Nullable Map<String, String> environment) {
        if (environment == null || environment.isEmpty()) {
            return Map.of();
        }
        Map<String, String> copy = new LinkedHashMap<>();
        String busAddr = environment.get("DBUS_SESSION_BUS_ADDRESS");
        if (busAddr != null) {
            copy.put("DBUS_SESSION_BUS_ADDRESS", busAddr);
        }
        String xdgRuntime = environment.get("XDG_RUNTIME_DIR");
        if (xdgRuntime != null) {
            copy.put("XDG_RUNTIME_DIR", xdgRuntime);
        }
        return Map.copyOf(copy);
    }

    WaylandPipeWireFrameSource(
            @Nullable String pipeWireNodeId,
            @Nullable Path restoreTokenFile,
            DesktopFrameCapturer.FrameSource fallback,
            Supplier<@Nullable PortalDbusClient> dbusClientFactory,
            PipeWirePngCapturer pngCapturer,
            long discoveryBackoffNanos) {
        this.pipeWireNodeId = pipeWireNodeId;
        this.restoreTokenFile = restoreTokenFile;
        this.fallback = fallback;
        this.dbusClientFactory = dbusClientFactory;
        this.pngCapturer = pngCapturer;
        this.discoveryBackoffNanos = Math.max(0L, discoveryBackoffNanos);
    }

    /** Returns {@code true} when running in a Wayland session. */
    public static boolean isWaylandSession() {
        return isWaylandEnv(System.getenv("WAYLAND_DISPLAY"), System.getenv("XDG_SESSION_TYPE"));
    }

    static boolean isWaylandEnv(@Nullable String waylandDisplay, @Nullable String sessionType) {
        return (waylandDisplay != null && !waylandDisplay.isBlank()) || "wayland".equalsIgnoreCase(sessionType);
    }

    /** Returns the backend used on the most recent capture. */
    public String backendName() {
        return activeBackend;
    }

    /** Returns the duration of the most recent capture in nanoseconds, or {@code -1}. */
    public long lastCaptureNanos() {
        return lastCaptureNanos.get();
    }

    /**
     * Persists a portal {@code restore_token} with owner-only {@code 0600} POSIX permissions
     * inside an owner-only {@code 0700} parent directory.
     *
     * @param token opaque portal restore token
     * @throws IOException when writing fails
     */
    public void persistRestoreToken(String token) throws IOException {
        if (restoreTokenFile == null || token == null || token.isBlank()) {
            return;
        }
        String trimmed = validateTokenText(token);
        Path dir = prepareTokenDirectory(restoreTokenFile);
        writeTokenAtomically(dir, restoreTokenFile, trimmed);
    }

    private static String validateTokenText(String token) throws IOException {
        String trimmed = token.trim();
        if (!VALID_TOKEN.matcher(trimmed).matches()) {
            throw new IOException("Invalid restore_token format.");
        }
        return trimmed;
    }

    private static Path prepareTokenDirectory(Path target) throws IOException {
        if (Files.isSymbolicLink(target)) {
            throw new IOException("Refusing to overwrite symlink restore_token target.");
        }
        Path parent = target.toAbsolutePath().getParent();
        Path dir = parent == null ? Path.of(".") : parent;
        if (Files.isSymbolicLink(dir)) {
            throw new IOException("Refusing to write restore_token inside symlink directory.");
        }
        boolean existed = Files.exists(dir, LinkOption.NOFOLLOW_LINKS);
        createOwnerOnlyDirectory(dir);
        if (!existed) {
            setOwnerOnlyDirPermsQuietly(dir);
        }
        return dir;
    }

    private static void createOwnerOnlyDirectory(Path dir) throws IOException {
        try {
            Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(OWNER_RWX));
        } catch (UnsupportedOperationException ignored) {
            Files.createDirectories(dir);
        }
    }

    private static void setOwnerOnlyDirPermsQuietly(Path dir) {
        try {
            Files.setPosixFilePermissions(dir, OWNER_RWX);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best-effort on non-POSIX filesystems.
        }
    }

    private static void writeTokenAtomically(Path dir, Path target, String trimmed) throws IOException {
        Path tmp = createPrivateTempToken(dir);
        try {
            Files.writeString(tmp, trimmed, StandardCharsets.UTF_8);
            moveTokenReplacing(tmp, target);
        } finally {
            deleteTempQuietly(tmp);
        }
    }

    private static Path createPrivateTempToken(Path dir) throws IOException {
        try {
            return Files.createTempFile(dir, ".pw-token-", ".tmp", PosixFilePermissions.asFileAttribute(OWNER_RW));
        } catch (UnsupportedOperationException ignored) {
            return Files.createTempFile(dir, ".pw-token-", ".tmp");
        }
    }

    private static Path createPrivateTempPng() throws IOException {
        try {
            return Files.createTempFile("shaft-pw-", ".png", PosixFilePermissions.asFileAttribute(OWNER_RW));
        } catch (UnsupportedOperationException ignored) {
            return Files.createTempFile("shaft-pw-", ".png");
        }
    }

    private static void moveTokenReplacing(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Loads a previously persisted portal {@code restore_token}, or {@code null} if absent.
     *
     * @return stored token or {@code null}
     */
    public @Nullable String loadRestoreToken() {
        if (restoreTokenFile == null || Files.isSymbolicLink(restoreTokenFile)
                || !Files.isRegularFile(restoreTokenFile, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        Path parent = restoreTokenFile.toAbsolutePath().getParent();
        if (parent != null && Files.isSymbolicLink(parent)) {
            return null;
        }
        try (var in = Files.newInputStream(restoreTokenFile, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes((int) MAX_TOKEN_BYTES + 1);
            if (bytes.length > MAX_TOKEN_BYTES) {
                return null;
            }
            String raw = new String(bytes, StandardCharsets.UTF_8).trim();
            return VALID_TOKEN.matcher(raw).matches() ? raw : null;
        } catch (IOException ex) {
            LOG.fine("Failed to read restore_token: " + ex.getMessage());
            return null;
        }
    }

    /**
     * Captures one PNG frame directly from a PipeWire ScreenCast node via GStreamer {@code pipewiresrc}.
     *
     * @param nodeId numeric PipeWire node id
     * @return PNG bytes, or empty array when unavailable
     */
    public static byte[] capturePipeWirePng(@Nullable String nodeId) {
        if (nodeId == null || !nodeId.matches("\\d+")) {
            return new byte[0];
        }
        long numericNodeId;
        try {
            numericNodeId = Long.parseLong(nodeId);
        } catch (NumberFormatException ex) {
            return new byte[0];
        }
        Path tmp = null;
        try {
            tmp = createPrivateTempPng();
            return runGstCapture(numericNodeId, tmp);
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new byte[0];
        } finally {
            deleteTempQuietly(tmp);
        }
    }

    private static byte[] runGstCapture(long numericNodeId, Path tmp) throws IOException, InterruptedException {
        String pathProp = "path=".concat(Long.toString(numericNodeId));
        Process proc = new ProcessBuilder(
                "gst-launch-1.0", "-q",
                "pipewiresrc", pathProp, "num-buffers=1",
                "!", "videoconvert", "!", "pngenc", "!", "fdsink", "fd=1")
                .redirectOutput(ProcessBuilder.Redirect.to(tmp.toFile()))
                .start();
        return collectProcessPng(proc, numericNodeId, tmp, 5_000L);
    }

    static byte[] collectProcessPng(Process proc, long numericNodeId, Path tmp, long timeoutMillis)
            throws IOException, InterruptedException {
        Thread errThread = Thread.ofVirtual().start(() -> drainQuietly(proc.getErrorStream()));
        try {
            if (!proc.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly();
                proc.waitFor(250L, TimeUnit.MILLISECONDS);
                errThread.interrupt();
                LOG.fine("PipeWire gst-launch timed out for node " + numericNodeId);
                return new byte[0];
            }
            errThread.join(1_000L);
            if (proc.exitValue() != 0 || !Files.isRegularFile(tmp, LinkOption.NOFOLLOW_LINKS)) {
                return new byte[0];
            }
            return readBoundedPng(tmp);
        } finally {
            errThread.interrupt();
            closeProcessStreams(proc);
        }
    }

    private static byte[] readBoundedPng(Path tmp) throws IOException {
        try (var in = Files.newInputStream(tmp, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes((int) MAX_PNG_BYTES + 1);
            return (bytes.length == 0 || bytes.length > MAX_PNG_BYTES) ? new byte[0] : bytes;
        }
    }

    private static void closeProcessStreams(Process proc) {
        if (proc.isAlive()) {
            proc.destroyForcibly();
        }
        for (var stream : List.<java.io.Closeable>of(proc.getInputStream(), proc.getOutputStream(), proc.getErrorStream())) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // Best-effort stream cleanup.
            }
        }
    }

    static void deleteTempQuietly(@Nullable Path tmp) {
        if (tmp == null) {
            return;
        }
        try {
            Files.deleteIfExists(tmp);
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }

    /**
     * Performs automatic {@code xdg-desktop-portal} ScreenCast {@code CreateSession},
     * {@code SelectSources}, and {@code Start} discovery on a retained persistent D-Bus
     * session-bus connection, keeping the session alive until {@link #close()} or session reset
     * and persisting any returned {@code restore_token} with {@code 0600} permissions.
     *
     * @return discovery outcome containing the PipeWire {@code node_id} when available
     */
    public ScreenCastDiscovery discoverPortalStream() {
        synchronized (sessionLock) {
            closeRetainedSessionLocked();
            PortalDbusClient dbus = dbusClientFactory.get();
            if (dbus == null) {
                return new ScreenCastDiscovery(null, null, null, false);
            }
            try {
                ScreenCastDiscovery result = runScreenCastHandshake(dbus);
                if (result.nodeId() != null) {
                    this.retainedDbus = dbus;
                    this.discoveredNodeId = result.nodeId();
                    return result;
                }
                closeDbusQuietly(dbus);
                return result;
            } catch (IOException ex) {
                closeDbusQuietly(dbus);
                LOG.fine("Wayland ScreenCast D-Bus handshake failed: " + ex.getMessage());
                return new ScreenCastDiscovery(null, null, null, false);
            }
        }
    }

    private ScreenCastDiscovery runScreenCastHandshake(PortalDbusClient dbus) throws IOException {
        String existingToken = loadRestoreToken();
        String handle = "shaft" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Map<String, PortalDbusClient.Variant> createOpts = new LinkedHashMap<>();
        createOpts.put("handle_token", PortalDbusClient.Variant.str(handle + "c"));
        createOpts.put("session_handle_token", PortalDbusClient.Variant.str(handle));
        PortalDbusClient.PortalResponse created = dbus.callPortalRequest(
                PortalDbusClient.SCREENCAST_IFACE, "CreateSession", "a{sv}",
                PortalDbusClient.encodeDict(createOpts));
        String session = created.sessionHandle();
        if (created.code() != 0 || session == null) {
            return new ScreenCastDiscovery(null, null, null, false);
        }
        Map<String, PortalDbusClient.Variant> selectOpts = buildSelectSourcesMap(handle, existingToken);
        PortalDbusClient.PortalResponse selected = dbus.callPortalRequest(
                PortalDbusClient.SCREENCAST_IFACE, "SelectSources", "oa{sv}",
                PortalDbusClient.encodeObjectAndDict(session, selectOpts));
        if (selected.code() != 0) {
            return new ScreenCastDiscovery(session, null, null, false);
        }
        PortalDbusClient.PortalResponse started = dbus.callPortalRequest(
                PortalDbusClient.SCREENCAST_IFACE, "Start", "osa{sv}",
                PortalDbusClient.encodeStartArgs(session, "",
                        Map.of("handle_token", PortalDbusClient.Variant.str(handle + "st"))));
        if (started.code() != 0) {
            return new ScreenCastDiscovery(session, null, null, false);
        }
        Integer streamNode = started.streamNodeId();
        String nodeId = streamNode == null ? null : Integer.toUnsignedString(streamNode);
        String mintedToken = sanitizeToken(started.restoreToken());
        persistMintedTokenQuietly(mintedToken);
        // Pure-JDK UnixDomainSocketAddress does not negotiate SCM_RIGHTS FD passing; report false honestly.
        return new ScreenCastDiscovery(session, nodeId, mintedToken, false);
    }

    static Map<String, PortalDbusClient.Variant> buildSelectSourcesMap(String handle, @Nullable String restoreToken) {
        Map<String, PortalDbusClient.Variant> opts = new LinkedHashMap<>();
        opts.put("handle_token", PortalDbusClient.Variant.str(handle + "s"));
        opts.put("types", PortalDbusClient.Variant.uint32(1));
        opts.put("persist_mode", PortalDbusClient.Variant.uint32(2));
        if (restoreToken != null && VALID_TOKEN.matcher(restoreToken).matches()) {
            opts.put("restore_token", PortalDbusClient.Variant.str(restoreToken));
        }
        return opts;
    }

    static @Nullable String parseSessionHandle(@Nullable String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        Matcher m = SESSION_HANDLE_PATTERN.matcher(output);
        return m.find() ? m.group(1) : null;
    }

    /**
     * Extracts a PipeWire stream {@code node_id} from a portal {@code ScreenCast.Start} response.
     *
     * @param output raw GVariant response text
     * @return numeric node id, or {@code null} when absent
     */
    public static @Nullable String parseStartNodeId(@Nullable String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        Matcher m = STREAM_NODE_ID_PATTERN.matcher(output);
        return m.find() ? m.group(1) : null;
    }

    /**
     * Extracts a ScreenCast {@code restore_token} from a portal response.
     *
     * @param output raw GVariant response text
     * @return validated restore token, or {@code null}
     */
    public static @Nullable String parseRestoreToken(@Nullable String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        Matcher m = RESTORE_TOKEN_EXTRACT.matcher(output);
        return m.find() ? sanitizeToken(m.group(1)) : null;
    }

    private static @Nullable String sanitizeToken(@Nullable String candidate) {
        if (candidate == null) {
            return null;
        }
        String trimmed = candidate.trim();
        return VALID_TOKEN.matcher(trimmed).matches() ? trimmed : null;
    }

    private void persistMintedTokenQuietly(@Nullable String mintedToken) {
        if (mintedToken == null) {
            return;
        }
        try {
            persistRestoreToken(mintedToken);
        } catch (IOException ex) {
            LOG.fine("Failed to persist discovered restore_token: " + ex.getMessage());
        }
    }

    @Override
    public BufferedImage capture() {
        return captureForSession(isWaylandSession());
    }

    BufferedImage captureForSession(boolean waylandSession) {
        long start = System.nanoTime();
        if (waylandSession) {
            String activeNode = resolveActiveNodeId();
            if (activeNode != null && activeNode.matches("\\d+")) {
                byte[] png = pngCapturer.capture(activeNode);
                BufferedImage decoded = decodePngQuietly(png);
                if (decoded != null) {
                    activeBackend = "wayland-pipewire";
                    lastCaptureNanos.set(System.nanoTime() - start);
                    return decoded;
                }
                if (pipeWireNodeId == null) {
                    invalidateDiscoveredSession();
                }
            }
        }
        activeBackend = "fallback";
        BufferedImage img = fallback.capture();
        lastCaptureNanos.set(System.nanoTime() - start);
        return img;
    }

    private static @Nullable BufferedImage decodePngQuietly(byte[] png) {
        if (png.length == 0) {
            return null;
        }
        try {
            return ImageIO.read(new ByteArrayInputStream(png));
        } catch (IOException ignored) {
            LOG.fine("Failed to decode PipeWire PNG frame: " + ignored.getMessage());
            return null;
        }
    }

    @Nullable String resolveActiveNodeId() {
        if (pipeWireNodeId != null && pipeWireNodeId.matches("\\d+")) {
            return pipeWireNodeId;
        }
        String cached = discoveredNodeId;
        if (cached != null) {
            return cached;
        }
        long now = System.nanoTime();
        if (nextDiscoveryAllowedNanos != 0L && now - nextDiscoveryAllowedNanos < 0L) {
            return null;
        }
        String node = discoverPortalStream().nodeId();
        if (node == null && discoveryBackoffNanos > 0L) {
            nextDiscoveryAllowedNanos = now + discoveryBackoffNanos;
        }
        return node;
    }

    boolean hasRetainedSession() {
        synchronized (sessionLock) {
            return retainedDbus != null;
        }
    }

    private void invalidateDiscoveredSession() {
        synchronized (sessionLock) {
            discoveredNodeId = null;
            closeRetainedSessionLocked();
            if (discoveryBackoffNanos > 0L) {
                nextDiscoveryAllowedNanos = System.nanoTime() + discoveryBackoffNanos;
            }
        }
    }

    /** Closes any retained persistent D-Bus ScreenCast portal session. */
    @Override
    public void close() {
        synchronized (sessionLock) {
            discoveredNodeId = null;
            closeRetainedSessionLocked();
        }
    }

    private void closeRetainedSessionLocked() {
        if (retainedDbus != null) {
            closeDbusQuietly(retainedDbus);
            retainedDbus = null;
        }
    }

    private static void closeDbusQuietly(PortalDbusClient dbus) {
        try {
            dbus.close();
        } catch (IOException ignored) {
            // Best-effort socket cleanup.
        }
    }

    @Override
    public Rectangle captureBounds() {
        return fallback.captureBounds();
    }

    static byte[] drainQuietly(java.io.InputStream in) {
        return BoundedProcessRunner.drainBounded(in, BoundedProcessRunner.DEFAULT_MAX_STDERR_BYTES);
    }

    private static Path defaultRestoreTokenPath() {
        return defaultRestoreTokenPath(System.getenv("XDG_STATE_HOME"), System.getProperty("user.home", "."));
    }

    static Path defaultRestoreTokenPath(@Nullable String state, String home) {
        Path base = (state == null || state.isBlank()) ? Path.of(home, ".local", "state") : Path.of(state);
        return base.resolve("shaft").resolve("wayland-screencast-token");
    }
}
