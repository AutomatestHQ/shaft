package com.shaft.mcp;

import com.shaft.mcp.UiMotionChoreographyAndA11yOracle.ElementMotionSample;
import com.shaft.mcp.UiMotionChoreographyAndA11yOracle.MotionAuditReport;
import com.shaft.mcp.UiMotionChoreographyAndA11yOracle.StateKind;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class UiMotionChoreographyAndA11yOracleTest {

    @Test
    void compliantThreeLayerEntrancePassesAllRules() {
        List<ElementMotionSample> scene = List.of(
                new ElementMotionSample(
                        "hero-card", StateKind.ENTRANCE, List.of("transform", "opacity"),
                        "cubic-bezier(0.22, 1.0, 0.36, 1.0)", 240, 0, 0.16, 0.02, false, false
                ),
                new ElementMotionSample(
                        "hero-shadow", StateKind.ENTRANCE, List.of("transform", "opacity"),
                        "ease-out", 260, 60, 0.08, 0.0, false, false
                ),
                new ElementMotionSample(
                        "bg-wash", StateKind.AMBIENT, List.of("transform"),
                        "sine", 1200, 0, 0.04, 0.0, false, false
                )
        );
        MotionAuditReport report = UiMotionChoreographyAndA11yOracle.auditScene(scene);
        Assertions.assertTrue(report.passed(), () -> "Unexpected violations: " + report.ruleViolations());
        Assertions.assertEquals(2, report.activeNonAmbientCount());
    }

    @Test
    void reducedMotionExemptsOpacityOnlyAndBlocksVestibularParallax() {
        ElementMotionSample accessibleFade = new ElementMotionSample(
                "modal", StateKind.ENTRANCE, List.of("opacity"),
                "ease-out", 110, 0, 0.0, 0.0, false, true
        );
        MotionAuditReport okReport = UiMotionChoreographyAndA11yOracle.auditScene(List.of(accessibleFade));
        Assertions.assertTrue(okReport.passed());

        ElementMotionSample vestibularSlide = new ElementMotionSample(
                "modal-slide", StateKind.ENTRANCE, List.of("transform", "opacity"),
                "ease-out", 280, 0, 0.25, 0.15, false, true
        );
        MotionAuditReport badReport = UiMotionChoreographyAndA11yOracle.auditScene(List.of(vestibularSlide));
        Assertions.assertFalse(badReport.passed());
        Assertions.assertTrue(badReport.ruleViolations().contains("REDUCED_MOTION_VESTIBULAR_VIOLATION"));
    }

    @Test
    void linearSpatialEasingOpacityOnlyAndLayoutThrashDetected() {
        ElementMotionSample bad = new ElementMotionSample(
                "toast", StateKind.ENTRANCE, List.of("opacity"),
                "linear", 220, 0, 0.40, 0.0, true, false
        );
        ElementMotionSample thrash = new ElementMotionSample(
                "drawer", StateKind.EXIT, List.of("left"),
                "ease-out", 200, 0, 0.20, 0.0, false, false
        );
        MotionAuditReport report = UiMotionChoreographyAndA11yOracle.auditScene(List.of(bad, thrash));
        Assertions.assertTrue(report.ruleViolations().contains("SPATIAL_LINEAR_EASING_FORBIDDEN"));
        Assertions.assertTrue(report.ruleViolations().contains("OPACITY_ONLY_MAJOR_STATE_CHANGE"));
        Assertions.assertTrue(report.ruleViolations().contains("ONE_THIRD_SCREEN_DISTANCE_EXCEEDED"));
        Assertions.assertTrue(report.ruleViolations().contains("NON_COMPOSITED_LAYOUT_THRASH"));
        Assertions.assertTrue(report.ruleViolations().contains("DIRECTIONAL_EASING_MISMATCH"));
        Assertions.assertTrue(report.ruleViolations().contains("PERSISTED_IDENTITY_TRANSFORM_CONTAINING_BLOCK"));
    }

    @Test
    void errorShakeOvershootAndAttentionBudgetOverflowFlagged() {
        List<ElementMotionSample> crowded = List.of(
                new ElementMotionSample("e1", StateKind.ERROR_SHAKE, List.of("transform"), "ease-in-out", 320, 0, 0.03, 0.10, false, false),
                new ElementMotionSample("e2", StateKind.ENTRANCE, List.of("transform", "opacity"), "ease-out", 220, 200, 0.10, 0.0, false, false),
                new ElementMotionSample("e3", StateKind.ENTRANCE, List.of("transform", "opacity"), "ease-out", 220, 400, 0.10, 0.0, false, false),
                new ElementMotionSample("e4", StateKind.ENTRANCE, List.of("transform", "opacity"), "ease-out", 220, 620, 0.10, 0.0, false, false)
        );
        MotionAuditReport report = UiMotionChoreographyAndA11yOracle.auditScene(crowded);
        Assertions.assertTrue(report.ruleViolations().contains("DIRECTIONAL_EASING_MISMATCH"));
        Assertions.assertTrue(report.ruleViolations().contains("ATTENTION_BUDGET_EXCEEDED"));
    }

    @Test
    void linearSpinnerAllowedWithoutViolation() {
        ElementMotionSample spinner = new ElementMotionSample(
                "busy-ring", StateKind.SPINNER, List.of("transform"),
                "linear", 900, 0, 0.0, 0.0, false, false
        );
        Assertions.assertTrue(UiMotionChoreographyAndA11yOracle.auditScene(List.of(spinner)).passed());
    }

    @Test
    void entranceEaseInReducedMotionAmbientAndInvalidSampleBoundsHandled() {
        ElementMotionSample easeIn = new ElementMotionSample(
                "card", StateKind.ENTRANCE, List.of("transform"),
                "ease-in", 200, 0, 0.10, 0.0, false, false
        );
        Assertions.assertTrue(UiMotionChoreographyAndA11yOracle.auditScene(List.of(easeIn))
                .ruleViolations().contains("DIRECTIONAL_EASING_MISMATCH"));

        ElementMotionSample ambientReduced = new ElementMotionSample(
                "bg", StateKind.AMBIENT, List.of("opacity"),
                "linear", 1000, 0, 0.0, 0.0, false, true
        );
        MotionAuditReport ambReport = UiMotionChoreographyAndA11yOracle.auditScene(List.of(ambientReduced));
        Assertions.assertTrue(ambReport.ruleViolations().contains("REDUCED_MOTION_VESTIBULAR_VIOLATION"));
        Assertions.assertEquals(1, ambReport.sampleCount());
        Assertions.assertEquals(0, ambReport.maxDelaySpreadMs());

        Assertions.assertThrows(IllegalArgumentException.class, () -> new ElementMotionSample(
                "   ", StateKind.PRESS, List.of("opacity"), "ease-out", 100, 0, 0.0, 0.0, false, false));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new ElementMotionSample(
                "btn", StateKind.PRESS, List.of("opacity"), "ease-out", -1, 0, 0.0, 0.0, false, false));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new ElementMotionSample(
                "btn", StateKind.PRESS, List.of("opacity"), "ease-out", 100, 0, Double.NaN, 0.0, false, false));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new ElementMotionSample(
                "btn", StateKind.PRESS, List.of("opacity"), "ease-out", 100, 0, 0.0, Double.POSITIVE_INFINITY, false, false));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new ElementMotionSample(
                "btn", StateKind.PRESS, List.of("opacity"), "ease-out", 100, -1, 0.0, 0.0, false, false));

        ElementMotionSample scaleLinear = new ElementMotionSample(
                "chip", StateKind.ENTRANCE, List.of("scale"), "linear", 180, 0, 0.0, 0.0, false, false);
        Assertions.assertTrue(UiMotionChoreographyAndA11yOracle.auditScene(List.of(scaleLinear))
                .ruleViolations().contains("SPATIAL_LINEAR_EASING_FORBIDDEN"));

        ElementMotionSample reducedOvershoot = new ElementMotionSample(
                "pop", StateKind.PRESS, List.of("transform"), "ease-out", 120, 0, 0.01, 0.05, false, true);
        Assertions.assertTrue(UiMotionChoreographyAndA11yOracle.auditScene(List.of(reducedOvershoot))
                .ruleViolations().contains("REDUCED_MOTION_VESTIBULAR_VIOLATION"));

        ElementMotionSample smoothInOut = new ElementMotionSample(
                "panel", StateKind.ENTRANCE, List.of("transform"), "ease-in-out", 220, 0, 0.10, 0.0, false, false);
        ElementMotionSample smoothExit = new ElementMotionSample(
                "panel2", StateKind.EXIT, List.of("transform"), "ease-in-out", 180, 20, 0.10, 0.0, false, false);
        ElementMotionSample calmShake = new ElementMotionSample(
                "err", StateKind.ERROR_SHAKE, List.of("transform"), "ease-out", 150, 40, 0.02, 0.0, false, false);
        Assertions.assertTrue(UiMotionChoreographyAndA11yOracle.auditScene(List.of(smoothInOut, smoothExit, calmShake)).passed());

        ElementMotionSample dupOpacity = new ElementMotionSample(
                "dup", StateKind.ENTRANCE, List.of("opacity", "opacity"), "ease-out", 150, 0, 0.0, 0.0, false, false);
        Assertions.assertTrue(UiMotionChoreographyAndA11yOracle.auditScene(List.of(dupOpacity))
                .ruleViolations().contains("OPACITY_ONLY_MAJOR_STATE_CHANGE"));

        ElementMotionSample marginThrash = new ElementMotionSample(
                "m", StateKind.ONSCREEN, List.of("margin-top"), "ease-out", 150, 0, 0.0, 0.0, false, false);
        Assertions.assertTrue(UiMotionChoreographyAndA11yOracle.auditScene(List.of(marginThrash))
                .ruleViolations().contains("NON_COMPOSITED_LAYOUT_THRASH"));

        ElementMotionSample rotateLinear = new ElementMotionSample(
                "r", StateKind.ENTRANCE, List.of("rotate"), "linear", 150, 0, 0.0, 0.0, false, false);
        Assertions.assertTrue(UiMotionChoreographyAndA11yOracle.auditScene(List.of(rotateLinear))
                .ruleViolations().contains("SPATIAL_LINEAR_EASING_FORBIDDEN"));
    }
}
