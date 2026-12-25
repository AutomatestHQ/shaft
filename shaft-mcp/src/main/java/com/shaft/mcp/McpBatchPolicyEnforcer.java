package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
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

    private static final Set<String> SENSITIVE_KEY_TOKENS = Set.of(
            "password", "passwd", "secret", "token", "key", "auth", "cookie", "credential", "command", "script", "sql");

    private McpBatchPolicyEnforcer() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * One step inside a batched MCP call sequence.
     *
     * @param toolName  exact MCP tool name
     * @param arguments argument map passed to that step
     */
    public record BatchStep(String toolName, Map<String, Object> arguments) {
        /** Defensive copy constructor. */
        public BatchStep {
            arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
        }
    }

    /**
     * Per-step pre-execution dry-run summary listing parameter keys and redacting secret values.
     *
     * @param index               0-based step index
     * @param toolName            normalized tool name
     * @param readOnly            true when {@code readOnlyHint == true} in {@code tool-index.json}
     * @param approved            true when step is permitted under current lease/approval set
     * @param sensitiveParameters sensitive parameter names with values redacted to {@code [vault]}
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
     * explicit per-tool approvals, failing closed on any unleased mutating operation.
     *
     * @param steps                ordered batch steps
     * @param approvedMutatingTools explicit set of leased/approved mutating tool names (empty = read-only)
     * @param readOnlyMode         true when global {@code SHAFT_MCP_READ_ONLY=1} blocks all mutations
     * @return deterministic {@link BatchPolicyDecision}
     */
    public static BatchPolicyDecision evaluate(
            List<BatchStep> steps,
            @Nullable Set<String> approvedMutatingTools,
            boolean readOnlyMode) {
        Set<String> approvedSet = normalizeApproved(approvedMutatingTools);
        List<String> denied = new ArrayList<>();
        List<StepDryRunSummary> summaries = new ArrayList<>();
        if (steps != null) {
            for (int i = 0; i < steps.size(); i++) {
                BatchStep step = steps.get(i);
                String name = step.toolName() == null ? "" : step.toolName().trim().toLowerCase(Locale.ROOT);
                boolean readOnly = McpToolsets.isToolReadOnly(name);
                boolean stepAllowed = readOnly || (!readOnlyMode && approvedSet.contains(name));
                if (!stepAllowed) {
                    denied.add(name);
                }
                summaries.add(new StepDryRunSummary(
                        i, name, readOnly, stepAllowed, summarizeSensitiveParameters(step.arguments())));
            }
        }
        boolean allAllowed = denied.isEmpty();
        return new BatchPolicyDecision(
                allAllowed,
                allAllowed ? "" : UNLEASED_MUTATION_FORBIDDEN,
                denied,
                summaries);
    }

    /**
     * Summarizes sensitive parameter keys for pre-execution dry-run approval without leaking raw secrets.
     *
     * @param args step arguments
     * @return map of sensitive parameter key -> redacted descriptor
     */
    public static Map<String, String> summarizeSensitiveParameters(@Nullable Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return Map.of();
        }
        Map<String, String> summary = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String key = entry.getKey();
            if (isSensitiveKey(key)) {
                Object val = entry.getValue();
                int len = val == null ? 0 : String.valueOf(val).length();
                summary.put(key, "[vault:len=" + len + "]");
            }
        }
        return Map.copyOf(summary);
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
