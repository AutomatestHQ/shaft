package com.shaft.validation.web.seo;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Render query-budget &amp; N+1 regression guard capping total and duplicate REST/GraphQL
 * network calls observed during a single page render (#8597).
 */
public final class NetworkQueryBudgetGuard {

    /**
     * One captured network request event.
     *
     * @param method HTTP method (for example {@code GET}, {@code POST})
     * @param endpoint normalized endpoint path or GraphQL operation key
     */
    public record RequestCall(String method, String endpoint) {
    }

    /**
     * Verdict summarizing total calls, worst duplicate count, and budget violations.
     *
     * @param passed {@code true} when total and duplicate budgets hold
     * @param totalRequests total requests evaluated
     * @param maxObservedDuplicates highest repeat count for any single {@code method + endpoint}
     * @param violations ordered violation messages
     */
    public record BudgetVerdict(
            boolean passed,
            int totalRequests,
            int maxObservedDuplicates,
            List<String> violations) {
        /** Seals violations immutably. */
        public BudgetVerdict {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    private NetworkQueryBudgetGuard() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Evaluates observed network requests against total and duplicate-call caps.
     *
     * @param requests requests captured during a page render
     * @param maxRequests maximum allowed total requests
     * @param maxDuplicateEndpointCalls maximum allowed identical {@code method + endpoint} calls
     * @return deterministic {@link BudgetVerdict}
     */
    public static BudgetVerdict evaluate(
            @Nullable List<RequestCall> requests, int maxRequests, int maxDuplicateEndpointCalls) {
        if (maxRequests < 0 || maxDuplicateEndpointCalls < 1) {
            throw new IllegalArgumentException("maxRequests must be >= 0 and maxDuplicateEndpointCalls >= 1");
        }
        List<RequestCall> safe = requests == null ? List.of() : requests;
        Map<String, Integer> counts = countCalls(safe);
        int validRequests = counts.values().stream().mapToInt(Integer::intValue).sum();
        List<String> violations = new ArrayList<>();
        if (validRequests > maxRequests) {
            violations.add("Total network requests " + validRequests + " exceeded budget " + maxRequests);
        }
        int worstDup = checkDuplicateBudgets(counts, maxDuplicateEndpointCalls, violations);
        return new BudgetVerdict(violations.isEmpty(), validRequests, worstDup, List.copyOf(violations));
    }

    private static Map<String, Integer> countCalls(List<RequestCall> calls) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (RequestCall call : calls) {
            if (call != null) {
                String method = call.method() == null ? "GET" : call.method().trim().toUpperCase(Locale.ROOT);
                counts.merge(method + " " + normalizeEndpoint(call.endpoint()), 1, Integer::sum);
            }
        }
        return counts;
    }

    private static int checkDuplicateBudgets(
            Map<String, Integer> counts, int maxDuplicateEndpointCalls, List<String> violations) {
        int worstDup = 0;
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            int count = entry.getValue();
            if (count > worstDup) {
                worstDup = count;
            }
            if (count > maxDuplicateEndpointCalls) {
                violations.add("N+1 duplicate query budget exceeded: " + entry.getKey()
                        + " called " + count + " times (max " + maxDuplicateEndpointCalls + ")");
            }
        }
        return worstDup;
    }

    private static String normalizeEndpoint(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "/";
        }
        int queryIdx = raw.indexOf('?');
        return queryIdx >= 0 ? raw.substring(0, queryIdx) : raw;
    }
}
