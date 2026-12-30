package com.shaft.mcp.evidence;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Clean-room agent capability trace deduplicator, locator decision probability
 * scorer, and paired evaluation matrix comparator.
 */
public final class AgentCapabilityTraceAndEvalMatrixOracle {

    @Retention(RetentionPolicy.CLASS)
    @Target({ElementType.TYPE_USE, ElementType.PARAMETER, ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.METHOD})
    private @interface Nullable {
    }

    /** Distinct evaluation row states to avoid conflating failures with zero scores. */
    public enum RowState {
        /** Row completed and produced a numeric score. */
        SCORED,
        /** Agent explicitly abstained from answering. */
        ABSTAINED,
        /** Candidate generation failed before scoring. */
        GENERATION_ERROR,
        /** Grader/scoring pipeline failed. */
        SCORE_ERROR,
        /** Run hit token or context budget before completion. */
        TOKEN_EXHAUSTED
    }

    /**
     * Immutable LLM span record used for cross-scope deduplication.
     *
     * @param spanId unique span identifier
     * @param scopeName instrumentation scope name
     * @param genAiResponseId optional provider response identifier
     * @param inputTokens prompt token count (non-negative)
     * @param outputTokens completion token count (non-negative)
     * @param startMs span start timestamp in epoch milliseconds
     * @param endMs span end timestamp in epoch milliseconds ({@code >= startMs})
     */
    public record LlmSpan(
            String spanId,
            String scopeName,
            @Nullable String genAiResponseId,
            int inputTokens,
            int outputTokens,
            long startMs,
            long endMs) {
        /** Validates non-null identifiers and monotonic span bounds. */
        public LlmSpan {
            Objects.requireNonNull(spanId, "spanId");
            Objects.requireNonNull(scopeName, "scopeName");
            if (endMs < startMs) {
                throw new IllegalArgumentException("endMs must be >= startMs");
            }
            if (inputTokens < 0 || outputTokens < 0) {
                throw new IllegalArgumentException("token counts must be non-negative");
            }
        }
    }

    /**
     * Single evaluation outcome row keyed by {@code rowId}.
     *
     * @param rowId unique benchmark item identifier
     * @param state terminal evaluation state
     * @param score numeric score (must be finite when {@code state == RowState.SCORED})
     */
    public record EvalRow(String rowId, RowState state, double score) {
        /** Validates required row fields and finite scores for {@link RowState#SCORED} rows. */
        public EvalRow {
            Objects.requireNonNull(rowId, "rowId");
            Objects.requireNonNull(state, "state");
            if (state == RowState.SCORED && !Double.isFinite(score)) {
                throw new IllegalArgumentException("SCORED row must have a finite score");
            }
        }
    }

    /**
     * Simplex evaluation result for 3-tier A11y / OculiX / NormCoords locators.
     *
     * @param expectedUtility probability-weighted expected utility
     * @param brierScore squared-error calibration score against the observed tier indicator
     */
    public record DecisionScore(double expectedUtility, double brierScore) {
    }

    /**
     * Paired comparison summary strictly across mutually {@link RowState#SCORED} rows.
     *
     * @param pairedScoredCount number of rows scored in both baseline and candidate runs
     * @param meanDelta mean {@code candidate.score - baseline.score} across paired scored rows
     * @param degradedRowCount number of paired rows where at least one run was non-{@code SCORED}
     * @param degradedBreakdown per-state occurrence counts across degraded baseline/candidate cells
     */
    public record PairedComparison(
            int pairedScoredCount,
            double meanDelta,
            int degradedRowCount,
            Map<RowState, Integer> degradedBreakdown) {
        /** Defensive immutable copy of {@code degradedBreakdown}. */
        public PairedComparison {
            degradedBreakdown = Map.copyOf(Objects.requireNonNull(degradedBreakdown, "degradedBreakdown"));
        }
    }

    private static final double SIMPLEX_TOLERANCE = 1e-4;

    private AgentCapabilityTraceAndEvalMatrixOracle() {
    }

    /**
     * Collapses cross-scope duplicate LLM spans that share a non-empty
     * {@code genAiResponseId}, or (when response IDs do not conflict) have identical token
     * counts with overlapping {@code [startMs, endMs]} intervals.
     *
     * @param spans ordered input LLM spans across instrumentors
     * @return immutable list of deduplicated spans preserving first-seen order
     */
    public static List<LlmSpan> deduplicateLlmSpans(List<LlmSpan> spans) {
        Objects.requireNonNull(spans, "spans");
        List<LlmSpan> unique = new ArrayList<>();
        for (LlmSpan candidate : spans) {
            Objects.requireNonNull(candidate, "span");
            boolean duplicate = false;
            for (LlmSpan existing : unique) {
                if (isDuplicateSpan(existing, candidate)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                unique.add(candidate);
            }
        }
        return List.copyOf(unique);
    }

    private static boolean isDuplicateSpan(LlmSpan first, LlmSpan second) {
        String firstRespId = first.genAiResponseId();
        String secondRespId = second.genAiResponseId();
        if (firstRespId != null && !firstRespId.isBlank()
                && secondRespId != null && !secondRespId.isBlank()) {
            return firstRespId.equals(secondRespId);
        }
        boolean sameTokens =
                first.inputTokens() == second.inputTokens()
                        && first.outputTokens() == second.outputTokens();
        boolean overlaps = first.startMs() <= second.endMs() && second.startMs() <= first.endMs();
        return sameTokens && overlaps;
    }

    /**
     * Scores a 3-tier locator probability simplex (A11y, OculiX, NormCoords)
     * against option utilities and a binary outcome indicator vector.
     *
     * @param probabilities length-3 finite non-negative probability simplex summing to {@code 1.0 +/- 1e-4}
     * @param utilities length-3 finite utility values for each locator tier
     * @param observedTierIndex index in {@code [0, 2]} of the ground-truth winning tier
     * @return computed {@link DecisionScore}
     */
    public static DecisionScore scoreLocatorDecisionProbabilities(
            double[] probabilities, double[] utilities, int observedTierIndex) {
        validateTierInputs(probabilities, utilities, observedTierIndex);
        double sum = 0.0;
        double expectedUtility = 0.0;
        double brier = 0.0;
        for (int i = 0; i < 3; i++) {
            double p = requireValidProbability(probabilities[i]);
            double u = requireFiniteUtility(utilities[i]);
            sum += p;
            expectedUtility += p * u;
            double diff = p - (i == observedTierIndex ? 1.0 : 0.0);
            brier += diff * diff;
        }
        if (Math.abs(sum - 1.0) > SIMPLEX_TOLERANCE) {
            throw new IllegalArgumentException("Probability simplex must sum to 1.0 +/- 1e-4");
        }
        return new DecisionScore(expectedUtility, brier);
    }

    private static void validateTierInputs(double[] probabilities, double[] utilities, int observedTierIndex) {
        Objects.requireNonNull(probabilities, "probabilities");
        Objects.requireNonNull(utilities, "utilities");
        if (probabilities.length != 3 || utilities.length != 3) {
            throw new IllegalArgumentException("Expected exactly 3 locator tiers");
        }
        if (observedTierIndex < 0 || observedTierIndex >= 3) {
            throw new IllegalArgumentException("observedTierIndex must be in [0, 2]");
        }
    }

    private static double requireValidProbability(double p) {
        if (!Double.isFinite(p) || p < 0.0) {
            throw new IllegalArgumentException("Probabilities must be finite and >= 0");
        }
        return p;
    }

    private static double requireFiniteUtility(double u) {
        if (!Double.isFinite(u)) {
            throw new IllegalArgumentException("Utilities must be finite");
        }
        return u;
    }

    /**
     * Compares paired baseline and candidate evaluation runs using only rows
     * where both runs are {@link RowState#SCORED}, while counting degraded rows.
     * Duplicate {@code rowId} entries within either run are rejected.
     *
     * @param baseline baseline evaluation rows (unique {@code rowId})
     * @param candidate candidate evaluation rows (unique {@code rowId})
     * @return immutable {@link PairedComparison}
     */
    public static PairedComparison comparePairedEvalRuns(
            List<EvalRow> baseline, List<EvalRow> candidate) {
        Map<String, EvalRow> baseMap = indexUniqueRows(baseline, "baseline");
        Map<String, EvalRow> candMap = indexUniqueRows(candidate, "candidate");
        Map<RowState, Integer> breakdown = initDegradedBreakdown();

        int pairedCount = 0;
        int degradedCount = 0;
        double deltaSum = 0.0;
        for (Map.Entry<String, EvalRow> entry : baseMap.entrySet()) {
            EvalRow cand = candMap.get(entry.getKey());
            if (cand == null) {
                continue;
            }
            EvalRow base = entry.getValue();
            if (base.state() == RowState.SCORED && cand.state() == RowState.SCORED) {
                pairedCount++;
                deltaSum += (cand.score() - base.score());
            } else {
                degradedCount++;
                recordDegradedState(breakdown, base.state());
                recordDegradedState(breakdown, cand.state());
            }
        }
        double meanDelta = pairedCount == 0 ? 0.0 : deltaSum / pairedCount;
        return new PairedComparison(pairedCount, meanDelta, degradedCount, breakdown);
    }

    private static Map<String, EvalRow> indexUniqueRows(List<EvalRow> rows, String label) {
        Objects.requireNonNull(rows, label);
        Map<String, EvalRow> map = new LinkedHashMap<>();
        for (EvalRow row : rows) {
            Objects.requireNonNull(row, label + " row");
            if (map.put(row.rowId(), row) != null) {
                throw new IllegalArgumentException("Duplicate " + label + " rowId: " + row.rowId());
            }
        }
        return map;
    }

    private static Map<RowState, Integer> initDegradedBreakdown() {
        Map<RowState, Integer> breakdown = new LinkedHashMap<>();
        for (RowState state : RowState.values()) {
            if (state != RowState.SCORED) {
                breakdown.put(state, 0);
            }
        }
        return breakdown;
    }

    private static void recordDegradedState(Map<RowState, Integer> breakdown, RowState state) {
        if (state != RowState.SCORED) {
            breakdown.merge(state, 1, Integer::sum);
        }
    }
}
