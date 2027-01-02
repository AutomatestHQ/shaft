package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-JDK 17 SHAFT MCP oracle auditing the 36 web kinetic text effects (TX01..TX36)
 * across split-DOM {@code .sr-only} accessibility, W3C alreq-gap Arabic cursive integrity,
 * zero-CLS intrinsic width reservation, compositor properties, WCAG 2.2 AA, and reduced motion.
 */
public final class KineticTextAccessibilityAndClsOracle {

    /** CSS properties eligible for GPU-composited animation without layout thrashing. */
    public static final Set<String> GPU_SAFE_PROPERTIES = Set.of(
            "transform", "opacity", "clip-path", "filter", "stroke-dashoffset");

    /** Effect IDs that must reserve inline width to avoid layout jumps during animation. */
    public static final Set<String> CLS_RESERVATION_EFFECTS = Set.of(
            "TX05", "TX11", "TX17", "TX19", "TX30", "TX32", "TX34");

    /** Effect IDs exposing interactive handles requiring control contrast, target size, and keyboard fallback. */
    public static final Set<String> INTERACTIVE_HANDLE_EFFECTS = Set.of(
            "TX06", "TX10", "TX15", "TX20", "TX22");

    /** Canonical unmodifiable map of the 36 supported kinetic text effect IDs to their display names. */
    public static final Map<String, String> EFFECTS_36;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("TX01", "Roll Over");
        m.put("TX02", "AI Stream");
        m.put("TX03", "Dock");
        m.put("TX04", "Autocorrect");
        m.put("TX05", "Word Wheel");
        m.put("TX06", "To Tag");
        m.put("TX07", "Underline");
        m.put("TX08", "Magnetic");
        m.put("TX09", "Unmask");
        m.put("TX10", "Tab Slide");
        m.put("TX11", "Width Wave");
        m.put("TX12", "Circle It");
        m.put("TX13", "Repel");
        m.put("TX14", "Soft Reveal");
        m.put("TX15", "Reflow");
        m.put("TX16", "Brackets");
        m.put("TX17", "Copied");
        m.put("TX18", "Slices");
        m.put("TX19", "Case Shift");
        m.put("TX20", "Resize");
        m.put("TX21", "Typing Dots");
        m.put("TX22", "Compare");
        m.put("TX23", "Focus");
        m.put("TX24", "Cursor Trail");
        m.put("TX25", "Find");
        m.put("TX26", "On a Path");
        m.put("TX27", "Edits");
        m.put("TX28", "Hover Fill");
        m.put("TX29", "Voice");
        m.put("TX30", "Open Up");
        m.put("TX31", "Lean");
        m.put("TX32", "Skeleton");
        m.put("TX33", "Ripple");
        m.put("TX34", "Expand");
        m.put("TX35", "Repeat");
        m.put("TX36", "Scroll Fill");
        EFFECTS_36 = Collections.unmodifiableMap(m);
    }

    private KineticTextAccessibilityAndClsOracle() {
    }

    /**
     * Telemetry snapshot for a single kinetic text effect audit.
     *
     * @param effectId effect identifier expected to exist in {@link #EFFECTS_36}
     * @param canonicalText canonical plain text represented by the animated element
     * @param splitChildSpanCount count of split child {@code span} nodes rendered for animation
     * @param hasSrOnlyCanonicalNode {@code true} when a screen-reader-only canonical text node is present
     * @param splitContainerAriaHidden {@code true} when the split visual container sets {@code aria-hidden}
     * @param usesWebkitTextStroke {@code true} when {@code -webkit-text-stroke} is applied to the text
     * @param letterSpacingEm applied {@code letter-spacing} value in {@code em} units
     * @param reservedWidthPx reserved inline width in pixels before animation
     * @param activeWidthPx active rendered inline width in pixels during animation
     * @param clsScore measured cumulative layout shift score (must be {@code 0.0})
     * @param animatedProperties non-null list of animated CSS property names
     * @param flashHz measured flash frequency in Hz (must be within {@code [0.0, 3.0]})
     * @param prefersReducedMotion {@code true} when evaluating under reduced-motion preference
     * @param durationMs animation duration in milliseconds
     * @param textContrastRatio foreground-to-background text contrast ratio (minimum {@code 4.5})
     * @param controlContrastRatio interactive handle contrast ratio (minimum {@code 3.0})
     * @param targetMinDimensionPx smallest interactive hit target dimension in pixels (minimum {@code 24.0})
     * @param hasKeyboardFallback {@code true} when interactive controls provide a keyboard equivalent
     * @param isStreaming {@code true} when {@code TX02} is actively streaming tokens
     * @param ariaBusy {@code true} when {@code aria-busy="true"} is set while streaming
     * @param ariaLiveIntervalMs throttle interval for {@code aria-live} updates in milliseconds
     * @param autoRunDurationMs total auto-running animation duration in milliseconds
     * @param hasPauseOrStopControl {@code true} when a pause or stop control is exposed
     */
    public record TelemetrySnapshot(
            String effectId,
            String canonicalText,
            int splitChildSpanCount,
            boolean hasSrOnlyCanonicalNode,
            boolean splitContainerAriaHidden,
            boolean usesWebkitTextStroke,
            double letterSpacingEm,
            double reservedWidthPx,
            double activeWidthPx,
            double clsScore,
            List<String> animatedProperties,
            double flashHz,
            boolean prefersReducedMotion,
            int durationMs,
            double textContrastRatio,
            double controlContrastRatio,
            double targetMinDimensionPx,
            boolean hasKeyboardFallback,
            boolean isStreaming,
            boolean ariaBusy,
            int ariaLiveIntervalMs,
            int autoRunDurationMs,
            boolean hasPauseOrStopControl) {

        /**
         * Validates non-null fields and defensively copies {@code animatedProperties}.
         *
         * @param effectId non-null effect identifier
         * @param canonicalText non-null canonical text
         * @param animatedProperties non-null list of animated CSS property names
         * @throws NullPointerException if {@code effectId}, {@code canonicalText}, or {@code animatedProperties}
         *     (or any element of {@code animatedProperties}) is {@code null}
         */
        public TelemetrySnapshot {
            Objects.requireNonNull(effectId, "effectId");
            Objects.requireNonNull(canonicalText, "canonicalText");
            animatedProperties = List.copyOf(Objects.requireNonNull(animatedProperties, "animatedProperties"));
        }
    }

    /**
     * Immutable audit report produced by {@link #audit(TelemetrySnapshot)}.
     *
     * @param passed {@code true} when zero violations were reported
     * @param violations unmodifiable list of violation codes
     */
    public record AuditReport(boolean passed, List<String> violations) {

        /**
         * Creates an audit report with an unmodifiable defensive copy of {@code violations}.
         *
         * @param passed {@code true} when zero violations were reported
         * @param violations non-null list of violation codes
         * @throws NullPointerException if {@code violations} or any element is {@code null}
         */
        public AuditReport {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        }
    }

    /**
     * Returns {@code true} when {@code text} contains any Unicode code point in the Arabic script blocks.
     *
     * @param text non-null text to inspect
     * @return {@code true} if at least one Arabic cursive code point is present
     * @throws NullPointerException if {@code text} is {@code null}
     */
    public static boolean containsArabicCursive(String text) {
        Objects.requireNonNull(text, "text");
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isArabicCodePoint(cp)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    /**
     * Audits a kinetic text telemetry snapshot against accessibility, Arabic cursive integrity,
     * CLS reservation, compositor safety, and WCAG 2.2 AA rules.
     *
     * <p>All floating-point checks fail closed on {@code NaN} and non-finite values.
     *
     * @param snap non-null telemetry snapshot to evaluate
     * @return immutable {@link AuditReport} containing pass status and violations
     * @throws NullPointerException if {@code snap} is {@code null}
     */
    public static AuditReport audit(TelemetrySnapshot snap) {
        Objects.requireNonNull(snap, "snap");
        if (!EFFECTS_36.containsKey(snap.effectId())) {
            return new AuditReport(false, List.of("UNKNOWN_KINETIC_EFFECT:" + snap.effectId()));
        }
        List<String> violations = new ArrayList<>();
        checkSplitDomAndArabic(snap, violations);
        checkLayoutAndCls(snap, violations);
        checkMotionAndContrast(snap, violations);
        checkInteractiveAndStreaming(snap, violations);
        return new AuditReport(violations.isEmpty(), violations);
    }

    private static boolean isArabicCodePoint(int cp) {
        return (cp >= 0x0600 && cp <= 0x06FF)
                || (cp >= 0x0750 && cp <= 0x077F)
                || (cp >= 0x08A0 && cp <= 0x08FF)
                || (cp >= 0xFB50 && cp <= 0xFDFF)
                || (cp >= 0xFE70 && cp <= 0xFEFC);
    }

    private static void checkSplitDomAndArabic(TelemetrySnapshot snap, List<String> violations) {
        if (snap.splitChildSpanCount() > 1
                && (!snap.hasSrOnlyCanonicalNode() || !snap.splitContainerAriaHidden())) {
            violations.add("SPLIT_DOM_MISSING_SR_ONLY_OR_ARIA_HIDDEN");
        }
        if (!containsArabicCursive(snap.canonicalText())) {
            return;
        }
        if (snap.splitChildSpanCount() > 1) {
            violations.add("ARABIC_CURSIVE_PER_LETTER_SPLIT_FORBIDDEN");
        }
        if (!Double.isFinite(snap.letterSpacingEm()) || Math.abs(snap.letterSpacingEm()) > 1e-6) {
            violations.add("ARABIC_NONZERO_LETTER_SPACING_FORBIDDEN");
        }
        if (snap.usesWebkitTextStroke()) {
            violations.add("ARABIC_ALREQ_TEXT_STROKE_JOIN_SEVER_FORBIDDEN");
        }
    }

    private static void checkLayoutAndCls(TelemetrySnapshot snap, List<String> violations) {
        if (CLS_RESERVATION_EFFECTS.contains(snap.effectId()) && hasUnreservedWidthJump(snap)) {
            violations.add("UNRESERVED_INLINE_WIDTH_JUMP");
        }
        if (!Double.isFinite(snap.clsScore()) || snap.clsScore() < 0.0 || snap.clsScore() > 0.0) {
            violations.add("NON_ZERO_CLS_SCORE");
        }
        for (String prop : snap.animatedProperties()) {
            if (!GPU_SAFE_PROPERTIES.contains(prop)) {
                violations.add("LAYOUT_THRASH_ANIMATED_PROPERTY:" + prop);
            }
        }
    }

    private static boolean hasUnreservedWidthJump(TelemetrySnapshot snap) {
        return !Double.isFinite(snap.activeWidthPx())
                || !Double.isFinite(snap.reservedWidthPx())
                || Math.abs(snap.activeWidthPx() - snap.reservedWidthPx()) > 0.5;
    }

    private static void checkMotionAndContrast(TelemetrySnapshot snap, List<String> violations) {
        if (!Double.isFinite(snap.flashHz()) || snap.flashHz() < 0.0 || snap.flashHz() > 3.0) {
            violations.add("WCAG_2_3_1_FLASH_RATE_EXCEEDED");
        }
        if (snap.durationMs() < 0 || (snap.prefersReducedMotion() && snap.durationMs() > 0)) {
            violations.add("REDUCED_MOTION_NON_ZERO_DURATION");
        }
        if (!Double.isFinite(snap.textContrastRatio()) || snap.textContrastRatio() < 4.5) {
            violations.add("WCAG_1_4_3_TEXT_CONTRAST_BELOW_4_5");
        }
        if (snap.autoRunDurationMs() > 5000 && !snap.hasPauseOrStopControl()) {
            violations.add("WCAG_2_2_2_MISSING_PAUSE_OR_STOP_CONTROL");
        }
    }

    private static void checkInteractiveAndStreaming(TelemetrySnapshot snap, List<String> violations) {
        if (INTERACTIVE_HANDLE_EFFECTS.contains(snap.effectId())) {
            if (!Double.isFinite(snap.controlContrastRatio()) || snap.controlContrastRatio() < 3.0) {
                violations.add("WCAG_1_4_11_CONTROL_CONTRAST_BELOW_3_0");
            }
            if (!Double.isFinite(snap.targetMinDimensionPx()) || snap.targetMinDimensionPx() < 24.0) {
                violations.add("WCAG_2_5_8_TARGET_SIZE_BELOW_24PX");
            }
            if (!snap.hasKeyboardFallback()) {
                violations.add("WCAG_2_5_7_MISSING_KEYBOARD_FALLBACK");
            }
        }
        if ("TX02".equals(snap.effectId()) && snap.isStreaming()) {
            if (!snap.ariaBusy()) {
                violations.add("STREAMING_MISSING_ARIA_BUSY");
            }
            if (snap.ariaLiveIntervalMs() < 400) {
                violations.add("ARIA_LIVE_TOKEN_STORM_BELOW_400MS");
            }
        }
    }
}
