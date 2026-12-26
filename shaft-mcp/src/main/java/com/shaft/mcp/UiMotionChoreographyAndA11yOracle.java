package com.shaft.mcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-JDK 17 UI motion choreography, WCAG 2.3.3 reduced-motion, and CSS containment oracle.
 *
 * <p>Clean-room synthesis inspired by public motion-direction rules in
 * LottieFiles/motion-design-skill (MIT, d77a9fc) reconciled against W3C WCAG 2.3.3
 * and CSS Transform Containment (persisted identity transform issue #5).
 * Zero third-party dependencies (+0 Maven deps); zero network I/O.
 */
public final class UiMotionChoreographyAndA11yOracle {

    public static final double MAX_ONE_THIRD_VIEWPORT_RATIO = 1.0 / 3.0;
    public static final double REDUCED_MOTION_MAX_TRAVEL_RATIO = 0.05;
    public static final int MAX_SIMULTANEOUS_ACTIVE = 3;
    public static final int MAX_GLOBAL_STAGGER_MS = 500;

    private static final Set<String> LAYOUT_THRASH_PROPERTIES = Set.of(
            "top", "left", "right", "bottom", "width", "height", "margin", "padding", "border-width",
            "margin-top", "margin-right", "margin-bottom", "margin-left",
            "padding-top", "padding-right", "padding-bottom", "padding-left",
            "min-width", "max-width", "min-height", "max-height", "inset", "gap", "font-size", "line-height"
    );

    private static final Set<String> SPATIAL_PROPERTIES = Set.of(
            "transform", "translate", "translatex", "translatey", "translatez", "translate3d",
            "scale", "scalex", "scaley", "rotate", "rotatex", "rotatey", "rotatez"
    );

    public enum StateKind {
        ENTRANCE,
        EXIT,
        ONSCREEN,
        AMBIENT,
        ERROR_SHAKE,
        PRESS,
        SPINNER
    }

    public record ElementMotionSample(
            String elementId,
            StateKind stateKind,
            List<String> properties,
            String easing,
            int durationMs,
            int delayMs,
            double travelViewportRatio,
            double overshootRatio,
            boolean persistedIdentityTransform,
            boolean reducedMotionActive
    ) {
        public ElementMotionSample {
            Objects.requireNonNull(elementId, "elementId must not be null");
            Objects.requireNonNull(stateKind, "stateKind must not be null");
            Objects.requireNonNull(properties, "properties must not be null");
            Objects.requireNonNull(easing, "easing must not be null");
            if (elementId.isBlank()) {
                throw new IllegalArgumentException("elementId must not be blank");
            }
            if (durationMs < 0 || delayMs < 0) {
                throw new IllegalArgumentException("durationMs and delayMs must be >= 0");
            }
            if (!Double.isFinite(travelViewportRatio) || travelViewportRatio < 0.0
                    || !Double.isFinite(overshootRatio) || overshootRatio < 0.0) {
                throw new IllegalArgumentException("travelViewportRatio and overshootRatio must be finite and >= 0.0");
            }
            properties = List.copyOf(properties);
        }
    }

    public record MotionAuditReport(
            boolean passed,
            int sampleCount,
            int activeNonAmbientCount,
            int maxDelaySpreadMs,
            List<String> ruleViolations
    ) {
        public MotionAuditReport {
            ruleViolations = List.copyOf(ruleViolations);
        }
    }

    private UiMotionChoreographyAndA11yOracle() {
    }

    /** Audits a scene's motion samples against layout-thrash, easing, WCAG 2.3.3, and budget rules. */
    public static MotionAuditReport auditScene(List<ElementMotionSample> samples) {
        Objects.requireNonNull(samples, "samples must not be null");
        Set<String> violations = new LinkedHashSet<>();

        int nonAmbientCount = 0;
        int minDelay = Integer.MAX_VALUE;
        int maxDelay = 0;

        for (ElementMotionSample sample : samples) {
            if (sample.stateKind() != StateKind.AMBIENT) {
                nonAmbientCount++;
                minDelay = Math.min(minDelay, sample.delayMs());
                maxDelay = Math.max(maxDelay, sample.delayMs());
            }
            auditSample(sample, violations);
        }

        int delaySpread = nonAmbientCount > 1 ? (maxDelay - minDelay) : 0;
        if (nonAmbientCount > MAX_SIMULTANEOUS_ACTIVE || delaySpread > MAX_GLOBAL_STAGGER_MS) {
            violations.add("ATTENTION_BUDGET_EXCEEDED");
        }

        List<String> ordered = Collections.unmodifiableList(new ArrayList<>(violations));
        return new MotionAuditReport(ordered.isEmpty(), samples.size(), nonAmbientCount, delaySpread, ordered);
    }

    private static void auditSample(ElementMotionSample sample, Set<String> violations) {
        String normEasing = sample.easing().trim().toLowerCase(Locale.ROOT);
        List<String> normProps = sample.properties().stream()
                .map(p -> p.trim().toLowerCase(Locale.ROOT))
                .toList();
        checkLayoutThrash(normProps, violations);
        checkLinearEasing(sample, normEasing, normProps, violations);
        checkMotionMode(sample, normProps, violations);
        if (sample.travelViewportRatio() > MAX_ONE_THIRD_VIEWPORT_RATIO + 1e-9) {
            violations.add("ONE_THIRD_SCREEN_DISTANCE_EXCEEDED");
        }
        checkDirectionalEasing(sample, normEasing, violations);
        if (sample.persistedIdentityTransform()) {
            violations.add("PERSISTED_IDENTITY_TRANSFORM_CONTAINING_BLOCK");
        }
    }

    private static void checkLayoutThrash(List<String> normProps, Set<String> violations) {
        for (String prop : normProps) {
            if (LAYOUT_THRASH_PROPERTIES.contains(prop)) {
                violations.add("NON_COMPOSITED_LAYOUT_THRASH");
            }
        }
    }

    private static void checkLinearEasing(
            ElementMotionSample sample, String normEasing, List<String> normProps, Set<String> violations) {
        boolean hasSpatialProp = normProps.stream().anyMatch(SPATIAL_PROPERTIES::contains);
        boolean nonExemptState = sample.stateKind() != StateKind.SPINNER && sample.stateKind() != StateKind.AMBIENT;
        boolean moves = hasSpatialProp || sample.travelViewportRatio() > 0.0;
        if ("linear".equals(normEasing) && nonExemptState && moves) {
            violations.add("SPATIAL_LINEAR_EASING_FORBIDDEN");
        }
    }

    private static void checkMotionMode(
            ElementMotionSample sample, List<String> normProps, Set<String> violations) {
        if (sample.reducedMotionActive()) {
            boolean vestibular = sample.travelViewportRatio() > REDUCED_MOTION_MAX_TRAVEL_RATIO
                    || sample.overshootRatio() > 0.0
                    || sample.stateKind() == StateKind.AMBIENT;
            if (vestibular) {
                violations.add("REDUCED_MOTION_VESTIBULAR_VIOLATION");
            }
            return;
        }
        boolean opacityOnly = !normProps.isEmpty() && normProps.stream().allMatch("opacity"::equals);
        boolean majorState = sample.stateKind() == StateKind.ENTRANCE || sample.stateKind() == StateKind.EXIT;
        if (opacityOnly && majorState) {
            violations.add("OPACITY_ONLY_MAJOR_STATE_CHANGE");
        }
    }

    private static void checkDirectionalEasing(
            ElementMotionSample sample, String normEasing, Set<String> violations) {
        boolean enterMismatch = sample.stateKind() == StateKind.ENTRANCE
                && normEasing.contains("ease-in") && !normEasing.contains("ease-in-out");
        boolean exitMismatch = sample.stateKind() == StateKind.EXIT
                && normEasing.contains("ease-out") && !normEasing.contains("ease-in-out");
        boolean shakeMismatch = sample.stateKind() == StateKind.ERROR_SHAKE && sample.overshootRatio() > 0.0;
        if (enterMismatch || exitMismatch || shakeMismatch) {
            violations.add("DIRECTIONAL_EASING_MISMATCH");
        }
    }
}
