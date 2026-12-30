package com.shaft.mcp.evidence;

import java.util.Objects;

/**
 * Clean-room Strata MoE {@code /metrics?requests=all} telemetry, Golden-36 KLD oracle,
 * and ABBA anti-placebo parity verifier. Zero external dependencies.
 */
public final class StrataMoeTelemetryAndGolden36Oracle {

    /** Maximum allowed mean KL-divergence on the Golden-36 calibration set. */
    public static final double GOLDEN36_MAX_KLD_MEAN = 0.05;
    /** Maximum allowed flip rate on high-confidence baseline predictions. */
    public static final double GOLDEN36_MAX_HIGH_CONF_FLIP_RATE = 0.001;
    /** Minimum baseline probability threshold defining a high-confidence token. */
    public static final double HIGH_CONF_THRESHOLD = 0.90;
    /** Shared workstation GPU VRAM ceiling in MiB. */
    public static final int ROG_VRAM_CAP_MIB = 4740;

    /**
     * Snapshot of 3-tier MoE residency, MTP speculative draft acceptance, and decode telemetry.
     *
     * @param hitRate cache hit rate in {@code [0.0, 1.0]}
     * @param ramBlobs resident expert blobs in arena RAM
     * @param fileBlobs paged expert blobs on NVMe/file storage
     * @param draftsAccepted speculative draft tokens accepted
     * @param draftsOffered speculative draft tokens offered
     * @param decodeTokPerSec decode throughput in tokens per second
     * @param vramUsedMib resident GPU VRAM usage in MiB
     */
    public record TierUsage(
            double hitRate,
            long ramBlobs,
            long fileBlobs,
            long draftsAccepted,
            long draftsOffered,
            double decodeTokPerSec,
            int vramUsedMib) {

        /**
         * Returns the multi-token prediction acceptance ratio clamped to {@code [0.0, 1.0]}.
         *
         * @return accepted-to-offered draft ratio, or {@code 0.0} if no valid drafts were offered
         */
        public double mtpAcceptRatio() {
            if (draftsOffered <= 0 || draftsAccepted <= 0) {
                return 0.0;
            }
            if (draftsAccepted >= draftsOffered) {
                return 1.0;
            }
            return (double) draftsAccepted / (double) draftsOffered;
        }
    }

    /**
     * Outcome of evaluating Golden-36 quality drift gates.
     *
     * @param kldMean observed mean KL-divergence
     * @param highConfFlipRate observed flip rate on high-confidence tokens
     * @param minBaselineConfidence minimum baseline confidence evaluated
     * @param passed whether all Golden-36 thresholds passed
     * @param reason machine-readable pass/fail reason code
     */
    public record Golden36Result(
            double kldMean,
            double highConfFlipRate,
            double minBaselineConfidence,
            boolean passed,
            String reason) {

        /** Compact constructor enforcing non-null reason codes. */
        public Golden36Result {
            Objects.requireNonNull(reason, "reason");
        }
    }

    /**
     * Outcome of an ABBA interleaved throughput comparison.
     *
     * @param meanATokPerSec mean throughput for baseline condition A
     * @param meanBTokPerSec mean throughput for candidate condition B
     * @param speedupRatio ratio of {@code meanBTokPerSec / meanATokPerSec}
     * @param significant whether {@code speedupRatio} meets or exceeds the minimum threshold
     */
    public record AbbaParityResult(
            double meanATokPerSec,
            double meanBTokPerSec,
            double speedupRatio,
            boolean significant) {
    }

    private StrataMoeTelemetryAndGolden36Oracle() {
    }

    /**
     * Evaluates Golden-36 KL-divergence, baseline confidence floor, and high-confidence token flip limits.
     *
     * @param kldMean mean KL-divergence against reference logits ({@code >= 0})
     * @param highConfFlipRate fraction of high-confidence tokens whose argmax flipped ({@code [0.0, 1.0]})
     * @param minBaselineConfidence baseline confidence threshold ({@code [HIGH_CONF_THRESHOLD, 1.0]})
     * @return deterministic {@link Golden36Result}
     */
    public static Golden36Result evaluateGolden36(
            double kldMean, double highConfFlipRate, double minBaselineConfidence) {
        if (!Double.isFinite(kldMean)
                || !Double.isFinite(highConfFlipRate)
                || !Double.isFinite(minBaselineConfidence)) {
            return new Golden36Result(kldMean, highConfFlipRate, minBaselineConfidence, false, "non_finite_metric");
        }
        if (kldMean < 0.0 || highConfFlipRate < 0.0 || highConfFlipRate > 1.0
                || minBaselineConfidence < 0.0 || minBaselineConfidence > 1.0) {
            return new Golden36Result(kldMean, highConfFlipRate, minBaselineConfidence, false, "invalid_metric_range");
        }
        if (minBaselineConfidence < HIGH_CONF_THRESHOLD) {
            return new Golden36Result(kldMean, highConfFlipRate, minBaselineConfidence, false, "baseline_confidence_below_threshold");
        }
        if (kldMean > GOLDEN36_MAX_KLD_MEAN) {
            return new Golden36Result(kldMean, highConfFlipRate, minBaselineConfidence, false, "kld_mean_exceeded");
        }
        if (highConfFlipRate > GOLDEN36_MAX_HIGH_CONF_FLIP_RATE) {
            return new Golden36Result(kldMean, highConfFlipRate, minBaselineConfidence, false, "high_conf_flip_exceeded");
        }
        return new Golden36Result(kldMean, highConfFlipRate, minBaselineConfidence, true, "PASS");
    }

    /**
     * Validates 3-tier MoE residency counters, draft counts, throughput finiteness, and VRAM cap.
     *
     * @param usage captured tier telemetry snapshot
     * @return {@code true} if all telemetry invariants hold within the workstation VRAM ceiling
     */
    public static boolean isTierTelemetryValid(TierUsage usage) {
        Objects.requireNonNull(usage, "usage");
        return Double.isFinite(usage.hitRate())
                && usage.hitRate() >= 0.0
                && usage.hitRate() <= 1.0
                && Double.isFinite(usage.decodeTokPerSec())
                && usage.decodeTokPerSec() >= 0.0
                && usage.ramBlobs() >= 0
                && usage.fileBlobs() >= 0
                && usage.draftsOffered() > 0
                && usage.draftsAccepted() >= 0
                && usage.draftsAccepted() <= usage.draftsOffered()
                && usage.vramUsedMib() >= 0
                && usage.vramUsedMib() <= ROG_VRAM_CAP_MIB;
    }

    /**
     * Evaluates an interleaved A-B-B-A throughput benchmark to cancel thermal drift.
     *
     * @param a1 first baseline A throughput (tok/s, non-negative finite)
     * @param b1 first candidate B throughput (tok/s, non-negative finite)
     * @param b2 second candidate B throughput (tok/s, non-negative finite)
     * @param a2 second baseline A throughput (tok/s, non-negative finite)
     * @param minRatio minimum candidate-to-baseline ratio required for significance ({@code > 0}, finite)
     * @return deterministic {@link AbbaParityResult}
     */
    public static AbbaParityResult evaluateAbba(double a1, double b1, double b2, double a2, double minRatio) {
        if (!Double.isFinite(a1) || !Double.isFinite(b1) || !Double.isFinite(b2)
                || !Double.isFinite(a2) || !Double.isFinite(minRatio)
                || a1 < 0.0 || b1 < 0.0 || b2 < 0.0 || a2 < 0.0 || minRatio <= 0.0) {
            return new AbbaParityResult(0.0, 0.0, 0.0, false);
        }
        double meanA = (a1 / 2.0) + (a2 / 2.0);
        double meanB = (b1 / 2.0) + (b2 / 2.0);
        double ratio = meanA <= 0.0 ? 0.0 : meanB / meanA;
        return new AbbaParityResult(meanA, meanB, ratio, meanA > 0.0 && Double.isFinite(ratio) && ratio >= minRatio);
    }
}
