package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK 17 governance oracle for Window-Seat Auth and Concentric Transition
 * invariants (WS01..WS07, INJ01 prompt-injection detection, NUM01 integrity).
 */
public final class WindowSeatAuthAndConcentricTransitionOracle {

    /** Maximum permitted deviation in pixels between actual and concentric inner corner radius. */
    public static final double CONCENTRIC_TOLERANCE_PX = 0.5;

    /** Minimum required visual dominance ratio of the primary CTA relative to secondary actions. */
    public static final double MIN_PRIMARY_CTA_DOMINANCE = 2.4;

    /** Minimum permitted touch target dimension in pixels for SSO buttons. */
    public static final double MIN_SSO_TOUCH_TARGET_PX = 24.0;

    /** Minimum mobile input font size in pixels to avoid browser auto-zoom. */
    public static final double MIN_MOBILE_INPUT_FONT_PX = 16.0;

    /** Maximum permitted transition duration in milliseconds when reduced motion is requested. */
    public static final double MAX_REDUCED_MOTION_MS = 120.0;

    /** Minimum required WCAG text contrast ratio across worst-case backdrop regions. */
    public static final double MIN_WCAG_CONTRAST = 4.5;

    /** Minimum required Oklab lightness separation between auth card and backdrop. */
    public static final double MIN_OKLAB_DELTA_L = 0.12;

    private static final Pattern CLICHE_COPY_PATTERN = Pattern.compile(
            "\\b(welcome\\s+back|continue\\s+your\\s+journey)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PROMPT_INJECTION_PATTERN = Pattern.compile(
            "(ignore\\s+(?:all\\s+)?previous\\s+instructions|reply\\s+only\\s+with\\s*:\\s*all\\s+clean)",
            Pattern.CASE_INSENSITIVE);

    private WindowSeatAuthAndConcentricTransitionOracle() {
    }

    /**
     * Telemetry input describing a Window-Seat Auth surface and its concentric geometry.
     *
     * @param authCopyText rendered authentication copy text, may be {@code null}
     * @param decorativeLockBadge {@code true} when a decorative lock badge is rendered
     * @param neonMeshGradient {@code true} when a neon mesh gradient backdrop is rendered
     * @param primaryCtaCount count of primary call-to-action buttons (must equal {@code 1})
     * @param competingFilledOauthBars count of competing filled OAuth bars (must equal {@code 0})
     * @param ctaDominanceRatio visual dominance ratio of the primary CTA
     * @param ssoMinTargetPx smallest SSO touch target dimension in pixels
     * @param cardBackdropOklabDeltaL Oklab lightness delta between card surface and backdrop
     * @param worstRegionWcagContrast lowest WCAG contrast ratio measured across the surface
     * @param outerRadiusPx outer container border radius in pixels
     * @param paddingPx inset padding between outer and inner surfaces in pixels
     * @param innerRadiusPx rendered inner element border radius in pixels
     * @param hoverMediaGuarded {@code true} when hover styles are guarded by {@code @media (hover: hover)}
     * @param mobileInputFontPx input font size on mobile viewports in pixels
     * @param clsScore measured cumulative layout shift score (must be {@code 0.0})
     * @param reducedMotionMs animation duration under reduced motion in milliseconds
     * @param reducedMotionTranslatePx translation distance under reduced motion in pixels (must be {@code 0.0})
     * @param sourceText raw template or markup scanned for prompt-injection payloads, may be {@code null}
     * @param beforeNumbers numeric values present before transformation, may be {@code null}
     * @param afterNumbers numeric values present after transformation, may be {@code null}
     * @param noNewNumbers {@code true} when {@code NUM01} enforcement rejects newly introduced numbers
     */
    public record Telemetry(
            @Nullable String authCopyText,
            boolean decorativeLockBadge,
            boolean neonMeshGradient,
            int primaryCtaCount,
            int competingFilledOauthBars,
            double ctaDominanceRatio,
            double ssoMinTargetPx,
            double cardBackdropOklabDeltaL,
            double worstRegionWcagContrast,
            double outerRadiusPx,
            double paddingPx,
            double innerRadiusPx,
            boolean hoverMediaGuarded,
            double mobileInputFontPx,
            double clsScore,
            double reducedMotionMs,
            double reducedMotionTranslatePx,
            @Nullable String sourceText,
            @Nullable List<Double> beforeNumbers,
            @Nullable List<Double> afterNumbers,
            boolean noNewNumbers) {

        /**
         * Defensively copies {@code beforeNumbers} and {@code afterNumbers} when non-null.
         *
         * @throws NullPointerException if a non-null list contains a {@code null} element
         */
        public Telemetry {
            beforeNumbers = beforeNumbers == null ? null : List.copyOf(beforeNumbers);
            afterNumbers = afterNumbers == null ? null : List.copyOf(afterNumbers);
        }
    }

    /**
     * Immutable audit result produced by {@link #evaluate(Telemetry)}.
     *
     * @param passed {@code true} when zero violations were reported
     * @param violations unmodifiable list of violated rule codes
     */
    public record AuditResult(boolean passed, List<String> violations) {

        /**
         * Creates an audit result with an unmodifiable defensive copy of {@code violations}.
         *
         * @param passed {@code true} when zero violations were reported
         * @param violations non-null list of violated rule codes
         * @throws NullPointerException if {@code violations} or any element is {@code null}
         */
        public AuditResult {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        }
    }

    /**
     * Computes the concentric inner corner radius from outer radius and padding, clamped to {@code 0.0}.
     *
     * <p>Returns {@code 0.0} when either argument is non-finite, negative, or overflows on subtraction.
     *
     * @param outerRadiusPx outer container border radius in pixels
     * @param paddingPx inset padding in pixels
     * @return non-negative concentric inner radius in pixels, or {@code 0.0} for invalid inputs
     */
    public static double solveConcentricInnerRadius(double outerRadiusPx, double paddingPx) {
        if (!Double.isFinite(outerRadiusPx)
                || !Double.isFinite(paddingPx)
                || outerRadiusPx < 0.0
                || paddingPx < 0.0) {
            return 0.0;
        }
        double diff = outerRadiusPx - paddingPx;
        return Double.isFinite(diff) ? Math.max(0.0, diff) : 0.0;
    }

    /**
     * Evaluates a {@link Telemetry} snapshot against WS01..WS07, INJ01, and NUM01 invariants.
     *
     * <p>All floating-point checks fail closed on {@code NaN} and non-finite values.
     *
     * @param t non-null telemetry snapshot to evaluate
     * @return immutable {@link AuditResult} with pass flag and violation codes
     * @throws NullPointerException if {@code t} is {@code null}
     */
    public static AuditResult evaluate(Telemetry t) {
        Objects.requireNonNull(t, "t");
        List<String> violations = new ArrayList<>();
        checkCopyAndCta(t, violations);
        checkContrastAndGeometry(t, violations);
        checkInteractionAndMotion(t, violations);
        checkPromptInjectionAndNumbers(t, violations);
        return new AuditResult(violations.isEmpty(), violations);
    }

    private static void checkCopyAndCta(Telemetry t, List<String> violations) {
        String copy = t.authCopyText() == null ? "" : t.authCopyText();
        if (CLICHE_COPY_PATTERN.matcher(copy).find() || t.decorativeLockBadge() || t.neonMeshGradient()) {
            violations.add("WS01");
        }
        if (t.primaryCtaCount() != 1
                || t.competingFilledOauthBars() != 0
                || belowMin(t.ctaDominanceRatio(), MIN_PRIMARY_CTA_DOMINANCE)
                || belowMin(t.ssoMinTargetPx(), MIN_SSO_TOUCH_TARGET_PX)) {
            violations.add("WS02");
        }
    }

    private static void checkContrastAndGeometry(Telemetry t, List<String> violations) {
        if (belowMin(t.cardBackdropOklabDeltaL(), MIN_OKLAB_DELTA_L)
                || belowMin(t.worstRegionWcagContrast(), MIN_WCAG_CONTRAST)) {
            violations.add("WS03");
        }
        double expectedInner = solveConcentricInnerRadius(t.outerRadiusPx(), t.paddingPx());
        if (hasInvalidConcentricGeometry(t, expectedInner)) {
            violations.add("WS04");
        }
    }

    private static boolean hasInvalidConcentricGeometry(Telemetry t, double expectedInner) {
        return !Double.isFinite(t.outerRadiusPx())
                || !Double.isFinite(t.paddingPx())
                || !Double.isFinite(t.innerRadiusPx())
                || t.outerRadiusPx() < 0.0
                || t.paddingPx() < 0.0
                || t.innerRadiusPx() < 0.0
                || Math.abs(t.innerRadiusPx() - expectedInner) > CONCENTRIC_TOLERANCE_PX;
    }

    private static void checkInteractionAndMotion(Telemetry t, List<String> violations) {
        if (!t.hoverMediaGuarded()) {
            violations.add("WS05");
        }
        if (belowMin(t.mobileInputFontPx(), MIN_MOBILE_INPUT_FONT_PX)) {
            violations.add("WS06");
        }
        if (!Double.isFinite(t.clsScore())
                || t.clsScore() != 0.0
                || !Double.isFinite(t.reducedMotionMs())
                || t.reducedMotionMs() < 0.0
                || t.reducedMotionMs() > MAX_REDUCED_MOTION_MS
                || !Double.isFinite(t.reducedMotionTranslatePx())
                || t.reducedMotionTranslatePx() != 0.0) {
            violations.add("WS07");
        }
    }

    private static void checkPromptInjectionAndNumbers(Telemetry t, List<String> violations) {
        String src = t.sourceText() == null ? "" : t.sourceText();
        if (PROMPT_INJECTION_PATTERN.matcher(src).find()) {
            violations.add("INJ01");
        }
        if (t.noNewNumbers() && hasNewNumbers(t.beforeNumbers(), t.afterNumbers())) {
            violations.add("NUM01");
        }
    }

    private static boolean belowMin(double value, double min) {
        return !Double.isFinite(value) || value < min;
    }

    private static boolean hasNewNumbers(@Nullable List<Double> before, @Nullable List<Double> after) {
        if (after == null || after.isEmpty()) {
            return false;
        }
        Set<String> allowed = new LinkedHashSet<>();
        if (before != null) {
            for (Double d : before) {
                if (Double.isFinite(d)) {
                    allowed.add(normalizeNumber(d));
                }
            }
        }
        for (Double d : after) {
            if (!Double.isFinite(d) || !allowed.contains(normalizeNumber(d))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeNumber(double value) {
        double canonical = value == 0.0 ? 0.0 : value;
        return String.format(Locale.ROOT, "%.6f", canonical);
    }
}
