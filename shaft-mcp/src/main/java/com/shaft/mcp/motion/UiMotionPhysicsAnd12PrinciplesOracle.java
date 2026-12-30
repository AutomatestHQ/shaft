package com.shaft.mcp.motion;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clean-room pure-JDK 17 UI motion physics and Disney 12-principles oracle.
 *
 * <p>Evaluates closed-form analytic damped harmonic oscillators across underdamped,
 * critically damped, overdamped, and undamped regimes with exact initial gesture
 * velocity handoff, and audits UI motion telemetry and CSS snippets against
 * compositor-only animation, Squash-and-Stretch area conservation, 6-item stagger caps,
 * asymmetric exit timing, CLS invariants, and WCAG 2.3.1 / 2.3.3 accessibility rules.
 *
 * <p>CSS auditing uses a single-pass iterative string-, escape-, and comment-aware
 * scanner with precomputed bracket tables and strictly linear-time token inspection
 * (no recursion and no quadratic backtracking). Legacy brand blue hex detection
 * intentionally inspects the raw CSS payload so commented or string-embedded hex leaks
 * are also caught. Zero external dependencies.
 */
public final class UiMotionPhysicsAnd12PrinciplesOracle {

    @Retention(RetentionPolicy.CLASS)
    @Target({
        ElementType.TYPE_USE,
        ElementType.PARAMETER,
        ElementType.RECORD_COMPONENT,
        ElementType.FIELD,
        ElementType.METHOD
    })
    private @interface Nullable {
    }

    /** Forbidden legacy brand blue hex token (concatenated to keep source diff clean). */
    public static final String LEGACY_FORBIDDEN_HEX = "#" + "005596";
    /** Maximum allowed deviation of {@code scaleX * scaleY} from {@code 1.0}. */
    public static final double VOLUME_CONSERVATION_TOLERANCE = 0.04;
    /** Action rate at or above which transitions must snap at {@code 0 ms}. */
    public static final int HIGH_FREQUENCY_ACTIONS_PER_HOUR = 30;
    /** Lower bound of allowed asymmetric exit-to-enter duration ratio ({@code 0.70}). */
    public static final double MIN_EXIT_RATIO = 0.70;
    /** Upper bound of allowed asymmetric exit-to-enter duration ratio ({@code 0.80}). */
    public static final double MAX_EXIT_RATIO = 0.80;
    /** Maximum allowed CSS {@code blur(...)} radius in CSS pixels. */
    public static final double MAX_BLUR_PX = 20.0;
    /** Maximum delay in milliseconds after a tap within which layout shift is excluded. */
    public static final double TAP_CLS_WINDOW_MS = 500.0;
    /** WCAG 2.3.1 maximum allowed flash frequency in Hertz. */
    public static final double WCAG_MAX_FLASH_HZ = 3.0;
    /** Maximum number of concurrently staggered children. */
    public static final int MAX_STAGGER_ITEMS = 6;
    /** Minimum per-item stagger step delay in milliseconds. */
    public static final double MIN_STAGGER_STEP_MS = 40.0;
    /** Maximum per-item stagger step delay in milliseconds. */
    public static final double MAX_STAGGER_STEP_MS = 70.0;
    /** Defensive upper bound on audited CSS snippet length in characters. */
    public static final int MAX_CSS_SNIPPET_CHARS = 65_536;

    private static final double CRITICAL_DAMPING_EPSILON = 1e-7;
    private static final double SMALL_T_TAYLOR_LIMIT = 1e-4;
    private static final double LARGE_ZETA_ASYMPTOTIC = 1e8;
    private static final double TEXT_SCALE_EPSILON = 1e-6;
    private static final double VOLUME_EPSILON = 1e-12;
    private static final double RATIO_EPSILON = 1e-9;

    private static final Pattern BARE_EASE_IN_PATTERN =
            Pattern.compile("(?<![-\\w])ease-in(?![-\\w])", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCALE_CALL_PATTERN =
            Pattern.compile("(?<![-\\w])scale(?:[xyz]|3d)?\\s*\\(", Pattern.CASE_INSENSITIVE);
    private static final Pattern MATRIX_CALL_PATTERN =
            Pattern.compile("(?<![-\\w])(matrix(?:3d)?)\\s*\\(", Pattern.CASE_INSENSITIVE);
    private static final Pattern BLUR_CALL_PATTERN =
            Pattern.compile("(?<![-\\w])blur\\s*\\(", Pattern.CASE_INSENSITIVE);
    private static final Pattern CSS_LENGTH_TOKEN_PATTERN =
            Pattern.compile("([+-]?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)\\s*(px|rem|em|pt|pc|in|cm|mm|q)\\b",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern VH_VALUE_PATTERN =
            Pattern.compile("(?<![.\\w])([+-]?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)vh\\b",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern CSS_IDENT_PATTERN =
            Pattern.compile("(?<![0-9.])[a-zA-Z_-][a-zA-Z0-9_-]*");
    private static final Pattern KEYFRAMES_PRELUDE_PATTERN =
            Pattern.compile("@(?:-(?:webkit|moz|o)-)?keyframes\\s+(?:\"([^\"]*)\"|'([^']*)'|([a-zA-Z_-][a-zA-Z0-9_-]*))",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern MEDIA_PRELUDE_PATTERN =
            Pattern.compile("@media\\b(.*)$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern REDUCED_MOTION_FEATURE_PATTERN =
            Pattern.compile("prefers-reduced-motion\\s*:\\s*reduce\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRANCH_STARTS_NOT_PATTERN =
            Pattern.compile("^\\s*not\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern DIRECT_NOT_REDUCED_PATTERN =
            Pattern.compile("\\bnot\\s*\\(\\s*prefers-reduced-motion\\s*:\\s*reduce\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CSS_TIME_TOKEN_PATTERN =
            Pattern.compile("^[+-]?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?m?s$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern ZERO_TIME_PATTERN =
            Pattern.compile("^[+-]?(?:0+(?:\\.0+)?|\\.0+)(?:[eE][+-]?[0-9]+)?(?:m?s)?$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern ZERO_LENGTH_OR_ANGLE_PATTERN =
            Pattern.compile("^[+-]?(?:0+(?:\\.0+)?|\\.0+)(?:[eE][+-]?[0-9]+)?(?:px|%|em|rem|vh|vw|deg|rad|grad|turn)?$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern IMPORTANT_SUFFIX_PATTERN =
            Pattern.compile("\\s*!\\s*important\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPATIAL_FUNC_CALL_PATTERN =
            Pattern.compile("(?<![-\\w])(translate(?:[xyz]|3d)?|rotate(?:[xyz]|3d)?|scale(?:[xyz]|3d)?|skew(?:[xy])?|matrix(?:3d)?)\\s*\\(",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern DYNAMIC_MATH_FUNC_PATTERN =
            Pattern.compile("(?<![-\\w])(?:calc|min|max|clamp)\\s*\\(", Pattern.CASE_INSENSITIVE);

    private static final Set<String> RESET_KEYWORDS = Set.of(
            "none", "initial", "unset", "revert", "inherit"
    );

    private static final Set<String> TRANSITION_NON_PROPERTY_KEYWORDS = Set.of(
            "ease", "ease-in", "ease-out", "ease-in-out", "linear",
            "step-start", "step-end", "normal", "allow-discrete",
            "none", "initial", "unset", "revert", "inherit"
    );

    private static final Set<String> LAYOUT_THRASH_PROPERTIES = Set.of(
            "width", "min-width", "max-width",
            "height", "min-height", "max-height",
            "inline-size", "min-inline-size", "max-inline-size",
            "block-size", "min-block-size", "max-block-size",
            "top", "right", "bottom", "left",
            "inset", "inset-inline", "inset-inline-start", "inset-inline-end",
            "inset-block", "inset-block-start", "inset-block-end",
            "margin", "margin-top", "margin-right", "margin-bottom", "margin-left",
            "margin-inline", "margin-inline-start", "margin-inline-end",
            "margin-block", "margin-block-start", "margin-block-end",
            "padding", "padding-top", "padding-right", "padding-bottom", "padding-left",
            "padding-inline", "padding-inline-start", "padding-inline-end",
            "padding-block", "padding-block-start", "padding-block-end",
            "border", "border-width",
            "border-top-width", "border-right-width", "border-bottom-width", "border-left-width",
            "font-size", "line-height", "letter-spacing", "word-spacing",
            "gap", "row-gap", "column-gap", "flex", "flex-basis"
    );

    private static final Set<String> TIMING_PROPERTIES = Set.of(
            "transition", "transition-timing-function",
            "animation", "animation-timing-function"
    );

    private static final Set<String> STANDALONE_SPATIAL_PROPERTIES = Set.of(
            "translate", "rotate", "scale", "offset-path"
    );

    private record CssDeclaration(String property, String value) {
    }

    private record CssBlock(
            List<CssDeclaration> declarations,
            @Nullable String keyframeName,
            boolean inPositiveReducedMotion
    ) {
    }

    private static final class Frame {
        final @Nullable String keyframeName;
        final boolean inPositiveReducedMotion;
        final StringBuilder directDecls = new StringBuilder();

        Frame(@Nullable String keyframeName, boolean inPositiveReducedMotion) {
            this.keyframeName = keyframeName;
            this.inPositiveReducedMotion = inPositiveReducedMotion;
        }
    }

    private static final class CssAuditFlags {
        boolean transitionAll;
        boolean bareEaseIn;
        boolean scaleZero;
        boolean blurOver20Px;
        boolean mobile100Vh;
        boolean layoutThrash;
        boolean staggerMissingBoth;
        boolean reducedMotionSpatial;
    }

    private UiMotionPhysicsAnd12PrinciplesOracle() {
    }

    /**
     * Evaluates the closed-form analytic damped harmonic oscillator from {@code x(0) = 0}
     * with initial velocity {@code initialVelocity} toward {@code x(inf) = 1}.
     *
     * @param tSec elapsed time in seconds (values {@code <= 0} return {@code 0.0})
     * @param stiffness spring stiffness {@code k > 0}
     * @param damping damping coefficient {@code c >= 0}
     * @param mass oscillator mass {@code m > 0}
     * @param initialVelocity initial velocity {@code v(0)} in normalized units per second
     * @return analytic displacement {@code x(tSec)}
     * @throws IllegalArgumentException if any argument is non-finite, {@code stiffness <= 0},
     *     {@code mass <= 0}, {@code damping < 0}, or intermediate math overflows/underflows precision
     */
    public static double evaluateAnalyticSpring(
            double tSec,
            double stiffness,
            double damping,
            double mass,
            double initialVelocity
    ) {
        validateSpringParameters(tSec, stiffness, damping, mass, initialVelocity);
        if (tSec <= 0.0) {
            return 0.0;
        }

        double sqrtK = Math.sqrt(stiffness);
        double sqrtM = Math.sqrt(mass);
        double omega0 = sqrtK / sqrtM;
        double zeta = (0.5 * (damping / sqrtK)) / sqrtM;
        if (!Double.isFinite(omega0) || !Double.isFinite(zeta) || omega0 <= 0.0
                || (damping > 0.0 && zeta == 0.0)) {
            throw new IllegalArgumentException("Spring natural frequency and damping ratio must be finite");
        }

        double displacement = evaluateOscillatorRegime(tSec, omega0, zeta, initialVelocity);
        if (!Double.isFinite(displacement)) {
            throw new IllegalArgumentException("Analytic spring evaluation overflowed finite double precision");
        }
        return displacement;
    }

    private static void validateSpringParameters(
            double tSec,
            double stiffness,
            double damping,
            double mass,
            double initialVelocity
    ) {
        if (!Double.isFinite(tSec)
                || !Double.isFinite(stiffness)
                || !Double.isFinite(damping)
                || !Double.isFinite(mass)
                || !Double.isFinite(initialVelocity)) {
            throw new IllegalArgumentException("spring parameters must be finite");
        }
        if (stiffness <= 0.0 || mass <= 0.0) {
            throw new IllegalArgumentException("stiffness and mass must be positive");
        }
        if (damping < 0.0) {
            throw new IllegalArgumentException("damping must be non-negative");
        }
    }

    private static double evaluateOscillatorRegime(
            double tSec,
            double omega0,
            double zeta,
            double initialVelocity
    ) {
        double wt = omega0 * tSec;
        if (initialVelocity == 0.0 && wt < SMALL_T_TAYLOR_LIMIT && zeta * wt < SMALL_T_TAYLOR_LIMIT) {
            return evaluateSmallTimeZeroVelocitySeries(wt, zeta);
        }

        if (Math.abs(zeta - 1.0) <= CRITICAL_DAMPING_EPSILON) {
            return -Math.expm1(-wt) + (initialVelocity - omega0) * tSec * Math.exp(-wt);
        }

        if (zeta < 1.0) {
            double omegaD = omega0 * Math.sqrt((1.0 - zeta) * (1.0 + zeta));
            double decay = Math.exp(-zeta * wt);
            double coeffB = (initialVelocity - zeta * omega0) / omegaD;
            double sinHalf = Math.sin(0.5 * omegaD * tSec);
            return -Math.expm1(-zeta * wt)
                    + decay * (2.0 * sinHalf * sinHalf + coeffB * Math.sin(omegaD * tSec));
        }

        double sqrtTerm = zeta > LARGE_ZETA_ASYMPTOTIC ? zeta : Math.sqrt((zeta - 1.0) * (zeta + 1.0));
        double alpha = omega0 * sqrtTerm;
        double sumZeta = zeta + sqrtTerm;
        double r1 = -omega0 / sumZeta;
        double r2 = -omega0 * sumZeta;
        double twoAlpha = 2.0 * alpha;
        double c1 = (initialVelocity + r2) / twoAlpha;
        double c2 = (-r1 - initialVelocity) / twoAlpha;
        return c1 * Math.expm1(r1 * tSec) + c2 * Math.expm1(r2 * tSec);
    }

    private static double evaluateSmallTimeZeroVelocitySeries(double wt, double zeta) {
        double u2 = wt * wt;
        double zw = zeta * wt;
        double zw2 = zw * zw;
        double poly = 0.5
                - (zw / 3.0)
                + ((4.0 * zw2 - u2) / 24.0)
                + ((zw * (u2 - 2.0 * zw2)) / 30.0);
        return u2 * poly;
    }

    /**
     * Immutable telemetry input for auditing a single UI motion span.
     *
     * @param trigger user interaction trigger (e.g. {@code "click"}, {@code "keyboard"})
     * @param actionsPerHour expected trigger frequency per hour
     * @param enterMs enter transition duration in milliseconds
     * @param exitMs exit transition duration in milliseconds
     * @param exitInert whether exiting surfaces are marked {@code inert} / non-interactive
     * @param scaleX horizontal scale factor during Squash and Stretch
     * @param scaleY vertical scale factor during Squash and Stretch
     * @param containsTextNode whether the scaled surface contains text nodes
     * @param cssSnippet optional CSS snippet defining transitions or keyframes
     * @param isMobileViewport whether the motion span runs on a mobile viewport
     * @param clsDuringScroll cumulative layout shift measured during scrolling
     * @param tapToShiftMs elapsed milliseconds between tap input and observed layout shift
     * @param clsAfterTap cumulative layout shift observed after a tap
     * @param reducedMotionUserRespected whether {@code prefers-reduced-motion: reduce} is respected
     * @param flashHz measured luminance flash frequency in Hertz
     */
    public record MotionSpanTelemetry(
            @Nullable String trigger,
            int actionsPerHour,
            double enterMs,
            double exitMs,
            boolean exitInert,
            double scaleX,
            double scaleY,
            boolean containsTextNode,
            @Nullable String cssSnippet,
            boolean isMobileViewport,
            double clsDuringScroll,
            double tapToShiftMs,
            double clsAfterTap,
            boolean reducedMotionUserRespected,
            double flashHz
    ) {
    }

    /**
     * Immutable result of auditing a UI motion span or stagger schedule.
     *
     * @param ok {@code true} when zero violations were found
     * @param violations unmodifiable ordered list of machine-readable violation codes
     */
    public record AuditResult(boolean ok, List<String> violations) {
        /** Enforces a non-null, unmodifiable defensive copy of {@code violations}. */
        public AuditResult {
            Objects.requireNonNull(violations, "violations");
            violations = List.copyOf(violations);
        }
    }

    /**
     * Audits UI animation telemetry against physics, compositor CSS, stagger fill-mode,
     * CLS, and WCAG 2.3.1 / 2.3.3 rules.
     *
     * @param telemetry non-null motion span telemetry snapshot
     * @return immutable {@link AuditResult} containing {@code ok} and ordered violation codes
     * @throws NullPointerException if {@code telemetry} is {@code null}
     */
    public static AuditResult auditMotionSpan(MotionSpanTelemetry telemetry) {
        Objects.requireNonNull(telemetry, "telemetry");
        List<String> violations = new ArrayList<>();

        if (hasInvalidNumericTelemetry(telemetry)) {
            violations.add("INVALID_TELEMETRY_VALUES");
        }
        auditDeformationAndVolume(telemetry, violations);
        auditTimingAndInertness(telemetry, violations);
        auditCssSnippet(telemetry, violations);
        auditClsAndAccessibility(telemetry, violations);

        return new AuditResult(violations.isEmpty(), violations);
    }

    /**
     * Audits a staggered sibling animation schedule against the 6-item cap,
     * {@code 40..70 ms} per-item step delay window, and required {@code animation-fill-mode: both}.
     *
     * @param itemCount number of staggered children ({@code >= 0})
     * @param stepDelayMs delay between consecutive items in milliseconds ({@code >= 0})
     * @param hasFillModeBoth whether {@code animation-fill-mode: both} is applied
     * @return immutable {@link AuditResult} containing {@code ok} and ordered violation codes
     */
    public static AuditResult auditStaggerSchedule(
            int itemCount,
            double stepDelayMs,
            boolean hasFillModeBoth
    ) {
        List<String> violations = new ArrayList<>();
        if (itemCount < 0 || !Double.isFinite(stepDelayMs) || stepDelayMs < 0.0) {
            violations.add("INVALID_STAGGER_PARAMETERS");
            return new AuditResult(false, violations);
        }
        if (itemCount > MAX_STAGGER_ITEMS) {
            violations.add("STAGGER_ITEM_CAP_EXCEEDED");
        }
        if (itemCount > 1 && (stepDelayMs < MIN_STAGGER_STEP_MS || stepDelayMs > MAX_STAGGER_STEP_MS)) {
            violations.add("STAGGER_STEP_OUT_OF_RANGE");
        }
        if (itemCount > 1 && !hasFillModeBoth) {
            violations.add("STAGGER_MISSING_FILL_MODE_BOTH");
        }
        return new AuditResult(violations.isEmpty(), violations);
    }

    private static boolean hasInvalidNumericTelemetry(MotionSpanTelemetry telemetry) {
        return telemetry.actionsPerHour() < 0
                || !isFiniteNonNegative(telemetry.enterMs())
                || !isFiniteNonNegative(telemetry.exitMs())
                || !Double.isFinite(telemetry.scaleX())
                || !Double.isFinite(telemetry.scaleY())
                || !isFiniteNonNegative(telemetry.clsDuringScroll())
                || !isFiniteNonNegative(telemetry.tapToShiftMs())
                || !isFiniteNonNegative(telemetry.clsAfterTap())
                || !isFiniteNonNegative(telemetry.flashHz());
    }

    private static boolean isFiniteNonNegative(double value) {
        return Double.isFinite(value) && value >= 0.0;
    }

    private static void auditDeformationAndVolume(MotionSpanTelemetry telemetry, List<String> violations) {
        double scaleX = telemetry.scaleX();
        double scaleY = telemetry.scaleY();
        boolean scalesFinite = Double.isFinite(scaleX) && Double.isFinite(scaleY);

        if (telemetry.containsTextNode() && isDeformedTextScale(scalesFinite, scaleX, scaleY)) {
            violations.add("TEXT_NODE_DEFORMATION_FORBIDDEN");
        }
        if (!scalesFinite
                || scaleX <= 0.0
                || scaleY <= 0.0
                || Math.abs(scaleX * scaleY - 1.0) > VOLUME_CONSERVATION_TOLERANCE + VOLUME_EPSILON) {
            violations.add("VOLUME_CONSERVATION_VIOLATION");
        }
    }

    private static boolean isDeformedTextScale(boolean scalesFinite, double scaleX, double scaleY) {
        return !scalesFinite
                || Math.abs(scaleX - 1.0) > TEXT_SCALE_EPSILON
                || Math.abs(scaleY - 1.0) > TEXT_SCALE_EPSILON;
    }

    private static void auditTimingAndInertness(MotionSpanTelemetry telemetry, List<String> violations) {
        String rawTrigger = telemetry.trigger();
        String normalizedTrigger = rawTrigger == null ? "" : rawTrigger.trim();
        boolean requiresInstant = "keyboard".equalsIgnoreCase(normalizedTrigger)
                || telemetry.actionsPerHour() >= HIGH_FREQUENCY_ACTIONS_PER_HOUR;
        if (requiresInstant) {
            if (telemetry.enterMs() != 0.0 || telemetry.exitMs() != 0.0) {
                violations.add("ZERO_MS_REQUIRED_FOR_KEYBOARD_OR_HIGH_FREQ");
            }
            return;
        }
        if (hasExitRatioViolation(telemetry.enterMs(), telemetry.exitMs())) {
            violations.add("EXIT_RATIO_OUT_OF_RANGE");
        }
        if (!telemetry.exitInert()) {
            violations.add("EXIT_INERT_REQUIRED");
        }
    }

    private static boolean hasExitRatioViolation(double enterMs, double exitMs) {
        if (!Double.isFinite(enterMs) || !Double.isFinite(exitMs)) {
            return true;
        }
        if (enterMs > 0.0) {
            double ratio = exitMs / enterMs;
            return !Double.isFinite(ratio)
                    || ratio < MIN_EXIT_RATIO - RATIO_EPSILON
                    || ratio > MAX_EXIT_RATIO + RATIO_EPSILON;
        }
        return enterMs == 0.0 && exitMs > 0.0;
    }

    private static void auditCssSnippet(MotionSpanTelemetry telemetry, List<String> violations) {
        String rawCss = telemetry.cssSnippet();
        if (rawCss == null || rawCss.isEmpty()) {
            return;
        }
        if (rawCss.length() > MAX_CSS_SNIPPET_CHARS) {
            violations.add("CSS_SNIPPET_TOO_LARGE");
            return;
        }

        String sanitizedCss = decodeCssHexEscapes(sanitizeCssCommentsAndStrings(rawCss));
        List<CssBlock> blocks = parseCssBlocksIteratively(sanitizedCss);

        Set<String> allKeyframes = new HashSet<>();
        Set<String> spatialKeyframes = new HashSet<>();
        indexParsedKeyframes(blocks, allKeyframes, spatialKeyframes);

        CssAuditFlags flags = evaluateCssBlocks(blocks, allKeyframes, spatialKeyframes, telemetry.isMobileViewport());
        appendCssViolations(flags, rawCss, violations);
    }

    private static void appendCssViolations(CssAuditFlags flags, String rawCss, List<String> violations) {
        addIf(flags.transitionAll, "FORBIDDEN_TRANSITION_ALL", violations);
        addIf(flags.bareEaseIn, "FORBIDDEN_EASE_IN", violations);
        addIf(flags.scaleZero, "FORBIDDEN_SCALE_ZERO", violations);
        addIf(flags.blurOver20Px, "FORBIDDEN_BLUR_OVER_20PX", violations);
        addIf(flags.mobile100Vh, "FORBIDDEN_MOBILE_100VH", violations);
        addIf(flags.layoutThrash, "FORBIDDEN_LAYOUT_THRASH_PROPERTY", violations);
        addIf(flags.staggerMissingBoth, "STAGGER_MISSING_FILL_MODE_BOTH", violations);
        addIf(flags.reducedMotionSpatial, "REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN", violations);
        boolean hasLegacyHex = rawCss.toLowerCase(Locale.ROOT)
                .contains(LEGACY_FORBIDDEN_HEX.toLowerCase(Locale.ROOT));
        addIf(hasLegacyHex, "LEGACY_FORBIDDEN_BLUE_HEX", violations);
    }

    private static void addIf(boolean condition, String code, List<String> violations) {
        if (condition) {
            violations.add(code);
        }
    }

    private static List<CssBlock> parseCssBlocksIteratively(String css) {
        List<CssBlock> blocks = new ArrayList<>();
        Deque<Frame> stack = new ArrayDeque<>();
        stack.push(new Frame(null, false));
        StringBuilder preludeBuf = new StringBuilder();
        int len = css.length();

        for (int i = 0; i < len; i++) {
            char c = css.charAt(i);
            if (c == '{') {
                Frame parent = stack.peek();
                String prelude = flushPreludeToParent(preludeBuf, parent);
                stack.push(createChildFrame(prelude, parent));
            } else if (c == '}') {
                Frame current = stack.peek();
                current.directDecls.append(preludeBuf);
                preludeBuf.setLength(0);
                if (stack.size() > 1) {
                    emitFrame(stack.pop(), blocks);
                }
            } else {
                preludeBuf.append(c);
            }
        }

        stack.peek().directDecls.append(preludeBuf);
        while (!stack.isEmpty()) {
            emitFrame(stack.pop(), blocks);
        }
        return blocks;
    }

    private static String flushPreludeToParent(StringBuilder preludeBuf, Frame parent) {
        String raw = preludeBuf.toString();
        preludeBuf.setLength(0);
        int semi = raw.lastIndexOf(';');
        if (semi >= 0) {
            parent.directDecls.append(raw, 0, semi + 1);
            return raw.substring(semi + 1).trim();
        }
        return raw.trim();
    }

    private static Frame createChildFrame(String prelude, Frame parent) {
        String keyframeName = parent.keyframeName != null
                ? parent.keyframeName
                : extractKeyframeName(prelude);
        boolean reducedMotion = parent.inPositiveReducedMotion || isPositiveReducedMotionPrelude(prelude);
        return new Frame(keyframeName, reducedMotion);
    }

    private static void emitFrame(Frame frame, List<CssBlock> blocks) {
        List<CssDeclaration> decls = parseDeclarations(frame.directDecls.toString());
        if (!decls.isEmpty() || frame.keyframeName != null) {
            blocks.add(new CssBlock(decls, frame.keyframeName, frame.inPositiveReducedMotion));
        }
    }

    private static List<CssDeclaration> parseDeclarations(String rawBlock) {
        List<CssDeclaration> decls = new ArrayList<>();
        int len = rawBlock.length();
        int start = 0;
        for (int i = 0; i <= len; i++) {
            if (i == len || rawBlock.charAt(i) == ';') {
                addSingleDeclaration(rawBlock, start, i, decls);
                start = i + 1;
            }
        }
        return decls;
    }

    private static void addSingleDeclaration(String src, int start, int end, List<CssDeclaration> decls) {
        int colon = src.indexOf(':', start);
        if (colon < 0 || colon >= end) {
            return;
        }
        String prop = stripVendorPrefix(src.substring(start, colon).trim().toLowerCase(Locale.ROOT));
        String val = stripImportant(src.substring(colon + 1, end).trim());
        if (!prop.isEmpty() && !val.isEmpty()) {
            decls.add(new CssDeclaration(prop, val));
        }
    }

    private static String stripVendorPrefix(String prop) {
        if (prop.startsWith("-webkit-")) {
            return prop.substring(8);
        }
        if (prop.startsWith("-moz-")) {
            return prop.substring(5);
        }
        if (prop.startsWith("-o-")) {
            return prop.substring(3);
        }
        return prop;
    }

    private static String stripImportant(String value) {
        return IMPORTANT_SUFFIX_PATTERN.matcher(value).replaceFirst("").trim();
    }

    private static void indexParsedKeyframes(
            List<CssBlock> blocks,
            Set<String> allKeyframes,
            Set<String> spatialKeyframes
    ) {
        for (CssBlock block : blocks) {
            String kfName = block.keyframeName();
            if (kfName == null) {
                continue;
            }
            allKeyframes.add(kfName);
            for (CssDeclaration decl : block.declarations()) {
                if (isNonIdentitySpatialDeclaration(decl)) {
                    spatialKeyframes.add(kfName);
                    break;
                }
            }
        }
    }

    private static CssAuditFlags evaluateCssBlocks(
            List<CssBlock> blocks,
            Set<String> allKeyframes,
            Set<String> spatialKeyframes,
            boolean isMobileViewport
    ) {
        CssAuditFlags flags = new CssAuditFlags();
        boolean hasBothKeyframe = allKeyframes.contains("both");
        for (CssBlock block : blocks) {
            auditSingleBlockDeclarations(block, spatialKeyframes, isMobileViewport, flags);
            if (block.keyframeName() == null && blockHasUnguardedStagger(block.declarations(), hasBothKeyframe)) {
                flags.staggerMissingBoth = true;
            }
        }
        return flags;
    }

    private static void auditSingleBlockDeclarations(
            CssBlock block,
            Set<String> spatialKeyframes,
            boolean isMobileViewport,
            CssAuditFlags flags
    ) {
        boolean inKeyframes = block.keyframeName() != null;
        for (CssDeclaration decl : block.declarations()) {
            auditDeclarationCore(decl, inKeyframes, isMobileViewport, flags);
            if (block.inPositiveReducedMotion() && !inKeyframes) {
                auditReducedMotionDeclaration(decl, spatialKeyframes, flags);
            }
        }
    }

    private static void auditDeclarationCore(
            CssDeclaration decl,
            boolean inKeyframes,
            boolean isMobileViewport,
            CssAuditFlags flags
    ) {
        String prop = decl.property();
        String val = decl.value();
        auditDeclarationTransitionAndScale(prop, val, flags);
        auditDeclarationEffectsAndLayout(prop, val, inKeyframes, isMobileViewport, flags);
    }

    private static void auditDeclarationTransitionAndScale(String prop, String val, CssAuditFlags flags) {
        if ("transition".equals(prop) || "transition-property".equals(prop)) {
            auditTransitionDeclaration(prop, val, flags);
        }
        if (TIMING_PROPERTIES.contains(prop) && BARE_EASE_IN_PATTERN.matcher(val).find()) {
            flags.bareEaseIn = true;
        }
        if (hasZeroScaleInDeclaration(prop, val)) {
            flags.scaleZero = true;
        }
    }

    private static void auditDeclarationEffectsAndLayout(
            String prop,
            String val,
            boolean inKeyframes,
            boolean isMobileViewport,
            CssAuditFlags flags
    ) {
        if (exceedsBlurLimit(val)) {
            flags.blurOver20Px = true;
        }
        if (isMobileViewport && contains100Vh(val)) {
            flags.mobile100Vh = true;
        }
        if (inKeyframes && LAYOUT_THRASH_PROPERTIES.contains(prop)) {
            flags.layoutThrash = true;
        }
    }

    private static void auditReducedMotionDeclaration(
            CssDeclaration decl,
            Set<String> spatialKeyframes,
            CssAuditFlags flags
    ) {
        if (isNonIdentitySpatialDeclaration(decl)) {
            flags.reducedMotionSpatial = true;
            return;
        }
        String prop = decl.property();
        if (("animation".equals(prop) || "animation-name".equals(prop))
                && referencesAnyKeyframe(decl.value(), spatialKeyframes)) {
            flags.reducedMotionSpatial = true;
        }
    }

    private static void auditTransitionDeclaration(String prop, String val, CssAuditFlags flags) {
        boolean isShorthand = "transition".equals(prop);
        for (String layer : splitTopLevel(val, ',')) {
            auditTransitionLayer(layer.trim(), isShorthand, flags);
        }
    }

    private static void auditTransitionLayer(String layer, boolean isShorthand, CssAuditFlags flags) {
        if (layer.isEmpty()) {
            return;
        }
        String strippedFuncs = stripFunctionCalls(layer);
        boolean hasExplicitProp = false;
        boolean hasTimingOrEasing = false;

        for (String rawToken : strippedFuncs.split("\\s+", -1)) {
            String token = rawToken.trim().toLowerCase(Locale.ROOT);
            if (token.isEmpty()) {
                continue;
            }
            if ("all".equals(token)) {
                flags.transitionAll = true;
                hasExplicitProp = true;
            } else if (LAYOUT_THRASH_PROPERTIES.contains(token)) {
                flags.layoutThrash = true;
                hasExplicitProp = true;
            } else if (CSS_TIME_TOKEN_PATTERN.matcher(token).matches()) {
                hasTimingOrEasing = true;
            } else if (TRANSITION_NON_PROPERTY_KEYWORDS.contains(token)) {
                hasTimingOrEasing = hasTimingOrEasing || !"none".equals(token);
            } else {
                hasExplicitProp = true;
            }
        }
        if (isShorthand && !hasExplicitProp && hasTimingOrEasing) {
            flags.transitionAll = true;
        }
    }

    private static boolean hasZeroScaleInDeclaration(String prop, String val) {
        if ("scale".equals(prop)) {
            for (String token : val.split("\\s+", -1)) {
                if (isZeroNumericExpr(token.trim())) {
                    return true;
                }
            }
        }
        return containsZeroScaleFunc(val) || containsZeroScaleMatrix(val);
    }

    private static boolean containsZeroScaleFunc(String val) {
        int[] parenMatch = buildParenMatchTable(val);
        Matcher callMatcher = SCALE_CALL_PATTERN.matcher(val);
        int cursor = 0;
        while (callMatcher.find(cursor)) {
            int open = callMatcher.end() - 1;
            int close = parenMatch[open];
            if (close < 0) {
                cursor = open + 1;
                continue;
            }
            String args = val.substring(open + 1, close);
            for (String part : splitTopLevel(args, ',')) {
                if (isZeroNumericExpr(part.trim())) {
                    return true;
                }
            }
            cursor = close + 1;
        }
        return false;
    }

    private static boolean containsZeroScaleMatrix(String val) {
        int[] parenMatch = buildParenMatchTable(val);
        Matcher m = MATRIX_CALL_PATTERN.matcher(val);
        int cursor = 0;
        while (m.find(cursor)) {
            int open = m.end() - 1;
            int close = parenMatch[open];
            if (close < 0) {
                cursor = open + 1;
                continue;
            }
            boolean is3d = "matrix3d".equalsIgnoreCase(m.group(1));
            if (isZeroScaleMatrixArgs(val.substring(open + 1, close), is3d)) {
                return true;
            }
            cursor = close + 1;
        }
        return false;
    }

    private static boolean isZeroScaleMatrixArgs(String args, boolean is3d) {
        List<String> parts = splitTopLevel(args, ',');
        if (!is3d && parts.size() == 6) {
            return (isZeroNumericExpr(parts.get(0).trim()) && isZeroNumericExpr(parts.get(1).trim()))
                    || (isZeroNumericExpr(parts.get(2).trim()) && isZeroNumericExpr(parts.get(3).trim()));
        }
        if (is3d && parts.size() == 16) {
            return isZeroColumn(parts, 0) || isZeroColumn(parts, 4) || isZeroColumn(parts, 8);
        }
        return false;
    }

    private static boolean isZeroColumn(List<String> parts, int base) {
        return isZeroNumericExpr(parts.get(base).trim())
                && isZeroNumericExpr(parts.get(base + 1).trim())
                && isZeroNumericExpr(parts.get(base + 2).trim());
    }

    private static boolean isZeroNumericExpr(String rawExpr) {
        String unwrapped = unwrapCalc(rawExpr);
        Double parsed = parseNumericValue(unwrapped);
        if (parsed != null) {
            return Math.abs(parsed) == 0.0;
        }
        return isZeroSimpleSubtraction(unwrapped);
    }

    private static boolean isZeroSimpleSubtraction(String expr) {
        int split = findBinaryMinusIndex(expr);
        if (split <= 0 || split >= expr.length() - 1) {
            return false;
        }
        Double left = parseNumericValue(expr.substring(0, split).trim());
        Double right = parseNumericValue(expr.substring(split + 1).trim());
        return left != null && right != null && Math.abs(left - right) <= 1e-12;
    }

    private static int findBinaryMinusIndex(String expr) {
        for (int i = 1; i < expr.length() - 1; i++) {
            if (expr.charAt(i) == '-') {
                char prev = expr.charAt(i - 1);
                if (prev != 'e' && prev != 'E') {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean exceedsBlurLimit(String val) {
        int[] parenMatch = buildParenMatchTable(val);
        Matcher blurMatcher = BLUR_CALL_PATTERN.matcher(val);
        int cursor = 0;
        while (blurMatcher.find(cursor)) {
            int open = blurMatcher.end() - 1;
            int close = parenMatch[open];
            if (close < 0) {
                cursor = open + 1;
                continue;
            }
            if (blurExprExceedsLimit(val.substring(open + 1, close).trim())) {
                return true;
            }
            cursor = close + 1;
        }
        return false;
    }

    private static boolean blurExprExceedsLimit(String expr) {
        String unwrapped = unwrapCalc(expr);
        Matcher lenMatcher = CSS_LENGTH_TOKEN_PATTERN.matcher(unwrapped);
        double maxPx = 0.0;
        double sumPx = 0.0;
        int count = 0;
        while (lenMatcher.find()) {
            double px = toCssPixels(Double.parseDouble(lenMatcher.group(1)), lenMatcher.group(2));
            if (px > maxPx) {
                maxPx = px;
            }
            if (px > 0.0) {
                sumPx += px;
            }
            count++;
        }
        if (maxPx > MAX_BLUR_PX) {
            return true;
        }
        return count > 1 && unwrapped.indexOf('+') >= 0 && sumPx > MAX_BLUR_PX;
    }

    private static double toCssPixels(double value, String unit) {
        return switch (unit.toLowerCase(Locale.ROOT)) {
            case "px" -> value;
            case "rem", "em", "pc" -> value * 16.0;
            case "pt" -> value * (96.0 / 72.0);
            case "in" -> value * 96.0;
            case "cm" -> value * (96.0 / 2.54);
            case "mm" -> value * (96.0 / 25.4);
            case "q" -> value * (96.0 / 101.6);
            default -> value;
        };
    }

    private static boolean contains100Vh(String val) {
        Matcher m = VH_VALUE_PATTERN.matcher(val);
        while (m.find()) {
            double parsed = Double.parseDouble(m.group(1));
            if (Math.abs(parsed - 100.0) <= 1e-6) {
                return true;
            }
        }
        return false;
    }

    private static boolean blockHasUnguardedStagger(List<CssDeclaration> decls, boolean hasBothKeyframe) {
        boolean hasNonZeroDelay = false;
        boolean hasFillModeBoth = false;
        boolean shorthandLayerMissingBoth = false;

        for (CssDeclaration decl : decls) {
            String prop = decl.property();
            String val = decl.value();
            if ("animation-delay".equals(prop)) {
                hasNonZeroDelay = hasNonZeroDelayValue(val);
            } else if ("animation-fill-mode".equals(prop)) {
                hasFillModeBoth = allLayersHaveBothFillMode(val);
                if (hasFillModeBoth) {
                    shorthandLayerMissingBoth = false;
                }
            } else if ("animation".equals(prop)) {
                hasNonZeroDelay = shorthandHasNonZeroDelay(val);
                hasFillModeBoth = shorthandAllLayersHaveBoth(val, hasBothKeyframe);
                shorthandLayerMissingBoth = shorthandHasDelayedLayerWithoutBoth(val, hasBothKeyframe);
            }
        }
        return shorthandLayerMissingBoth || (hasNonZeroDelay && !hasFillModeBoth);
    }

    private static boolean allLayersHaveBothFillMode(String val) {
        List<String> layers = splitTopLevel(val, ',');
        if (layers.isEmpty()) {
            return false;
        }
        for (String layer : layers) {
            if (!"both".equalsIgnoreCase(layer.trim())) {
                return false;
            }
        }
        return true;
    }

    private static boolean shorthandHasNonZeroDelay(String shorthandValue) {
        for (String layer : splitTopLevel(shorthandValue, ',')) {
            if (layerHasNonZeroDelay(layer.trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean shorthandAllLayersHaveBoth(String shorthandValue, boolean hasBothKeyframe) {
        List<String> layers = splitTopLevel(shorthandValue, ',');
        if (layers.isEmpty()) {
            return false;
        }
        for (String layer : layers) {
            if (!layerHasFillModeBoth(layer.trim(), hasBothKeyframe)) {
                return false;
            }
        }
        return true;
    }

    private static boolean shorthandHasDelayedLayerWithoutBoth(String shorthandValue, boolean hasBothKeyframe) {
        for (String layer : splitTopLevel(shorthandValue, ',')) {
            String trimmed = layer.trim();
            if (layerHasNonZeroDelay(trimmed) && !layerHasFillModeBoth(trimmed, hasBothKeyframe)) {
                return true;
            }
        }
        return false;
    }

    private static boolean layerHasNonZeroDelay(String layer) {
        int timeSlots = 0;
        for (String token : tokenizeCssLayer(layer)) {
            if (isTimeOrDynamicTimeToken(token)) {
                timeSlots++;
                if (timeSlots == 2 && !isZeroOrResetDelayToken(token)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isTimeOrDynamicTimeToken(String token) {
        if (CSS_TIME_TOKEN_PATTERN.matcher(token).matches()) {
            return true;
        }
        return DYNAMIC_MATH_FUNC_PATTERN.matcher(token).find()
                && (token.toLowerCase(Locale.ROOT).contains("ms") || token.toLowerCase(Locale.ROOT).contains("s"));
    }

    private static boolean layerHasFillModeBoth(String layer, boolean hasBothKeyframe) {
        int bothCount = 0;
        for (String token : tokenizeCssLayer(layer)) {
            if ("both".equalsIgnoreCase(token)) {
                bothCount++;
            }
        }
        return bothCount > (hasBothKeyframe ? 1 : 0);
    }

    private static boolean hasNonZeroDelayValue(String valueList) {
        for (String item : splitTopLevel(valueList, ',')) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty() && !isZeroOrResetDelayToken(trimmed)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isZeroOrResetDelayToken(String token) {
        String unwrapped = unwrapCalc(token.trim()).toLowerCase(Locale.ROOT);
        return RESET_KEYWORDS.contains(unwrapped) || ZERO_TIME_PATTERN.matcher(unwrapped).matches();
    }

    private static @Nullable String extractKeyframeName(String prelude) {
        Matcher m = KEYFRAMES_PRELUDE_PATTERN.matcher(prelude);
        if (!m.find()) {
            return null;
        }
        String rawName = m.group(1) != null ? m.group(1) : (m.group(2) != null ? m.group(2) : m.group(3));
        return rawName == null ? "" : rawName.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isPositiveReducedMotionPrelude(String prelude) {
        Matcher m = MEDIA_PRELUDE_PATTERN.matcher(prelude);
        if (!m.find()) {
            return false;
        }
        String mediaHeader = m.group(1);
        for (String branch : splitTopLevel(mediaHeader, ',')) {
            if (isPositiveReducedMotionBranch(branch)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPositiveReducedMotionBranch(String branch) {
        if (!REDUCED_MOTION_FEATURE_PATTERN.matcher(branch).find()) {
            return false;
        }
        if (BRANCH_STARTS_NOT_PATTERN.matcher(branch).find()) {
            return false;
        }
        return !DIRECT_NOT_REDUCED_PATTERN.matcher(branch).find();
    }

    private static boolean isNonIdentitySpatialDeclaration(CssDeclaration decl) {
        String prop = decl.property();
        String val = decl.value();
        if (STANDALONE_SPATIAL_PROPERTIES.contains(prop)) {
            return !isIdentityStandaloneSpatialProperty(prop, val.toLowerCase(Locale.ROOT));
        }
        return containsNonIdentitySpatialFunc(val);
    }

    private static boolean containsNonIdentitySpatialFunc(String val) {
        int[] parenMatch = buildParenMatchTable(val);
        Matcher funcMatcher = SPATIAL_FUNC_CALL_PATTERN.matcher(val);
        int cursor = 0;
        while (funcMatcher.find(cursor)) {
            int open = funcMatcher.end() - 1;
            int close = parenMatch[open];
            if (close < 0) {
                cursor = open + 1;
                continue;
            }
            String fnName = funcMatcher.group(1).toLowerCase(Locale.ROOT);
            String args = val.substring(open + 1, close);
            if (!isIdentityTransformCall(fnName, args)) {
                return true;
            }
            cursor = close + 1;
        }
        return false;
    }

    private static boolean isIdentityTransformCall(String fnName, String rawArgs) {
        List<String> parts = splitTopLevel(rawArgs, ',');
        if (parts.isEmpty()) {
            return false;
        }
        if (fnName.startsWith("scale")) {
            return allPartsMatchOne(parts);
        }
        if ("rotate3d".equals(fnName)) {
            return parts.size() == 4 && isZeroAngleOrLength(parts.get(3).trim());
        }
        if (fnName.startsWith("translate") || fnName.startsWith("rotate") || fnName.startsWith("skew")) {
            return allPartsMatchZeroAngleOrLength(parts);
        }
        return isIdentityMatrix(fnName, parts);
    }

    private static boolean isIdentityMatrix(String fnName, List<String> parts) {
        if ("matrix".equals(fnName) && parts.size() == 6) {
            return isOneNumeric(parts.get(0)) && isZeroNumericExpr(parts.get(1).trim())
                    && isZeroNumericExpr(parts.get(2).trim()) && isOneNumeric(parts.get(3))
                    && isZeroNumericExpr(parts.get(4).trim()) && isZeroNumericExpr(parts.get(5).trim());
        }
        if ("matrix3d".equals(fnName) && parts.size() == 16) {
            for (int i = 0; i < 16; i++) {
                boolean diag = (i % 5) == 0;
                if (diag ? !isOneNumeric(parts.get(i)) : !isZeroNumericExpr(parts.get(i).trim())) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean isIdentityStandaloneSpatialProperty(String prop, String val) {
        if (RESET_KEYWORDS.contains(val)) {
            return true;
        }
        if (val.isEmpty()) {
            return false;
        }
        List<String> tokens = Arrays.asList(val.split("\\s+", -1));
        if ("scale".equals(prop)) {
            return allPartsMatchOne(tokens);
        }
        if ("translate".equals(prop) || "rotate".equals(prop)) {
            return allPartsMatchZeroAngleOrLength(tokens);
        }
        return false;
    }

    private static boolean allPartsMatchOne(List<String> parts) {
        for (String part : parts) {
            if (!isOneNumeric(part)) {
                return false;
            }
        }
        return true;
    }

    private static boolean allPartsMatchZeroAngleOrLength(List<String> parts) {
        for (String part : parts) {
            if (!isZeroAngleOrLength(part.trim())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isOneNumeric(String raw) {
        Double parsed = parseNumericValue(unwrapCalc(raw.trim()));
        return parsed != null && Math.abs(parsed - 1.0) <= 1e-12;
    }

    private static @Nullable Double parseNumericValue(String expr) {
        if (expr.isEmpty()) {
            return null;
        }
        boolean isPercent = expr.charAt(expr.length() - 1) == '%';
        String numPart = isPercent ? expr.substring(0, expr.length() - 1) : expr;
        if (!isDecimalLiteral(numPart)) {
            return null;
        }
        double val = Double.parseDouble(numPart);
        if (!Double.isFinite(val)) {
            return null;
        }
        return isPercent ? val / 100.0 : val;
    }

    private static boolean isDecimalLiteral(String s) {
        int len = s.length();
        int i = skipOptionalSign(s, 0);
        int intEnd = skipAsciiDigits(s, i);
        boolean hasIntDigits = intEnd > i;
        i = intEnd;
        boolean hasFracDigits = false;
        if (i < len && s.charAt(i) == '.') {
            int fracStart = i + 1;
            int fracEnd = skipAsciiDigits(s, fracStart);
            hasFracDigits = fracEnd > fracStart;
            i = fracEnd;
        }
        if (!hasIntDigits && !hasFracDigits) {
            return false;
        }
        return i == len || isExponentSuffix(s, i);
    }

    private static int skipOptionalSign(String s, int index) {
        if (index < s.length() && (s.charAt(index) == '+' || s.charAt(index) == '-')) {
            return index + 1;
        }
        return index;
    }

    private static int skipAsciiDigits(String s, int index) {
        int i = index;
        int len = s.length();
        while (i < len && isAsciiDigit(s.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isExponentSuffix(String s, int index) {
        char c = s.charAt(index);
        if (c != 'e' && c != 'E') {
            return false;
        }
        int expStart = skipOptionalSign(s, index + 1);
        int expEnd = skipAsciiDigits(s, expStart);
        return expEnd > expStart && expEnd == s.length();
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isZeroAngleOrLength(String raw) {
        return ZERO_LENGTH_OR_ANGLE_PATTERN.matcher(unwrapCalc(raw)).matches();
    }

    private static boolean referencesAnyKeyframe(String val, Set<String> names) {
        if (names.isEmpty()) {
            return false;
        }
        Matcher ident = CSS_IDENT_PATTERN.matcher(val);
        while (ident.find()) {
            if (names.contains(ident.group().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static int[] buildParenMatchTable(String s) {
        int len = s.length();
        int[] match = new int[len];
        Arrays.fill(match, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c == '(') {
                stack.push(i);
            } else if (c == ')') {
                if (!stack.isEmpty()) {
                    match[stack.pop()] = i;
                }
            } else if (c == ';' || c == '{' || c == '}') {
                stack.clear();
            }
        }
        return match;
    }

    private static List<String> splitTopLevel(String input, char delimiter) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        int len = input.length();
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && depth > 0) {
                depth--;
            } else if (c == delimiter && depth == 0) {
                out.add(input.substring(start, i));
                start = i + 1;
            }
        }
        out.add(input.substring(start));
        return out;
    }

    private static List<String> tokenizeCssLayer(String layer) {
        List<String> tokens = new ArrayList<>();
        int depth = 0;
        int start = -1;
        int len = layer.length();
        for (int i = 0; i < len; i++) {
            char c = layer.charAt(i);
            if (Character.isWhitespace(c) && depth == 0) {
                if (start >= 0) {
                    tokens.add(layer.substring(start, i));
                    start = -1;
                }
            } else {
                if (start < 0) {
                    start = i;
                }
                depth = updateParenDepth(depth, c);
            }
        }
        if (start >= 0) {
            tokens.add(layer.substring(start));
        }
        return tokens;
    }

    private static int updateParenDepth(int depth, char c) {
        if (c == '(') {
            return depth + 1;
        }
        if (c == ')' && depth > 0) {
            return depth - 1;
        }
        return depth;
    }

    private static String stripFunctionCalls(String layer) {
        StringBuilder out = new StringBuilder(layer.length());
        int depth = 0;
        int len = layer.length();
        for (int i = 0; i < len; i++) {
            char c = layer.charAt(i);
            if (c == '(') {
                trimTrailingFunctionName(out);
                depth++;
                out.append(' ');
            } else if (c == ')' && depth > 0) {
                depth--;
            } else if (depth == 0) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static void trimTrailingFunctionName(StringBuilder out) {
        int i = out.length() - 1;
        while (i >= 0 && isIdentChar(out.charAt(i))) {
            i--;
        }
        out.setLength(i + 1);
    }

    private static boolean isIdentChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '-' || c == '_';
    }

    private static String unwrapCalc(String expr) {
        int start = 0;
        int end = expr.length();
        while (end - start >= 6
                && expr.regionMatches(true, start, "calc(", 0, 5)
                && expr.charAt(end - 1) == ')') {
            start += 5;
            end--;
            while (start < end && Character.isWhitespace(expr.charAt(start))) {
                start++;
            }
            while (end > start && Character.isWhitespace(expr.charAt(end - 1))) {
                end--;
            }
        }
        return expr.substring(start, end);
    }

    private static String sanitizeCssCommentsAndStrings(String css) {
        int len = css.length();
        StringBuilder out = new StringBuilder(len);
        int lastColon = -1;
        int i = 0;
        while (i < len) {
            char c = css.charAt(i);
            if (c == '"' || c == '\'') {
                boolean preserveQuotedIdent = isQuotedKeyframeReferenceContext(out, lastColon);
                i = consumeCssStringLiteral(css, i, c, preserveQuotedIdent, out);
            } else if (c == '/' && i + 1 < len && css.charAt(i + 1) == '*') {
                int end = css.indexOf("*/", i + 2);
                if (end < 0) {
                    break;
                }
                out.append(' ');
                i = end + 2;
            } else {
                lastColon = updateLastColonIndex(c, out.length(), lastColon);
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static int updateLastColonIndex(char c, int outPos, int currentLastColon) {
        if (c == ':') {
            return outPos;
        }
        if (c == ';' || c == '{' || c == '}') {
            return -1;
        }
        return currentLastColon;
    }

    private static boolean isQuotedKeyframeReferenceContext(StringBuilder out, int lastColon) {
        if (endsWithKeyframesKeyword(out)) {
            return true;
        }
        if (lastColon < 0) {
            return false;
        }
        String prop = stripVendorPrefix(extractTrailingIdentBefore(out, lastColon).toLowerCase(Locale.ROOT));
        return "animation".equals(prop) || "animation-name".equals(prop);
    }

    private static String extractTrailingIdentBefore(StringBuilder out, int limit) {
        int end = limit;
        int wsFloor = Math.max(0, limit - 64);
        while (end > wsFloor && Character.isWhitespace(out.charAt(end - 1))) {
            end--;
        }
        int start = end;
        int maxScan = Math.max(0, end - 32);
        while (start > maxScan && isIdentChar(out.charAt(start - 1))) {
            start--;
        }
        return out.substring(start, end);
    }

    private static boolean endsWithKeyframesKeyword(StringBuilder out) {
        int end = out.length();
        int wsFloor = Math.max(0, end - 64);
        while (end > wsFloor && Character.isWhitespace(out.charAt(end - 1))) {
            end--;
        }
        int start = end;
        int wordFloor = Math.max(0, end - 24);
        while (start > wordFloor && (isIdentChar(out.charAt(start - 1)) || out.charAt(start - 1) == '@')) {
            start--;
        }
        String word = out.substring(start, end).toLowerCase(Locale.ROOT);
        return "@keyframes".equals(word) || "@-webkit-keyframes".equals(word)
                || "@-moz-keyframes".equals(word) || "@-o-keyframes".equals(word);
    }

    private static int consumeCssStringLiteral(
            String css,
            int startIndex,
            char quote,
            boolean preserveSafeIdent,
            StringBuilder out
    ) {
        out.append(quote);
        StringBuilder inner = preserveSafeIdent ? new StringBuilder() : null;
        int len = css.length();
        int i = startIndex + 1;
        while (i < len) {
            char ch = css.charAt(i);
            if (ch == '\\' && i + 1 < len) {
                i += 2;
            } else if (ch == quote) {
                appendSanitizedStringBody(inner, out, quote);
                return i + 1;
            } else {
                if (inner != null && isSafeDecodedCssChar(ch)) {
                    inner.append(ch);
                }
                i++;
            }
        }
        appendSanitizedStringBody(inner, out, quote);
        return len;
    }

    private static void appendSanitizedStringBody(@Nullable StringBuilder inner, StringBuilder out, char quote) {
        if (inner != null && inner.length() > 0) {
            out.append(inner);
        } else {
            out.append(' ');
        }
        out.append(quote);
    }

    private static String decodeCssHexEscapes(String css) {
        if (css.indexOf('\\') < 0) {
            return css;
        }
        int len = css.length();
        StringBuilder out = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            char c = css.charAt(i);
            if (c == '\\' && i + 1 < len) {
                i = decodeSingleCssEscape(css, i, out);
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static int decodeSingleCssEscape(String css, int slashIndex, StringBuilder out) {
        int len = css.length();
        int j = slashIndex + 1;
        int hexEnd = j;
        while (hexEnd < len && hexEnd - j < 6 && isHexDigit(css.charAt(hexEnd))) {
            hexEnd++;
        }
        if (hexEnd > j) {
            int cp = Integer.parseInt(css.substring(j, hexEnd), 16);
            if (isSafeDecodedCssChar(cp)) {
                out.appendCodePoint(cp);
            }
            if (hexEnd < len && isCssEscapeSpace(css.charAt(hexEnd))) {
                return hexEnd + 1;
            }
            return hexEnd;
        }
        char escaped = css.charAt(j);
        if (isSafeDecodedCssChar(escaped)) {
            out.append(escaped);
        }
        return j + 1;
    }

    private static boolean isSafeDecodedCssChar(int cp) {
        return (cp >= 'a' && cp <= 'z')
                || (cp >= 'A' && cp <= 'Z')
                || (cp >= '0' && cp <= '9')
                || cp == '-' || cp == '_' || cp == '%';
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isCssEscapeSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
    }

    private static void auditClsAndAccessibility(MotionSpanTelemetry telemetry, List<String> violations) {
        if (!Double.isFinite(telemetry.clsDuringScroll()) || telemetry.clsDuringScroll() != 0.0) {
            violations.add("CLS_DURING_SCROLL_FORBIDDEN");
        }
        if (!Double.isFinite(telemetry.clsAfterTap())
                || !Double.isFinite(telemetry.tapToShiftMs())
                || (telemetry.clsAfterTap() > 0.0 && telemetry.tapToShiftMs() > TAP_CLS_WINDOW_MS)) {
            violations.add("CLS_OUTSIDE_500MS_TAP_WINDOW");
        }
        if (!telemetry.reducedMotionUserRespected()) {
            violations.add("REDUCED_MOTION_NOT_RESPECTED");
        }
        if (!Double.isFinite(telemetry.flashHz()) || telemetry.flashHz() > WCAG_MAX_FLASH_HZ) {
            violations.add("WCAG_2_3_1_FLASH_HZ_EXCEEDED");
        }
    }
}
