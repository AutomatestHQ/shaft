package com.shaft.mcp.motion;

import com.shaft.mcp.motion.UiMotionPhysicsAnd12PrinciplesOracle.AuditResult;
import com.shaft.mcp.motion.UiMotionPhysicsAnd12PrinciplesOracle.MotionSpanTelemetry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 5 Surefire runner exercising {@link UiMotionPhysicsAnd12PrinciplesOracleTest}
 * alongside exhaustive boundary, physics, CSS parser, ReDoS/DoS, security, and WCAG 2.3.x tests.
 */
final class UiMotionPhysicsAnd12PrinciplesOracleJUnitTest {

    @Test
    void runsPureJdkStandaloneSuite() {
        assertDoesNotThrow(() -> UiMotionPhysicsAnd12PrinciplesOracleTest.main(new String[0]));
    }

    @Test
    void evaluatesAnalyticSpringEdgeCasesAndRejectsInvalidParameters() {
        assertEquals(0.0, UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(-0.5, 100.0, 20.0, 1.0, 4.0));
        assertEquals(0.0, UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.0, 100.0, 20.0, 1.0, 4.0));

        // Critically damped exact formula check at t = 0.1s (omega0 = 10, zeta = 1, v0 = 0)
        double critical = UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, 100.0, 20.0, 1.0, 0.0);
        double expectedCritical = -Math.expm1(-1.0) - Math.exp(-1.0);
        assertEquals(expectedCritical, critical, 1e-12);

        // Overflow-safe zeta at extreme equal scale (k=1e308, c=1e308, m=1e308 => omega0=1, zeta=0.5)
        double hugeBalanced = UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(
                20.0, 1e308, 1e308, 1e308, 0.0);
        double normalBalanced = UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(
                20.0, 1.0, 1.0, 1.0, 0.0);
        assertEquals(normalBalanced, hugeBalanced, 1e-12);

        // Extreme overdamped cancellation-free expm1 check (zeta = 1e16 => x(1) ~= 5e-17)
        double extremeOverdamped = UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(
                1.0, 1.0, 2.0e16, 1.0, 0.0);
        assertEquals(5.0e-17, extremeOverdamped, 1.0e-18);

        // Small-t cancellation-free precision across undamped, underdamped, and critical regimes
        assertEquals(5.0e-17,
                UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(1e-8, 1.0, 0.0, 1.0, 0.0), 1.0e-22);
        assertEquals(5.0e-17,
                UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(1e-8, 1.0, 1.0, 1.0, 0.0), 1.0e-22);
        assertEquals(5.0e-33,
                UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(1e-16, 1.0, 2.0, 1.0, 0.0), 1.0e-38);
        // Very high zeta + tiny t must not overflow zeta*zeta inside the small-t series
        double tinyHighZeta = UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(
                1e-160, 1.0, 2.0e155, 1.0, 0.0);
        assertTrue(Double.isFinite(tinyHighZeta) && tinyHighZeta >= 0.0);

        // Invalid parameters must fail closed
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(Double.NaN, 100.0, 20.0, 1.0, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, Double.POSITIVE_INFINITY, 20.0, 1.0, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, 0.0, 20.0, 1.0, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, 100.0, -0.1, 1.0, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, 100.0, 20.0, 0.0, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, 100.0, 20.0, 1.0, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, 1e308, 1.0, 1e-320, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, 1e308, 1e-320, 1e308, 0.0));
    }

    @Test
    @SuppressWarnings("NullAway")
    void enforcesDefensiveCopyAndNullChecksOnRecordsAndApi() {
        List<String> mutable = new ArrayList<>();
        mutable.add("A");
        AuditResult result = new AuditResult(false, mutable);
        mutable.add("B");
        assertEquals(List.of("A"), result.violations());
        assertThrows(UnsupportedOperationException.class, () -> result.violations().add("C"));
        assertThrows(NullPointerException.class, () -> new AuditResult(true, null));
        assertThrows(NullPointerException.class, () -> UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(null));
    }

    @Test
    void failsClosedOnNonFiniteAndNegativeTelemetryValues() {
        MotionSpanTelemetry nanSpan = new MotionSpanTelemetry(
                null, -1, Double.NaN, Double.NaN, true,
                Double.NaN, 1.0, true,
                null, false, Double.NaN, Double.NaN, Double.NaN, true, Double.NaN
        );
        AuditResult res = UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(nanSpan);
        assertFalse(res.ok());
        assertTrue(res.violations().contains("INVALID_TELEMETRY_VALUES"));
        assertTrue(res.violations().contains("TEXT_NODE_DEFORMATION_FORBIDDEN"));
        assertTrue(res.violations().contains("VOLUME_CONSERVATION_VIOLATION"));
        assertTrue(res.violations().contains("EXIT_RATIO_OUT_OF_RANGE"));
        assertTrue(res.violations().contains("CLS_DURING_SCROLL_FORBIDDEN"));
        assertTrue(res.violations().contains("CLS_OUTSIDE_500MS_TAP_WINDOW"));
        assertTrue(res.violations().contains("WCAG_2_3_1_FLASH_HZ_EXCEEDED"));

        MotionSpanTelemetry zeroEnterSlowExit = new MotionSpanTelemetry(
                "click", 1, 0.0, 120.0, true,
                -1.0, -1.0, false,
                null, false, 0.0, 0.0, 0.0, true, 0.0
        );
        AuditResult zeroEnterRes = UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(zeroEnterSlowExit);
        assertFalse(zeroEnterRes.ok());
        assertTrue(zeroEnterRes.violations().contains("VOLUME_CONSERVATION_VIOLATION"));
        assertTrue(zeroEnterRes.violations().contains("EXIT_RATIO_OUT_OF_RANGE"));
    }

    @Test
    void auditsKeyboardHighFreqVolumeAndBoundaryExitRatios() {
        MotionSpanTelemetry validKeyboard = new MotionSpanTelemetry(
                " keyboard ", 5, 0.0, 0.0, false,
                1.0, 1.0, true,
                "transition: opacity 0ms linear;",
                false, 0.0, 0.0, 0.0, true, 0.0
        );
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(validKeyboard).ok());

        MotionSpanTelemetry highFreqNonZero = new MotionSpanTelemetry(
                "click", 30, 0.0, 50.0, true,
                1.0, 1.0, false,
                "", false, 0.0, 0.0, 0.0, true, 0.0
        );
        AuditResult hfRes = UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(highFreqNonZero);
        assertFalse(hfRes.ok());
        assertTrue(hfRes.violations().contains("ZERO_MS_REQUIRED_FOR_KEYBOARD_OR_HIGH_FREQ"));

        // Exact volume boundaries (1.04 and 0.96) and exit ratio bounds (0.70 and 0.80) pass
        MotionSpanTelemetry lowBound = new MotionSpanTelemetry(
                "click", 10, 200.0, 140.0, true,
                1.0, 0.96, false, "", false, 0.0, 0.0, 0.0, true, 0.0);
        MotionSpanTelemetry highBound = new MotionSpanTelemetry(
                "click", 10, 200.0, 160.0, true,
                1.0, 1.04, false, "", false, 0.0, 0.0, 0.0, true, 0.0);
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(lowBound).ok());
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(highBound).ok());

        // Symmetric slow exit (ratio = 1.0) fails
        MotionSpanTelemetry symmetricExit = new MotionSpanTelemetry(
                "click", 10, 200.0, 200.0, true,
                1.0, 1.0, false, "", false, 0.0, 0.0, 0.0, true, 0.0);
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(symmetricExit)
                .violations().contains("EXIT_RATIO_OUT_OF_RANGE"));
    }

    @Test
    void resistsStringCommentBraceEscapeImplicitTransitionAndNumericBypasses() {
        // String containing "/*" must NOT hide following CSS violations
        String fakeCommentBypass = ".a::before { content: \"/*\"; } "
                + ".b { transition: all 200ms ease-in; transform: scale(0); filter: blur(50px); height: 100vh; } "
                + "@media (prefers-reduced-motion: reduce) { .b { transform: translateY(20px); } } "
                + ".c::after { content: \"*/\"; }";
        AuditResult res = auditWithCss(fakeCommentBypass, true);
        assertFalse(res.ok());
        assertTrue(res.violations().contains("FORBIDDEN_TRANSITION_ALL"));
        assertTrue(res.violations().contains("FORBIDDEN_EASE_IN"));
        assertTrue(res.violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(res.violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(res.violations().contains("FORBIDDEN_MOBILE_100VH"));
        assertTrue(res.violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));

        // Implicit transition-property: all in transition shorthand
        assertTrue(auditWithCss(".card { transition: 200ms ease-out; }", false)
                .violations().contains("FORBIDDEN_TRANSITION_ALL"));
        assertTrue(auditWithCss(".card { transition: 0.2s; }", false)
                .violations().contains("FORBIDDEN_TRANSITION_ALL"));
        assertTrue(auditWithCss(".card { transition: none; }", false).ok());

        // Quoted @keyframes names must NOT bypass layout-thrash or reduced-motion tracking
        assertTrue(auditWithCss("@keyframes \"expand\" { from { width: 0; } to { width: 200px; } }", false)
                .violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        String quotedReducedMotion = "@keyframes \"slide\" { to { transform: translateY(40px); } } "
                + "@media (prefers-reduced-motion: reduce) { .c { animation: 300ms \"slide\"; } }";
        assertTrue(auditWithCss(quotedReducedMotion, false)
                .violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));

        // String containing "}" or escaped quote must NOT terminate @keyframes or @media prematurely
        String keyframeBraceBypass = "@keyframes expand { from { --x: \"}\"; --q: \"\\\"\"; opacity: 0; } to { width: 200px; } }";
        assertTrue(auditWithCss(keyframeBraceBypass, false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));

        String mediaBraceBypass = "@media (prefers-reduced-motion: reduce) { .a::before { content: \"}\"; } .b { transform: translateY(20px); } }";
        assertTrue(auditWithCss(mediaBraceBypass, false).violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));

        // String literal contents and class selector ".ease-in" must NOT cause false positives
        String harmlessContent = ".ease-in::before { content: \"transition: all; ease-in; scale(0); blur(99px); 100vh; width: 100px;\"; opacity: 1; }";
        assertTrue(auditWithCss(harmlessContent, true).ok());

        // Vendor prefixes, CSS hex escapes, logical layout props, L2 scale, matrix(0), blur math, and numeric 100vh
        assertTrue(auditWithCss("-webkit-transition: all 200ms;", false).violations().contains("FORBIDDEN_TRANSITION_ALL"));
        assertTrue(auditWithCss("-webkit-transition: \\77 idth 200ms;", false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        assertTrue(auditWithCss("transition: border-top-width 200ms;", false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        assertTrue(auditWithCss("transition: inset 200ms;", false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        assertTrue(auditWithCss("transition: margin-inline 200ms;", false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        assertTrue(auditWithCss("transition: row-gap 200ms;", false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        assertTrue(auditWithCss("transition: flex-basis 200ms;", false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        assertTrue(auditWithCss("transform: scale(0%);", false).violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("transform: scale(0e0);", false).violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("transform: scale(calc(0));", false).violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("transform: scale(calc(1 - 1));", false).violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("transform: matrix(0, 0, 0, 0, 0, 0);", false).violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("scale: 1 0;", false).violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("filter: blur(2rem);", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(auditWithCss("filter: blur(2.5e1px);", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(auditWithCss("filter: blur(calc(20pt));", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(auditWithCss("filter: blur(calc(15px + 15px));", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(auditWithCss("filter: blur(max(0px, 50px));", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(auditWithCss("filter: blur(1in);", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(auditWithCss("height: 1e2vh;", true).violations().contains("FORBIDDEN_MOBILE_100VH"));
        assertTrue(auditWithCss("height: 10e1vh;", true).violations().contains("FORBIDDEN_MOBILE_100VH"));
        assertTrue(auditWithCss("height: 0100vh;", true).violations().contains("FORBIDDEN_MOBILE_100VH"));
        assertTrue(auditWithCss("height: 1000e-1vh;", true).violations().contains("FORBIDDEN_MOBILE_100VH"));
    }

    @Test
    void enforcesPerBlockCascadeStaggerNestingAndReducedMotionMediaSemantics() {
        // Global fill-mode: both on unrelated selector, cascade reset, and multi-layer mismatch
        assertTrue(auditWithCss(".unrelated { animation-fill-mode: both; } .stagger-child { animation-delay: 60ms; }", false)
                .violations().contains("STAGGER_MISSING_FILL_MODE_BOTH"));
        assertTrue(auditWithCss(".item { animation-fill-mode: both; animation-delay: 50ms; animation-fill-mode: none; }", false)
                .violations().contains("STAGGER_MISSING_FILL_MODE_BOTH"));
        assertTrue(auditWithCss(".item { animation-fill-mode: both; animation: fadeIn 200ms ease-out 50ms; }", false)
                .violations().contains("STAGGER_MISSING_FILL_MODE_BOTH"));
        assertTrue(auditWithCss(".item { animation: fadeIn 200ms ease-out 50ms both, slideIn 200ms ease-out 50ms none; }", false)
                .violations().contains("STAGGER_MISSING_FILL_MODE_BOTH"));
        assertTrue(auditWithCss(".item { animation: fadeIn 200ms calc(50ms); }", false)
                .violations().contains("STAGGER_MISSING_FILL_MODE_BOTH"));

        // CSS nesting preserves parent direct animation-delay
        assertTrue(auditWithCss(".parent { animation-delay: 50ms; &:hover { opacity: 0.9; } }", false)
                .violations().contains("STAGGER_MISSING_FILL_MODE_BOTH"));
        assertTrue(auditWithCss(".parent { animation-delay: 50ms; .child { animation-fill-mode: both; } }", false)
                .violations().contains("STAGGER_MISSING_FILL_MODE_BOTH"));

        // Reset keywords and calc(0ms) must NOT falsely trigger stagger violation
        assertTrue(auditWithCss(".item { animation-delay: initial; }", false).ok());
        assertTrue(auditWithCss(".item { animation-delay: unset; }", false).ok());
        assertTrue(auditWithCss(".item { animation-delay: calc(0ms); }", false).ok());

        // @keyframes named "both" must NOT spoof fill-mode: both
        String keyframeNamedBoth = "@keyframes both { from { opacity: 0; } to { opacity: 1; } } "
                + ".item { animation: both 200ms ease-out; animation-delay: 50ms; }";
        assertTrue(auditWithCss(keyframeNamedBoth, false).violations().contains("STAGGER_MISSING_FILL_MODE_BOTH"));

        // Comma-separated and compound @media reduced-motion queries
        assertTrue(auditWithCss("@media not print, (prefers-reduced-motion: reduce) { .card { transform: translateY(20px); } }", false)
                .violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));
        assertTrue(auditWithCss("@media (not color) and (prefers-reduced-motion: reduce) { .card { transform: translateY(20px); } }", false)
                .violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));

        // Negated reduced-motion queries allow spatial motion without false positives
        assertTrue(auditWithCss("@media not all and (prefers-reduced-motion: reduce) { .card { transform: translateY(16px); } }", false).ok());
        assertTrue(auditWithCss("@media (not (prefers-reduced-motion: reduce)) { .card { translate: 0 16px; } }", false).ok());

        // Benign identity resets with !important, identity matrix, rotate3d(0deg), and time-unit keyframe name "s"
        String benignReset = "@keyframes s { from { transform: translateY(10px); } to { transform: translateY(0); } } "
                + "@media (prefers-reduced-motion: reduce) { "
                + ".card { transform: translateY(0) scale(1) matrix(1, 0, 0, 1, 0, 0) rotate3d(0, 0, 1, 0deg); "
                + "translate: none !important; scale: 1 !important; rotate: 0deg !important; animation: fade 1s; } }";
        AuditResult benignRes = auditWithCss(benignReset, false);
        assertTrue(benignRes.ok(), () -> "Expected benign resets to pass, got " + benignRes.violations());

        // Indirect spatial @keyframes and standalone spatial property inside reduced-motion media are caught
        String indirectSpatial = "@keyframes slide { from { transform: translateY(30px); } to { transform: translateY(0); } } "
                + "@media (prefers-reduced-motion: reduce) { .card { animation: slide 300ms; } }";
        assertTrue(auditWithCss(indirectSpatial, false).violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));
        assertTrue(auditWithCss("@media (prefers-reduced-motion: reduce) { .card { rotate: 45deg; } }", false)
                .violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));
    }

    @Test
    void runsStrictlyLinearTimeUnder64KiBAdversarialDosAndStackStressPayloads() {
        List<String> payloads = List.of(
                "{".repeat(20_000),
                "a{".repeat(15_000),
                "@media{".repeat(9_362),
                "@media(prefers-reduced-motion:reduce){".repeat(1_724),
                "@keyframes a{".repeat(5_041),
                "transition: a ".repeat(4_680),
                "animation-delay: 50ms; " + "animation: ".repeat(5_955),
                "scale(".repeat(10_922),
                "blur(".repeat(13_107),
                "scale(,".repeat(6_000) + ")".repeat(6_000),
                "scale(" + "calc(".repeat(10_000) + "0" + ")".repeat(10_000) + ")",
                "a".repeat(30_000) + "\"\"".repeat(15_000)
        );
        long startNanos = System.nanoTime();
        for (String payload : payloads) {
            assertTrue(payload.length() <= UiMotionPhysicsAnd12PrinciplesOracle.MAX_CSS_SNIPPET_CHARS);
            AuditResult res = auditWithCss(payload, true);
            assertFalse(res.violations().contains("CSS_SNIPPET_TOO_LARGE"));
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertTrue(elapsedMs < 1500L, () -> "Expected linear-time parsing < 1500ms, took " + elapsedMs + "ms");

        String hugeCss = "a".repeat(UiMotionPhysicsAnd12PrinciplesOracle.MAX_CSS_SNIPPET_CHARS + 1);
        AuditResult hugeRes = auditWithCss(hugeCss, false);
        assertFalse(hugeRes.ok());
        assertTrue(hugeRes.violations().contains("CSS_SNIPPET_TOO_LARGE"));
    }

    @Test
    void detectsCleanCssAndStaggerScheduleBoundaries() {
        String cleanCss = "/* transition: all; ease-in; blur(99px); */ "
                + "@keyframes fadeSlide { from { opacity: 0; transform: scale(0.95); } "
                + "to { opacity: 1; transform: scale(1.0); } } "
                + ".chip { animation-delay: 50ms; animation-fill-mode: both; filter: blur(4px); } "
                + "@media (prefers-reduced-motion: reduce) { .chip { animation: none; transition: opacity 120ms; } }";
        AuditResult cleanRes = auditWithCss(cleanCss, true);
        assertTrue(cleanRes.ok(), () -> "Expected clean CSS to pass, got " + cleanRes.violations());

        assertTrue(auditWithCss(".item { animation: pop 200ms ease-out 45ms both; }", false).ok());
        assertTrue(auditWithCss(".item { animation-delay: 0ms; }", false).ok());
        assertFalse(auditWithCss("transform: scale(0.05) scale(10);", false).violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertFalse(auditWithCss("min-height: 100vh;", false).violations().contains("FORBIDDEN_MOBILE_100VH"));
        assertTrue(auditWithCss("/* unclosed comment transition: all;", false).ok());

        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(0, 0.0, false).ok());
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(1, 0.0, false).ok());
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(4, 40.0, true).ok());
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(6, 70.0, true).ok());

        AuditResult negativeCount = UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(-1, 50.0, true);
        assertFalse(negativeCount.ok());
        assertTrue(negativeCount.violations().contains("INVALID_STAGGER_PARAMETERS"));

        AuditResult nanStep = UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(3, Double.NaN, true);
        assertFalse(nanStep.ok());
        assertTrue(nanStep.violations().contains("INVALID_STAGGER_PARAMETERS"));

        AuditResult tooSlow = UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(4, 80.0, true);
        assertFalse(tooSlow.ok());
        assertTrue(tooSlow.violations().contains("STAGGER_STEP_OUT_OF_RANGE"));
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(3, -5.0, true)
                .violations().contains("INVALID_STAGGER_PARAMETERS"));
    }

    @Test
    void coversMatrix3dUnitsVendorPrefixesEscapesAndBranchBoundaries() {
        // Matrix3d zero-scale detection across columns 0, 4, 8 and non-singular pass
        assertTrue(auditWithCss("transform: matrix3d(0,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1);", false)
                .violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("transform: matrix3d(1,0,0,0, 0,0,0,0, 0,0,1,0, 0,0,0,1);", false)
                .violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("transform: matrix3d(1,0,0,0, 0,1,0,0, 0,0,0,0, 0,0,0,1);", false)
                .violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("transform: matrix3d(1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1);", false).ok());
        assertTrue(auditWithCss("transform: matrix(1, 0, 0, 0, 0, 0);", false)
                .violations().contains("FORBIDDEN_SCALE_ZERO"));
        assertTrue(auditWithCss("transform: matrix(1, 0);", false).ok());

        // Identity vs non-identity matrix3d and offset-path under reduced-motion
        assertTrue(auditWithCss("@media (prefers-reduced-motion: reduce) { .c { transform: matrix3d(1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1); } }", false).ok());
        assertTrue(auditWithCss("@media (prefers-reduced-motion: reduce) { .c { transform: matrix3d(1,0,0,0, 0,1,0,0, 0,0,1,0, 10,0,0,1); } }", false)
                .violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));
        assertTrue(auditWithCss("@media (prefers-reduced-motion: reduce) { .c { offset-path: path('M0,0 L10,10'); } }", false)
                .violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));
        assertTrue(auditWithCss("@keyframes slide { to { transform: translateX(10px); } } "
                + "@media (prefers-reduced-motion: reduce) { .c { animation-name: slide; } }", false)
                .violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN"));

        // Blur units cm, mm, q, and calc whitespace / overflow handling
        assertTrue(auditWithCss("filter: blur(1cm);", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(auditWithCss("filter: blur(10mm);", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(auditWithCss("filter: blur(30q);", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));
        assertTrue(auditWithCss("filter: blur(calc( 4px ));", false).ok());
        assertTrue(auditWithCss("filter: blur(1e400px);", false).violations().contains("FORBIDDEN_BLUR_OVER_20PX"));

        // Vendor prefixes -moz- and -o-, cubic-bezier(), empty transition layers, and transition-property
        assertTrue(auditWithCss("-moz-transition: all 200ms;", false).violations().contains("FORBIDDEN_TRANSITION_ALL"));
        assertTrue(auditWithCss("-o-transition-property: width;", false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        assertTrue(auditWithCss("transition: transform 200ms cubic-bezier(0.32, 0.72, 0, 1), ;", false).ok());

        // Non-hex escape, hex escape without space, unclosed string, unmatched brace, unclosed parens
        assertTrue(auditWithCss("transition: \\width 200ms;", false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        assertTrue(auditWithCss("transition: \\000077idth 200ms;", false).violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY"));
        assertTrue(auditWithCss(".a { content: \"unclosed; } }}", false).ok());
        assertTrue(auditWithCss("transform: scale(1) scale(calc(2 - 1)) scale(+1) scale(abc) scale(1e400) scale(;", false).ok());
        assertTrue(auditWithCss("filter: blur(4px) blur(;", false).ok());

        // Individual invalid telemetry fields & spring NaN parameter branches
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, 100.0, Double.NaN, 1.0, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.1, 100.0, 10.0, Double.NaN, 0.0));
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(new MotionSpanTelemetry(
                "click", 1, -1.0, 150.0, true, 1.0, 1.0, false, null, false, 0.0, 0.0, 0.0, true, 0.0))
                .violations().contains("INVALID_TELEMETRY_VALUES"));
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(new MotionSpanTelemetry(
                "click", 1, 200.0, -1.0, true, 1.0, 1.0, false, null, false, 0.0, 0.0, 0.0, true, 0.0))
                .violations().contains("INVALID_TELEMETRY_VALUES"));
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(new MotionSpanTelemetry(
                "click", 1, 200.0, 150.0, true, 1.0, Double.NaN, true, null, false, 0.0, 0.0, 0.0, true, 0.0))
                .violations().contains("TEXT_NODE_DEFORMATION_FORBIDDEN"));
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(new MotionSpanTelemetry(
                "click", 1, 200.0, 150.0, true, 1.0, 1.0, false, null, false, -0.1, 0.0, 0.0, true, 0.0))
                .violations().contains("INVALID_TELEMETRY_VALUES"));
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(new MotionSpanTelemetry(
                "click", 1, 200.0, 150.0, true, 1.0, 1.0, false, null, false, 0.0, -1.0, 0.0, true, 0.0))
                .violations().contains("INVALID_TELEMETRY_VALUES"));
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(new MotionSpanTelemetry(
                "click", 1, 200.0, 150.0, true, 1.0, 1.0, false, null, false, 0.0, 0.0, -0.1, true, 0.0))
                .violations().contains("INVALID_TELEMETRY_VALUES"));
        assertTrue(UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(new MotionSpanTelemetry(
                "click", 1, 200.0, 150.0, true, 1.0, 1.0, false, null, false, 0.0, 0.0, 0.0, true, -0.1))
                .violations().contains("INVALID_TELEMETRY_VALUES"));
    }

    private static AuditResult auditWithCss(String css, boolean mobile) {
        MotionSpanTelemetry span = new MotionSpanTelemetry(
                "click", 5, 200.0, 150.0, true,
                1.0, 1.0, false,
                css, mobile, 0.0, 0.0, 0.0, true, 0.0
        );
        return UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(span);
    }
}
