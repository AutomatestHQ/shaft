package com.shaft.mcp.visual;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** JUnit Jupiter 6 tests for {@link FlameGsplatAvatarAcceptanceOracle}. */
class FlameGsplatAvatarAcceptanceOracleTest {

    @Test
    void acceptsCompliantSpike05TelemetryAndZeroBoundaries() {
        assertTrue(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, 0.0442, -14.0, "60/1", true));
        assertTrue(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.0, 0.0, 0.0, -14.0, "60/1", true));
        assertTrue(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.2499, 0.0, 0.4999, -13.81, "60/1", true));
        assertTrue(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.2499, 0.0, 0.4999, -14.19, "60/1", true));
    }

    @Test
    void rejectsEachInvariantAndSpdxViolationIndependently() {
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(1, 0.1394, 0.0, 0.0442, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(-1, 0.1394, 0.0, 0.0442, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.25, 0.0, 0.0442, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, -0.01, 0.0, 0.0442, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.1, 0.0442, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, -0.1, 0.0442, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, 0.50, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, -0.01, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, 0.0442, -13.79, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, 0.0442, -14.21, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, 0.0442, -14.0, "30/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, 0.0442, -14.0, null, true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, 0.0442, -14.0, "60/1", false));
    }

    @Test
    void failsClosedOnNonFiniteDoubleInputs() {
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, Double.NaN, 0.0, 0.0442, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(
                0, Double.POSITIVE_INFINITY, 0.0, 0.0442, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(
                0, Double.NEGATIVE_INFINITY, 0.0, 0.0442, -14.0, "60/1", true));

        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, Double.NaN, 0.0442, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(
                0, 0.1394, Double.POSITIVE_INFINITY, 0.0442, -14.0, "60/1", true));

        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, Double.NaN, -14.0, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(
                0, 0.1394, 0.0, Double.NEGATIVE_INFINITY, -14.0, "60/1", true));

        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(0, 0.1394, 0.0, 0.0442, Double.NaN, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(
                0, 0.1394, 0.0, 0.0442, Double.POSITIVE_INFINITY, "60/1", true));
        assertFalse(FlameGsplatAvatarAcceptanceOracle.accepts(
                0, 0.1394, 0.0, 0.0442, Double.NEGATIVE_INFINITY, "60/1", true));
    }
}
