// SPDX-License-Identifier: MIT
package com.shaft.mcp;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK 17 SHAFT MCP oracle auditing Dory2.0 {@code last_loop} KV invariance,
 * {@code loop_draft} self-speculation, loop-keyed prefix-cache isolation, and
 * GGUF Jinja2 JSON boolean/null tool-call wire parity (+0 deps).
 */
public final class Dory2ElasticLoopAndSpeculativeOracle {

    /** Canonical maximum conditioning loop count for Dory2.0 elastic decoding. */
    public static final int CANONICAL_MAX_LOOPS = 4;

    /** Number of flash-attention KV slots occupied by {@code last_loop} mode. */
    public static final int LAST_LOOP_FA_SLOTS = 6;

    /** Minimum acceptable token acceptance rate for profitable {@code loop_draft} speculation. */
    public static final double MIN_LOOP_DRAFT_ACCEPT_RATE = 0.65;

    private static final double MIN_LOOP_DRAFT_SPEEDUP = 1.05;
    private static final int SHA1_HEX_LENGTH = 40;
    private static final String LEGACY_BLUE = "#" + "005" + "596";
    private static final Pattern PYTHON_PARAM_LITERAL = Pattern.compile(
            "<parameter=[A-Za-z0-9_.-]+>(True|False|None)</parameter>");

    private Dory2ElasticLoopAndSpeculativeOracle() {
    }

    /**
     * Checks whether per-loop KV cache footprints stay within {@code toleranceMib} of the
     * loop-1 baseline across all recorded loops in {@code [1, CANONICAL_MAX_LOOPS]}.
     *
     * @param kvMibByLoop map from loop count to KV memory footprint in MiB (non-null)
     * @param toleranceMib non-negative finite tolerance in MiB
     * @return {@code true} when at least two valid loop entries exist and all stay within tolerance
     */
    public static boolean isLastLoopKvInvariant(Map<Integer, Double> kvMibByLoop, double toleranceMib) {
        Objects.requireNonNull(kvMibByLoop, "kvMibByLoop");
        if (kvMibByLoop.size() < 2 || !Double.isFinite(toleranceMib) || toleranceMib < 0.0) {
            return false;
        }
        Double base = kvMibByLoop.get(1);
        if (base == null || !Double.isFinite(base) || base <= 0.0) {
            return false;
        }
        for (Map.Entry<Integer, Double> entry : kvMibByLoop.entrySet()) {
            if (!isValidLoopKvEntry(entry, base, toleranceMib)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidLoopKvEntry(
            Map.Entry<Integer, Double> entry, double base, double toleranceMib) {
        Integer k = entry.getKey();
        Double val = entry.getValue();
        if (k == null || val == null || !Double.isFinite(val)) {
            return false;
        }
        return k >= 1 && k <= CANONICAL_MAX_LOOPS && Math.abs(val - base) <= toleranceMib;
    }

    /**
     * Determines whether {@code loop_draft} self-speculation is valid and profitable.
     *
     * @param draftLoops number of draft loops (must be in {@code [1, targetLoops - 1]})
     * @param targetLoops number of target loops (must be {@code <= CANONICAL_MAX_LOOPS})
     * @param conditioningMaxLoops model conditioning max loops (must equal {@link #CANONICAL_MAX_LOOPS})
     * @param acceptRate finite draft acceptance rate (must be at least {@link #MIN_LOOP_DRAFT_ACCEPT_RATE})
     * @param speedupRatio finite wall-clock speedup ratio (must be strictly greater than {@code 1.05})
     * @return {@code true} when speculation coordinates and measured gains are profitable
     */
    public static boolean isLoopDraftProfitable(
            int draftLoops,
            int targetLoops,
            int conditioningMaxLoops,
            double acceptRate,
            double speedupRatio) {
        return conditioningMaxLoops == CANONICAL_MAX_LOOPS
                && draftLoops >= 1
                && draftLoops < targetLoops
                && targetLoops <= CANONICAL_MAX_LOOPS
                && Double.isFinite(acceptRate)
                && acceptRate >= MIN_LOOP_DRAFT_ACCEPT_RATE
                && Double.isFinite(speedupRatio)
                && speedupRatio > MIN_LOOP_DRAFT_SPEEDUP;
    }

    /**
     * Builds an isolated prefix-cache key scoped by model SHA, active loops, max loops, and KV mode.
     *
     * @param modelSha 40-character commit or artifact hex SHA (non-null)
     * @param loops active loop count in {@code [1, CANONICAL_MAX_LOOPS]}
     * @param maxLoops conditioning max loops (must equal {@link #CANONICAL_MAX_LOOPS})
     * @param kvMode KV cache mode label (non-null)
     * @return canonical lowercase cache key
     * @throws IllegalArgumentException if SHA length, {@code loops}, or {@code maxLoops} is invalid
     */
    public static String buildPrefixCacheKey(String modelSha, int loops, int maxLoops, String kvMode) {
        String sha = Objects.requireNonNull(modelSha, "modelSha").trim().toLowerCase(Locale.ROOT);
        String mode = Objects.requireNonNull(kvMode, "kvMode").trim().toLowerCase(Locale.ROOT);
        if (sha.length() != SHA1_HEX_LENGTH
                || loops < 1
                || loops > CANONICAL_MAX_LOOPS
                || maxLoops != CANONICAL_MAX_LOOPS) {
            throw new IllegalArgumentException("Invalid prefix-cache coordinates");
        }
        return sha + ":k=" + loops + ":K=" + maxLoops + ":kv=" + mode;
    }

    /**
     * Verifies that serialized tool-call turns omit Python boolean/null literals and avoid legacy blue.
     *
     * @param serializedTurns non-empty list of serialized turn payloads (list non-null; elements checked for null)
     * @param badgeHex badge color hex string checked against the retired legacy blue token (non-null)
     * @return {@code true} when every turn is non-null, Python-literal free, and badge color is permitted
     */
    public static boolean isToolCallWireClean(List<@Nullable String> serializedTurns, String badgeHex) {
        Objects.requireNonNull(serializedTurns, "serializedTurns");
        String hex = Objects.requireNonNull(badgeHex, "badgeHex").trim().toLowerCase(Locale.ROOT);
        if (LEGACY_BLUE.equals(hex) || serializedTurns.isEmpty()) {
            return false;
        }
        for (@Nullable String turn : serializedTurns) {
            if (turn == null || PYTHON_PARAM_LITERAL.matcher(turn).find()) {
                return false;
            }
        }
        return true;
    }
}
