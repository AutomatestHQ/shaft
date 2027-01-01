// SPDX-License-Identifier: MIT
package com.shaft.mcp.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link MicroInteractionPhysicsAndA11yContractOracle}. */
class MicroInteractionPhysicsAndA11yContractOracleTest {

    @Test
    void computesRubberBandDisplacementVelocityTiltAndRtlHorizontalSign() {
        assertEquals(1, MicroInteractionPhysicsAndA11yContractOracle.expectedHorizontalSign(false));
        assertEquals(-1, MicroInteractionPhysicsAndA11yContractOracle.expectedHorizontalSign(true));

        double rb = MicroInteractionPhysicsAndA11yContractOracle.computeRubberBandDisplacement(100.0, 120.0);
        assertTrue(rb > 39.0 && rb < 40.0);
        double largeRb = MicroInteractionPhysicsAndA11yContractOracle.computeRubberBandDisplacement(1e200, 1e200);
        assertTrue(Double.isFinite(largeRb) && largeRb > 0.0 && largeRb < 0.55e200);
        assertEquals(0.0, MicroInteractionPhysicsAndA11yContractOracle.computeRubberBandDisplacement(-5.0, 120.0));
        assertEquals(0.0, MicroInteractionPhysicsAndA11yContractOracle.computeRubberBandDisplacement(100.0, 0.0));
        assertEquals(0.0, MicroInteractionPhysicsAndA11yContractOracle.computeRubberBandDisplacement(100.0, -10.0));
        assertEquals(0.0, MicroInteractionPhysicsAndA11yContractOracle.computeRubberBandDisplacement(Double.NaN, 120.0));
        assertEquals(0.0, MicroInteractionPhysicsAndA11yContractOracle.computeRubberBandDisplacement(100.0, Double.NaN));
        assertEquals(0.0, MicroInteractionPhysicsAndA11yContractOracle.computeRubberBandDisplacement(
                Double.POSITIVE_INFINITY, 120.0));

        assertEquals(0.0, MicroInteractionPhysicsAndA11yContractOracle.computeClampedVelocityTiltDeg(2.0, true, false));
        assertEquals(0.0, MicroInteractionPhysicsAndA11yContractOracle.computeClampedVelocityTiltDeg(
                Double.POSITIVE_INFINITY, false, false));
        assertEquals(0.0, MicroInteractionPhysicsAndA11yContractOracle.computeClampedVelocityTiltDeg(
                Double.NaN, false, false));
        assertEquals(Double.doubleToLongBits(0.0), Double.doubleToLongBits(
                MicroInteractionPhysicsAndA11yContractOracle.computeClampedVelocityTiltDeg(0.0, false, true)));
        assertEquals(Double.doubleToLongBits(0.0), Double.doubleToLongBits(
                MicroInteractionPhysicsAndA11yContractOracle.computeClampedVelocityTiltDeg(-0.0, false, false)));
        assertEquals(-6.0, MicroInteractionPhysicsAndA11yContractOracle.computeClampedVelocityTiltDeg(2.0, false, true));
        assertEquals(6.0, MicroInteractionPhysicsAndA11yContractOracle.computeClampedVelocityTiltDeg(2.0, false, false));
        assertEquals(-6.0, MicroInteractionPhysicsAndA11yContractOracle.computeClampedVelocityTiltDeg(-2.0, false, false));
        assertEquals(3.0, MicroInteractionPhysicsAndA11yContractOracle.computeClampedVelocityTiltDeg(0.25, false, false));
    }

    @Test
    void auditsInteractionContractForCompositorSafetyAndWcagParity() {
        List<String> clean = MicroInteractionPhysicsAndA11yContractOracle.auditInteractionContract(
                List.of("transform", "opacity"), true, true, true, 5000, true, 0);
        assertTrue(clean.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> clean.add("x"));

        List<String> nullPropsClean = MicroInteractionPhysicsAndA11yContractOracle.auditInteractionContract(
                null, false, false, false, 0, false, 0);
        assertTrue(nullPropsClean.isEmpty());

        List<String> bad = MicroInteractionPhysicsAndA11yContractOracle.auditInteractionContract(
                Arrays.asList(" HEIGHT ", null, "transform, left", "height", "margin-inline-start",
                        "padding-top", "inset-inline", "opacity"),
                true, false, true, 3000, false, 2);
        assertEquals(List.of(
                "LAYOUT_THRASH_TRANSITION:height",
                "LAYOUT_THRASH_TRANSITION:left",
                "LAYOUT_THRASH_TRANSITION:margin-inline-start",
                "LAYOUT_THRASH_TRANSITION:padding-top",
                "LAYOUT_THRASH_TRANSITION:inset-inline",
                "WCAG_251_257_SINGLE_POINTER_ALT_REQUIRED",
                "WCAG_221_TIMING_ADJUSTABLE_VIOLATION",
                "UNSETTLED_ANIMATION_FRAME"), bad);

        List<String> shortPausedTimer = MicroInteractionPhysicsAndA11yContractOracle.auditInteractionContract(
                List.of("transform"), false, false, true, 3000, true, 0);
        assertEquals(List.of("WCAG_221_TIMING_ADJUSTABLE_VIOLATION"), shortPausedTimer);

        List<String> unpausedTimer = MicroInteractionPhysicsAndA11yContractOracle.auditInteractionContract(
                List.of("transform"), false, false, true, 5000, false, 0);
        assertEquals(List.of("WCAG_221_TIMING_ADJUSTABLE_VIOLATION"), unpausedTimer);

        assertThrows(IllegalArgumentException.class,
                () -> MicroInteractionPhysicsAndA11yContractOracle.auditInteractionContract(
                        List.of("transform"), false, false, false, 0, false, -1));
    }
}
