package com.shaft.mcp.motion;

import com.shaft.mcp.motion.OpenUiInteractionAnchorAndA11yOracle.BoundingBox;
import com.shaft.mcp.motion.OpenUiInteractionAnchorAndA11yOracle.InteractionObservation;
import com.shaft.mcp.motion.OpenUiInteractionAnchorAndA11yOracle.OracleVerdict;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Unit test suite for {@link OpenUiInteractionAnchorAndA11yOracle}.
 */
class OpenUiInteractionAnchorAndA11yOracleTest {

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
    void validCaliberV21WebInteractionPassesAndAllowsCanonicalSapphire() {
        OracleVerdict verdict = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "swipe", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                240.0, 180.0, 44.0, true, 0.0, true, true,
                "transition: transform 240ms cubic-bezier(0.32, 0.72, 0, 1); color: #005596; border-color: #64748B;"));
        Assertions.assertTrue(verdict.passed(), () -> "Expected clean pass: " + verdict.violations());
        Assertions.assertEquals(0.4, verdict.maxAnchorDriftPx(), 1e-6);
        Assertions.assertTrue(verdict.violations().isEmpty());
        Assertions.assertThrows(UnsupportedOperationException.class, () -> verdict.violations().add("MUTATE"));
    }

    @Test
    void anchorDriftExceedingOnePixelReportsFullMaxDriftAndViolation() {
        List<BoundingBox> driftingNav = List.of(
                new BoundingBox(0, 0, 1280, 64),
                new BoundingBox(0, 6.0, 1280, 64),
                new BoundingBox(0, 12.0, 1280, 64),
                new BoundingBox(0, 0, 1280, 64));
        OracleVerdict drifted = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "drag", Map.of("header.nav", driftingNav), MOVING_SHEET,
                240.0, 180.0, 44.0, true, 0.0, true, true, "transition: opacity 200ms ease-out;"));
        Assertions.assertFalse(drifted.passed());
        Assertions.assertEquals(12.0, drifted.maxAnchorDriftPx(), 1e-6);
        Assertions.assertTrue(drifted.violations().contains("ANCHOR_DRIFT_EXCEEDED:header.nav"));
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
    void androidHitTargetKeyboardReducedMotionAndForbiddenCssAreEnforced() {
        String forbiddenLegacyBlue = "#" + "0060A8";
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
    }

    @Test
    void platformHitTargetFloorsMatchSpec() {
        Assertions.assertEquals(48.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform("android"));
        Assertions.assertEquals(44.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform("iOS"));
        Assertions.assertEquals(36.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform("desktop"));
        Assertions.assertEquals(40.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform("web"));
        Assertions.assertEquals(40.0, OpenUiInteractionAnchorAndA11yOracle.minimumHitTargetForPlatform(null));
    }

    @Test
    void timingBudgetsPhaseCountsNullElementsAndBoundingBoxBoundsValidated() {
        // Missing anchors, wrong active phase count, >400ms settle
        OracleVerdict missing = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Collections.emptyMap(), List.of(FIXED_NAV.get(0)),
                450.0, 340.0, 40.0, true, 0.0, true, true, null));
        Assertions.assertTrue(missing.violations().contains("MISSING_ANCHORED_SELECTORS"));
        Assertions.assertTrue(missing.violations().contains("ACTIVE_TARGET_REQUIRES_FOUR_PHASES"));
        Assertions.assertTrue(missing.violations().contains("SETTLE_DURATION_EXCEEDS_400MS_BUDGET"));

        // Null phase element inside anchor list and out-of-range asymmetric exit ratio
        List<BoundingBox> withNull = Arrays.asList(FIXED_NAV.get(0), null, FIXED_NAV.get(2), FIXED_NAV.get(3));
        OracleVerdict badRatio = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("nav", withNull), MOVING_SHEET,
                200.0, 190.0, Double.NaN, true, Double.NaN, true, true, "transition:all 120ms ease;"));
        Assertions.assertTrue(badRatio.violations().contains("ANCHOR_REQUIRES_FOUR_KEYFRAME_PHASES:nav"));
        Assertions.assertTrue(badRatio.violations().contains("ASYMMETRIC_EXIT_RATIO_OUT_OF_RANGE"));
        Assertions.assertTrue(badRatio.violations().contains("HIT_TARGET_BELOW_PLATFORM_FLOOR"));
        Assertions.assertTrue(badRatio.violations().contains("KEYBOARD_A11Y_OR_ZERO_MS_PARITY_FAILED"));
        Assertions.assertTrue(badRatio.violations().contains("FORBIDDEN_TRANSITION_ALL"));

        // Zero-ms reduced-motion instant settle is valid only with 0ms exit
        OracleVerdict instantOk = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                0.0, 0.0, 40.0, true, 0.0, true, true, ""));
        Assertions.assertTrue(instantOk.passed(), () -> "Expected instant 0ms settle to pass: " + instantOk.violations());

        OracleVerdict instantBadExit = OpenUiInteractionAnchorAndA11yOracle.evaluate(new InteractionObservation(
                "web", "tap", Map.of("header.nav", FIXED_NAV), MOVING_SHEET,
                0.0, 50.0, 40.0, true, 0.0, true, true, ""));
        Assertions.assertTrue(instantBadExit.violations().contains("ASYMMETRIC_EXIT_RATIO_OUT_OF_RANGE"));

        // BoundingBox rejects NaN/Infinity/negative dimensions
        Assertions.assertThrows(IllegalArgumentException.class, () -> new BoundingBox(Double.NaN, 0, 10, 10));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new BoundingBox(0, 0, -1, 10));
    }
}
