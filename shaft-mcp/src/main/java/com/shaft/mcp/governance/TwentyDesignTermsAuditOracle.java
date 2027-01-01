package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic SHAFT MCP and OculiX audit oracle for the 20 Design Terms ({@code DT01..DT20}).
 * Pure JDK 17 stdlib (+0 Maven dependencies); evaluates live web/mobile UI snapshots in a single pass.
 */
public final class TwentyDesignTermsAuditOracle {

    /** Maximum total stagger cascade duration in milliseconds. */
    public static final double MAX_STAGGER_MS = 180.0;
    /** Maximum permitted cumulative layout shift score. */
    public static final double MAX_CLS = 0.0;
    /** Minimum touch target size on web in CSS pixels. */
    public static final double MIN_WEB_TOUCH_PX = 40.0;
    /** Minimum touch target size on iOS in points. */
    public static final double MIN_IOS_TOUCH_PT = 44.0;
    /** Minimum touch target size on Android in dp. */
    public static final double MIN_ANDROID_TOUCH_DP = 48.0;
    /** Minimum inter-target spacing in pixels/dp/pt. */
    public static final double MIN_TOUCH_GAP_PX = 8.0;
    /** Maximum permitted velocity discontinuity on spring retargeting (C1 continuity). */
    public static final double MAX_VELOCITY_DELTA = 1.0e-3;
    /** Maximum top-level L0 progressive-disclosure groups. */
    public static final int MAX_L0_GROUPS = 5;
    /** Maximum primary CTAs at L0. */
    public static final int MAX_PRIMARY_CTAS = 1;

    private static final Pattern COMMA = Pattern.compile(",");
    private static final Pattern WHITESPACE = Pattern.compile("\\s");

    private TwentyDesignTermsAuditOracle() {
    }

    /** Target UI platform governing touch target, safe area, and line measure thresholds. */
    public enum Platform {
        /** Web desktop/responsive surface. */
        WEB,
        /** Apple iOS surface. */
        IOS,
        /** Android surface. */
        ANDROID
    }

    /** Canonical identifier for each of the 20 Design Terms ({@code DT01..DT20}). */
    public enum TermId {
        /** DT01: Optical glyph kerning enabled. */
        DT01_KERNING,
        /** DT02: Optical cap-height / icon centering trim. */
        DT02_OPTICAL_CENTRE,
        /** DT03: Tabular lining numbers with zero advance jitter. */
        DT03_TABULAR_NUMBERS,
        /** DT04: Zero-CLS layout shift and fallback font metrics. */
        DT04_LAYOUT_SHIFT,
        /** DT05: Size-adaptive tracking with Arabic 0em cursive lock. */
        DT05_TRACKING,
        /** DT06: Optimistic mutation lease safety (idempotency + rollback, no auth/destructive gates). */
        DT06_OPTIMISTIC_UPDATE,
        /** DT07: Legible x-height ratio. */
        DT07_X_HEIGHT,
        /** DT08: Platform-compliant touch target size and spacing. */
        DT08_TOUCH_TARGET,
        /** DT09: Line-height leading with Arabic headroom. */
        DT09_LEADING,
        /** DT10: Trigger-anchored transform-origin animation. */
        DT10_ORIGIN_AWARE_ANIMATION,
        /** DT11: OKLCH color containment inside linear sRGB gamut. */
        DT11_OKLCH,
        /** DT12: Balanced/pretty wrap with non-breaking tail binding. */
        DT12_WIDOW,
        /** DT13: Cutout / gesture-bar safe-area insets. */
        DT13_SAFE_AREA,
        /** DT14: Total stagger cascade capped at &lt;= 180ms. */
        DT14_STAGGER,
        /** DT15: Surface-appropriate line measure in characters. */
        DT15_LINE_LENGTH,
        /** DT16: Authentic interactive affordances without false-button static pills. */
        DT16_AFFORDANCE,
        /** DT17: WAI-ARIA 1.2 combobox with IME composition commit guard. */
        DT17_COMBOBOX,
        /** DT18: C1 velocity-continuous interruptible animation. */
        DT18_INTERRUPTIBLE_ANIMATION,
        /** DT19: Progressive disclosure L0 group and primary CTA budget. */
        DT19_PROGRESSIVE_DISCLOSURE,
        /** DT20: Unique view-transition-name and compositor-only FLIP properties. */
        DT20_SHARED_ELEMENT_TRANSITION
    }

    /**
     * Audit outcome for a single Design Term.
     *
     * @param term evaluated Design Term identifier
     * @param passed {@code true} when the term passed
     * @param detail deterministic diagnostic message
     */
    public record TermResult(TermId term, boolean passed, String detail) {

        /** Validates non-null {@code term} and {@code detail}. */
        public TermResult {
            Objects.requireNonNull(term, "term");
            Objects.requireNonNull(detail, "detail");
        }
    }

    /**
     * Immutable single-pass audit summary across all 20 Design Terms.
     *
     * @param passed {@code true} when all 20 terms pass
     * @param results ordered immutable list of 20 {@link TermResult} entries
     * @param computedSizeAdjustPct fallback {@code size-adjust} percentage
     * @param computedAscentOverridePct fallback {@code ascent-override} percentage
     * @param cappedStaggerStepMs capped per-item stagger step in milliseconds
     */
    public record AuditReport(
            boolean passed,
            List<TermResult> results,
            double computedSizeAdjustPct,
            double computedAscentOverridePct,
            double cappedStaggerStepMs) {

        /** Defensively copies {@code results} into an unmodifiable list. */
        public AuditReport {
            results = List.copyOf(Objects.requireNonNull(results, "results"));
        }

        /**
         * Returns the count of passing Design Terms in {@link #results()}.
         *
         * @return number of passing terms in {@code [0, 20]}
         */
        public int passCount() {
            int count = 0;
            for (TermResult r : results) {
                if (r.passed()) {
                    count++;
                }
            }
            return count;
        }
    }

    /**
     * WAI-ARIA 1.2 combobox and IME composition state for {@code DT17}.
     *
     * @param hasRoleCombobox whether {@code role="combobox"} is present
     * @param ariaExpandedDefined whether {@code aria-expanded} is explicitly maintained
     * @param ariaActiveDescendantValid whether {@code aria-activedescendant} points to a valid option
     * @param isComposing whether an IME composition session is active
     * @param commitTriggeredDuringComposition whether Enter committed prematurely while composing
     * @param keyboardNavSupported whether Arrow/Home/End/Escape navigation is wired
     */
    public record ComboboxState(
            boolean hasRoleCombobox,
            boolean ariaExpandedDefined,
            boolean ariaActiveDescendantValid,
            boolean isComposing,
            boolean commitTriggeredDuringComposition,
            boolean keyboardNavSupported) {
    }

    /**
     * Shared-element FLIP / View-Transition participant for {@code DT20}.
     *
     * @param viewTransitionName active {@code view-transition-name} token
     * @param cssPropertyAnimated CSS property animated during the transition
     */
    public record FlipElement(@Nullable String viewTransitionName, @Nullable String cssPropertyAnimated) {
    }

    /**
     * Complete UI snapshot evaluated in a single deterministic pass across {@code DT01..DT20}.
     *
     * @param platform target platform
     * @param kerningNormal whether {@code font-kerning: normal} is active
     * @param opticalTrimPx optical trim offset in pixels
     * @param tabularNumsEnabled whether {@code tabular-nums} is enabled
     * @param numericAdvanceJitterPx measured horizontal jitter on numeric updates in pixels
     * @param primaryCapHeightRatio primary font cap-height ratio
     * @param fallbackCapHeightRatio fallback font cap-height ratio
     * @param primaryAscentRatio primary font ascent ratio
     * @param clsScore observed CLS score
     * @param fontSizePx rendered font size in CSS pixels
     * @param trackingEm letter-spacing tracking in {@code em}
     * @param arabicScriptPresent whether Arabic cursive runs are present
     * @param optimisticMutation whether the action applies an optimistic UI update
     * @param destructiveOrAuthGate whether the action is destructive or an auth/lease gate
     * @param hasIdempotencyKey whether an idempotency key accompanies the mutation
     * @param hasRollbackSnapshot whether a deterministic rollback snapshot is captured
     * @param xHeightUnits font x-height in font design units
     * @param unitsPerEm font units-per-em denominator
     * @param touchTargetSize minimum interactive hit-target size in platform units
     * @param touchTargetGapPx gap between adjacent targets in platform units
     * @param lineHeightMultiplier unitless line-height multiplier
     * @param lineMeasureCh line length in {@code ch} units
     * @param isVideoBanner whether the surface is a sub-30s video micro-banner
     * @param originAnchoredToTrigger whether {@code transform-origin} projects to the trigger anchor
     * @param oklchL OKLCH lightness in {@code [0, 1]}
     * @param oklchC OKLCH chroma (&gt;= 0)
     * @param oklchH OKLCH hue in degrees
     * @param textWrapBalancedOrPretty whether balanced/pretty wrapping is applied
     * @param nonBreakingTailBound whether widow tail words are bound with non-breaking spaces
     * @param safeTopPx top safe-area inset in pixels
     * @param safeBottomPx bottom safe-area inset in pixels
     * @param staggerItemCount count of staggered sibling items
     * @param staggerStepMs requested per-item stagger step in milliseconds
     * @param falseButtonStaticPill whether non-interactive pills mimic buttons
     * @param interactiveSignifierPresent whether interactive controls expose clear affordance signifiers
     * @param combobox WAI-ARIA 1.2 combobox telemetry
     * @param incomingVelocity spring incoming velocity before retargeting
     * @param outgoingVelocity spring outgoing velocity after retargeting
     * @param l0GroupCount top-level visible L0 control groups
     * @param primaryCtaCount primary CTA count at L0
     * @param flipElements active shared-element FLIP descriptors (null treated as empty)
     */
    public record UiSnapshot(
            Platform platform,
            boolean kerningNormal,
            double opticalTrimPx,
            boolean tabularNumsEnabled,
            double numericAdvanceJitterPx,
            double primaryCapHeightRatio,
            double fallbackCapHeightRatio,
            double primaryAscentRatio,
            double clsScore,
            double fontSizePx,
            double trackingEm,
            boolean arabicScriptPresent,
            boolean optimisticMutation,
            boolean destructiveOrAuthGate,
            boolean hasIdempotencyKey,
            boolean hasRollbackSnapshot,
            double xHeightUnits,
            double unitsPerEm,
            double touchTargetSize,
            double touchTargetGapPx,
            double lineHeightMultiplier,
            double lineMeasureCh,
            boolean isVideoBanner,
            boolean originAnchoredToTrigger,
            double oklchL,
            double oklchC,
            double oklchH,
            boolean textWrapBalancedOrPretty,
            boolean nonBreakingTailBound,
            double safeTopPx,
            double safeBottomPx,
            int staggerItemCount,
            double staggerStepMs,
            boolean falseButtonStaticPill,
            boolean interactiveSignifierPresent,
            ComboboxState combobox,
            double incomingVelocity,
            double outgoingVelocity,
            int l0GroupCount,
            int primaryCtaCount,
            @Nullable List<FlipElement> flipElements) {

        /** Validates required non-null fields and defensively copies {@code flipElements}. */
        public UiSnapshot {
            Objects.requireNonNull(platform, "platform");
            Objects.requireNonNull(combobox, "combobox");
            flipElements = flipElements == null ? List.of() : List.copyOf(flipElements);
        }
    }

    /**
     * Computes the fallback {@code @font-face} {@code size-adjust} ratio from cap-height metrics.
     *
     * @param primaryCapRatio primary font cap-height ratio (finite, positive)
     * @param fallbackCapRatio fallback font cap-height ratio (finite, positive)
     * @return ratio {@code primaryCapRatio / fallbackCapRatio}
     */
    public static double computeSizeAdjustRatio(double primaryCapRatio, double fallbackCapRatio) {
        if (!Double.isFinite(primaryCapRatio) || !Double.isFinite(fallbackCapRatio)
                || primaryCapRatio <= 0.0 || fallbackCapRatio <= 0.0) {
            throw new IllegalArgumentException("Cap height ratios must be positive");
        }
        double ratio = primaryCapRatio / fallbackCapRatio;
        if (!Double.isFinite(ratio) || ratio <= 0.0) {
            throw new IllegalArgumentException("Cap height ratio out of finite positive range");
        }
        return ratio;
    }

    /**
     * Computes the fallback {@code @font-face} {@code ascent-override} percentage.
     *
     * @param primaryAscentRatio primary font ascent ratio (finite, positive)
     * @param sizeAdjustRatio computed {@code size-adjust} ratio (finite, positive)
     * @return percentage {@code (primaryAscentRatio / sizeAdjustRatio) * 100.0}
     */
    public static double computeAscentOverridePct(double primaryAscentRatio, double sizeAdjustRatio) {
        if (!Double.isFinite(primaryAscentRatio) || !Double.isFinite(sizeAdjustRatio)
                || primaryAscentRatio <= 0.0 || sizeAdjustRatio <= 0.0) {
            throw new IllegalArgumentException("Ascent and sizeAdjust ratios must be positive");
        }
        double pct = (primaryAscentRatio / sizeAdjustRatio) * 100.0;
        if (!Double.isFinite(pct) || pct <= 0.0) {
            throw new IllegalArgumentException("Ascent override percentage out of finite positive range");
        }
        return pct;
    }

    /**
     * Computes the normalized {@code x-height / unitsPerEm} ratio.
     *
     * @param xHeightUnits font x-height in design units (finite, positive)
     * @param unitsPerEm font UPM denominator (finite, positive)
     * @return x-height ratio
     */
    public static double computeXHeightRatio(double xHeightUnits, double unitsPerEm) {
        if (!Double.isFinite(unitsPerEm) || !Double.isFinite(xHeightUnits)
                || unitsPerEm <= 0.0 || xHeightUnits <= 0.0) {
            throw new IllegalArgumentException("Font metrics must be positive");
        }
        double ratio = xHeightUnits / unitsPerEm;
        if (!Double.isFinite(ratio) || ratio <= 0.0) {
            throw new IllegalArgumentException("x-height ratio out of finite positive range");
        }
        return ratio;
    }

    /**
     * Caps per-item stagger step so total cascade duration stays within {@link #MAX_STAGGER_MS}.
     *
     * @param itemCount total staggered sibling count
     * @param requestedStepMs requested per-item step in milliseconds
     * @return capped step in milliseconds ({@code 0.0} when {@code itemCount <= 1})
     */
    public static double computeCappedStaggerStepMs(int itemCount, double requestedStepMs) {
        if (itemCount <= 1 || !Double.isFinite(requestedStepMs)) {
            return 0.0;
        }
        double safeRequested = Math.max(0.0, requestedStepMs);
        double maxStep = MAX_STAGGER_MS / (itemCount - 1);
        return Math.min(safeRequested, maxStep);
    }

    /**
     * Converts OKLCH ({@code L} in {@code [0,1]}, {@code C >= 0}, {@code H} in degrees) to linear sRGB
     * and returns {@code true} when all channels stay within the {@code [0, 1]} gamut.
     *
     * @param l OKLCH lightness
     * @param c OKLCH chroma
     * @param hDeg OKLCH hue in degrees
     * @return {@code true} when in linear sRGB gamut
     */
    public static boolean isOklchInLinearSrgbGamut(double l, double c, double hDeg) {
        if (!Double.isFinite(l) || !Double.isFinite(c) || !Double.isFinite(hDeg)
                || l < 0.0 || l > 1.0 || c < 0.0) {
            return false;
        }
        double hRad = Math.toRadians(hDeg);
        double a = c * Math.cos(hRad);
        double b = c * Math.sin(hRad);

        double lPrime = l + 0.3963377774 * a + 0.2158037573 * b;
        double mPrime = l - 0.1055613458 * a - 0.0638541728 * b;
        double sPrime = l - 0.0894841775 * a - 1.2914855480 * b;

        double l3 = lPrime * lPrime * lPrime;
        double m3 = mPrime * mPrime * mPrime;
        double s3 = sPrime * sPrime * sPrime;

        double r = +4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3;
        double g = -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3;
        double bl = -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3;

        return inUnitInterval(r) && inUnitInterval(g) && inUnitInterval(bl);
    }

    private static boolean inUnitInterval(double channel) {
        double eps = 1.0e-6;
        return channel >= -eps && channel <= 1.0 + eps;
    }

    /**
     * Evaluates all 20 Design Terms ({@code DT01..DT20}) deterministically in a single pass.
     *
     * @param snapshot live or captured UI snapshot
     * @return immutable {@link AuditReport}
     */
    public static AuditReport audit(UiSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        double sizeAdjustPct = 0.0;
        double ascentOverridePct = 0.0;
        boolean fontMetricsValid = false;
        if (isPositiveFinite(snapshot.primaryCapHeightRatio())
                && isPositiveFinite(snapshot.fallbackCapHeightRatio())
                && isPositiveFinite(snapshot.primaryAscentRatio())) {
            double sizeAdjustRatio = snapshot.primaryCapHeightRatio() / snapshot.fallbackCapHeightRatio();
            double candidateSizePct = sizeAdjustRatio * 100.0;
            double candidateAscentPct = (snapshot.primaryAscentRatio() / sizeAdjustRatio) * 100.0;
            if (isPositiveFinite(candidateSizePct) && isPositiveFinite(candidateAscentPct)) {
                sizeAdjustPct = candidateSizePct;
                ascentOverridePct = candidateAscentPct;
                fontMetricsValid = true;
            }
        }
        double cappedStaggerStep = computeCappedStaggerStepMs(snapshot.staggerItemCount(), snapshot.staggerStepMs());

        List<TermResult> results = new ArrayList<>(20);
        results.add(auditKerning(snapshot));
        results.add(auditOpticalCentre(snapshot));
        results.add(auditTabularNumbers(snapshot));
        results.add(auditLayoutShift(snapshot, fontMetricsValid, sizeAdjustPct, ascentOverridePct));
        results.add(auditTracking(snapshot));
        results.add(auditOptimisticUpdate(snapshot));
        results.add(auditXHeight(snapshot));
        results.add(auditTouchTarget(snapshot));
        results.add(auditLeading(snapshot));
        results.add(auditOriginAwareAnimation(snapshot));
        results.add(auditOklch(snapshot));
        results.add(auditWidow(snapshot));
        results.add(auditSafeArea(snapshot));
        results.add(auditStagger(snapshot, cappedStaggerStep));
        results.add(auditLineLength(snapshot));
        results.add(auditAffordance(snapshot));
        results.add(auditCombobox(snapshot.combobox()));
        results.add(auditInterruptibleAnimation(snapshot));
        results.add(auditProgressiveDisclosure(snapshot));
        results.add(auditFlipElements(Objects.requireNonNull(snapshot.flipElements())));

        boolean allPassed = results.stream().allMatch(TermResult::passed);
        return new AuditReport(allPassed, results, sizeAdjustPct, ascentOverridePct, cappedStaggerStep);
    }

    private static TermResult auditKerning(UiSnapshot s) {
        return new TermResult(TermId.DT01_KERNING, s.kerningNormal(),
                s.kerningNormal() ? "font-kerning: normal" : "kerning disabled");
    }

    private static TermResult auditOpticalCentre(UiSnapshot s) {
        boolean ok = Double.isFinite(s.opticalTrimPx()) && Math.abs(s.opticalTrimPx()) <= 4.0;
        return new TermResult(TermId.DT02_OPTICAL_CENTRE, ok,
                String.format(Locale.ROOT, "opticalTrimPx=%.2f", s.opticalTrimPx()));
    }

    private static TermResult auditTabularNumbers(UiSnapshot s) {
        boolean ok = s.tabularNumsEnabled() && s.numericAdvanceJitterPx() == 0.0;
        return new TermResult(TermId.DT03_TABULAR_NUMBERS, ok,
                String.format(Locale.ROOT, "tabular=%s jitterPx=%.2f",
                        s.tabularNumsEnabled(), s.numericAdvanceJitterPx()));
    }

    private static boolean isPositiveFinite(double value) {
        return Double.isFinite(value) && value > 0.0;
    }

    private static TermResult auditLayoutShift(
            UiSnapshot s,
            boolean fontMetricsValid,
            double sizeAdjustPct,
            double ascentOverridePct) {
        boolean ok = fontMetricsValid && Double.isFinite(s.clsScore()) && s.clsScore() >= 0.0 && s.clsScore() <= MAX_CLS;
        return new TermResult(TermId.DT04_LAYOUT_SHIFT, ok,
                String.format(Locale.ROOT, "cls=%.4f size-adjust=%.2f%% ascent-override=%.2f%%",
                        s.clsScore(), sizeAdjustPct, ascentOverridePct));
    }

    private static TermResult auditTracking(UiSnapshot s) {
        if (!Double.isFinite(s.trackingEm()) || !Double.isFinite(s.fontSizePx()) || s.fontSizePx() <= 0.0) {
            return new TermResult(TermId.DT05_TRACKING, false, "invalid tracking or font size");
        }
        if (s.arabicScriptPresent()) {
            boolean ok = s.trackingEm() == 0.0;
            String detail = ok ? "arabic-0em-locked"
                    : String.format(Locale.ROOT, "arabic trackingEm=%.4f != 0", s.trackingEm());
            return new TermResult(TermId.DT05_TRACKING, ok, detail);
        }
        double maxAbs = s.fontSizePx() >= 32.0 ? 0.04 : 0.05;
        boolean ok = Math.abs(s.trackingEm()) <= maxAbs;
        return new TermResult(TermId.DT05_TRACKING, ok,
                String.format(Locale.ROOT, "trackingEm=%.4f sizePx=%.1f", s.trackingEm(), s.fontSizePx()));
    }

    private static TermResult auditOptimisticUpdate(UiSnapshot s) {
        boolean ok = !s.optimisticMutation()
                || (!s.destructiveOrAuthGate() && s.hasIdempotencyKey() && s.hasRollbackSnapshot());
        return new TermResult(TermId.DT06_OPTIMISTIC_UPDATE, ok,
                ok ? "safe-optimistic-contract" : "unsafe optimistic mutation");
    }

    private static TermResult auditXHeight(UiSnapshot s) {
        if (!isPositiveFinite(s.xHeightUnits()) || !isPositiveFinite(s.unitsPerEm())) {
            return new TermResult(TermId.DT07_X_HEIGHT, false, "invalid x-height font metrics");
        }
        double rx = s.xHeightUnits() / s.unitsPerEm();
        boolean ok = Double.isFinite(rx) && rx >= 0.42 && rx <= 0.62;
        return new TermResult(TermId.DT07_X_HEIGHT, ok, String.format(Locale.ROOT, "rx=%.4f", rx));
    }

    private static TermResult auditTouchTarget(UiSnapshot s) {
        double minTarget = switch (s.platform()) {
            case ANDROID -> MIN_ANDROID_TOUCH_DP;
            case IOS -> MIN_IOS_TOUCH_PT;
            case WEB -> MIN_WEB_TOUCH_PX;
        };
        boolean ok = Double.isFinite(s.touchTargetSize()) && Double.isFinite(s.touchTargetGapPx())
                && s.touchTargetSize() >= minTarget && s.touchTargetGapPx() >= MIN_TOUCH_GAP_PX;
        return new TermResult(TermId.DT08_TOUCH_TARGET, ok,
                String.format(Locale.ROOT, "%s size=%.1f>=%.1f gap=%.1f>=%.1f",
                        s.platform(), s.touchTargetSize(), minTarget, s.touchTargetGapPx(), MIN_TOUCH_GAP_PX));
    }

    private static TermResult auditLeading(UiSnapshot s) {
        double minLeading = s.arabicScriptPresent() ? 1.5 : 1.15;
        boolean ok = Double.isFinite(s.lineHeightMultiplier())
                && s.lineHeightMultiplier() >= minLeading && s.lineHeightMultiplier() <= 2.0;
        return new TermResult(TermId.DT09_LEADING, ok,
                String.format(Locale.ROOT, "leading=%.2f min=%.2f", s.lineHeightMultiplier(), minLeading));
    }

    private static TermResult auditOriginAwareAnimation(UiSnapshot s) {
        return new TermResult(TermId.DT10_ORIGIN_AWARE_ANIMATION, s.originAnchoredToTrigger(),
                s.originAnchoredToTrigger() ? "trigger-anchored transform-origin" : "missing transform-origin");
    }

    private static TermResult auditOklch(UiSnapshot s) {
        boolean ok = isOklchInLinearSrgbGamut(s.oklchL(), s.oklchC(), s.oklchH());
        return new TermResult(TermId.DT11_OKLCH, ok,
                String.format(Locale.ROOT, "oklch(%.3f %.3f %.1f) inGamut=%s",
                        s.oklchL(), s.oklchC(), s.oklchH(), ok));
    }

    private static TermResult auditWidow(UiSnapshot s) {
        boolean ok = s.textWrapBalancedOrPretty() && s.nonBreakingTailBound();
        return new TermResult(TermId.DT12_WIDOW, ok, ok ? "balanced-and-tail-bound" : "widow-risk");
    }

    private static TermResult auditSafeArea(UiSnapshot s) {
        boolean finite = Double.isFinite(s.safeTopPx()) && Double.isFinite(s.safeBottomPx());
        boolean ok = finite && s.safeTopPx() >= 0.0 && s.safeBottomPx() >= 0.0
                && (s.platform() == Platform.WEB || (s.safeTopPx() > 0.0 && s.safeBottomPx() > 0.0));
        return new TermResult(TermId.DT13_SAFE_AREA, ok,
                String.format(Locale.ROOT, "safeTop=%.1f safeBottom=%.1f", s.safeTopPx(), s.safeBottomPx()));
    }

    private static TermResult auditStagger(UiSnapshot s, double cappedStaggerStep) {
        boolean validStep = s.staggerItemCount() >= 0
                && Double.isFinite(s.staggerStepMs())
                && s.staggerStepMs() >= 0.0;
        double totalCascade = s.staggerItemCount() <= 1 ? 0.0 : (s.staggerItemCount() - 1) * s.staggerStepMs();
        boolean ok = validStep && totalCascade <= MAX_STAGGER_MS + 1.0e-6;
        return new TermResult(TermId.DT14_STAGGER, ok,
                String.format(Locale.ROOT, "totalCascadeMs=%.1f cappedStepMs=%.2f", totalCascade, cappedStaggerStep));
    }

    private static TermResult auditLineLength(UiSnapshot s) {
        double measure = s.lineMeasureCh();
        boolean ok;
        if (!Double.isFinite(measure)) {
            ok = false;
        } else if (s.isVideoBanner()) {
            ok = measure > 0.0 && measure <= 38.0;
        } else if (s.platform() == Platform.WEB) {
            ok = measure >= 45.0 && measure <= 75.0;
        } else {
            ok = measure >= 32.0 && measure <= 48.0;
        }
        return new TermResult(TermId.DT15_LINE_LENGTH, ok,
                String.format(Locale.ROOT, "measureCh=%.1f videoBanner=%s", measure, s.isVideoBanner()));
    }

    private static TermResult auditAffordance(UiSnapshot s) {
        boolean ok = !s.falseButtonStaticPill() && s.interactiveSignifierPresent();
        return new TermResult(TermId.DT16_AFFORDANCE, ok,
                ok ? "clear-signifiers" : "false-button-or-missing-signifier");
    }

    private static TermResult auditCombobox(ComboboxState cb) {
        boolean ok = cb.hasRoleCombobox()
                && cb.ariaExpandedDefined()
                && cb.ariaActiveDescendantValid()
                && cb.keyboardNavSupported()
                && !cb.commitTriggeredDuringComposition();
        return new TermResult(TermId.DT17_COMBOBOX, ok,
                ok ? "aria12-combobox-ime-safe" : "combobox-contract-violation");
    }

    private static TermResult auditInterruptibleAnimation(UiSnapshot s) {
        boolean finite = Double.isFinite(s.incomingVelocity()) && Double.isFinite(s.outgoingVelocity());
        double dv = Math.abs(s.incomingVelocity() - s.outgoingVelocity());
        boolean ok = finite && dv <= MAX_VELOCITY_DELTA;
        return new TermResult(TermId.DT18_INTERRUPTIBLE_ANIMATION, ok,
                String.format(Locale.ROOT, "dv=%.5f", dv));
    }

    private static TermResult auditProgressiveDisclosure(UiSnapshot s) {
        boolean ok = s.l0GroupCount() >= 0 && s.l0GroupCount() <= MAX_L0_GROUPS
                && s.primaryCtaCount() >= 0 && s.primaryCtaCount() <= MAX_PRIMARY_CTAS;
        return new TermResult(TermId.DT19_PROGRESSIVE_DISCLOSURE, ok,
                String.format(Locale.ROOT, "l0Groups=%d primaryCtas=%d", s.l0GroupCount(), s.primaryCtaCount()));
    }

    private static TermResult auditFlipElements(List<FlipElement> flipElements) {
        Set<String> seenNames = new HashSet<>();
        boolean invalidOrDuplicateName = false;
        boolean nonComposited = false;
        for (FlipElement fe : flipElements) {
            if (!registerValidTransitionName(fe.viewTransitionName(), seenNames)) {
                invalidOrDuplicateName = true;
            }
            if (!isCompositedFlipProperty(fe.cssPropertyAnimated())) {
                nonComposited = true;
            }
        }
        boolean ok = !invalidOrDuplicateName && !nonComposited;
        return new TermResult(TermId.DT20_SHARED_ELEMENT_TRANSITION, ok,
                ok ? "unique-names-composited-only"
                        : String.format(Locale.ROOT, "dup=%s nonComposited=%s", invalidOrDuplicateName, nonComposited));
    }

    private static boolean registerValidTransitionName(@Nullable String rawName, Set<String> seenNames) {
        if (rawName == null || rawName.isBlank()) {
            return false;
        }
        String name = rawName.strip();
        if ("none".equalsIgnoreCase(name) || WHITESPACE.matcher(name).find()) {
            return false;
        }
        return seenNames.add(name);
    }

    private static boolean isCompositedFlipProperty(@Nullable String rawProp) {
        if (rawProp == null || rawProp.isBlank()) {
            return false;
        }
        String[] parts = COMMA.split(rawProp.toLowerCase(Locale.ROOT), -1);
        for (String part : parts) {
            String token = part.trim();
            if (!"transform".equals(token) && !"opacity".equals(token)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Projects an {@link AuditReport} into an ordered {@link TermId} to pass/fail map.
     *
     * @param report completed audit report
     * @return unmodifiable insertion-ordered status map
     */
    public static Map<TermId, Boolean> toStatusMap(AuditReport report) {
        Objects.requireNonNull(report, "report");
        Map<TermId, Boolean> map = new LinkedHashMap<>();
        for (TermResult r : report.results()) {
            map.put(r.term(), r.passed());
        }
        return Collections.unmodifiableMap(map);
    }

    /**
     * Returns the canonical Caliber v2.1 SHAFT-surface palette tokens (zero Chaos-only partition colors).
     *
     * @return unmodifiable ordered map of semantic token name to uppercase {@code #RRGGBB} hex
     */
    public static Map<String, String> recommendedCaliberPalette() {
        Map<String, String> palette = new LinkedHashMap<>();
        palette.put("kryptonSapphire", "#005596");
        palette.put("deepNavy", "#00335C");
        palette.put("darkLink", "#38BDF8");
        palette.put("stealthObsidian", "#0F172A");
        palette.put("voxelEmerald", "#3C8527");
        palette.put("slate", "#64748B");
        palette.put("calmCanvas", "#FFFFFF");
        palette.put("calmSurface", "#F8FAFC");
        return Collections.unmodifiableMap(palette);
    }
}
