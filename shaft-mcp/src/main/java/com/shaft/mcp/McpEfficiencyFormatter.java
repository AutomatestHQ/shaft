package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Observation-efficiency and KV-cache determinism helpers for {@code shaft-mcp} (#8594):
 * canonical alphabetical tool/property JSON serialization, content-addressed AXTree delta-diffing
 * ({@code sinceTreeSha256}), and {@code head_5 + root_cause_tail_15} stack-trace spill pointers.
 */
public final class McpEfficiencyFormatter {
    /** Leading lines preserved when spilling a verbose WebDriver/Appium failure log. */
    public static final int HEAD_LINES = 5;
    /** Trailing root-cause lines preserved when spilling a verbose failure log. */
    public static final int ROOT_CAUSE_TAIL_LINES = 15;
    /** Default batched spill window size ({@code M = 10}). */
    public static final int DEFAULT_BATCH_SIZE = 10;

    /**
     * Result of content-addressed AXTree delta-diffing.
     *
     * @param treeSha256 SHA-256 hex digest of {@code currentTree}
     * @param deltaApplied {@code true} when {@code sinceTreeSha256} matched {@code previousTree}
     * @param payload compact delta lines or full tree snapshot
     */
    public record AxDeltaResult(String treeSha256, boolean deltaApplied, String payload) {
    }

    private McpEfficiencyFormatter() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Serializes a map deterministically with recursively sorted keys so MCP tool definitions
     * and property payloads never invalidate host prompt KV caches mid-session.
     *
     * @param value object, map, list, or primitive to serialize
     * @return canonical deterministic JSON string
     */
    public static String canonicalJson(@Nullable Object value) {
        StringBuilder sb = new StringBuilder();
        appendCanonical(sb, value);
        return sb.toString();
    }

    private static void appendCanonical(StringBuilder sb, @Nullable Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean) {
            sb.append(value);
        } else if (value instanceof Double d) {
            sb.append(Double.isFinite(d) ? d : "null");
        } else if (value instanceof Float f) {
            sb.append(Float.isFinite(f) ? f : "null");
        } else if (value instanceof Number) {
            sb.append(value);
        } else if (value instanceof String s) {
            sb.append('"').append(escapeJson(s)).append('"');
        } else if (value instanceof Map<?, ?> map) {
            appendMap(sb, map);
        } else if (value instanceof Iterable<?> iterable) {
            appendIterable(sb, iterable);
        } else {
            sb.append('"').append(escapeJson(String.valueOf(value))).append('"');
        }
    }

    private static void appendMap(StringBuilder sb, Map<?, ?> map) {
        TreeMap<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null) {
                sorted.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        sb.append('{');
        int i = 0;
        for (Map.Entry<String, Object> entry : sorted.entrySet()) {
            if (i++ > 0) {
                sb.append(',');
            }
            sb.append('"').append(escapeJson(entry.getKey())).append("\":");
            appendCanonical(sb, entry.getValue());
        }
        sb.append('}');
    }

    private static void appendIterable(StringBuilder sb, Iterable<?> iterable) {
        sb.append('[');
        int i = 0;
        for (Object item : iterable) {
            if (i++ > 0) {
                sb.append(',');
            }
            appendCanonical(sb, item);
        }
        sb.append(']');
    }

    /**
     * Computes a content-addressed AXTree delta when {@code sinceTreeSha256} matches the
     * SHA-256 of {@code previousTree}; otherwise returns the full current tree snapshot.
     *
     * @param currentTree latest serialized AXTree
     * @param previousTree previously observed AXTree, if cached
     * @param sinceTreeSha256 caller-provided baseline digest
     * @return delta or full snapshot paired with {@code currentTree}'s SHA-256 digest
     */
    public static AxDeltaResult diffAxTree(
            @Nullable String currentTree,
            @Nullable String previousTree,
            @Nullable String sinceTreeSha256) {
        String curr = currentTree == null ? "" : currentTree;
        String currSha = sha256Hex(curr);
        if (previousTree == null || sinceTreeSha256 == null || sinceTreeSha256.isBlank()) {
            return new AxDeltaResult(currSha, false, curr);
        }
        String prevSha = sha256Hex(previousTree);
        if (!MessageDigest.isEqual(
                prevSha.getBytes(StandardCharsets.UTF_8),
                sinceTreeSha256.trim().getBytes(StandardCharsets.UTF_8))) {
            return new AxDeltaResult(currSha, false, curr);
        }
        if (MessageDigest.isEqual(
                currSha.getBytes(StandardCharsets.UTF_8),
                prevSha.getBytes(StandardCharsets.UTF_8))) {
            return new AxDeltaResult(currSha, true, "UNCHANGED @" + currSha.substring(0, 12));
        }
        String delta = computeLineDelta(previousTree, curr);
        if (delta.isEmpty()) {
            return new AxDeltaResult(currSha, false, curr);
        }
        return new AxDeltaResult(currSha, true, delta);
    }

    private static String computeLineDelta(String prev, String curr) {
        String[] prevLines = prev.split("\\R", -1);
        String[] currLines = curr.split("\\R", -1);
        int maxLen = Math.max(prevLines.length, currLines.length);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < maxLen; i++) {
            String p = i < prevLines.length ? prevLines[i] : null;
            String c = i < currLines.length ? currLines[i] : null;
            if (p != null && p.equals(c)) {
                continue;
            }
            if (p != null && !p.isEmpty()) {
                out.append("- ").append(p).append('\n');
            }
            if (c != null && !c.isEmpty()) {
                out.append("+ ").append(c).append('\n');
            }
        }
        return out.toString();
    }

    /**
     * Applies {@code head_5 + root_cause_tail_15} spill masking to verbose WebDriver/Appium logs.
     *
     * @param rawLog raw multi-line stack trace or execution log
     * @param spillPointer optional on-disk file path containing the full unmasked log
     * @return compact summary preserving the leading 5 lines and trailing 15 root-cause lines
     */
    public static String spillStackTrace(@Nullable String rawLog, @Nullable Path spillPointer) {
        if (rawLog == null || rawLog.isEmpty()) {
            return "";
        }
        String[] lines = rawLog.split("\\R", -1);
        if (lines.length <= HEAD_LINES + ROOT_CAUSE_TAIL_LINES) {
            return rawLog;
        }
        int omitted = lines.length - (HEAD_LINES + ROOT_CAUSE_TAIL_LINES);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < HEAD_LINES; i++) {
            out.append(lines[i]).append('\n');
        }
        out.append("... [omitted ").append(omitted).append(" lines");
        if (spillPointer != null) {
            out.append("; full_log=").append(spillPointer);
        }
        out.append("] ...\n");
        for (int i = lines.length - ROOT_CAUSE_TAIL_LINES; i < lines.length; i++) {
            out.append(lines[i]);
            if (i + 1 < lines.length) {
                out.append('\n');
            }
        }
        return out.toString();
    }

    /**
     * Masks a batch of verbose failure logs capped to {@code batchSize} entries ({@code M = 10} default).
     *
     * @param logs raw log entries
     * @param batchSize maximum entries retained per batch
     * @param spillDir optional spill directory prefix
     * @return immutable list of compact masked summaries
     */
    public static List<String> batchSpillLogs(
            @Nullable List<String> logs, int batchSize, @Nullable Path spillDir) {
        if (logs == null || logs.isEmpty()) {
            return List.of();
        }
        int cap = batchSize <= 0 ? DEFAULT_BATCH_SIZE : batchSize;
        int limit = Math.min(logs.size(), cap);
        List<String> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            Path pointer = spillDir == null ? null : spillDir.resolve("failure-" + (i + 1) + ".log");
            out.add(spillStackTrace(logs.get(i), pointer));
        }
        return List.copyOf(out);
    }

    /**
     * Computes the lowercase SHA-256 hex digest of UTF-8 text.
     *
     * @param text input text
     * @return 64-character lowercase SHA-256 hex string
     */
    public static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String escapeJson(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c >= 0x20) {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
