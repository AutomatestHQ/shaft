package com.shaft.mcp;

import com.shaft.gui.driver.PlaywrightSessionFacade;
import com.shaft.properties.PropertyCatalog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

/**
 * Thread-safe registry of concurrent named MCP sessions plus short-lived single-shot stateless scopes.
 * Always cleans up its {@link ThreadLocal} binding via {@link SessionScope#close()} so pooled HTTP
 * worker threads never retain stale session references.
 */
final class McpSessionRegistry {
    static final String DEFAULT_SESSION_ID = "default";
    static final String ATTACH_MODE_LIVE = "LIVE";
    static final String DESCRIPTOR_FILE_NAME = "active-drivers.json";
    private static final Pattern SAFE_SESSION_ID_PATTERN = Pattern.compile("[A-Za-z0-9._-]+");
    private static final Set<PosixFilePermission> DIR_PERMISSIONS_0700 = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> FILE_PERMISSIONS_0600 = PosixFilePermissions.fromString("rw-------");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path DEFAULT_SESSIONS_DIR =
            Path.of(System.getProperty("user.home", "."), ".shaft", "sessions").toAbsolutePath().normalize();
    private static final AtomicReference<Path> SESSIONS_BASE_DIR = new AtomicReference<>(DEFAULT_SESSIONS_DIR);
    private static final Duration DEFAULT_IDLE_TTL = Duration.ofMinutes(30);
    private static final ConcurrentHashMap<String, McpSessionContext> SESSIONS = new ConcurrentHashMap<>();
    private static final ThreadLocal<String> ACTIVE_SESSION_ID = new ThreadLocal<>();
    private static final AtomicReference<String> DEFAULT_SELECTED_SESSION_ID = new AtomicReference<>(DEFAULT_SESSION_ID);
    /** Guards atomic SESSIONS + DEFAULT_SELECTED_SESSION_ID transitions (no I/O or close() while held). */
    private static final Object LIFECYCLE_LOCK = new Object();

    private static final Logger LOGGER = LoggerFactory.getLogger(McpSessionRegistry.class);
    private static final AtomicReference<@Nullable ScheduledExecutorService> REAPER = new AtomicReference<>();
    private static boolean shuttingDown;

    static {
        SESSIONS.putIfAbsent(DEFAULT_SESSION_ID, new McpSessionContext(DEFAULT_SESSION_ID, false, DEFAULT_IDLE_TTL));
        REAPER.set(startReaper());
        try {
            Runtime.getRuntime().addShutdownHook(
                    new Thread(McpSessionRegistry::onJvmShutdown, "shaft-mcp-reaper-shutdown"));
        } catch (IllegalStateException ignored) {
            // Class initialized during JVM shutdown; daemon reaper exits automatically.
        }
    }

    private McpSessionRegistry() {
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private static ScheduledExecutorService startReaper() {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "shaft-mcp-session-reaper");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleAtFixedRate(McpSessionRegistry::pruneExpired, 60, 60, TimeUnit.SECONDS);
        return executor;
    }

    private static void onJvmShutdown() {
        synchronized (LIFECYCLE_LOCK) {
            shuttingDown = true;
            shutdownReaperLocked();
        }
    }

    static void shutdownReaper() {
        synchronized (LIFECYCLE_LOCK) {
            shutdownReaperLocked();
        }
    }

    private static void shutdownReaperLocked() {
        ScheduledExecutorService active = REAPER.getAndSet(null);
        if (active != null) {
            active.shutdownNow();
        }
    }

    static void restartReaper() {
        synchronized (LIFECYCLE_LOCK) {
            ScheduledExecutorService active = REAPER.get();
            if (!shuttingDown && (active == null || active.isShutdown())) {
                REAPER.set(startReaper());
            }
        }
    }

    static boolean isReaperRunning() {
        synchronized (LIFECYCLE_LOCK) {
            ScheduledExecutorService active = REAPER.get();
            return active != null && !active.isShutdown();
        }
    }

    /** Returns the session bound to the current execution scope, selected session, or {@value #DEFAULT_SESSION_ID}. */
    static McpSessionContext currentSession() {
        synchronized (LIFECYCLE_LOCK) {
            return sessionLocked(currentSessionId());
        }
    }

    /** Returns or creates the named session (defaults to {@value #DEFAULT_SESSION_ID}). */
    static McpSessionContext session(@Nullable String sessionId) {
        synchronized (LIFECYCLE_LOCK) {
            return sessionLocked(sessionId);
        }
    }

    private static McpSessionContext sessionLocked(@Nullable String sessionId) {
        String resolved = normalizeSessionId(sessionId);
        McpSessionContext context = SESSIONS.computeIfAbsent(
                resolved,
                id -> new McpSessionContext(id, false, DEFAULT_IDLE_TTL));
        context.touch();
        return context;
    }

    /** Returns an existing session if present, without creating a new entry. */
    static @Nullable McpSessionContext existingSession(@Nullable String sessionId) {
        return SESSIONS.get(normalizeSessionId(sessionId));
    }

    static String currentSessionId() {
        String id = ACTIVE_SESSION_ID.get();
        if (id != null && !id.isBlank()) {
            return id;
        }
        String selected = DEFAULT_SELECTED_SESSION_ID.get();
        return (selected == null || selected.isBlank()) ? DEFAULT_SESSION_ID : selected;
    }

    /** Selects the active fallback session for requests that omit sessionId. */
    static McpSessionContext selectSession(@Nullable String sessionId) {
        synchronized (LIFECYCLE_LOCK) {
            McpSessionContext ctx = sessionLocked(sessionId);
            DEFAULT_SELECTED_SESSION_ID.set(ctx.sessionId);
            return ctx;
        }
    }

    /**
     * Binds either a temporary stateless session (disposed cleanly on {@link SessionScope#close()})
     * or a named stateful session for the lifetime of a try-with-resources block.
     */
    static SessionScope enterScope(@Nullable String sessionId, @Nullable Boolean stateless) {
        String previous = ACTIVE_SESSION_ID.get();
        Properties previousProperties = PropertyCatalog.snapshotThreadLocal();
        PlaywrightSessionFacade.SessionHandle previousPlaywright = PlaywrightSessionFacade.detachSession();
        if (Boolean.TRUE.equals(stateless)) {
            String tempId = "stateless-" + UUID.randomUUID();
            McpSessionContext temp = new McpSessionContext(tempId, true, Duration.ofMinutes(5));
            SESSIONS.put(tempId, temp);
            ACTIVE_SESSION_ID.set(tempId);
            PropertyCatalog.clearThreadLocal();
            return new SessionScope(previous, previousProperties, previousPlaywright, temp, true);
        }
        McpSessionContext target;
        synchronized (LIFECYCLE_LOCK) {
            String resolved = (sessionId == null || sessionId.isBlank())
                    ? currentSessionId()
                    : normalizeSessionId(sessionId);
            target = sessionLocked(resolved);
        }
        ACTIVE_SESSION_ID.set(target.sessionId);
        PropertyCatalog.restoreThreadLocal(target.snapshotProperties());
        PlaywrightSessionFacade.SessionHandle detached = target.detachedPlaywrightSession();
        if (detached != null) {
            PlaywrightSessionFacade.bindSession(detached);
        }
        return new SessionScope(previous, previousProperties, previousPlaywright, target, false);
    }

    static <T> T runInScope(@Nullable String sessionId, @Nullable Boolean stateless, Supplier<T> action) {
        Objects.requireNonNull(action, "action");
        try (SessionScope ignored = enterScope(sessionId, stateless)) {
            return action.get();
        }
    }

    static void runInScope(@Nullable String sessionId, @Nullable Boolean stateless, Runnable action) {
        Objects.requireNonNull(action, "action");
        try (SessionScope ignored = enterScope(sessionId, stateless)) {
            action.run();
        }
    }

    static List<SessionSummary> listSessions() {
        Instant now = Instant.now();
        List<SessionSummary> summaries = new ArrayList<>();
        for (Map.Entry<String, McpSessionContext> entry : SESSIONS.entrySet()) {
            McpSessionContext ctx = entry.getValue();
            if (ctx.stateless) {
                continue;
            }
            summaries.add(new SessionSummary(
                    ctx.sessionId,
                    ctx.activeEngine().name(),
                    ctx.executionMode().name(),
                    ctx.webDriver() != null || ctx.playwrightDriver() != null,
                    ctx.dbConnectionIds(),
                    ctx.elementRefCount(),
                    ctx.idleTtl().toSeconds(),
                    ctx.lastTouched().toString(),
                    ctx.isExpired(now)));
        }
        summaries.sort(Comparator.comparing(SessionSummary::sessionId));
        return summaries;
    }

    /**
     * Closes the named session.
     *
     * <p>When {@code attachMode == LIVE}, closing detaches the in-memory handle without quitting
     * the live driver or deleting {@value #DESCRIPTOR_FILE_NAME}, allowing {@link #rehydrateSession}
     * to recover the handle after a daemon restart. For non-{@code LIVE} attach modes, the driver
     * is quit and the persisted descriptor is removed.</p>
     */
    static boolean closeSession(@Nullable String sessionId) {
        String normalized = normalizeSessionId(sessionId);
        McpSessionContext removed;
        synchronized (LIFECYCLE_LOCK) {
            DEFAULT_SELECTED_SESSION_ID.compareAndSet(normalized, DEFAULT_SESSION_ID);
            removed = DEFAULT_SESSION_ID.equals(normalized)
                    ? SESSIONS.get(DEFAULT_SESSION_ID)
                    : SESSIONS.remove(normalized);
        }
        if (removed == null) {
            return false;
        }
        boolean liveAttach = removed.shouldDetachOnClose();
        removed.close();
        if (!liveAttach && isValidSessionId(normalized)) {
            deleteDriverDescriptor(normalized);
        }
        return true;
    }

    static int pruneExpired() {
        return pruneExpired(Instant.now());
    }

    /**
     * Reaps expired non-default sessions. Live-attached sessions retain their persisted descriptor
     * and are detached without terminating the user's running app; non-{@code LIVE} sessions are
     * quit and their descriptor file is deleted.
     */
    static int pruneExpired(Instant now) {
        List<McpSessionContext> evicted = new ArrayList<>();
        synchronized (LIFECYCLE_LOCK) {
            for (Map.Entry<String, McpSessionContext> entry : List.copyOf(SESSIONS.entrySet())) {
                McpSessionContext ctx = entry.getValue();
                if (ctx.isExpired(now) && SESSIONS.remove(entry.getKey(), ctx)) {
                    DEFAULT_SELECTED_SESSION_ID.compareAndSet(ctx.sessionId, DEFAULT_SESSION_ID);
                    evicted.add(ctx);
                }
            }
        }
        for (McpSessionContext ctx : evicted) {
            boolean liveAttach = ctx.shouldDetachOnClose();
            try {
                ctx.close();
            } catch (RuntimeException ex) {
                LOGGER.warn("Failed closing expired MCP session '{}'.", ctx.sessionId, ex);
            }
            if (!liveAttach && isValidSessionId(ctx.sessionId)) {
                try {
                    deleteDriverDescriptor(ctx.sessionId);
                } catch (RuntimeException ex) {
                    LOGGER.warn("Failed deleting driver descriptor for expired MCP session '{}'.", ctx.sessionId, ex);
                }
            }
        }
        return evicted.size();
    }

    static Path sessionsBaseDir() {
        Path dir = SESSIONS_BASE_DIR.get();
        return dir == null ? DEFAULT_SESSIONS_DIR : dir;
    }

    static void setSessionsBaseDir(@Nullable Path baseDir) {
        SESSIONS_BASE_DIR.set(baseDir == null ? DEFAULT_SESSIONS_DIR : baseDir.toAbsolutePath().normalize());
    }

    static String validateSessionId(@Nullable String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId must not be blank.");
        }
        String trimmed = sessionId.trim();
        if (".".equals(trimmed)
                || trimmed.contains("..")
                || trimmed.contains("/")
                || trimmed.contains("\\")
                || !SAFE_SESSION_ID_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "Invalid sessionId (must match [A-Za-z0-9._-]+ with no path separators or '..').");
        }
        return trimmed;
    }

    private static boolean isValidSessionId(@Nullable String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        String trimmed = sessionId.trim();
        return !".".equals(trimmed)
                && !trimmed.contains("..")
                && !trimmed.contains("/")
                && !trimmed.contains("\\")
                && SAFE_SESSION_ID_PATTERN.matcher(trimmed).matches();
    }

    static Path descriptorPath(String sessionId) {
        String safeId = validateSessionId(sessionId);
        Path baseDir = sessionsBaseDir().toAbsolutePath().normalize();
        Path resolved = baseDir.resolve(safeId).resolve(DESCRIPTOR_FILE_NAME).toAbsolutePath().normalize();
        if (!resolved.startsWith(baseDir)) {
            throw new IllegalArgumentException("Session descriptor path escapes sessions base directory.");
        }
        return resolved;
    }

    /**
     * Atomically writes {@value #DESCRIPTOR_FILE_NAME} with POSIX {@code 0700} directory and
     * {@code 0600} file permissions where supported. Never logs endpoint or descriptor values.
     */
    static ActiveDriverDescriptor persistDriverDescriptor(ActiveDriverDescriptor descriptor) {
        Objects.requireNonNull(descriptor, "descriptor");
        Path target = descriptorPath(descriptor.sessionId());
        Path sessionDir = target.getParent();
        if (sessionDir == null) {
            throw new IllegalStateException("Session descriptor directory cannot be resolved.");
        }
        Path tempFile = null;
        try {
            Path baseDir = sessionsBaseDir().toAbsolutePath().normalize();
            if (!Files.exists(baseDir)) {
                Files.createDirectories(baseDir);
                setPosixPermissionsQuietly(baseDir, DIR_PERMISSIONS_0700);
            }
            Files.createDirectories(sessionDir);
            setPosixPermissionsQuietly(sessionDir, DIR_PERMISSIONS_0700);
            tempFile = Files.createTempFile(sessionDir, "active-drivers-", ".tmp");
            setPosixPermissionsQuietly(tempFile, FILE_PERMISSIONS_0600);
            String json = MAPPER.writeValueAsString(descriptor);
            Files.writeString(tempFile, json, StandardCharsets.UTF_8);
            try {
                Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
            }
            tempFile = null;
            setPosixPermissionsQuietly(target, FILE_PERMISSIONS_0600);
            McpSessionContext existing = SESSIONS.get(descriptor.sessionId());
            if (existing != null) {
                existing.setActiveDriverDescriptor(descriptor);
            }
            return descriptor;
        } catch (IOException | RuntimeException ex) {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            }
            throw new IllegalStateException(
                    "Failed to persist driver descriptor for session '" + descriptor.sessionId() + "'.", ex);
        }
    }

    /** Loads a persisted {@link ActiveDriverDescriptor}, or returns {@code null} if none exists. */
    static @Nullable ActiveDriverDescriptor loadDriverDescriptor(String sessionId) {
        String safeId = validateSessionId(sessionId);
        Path target = descriptorPath(safeId);
        if (!Files.isRegularFile(target)) {
            return null;
        }
        try {
            String json = Files.readString(target, StandardCharsets.UTF_8);
            return MAPPER.readValue(json, ActiveDriverDescriptor.class);
        } catch (IOException | RuntimeException ex) {
            throw new IllegalStateException(
                    "Failed to read driver descriptor for session '" + safeId + "'.", ex);
        }
    }

    /** Deletes the persisted descriptor for {@code sessionId} and removes its session directory if empty. */
    static boolean deleteDriverDescriptor(String sessionId) {
        Path target = descriptorPath(sessionId);
        try {
            boolean deleted = Files.deleteIfExists(target);
            Path sessionDir = target.getParent();
            if (sessionDir != null && Files.isDirectory(sessionDir)) {
                try {
                    Files.deleteIfExists(sessionDir);
                } catch (DirectoryNotEmptyException ignored) {
                    // Leave directory intact if unrelated files are present.
                }
            }
            return deleted;
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Failed to delete driver descriptor for session '" + validateSessionId(sessionId) + "'.", ex);
        }
    }

    /**
     * Loads the persisted descriptor for {@code sessionId} and restores its metadata into the
     * active {@link McpSessionContext} without killing or launching any external process.
     *
     * @return the rehydrated session context, or {@code null} when no descriptor exists
     */
    static @Nullable McpSessionContext rehydrateSession(String sessionId) {
        String safeId = validateSessionId(sessionId);
        ActiveDriverDescriptor descriptor = loadDriverDescriptor(safeId);
        if (descriptor == null) {
            return null;
        }
        McpSessionContext ctx = session(safeId);
        ctx.setActiveDriverDescriptor(descriptor);
        ctx.setActiveEngine(parseActiveEngine(descriptor.engine()));
        return ctx;
    }

    private static ActiveEngine parseActiveEngine(@Nullable String engineName) {
        if (engineName == null || engineName.isBlank()) {
            return ActiveEngine.NONE;
        }
        try {
            return ActiveEngine.valueOf(engineName.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return ActiveEngine.NONE;
        }
    }

    private static void setPosixPermissionsQuietly(Path path, Set<PosixFilePermission> permissions) {
        try {
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystems (e.g., Windows) do not support chmod-style permissions.
        }
    }

    private static String normalizeSessionId(@Nullable String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return DEFAULT_SESSION_ID;
        }
        return sessionId.trim();
    }

    /** Closes any temporary stateless session and restores the caller thread's prior bindings. */
    static final class SessionScope implements AutoCloseable {
        private final @Nullable String previousSessionId;
        private final Properties previousProperties;
        private final PlaywrightSessionFacade.@Nullable SessionHandle previousPlaywright;
        private final McpSessionContext context;
        private final boolean disposeOnClose;

        private SessionScope(
                @Nullable String previousSessionId,
                Properties previousProperties,
                PlaywrightSessionFacade.@Nullable SessionHandle previousPlaywright,
                McpSessionContext context,
                boolean disposeOnClose) {
            this.previousSessionId = previousSessionId;
            this.previousProperties = previousProperties;
            this.previousPlaywright = previousPlaywright;
            this.context = context;
            this.disposeOnClose = disposeOnClose;
        }

        McpSessionContext context() {
            return context;
        }

        @Override
        public void close() {
            try {
                if (disposeOnClose) {
                    SESSIONS.remove(context.sessionId, context);
                    PlaywrightSessionFacade.clearSession();
                    context.close();
                } else {
                    context.saveProperties(PropertyCatalog.snapshotThreadLocal());
                    context.setDetachedPlaywrightSession(PlaywrightSessionFacade.detachSession());
                }
            } finally {
                PropertyCatalog.restoreThreadLocal(previousProperties);
                PlaywrightSessionFacade.bindSession(previousPlaywright);
                if (previousSessionId == null || previousSessionId.isBlank()) {
                    ACTIVE_SESSION_ID.remove();
                } else {
                    ACTIVE_SESSION_ID.set(previousSessionId);
                }
            }
        }
    }

    /**
     * Immutable owner-only ({@code 0600}) persisted attach metadata for an active or live-attached
     * driver session. Stores attach handles and endpoints, never passwords, tokens, or raw cookies;
     * callers must redact any URI {@code userInfo} or query parameters before logging.
     */
    record ActiveDriverDescriptor(
            String sessionId,
            String engine,
            String attachMode,
            @Nullable String remoteExecutorUrl,
            @Nullable String driverSessionId,
            @Nullable String cdpWsEndpoint,
            @Nullable String attachedWindowHandle,
            @Nullable Double scaleFactor,
            long updatedAtEpochMs) {

        ActiveDriverDescriptor {
            sessionId = validateSessionId(sessionId);
            engine = (engine == null || engine.isBlank()) ? ActiveEngine.NONE.name() : engine.trim();
            attachMode = (attachMode == null || attachMode.isBlank())
                    ? "LAUNCHED"
                    : attachMode.trim().toUpperCase(Locale.ROOT);
            updatedAtEpochMs = updatedAtEpochMs <= 0L ? System.currentTimeMillis() : updatedAtEpochMs;
        }

        boolean isLive() {
            return ATTACH_MODE_LIVE.equalsIgnoreCase(attachMode);
        }
    }

    record SessionSummary(
            String sessionId,
            String activeEngine,
            String executionMode,
            boolean browserOpen,
            List<String> dbConnections,
            int cachedElementRefs,
            long idleTtlSeconds,
            String lastTouched,
            boolean expired) {
    }
}
