package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Per-call authorization enforcer for batched {@code shaft-mcp} tool sequences (closing the
 * Kilo Code {@code CVE-2026-79403} scripted batch bypass and {@code GHSA-f2g4} sensitive-arg
 * dry-run visibility gap, #8611 / #8613).
 */
public final class McpBatchPolicyEnforcer {
    /** Stable policy refusal reason when an unapproved mutating step appears inside a batch. */
    public static final String UNLEASED_MUTATION_FORBIDDEN = "UNLEASED_MUTATION_FORBIDDEN";
    /** Maximum number of steps permitted in a single batch evaluation. */
    public static final int MAX_BATCH_STEPS = 64;

    private static final int MAX_SCAN_DEPTH = 8;
    private static final Set<String> SENSITIVE_KEY_TOKENS = Set.of(
            "password", "passwd", "secret", "token", "key", "auth", "cookie", "credential", "command", "script", "sql");

    private McpBatchPolicyEnforcer() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * One step inside a batched MCP call sequence. Preserves null values cleanly via
     * {@link Collections#unmodifiableMap} over a {@link LinkedHashMap}.
     *
     * @param toolName  exact MCP tool name
     * @param arguments argument map passed to that step
     */
    public record BatchStep(String toolName, Map<String, Object> arguments) {
        /** Defensive copy constructor preserving optional null values. */
        public BatchStep {
            arguments = arguments == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(arguments));
        }

        /** Returns an unmodifiable view of step arguments. */
        @Override
        public Map<String, Object> arguments() {
            return Collections.unmodifiableMap(new LinkedHashMap<>(arguments));
        }
    }

    /**
     * Per-step pre-execution dry-run summary listing parameter keys and redacting secret values.
     *
     * @param index               0-based step index
     * @param toolName            normalized tool name
     * @param readOnly            true when {@code readOnlyHint == true} in {@code tool-index.json}
     * @param approved            true when step is permitted under current lease/approval set
     * @param sensitiveParameters sensitive parameter paths with values redacted to {@code [vault]}
     */
    public record StepDryRunSummary(
            int index,
            String toolName,
            boolean readOnly,
            boolean approved,
            Map<String, String> sensitiveParameters) {
        /** Defensive copy constructor. */
        public StepDryRunSummary {
            sensitiveParameters = sensitiveParameters == null ? Map.of() : Map.copyOf(sensitiveParameters);
        }

        /** Returns an unmodifiable copy of sensitive parameter descriptors. */
        @Override
        public Map<String, String> sensitiveParameters() {
            return Map.copyOf(sensitiveParameters);
        }
    }

    /**
     * Aggregate batch authorization evaluation result.
     *
     * @param allowed       true only when EVERY step in the batch passed policy evaluation
     * @param refusalCode   {@link #UNLEASED_MUTATION_FORBIDDEN} when denied, otherwise {@code ""}
     * @param deniedSteps   tool names of denied mutating steps
     * @param dryRunSummary per-step dry-run metadata including sensitive parameter summaries
     */
    public record BatchPolicyDecision(
            boolean allowed,
            String refusalCode,
            List<String> deniedSteps,
            List<StepDryRunSummary> dryRunSummary) {
        /** Defensive copy constructor. */
        public BatchPolicyDecision {
            deniedSteps = deniedSteps == null ? List.of() : List.copyOf(deniedSteps);
            dryRunSummary = dryRunSummary == null ? List.of() : List.copyOf(dryRunSummary);
        }
    }

    /**
     * Evaluates every sub-operation in {@code steps} individually against {@code readOnlyHint} and
     * explicit per-tool approvals, failing closed on null/oversized batches, null elements,
     * unleased mutating steps, and nested {@code shaft_call_tool} targets.
     *
     * @param steps                 ordered batch steps (non-null, size &lt;= {@link #MAX_BATCH_STEPS})
     * @param approvedMutatingTools explicit set of leased/approved mutating tool names (empty = read-only)
     * @param readOnlyMode          true when global {@code SHAFT_MCP_READ_ONLY=1} blocks all mutations
     * @return deterministic {@link BatchPolicyDecision}
     */
    public static BatchPolicyDecision evaluate(
            @Nullable List<BatchStep> steps,
            @Nullable Set<String> approvedMutatingTools,
            boolean readOnlyMode) {
        if (steps == null || steps.size() > MAX_BATCH_STEPS) {
            return new BatchPolicyDecision(
                    false, UNLEASED_MUTATION_FORBIDDEN,
                    List.of(steps == null ? "null_batch" : "batch_size_exceeded"), List.of());
        }
        Set<String> approvedSet = normalizeApproved(approvedMutatingTools);
        List<String> denied = new ArrayList<>();
        List<StepDryRunSummary> summaries = new ArrayList<>(steps.size());
        for (int i = 0; i < steps.size(); i++) {
            evaluateStep(i, steps.get(i), approvedSet, readOnlyMode, denied, summaries);
        }
        boolean allAllowed = denied.isEmpty();
        return new BatchPolicyDecision(
                allAllowed, allAllowed ? "" : UNLEASED_MUTATION_FORBIDDEN, denied, summaries);
    }

    /**
     * Recursively summarizes sensitive parameter keys across nested maps and collections for
     * pre-execution dry-run approval without leaking raw secrets.
     *
     * @param args step arguments
     * @return map of sensitive parameter path -> redacted descriptor
     */
    public static Map<String, String> summarizeSensitiveParameters(@Nullable Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return Map.of();
        }
        Map<String, String> summary = new LinkedHashMap<>();
        scanMap("", args, 0, summary);
        return Map.copyOf(summary);
    }

    private static void evaluateStep(
            int index,
            @Nullable BatchStep step,
            Set<String> approvedSet,
            boolean readOnlyMode,
            List<String> denied,
            List<StepDryRunSummary> summaries) {
        if (step == null) {
            denied.add("null_step@" + index);
            summaries.add(new StepDryRunSummary(index, "null_step", false, false, Map.of()));
            return;
        }
        String effectiveTarget = resolveEffectiveTarget(step);
        boolean readOnly = !effectiveTarget.isEmpty() && McpToolsets.isToolReadOnly(effectiveTarget);
        boolean stepAllowed = readOnly || (!readOnlyMode && !effectiveTarget.isEmpty() && approvedSet.contains(effectiveTarget));
        if (!stepAllowed) {
            denied.add(effectiveTarget.isEmpty() ? "blank_tool@" + index : effectiveTarget);
        }
        summaries.add(new StepDryRunSummary(
                index, effectiveTarget, readOnly, stepAllowed, summarizeSensitiveParameters(step.arguments())));
    }

    private static String resolveEffectiveTarget(BatchStep step) {
        String name = step.toolName() == null ? "" : step.toolName().trim().toLowerCase(Locale.ROOT);
        if (!"shaft_call_tool".equals(name)) {
            return name;
        }
        Object inner = step.arguments().get("name");
        if (inner instanceof String s && !s.isBlank()) {
            String innerName = s.trim().toLowerCase(Locale.ROOT);
            return "shaft_call_tool".equals(innerName) ? "" : innerName;
        }
        return "";
    }

    private static void scanMap(String prefix, Map<?, ?> map, int depth, Map<String, String> out) {
        if (depth >= MAX_SCAN_DEPTH) {
            return;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = entry.getKey() == null ? "" : String.valueOf(entry.getKey());
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            Object val = entry.getValue();
            if (isSensitiveKey(key)) {
                int len = val == null ? 0 : String.valueOf(val).length();
                out.put(path, "[vault:len=" + len + "]");
            } else if (val instanceof Map<?, ?> nestedMap) {
                scanMap(path, nestedMap, depth + 1, out);
            } else if (val instanceof Collection<?> coll) {
                scanCollection(path, coll, depth + 1, out);
            }
        }
    }

    private static void scanCollection(String prefix, Collection<?> coll, int depth, Map<String, String> out) {
        if (depth >= MAX_SCAN_DEPTH) {
            return;
        }
        int idx = 0;
        for (Object elem : coll) {
            String itemPath = prefix + "[" + idx++ + "]";
            if (elem instanceof Map<?, ?> nestedMap) {
                scanMap(itemPath, nestedMap, depth + 1, out);
            } else if (elem instanceof Collection<?> nestedColl) {
                scanCollection(itemPath, nestedColl, depth + 1, out);
            }
        }
    }

    private static boolean isSensitiveKey(@Nullable String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (String token : SENSITIVE_KEY_TOKENS) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> normalizeApproved(@Nullable Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        return raw.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
