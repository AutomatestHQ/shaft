package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK 17 oracle auditing 16 Digital Twin and Vocal Synth realism gates across
 * v50 baseline completeness, articulatory coarticulation timing, formant JND cost,
 * AudioWorklet sample-rate lock, and forbidden legacy palette colors.
 */
public final class ArticulatoryCoarticulationAndFormantOracle {

    private static final String LEGACY_BLUE_HEX =
            String.format(Locale.ROOT, "%02x%02x%02x", 0x00, 0x55, 0x96);
    private static final int BASELINE_GATE_COUNT = 12;
    private static final int TOTAL_GATE_COUNT = 16;

    private ArticulatoryCoarticulationAndFormantOracle() {
    }

    /**
     * Snapshot of articulatory coarticulation, formant, sample-rate, and palette metrics.
     *
     * @param v50PassedCount count of passed v50 baseline gates (clamped to 0..12)
     * @param prePhonationBilabialLeadMs pre-phonation bilabial lead duration in milliseconds (40..120)
     * @param emphaticVsUWidthSepPx emphatic vs. rounded-vowel width separation in pixels (&gt;= 4.0)
     * @param shaddaHoldGapPx gemination hold gap in pixels (0.0..1.4)
     * @param clauseBreathPartingPx clause-boundary breath parting in pixels (0.8..2.2)
     * @param jndFormantCost perceptual formant JND cost (0.0..0.35)
     * @param audioWorkletRateHz configured AudioWorklet sample rate in Hz (&gt; 0)
     * @param deviceSampleRateHz active device sample rate in Hz (must match {@code audioWorkletRateHz})
     * @param paletteHexCsv optional comma-separated hex palette string, may be {@code null}
     */
    public record GateMetrics(
            int v50PassedCount,
            double prePhonationBilabialLeadMs,
            double emphaticVsUWidthSepPx,
            double shaddaHoldGapPx,
            double clauseBreathPartingPx,
            double jndFormantCost,
            int audioWorkletRateHz,
            int deviceSampleRateHz,
            @Nullable String paletteHexCsv) {
    }

    /**
     * Immutable audit report returned by {@link #evaluate(GateMetrics)}.
     *
     * @param allPassed {@code true} when no failures were recorded and all 16 gates passed
     * @param passedCount total passed gate count across baseline and articulatory checks
     * @param failures unmodifiable list of failure codes
     */
    public record AuditReport(boolean allPassed, int passedCount, List<String> failures) {

        /**
         * Creates an immutable report with a defensive copy of {@code failures}.
         *
         * @param allPassed {@code true} when no failures were recorded and all 16 gates passed
         * @param passedCount total passed gate count across baseline and articulatory checks
         * @param failures non-null list of failure codes
         */
        public AuditReport {
            failures = List.copyOf(Objects.requireNonNull(failures, "failures"));
        }
    }

    /**
     * Evaluates the supplied metrics against all 16 realism gates and audio/palette guards.
     *
     * <p>All floating-point range checks fail closed on {@code NaN} and non-finite values.
     *
     * @param m non-null gate metrics snapshot to evaluate
     * @return immutable {@link AuditReport} summarizing pass status, gate count, and failures
     * @throws NullPointerException if {@code m} is {@code null}
     */
    public static AuditReport evaluate(GateMetrics m) {
        Objects.requireNonNull(m, "metrics");
        List<String> failures = new ArrayList<>();
        int passed = evaluateBaselineAndArticulatoryGates(m, failures);
        evaluateAudioAndPalette(m, failures);
        return new AuditReport(failures.isEmpty() && passed == TOTAL_GATE_COUNT, passed, failures);
    }

    private static int evaluateBaselineAndArticulatoryGates(GateMetrics m, List<String> failures) {
        int v50 = Math.max(0, Math.min(BASELINE_GATE_COUNT, m.v50PassedCount()));
        int passed = v50;
        if (v50 < BASELINE_GATE_COUNT) {
            failures.add("v50_baseline_gates_incomplete:" + v50 + "/" + BASELINE_GATE_COUNT);
        }
        if (inRange(m.prePhonationBilabialLeadMs(), 40.0, 120.0)) {
            passed++;
        } else {
            failures.add("pre_phonation_bilabial_lead_out_of_range");
        }
        if (atLeast(m.emphaticVsUWidthSepPx(), 4.0)) {
            passed++;
        } else {
            failures.add("emphatic_width_separation_too_small");
        }
        if (inRange(m.shaddaHoldGapPx(), 0.0, 1.4)) {
            passed++;
        } else {
            failures.add("shadda_hold_gap_exceeded");
        }
        if (inRange(m.clauseBreathPartingPx(), 0.8, 2.2)) {
            passed++;
        } else {
            failures.add("clause_breath_parting_out_of_range");
        }
        return passed;
    }

    private static void evaluateAudioAndPalette(GateMetrics m, List<String> failures) {
        if (!inRange(m.jndFormantCost(), 0.0, 0.35)) {
            failures.add("jnd_formant_cost_exceeded");
        }
        if (m.audioWorkletRateHz() <= 0 || m.audioWorkletRateHz() != m.deviceSampleRateHz()) {
            failures.add("audioworklet_sample_rate_mismatch");
        }
        String palette = m.paletteHexCsv();
        if (palette != null && palette.toLowerCase(Locale.ROOT).contains(LEGACY_BLUE_HEX)) {
            failures.add("legacy_sapphire_blue_forbidden");
        }
    }

    private static boolean inRange(double value, double min, double max) {
        return Double.isFinite(value) && value >= min && value <= max;
    }

    private static boolean atLeast(double value, double min) {
        return Double.isFinite(value) && value >= min;
    }
}
