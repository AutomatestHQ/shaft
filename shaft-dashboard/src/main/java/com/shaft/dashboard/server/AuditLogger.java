package com.shaft.dashboard.server;

import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.HostEnvSupport;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Append-only JSONL security audit logger persisted under {@code .shaft-dashboard/audit.jsonl}
 * (POSIX {@code 0600}). Never logs tokens, passwords, or secret payloads.
 */
public final class AuditLogger {

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 1000;
    static final int DEFAULT_TAIL_MAX_BYTES = 512 * 1024;

    private final Path auditFile;
    private final int maxTailBytes;
    private final Object writeLock = new Object();

    /** Creates an audit logger storing events under {@code <repoRoot>/.shaft-dashboard/audit.jsonl}. */
    public AuditLogger(Path repoRoot) {
        this(repoRoot, DEFAULT_TAIL_MAX_BYTES);
    }

    AuditLogger(Path repoRoot, int maxTailBytes) {
        this.auditFile = repoRoot.toAbsolutePath().normalize().resolve(".shaft-dashboard/audit.jsonl");
        this.maxTailBytes = Math.max(64, maxTailBytes);
    }

    /** Returns the backing audit JSONL file path. */
    public Path getAuditFile() {
        return auditFile;
    }

    /**
     * Appends an audit event line to {@code audit.jsonl}.
     *
     * @param actor      authenticated actor or {@code anonymous}
     * @param role       role name or {@code NONE}
     * @param action     HTTP method + path
     * @param target     non-secret resource target
     * @param httpStatus HTTP status code
     * @param decision   {@code ALLOW} or {@code DENY}
     */
    public void record(
            @Nullable String actor,
            @Nullable String role,
            String action,
            @Nullable String target,
            int httpStatus,
            String decision) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("timestamp", Instant.now().toString());
        entry.put("actor", sanitizeField(actor, "anonymous", 120));
        entry.put("role", sanitizeField(role, "NONE", 32));
        entry.put("action", sanitizeField(action, "UNKNOWN", 160));
        entry.put("target", sanitizeField(target, "", 240));
        entry.put("status", httpStatus);
        entry.put("decision", sanitizeField(decision, "DENY", 16));

        String line = DashboardJson.stringify(entry) + "\n";
        synchronized (writeLock) {
            try {
                Path parent = auditFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                boolean created = !Files.exists(auditFile);
                Files.writeString(
                        auditFile,
                        line,
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.APPEND);
                if (created) {
                    HostEnvSupport.applyOwnerOnlyPermissions(auditFile);
                }
            } catch (IOException ignored) {
                // Audit logging failure must not crash request handling.
            }
        }
    }

    /**
     * Reads up to {@code limit} most recent audit events (newest first).
     */
    public Map<String, Object> readRecent(int requestedLimit) {
        int limit = requestedLimit <= 0 ? DEFAULT_LIMIT : Math.min(requestedLimit, MAX_LIMIT);
        List<Map<String, Object>> parsed = parseRecentEntries(readAllAuditLines(), limit);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("auditFile", ".shaft-dashboard/audit.jsonl");
        out.put("limit", limit);
        out.put("count", parsed.size());
        out.put("entries", Collections.unmodifiableList(parsed));
        return out;
    }

    private List<String> readAllAuditLines() {
        synchronized (writeLock) {
            if (!Files.isRegularFile(auditFile) || Files.isSymbolicLink(auditFile)) {
                return List.of();
            }
            try (RandomAccessFile raf = new RandomAccessFile(auditFile.toFile(), "r")) {
                return decodeTailSlice(raf, maxTailBytes);
            } catch (IOException ignored) {
                // Unreadable log returns empty list.
                return List.of();
            }
        }
    }

    private static List<String> decodeTailSlice(RandomAccessFile raf, int limitBytes) throws IOException {
        long len = raf.length();
        if (len <= 0L) {
            return List.of();
        }
        long start = Math.max(0L, len - limitBytes);
        boolean startsAtBoundary = isLineBoundary(raf, start);
        byte[] buf = new byte[(int) (len - start)];
        raf.seek(start);
        raf.readFully(buf);
        int offset = findLineStartOffset(buf, startsAtBoundary);
        if (offset < 0) {
            return List.of();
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

    private static List<Map<String, Object>> parseRecentEntries(List<String> lines, int limit) {
        List<Map<String, Object>> parsed = new ArrayList<>();
        int start = Math.max(0, lines.size() - limit);
        for (int i = lines.size() - 1; i >= start; i--) {
            Map<String, Object> entry = parseAuditLine(lines.get(i));
            if (entry != null) {
                parsed.add(entry);
            }
        }
        return parsed;
    }

    private static @Nullable Map<String, Object> parseAuditLine(String raw) {
        String line = raw.trim();
        if (line.isEmpty()) {
            return null;
        }
        try {
            return DashboardJson.parseObject(line);
        } catch (IllegalArgumentException ignored) {
            // Skip malformed audit line without breaking query.
            return null;
        }
    }

    private static String sanitizeField(@Nullable String raw, String fallback, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').replace('\0', ' ').trim();
        if (cleaned.length() > maxLen) {
            return cleaned.substring(0, maxLen);
        }
        return cleaned;
    }
}
