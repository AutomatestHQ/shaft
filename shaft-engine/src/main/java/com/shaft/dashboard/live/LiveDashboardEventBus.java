package com.shaft.dashboard.live;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.StampedLock;
import java.util.regex.Pattern;

/**
 * Thread-safe bounded 4096-slot ring buffer event bus with monotonic sequence IDs,
 * gap detection for lagging SSE clients, bounded LRU run state tracking, bounded
 * audit tail reading, ingestion-time secret scrubbing, and append-only events.ndjson persistence.
 */
public final class LiveDashboardEventBus {
    /** Default bounded ring buffer slot capacity. */
    public static final int DEFAULT_RING_CAPACITY = 4096;

    private static final Pattern JWT_RE = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b");
    private static final Pattern BEARER_RE = Pattern.compile("(?i)((?:Bearer|Basic)\\s+)[A-Za-z0-9._~+/=-]+");
    private static final Pattern HEADER_SECRET_RE = Pattern.compile(
            "(?i)(Authorization|Cookie|Set-Cookie)(\"?\\s*[:=]\\s*\"?)([^\\r\\n\"'}]+)");
    private static final Pattern KV_SECRET_RE = Pattern.compile(
            "(?i)(apiKey|password|token)(\"?\\s*[:=]\\s*[\"']?)([^\\s\"'&;,}]+)");

    /**
     * Immutable event published to the live ring buffer and appended to {@code events.ndjson}.
     */
    public record LiveEvent(
            long seq,
            long timestampMs,
            String runId,
            String eventType,
            String testId,
            String status,
            long durationMs,
            String payloadJson
    ) {
        /** Serializes this event as a compact single-line JSON object. */
        public String toJson() {
            return "{\"seq\":" + seq
                    + ",\"timestampMs\":" + timestampMs
                    + ",\"runId\":\"" + esc(runId) + "\""
                    + ",\"eventType\":\"" + esc(eventType) + "\""
                    + ",\"testId\":\"" + esc(testId) + "\""
                    + ",\"status\":\"" + esc(status) + "\""
                    + ",\"durationMs\":" + durationMs
                    + ",\"payloadJson\":\"" + esc(payloadJson) + "\"}";
        }
    }

    /**
     * Slice of ring-buffer events returned since a cursor sequence, with explicit gap count.
     */
    public record PollSlice(List<LiveEvent> events, long droppedCount, long latestSeq) {
        /** Returns {@code true} when at least one event was overwritten before the client polled. */
        public boolean hasGap() {
            return droppedCount > 0;
        }
    }

    /**
     * Immutable snapshot of aggregate run counters for a tracked execution run.
     */
    public record RunStateSnapshot(
            String runId,
            String status,
            long startedAtMs,
            long updatedAtMs,
            int totalEvents,
            int passed,
            int failed,
            int skipped,
            int flaky
    ) {
        /** Serializes this run snapshot as a JSON object. */
        public String toJson() {
            return "{\"runId\":\"" + esc(runId) + "\""
                    + ",\"status\":\"" + esc(status) + "\""
                    + ",\"startedAtMs\":" + startedAtMs
                    + ",\"updatedAtMs\":" + updatedAtMs
                    + ",\"totalEvents\":" + totalEvents
                    + ",\"passed\":" + passed
                    + ",\"failed\":" + failed
                    + ",\"skipped\":" + skipped
                    + ",\"flaky\":" + flaky + "}";
        }
    }

    private static final class MutableRunState {
        final String runId;
        final long startedAtMs;
        long updatedAtMs;
        String status = "RUNNING";
        int totalEvents;
        int passed;
        int failed;
        int skipped;
        int flaky;

        MutableRunState(String runId, long nowMs) {
            this.runId = runId;
            this.startedAtMs = nowMs;
            this.updatedAtMs = nowMs;
        }

        RunStateSnapshot snapshot() {
            return new RunStateSnapshot(runId, status, startedAtMs, updatedAtMs,
                    totalEvents, passed, failed, skipped, flaky);
        }
    }

    private final int capacity;
    private final int retentionRuns;
    private final Path repoRoot;
    private final LiveEvent[] ring;
    private volatile long publishedSeq = 0L;
    private final StampedLock lock = new StampedLock();
    private final Map<String, MutableRunState> runs;
    private final Object fileLock = new Object();

    /** Creates an event bus with default 4096-slot ring capacity. */
    public LiveDashboardEventBus(Path repoRoot, int retentionRuns) {
        this(repoRoot, retentionRuns, DEFAULT_RING_CAPACITY);
    }

    /** Creates an event bus with explicit ring buffer capacity ({@code >= 2}). */
    public LiveDashboardEventBus(Path repoRoot, int retentionRuns, int capacity) {
        if (capacity < 2) {
            throw new IllegalArgumentException("ring capacity must be >= 2");
        }
        this.repoRoot = repoRoot;
        this.retentionRuns = Math.max(1, Math.min(500, retentionRuns));
        this.capacity = capacity;
        this.ring = new LiveEvent[capacity];
        int maxRuns = this.retentionRuns;
        this.runs = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, MutableRunState> eldest) {
                return size() > maxRuns;
            }
        };
    }

    /**
     * Publishes a live event, scrubbing sensitive tokens from {@code payloadJson} before storage.
     *
     * @return the persisted immutable {@link LiveEvent}
     */
    public LiveEvent publish(
            String runId,
            String eventType,
            String testId,
            String status,
            long durationMs,
            String payloadJson
    ) {
        long now = System.currentTimeMillis();
        String safeRun = nonNull(runId, "default-run");
        String safeType = nonNull(eventType, "EVENT");
        String safeTest = nonNull(testId, "");
        String safeStatus = nonNull(status, "");
        String safePayload = redactSecrets(nonNull(payloadJson, "{}"));
        LiveEvent ev = recordEventUnderLock(now, safeRun, safeType, safeTest, safeStatus, durationMs, safePayload);
        if (repoRoot != null) {
            appendNdjson(ev);
        }
        return ev;
    }

    private LiveEvent recordEventUnderLock(
            long now,
            String safeRun,
            String safeType,
            String safeTest,
            String safeStatus,
            long durationMs,
            String safePayload
    ) {
        long stamp = lock.writeLock();
        try {
            long seq = publishedSeq + 1L;
            LiveEvent ev = new LiveEvent(seq, now, safeRun, safeType, safeTest, safeStatus, durationMs, safePayload);
            ring[(int) ((seq - 1L) % capacity)] = ev;
            publishedSeq = seq;
            MutableRunState state = runs.computeIfAbsent(safeRun, id -> new MutableRunState(id, now));
            updateRunStateLocked(state, safeType, safeStatus, now);
            return ev;
        } finally {
            lock.unlockWrite(stamp);
        }
    }

    private static void updateRunStateLocked(MutableRunState state, String safeType, String safeStatus, long now) {
        state.updatedAtMs = now;
        state.totalEvents++;
        if ("RUN_COMPLETED".equals(safeType) || "RUN_FAILED".equals(safeType)) {
            state.status = safeStatus.isEmpty() ? safeType : safeStatus;
        }
        if (safeType.startsWith("TEST")) {
            incrementTestCounter(state, safeStatus.toUpperCase(Locale.ROOT));
        }
    }

    private static void incrementTestCounter(MutableRunState state, String upperStatus) {
        switch (upperStatus) {
            case "PASSED" -> state.passed++;
            case "FAILED" -> state.failed++;
            case "SKIPPED" -> state.skipped++;
            case "FLAKY" -> state.flaky++;
            default -> {
                // non-terminal test status
            }
        }
    }

    private static String nonNull(String value, String fallback) {
        return value == null ? fallback : value;
    }

    /** Returns events strictly after {@code lastSeq}, reporting any overwritten ring-buffer gap. */
    public PollSlice pollSince(long lastSeq) {
        long stamp = lock.readLock();
        try {
            long latest = publishedSeq;
            if (latest == 0L || lastSeq >= latest) {
                return new PollSlice(Collections.emptyList(), 0L, latest);
            }
            long oldestAvailable = Math.max(1L, latest - capacity + 1L);
            long expectedFirst = Math.max(1L, lastSeq + 1L);
            long dropped = 0L;
            long start = expectedFirst;
            if (expectedFirst < oldestAvailable) {
                dropped = oldestAvailable - expectedFirst;
                start = oldestAvailable;
            }
            List<LiveEvent> out = new ArrayList<>((int) (latest - start + 1L));
            for (long s = start; s <= latest; s++) {
                LiveEvent ev = ring[(int) ((s - 1L) % capacity)];
                if (ev != null && ev.seq() == s) {
                    out.add(ev);
                }
            }
            return new PollSlice(out, dropped, latest);
        } finally {
            lock.unlockRead(stamp);
        }
    }

    /** Returns an immutable list of currently retained run state snapshots. */
    public List<RunStateSnapshot> snapshotRuns() {
        long stamp = lock.readLock();
        try {
            List<RunStateSnapshot> out = new ArrayList<>(runs.size());
            for (MutableRunState r : runs.values()) {
                out.add(r.snapshot());
            }
            return out;
        } finally {
            lock.unlockRead(stamp);
        }
    }

    /** Returns the latest published monotonic sequence ID. */
    public long latestSeq() {
        return publishedSeq;
    }

    /** Returns the bounded LRU run retention capacity. */
    public int retentionRuns() {
        return retentionRuns;
    }

    /** Resolves the append-only {@code events.ndjson} path for {@code runId} confined to {@code .shaft-dashboard/runs}. */
    public Path runEventsPath(String runId) {
        if (repoRoot == null) {
            throw new IllegalStateException("repoRoot is not configured for NDJSON persistence");
        }
        String raw = runId == null ? "" : runId.replaceAll("[^a-zA-Z0-9._-]", "_");
        while (raw.startsWith(".")) {
            raw = raw.substring(1);
        }
        String safe = (raw.isEmpty() || raw.contains("..")) ? "default-run" : raw;
        Path runsDir = repoRoot.resolve(".shaft-dashboard").resolve("runs").toAbsolutePath().normalize();
        Path resolved = runsDir.resolve(safe).resolve("events.ndjson").normalize();
        if (!resolved.startsWith(runsDir)) {
            throw new SecurityException("Run path escapes runs directory: " + runId);
        }
        return resolved;
    }

    /** Scrubs sensitive credentials and JWT tokens prior to event storage. */
    public static String redactSecrets(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = JWT_RE.matcher(raw).replaceAll("[REDACTED_JWT]");
        s = BEARER_RE.matcher(s).replaceAll("$1[REDACTED]");
        s = HEADER_SECRET_RE.matcher(s).replaceAll("$1$2[REDACTED]");
        s = KV_SECRET_RE.matcher(s).replaceAll("$1$2[REDACTED]");
        return s;
    }

    private void appendNdjson(LiveEvent ev) {
        Path path = runEventsPath(ev.runId());
        synchronized (fileLock) {
            try {
                Path parent = path.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(
                        path,
                        ev.toJson() + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.APPEND);
            } catch (IOException ignored) {
                // Best-effort persistence: never crash live test execution.
            }
        }
    }

    /**
     * Bounded reader returning only the trailing {@code maxBytes} of {@code audit.jsonl}.
     */
    public static final class AuditTailReader {
        private AuditTailReader() {
        }

        /** Reads complete non-blank lines from the trailing {@code maxBytes} window of {@code auditFile}. */
        public static List<String> readTailLines(Path auditFile, int maxBytes) throws IOException {
            if (auditFile == null || !Files.isRegularFile(auditFile) || Files.isSymbolicLink(auditFile)) {
                return Collections.emptyList();
            }
            int limit = Math.max(1, maxBytes);
            try (RandomAccessFile raf = new RandomAccessFile(auditFile.toFile(), "r")) {
                return decodeTailSlice(raf, limit);
            }
        }

        private static List<String> decodeTailSlice(RandomAccessFile raf, int limit) throws IOException {
            long len = raf.length();
            if (len <= 0L) {
                return Collections.emptyList();
            }
            long start = Math.max(0L, len - limit);
            boolean startsAtBoundary = isLineBoundary(raf, start);
            byte[] buf = new byte[(int) (len - start)];
            raf.seek(start);
            raf.readFully(buf);
            int offset = findLineStartOffset(buf, startsAtBoundary);
            if (offset < 0) {
                return Collections.emptyList();
            }
            return splitNonBlankLines(new String(buf, offset, buf.length - offset, StandardCharsets.UTF_8));
        }

        private static boolean isLineBoundary(RandomAccessFile raf, long start) throws IOException {
            if (start == 0L) {
                return true;
            }
            raf.seek(start - 1L);
            return raf.readByte() == '\n';
        }

        private static int findLineStartOffset(byte[] buf, boolean startsAtBoundary) {
            if (startsAtBoundary) {
                return 0;
            }
            for (int i = 0; i < buf.length; i++) {
                if (buf[i] == '\n') {
                    return i + 1;
                }
            }
            return -1;
        }

        private static List<String> splitNonBlankLines(String text) {
            List<String> lines = new ArrayList<>();
            for (String line : text.split("\\R", -1)) {
                if (!line.isBlank()) {
                    lines.add(line);
                }
            }
            return lines;
        }
    }

    static String esc(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
