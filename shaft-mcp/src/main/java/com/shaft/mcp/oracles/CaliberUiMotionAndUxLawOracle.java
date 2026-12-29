package com.shaft.mcp.oracles;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JDK 17 Caliber v2.1 UI motion, UX law, responsive viewport, cold-start waterfall,
 * and anti-slop oracle for SHAFT Engine reports and cross-platform UI surfaces.
 *
 * <p>Enforces Fitts's Law, Hick's Law, Doherty Threshold, CLS = 0.000, the 12 shared
 * {@code CaliberKit} components across 8 states, {@code 0ms} high-frequency/reduced-motion
 * gates, and production stripping of {@code dialkit} and {@code impeccable.style} nodes.
 * Zero external Maven dependencies.
 */
public final class CaliberUiMotionAndUxLawOracle {

    /** Canonical Caliber geometry marker. */
    public static final String DESIGN_SYSTEM_GEOMETRY = "caliber-v1";
    /** Minimum spacing between destructive and primary Save/Confirm actions in CSS px. */
    public static final double MIN_DESTRUCTIVE_SEPARATION_PX = 16.0;
    /** Maximum simultaneous primary CTAs per card or dialog (Hick's Law). */
    public static final int MAX_PRIMARY_CTAS_PER_SURFACE = 1;
    /** Maximum synchronous feedback latency in milliseconds (Doherty Threshold). */
    public static final double MAX_DOHERTY_FEEDBACK_MS = 100.0;
    /** Maximum total transition settle time in milliseconds (Doherty Threshold). */
    public static final double MAX_DOHERTY_SETTLE_MS = 400.0;
    /** Required Cumulative Layout Shift ceiling. */
    public static final double MAX_CLS = 0.0;
    /** Maximum cold-start parallel bootstrap latency in milliseconds. */
    public static final double MAX_BOOTSTRAP_RTT_MS = 400.0;
    /** Maximum allowed report CSS payload size in bytes (64 KiB). */
    public static final int MAX_REPORT_CSS_BYTES = 65536;
    /** Minimum supported narrow mobile viewport width in CSS px. */
    public static final int MIN_VIEWPORT_WIDTH_PX = 320;
    /** Standard compact mobile audit viewport width in CSS px. */
    public static final int COMPACT_MOBILE_WIDTH_PX = 375;

    /** Shared cross-platform {@code CaliberKit} component contract (12 components, deterministic order). */
    public static final Set<String> CALIBER_KIT_COMPONENTS = Collections.unmodifiableSet(
            new LinkedHashSet<>(List.of(
                    "CaliberSquircleBadge",
                    "CaliberActionButton",
                    "CaliberCalmPill",
                    "CaliberCardSurface",
                    "CaliberSharedModalSheet",
                    "CaliberSegmentedSwitch",
                    "CaliberStatusIndicator",
                    "CaliberDisclosurePanel",
                    "CaliberToastBanner",
                    "CaliberSearchCommandBar",
                    "CaliberMetricTile",
                    "CaliberEmptyErrorState")));

    /** Required interactive/data states for every {@code CaliberKit} component (8 states, deterministic order). */
    public static final Set<String> REQUIRED_COMPONENT_STATES = Collections.unmodifiableSet(
            new LinkedHashSet<>(List.of(
                    "default",
                    "hover",
                    "focus_visible",
                    "active",
                    "disabled",
                    "loading",
                    "empty",
                    "error")));

    /** Standard element animation and UX law identifiers ({@code [11]..[20]}). */
    public static final List<String> STANDARD_MOTION_LAWS = List.of(
            "ConfirmPulse",
            "SharedElementMorph",
            "OpticalIconSwap",
            "RubberBandBoundary",
            "MaskedDirectionalReveal",
            "StagedFocusScrim",
            "FrequencyZeroGate",
            "FittsHitTargetGuard",
            "HicksProgressiveDisclosure",
            "DohertyFlowBudget");

    private static final List<String> LEGACY_FORBIDDEN_TOKENS = List.of(
            "#f2f7fc", "#ffb547", "#c4162a", "#526378", "#484848");
    private static final Pattern FORBIDDEN_RGB_PATTERN = Pattern.compile(
            "rgba?\\s*\\(\\s*(?:"
                    + "196(?:\\.0+)?\\s*[,\\s]\\s*22(?:\\.0+)?\\s*[,\\s]\\s*42(?:\\.0+)?"
                    + "|82(?:\\.0+)?\\s*[,\\s]\\s*99(?:\\.0+)?\\s*[,\\s]\\s*120(?:\\.0+)?"
                    + "|72(?:\\.0+)?\\s*[,\\s]\\s*72(?:\\.0+)?\\s*[,\\s]\\s*72(?:\\.0+)?"
                    + ")(?=\\s*[,/)])",
            Pattern.CASE_INSENSITIVE);
    private static final List<String> PROD_STRIP_TOKENS = List.of(
            "dialkit", "__caliber_tuner__", "impeccable.style");
    private static final List<String> REQUIRED_REPORT_TOKENS = List.of(
            "@layer caliber-base",
            "tabular-nums",
            "slashed-zero",
            "100svh",
            "env(safe-area-inset-bottom)",
            "text-align: start",
            "font-weight: 400",
            "line-height: 1.15",
            "margin-inline-end: auto",
            "#ffffff",
            "#f8fafc",
            "#0f172a",
            "#162033",
            "#64748b",
            "#005596");

    private static final Set<String> RTL_PHYSICAL_PROPS = Set.of(
            "margin-left", "margin-right", "padding-left", "padding-right",
            "border-left", "border-right", "left", "right");
    private static final Set<String> LAYOUT_THRASH_EXACT = Set.of(
            "width", "height", "top", "right", "bottom", "left",
            "min-width", "max-width", "min-height", "max-height",
            "inline-size", "block-size", "gap", "row-gap", "column-gap",
            "font-size", "line-height", "border-width", "all",
            "margin", "padding", "inset");

    private static final Pattern BARE_100VH = Pattern.compile(
            "(?<![a-z0-9.-])100vh\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern HOVER_MEDIA_FEATURE = Pattern.compile(
            "\\(\\s*(?:any-)?hover\\s*:\\s*hover\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern REDUCED_MOTION_FEATURE = Pattern.compile(
            "\\(\\s*prefers-reduced-motion\\s*:\\s*reduce\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DISALLOWED_MQ_LOGIC = Pattern.compile(
            "\\b(?:not|or)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRINT_MEDIA = Pattern.compile("\\bprint\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern HOVER_PSEUDO = Pattern.compile(":hover\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FOCUS_VISIBLE_PSEUDO = Pattern.compile(":focus-visible\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCALE_CALL = Pattern.compile(
            "scale(?:[xyz]|3d)?\\s*\\(", Pattern.CASE_INSENSITIVE);
    private static final Pattern ZERO_NUMERIC = Pattern.compile(
            "^-?(?:0+(?:\\.0+)?|\\.0+)%?$");
    private static final Pattern CSS_TIME = Pattern.compile(
            "^([0-9]*\\.?[0-9]+)(ms|s)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ZERO_CSS_TIME = Pattern.compile(
            "^(?:0+(?:\\.0+)?|\\.0+)(?:ms|s)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMA_SPLIT = Pattern.compile(",");
    private static final Pattern WS_OR_COMMA = Pattern.compile("[\\s,]+");
    private static final Pattern WS_SPLIT = Pattern.compile("\\s+");
    private static final Pattern IMPORTANT_SUFFIX = Pattern.compile("\\s*!\\s*important\\s*$", Pattern.CASE_INSENSITIVE);

    private CaliberUiMotionAndUxLawOracle() {
    }

    /** Target platform hit-size floors for Fitts's Law checks. */
    public enum Platform {
        /** Web viewport ({@code 40x40 CSS px}). */
        WEB(40.0),
        /** Android touch surface ({@code 48x48 dp}). */
        ANDROID(48.0),
        /** iOS touch surface ({@code 44x44 pt}). */
        IOS(44.0),
        /** Desktop pointer surface ({@code 36x36 px}). */
        DESKTOP(36.0);

        private final double minHitTarget;

        Platform(double minHitTarget) {
            this.minHitTarget = minHitTarget;
        }

        /**
         * Returns the minimum square hit target edge for this platform.
         *
         * @return minimum hit target in platform units
         */
        public double minHitTarget() {
            return minHitTarget;
        }
    }

    /**
     * Rendered interactive control geometry for Fitts's Law and Hick's Law audits.
     *
     * @param id control identifier
     * @param platform target platform defining minimum hit target floor
     * @param width rendered width in platform units
     * @param height rendered height in platform units
     * @param primaryCta whether this control renders as a high-saturation primary CTA
     * @param destructive whether this control performs a destructive action
     * @param minDistanceToPrimaryPx minimum gap from the nearest primary action in px
     */
    public record ControlBox(
            String id,
            @Nullable Platform platform,
            double width,
            double height,
            boolean primaryCta,
            boolean destructive,
            double minDistanceToPrimaryPx) {
    }

    /**
     * Motion timing telemetry for Doherty Threshold, CLS, and frequency-gate audits.
     *
     * @param feedbackMs input-to-first-visual-frame latency in milliseconds
     * @param settleMs total transition settle time in milliseconds
     * @param cls measured Cumulative Layout Shift score
     * @param highFrequency whether the interaction is on a high-frequency path
     * @param reducedMotion whether reduced-motion preference is active
     * @param actualDurationMs actual animation duration applied in milliseconds
     */
    public record MotionTelemetry(
            double feedbackMs,
            double settleMs,
            double cls,
            boolean highFrequency,
            boolean reducedMotion,
            double actualDurationMs) {
    }

    /**
     * Immutable audit outcome carrying machine-readable violation codes.
     *
     * @param passed {@code true} when zero violations occurred
     * @param violations immutable list of violation codes
     */
    public record AuditResult(boolean passed, List<String> violations) {
        /**
         * Creates an immutable audit result copy enforcing {@code passed == violations.isEmpty()}.
         *
         * @param passed whether the audit passed
         * @param violations list of violation codes
         */
        public AuditResult {
            violations = List.copyOf(violations);
            if (passed != violations.isEmpty()) {
                throw new IllegalArgumentException("AuditResult passed flag must match violations.isEmpty()");
            }
        }
    }

    private record BlockFrame(
            boolean isAtRule,
            boolean hoverGuarded,
            boolean reducedMotion,
            boolean printMedia,
            boolean focusVisibleRule) {
    }

    private static final class CssScanState {
        boolean unguardedHover;
        boolean scaleZero;
        boolean layoutThrash;
        boolean bare100Vh;
        boolean rtlPhysical;
        boolean effectiveReducedMotion;
        boolean anyVisibleFocus;
        boolean currentRuleHasVisibleFocus;
        boolean currentRuleFocusDisabled;
    }

    private static final class MutableBlockFrame {
        final BlockFrame frame;
        boolean zeroMotionInside;

        MutableBlockFrame(BlockFrame frame) {
            this.frame = frame;
        }
    }

    /**
     * Computes damped rubber-band overscroll displacement {@code d' = (0.55 * d * R) / (d + 0.55 * R)}
     * without floating-point overflow for extreme finite inputs.
     *
     * @param rawDelta raw overscroll pull distance (signed)
     * @param dimension container dimension {@code R}
     * @return damped displacement with matching sign, or {@code 0.0} for invalid/zero input
     */
    public static double rubberBandDisplacement(double rawDelta, double dimension) {
        if (!Double.isFinite(rawDelta) || !Double.isFinite(dimension) || dimension <= 0.0 || rawDelta == 0.0) {
            return 0.0;
        }
        double absDelta = Math.abs(rawDelta);
        double stiffness = 0.55 * dimension;
        double scale = Math.max(absDelta, stiffness);
        double damped = stiffness * ((absDelta / scale) / (absDelta / scale + stiffness / scale));
        return Math.copySign(damped, rawDelta);
    }

    /**
     * Computes optical concentric outer corner radius {@code R_outer = R_inner + padding}.
     *
     * @param innerRadius inner surface radius
     * @param padding uniform padding between inner and outer surfaces
     * @return outer corner radius
     * @throws IllegalArgumentException if either input is non-finite or negative
     */
    public static double concentricOuterRadius(double innerRadius, double padding) {
        if (!Double.isFinite(innerRadius) || !Double.isFinite(padding) || innerRadius < 0.0 || padding < 0.0) {
            throw new IllegalArgumentException("Radius and padding must be finite and non-negative");
        }
        return innerRadius + padding;
    }

    /**
     * Evaluates Fitts's Law hit targets, destructive adjacency, and Hick's Law single primary CTA.
     *
     * @param controls controls visible simultaneously on one card, dialog, or screen
     * @return audit result with any violations
     */
    public static AuditResult evaluateFittsAndHick(@Nullable List<@Nullable ControlBox> controls) {
        List<String> violations = new ArrayList<>();
        if (controls == null || controls.isEmpty()) {
            return new AuditResult(true, violations);
        }
        int primaryCount = 0;
        for (@Nullable ControlBox box : controls) {
            if (checkSingleControl(box, violations)) {
                primaryCount++;
            }
        }
        if (primaryCount > MAX_PRIMARY_CTAS_PER_SURFACE) {
            violations.add("HICKS_MULTIPLE_PRIMARY_CTAS");
        }
        return new AuditResult(violations.isEmpty(), violations);
    }

    private static boolean checkSingleControl(@Nullable ControlBox box, List<String> violations) {
        if (box == null) {
            violations.add("CONTROL_BOX_NULL");
            return false;
        }
        if (!isHitTargetValid(box, violations)) {
            return false;
        }
        if (box.destructive() && isDestructiveTooClose(box.minDistanceToPrimaryPx())) {
            violations.add("DESTRUCTIVE_ADJACENCY:" + box.id());
        }
        return box.primaryCta();
    }

    private static boolean isDestructiveTooClose(double gap) {
        return Double.isNaN(gap) || gap < MIN_DESTRUCTIVE_SEPARATION_PX;
    }

    private static boolean isHitTargetValid(ControlBox box, List<String> violations) {
        Platform platform = box.platform();
        if (platform == null) {
            violations.add("FITTS_PLATFORM_MISSING:" + box.id());
            return false;
        }
        double floor = platform.minHitTarget();
        if (!Double.isFinite(box.width())
                || !Double.isFinite(box.height())
                || box.width() < floor
                || box.height() < floor) {
            violations.add("FITTS_TARGET_TOO_SMALL:" + box.id());
        }
        return true;
    }

    /**
     * Evaluates Doherty Threshold latency budgets, CLS zero-shift, and {@code 0ms} frequency gate.
     *
     * @param telemetry measured motion and layout-shift telemetry
     * @return audit result with any violations
     */
    public static AuditResult evaluateDohertyAndMotion(@Nullable MotionTelemetry telemetry) {
        List<String> violations = new ArrayList<>();
        if (telemetry == null) {
            violations.add("TELEMETRY_MISSING");
            return new AuditResult(false, violations);
        }
        if (!isWithinBudget(telemetry.feedbackMs(), MAX_DOHERTY_FEEDBACK_MS)) {
            violations.add("DOHERTY_FEEDBACK_EXCEEDED");
        }
        if (!isWithinBudget(telemetry.settleMs(), MAX_DOHERTY_SETTLE_MS)) {
            violations.add("DOHERTY_SETTLE_EXCEEDED");
        }
        if (!isWithinBudget(telemetry.cls(), MAX_CLS)) {
            violations.add("CLS_NON_ZERO");
        }
        checkMotionDuration(telemetry, violations);
        return new AuditResult(violations.isEmpty(), violations);
    }

    private static boolean isWithinBudget(double value, double max) {
        return Double.isFinite(value) && value >= 0.0 && value <= max;
    }

    private static void checkMotionDuration(MotionTelemetry telemetry, List<String> violations) {
        double duration = telemetry.actualDurationMs();
        if (telemetry.highFrequency() || telemetry.reducedMotion()) {
            if (!Double.isFinite(duration) || duration != 0.0) {
                violations.add("FREQUENCY_ZERO_GATE_VIOLATION");
            }
        } else if (!isWithinBudget(duration, MAX_DOHERTY_SETTLE_MS)) {
            violations.add("MOTION_DURATION_INVALID");
        }
    }

    /**
     * Audits a CSS stylesheet or UI bundle payload against Caliber v2.1 anti-slop, motion,
     * viewport, RTL, focus, and production-strip rules in single-pass linear time.
     *
     * @param css raw CSS text
     * @param requireFullTokens whether full Caliber v2.1 report tokens must be present
     * @return audit result with any violations
     */
    public static AuditResult auditCssAndBundle(@Nullable String css, boolean requireFullTokens) {
        List<String> violations = new ArrayList<>();
        if (css == null || css.isBlank()) {
            violations.add("CSS_EMPTY");
            return new AuditResult(false, violations);
        }
        if (css.length() > MAX_REPORT_CSS_BYTES
                || css.getBytes(StandardCharsets.UTF_8).length > MAX_REPORT_CSS_BYTES) {
            violations.add("CSS_BUDGET_EXCEEDED");
            return new AuditResult(false, violations);
        }
        String unquoted = stripCommentsAndBlankStrings(css);
        checkRawBundleLeaks(css, unquoted, violations);
        CssScanState state = scanCssRulesLinear(unquoted);
        emitScanViolations(state, violations);
        if (requireFullTokens) {
            checkRequiredTokens(unquoted, violations);
        }
        return new AuditResult(violations.isEmpty(), violations);
    }

    private static void checkRawBundleLeaks(String rawCss, String unquotedCss, List<String> violations) {
        String lower = rawCss.toLowerCase(Locale.ROOT);
        for (String legacy : LEGACY_FORBIDDEN_TOKENS) {
            if (lower.contains(legacy)) {
                violations.add("LEGACY_SURFACE_TOKEN_FORBIDDEN:" + legacy);
            }
        }
        if (FORBIDDEN_RGB_PATTERN.matcher(unquotedCss).find()) {
            violations.add("LEGACY_SURFACE_TOKEN_FORBIDDEN:rgb");
        }
        for (String strippedToken : PROD_STRIP_TOKENS) {
            if (lower.contains(strippedToken)) {
                violations.add("DIALKIT_OR_TELEMETRY_PROD_STRIP:" + strippedToken);
            }
        }
        if (rawCss.indexOf('\u2014') >= 0) {
            violations.add("EM_DASH_FORBIDDEN");
        }
    }

    private static void emitScanViolations(CssScanState state, List<String> violations) {
        if (state.scaleZero) {
            violations.add("SCALE_ZERO_POP_FORBIDDEN");
        }
        if (state.layoutThrash) {
            violations.add("LAYOUT_THRASH_TRANSITION");
        }
        if (state.bare100Vh) {
            violations.add("BARE_100VH_FORBIDDEN");
        }
        if (!state.effectiveReducedMotion) {
            violations.add("REDUCED_MOTION_MISSING");
        }
        if (!state.anyVisibleFocus) {
            violations.add("FOCUS_VISIBLE_MISSING");
        }
        if (state.rtlPhysical) {
            violations.add("RTL_PHYSICAL_PROPERTY_FORBIDDEN");
        }
        if (state.unguardedHover) {
            violations.add("UNGUARDED_HOVER_FORBIDDEN");
        }
    }

    private static String stripCommentsAndBlankStrings(String css) {
        StringBuilder out = new StringBuilder(css.length());
        char quote = 0;
        int i = 0;
        int len = css.length();
        while (i < len) {
            if (quote != 0) {
                i = consumeQuotedChar(css, i, len, quote, out);
                if (i < 0) {
                    quote = 0;
                    i = -i;
                }
            } else if (isQuoteChar(css.charAt(i))) {
                quote = css.charAt(i);
                out.append(quote);
                i++;
            } else {
                i = consumeNormalOrComment(css, i, len, out);
            }
        }
        return out.toString();
    }

    private static boolean isQuoteChar(char ch) {
        return ch == '\'' || ch == '"';
    }

    private static int consumeQuotedChar(String css, int i, int len, char quote, StringBuilder out) {
        char ch = css.charAt(i);
        if (ch == '\\' && i + 1 < len) {
            out.append("  ");
            return i + 2;
        }
        if (ch == quote || ch == '\n' || ch == '\r' || ch == '\f') {
            out.append(ch);
            return -(i + 1);
        }
        out.append(' ');
        return i + 1;
    }

    private static int consumeNormalOrComment(String css, int i, int len, StringBuilder out) {
        char ch = css.charAt(i);
        if (ch == '/' && i + 1 < len && css.charAt(i + 1) == '*') {
            int end = css.indexOf("*/", i + 2);
            out.append(' ');
            return end < 0 ? len : end + 2;
        }
        out.append(ch);
        return i + 1;
    }

    private static CssScanState scanCssRulesLinear(String unquoted) {
        CssScanState state = new CssScanState();
        Deque<MutableBlockFrame> stack = new ArrayDeque<>();
        int segStart = 0;
        int len = unquoted.length();
        for (int i = 0; i < len; i++) {
            char ch = unquoted.charAt(i);
            if (ch == '{') {
                pushOpenedFrame(unquoted.substring(segStart, i).strip(), stack, state);
                segStart = i + 1;
            } else if (ch == ';' || ch == '}') {
                finishSegment(unquoted.substring(segStart, i), ch == '}', stack, state);
                segStart = i + 1;
            }
        }
        return state;
    }

    private static void pushOpenedFrame(String prelude, Deque<MutableBlockFrame> stack, CssScanState state) {
        BlockFrame parent = stack.isEmpty() ? null : stack.peek().frame;
        BlockFrame next = openFrame(prelude, parent, state);
        stack.push(new MutableBlockFrame(next));
        if (next.focusVisibleRule()) {
            state.currentRuleHasVisibleFocus = false;
            state.currentRuleFocusDisabled = false;
        }
    }

    private static void finishSegment(
            String segment, boolean closesBlock, Deque<MutableBlockFrame> stack, CssScanState state) {
        MutableBlockFrame current = stack.peek();
        if (current != null && !current.frame.isAtRule()) {
            processDeclaration(segment, current, state);
        }
        if (closesBlock && !stack.isEmpty()) {
            closeFrame(stack.pop(), stack, state);
        }
    }

    private static void closeFrame(
            MutableBlockFrame closed, Deque<MutableBlockFrame> stack, CssScanState state) {
        if (closed.frame.focusVisibleRule()
                && state.currentRuleHasVisibleFocus
                && !state.currentRuleFocusDisabled) {
            state.anyVisibleFocus = true;
        }
        if (!closed.zeroMotionInside) {
            return;
        }
        MutableBlockFrame outer = stack.peek();
        if (closed.frame.reducedMotion() && (outer == null || !outer.frame.reducedMotion())) {
            state.effectiveReducedMotion = true;
        } else if (outer != null) {
            outer.zeroMotionInside = true;
        }
    }

    private static BlockFrame openFrame(String prelude, @Nullable BlockFrame parent, CssScanState state) {
        boolean parentHover = parent != null && parent.hoverGuarded();
        boolean parentReduced = parent != null && parent.reducedMotion();
        boolean parentPrint = parent != null && parent.printMedia();
        if (prelude.startsWith("@")) {
            return openAtRuleFrame(prelude, parentHover, parentReduced, parentPrint);
        }
        if (HOVER_PSEUDO.matcher(prelude).find() && !parentHover) {
            state.unguardedHover = true;
        }
        boolean focusVisible = !parentPrint && hasEnabledFocusVisibleSelector(prelude);
        return new BlockFrame(false, parentHover, parentReduced, parentPrint, focusVisible);
    }

    private static BlockFrame openAtRuleFrame(
            String prelude, boolean parentHover, boolean parentReduced, boolean parentPrint) {
        if (!isMediaPrelude(prelude)) {
            return new BlockFrame(true, parentHover, parentReduced, parentPrint, false);
        }
        String header = prelude.substring(6).strip();
        boolean hover = parentHover || allBranchesMatchPositive(header, HOVER_MEDIA_FEATURE);
        boolean reduced = parentReduced || allBranchesMatchPositive(header, REDUCED_MOTION_FEATURE);
        boolean print = parentPrint || PRINT_MEDIA.matcher(header).find();
        return new BlockFrame(true, hover, reduced, print, false);
    }

    private static boolean isMediaPrelude(String prelude) {
        if (!prelude.regionMatches(true, 0, "@media", 0, 6)) {
            return false;
        }
        if (prelude.length() == 6) {
            return true;
        }
        char next = prelude.charAt(6);
        return !Character.isLetterOrDigit(next) && next != '-';
    }

    private static boolean allBranchesMatchPositive(String mediaQuery, Pattern feature) {
        if (mediaQuery.isEmpty() || DISALLOWED_MQ_LOGIC.matcher(mediaQuery).find()) {
            return false;
        }
        for (String branch : COMMA_SPLIT.split(mediaQuery, -1)) {
            if (!feature.matcher(branch).find()) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasEnabledFocusVisibleSelector(String selectorList) {
        for (String selector : COMMA_SPLIT.split(selectorList, -1)) {
            String low = selector.toLowerCase(Locale.ROOT);
            if (FOCUS_VISIBLE_PSEUDO.matcher(low).find()
                    && !low.contains(":disabled")
                    && !low.contains("[disabled]")) {
                return true;
            }
        }
        return false;
    }

    private static void processDeclaration(String rawDecl, MutableBlockFrame current, CssScanState state) {
        int colon = rawDecl.indexOf(':');
        if (colon <= 0) {
            return;
        }
        String prop = rawDecl.substring(0, colon).strip().toLowerCase(Locale.ROOT);
        String valLow = IMPORTANT_SUFFIX.matcher(rawDecl.substring(colon + 1).strip())
                .replaceFirst("").strip().toLowerCase(Locale.ROOT);
        checkValueHazards(prop, valLow, state);
        checkScopedRuleEffects(prop, valLow, current, state);
    }

    private static void checkValueHazards(String prop, String valLow, CssScanState state) {
        if (BARE_100VH.matcher(valLow).find()) {
            state.bare100Vh = true;
        }
        if (hasZeroScaleArg(valLow)) {
            state.scaleZero = true;
        }
        if (isRtlPhysical(prop, valLow)) {
            state.rtlPhysical = true;
        }
        if (("transition".equals(prop) || "transition-property".equals(prop))
                && hasLayoutThrashProperty(valLow)) {
            state.layoutThrash = true;
        }
    }

    private static void checkScopedRuleEffects(
            String prop, String valLow, MutableBlockFrame current, CssScanState state) {
        if (current.frame.reducedMotion() && isZeroMotionDeclaration(prop, valLow)) {
            current.zeroMotionInside = true;
        }
        if (current.frame.focusVisibleRule()) {
            updateFocusVisibleState(prop, valLow, state);
        }
    }

    private static boolean isRtlPhysical(String prop, String valLow) {
        if (RTL_PHYSICAL_PROPS.contains(prop)) {
            return true;
        }
        return ("float".equals(prop) || "text-align".equals(prop))
                && ("left".equals(valLow) || "right".equals(valLow));
    }

    private static boolean hasLayoutThrashProperty(String valLow) {
        for (String token : WS_OR_COMMA.split(valLow, -1)) {
            if (LAYOUT_THRASH_EXACT.contains(token)
                    || token.startsWith("margin-")
                    || token.startsWith("padding-")
                    || token.startsWith("inset-")
                    || (token.startsWith("border-") && token.endsWith("-width"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isZeroMotionDeclaration(String prop, String valLow) {
        if ("transition-duration".equals(prop) || "animation-duration".equals(prop)) {
            return allCommaLayersZeroTime(valLow);
        }
        if ("transition".equals(prop) || "animation".equals(prop)) {
            return allShorthandLayersZero(valLow);
        }
        return false;
    }

    private static boolean allCommaLayersZeroTime(String valLow) {
        String[] layers = COMMA_SPLIT.split(valLow, -1);
        for (String layer : layers) {
            if (!isZeroTimeToken(layer.strip())) {
                return false;
            }
        }
        return layers.length > 0;
    }

    private static boolean allShorthandLayersZero(String valLow) {
        String[] layers = COMMA_SPLIT.split(valLow, -1);
        for (String layer : layers) {
            String trimmed = layer.strip();
            if ("none".equals(trimmed)) {
                continue;
            }
            String firstTime = null;
            for (String token : WS_SPLIT.split(trimmed, -1)) {
                if (CSS_TIME.matcher(token).matches()) {
                    firstTime = token;
                    break;
                }
            }
            if (firstTime == null || !isZeroTimeToken(firstTime)) {
                return false;
            }
        }
        return layers.length > 0;
    }

    private static boolean isZeroTimeToken(String token) {
        return ZERO_CSS_TIME.matcher(token).matches();
    }

    private static void updateFocusVisibleState(String prop, String valLow, CssScanState state) {
        if ("outline".equals(prop)) {
            if (isDisallowedOutline(valLow)) {
                state.currentRuleFocusDisabled = true;
            } else if (!valLow.isEmpty()) {
                state.currentRuleHasVisibleFocus = true;
            }
        } else if ("box-shadow".equals(prop) && !"none".equals(valLow) && !valLow.isEmpty()) {
            state.currentRuleHasVisibleFocus = true;
        }
    }

    private static boolean isDisallowedOutline(String valLow) {
        return "none".equals(valLow)
                || "0".equals(valLow)
                || valLow.contains("transparent")
                || isZeroLeadingOutline(valLow);
    }

    private static boolean isZeroLeadingOutline(String valLow) {
        String[] parts = WS_SPLIT.split(valLow, -1);
        return parts.length > 0
                && parts[0].matches("0+(?:\\.0+)?(?:px|rem|em)?");
    }

    private static boolean hasZeroScaleArg(String valLow) {
        Matcher matcher = SCALE_CALL.matcher(valLow);
        int pos = 0;
        while (matcher.find(pos)) {
            int close = valLow.indexOf(')', matcher.end());
            if (close < 0) {
                return false;
            }
            String args = valLow.substring(matcher.end(), close);
            for (String arg : COMMA_SPLIT.split(args, -1)) {
                if (ZERO_NUMERIC.matcher(arg.strip()).matches()) {
                    return true;
                }
            }
            pos = close + 1;
        }
        return false;
    }

    private static void checkRequiredTokens(String unquoted, List<String> violations) {
        String lower = unquoted.toLowerCase(Locale.ROOT);
        for (String token : REQUIRED_REPORT_TOKENS) {
            if (!lower.contains(token)) {
                violations.add("MISSING_CALIBER_TOKEN:" + token);
            }
        }
    }

    /**
     * Audits the 12-component by 8-state {@code CaliberKit} coverage matrix.
     *
     * @param componentStates map from component name to covered state names
     * @return audit result with missing components or states
     */
    public static AuditResult auditComponentMatrix(@Nullable Map<String, Set<String>> componentStates) {
        List<String> violations = new ArrayList<>();
        if (componentStates == null) {
            violations.add("COMPONENT_MATRIX_MISSING");
            return new AuditResult(false, violations);
        }
        for (String component : CALIBER_KIT_COMPONENTS) {
            Set<String> states = componentStates.get(component);
            if (states == null) {
                violations.add("MISSING_CALIBER_COMPONENT:" + component);
                continue;
            }
            for (String required : REQUIRED_COMPONENT_STATES) {
                if (!states.contains(required)) {
                    violations.add("MISSING_COMPONENT_STATE:" + component + ":" + required);
                }
            }
        }
        return new AuditResult(violations.isEmpty(), violations);
    }

    /**
     * Audits cold-start launch waterfall compliance ({@code 0ms} cached shell and {@code 1*RTT <= 400ms}).
     *
     * @param cachedShellImmediate whether the cached entitlement shell renders at {@code 0ms}
     * @param rttStages number of sequential network round-trip stages before ready
     * @param totalBootstrapMs total parallel bootstrap duration in milliseconds
     * @return audit result with any waterfall violations
     */
    public static AuditResult auditColdStartWaterfall(
            boolean cachedShellImmediate, int rttStages, double totalBootstrapMs) {
        List<String> violations = new ArrayList<>();
        if (!cachedShellImmediate) {
            violations.add("COLD_START_CACHED_SHELL_MISSING");
        }
        if (rttStages < 0 || rttStages > 1) {
            violations.add("COLD_START_WATERFALL_EXCEEDS_1_RTT");
        }
        if (!Double.isFinite(totalBootstrapMs) || totalBootstrapMs < 0.0 || totalBootstrapMs > MAX_BOOTSTRAP_RTT_MS) {
            violations.add("COLD_START_BOOTSTRAP_EXCEEDS_400MS");
        }
        return new AuditResult(violations.isEmpty(), violations);
    }

    /**
     * Audits compact mobile viewport overflow ({@code 320px}/{@code 375px}), {@code 200%} zoom,
     * and sticky-footer safe-area protection.
     *
     * @param viewportWidthPx tested viewport width in CSS px
     * @param hasHorizontalOverflow whether horizontal overflow occurred
     * @param textClippedAt200PctZoom whether text clipped at {@code 200%} zoom
     * @param usesSafeAreaInsetBottom whether sticky footers reserve {@code env(safe-area-inset-bottom)}
     * @return audit result with any viewport violations
     */
    public static AuditResult auditViewportLayout(
            int viewportWidthPx,
            boolean hasHorizontalOverflow,
            boolean textClippedAt200PctZoom,
            boolean usesSafeAreaInsetBottom) {
        List<String> violations = new ArrayList<>();
        if (viewportWidthPx < MIN_VIEWPORT_WIDTH_PX) {
            violations.add("VIEWPORT_BELOW_320PX");
        }
        if (hasHorizontalOverflow) {
            violations.add("VIEWPORT_HORIZONTAL_OVERFLOW");
        }
        if (textClippedAt200PctZoom) {
            violations.add("ZOOM_200_CLIPPED");
        }
        if (!usesSafeAreaInsetBottom) {
            violations.add("SAFE_AREA_INSET_MISSING");
        }
        return new AuditResult(violations.isEmpty(), violations);
    }
}
