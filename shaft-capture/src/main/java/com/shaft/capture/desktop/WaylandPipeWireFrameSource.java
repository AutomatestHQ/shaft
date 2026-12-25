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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wayland ScreenCast PipeWire frame source preferring PipeWire portal node capture
 * ({@code gst-launch-1.0 pipewiresrc}) with automatic {@code xdg-desktop-portal} ScreenCast
 * {@code CreateSession}/{@code SelectSources}/{@code Start}/{@code OpenPipeWireRemote}
 * {@code node_id} discovery over {@code grim}, persisting the portal {@code restore_token}
 * with owner-only {@code 0600} permissions.
 */
public final class WaylandPipeWireFrameSource implements DesktopFrameCapturer.FrameSource {
    private static final Logger LOG = Logger.getLogger(WaylandPipeWireFrameSource.class.getName());
    private static final Pattern VALID_TOKEN = Pattern.compile("^[A-Za-z0-9._+/=-]{1,1024}$");
    private static final Pattern SESSION_HANDLE_PATTERN =
            Pattern.compile("(/org/freedesktop/portal/desktop/session/[A-Za-z0-9_/-]+)");
    private static final Pattern STREAM_NODE_ID_PATTERN =
            Pattern.compile("streams['\"]?\\s*[:=,]?\\s*<?\\[\\s*\\((?:uint32\\s+)?(\\d+)");
    private static final Pattern RESTORE_TOKEN_EXTRACT =
            Pattern.compile("restore_token['\"]?\\s*[:=,]\\s*[<'\"]*([A-Za-z0-9._+/=-]{1,1024})");
    private static final long MAX_PNG_BYTES = 32L * 1024L * 1024L;
    private static final long MAX_TOKEN_BYTES = 4_096L;
    private static final Set<PosixFilePermission> OWNER_RW = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

    /**
     * Outcome of an automatic {@code xdg-desktop-portal} ScreenCast discovery handshake.
     *
     * @param sessionHandle active ScreenCast session object path
     * @param nodeId discovered PipeWire stream {@code node_id}, or {@code null}
     * @param restoreToken newly minted {@code restore_token}, or {@code null}
     * @param pipeWireRemoteOpened whether {@code OpenPipeWireRemote} succeeded
     */
    public record ScreenCastDiscovery(
            @Nullable String sessionHandle,
            @Nullable String nodeId,
            @Nullable String restoreToken,
            boolean pipeWireRemoteOpened) {
    }

    @FunctionalInterface
    interface PortalCommandRunner {
        PortalReply run(List<String> command);
    }

    @FunctionalInterface
    interface PipeWirePngCapturer {
        byte[] capture(String nodeId);
    }

    record PortalReply(int exitCode, String stdout) {
    }

    private final @Nullable String pipeWireNodeId;
    private final @Nullable Path restoreTokenFile;
    private final DesktopFrameCapturer.FrameSource fallback;
    private final PortalCommandRunner portalRunner;
    private final PipeWirePngCapturer pngCapturer;
    private final AtomicLong lastCaptureNanos = new AtomicLong(-1L);
    private volatile @Nullable String discoveredNodeId;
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
                WaylandPipeWireFrameSource::runPortalCommand, WaylandPipeWireFrameSource::capturePipeWirePng);
    }

    WaylandPipeWireFrameSource(
            @Nullable String pipeWireNodeId,
            @Nullable Path restoreTokenFile,
            DesktopFrameCapturer.FrameSource fallback,
            PortalCommandRunner portalRunner) {
        this(pipeWireNodeId, restoreTokenFile, fallback, portalRunner, WaylandPipeWireFrameSource::capturePipeWirePng);
    }

    WaylandPipeWireFrameSource(
            @Nullable String pipeWireNodeId,
            @Nullable Path restoreTokenFile,
            DesktopFrameCapturer.FrameSource fallback,
            PortalCommandRunner portalRunner,
            PipeWirePngCapturer pngCapturer) {
        this.pipeWireNodeId = pipeWireNodeId;
        this.restoreTokenFile = restoreTokenFile;
        this.fallback = fallback;
        this.portalRunner = portalRunner;
        this.pngCapturer = pngCapturer;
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
     * Persists a portal {@code restore_token} with owner-only {@code 0600} POSIX permissions.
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
        Files.createDirectories(dir);
        return dir;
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
            tmp = Files.createTempFile("shaft-pw-", ".png");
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
        try {
            CompletableFuture<byte[]> errOutput = CompletableFuture.supplyAsync(() -> drainQuietly(proc.getErrorStream()));
            if (!proc.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly();
                errOutput.cancel(true);
                LOG.fine("PipeWire gst-launch timed out for node " + numericNodeId);
                return new byte[0];
            }
            errOutput.getNow(new byte[0]);
            if (proc.exitValue() != 0 || !Files.isRegularFile(tmp, LinkOption.NOFOLLOW_LINKS)) {
                return new byte[0];
            }
            return readBoundedPng(tmp);
        } finally {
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
     * {@code SelectSources}, {@code Start}, and {@code OpenPipeWireRemote} discovery, persisting
     * any returned {@code restore_token} with {@code 0600} permissions.
     *
     * @return discovery outcome containing the PipeWire {@code node_id} when available
     */
    public ScreenCastDiscovery discoverPortalStream() {
        String existingToken = loadRestoreToken();
        String handle = "shaft" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        PortalReply created = portalRunner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", "/org/freedesktop/portal/desktop",
                "--method", "org.freedesktop.portal.ScreenCast.CreateSession",
                "{'handle_token': <'" + handle + "'>, 'session_handle_token': <'" + handle + "'>}"));
        String session = parseSessionHandle(created.exitCode() == 0 ? created.stdout() : null);
        if (session == null) {
            return new ScreenCastDiscovery(null, null, null, false);
        }
        String selectOpts = buildSelectSourcesOptions(handle, existingToken);
        PortalReply selected = portalRunner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", session,
                "--method", "org.freedesktop.portal.ScreenCast.SelectSources",
                selectOpts));
        if (selected.exitCode() != 0) {
            return new ScreenCastDiscovery(session, null, null, false);
        }
        PortalReply started = portalRunner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", session,
                "--method", "org.freedesktop.portal.ScreenCast.Start",
                "", "{'handle_token': <'" + handle + "start'>}"));
        if (started.exitCode() != 0) {
            return new ScreenCastDiscovery(session, null, null, false);
        }
        String nodeId = parseStartNodeId(started.stdout());
        String mintedToken = parseRestoreToken(started.stdout());
        persistMintedTokenQuietly(mintedToken);
        PortalReply remote = portalRunner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", session,
                "--method", "org.freedesktop.portal.ScreenCast.OpenPipeWireRemote",
                "{}"));
        boolean remoteOk = remote.exitCode() == 0;
        if (nodeId != null) {
            this.discoveredNodeId = nodeId;
        }
        return new ScreenCastDiscovery(session, nodeId, mintedToken, remoteOk);
    }

    static String buildSelectSourcesOptions(String handle, @Nullable String restoreToken) {
        if (restoreToken != null && VALID_TOKEN.matcher(restoreToken).matches()) {
            return "{'handle_token': <'" + handle + "sel'>, 'types': <uint32 1>, "
                    + "'persist_mode': <uint32 2>, 'restore_token': <'" + restoreToken + "'>}";
        }
        return "{'handle_token': <'" + handle + "sel'>, 'types': <uint32 1>, 'persist_mode': <uint32 2>}";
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
        if (!m.find()) {
            return null;
        }
        String candidate = m.group(1).trim();
        return VALID_TOKEN.matcher(candidate).matches() ? candidate : null;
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

    static PortalReply runPortalCommand(List<String> command) {
        try {
            Process proc = new ProcessBuilder(command).redirectErrorStream(false).start();
            byte[] out = proc.getInputStream().readAllBytes();
            if (!proc.waitFor(4, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return new PortalReply(-1, "");
            }
            return new PortalReply(proc.exitValue(), new String(out, StandardCharsets.UTF_8));
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new PortalReply(-1, "");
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
                if (png.length > 0) {
                    try {
                        BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
                        if (img != null) {
                            activeBackend = "wayland-pipewire";
                            lastCaptureNanos.set(System.nanoTime() - start);
                            return img;
                        }
                    } catch (IOException ignored) {
                        LOG.fine("Failed to decode PipeWire PNG frame: " + ignored.getMessage());
                    }
                }
            }
        }
        activeBackend = "fallback";
        BufferedImage img = fallback.capture();
        lastCaptureNanos.set(System.nanoTime() - start);
        return img;
    }

    @Nullable String resolveActiveNodeId() {
        if (pipeWireNodeId != null && pipeWireNodeId.matches("\\d+")) {
            return pipeWireNodeId;
        }
        if (discoveredNodeId != null) {
            return discoveredNodeId;
        }
        return discoverPortalStream().nodeId();
    }

    @Override
    public Rectangle captureBounds() {
        return fallback.captureBounds();
    }

    static byte[] drainQuietly(java.io.InputStream in) {
        java.io.ByteArrayOutputStream retained = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4_096];
        try {
            int read;
            while ((read = in.read(buf)) != -1) {
                int remaining = 65_536 - retained.size();
                if (remaining > 0) {
                    retained.write(buf, 0, Math.min(read, remaining));
                }
            }
        } catch (IOException ignored) {
            // Best-effort drain.
        }
        return retained.toByteArray();
    }

    private static Path defaultRestoreTokenPath() {
        return defaultRestoreTokenPath(System.getenv("XDG_STATE_HOME"), System.getProperty("user.home", "."));
    }

    static Path defaultRestoreTokenPath(@Nullable String state, String home) {
        Path base = (state == null || state.isBlank()) ? Path.of(home, ".local", "state") : Path.of(state);
        return base.resolve("shaft").resolve("wayland-screencast-token");
    }
}
