package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Clean-room MCP pre-execution unit-budget and secret-echo guard (+0 Maven runtime deps).
 *
 * <p>Implements the {@code search -> inspect schema & cost -> budget-check -> execute} contract
 * so agents inspect deterministic tool cost metadata before execution and fail closed when a retry
 * loop exceeds the session's configured unit ceiling, overflows arithmetic bounds, or attempts to
 * echo raw bearer/API tokens anywhere inside tool arguments.</p>
 */
public final class ToolExecutionCostGate {
    /** Decision code emitted when a tool invocation would exceed the session unit ceiling. */
    public static final String ERR_BUDGET_EXCEEDED = "SHAFT_MCP_UNIT_BUDGET_EXCEEDED";
    /** Decision code emitted when raw secret material is detected inside tool arguments. */
    public static final String ERR_RAW_SECRET_ECHO = "SHAFT_MCP_RAW_SECRET_ARGUMENT_DENIED";

    private static final int MAX_SCAN_DEPTH = 16;
    private static final int MAX_SCAN_NODES = 4_096;
    private static final Pattern RAW_SECRET_VALUE = Pattern.compile(
            "(?:gh[pousr]_[A-Za-z0-9]{20,}"
                    + "|github_pat_[A-Za-z0-9_]{20,}"
                    + "|apify_api_[A-Za-z0-9]{16,}"
                    + "|sk-[A-Za-z0-9_-]{20,}"
                    + "|xox[baprs]-[A-Za-z0-9-]{16,}"
                    + "|glpat-[A-Za-z0-9_-]{16,}"
                    + "|AKIA[0-9A-Z]{16})");

    private final long maxSessionUnits;
    private final AtomicLong consumedUnits = new AtomicLong(0L);

    /**
     * Creates a session-scoped cost gate with the given positive unit ceiling.
     *
     * @param maxSessionUnits maximum reservable units for this session (must be {@code > 0})
     */
    public ToolExecutionCostGate(long maxSessionUnits) {
        if (maxSessionUnits <= 0L) {
            throw new IllegalArgumentException("maxSessionUnits must be > 0");
        }
        this.maxSessionUnits = maxSessionUnits;
    }

    /**
     * Atomic pre-execution reservation decision.
     *
     * @param allowed {@code true} when units were reserved and execution may proceed
     * @param code machine-readable decision code ({@code "OK"} or an {@code ERR_*} constant)
     * @param estimatedUnits requested tool units
     * @param totalConsumedUnits total units consumed after the decision
     * @param remainingUnits remaining reservable units after the decision
     */
    public record CostDecision(
            boolean allowed,
            String code,
            long estimatedUnits,
            long totalConsumedUnits,
            long remainingUnits) {
    }

    /**
     * Checks argument secret-hygiene recursively and atomically reserves {@code estimatedUnits}
     * when within the session ceiling. Fails closed on integer overflow or excessive argument nesting.
     *
     * @param toolName non-blank MCP tool identifier
     * @param estimatedUnits non-negative estimated tool execution units
     * @param rawArgs optional map of tool arguments to scan for raw secret material
     * @return deterministic {@link CostDecision}
     */
    public CostDecision tryReserve(
            String toolName, long estimatedUnits, @Nullable Map<String, Object> rawArgs) {
        Objects.requireNonNull(toolName, "toolName");
        if (toolName.isBlank()) {
            throw new IllegalArgumentException("toolName must not be blank");
        }
        if (estimatedUnits < 0L) {
            throw new IllegalArgumentException("estimatedUnits must be >= 0");
        }
        if (rawArgs != null
                && containsRawSecret(rawArgs, 0, new IdentityHashMap<>(), new int[] {MAX_SCAN_NODES})) {
            long current = consumedUnits.get();
            return new CostDecision(false, ERR_RAW_SECRET_ECHO, estimatedUnits, current,
                    maxSessionUnits - current);
        }
        return reserveAtomically(estimatedUnits);
    }

    /**
     * Returns the total units reserved so far in this session.
     *
     * @return consumed session units
     */
    public long consumedUnits() {
        return consumedUnits.get();
    }

    /**
     * Returns the configured session unit ceiling.
     *
     * @return maximum session units
     */
    public long maxSessionUnits() {
        return maxSessionUnits;
    }

    private CostDecision reserveAtomically(long estimatedUnits) {
        while (true) {
            long current = consumedUnits.get();
            long remaining = maxSessionUnits - current;
            if (estimatedUnits > remaining) {
                return new CostDecision(false, ERR_BUDGET_EXCEEDED, estimatedUnits, current, remaining);
            }
            long next = current + estimatedUnits;
            if (consumedUnits.compareAndSet(current, next)) {
                return new CostDecision(true, "OK", estimatedUnits, next, maxSessionUnits - next);
            }
        }
    }

    private static boolean containsRawSecret(
            @Nullable Object value,
            int depth,
            IdentityHashMap<Object, Boolean> visited,
            int[] remainingBudget) {
        if (--remainingBudget[0] < 0) {
            return true;
        }
        if (value == null) {
            return false;
        }
        if (depth > MAX_SCAN_DEPTH) {
            return true;
        }
        if (value instanceof CharSequence seq) {
            return RAW_SECRET_VALUE.matcher(seq).find();
        }
        if (value instanceof char[] chars) {
            return RAW_SECRET_VALUE.matcher(new String(chars)).find();
        }
        return containsNestedSecret(value, depth, visited, remainingBudget);
    }

    private static boolean containsNestedSecret(
            Object value, int depth, IdentityHashMap<Object, Boolean> visited, int[] remainingBudget) {
        if (value instanceof Map<?, ?> map) {
            return scanMap(map, depth, visited, remainingBudget);
        }
        if (value instanceof Iterable<?> iterable) {
            return scanIterable(iterable, depth, visited, remainingBudget);
        }
        if (value instanceof Object[] array) {
            return scanArray(array, depth, visited, remainingBudget);
        }
        return RAW_SECRET_VALUE.matcher(String.valueOf(value)).find();
    }

    private static boolean scanMap(
            Map<?, ?> map, int depth, IdentityHashMap<Object, Boolean> visited, int[] remainingBudget) {
        if (visited.put(map, Boolean.TRUE) != null) {
            return false;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (containsRawSecret(entry.getKey(), depth + 1, visited, remainingBudget)
                    || containsRawSecret(entry.getValue(), depth + 1, visited, remainingBudget)) {
                return true;
            }
        }
        return false;
    }

    private static boolean scanIterable(
            Iterable<?> iterable, int depth, IdentityHashMap<Object, Boolean> visited, int[] remainingBudget) {
        if (visited.put(iterable, Boolean.TRUE) != null) {
            return false;
        }
        for (Object item : iterable) {
            if (containsRawSecret(item, depth + 1, visited, remainingBudget)) {
                return true;
            }
        }
        return false;
    }

    private static boolean scanArray(
            Object[] array, int depth, IdentityHashMap<Object, Boolean> visited, int[] remainingBudget) {
        if (visited.put(array, Boolean.TRUE) != null) {
            return false;
        }
        for (Object item : array) {
            if (containsRawSecret(item, depth + 1, visited, remainingBudget)) {
                return true;
            }
        }
        return false;
    }
}
