package com.shaft.gui.internal.visual.a11y;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Five production UI reflow, chip-disclosure, reduced-motion, focus-ring, and interrupted
 * micro-interaction assertions aligned with WCAG 2.4.11, 2.4.13, and 2.5.2 (#8601).
 */
public final class UiMicroInteractionAssertions {
    /** Minimum WCAG 2.4.13 focus-indicator contrast ratio. */
    public static final double MIN_FOCUS_CONTRAST_RATIO = 3.0d;

    /**
     * Unified UI assertion verdict.
     *
     * @param passed {@code true} when zero violations occurred
     * @param violations ordered diagnostic messages
     */
    public record UiAssertionResult(boolean passed, List<String> violations) {
        /** Seals violations immutably. */
        public UiAssertionResult {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    /**
     * Chip/tag row layout state.
     *
     * @param truncatedCount number of chips hidden or truncated by ellipsis
     * @param hasOperableOverflowDisclosure whether an operable {@code +n} or full-value disclosure control exists
     * @param disclosureKeyboardAccessible whether the overflow control is keyboard-, pointer-, and touch-focusable
     */
    public record ChipRowState(
            int truncatedCount, boolean hasOperableOverflowDisclosure, boolean disclosureKeyboardAccessible) {
    }

    /**
     * Interrupted micro-interaction / pointer cancellation snapshot.
     *
     * @param upEventAbortedCleanly whether moving pointer off-target before mouseup/pointerup aborted activation (WCAG 2.5.2)
     * @param finalAriaStateMatchesExpected whether final ARIA state matches the last user intent
     * @param focusPreserved whether keyboard focus landed cleanly without loss
     * @param stuckIntermediateClasses any stale transition CSS classes left on the element
     */
    public record InterruptedMotionState(
            boolean upEventAbortedCleanly,
            boolean finalAriaStateMatchesExpected,
            boolean focusPreserved,
            List<String> stuckIntermediateClasses) {
        /** Seals class list immutably. */
        public InterruptedMotionState {
            stuckIntermediateClasses = stuckIntermediateClasses == null
                    ? List.of() : List.copyOf(stuckIntermediateClasses);
        }
    }

    /**
     * Focus ring and badge accessibility state.
     *
     * @param focusVisible whether a focus indicator is rendered
     * @param contrastRatio focus indicator contrast ratio against adjacent surface
     * @param obscuredByStickyOverlay whether any sticky header/banner/footer obscures the focused control
     * @param badgeHasNonColorCue whether status badges carry accessible text, icon, or ARIA state beyond background color
     */
    public record FocusAndBadgeState(
            boolean focusVisible,
            double contrastRatio,
            boolean obscuredByStickyOverlay,
            boolean badgeHasNonColorCue) {
    }

    private UiMicroInteractionAssertions() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Assertion 1: Zero horizontal reflow / clipping at 320 px narrow width (200% zoom / 125% font scale).
     *
     * @param documentScrollWidthPx {@code document.documentElement.scrollWidth}
     * @param viewportWidthPx {@code window.innerWidth} (typically {@code 320})
     * @param clippedEssentialCopyCount number of essential copy containers clipping text horizontally
     * @return assertion verdict
     */
    public static UiAssertionResult assertZeroHorizontalReflowAt320Px(
            int documentScrollWidthPx, int viewportWidthPx, int clippedEssentialCopyCount) {
        List<String> violations = new ArrayList<>();
        if (viewportWidthPx <= 0 || documentScrollWidthPx > viewportWidthPx) {
            violations.add("Horizontal reflow overflow: scrollWidth=" + documentScrollWidthPx
                    + "px > viewportWidth=" + viewportWidthPx + "px");
        }
        if (clippedEssentialCopyCount > 0) {
            violations.add("Essential copy clipped horizontally in " + clippedEssentialCopyCount + " container(s)");
        }
        return new UiAssertionResult(violations.isEmpty(), violations);
    }

    /**
     * Assertion 2: Chip/tag wrap with zero un-disclosed ellipsis truncation and operable {@code +n} disclosure.
     *
     * @param state measured chip row layout state
     * @return assertion verdict
     */
    public static UiAssertionResult assertChipWrapNoEllipsisTruncation(@Nullable ChipRowState state) {
        if (state == null) {
            return new UiAssertionResult(false, List.of("ChipRowState missing"));
        }
        List<String> violations = new ArrayList<>();
        if (state.truncatedCount() > 0 && !state.hasOperableOverflowDisclosure()) {
            violations.add("Truncated " + state.truncatedCount() + " chip(s) without an operable +n disclosure control");
        }
        if (state.hasOperableOverflowDisclosure() && !state.disclosureKeyboardAccessible()) {
            violations.add("Chip +n disclosure control is not keyboard/pointer/touch accessible");
        }
        return new UiAssertionResult(violations.isEmpty(), violations);
    }

    /**
     * Assertion 3: WCAG 2.5.2 cancelable pointer motion and interrupted micro-interaction final-state integrity.
     *
     * @param state measured pointer-cancellation and mid-animation interruption state
     * @return assertion verdict
     */
    public static UiAssertionResult assertCancelablePointerMotion(@Nullable InterruptedMotionState state) {
        if (state == null) {
            return new UiAssertionResult(false, List.of("InterruptedMotionState missing"));
        }
        List<String> violations = new ArrayList<>();
        if (!state.upEventAbortedCleanly()) {
            violations.add("WCAG 2.5.2 violation: pointer action fired on down-event or failed to abort on off-target up-event");
        }
        if (!state.finalAriaStateMatchesExpected()) {
            violations.add("Interrupted micro-interaction left mismatched final ARIA state");
        }
        if (!state.focusPreserved()) {
            violations.add("Interrupted micro-interaction lost keyboard focus");
        }
        if (!state.stuckIntermediateClasses().isEmpty()) {
            violations.add("Stuck intermediate animation classes: " + state.stuckIntermediateClasses());
        }
        return new UiAssertionResult(violations.isEmpty(), violations);
    }

    /**
     * Assertion 4: {@code prefers-reduced-motion: reduce} quiescence ({@code <= 1} frame delta).
     *
     * @param reducedMotionMediaMatched whether {@code prefers-reduced-motion: reduce} is active
     * @param changedFramesCount number of visually changing frames observed after state transition
     * @return assertion verdict
     */
    public static UiAssertionResult assertPrefersReducedMotionQuiescence(
            boolean reducedMotionMediaMatched, int changedFramesCount) {
        List<String> violations = new ArrayList<>();
        if (!reducedMotionMediaMatched) {
            violations.add("prefers-reduced-motion: reduce media feature not active during quiescence check");
        }
        if (changedFramesCount < 0 || changedFramesCount > 1) {
            violations.add("Reduced-motion quiescence violated: " + changedFramesCount + " changing frames (max 1)");
        }
        return new UiAssertionResult(violations.isEmpty(), violations);
    }

    /**
     * Assertion 5: WCAG 2.4.11/2.4.13 focus ring contrast, unobscured visibility, and color-independent badges.
     *
     * @param state measured focus ring and badge semantics
     * @return assertion verdict
     */
    public static UiAssertionResult assertFocusRingContrastAndUnobscured(@Nullable FocusAndBadgeState state) {
        if (state == null) {
            return new UiAssertionResult(false, List.of("FocusAndBadgeState missing"));
        }
        List<String> violations = new ArrayList<>();
        if (!state.focusVisible()) {
            violations.add("WCAG 2.4.7/2.4.13 violation: focus indicator not visible");
        }
        if (!Double.isFinite(state.contrastRatio()) || state.contrastRatio() < MIN_FOCUS_CONTRAST_RATIO) {
            violations.add("Focus ring contrast " + state.contrastRatio() + ":1 < " + MIN_FOCUS_CONTRAST_RATIO + ":1");
        }
        if (state.obscuredByStickyOverlay()) {
            violations.add("WCAG 2.4.11 violation: focused element obscured by sticky overlay");
        }
        if (!state.badgeHasNonColorCue()) {
            violations.add("Badge/status pill conveys state by color alone without text, icon, or ARIA state");
        }
        return new UiAssertionResult(violations.isEmpty(), violations);
    }
}
