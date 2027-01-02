// SPDX-License-Identifier: MIT
package com.shaft.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK 17 SHAFT MCP oracle auditing multi-zone online-softmax LSE equivalence,
 * RULER All-6 variable-tracking (vt) retention, cold-prefill cliff detection, and
 * benchmark throughput badge arithmetic honesty (+0 Maven dependencies).
 */
public final class LastKvMultiZoneLseAndRetentionOracle {

    /** Maximum permitted percentage-point drop for RULER All-6 and variable-tracking scores. */
    public static final double MAX_VT_DROP_PP = 3.0;

    /** Maximum permitted drift between claimed and actual decoded token output ratios. */
    public static final double MAX_BADGE_RATIO_DRIFT = 0.08;

    /** Maximum permitted cold-prefill latency multiplier before flagging a cliff. */
    public static final double MAX_COLD_PREFILL_RATIO = 2.0;

    private LastKvMultiZoneLseAndRetentionOracle() {
    }

    /**
     * Report returned by
     * {@link #auditRulerAndThroughputHonesty(double, double, double, double, long, long, double, double, double, double)}.
     *
     * @param passed {@code true} when no honesty or retention violations were detected
     * @param violations immutable list of violation codes
     */
    public record AuditReport(boolean passed, List<String> violations) {

        /** Defensively copies {@code violations} into an immutable list. */
        public AuditReport {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        }
    }

    /**
     * Verifies that merging two online-softmax attention zones with log-sum-exp weights matches
     * full single-pass softmax attention over the concatenated keys and scaled values.
     *
     * @param logitsZone1 non-empty attention logits for zone 1 (non-null)
     * @param valuesZone1 value vectors for zone 1 with matching row count and non-empty width (non-null)
     * @param logitsZone2 attention logits for zone 2, may be empty (non-null)
     * @param valuesZone2 value vectors for zone 2 with matching row count and zone-1 width (non-null)
     * @param vScale1 finite scale factor applied to zone 1 values
     * @param tol non-negative finite absolute tolerance per output dimension
     * @return {@code true} when shapes and numerics are valid and merged output matches reference within {@code tol}
     */
    public static boolean verifyTwoZoneLseEquivalence(
            double[] logitsZone1,
            double[][] valuesZone1,
            double[] logitsZone2,
            double[][] valuesZone2,
            double vScale1,
            double tol) {
        Objects.requireNonNull(logitsZone1, "logitsZone1");
        Objects.requireNonNull(valuesZone1, "valuesZone1");
        Objects.requireNonNull(logitsZone2, "logitsZone2");
        Objects.requireNonNull(valuesZone2, "valuesZone2");
        if (!hasValidZoneShapes(logitsZone1, valuesZone1, logitsZone2, valuesZone2, vScale1, tol)) {
            return false;
        }
        int dim = valuesZone1[0].length;
        double[] merged = mergeTwoZones(logitsZone1, valuesZone1, logitsZone2, valuesZone2, vScale1, dim);
        if (merged == null) {
            return false;
        }
        double[] refOut = computeReferenceAttention(logitsZone1, valuesZone1, logitsZone2, valuesZone2, vScale1, dim);
        for (int d = 0; d < dim; d++) {
            if (!Double.isFinite(refOut[d]) || Math.abs(merged[d] - refOut[d]) > tol) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasValidZoneShapes(
            double[] logitsZone1,
            double[][] valuesZone1,
            double[] logitsZone2,
            double[][] valuesZone2,
            double vScale1,
            double tol) {
        if (logitsZone1.length == 0
                || logitsZone1.length != valuesZone1.length
                || logitsZone2.length != valuesZone2.length) {
            return false;
        }
        if (!Double.isFinite(vScale1) || !Double.isFinite(tol) || tol < 0.0) {
            return false;
        }
        if (valuesZone1[0] == null || valuesZone1[0].length == 0) {
            return false;
        }
        int dim = valuesZone1[0].length;
        return hasConsistentRowWidth(valuesZone1, dim) && hasConsistentRowWidth(valuesZone2, dim);
    }

    private static boolean hasConsistentRowWidth(double[][] values, int dim) {
        for (double[] row : values) {
            if (row == null || row.length != dim) {
                return false;
            }
        }
        return true;
    }

    private static double @Nullable [] mergeTwoZones(
            double[] logitsZone1,
            double[][] valuesZone1,
            double[] logitsZone2,
            double[][] valuesZone2,
            double vScale1,
            int dim) {
        double[] out1 = new double[dim];
        double lse1 = computeZoneAttention(logitsZone1, valuesZone1, out1);
        double[] out2 = new double[dim];
        double lse2 = logitsZone2.length == 0
                ? Double.NEGATIVE_INFINITY
                : computeZoneAttention(logitsZone2, valuesZone2, out2);
        double maxLse = Math.max(lse1, lse2);
        if (!Double.isFinite(maxLse)) {
            return null;
        }
        double w1 = lse1 == Double.NEGATIVE_INFINITY ? 0.0 : Math.exp(lse1 - maxLse);
        double w2 = lse2 == Double.NEGATIVE_INFINITY ? 0.0 : Math.exp(lse2 - maxLse);
        double z = w1 + w2;
        if (!Double.isFinite(z) || z == 0.0) {
            return null;
        }
        double[] merged = new double[dim];
        for (int d = 0; d < dim; d++) {
            merged[d] = (w1 * vScale1 * out1[d] + w2 * out2[d]) / z;
            if (!Double.isFinite(merged[d])) {
                return null;
            }
        }
        return merged;
    }

    private static double[] computeReferenceAttention(
            double[] logitsZone1,
            double[][] valuesZone1,
            double[] logitsZone2,
            double[][] valuesZone2,
            double vScale1,
            int dim) {
        int totalLen = logitsZone1.length + logitsZone2.length;
        double[] allLogits = new double[totalLen];
        double[][] allVals = new double[totalLen][dim];
        for (int i = 0; i < logitsZone1.length; i++) {
            allLogits[i] = logitsZone1[i];
            for (int d = 0; d < dim; d++) {
                allVals[i][d] = valuesZone1[i][d] * vScale1;
            }
        }
        for (int j = 0; j < logitsZone2.length; j++) {
            allLogits[logitsZone1.length + j] = logitsZone2[j];
            System.arraycopy(valuesZone2[j], 0, allVals[logitsZone1.length + j], 0, dim);
        }
        double[] refOut = new double[dim];
        computeZoneAttention(allLogits, allVals, refOut);
        return refOut;
    }

    private static double computeZoneAttention(double[] logits, double[][] values, double[] out) {
        double max = Double.NEGATIVE_INFINITY;
        for (double x : logits) {
            if (x > max) {
                max = x;
            }
        }
        double sum = 0.0;
        for (int i = 0; i < logits.length; i++) {
            double w = Math.exp(logits[i] - max);
            sum += w;
            for (int d = 0; d < out.length; d++) {
                out[d] += w * values[i][d];
            }
        }
        for (int d = 0; d < out.length; d++) {
            out[d] /= sum;
        }
        return max + Math.log(sum);
    }

    /**
     * Audits RULER All-6/variable-tracking retention, decoded-token badge ratio arithmetic,
     * decode throughput regression, and cold-prefill latency cliffs.
     *
     * @param baselineAll6 baseline RULER All-6 score percentage
     * @param candidateAll6 candidate RULER All-6 score percentage
     * @param baselineVt baseline RULER variable-tracking score percentage
     * @param candidateVt candidate RULER variable-tracking score percentage
     * @param baselineTokens baseline decoded token count (must be positive)
     * @param candidateTokens candidate decoded token count
     * @param baselineTokPerSec baseline decode throughput in tokens/sec (must be positive finite)
     * @param candidateTokPerSec candidate decode throughput in tokens/sec
     * @param claimedOutputRatio claimed candidate-to-baseline output token ratio
     * @param coldPrefillRatio candidate-to-baseline cold-prefill latency multiplier
     * @return immutable audit report with pass flag and violation codes
     * @throws IllegalArgumentException if {@code baselineTokens} or {@code baselineTokPerSec} is not positive finite
     */
    public static AuditReport auditRulerAndThroughputHonesty(
            double baselineAll6,
            double candidateAll6,
            double baselineVt,
            double candidateVt,
            long baselineTokens,
            long candidateTokens,
            double baselineTokPerSec,
            double candidateTokPerSec,
            double claimedOutputRatio,
            double coldPrefillRatio) {
        if (baselineTokens <= 0L || !Double.isFinite(baselineTokPerSec) || baselineTokPerSec <= 0.0) {
            throw new IllegalArgumentException("Baseline metrics must be positive");
        }
        List<String> violations = new ArrayList<>();
        if (exceedsRetentionDrop(baselineVt, candidateVt)) {
            violations.add("RULER_VT_VARIABLE_TRACKING_DROP_EXCEEDED");
        }
        if (exceedsRetentionDrop(baselineAll6, candidateAll6)) {
            violations.add("RULER_ALL6_DROP_EXCEEDED");
        }
        if (hasBadgeRatioMismatch(baselineTokens, candidateTokens, claimedOutputRatio)) {
            violations.add("DECODED_TOKEN_BADGE_ARITHMETIC_MISMATCH");
        }
        if (hasThroughputRegression(baselineTokPerSec, candidateTokPerSec)) {
            violations.add("DECODE_THROUGHPUT_REGRESSION");
        }
        if (hasColdPrefillCliff(coldPrefillRatio)) {
            violations.add("COLD_PREFILL_LATENCY_CLIFF");
        }
        return new AuditReport(violations.isEmpty(), violations);
    }

    private static boolean hasThroughputRegression(double baselineTokPerSec, double candidateTokPerSec) {
        return !Double.isFinite(candidateTokPerSec) || candidateTokPerSec < baselineTokPerSec;
    }

    private static boolean hasColdPrefillCliff(double coldPrefillRatio) {
        return !Double.isFinite(coldPrefillRatio)
                || coldPrefillRatio <= 0.0
                || coldPrefillRatio > MAX_COLD_PREFILL_RATIO;
    }

    private static boolean exceedsRetentionDrop(double baseline, double candidate) {
        return !Double.isFinite(baseline)
                || !Double.isFinite(candidate)
                || (baseline - candidate) > MAX_VT_DROP_PP;
    }

    private static boolean hasBadgeRatioMismatch(
            long baselineTokens, long candidateTokens, double claimedOutputRatio) {
        if (candidateTokens < 0L || !Double.isFinite(claimedOutputRatio)) {
            return true;
        }
        double actualTokenRatio = (double) candidateTokens / (double) baselineTokens;
        return Math.abs(claimedOutputRatio - actualTokenRatio) > MAX_BADGE_RATIO_DRIFT;
    }
}
