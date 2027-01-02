package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room US01..US10 and P0..P9 visual and motion readiness oracle (pure JDK 17, zero external deps).
 */
public final class WebsiteUnslopVisualAndMotionReadinessOracle {

    /** Maximum allowed nested card depth (US02). */
    public static final int MAX_CARD_NESTING_DEPTH = 2;

    /** Minimum required primary-to-secondary CTA visual weight ratio (US04). */
    public static final double MIN_CTA_WEIGHT_RATIO = 2.2;

    /** Minimum required WCAG contrast ratio across gradient stops (US06). */
    public static final double MIN_WCAG_CONTRAST = 4.5;

    /** Minimum required absolute APCA Lc lightness contrast across gradient stops (US06). */
    public static final double MIN_APCA_LC = 60.0;

    /** Minimum required mid-gradient chroma retention ratio (US06). */
    public static final double MIN_MID_CHROMA_RATIO = 0.72;

    /** Maximum allowed tactile surface grain opacity (US07). */
    public static final double MAX_GRAIN_OPACITY = 0.045;

    /** Maximum allowed total stagger animation duration in milliseconds (US09). */
    public static final double MAX_STAGGER_TOTAL_MS = 320.0;

    /** Maximum allowed reduced-motion transition duration in milliseconds (US09). */
    public static final double MAX_REDUCED_MOTION_MS = 120.0;

    /** Canonical monotonic pass DAG order from P0 through P9. */
    public static final List<String> MONOTONIC_PASS_DAG = List.of(
            "P0_SUBTRACT",
            "P1_COPY_TRUTH",
            "P2_SILHOUETTE_LAYOUT",
            "P3_TYPE_SCALE",
            "P4_MACRO_MICRO_SPACING",
            "P5_OKLCH_COLOR_GRADIENT",
            "P6_ICON_CHIP_HYGIENE",
            "P7_TACTILE_GRAIN_SPECULAR",
            "P8_FOCAL_ANCHOR_MOMENT",
            "P9_MOTION_STAGGER");

    /**
     * Visual and motion telemetry captured for an unslop readiness evaluation.
     *
     * @param maxCardNestingDepth maximum nested card depth observed
     * @param hasEmojiEyebrowBadge {@code true} when an emoji eyebrow badge is present
     * @param primaryToSecondaryCtaWeightRatio ratio of primary CTA visual weight to secondary CTA weight
     * @param worstGradientStopWcagContrast lowest WCAG contrast ratio across gradient stops
     * @param worstGradientStopApcaLc lowest signed APCA Lc value across gradient stops
     * @param midGradientChromaRatio mid-gradient chroma ratio relative to stop endpoints
     * @param grainOpacity tactile grain overlay opacity in {@code [0.0, 0.045]}
     * @param hasTabularNums {@code true} when numeric metrics use tabular lining numerals
     * @param clsScore cumulative layout shift score (must be {@code 0.0})
     * @param staggerTotalMs total stagger reveal duration in milliseconds
     * @param reducedMotionMaxMs maximum transition duration under reduced-motion mode in milliseconds
     * @param reducedMotionHasTranslate {@code true} when reduced-motion transitions include translation
     * @param executedPasses ordered list of executed pass identifiers, may be {@code null}
     */
    public record Telemetry(
            int maxCardNestingDepth,
            boolean hasEmojiEyebrowBadge,
            double primaryToSecondaryCtaWeightRatio,
            double worstGradientStopWcagContrast,
            double worstGradientStopApcaLc,
            double midGradientChromaRatio,
            double grainOpacity,
            boolean hasTabularNums,
            double clsScore,
            double staggerTotalMs,
            double reducedMotionMaxMs,
            boolean reducedMotionHasTranslate,
            @Nullable List<@Nullable String> executedPasses) {

        /** Defensively copies {@code executedPasses} when non-null while preserving null entries for validation. */
        public Telemetry {
            executedPasses = executedPasses == null
                    ? null
                    : Collections.unmodifiableList(new ArrayList<>(executedPasses));
        }

        /**
         * Returns an unmodifiable defensive copy of {@code executedPasses}, or {@code null} when absent.
         *
         * @return unmodifiable list of executed pass identifiers, or {@code null}
         */
        @Override
        public @Nullable List<@Nullable String> executedPasses() {
            return executedPasses == null
                    ? null
                    : Collections.unmodifiableList(new ArrayList<>(executedPasses));
        }
    }

    /**
     * Immutable evaluation outcome returned by {@link #evaluate(Telemetry)}.
     *
     * @param ready {@code true} when no violations were reported
     * @param violations unmodifiable list of violation codes
     */
    public record Verdict(boolean ready, List<String> violations) {

        /**
         * Creates a verdict with an unmodifiable defensive copy of {@code violations}.
         *
         * @param ready {@code true} when no violations were reported
         * @param violations non-null list of violation codes
         */
        public Verdict {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        }
    }

    private WebsiteUnslopVisualAndMotionReadinessOracle() {
    }

    /**
     * Evaluates visual, copy, color, motion, stability, and pass-DAG telemetry.
     *
     * <p>All floating-point threshold checks fail closed on {@code NaN} and non-finite values.
     *
     * @param t non-null telemetry snapshot to evaluate
     * @return immutable {@link Verdict} containing readiness status and violations
     */
    public static Verdict evaluate(Telemetry t) {
        Objects.requireNonNull(t, "t");
        List<String> violations = new ArrayList<>();
        evaluateLayoutAndCopy(t, violations);
        evaluateColorAndSurface(t, violations);
        evaluateMotionAndStability(t, violations);
        validatePassDagOrder(t.executedPasses(), violations);
        return new Verdict(violations.isEmpty(), violations);
    }

    private static void evaluateLayoutAndCopy(Telemetry t, List<String> violations) {
        if (t.maxCardNestingDepth() > MAX_CARD_NESTING_DEPTH) {
            violations.add("US02:max_card_nesting_depth_gt_2");
        }
        if (t.hasEmojiEyebrowBadge()) {
            violations.add("US03:emoji_eyebrow_badge_present");
        }
        if (belowMin(t.primaryToSecondaryCtaWeightRatio(), MIN_CTA_WEIGHT_RATIO)) {
            violations.add("US04:cta_weight_ratio_lt_2.2");
        }
    }

    private static void evaluateColorAndSurface(Telemetry t, List<String> violations) {
        if (belowMin(t.worstGradientStopWcagContrast(), MIN_WCAG_CONTRAST)) {
            violations.add("US06:worst_stop_wcag_lt_4.5");
        }
        if (belowMin(Math.abs(t.worstGradientStopApcaLc()), MIN_APCA_LC)) {
            violations.add("US06:worst_stop_apca_lt_60.0");
        }
        if (belowMin(t.midGradientChromaRatio(), MIN_MID_CHROMA_RATIO)) {
            violations.add("US06:mid_gradient_chroma_ratio_lt_0.72");
        }
        if (outsideRange(t.grainOpacity(), 0.0, MAX_GRAIN_OPACITY)) {
            violations.add("US07:grain_opacity_out_of_bounds");
        }
    }

    private static void evaluateMotionAndStability(Telemetry t, List<String> violations) {
        if (!t.hasTabularNums()) {
            violations.add("US08:missing_tabular_nums");
        }
        if (!Double.isFinite(t.clsScore()) || t.clsScore() != 0.0) {
            violations.add("US10:cls_score_nonzero");
        }
        if (outsideRange(t.staggerTotalMs(), 0.0, MAX_STAGGER_TOTAL_MS)) {
            violations.add("US09:stagger_total_ms_gt_320");
        }
        if (outsideRange(t.reducedMotionMaxMs(), 0.0, MAX_REDUCED_MOTION_MS)) {
            violations.add("US09:reduced_motion_ms_gt_120");
        }
        if (t.reducedMotionHasTranslate()) {
            violations.add("US09:reduced_motion_has_translate");
        }
    }

    private static void validatePassDagOrder(@Nullable List<@Nullable String> passes, List<String> violations) {
        if (passes == null || passes.isEmpty()) {
            violations.add("DAG:empty_executed_passes");
            return;
        }
        int prev = -1;
        for (String pass : passes) {
            int idx = pass == null ? -1 : MONOTONIC_PASS_DAG.indexOf(pass);
            if (idx < 0) {
                violations.add("DAG:unknown_pass:" + pass);
                continue;
            }
            if (idx <= prev) {
                violations.add("DAG:non_monotonic_pass:" + pass);
            }
            prev = idx;
        }
    }

    private static boolean belowMin(double value, double min) {
        return !Double.isFinite(value) || value < min;
    }

    private static boolean outsideRange(double value, double min, double max) {
        return !Double.isFinite(value) || value < min || value > max;
    }
}
