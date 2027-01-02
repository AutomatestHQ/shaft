package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 oracle verifying the 7+1 border-free surface hierarchy,
 * 3:1 WCAG 1.4.11 input contrast, dirty-form value retention on network errors,
 * semantic input type + autocomplete pairing, zero-match clear CTA, and
 * scrollbar-gutter modal jump prevention.
 */
public final class BorderBudgetAndFormUxReadinessOracle {

    private BorderBudgetAndFormUxReadinessOracle() {
    }

    /**
     * Form input probe evaluated for boundary contrast, fault retention, and semantic attributes.
     *
     * @param id stable identifier appended to input-scoped finding codes
     * @param semanticPurpose expected semantic purpose (e.g. {@code email}, {@code current-password}), may be {@code null}
     * @param htmlType declared HTML {@code type} attribute, may be {@code null}
     * @param autocomplete declared HTML {@code autocomplete} attribute, may be {@code null}
     * @param restingBorderContrastOuter contrast ratio between outer edge and surrounding surface
     * @param restingBorderContrastInner contrast ratio between inner edge and input fill
     * @param retainedDirtyValueAfterNetworkFault {@code true} when dirty input values survive a network failure
     */
    public record InputProbe(
            String id,
            @Nullable String semanticPurpose,
            @Nullable String htmlType,
            @Nullable String autocomplete,
            double restingBorderContrastOuter,
            double restingBorderContrastInner,
            boolean retainedDirtyValueAfterNetworkFault) {
    }

    /**
     * Snapshot of panel layout, border budget, table density, mobile viewport, and input probes.
     *
     * @param intraGroupGapPx spacing inside a related control group in pixels
     * @param interGroupGapPx spacing between separate groups in pixels
     * @param nestedBorderedCardDepth maximum nested bordered card depth
     * @param surfaceLuminanceDelta luminance step between adjacent surfaces
     * @param forcedColorsTransparentOutline {@code true} when forced-colors mode preserves transparent outline affordances
     * @param maxDividersPerLevel maximum horizontal dividers rendered per hierarchy level
     * @param maxResidualDividerAlpha maximum alpha among residual dividers
     * @param minResidualDividerAlpha minimum alpha among residual dividers
     * @param residualDividerCount count of residual dividers
     * @param leadingSlotPx width of any leading icon or avatar slot in pixels
     * @param logicalInsetInlineStartPx logical {@code inset-inline-start} offset applied to dividers in pixels
     * @param usesPhysicalMarginLeft {@code true} when physical {@code margin-left} is used instead of logical properties
     * @param tableVerticalBorderCount number of vertical column border lines in tables
     * @param tableVisibleColumns number of visible columns in tables
     * @param nonStateDecorativeBorders count of decorative borders not encoding interactive state
     * @param zeroMatchHasClearFilterCta {@code true} when zero-match empty states expose a clear-filter CTA
     * @param mobile640HorizontalOverflowPx horizontal overflow in pixels at a 640 px viewport
     * @param mobileMinHitTargetPx smallest touch target dimension on mobile in pixels
     * @param modalOpenLayoutJumpPx layout shift observed when opening a modal in pixels
     * @param inputs optional list of form input probes, may be {@code null}
     */
    public record PanelSnapshot(
            double intraGroupGapPx,
            double interGroupGapPx,
            int nestedBorderedCardDepth,
            double surfaceLuminanceDelta,
            boolean forcedColorsTransparentOutline,
            int maxDividersPerLevel,
            double maxResidualDividerAlpha,
            double minResidualDividerAlpha,
            int residualDividerCount,
            double leadingSlotPx,
            double logicalInsetInlineStartPx,
            boolean usesPhysicalMarginLeft,
            int tableVerticalBorderCount,
            int tableVisibleColumns,
            int nonStateDecorativeBorders,
            boolean zeroMatchHasClearFilterCta,
            int mobile640HorizontalOverflowPx,
            int mobileMinHitTargetPx,
            double modalOpenLayoutJumpPx,
            @Nullable List<InputProbe> inputs) {

        /** Defensively copies {@code inputs} when non-null to prevent external mutation. */
        public PanelSnapshot {
            inputs = inputs == null ? null : List.copyOf(inputs);
        }
    }

    /**
     * Immutable audit verdict produced by {@link #evaluate(PanelSnapshot)}.
     *
     * @param ready {@code true} when no findings were recorded
     * @param proximityRatio rounded inter-group to intra-group gap ratio
     * @param findings unmodifiable list of finding codes
     */
    public record AuditVerdict(
            boolean ready,
            double proximityRatio,
            List<String> findings) {

        /**
         * Creates a verdict with an unmodifiable defensive copy of {@code findings}.
         *
         * @param ready {@code true} when no findings were recorded
         * @param proximityRatio rounded inter-group to intra-group gap ratio
         * @param findings non-null list of finding codes
         */
        public AuditVerdict {
            findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        }
    }

    /**
     * Evaluates a panel snapshot against the 7+1 border budget and form UX readiness checks.
     *
     * <p>All floating-point threshold checks fail closed on {@code NaN} and non-finite values.
     *
     * @param snap non-null panel snapshot to evaluate
     * @return immutable {@link AuditVerdict} containing readiness status, proximity ratio, and findings
     */
    public static AuditVerdict evaluate(PanelSnapshot snap) {
        Objects.requireNonNull(snap, "snap");
        List<String> findings = new ArrayList<>();
        double ratio = Double.isFinite(snap.interGroupGapPx()) && Double.isFinite(snap.intraGroupGapPx())
                ? snap.interGroupGapPx() / Math.max(1.0, snap.intraGroupGapPx())
                : Double.NaN;
        evaluateSurfaceHierarchy(snap, ratio, findings);
        evaluateDividersAndTables(snap, findings);
        evaluateStatesAndViewport(snap, findings);
        evaluateInputProbes(snap.inputs(), findings);
        double roundedRatio = Double.isFinite(ratio) ? Math.round(ratio * 1000.0) / 1000.0 : 0.0;
        return new AuditVerdict(findings.isEmpty(), roundedRatio, findings);
    }

    private static void evaluateSurfaceHierarchy(PanelSnapshot snap, double ratio, List<String> findings) {
        if (belowMin(ratio, 2.5)) {
            findings.add("UXE_R1_PROXIMITY_RATIO_BELOW_2_5X");
        }
        if (snap.nestedBorderedCardDepth() >= 2) {
            findings.add("UXE_R2_NESTED_CARD_IN_CARD_BORDERS");
        }
        if (belowMin(snap.surfaceLuminanceDelta(), 0.012)) {
            findings.add("UXE_R2_INSUFFICIENT_SURFACE_LUMINANCE_STEP");
        }
        if (!snap.forcedColorsTransparentOutline()) {
            findings.add("UXE_R2_FORCED_COLORS_OUTLINE_MISSING");
        }
    }

    private static void evaluateDividersAndTables(PanelSnapshot snap, List<String> findings) {
        if (snap.maxDividersPerLevel() > 1) {
            findings.add("UXE_R3_MULTIPLE_DIVIDERS_PER_LEVEL");
        }
        if (hasInvalidResidualDividerAlpha(snap)) {
            findings.add("UXE_R4_DIVIDER_ALPHA_OUTSIDE_6_TO_8_PCT");
        }
        if (hasInvalidLogicalTextInset(snap)) {
            findings.add("UXE_R5_DIVIDER_NOT_LOGICAL_TEXT_INSET");
        }
        if (snap.tableVerticalBorderCount() > 0 || snap.tableVisibleColumns() > 7) {
            findings.add("UXE_R6_TABLE_VERTICAL_LINES_OR_COLUMN_OVERLOAD");
        }
        if (snap.nonStateDecorativeBorders() > 0) {
            findings.add("UXE_R7_NON_STATE_DECORATIVE_BORDERS");
        }
    }

    private static void evaluateStatesAndViewport(PanelSnapshot snap, List<String> findings) {
        if (!snap.zeroMatchHasClearFilterCta()) {
            findings.add("UXE_EMPTY_STATE_CLEAR_FILTER_CTA_MISSING");
        }
        if (snap.mobile640HorizontalOverflowPx() > 0 || snap.mobileMinHitTargetPx() < 44) {
            findings.add("UXE_MOBILE_640_OVERFLOW_OR_TOUCH_TARGET_BELOW_44PX");
        }
        if (!Double.isFinite(snap.modalOpenLayoutJumpPx()) || snap.modalOpenLayoutJumpPx() > 1.0) {
            findings.add("UXE_MODAL_SCROLLBAR_GUTTER_JUMP_DETECTED");
        }
    }

    private static void evaluateInputProbes(@Nullable List<InputProbe> inputs, List<String> findings) {
        if (inputs == null) {
            return;
        }
        for (InputProbe inp : inputs) {
            if (belowMin(inp.restingBorderContrastOuter(), 3.0)
                    || belowMin(inp.restingBorderContrastInner(), 3.0)) {
                findings.add("UXE_R8_INPUT_BOUNDARY_CONTRAST_BELOW_3_TO_1:" + inp.id());
            }
            if (!inp.retainedDirtyValueAfterNetworkFault()) {
                findings.add("UXE_FORM_WIPED_ON_NETWORK_FAILURE:" + inp.id());
            }
            if (!hasMatchingTypeAndAutocomplete(inp.semanticPurpose(), inp.htmlType(), inp.autocomplete())) {
                findings.add("UXE_INPUT_SEMANTIC_TYPE_OR_AUTOCOMPLETE_MISMATCH:" + inp.id());
            }
        }
    }

    private static boolean hasInvalidResidualDividerAlpha(PanelSnapshot snap) {
        if (snap.residualDividerCount() <= 0) {
            return false;
        }
        return !Double.isFinite(snap.minResidualDividerAlpha())
                || !Double.isFinite(snap.maxResidualDividerAlpha())
                || snap.minResidualDividerAlpha() < 0.06
                || snap.maxResidualDividerAlpha() > 0.08;
    }

    private static boolean hasInvalidLogicalTextInset(PanelSnapshot snap) {
        if (!Double.isFinite(snap.leadingSlotPx()) || !Double.isFinite(snap.logicalInsetInlineStartPx())) {
            return true;
        }
        return snap.leadingSlotPx() > 0.0
                && (snap.logicalInsetInlineStartPx() < snap.leadingSlotPx() || snap.usesPhysicalMarginLeft());
    }

    private static boolean belowMin(double value, double min) {
        return !Double.isFinite(value) || value < min;
    }

    /**
     * Checks whether an input's HTML {@code type} and {@code autocomplete} attributes match its semantic purpose.
     *
     * @param purpose semantic purpose identifier, may be {@code null}
     * @param htmlType declared HTML {@code type} attribute, may be {@code null}
     * @param autocomplete declared HTML {@code autocomplete} attribute, may be {@code null}
     * @return {@code true} when type and autocomplete satisfy the semantic contract
     */
    public static boolean hasMatchingTypeAndAutocomplete(
            @Nullable String purpose, @Nullable String htmlType, @Nullable String autocomplete) {
        String p = purpose == null ? "" : purpose.trim().toLowerCase(Locale.ROOT);
        String t = htmlType == null ? "" : htmlType.trim().toLowerCase(Locale.ROOT);
        String a = autocomplete == null ? "" : autocomplete.trim().toLowerCase(Locale.ROOT);
        return switch (p) {
            case "email" -> "email".equals(t) && "email".equals(a);
            case "current-password" -> "password".equals(t) && "current-password".equals(a);
            case "new-password" -> "password".equals(t) && "new-password".equals(a);
            case "tel" -> "tel".equals(t) && "tel".equals(a);
            default -> !t.isEmpty() && !a.isEmpty() && !"off".equals(a);
        };
    }
}
