package com.shaft.mcp.motion;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK 17 SHAFT MCP oracle operationalizing Open-UI trigger, anchor-drift invariance,
 * compositor-only motion, and 3-axis accessibility (touch, keyboard, prefers-reduced-motion).
 */
public final class OpenUiInteractionAnchorAndA11yOracle {

    /** Maximum permitted bounding-box drift in pixels for anchored elements across 4 phases. */
    public static final double MAX_ANCHOR_DRIFT_PX = 1.0;

    /** Maximum Doherty interaction settle duration in milliseconds. */
    public static final double MAX_DOHERTY_SETTLE_MS = 400.0;

    /** Minimum required bounding-box motion delta in pixels between t0_idle and t2_mid_flight_peak. */
    public static final double MIN_ACTIVE_MOTION_DELTA_PX = 1.0;

    private static final double MIN_ASYMMETRIC_EXIT_RATIO = 0.70;
    private static final double MAX_ASYMMETRIC_EXIT_RATIO = 0.80;
    private static final double RATIO_EPSILON = 1e-9;

    private static final Pattern CSS_BLOCK_COMMENT = Pattern.compile("/\\*[\\s\\S]*?(?:\\*/|$)");
    private static final Pattern HEX_COLOR_TOKEN = Pattern.compile("#([0-9a-fA-F]{6})(?:[0-9a-fA-F]{2})?(?![0-9a-fA-F])");
    private static final Pattern TRANSITION_ALL_PATTERN = Pattern.compile(
            "(?i)\\btransition(?:-property)?\\s*:[^;{}]*(?<![-\\w])all(?![-\\w])");
    private static final Pattern SCALE_ZERO_PATTERN = Pattern.compile(
            "(?i)\\bscale(?:[xyz]|3d)?\\s*\\([^()]*?(?<![\\w.+-])[+-]?(?:0+(?:\\.0+)?|\\.0+)(?![\\w.])");

    /**
     * Banned legacy-blue and non-Caliber v2.1 6-digit hex payloads (without leading '#').
     * Canonical Caliber v2.1 SHAFT Krypton Sapphire (005596) and dark link (38BDF8) are allowed.
     */
    private static final Set<String> FORBIDDEN_LEGACY_HEX_CODES = Set.of(
            "C4162A", "526378", "06080D", "10141C", "161C28", "F2F7FF", "FF3B4D",
            "2F7DFF", "61D4FF", "1B5FD6", "0A6FBF", "0060A8", "006EC0", "0162AB",
            "00E5FF", "474747", "484848", "083344", "06B6D4", "0B1220", "07111F",
            "102A31", "00263F", "AF0505", "FFB547", "FFC46B", "7FD8C4", "4CC2FF",
            "8CC8FF", "7CC4FA", "F5FDFF", "DFF5F4", "0EA5E9", "14B8A6", "E11D48",
            "00447A", "B3DCFF", "D9EEFF");

    private OpenUiInteractionAnchorAndA11yOracle() {
    }

    /**
     * Axis-aligned bounding box sampled at a single interaction keyframe phase.
     *
     * @param x horizontal coordinate in logical pixels
     * @param y vertical coordinate in logical pixels
     * @param width element width in logical pixels
     * @param height element height in logical pixels
     */
    public record BoundingBox(double x, double y, double width, double height) {

        /**
         * Validates that all coordinates and dimensions are finite numbers and dimensions are non-negative.
         */
        public BoundingBox {
            if (!Double.isFinite(x) || !Double.isFinite(y)
                    || !Double.isFinite(width) || !Double.isFinite(height)) {
                throw new IllegalArgumentException("BoundingBox coordinates and dimensions must be finite");
            }
            if (width < 0.0 || height < 0.0) {
                throw new IllegalArgumentException("BoundingBox width and height must be non-negative");
            }
        }

        /**
         * Returns the maximum absolute delta across x, y, width, and height relative to {@code other}.
         *
         * @param other comparison bounding box
         * @return maximum component delta in pixels
         */
        public double maxDelta(BoundingBox other) {
            Objects.requireNonNull(other, "other must not be null");
            double dx = Math.abs(this.x - other.x);
            double dy = Math.abs(this.y - other.y);
            double dw = Math.abs(this.width - other.width);
            double dh = Math.abs(this.height - other.height);
            return Math.max(Math.max(dx, dy), Math.max(dw, dh));
        }
    }

    /**
     * Observed 4-phase interaction telemetry evaluated by {@link #evaluate(InteractionObservation)}.
     *
     * @param platform target platform ({@code android}, {@code ios}, {@code desktop}, or {@code web})
     * @param trigger interaction trigger name (e.g. {@code tap}, {@code swipe}, {@code drag})
     * @param anchoredPhaseBoxes map of anchored selector to 4 keyframe phase bounding boxes
     * @param activeElementBoxes 4 keyframe phase bounding boxes for the active moving element
     * @param settleDurationMs enter/settle transition duration in milliseconds
     * @param exitDurationMs exit/dismiss transition duration in milliseconds
     * @param hitTargetSize minimum interactive hit-target dimension in platform units (dp/pt/px)
     * @param keyboardOperable whether the interaction is fully operable via keyboard
     * @param keyboardLatencyMs keyboard invocation latency in milliseconds (must be 0.0)
     * @param focusRingVisible whether a visible focus indicator is present during keyboard traversal
     * @param reducedMotionZeroTranslation whether {@code prefers-reduced-motion: reduce} disables translation
     * @param cssTransitionSpec CSS transition/style specification associated with the interaction
     */
    public record InteractionObservation(
            @Nullable String platform,
            @Nullable String trigger,
            @Nullable Map<String, List<BoundingBox>> anchoredPhaseBoxes,
            @Nullable List<BoundingBox> activeElementBoxes,
            double settleDurationMs,
            double exitDurationMs,
            double hitTargetSize,
            boolean keyboardOperable,
            double keyboardLatencyMs,
            boolean focusRingVisible,
            boolean reducedMotionZeroTranslation,
            @Nullable String cssTransitionSpec) {
    }

    /**
     * Immutable evaluation outcome produced by {@link #evaluate(InteractionObservation)}.
     *
     * @param passed {@code true} when zero violations were recorded
     * @param maxAnchorDriftPx maximum measured drift in pixels across all valid anchored selectors
     * @param violations unmodifiable list of violated rule codes
     */
    public record OracleVerdict(boolean passed, double maxAnchorDriftPx, List<String> violations) {

        /**
         * Defensively copies {@code violations} into an unmodifiable list.
         */
        public OracleVerdict {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations must not be null"));
        }
    }

    /**
     * Returns the minimum platform Fitts hit-target floor in platform units
     * (Android 48dp, iOS 44pt, Desktop 36px, Web default 40px).
     *
     * @param platform platform identifier (case-insensitive; defaults to {@code web} when null)
     * @return minimum hit-target size
     */
    public static double minimumHitTargetForPlatform(@Nullable String platform) {
        String normalized = platform == null ? "web" : platform.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "android" -> 48.0;
            case "ios" -> 44.0;
            case "desktop" -> 36.0;
            default -> 40.0;
        };
    }

    /**
     * Evaluates an observed 4-phase interaction against Open-UI anchor invariance, active motion,
     * Doherty timing, platform hit-target floors, 3-axis accessibility, and Caliber v2.1 CSS hygiene.
     *
     * @param obs interaction observation to audit
     * @return deterministic {@link OracleVerdict}
     */
    public static OracleVerdict evaluate(InteractionObservation obs) {
        Objects.requireNonNull(obs, "obs must not be null");
        List<String> violations = new ArrayList<>();
        double maxDrift = validateAnchors(obs.anchoredPhaseBoxes(), violations);
        validateActiveMotion(obs.activeElementBoxes(), violations);
        validateTiming(obs.settleDurationMs(), obs.exitDurationMs(), violations);
        validateAccessibility(obs, violations);
        validateCssSpec(obs.cssTransitionSpec(), violations);
        return new OracleVerdict(violations.isEmpty(), maxDrift, violations);
    }

    private static double validateAnchors(
            @Nullable Map<String, List<BoundingBox>> anchoredPhaseBoxes,
            List<String> violations) {
        if (anchoredPhaseBoxes == null || anchoredPhaseBoxes.isEmpty()) {
            violations.add("MISSING_ANCHORED_SELECTORS");
            return 0.0;
        }
        double maxDrift = 0.0;
        for (Map.Entry<String, List<BoundingBox>> entry : anchoredPhaseBoxes.entrySet()) {
            String selector = entry.getKey();
            if (selector == null || selector.isBlank()) {
                violations.add("BLANK_ANCHORED_SELECTOR");
                continue;
            }
            List<BoundingBox> boxes = entry.getValue();
            if (boxes == null || !hasFourValidBoxes(boxes)) {
                violations.add("ANCHOR_REQUIRES_FOUR_KEYFRAME_PHASES:" + selector);
                continue;
            }
            maxDrift = Math.max(maxDrift, measureAnchorDrift(selector, boxes, violations));
        }
        return maxDrift;
    }

    private static double measureAnchorDrift(
            String selector,
            List<BoundingBox> boxes,
            List<String> violations) {
        BoundingBox base = boxes.get(0);
        double selectorMaxDrift = 0.0;
        boolean exceeded = false;
        for (int i = 1; i < boxes.size(); i++) {
            double drift = base.maxDelta(boxes.get(i));
            selectorMaxDrift = Math.max(selectorMaxDrift, drift);
            if (drift > MAX_ANCHOR_DRIFT_PX) {
                exceeded = true;
            }
        }
        if (exceeded) {
            violations.add("ANCHOR_DRIFT_EXCEEDED:" + selector);
        }
        return selectorMaxDrift;
    }

    private static void validateActiveMotion(
            @Nullable List<BoundingBox> activeElementBoxes,
            List<String> violations) {
        if (activeElementBoxes == null || !hasFourValidBoxes(activeElementBoxes)) {
            violations.add("ACTIVE_TARGET_REQUIRES_FOUR_PHASES");
            return;
        }
        double motionDelta = activeElementBoxes.get(0).maxDelta(activeElementBoxes.get(2));
        if (motionDelta <= MIN_ACTIVE_MOTION_DELTA_PX) {
            violations.add("STATIC_PRE_INTERACTION_CAPTURE_DETECTED");
        }
    }

    private static boolean hasFourValidBoxes(List<BoundingBox> boxes) {
        if (boxes.size() != 4) {
            return false;
        }
        for (BoundingBox box : boxes) {
            if (box == null) {
                return false;
            }
        }
        return true;
    }

    private static void validateTiming(
            double settleDurationMs,
            double exitDurationMs,
            List<String> violations) {
        if (!Double.isFinite(settleDurationMs)
                || settleDurationMs < 0.0
                || settleDurationMs > MAX_DOHERTY_SETTLE_MS) {
            violations.add("SETTLE_DURATION_EXCEEDS_400MS_BUDGET");
            return;
        }
        if (!Double.isFinite(exitDurationMs) || exitDurationMs < 0.0) {
            violations.add("ASYMMETRIC_EXIT_RATIO_OUT_OF_RANGE");
            return;
        }
        if (settleDurationMs == 0.0) {
            if (exitDurationMs != 0.0) {
                violations.add("ASYMMETRIC_EXIT_RATIO_OUT_OF_RANGE");
            }
            return;
        }
        double ratio = exitDurationMs / settleDurationMs;
        if (ratio < MIN_ASYMMETRIC_EXIT_RATIO - RATIO_EPSILON
                || ratio > MAX_ASYMMETRIC_EXIT_RATIO + RATIO_EPSILON) {
            violations.add("ASYMMETRIC_EXIT_RATIO_OUT_OF_RANGE");
        }
    }

    private static void validateAccessibility(
            InteractionObservation obs,
            List<String> violations) {
        double minHit = minimumHitTargetForPlatform(obs.platform());
        if (!Double.isFinite(obs.hitTargetSize()) || obs.hitTargetSize() < minHit) {
            violations.add("HIT_TARGET_BELOW_PLATFORM_FLOOR");
        }
        if (!obs.keyboardOperable()
                || !obs.focusRingVisible()
                || !Double.isFinite(obs.keyboardLatencyMs())
                || obs.keyboardLatencyMs() != 0.0) {
            violations.add("KEYBOARD_A11Y_OR_ZERO_MS_PARITY_FAILED");
        }
        if (!obs.reducedMotionZeroTranslation()) {
            violations.add("REDUCED_MOTION_TRANSLATION_LEAK");
        }
    }

    private static void validateCssSpec(
            @Nullable String cssTransitionSpec,
            List<String> violations) {
        if (cssTransitionSpec == null || cssTransitionSpec.isBlank()) {
            return;
        }
        String sanitizedCss = CSS_BLOCK_COMMENT.matcher(cssTransitionSpec).replaceAll(" ");
        if (TRANSITION_ALL_PATTERN.matcher(sanitizedCss).find()) {
            violations.add("FORBIDDEN_TRANSITION_ALL");
        }
        if (SCALE_ZERO_PATTERN.matcher(sanitizedCss).find()) {
            violations.add("FORBIDDEN_SCALE_ZERO");
        }
        if (containsForbiddenLegacyHex(sanitizedCss)) {
            violations.add("FORBIDDEN_LEGACY_BLUE_HEX");
        }
    }

    private static boolean containsForbiddenLegacyHex(String css) {
        Matcher matcher = HEX_COLOR_TOKEN.matcher(css);
        while (matcher.find()) {
            String hexPayload = matcher.group(1).toUpperCase(Locale.ROOT);
            if (FORBIDDEN_LEGACY_HEX_CODES.contains(hexPayload)) {
                return true;
            }
        }
        return false;
    }
}
