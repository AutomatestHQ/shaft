package com.shaft.tools.io.internal;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Pure-JDK 25 deterministic step state-diff recorder and {@code exportTestCaseJson}
 * failure-replay fixture generator (#8580).
 *
 * <p>Records declared {@code reads} and {@code writes} context keys around multi-step actions,
 * symmetrically redacts sensitive keys and credential tokens on both inputs and outputs
 * (including failed steps), and produces a deterministic JSON replay fixture suitable for
 * Allure attachment and bounded {@code 2,000}-char MCP previewing.</p>
 */
public final class StateDiffFixtureExporter {
    /** Default character budget for MCP replay fixture previews. */
    public static final int DEFAULT_MCP_PREVIEW_CHARS = 2_000;
    private static final String REDACTED = "[REDACTED]";
    private static final Set<String> SENSITIVE_KEY_TOKENS = Set.of(
            "password", "passwd", "secret", "token", "auth", "cookie",
            "apikey", "api_key", "api-key", "bearer", "otp", "cvv", "ssn");
    private static final Pattern SECRET_VALUE_PATTERN = Pattern.compile(
            "(?i)(?:bearer[ \\t]++[A-Za-z0-9._~+/=-]++|AIza[0-9A-Za-z_-]{10,}+|sk-[A-Za-z0-9_-]{10,}+)");

    /** Kind of state mutation observed across one step. */
    public enum DiffKind {
        ADDED,
        REMOVED,
        MODIFIED
    }

    /**
     * One deterministic key-level difference between pre-step and post-step state.
     *
     * @param kind mutation kind
     * @param before previous value (redacted), or {@code null} when added
     * @param after new value (redacted), or {@code null} when removed
     */
    public record StateChange(DiffKind kind, @Nullable String before, @Nullable String after) {
    }

    /**
     * One recorded action step with declared read/write keys and pre/post state maps.
     *
     * @param stepId stable step identifier
     * @param reads declared context keys read by this step
     * @param writes declared context keys written by this step
     * @param beforeState state slice captured prior to step execution
     * @param afterState state slice captured after step execution
     * @param failed {@code true} when this step failed
     * @param failureReason optional failure message (scrubbed)
     */
    public record StepSnapshot(
            String stepId,
            Set<String> reads,
            Set<String> writes,
            Map<String, String> beforeState,
            Map<String, String> afterState,
            boolean failed,
            @Nullable String failureReason) {

        /** Normalizes collections and symmetrically scrubs sensitive values. */
        public StepSnapshot {
            Objects.requireNonNull(stepId, "stepId");
            if (stepId.isBlank()) {
                throw new IllegalArgumentException("stepId must not be blank");
            }
            reads = reads == null ? Set.of() : Set.copyOf(new TreeSet<>(reads));
            writes = writes == null ? Set.of() : Set.copyOf(new TreeSet<>(writes));
            beforeState = Map.copyOf(sanitizeState(beforeState));
            afterState = Map.copyOf(sanitizeState(afterState));
            failureReason = failureReason == null ? null : scrubValue(failureReason);
        }
    }

    private StateDiffFixtureExporter() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Computes deterministic sorted key-level differences between two sanitized state slices.
     *
     * @param before pre-step state
     * @param after post-step state
     * @return sorted immutable map of changed keys to {@link StateChange}
     */
    public static Map<String, StateChange> diffState(
            @Nullable Map<String, String> before, @Nullable Map<String, String> after) {
        Map<String, String> left = sanitizeState(before);
        Map<String, String> right = sanitizeState(after);
        TreeSet<String> allKeys = new TreeSet<>(left.keySet());
        allKeys.addAll(right.keySet());
        Map<String, StateChange> diffs = new LinkedHashMap<>();
        for (String key : allKeys) {
            boolean inLeft = left.containsKey(key);
            boolean inRight = right.containsKey(key);
            String lVal = left.get(key);
            String rVal = right.get(key);
            if (!inLeft && inRight) {
                diffs.put(key, new StateChange(DiffKind.ADDED, null, rVal));
            } else if (inLeft && !inRight) {
                diffs.put(key, new StateChange(DiffKind.REMOVED, lVal, null));
            } else if (!Objects.equals(lVal, rVal)) {
                diffs.put(key, new StateChange(DiffKind.MODIFIED, lVal, rVal));
            }
        }
        return Map.copyOf(diffs);
    }

    /**
     * Exports a standalone deterministic JSON replay fixture capturing declared reads/writes
     * and sanitized per-step state diffs.
     *
     * @param testName canonical test or scenario identifier
     * @param steps ordered list of recorded steps
     * @return deterministic UTF-8 JSON fixture string
     */
    public static String exportTestCaseJson(String testName, List<StepSnapshot> steps) {
        Objects.requireNonNull(testName, "testName");
        if (testName.isBlank()) {
            throw new IllegalArgumentException("testName must not be blank");
        }
        List<StepSnapshot> safeSteps = steps == null ? List.of() : steps;
        StringBuilder sb = new StringBuilder();
        sb.append("{\"schema\":\"shaft.replay-fixture/v1\",\"testName\":\"")
                .append(escapeJson(testName)).append("\",\"steps\":[");
        for (int i = 0; i < safeSteps.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendStepJson(sb, safeSteps.get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    /**
     * Truncates a serialized fixture JSON to {@code maxChars} for bounded MCP responses.
     *
     * @param fixtureJson serialized replay fixture
     * @param maxChars maximum characters (defaults to {@link #DEFAULT_MCP_PREVIEW_CHARS} if {@code <= 0})
     * @return bounded preview string
     */
    public static String toMcpPreview(@Nullable String fixtureJson, int maxChars) {
        if (fixtureJson == null || fixtureJson.isEmpty()) {
            return "";
        }
        int limit = maxChars <= 0 ? DEFAULT_MCP_PREVIEW_CHARS : maxChars;
        if (fixtureJson.length() <= limit) {
            return fixtureJson;
        }
        String suffix = "...[truncated]";
        if (limit <= suffix.length()) {
            return fixtureJson.substring(0, limit);
        }
        return fixtureJson.substring(0, limit - suffix.length()) + suffix;
    }

    private static void appendStepJson(StringBuilder sb, StepSnapshot step) {
        sb.append("{\"stepId\":\"").append(escapeJson(step.stepId())).append('"');
        sb.append(",\"failed\":").append(step.failed());
        String reason = step.failureReason();
        if (reason != null) {
            sb.append(",\"failureReason\":\"").append(escapeJson(reason)).append('"');
        }
        sb.append(",\"reads\":");
        appendStringArray(sb, new ArrayList<>(step.reads()));
        sb.append(",\"writes\":");
        appendStringArray(sb, new ArrayList<>(step.writes()));
        sb.append(",\"diff\":{");
        Map<String, StateChange> diffs = diffState(step.beforeState(), step.afterState());
        int idx = 0;
        for (Map.Entry<String, StateChange> entry : diffs.entrySet()) {
            if (idx++ > 0) {
                sb.append(',');
            }
            StateChange change = entry.getValue();
            sb.append('"').append(escapeJson(entry.getKey())).append("\":{\"kind\":\"")
                    .append(change.kind().name()).append('"');
            String before = change.before();
            if (before != null) {
                sb.append(",\"before\":\"").append(escapeJson(before)).append('"');
            }
            String after = change.after();
            if (after != null) {
                sb.append(",\"after\":\"").append(escapeJson(after)).append('"');
            }
            sb.append('}');
        }
        sb.append("}}");
    }

    private static void appendStringArray(StringBuilder sb, List<String> items) {
        sb.append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(escapeJson(items.get(i))).append('"');
        }
        sb.append(']');
    }

    private static Map<String, String> sanitizeState(@Nullable Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        TreeMap<String, String> clean = new TreeMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            String value = entry.getValue();
            if (isSensitiveKey(key)) {
                clean.put(key, REDACTED);
            } else {
                clean.put(key, value == null ? "" : scrubValue(value));
            }
        }
        return Map.copyOf(clean);
    }

    private static boolean isSensitiveKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        for (String token : SENSITIVE_KEY_TOKENS) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static String scrubValue(String value) {
        return SECRET_VALUE_PATTERN.matcher(value).replaceAll(REDACTED);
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
