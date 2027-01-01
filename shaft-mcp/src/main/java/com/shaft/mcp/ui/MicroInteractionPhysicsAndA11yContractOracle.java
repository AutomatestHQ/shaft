// SPDX-License-Identifier: MIT
package com.shaft.mcp.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK 17 deterministic QA oracle for micro-interaction compositor safety,
 * rubber-band boundary math, velocity-tilt clamping, RTL mirroring, and WCAG 2.2 parity.
 */
public final class MicroInteractionPhysicsAndA11yContractOracle {

    private static final Set<String> FORBIDDEN_TRANSITION_PROPS = Set.of(
            "all", "height", "width", "min-height", "max-height", "min-width", "max-width",
            "top", "left", "right", "bottom", "inset", "margin", "padding",
            "border-width", "font-size", "line-height", "gap"
    );
    private static final Pattern COMMA = Pattern.compile(",");

    /** Maximum permitted showcase tilt angle in degrees (vestibular comfort ceiling). */
    public static final double MAX_SHOWCASE_TILT_DEG = 6.0;

    /** Minimum WCAG 2.2 SC 2.2.1 adjustable undo window in milliseconds. */
    public static final int MIN_WCAG_221_UNDO_MS = 5000;

    private MicroInteractionPhysicsAndA11yContractOracle() {
    }

    /**
     * Returns the expected logical horizontal progress sign ({@code +1} for LTR, {@code -1} for RTL).
     *
     * @param rtl {@code true} when {@code dir="rtl"} is active
     * @return {@code -1} for RTL, {@code +1} for LTR
     */
    public static int expectedHorizontalSign(boolean rtl) {
        return rtl ? -1 : 1;
    }

    /**
     * Computes damped rubber-band overscroll displacement {@code (0.55 * d * R) / (d + 0.55 * R)}.
     *
     * @param rawDeltaPx raw pull distance in pixels
     * @param maxRangePx asymptotic maximum pull range in pixels
     * @return clamped positive displacement, or {@code 0.0} for non-positive/non-finite inputs
     */
    public static double computeRubberBandDisplacement(double rawDeltaPx, double maxRangePx) {
        if (!Double.isFinite(rawDeltaPx) || !Double.isFinite(maxRangePx)
                || rawDeltaPx <= 0.0 || maxRangePx <= 0.0) {
            return 0.0;
        }
        double scaledRange = 0.55 * maxRangePx;
        double lo = Math.min(rawDeltaPx, scaledRange);
        double hi = Math.max(rawDeltaPx, scaledRange);
        return lo / (1.0 + lo / hi);
    }

    /**
     * Computes clamped velocity tilt in degrees, honoring {@code prefers-reduced-motion},
     * RTL mirroring, and canonical positive {@code 0.0} at rest.
     *
     * @param velocityPxPerMs horizontal pointer velocity in px/ms
     * @param reducedMotion {@code true} when {@code prefers-reduced-motion: reduce} is active
     * @param rtl {@code true} when {@code dir="rtl"} is active
     * @return clamped tilt angle in {@code [-MAX_SHOWCASE_TILT_DEG, +MAX_SHOWCASE_TILT_DEG]}
     */
    public static double computeClampedVelocityTiltDeg(double velocityPxPerMs, boolean reducedMotion, boolean rtl) {
        if (reducedMotion || !Double.isFinite(velocityPxPerMs) || velocityPxPerMs == 0.0) {
            return 0.0;
        }
        double raw = velocityPxPerMs * 12.0 * expectedHorizontalSign(rtl);
        return Math.max(-MAX_SHOWCASE_TILT_DEG, Math.min(MAX_SHOWCASE_TILT_DEG, raw));
    }

    /**
     * Audits a micro-interaction contract for compositor-only transitions, WCAG 2.2 SC 2.5.1/2.5.7
     * single-pointer alternatives, WCAG 2.2 SC 2.2.1 undo timing, and settled animation frames.
     *
     * @param transitionProps CSS properties animated by the micro-interaction (nullable)
     * @param pathOrDragGesture {@code true} when the widget uses a path, swipe, or drag gesture
     * @param hasSinglePointerAlternative {@code true} when a single-pointer/keyboard fallback exists
     * @param timedCommit {@code true} when an automatic timed commit or undo window is used
     * @param undoDurationMs undo countdown duration in milliseconds
     * @param pausesOnFocusOrHover {@code true} when the countdown pauses on focus or hover
     * @param pendingAnimations count of unsettled active animations (must be non-negative)
     * @return unmodifiable list of deterministic violation codes (empty when compliant)
     */
    public static List<String> auditInteractionContract(
            @Nullable List<? extends @Nullable String> transitionProps,
            boolean pathOrDragGesture,
            boolean hasSinglePointerAlternative,
            boolean timedCommit,
            int undoDurationMs,
            boolean pausesOnFocusOrHover,
            int pendingAnimations) {
        if (pendingAnimations < 0) {
            throw new IllegalArgumentException("pendingAnimations must be non-negative: " + pendingAnimations);
        }
        List<String> violations = new ArrayList<>();
        collectForbiddenTransitions(transitionProps, violations);
        if (pathOrDragGesture && !hasSinglePointerAlternative) {
            violations.add("WCAG_251_257_SINGLE_POINTER_ALT_REQUIRED");
        }
        if (timedCommit && (undoDurationMs < MIN_WCAG_221_UNDO_MS || !pausesOnFocusOrHover)) {
            violations.add("WCAG_221_TIMING_ADJUSTABLE_VIOLATION");
        }
        if (pendingAnimations > 0) {
            violations.add("UNSETTLED_ANIMATION_FRAME");
        }
        return Collections.unmodifiableList(violations);
    }

    private static void collectForbiddenTransitions(
            @Nullable List<? extends @Nullable String> transitionProps,
            List<String> violations) {
        if (transitionProps == null) {
            return;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (@Nullable String entry : transitionProps) {
            if (entry != null) {
                for (String token : COMMA.split(entry, -1)) {
                    String normalized = token.trim().toLowerCase(Locale.ROOT);
                    if (isLayoutThrashProperty(normalized) && seen.add(normalized)) {
                        violations.add("LAYOUT_THRASH_TRANSITION:" + normalized);
                    }
                }
            }
        }
    }

    private static boolean isLayoutThrashProperty(String normalized) {
        return FORBIDDEN_TRANSITION_PROPS.contains(normalized)
                || normalized.startsWith("margin-")
                || normalized.startsWith("padding-")
                || normalized.startsWith("inset-");
    }
}
