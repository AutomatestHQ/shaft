package com.shaft.mcp.motion;

import com.shaft.mcp.motion.OpenUiInteractionAnchorAndA11yOracle.BoundingBox;
import com.shaft.mcp.motion.OpenUiInteractionAnchorAndA11yOracle.InteractionObservation;
import com.shaft.mcp.motion.OpenUiInteractionAnchorAndA11yOracle.OracleVerdict;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Unit test suite for {@link OpenUiInteractionAnchorAndA11yOracle}.
 */
class OpenUiInteractionAnchorAndA11yOracleTest {

    private static final String BRACE_SCOPED_CSS =
            ".card \u007B transition: opacity 200ms \u007D .overlay \u007B pointer-events: all \u007D";
    private static final String INLINE_COMMENT_ALL_CSS =
            ".card \u007B transition: /* comment */ all 200ms \u007D";

    private static final List<BoundingBox> FIXED_NAV = List.of(
            new BoundingBox(0, 0, 1280, 64),
            new BoundingBox(0, 0, 1280, 64),
            new BoundingBox(0, 0.4, 1280, 64),
            new BoundingBox(0, 0, 1280, 64));

    private static final List<BoundingBox> MOVING_SHEET = List.of(
            new BoundingBox(0, 600, 420, 480),
            new BoundingBox(0, 460, 420, 480),
            new BoundingBox(0, 180, 420, 480),
            new BoundingBox(0, 200, 420, 480));

    @Test
    void validCaliberV21WebInteractionPassesAndAllowsCanonicalSapphireAndDarkLink() {
        OracleVerdict verdict = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "swipe", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                240.0, 180.0, 44.0, true, 0.0, true, true,
                "transition: transform 240ms cubic-bezier(0.32, 0.72, 0, 1); color: #005596; "
                        + "border-color: #64748B; --link: #38BDF8; transform: scale(0.97) translateX(0); "
                        + "--token: var(--all); opacity: scale(0.5); width: scale(1.0); scale(10);"));
        Assertions.assertTrue(verdict.passed(), () -> "Expected clean pass: " + verdict.violations());
        Assertions.assertEquals(0.4, verdict.maxAnchorDriftPx(), 1e-6);
        Assertions.assertTrue(verdict.violations().isEmpty());
        Assertions.assertThrows(UnsupportedOperationException.class, () -> verdict.violations().add("MUTATE"));
    }

    @Test
    void anchorDriftExceedingOnePixelReportsFullMaxDriftAcrossMultipleSelectors() {
        List<BoundingBox> driftingNav = List.of(
                new BoundingBox(0, 0, 1280, 64),
                new BoundingBox(0, 6.0, 1280, 64),
                new BoundingBox(0, 12.0, 1280, 64),
                new BoundingBox(0, 0, 1280, 64));
        Map<String, List<BoundingBox>> mixed = new HashMap<>();
        mixed.put("header.nav", driftingNav);
        mixed.put("footer.bar", FIXED_NAV);
        mixed.put("null.boxes", null);
        mixed.put("   ", FIXED_NAV);
        mixed.put(null, FIXED_NAV);
        OracleVerdict drifted = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "drag", mixed, MOVING_SHEET,
                240.0, 180.0, 44.0, true, 0.0, true, true, "transition: opacity 200ms ease-out;"));
        Assertions.assertFalse(drifted.passed());
        Assertions.assertEquals(12.0, drifted.maxAnchorDriftPx(), 1e-6);
        Assertions.assertTrue(drifted.violations().contains("ANCHOR_DRIFT_EXCEEDED:header.nav"));
        Assertions.assertTrue(drifted.violations().contains("ANCHOR_REQUIRES_FOUR_KEYFRAME_PHASES:null.boxes"));
        Assertions.assertTrue(drifted.violations().contains("BLANK_ANCHORED_SELECTOR"));
    }

    @Test
    void staticPreInteractionCaptureDetectedWhenActiveElementDoesNotMove() {
        OracleVerdict dead = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "android", "tap", Map.of("header.nav", FIXED_NAV), FIXED_NAV,
                200.0, 150.0, 48.0, true, 0.0, true, true, "transition: opacity 200ms ease-out;"));
        Assertions.assertFalse(dead.passed());
        Assertions.assertTrue(dead.violations().contains("STATIC_PRE_INTERACTION_CAPTURE_DETECTED"));
    }

    @Test
    void androidHitTargetKeyboardReducedMotionAndForbiddenCssVariantsAreEnforced() {
        String forbiddenLegacyBlue = "#" + "0060A8";
        String forbiddenAlphaHex = "#" + "0060A880";
        OracleVerdict failed = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "android", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                200.0, 150.0, 42.0, false, 90.0, false, false,
                "transition: all 200ms ease; transform: scale(0); color: " + forbiddenLegacyBlue + ";"));
        Assertions.assertFalse(failed.passed());
        Assertions.assertTrue(failed.violations().contains("HIT_TARGET_BELOW_PLATFORM_FLOOR"));
        Assertions.assertTrue(failed.violations().contains("KEYBOARD_A11Y_OR_ZERO_MS_PARITY_FAILED"));
        Assertions.assertTrue(failed.violations().contains("REDUCED_MOTION_TRANSLATION_LEAK"));
        Assertions.assertTrue(failed.violations().contains("FORBIDDEN_TRANSITION_ALL"));
        Assertions.assertTrue(failed.violations().contains("FORBIDDEN_SCALE_ZERO"));
        Assertions.assertTrue(failed.violations().contains("FORBIDDEN_LEGACY_BLUE_HEX"));

        // CSS regex variants: transition-property: all, whitespace, scale(0.0), scaleX(0), #RRGGBBAA
        for (String cssVariant : List.of(
                "transition:\tall 150ms; transform: scale( 0.0 ); color: " + forbiddenAlphaHex + ";",
                "transition-property: all; transform: scaleX(.0); background: #" + "C4162ACC;",
                "transition: opacity 200ms, all 100ms; transform: scale3d(1, 1, 0); color: #" + "526378FF;")) {
            OracleVerdict variantVerdict = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                    "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                    200.0, 150.0, 40.0, true, 0.0, true, true, cssVariant));
            Assertions.assertTrue(variantVerdict.violations().contains("FORBIDDEN_TRANSITION_ALL"), cssVariant);
            Assertions.assertTrue(variantVerdict.violations().contains("FORBIDDEN_SCALE_ZERO"), cssVariant);
            Assertions.assertTrue(variantVerdict.violations().contains("FORBIDDEN_LEGACY_BLUE_HEX"), cssVariant);
        }
    }

    @Test
    void platformHitTargetFloorsMatchSpecIncludingTrimmedAndCaseInsensitive() {
        Assertions.assertEquals(48.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform("android"));
        Assertions.assertEquals(48.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform(" Android "));
        Assertions.assertEquals(44.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform("iOS"));
        Assertions.assertEquals(36.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform("desktop"));
        Assertions.assertEquals(40.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform("web"));
        Assertions.assertEquals(40.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform(null));
    }

    @Test
    void exactBoundariesTimingBudgetsNullElementsAndBoundingBoxBoundsValidated() {
        // Exact boundary passes: drift == 1.0px, activeDelta == 1.01px, settle == 400.0ms, ratio == 0.70 and 0.80
        List<BoundingBox> boundaryNav = List.of(
                new BoundingBox(0, 0, 1280, 64),
                new BoundingBox(0, 1.0, 1280, 64),
                new BoundingBox(0, 0, 1280, 64),
                new BoundingBox(0, 0, 1280, 64));
        List<BoundingBox> boundaryActiveFail = List.of(
                new BoundingBox(0, 0, 100, 100),
                new BoundingBox(0, 0.5, 100, 100),
                new BoundingBox(0, 1.0, 100, 100),
                new BoundingBox(0, 1.0, 100, 100));
        OracleVerdict lowerRatioOk = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", boundaryNav), MOVING_SHEET,
                400.0, 280.0, 40.0, true, 0.0, true, true, ""));
        Assertions.assertTrue(lowerRatioOk.passed(), () -> "Expected 0.70 boundary pass: " + lowerRatioOk.violations());

        OracleVerdict upperRatioOk = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", boundaryNav), MOVING_SHEET,
                400.0, 320.0, 40.0, true, 0.0, true, true, ""));
        Assertions.assertTrue(upperRatioOk.passed(), () -> "Expected 0.80 boundary pass: " + upperRatioOk.violations());

        OracleVerdict exactOnePxMotionFails = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", boundaryNav), boundaryActiveFail,
                200.0, 150.0, 40.0, true, 0.0, true, true, ""));
        Assertions.assertTrue(exactOnePxMotionFails.violations().contains("STATIC_PRE_INTERACTION_CAPTURE_DETECTED"));

        // Missing anchors, wrong active phase count, >400ms settle
        OracleVerdict missing = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Collections.emptyMap(), List.of(FIXED_NAV.get(0)),
                450.0, 340.0, 40.0, true, 0.0, true, true, null));
        Assertions.assertTrue(missing.violations().contains("MISSING_ANCHORED_SELECTORS"));
        Assertions.assertTrue(missing.violations().contains("ACTIVE_TARGET_REQUIRES_FOUR_PHASES"));
        Assertions.assertTrue(missing.violations().contains("SETTLE_DURATION_EXCEEDS_400MS_BUDGET"));

        // Null phase element inside anchor list, Infinity/negative timings, out-of-range asymmetric exit ratio
        List<BoundingBox> withNull = Arrays.asList(FIXED_NAV.get(0), null, FIXED_NAV.get(2), FIXED_NAV.get(3));
        OracleVerdict badRatio = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("nav", withNull), MOVING_SHEET,
                200.0, 190.0, Double.NaN, true, Double.NaN, true, true, "transition:all 120ms ease;"));
        Assertions.assertTrue(badRatio.violations().contains("ANCHOR_REQUIRES_FOUR_KEYFRAME_PHASES:nav"));
        Assertions.assertTrue(badRatio.violations().contains("ASYMMETRIC_EXIT_RATIO_OUT_OF_RANGE"));
        Assertions.assertTrue(badRatio.violations().contains("HIT_TARGET_BELOW_PLATFORM_FLOOR"));
        Assertions.assertTrue(badRatio.violations().contains("KEYBOARD_A11Y_OR_ZERO_MS_PARITY_FAILED"));
        Assertions.assertTrue(badRatio.violations().contains("FORBIDDEN_TRANSITION_ALL"));

        OracleVerdict nonFiniteTiming = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 40.0, true, 0.0, true, true, ""));
        Assertions.assertTrue(nonFiniteTiming.violations().contains("SETTLE_DURATION_EXCEEDS_400MS_BUDGET"));

        OracleVerdict negExit = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                200.0, -10.0, 40.0, true, 0.0, true, true, ""));
        Assertions.assertTrue(negExit.violations().contains("ASYMMETRIC_EXIT_RATIO_OUT_OF_RANGE"));

        // Zero-ms reduced-motion instant settle is valid only with 0ms exit
        OracleVerdict instantOk = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                0.0, 0.0, 40.0, true, 0.0, true, true, ""));
        Assertions.assertTrue(instantOk.passed(), () -> "Expected instant 0ms settle to pass: " + instantOk.violations());

        OracleVerdict instantBadExit = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                0.0, 50.0, 40.0, true, 0.0, true, true, ""));
        Assertions.assertTrue(instantBadExit.violations().contains("ASYMMETRIC_EXIT_RATIO_OUT_OF_RANGE"));

        // BoundingBox and public null-arg guards
        Assertions.assertThrows(IllegalArgumentException.class, () -> new BoundingBox(Double.NaN, 0, 10, 10));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new BoundingBox(0, Double.POSITIVE_INFINITY, 10, 10));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new BoundingBox(0, 0, -1, 10));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new BoundingBox(0, 0, 10, -1));
        assertNullArgumentGuards();
    }

    @Test
    void cssParserEdgeCasesBraceBoundarySignedZeroAndBlockCommentsHandled() {
        OracleVerdict braceScoped = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                200.0, 150.0, 40.0, true, 0.0, true, true, BRACE_SCOPED_CSS));
        Assertions.assertTrue(braceScoped.passed(), () -> "Expected brace-scoped transition to pass: " + braceScoped.violations());

        String commentedForbidden = "/* transition: all 200ms; transform: scale(0); color: #" + "0060A8; */ "
                + "transition: transform 200ms ease-out; transform: scale(-0.5) scale(var(--scale-0)); "
                + "/* unclosed comment transition: all";
        OracleVerdict commentStripped = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                200.0, 150.0, 40.0, true, 0.0, true, true, commentedForbidden));
        Assertions.assertTrue(commentStripped.passed(), () -> "Expected commented violations to be ignored: " + commentStripped.violations());

        OracleVerdict inlineCommentAll = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                200.0, 150.0, 40.0, true, 0.0, true, true, INLINE_COMMENT_ALL_CSS));
        Assertions.assertFalse(inlineCommentAll.passed());
        Assertions.assertTrue(inlineCommentAll.violations().contains("FORBIDDEN_TRANSITION_ALL"));

        for (String signedZeroCss : List.of(
                "transform: scale(-0);",
                "transform: scale(-0.0);",
                "transform: scaleY(-.0);",
                "transform: scale3d(1, +0.0, 1);")) {
            OracleVerdict bad = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                    "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                    200.0, 150.0, 40.0, true, 0.0, true, true, signedZeroCss));
            Assertions.assertFalse(bad.passed(), () -> "Expected failure for CSS: " + signedZeroCss);
            Assertions.assertTrue(bad.violations().contains("FORBIDDEN_SCALE_ZERO"), signedZeroCss);
        }
    }

    @SuppressWarnings("NullAway")
    private static void assertNullArgumentGuards() {
        Assertions.assertThrows(NullPointerException.class, () -> FIXED_NAV.get(0).maxDelta(null));
        Assertions.assertThrows(NullPointerException.class, () -> OpenUiInteractionAnchorAndA11yOracle.evaluate(null));
        Assertions.assertThrows(NullPointerException.class, () -> new OracleVerdict(true, 0.0, null));
    }
}
