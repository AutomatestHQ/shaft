package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.AppleSimulatorAndRetinaCoordinateOracle.MappedApplePoint;
import org.junit.jupiter.api.Test;

final class AppleSimulatorAndRetinaCoordinateOracleTest {

    @Test
    void exposesDeterministicAppleOracleContractConstants() {
        assertEquals(35_000, AppleSimulatorAndRetinaCoordinateOracle.SIMULATOR_KBD_MAX_WAIT_MS);
        assertEquals(120, AppleSimulatorAndRetinaCoordinateOracle.MIN_IOS_SWIPE_DISTANCE_PT);
        assertEquals(180, AppleSimulatorAndRetinaCoordinateOracle.MIN_IOS_SWIPE_DURATION_MS);
    }

    @Test
    void mapsNormalizedPointTo3xRetinaAndDetectsDynamicIslandSafeArea() {
        MappedApplePoint center = AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                0.5, 0.5, 393, 852, 3, 59, 34);
        assertEquals(196, center.pointX());
        assertEquals(426, center.pointY());
        assertEquals(588, center.pixelX());
        assertEquals(1278, center.pixelY());
        assertTrue(center.insideSafeArea());

        MappedApplePoint islandOverlap = AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                0.5, 0.02, 393, 852, 3, 59, 34);
        assertEquals(196, islandOverlap.pointX());
        assertEquals(17, islandOverlap.pointY());
        assertEquals(588, islandOverlap.pixelX());
        assertEquals(51, islandOverlap.pixelY());
        assertFalse(islandOverlap.insideSafeArea());

        MappedApplePoint homeIndicatorOverlap = AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                0.5, 0.99, 393, 852, 3, 59, 34);
        assertFalse(homeIndicatorOverlap.insideSafeArea());
    }

    @Test
    void mapsExactSafeAreaBoundariesAndRetina1x2xScales() {
        // iPhone 15/16 logical height 852 -> indices 0..851; top inset 59 -> safe [59, 817].
        MappedApplePoint lastUnsafeTop = AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                0.0, 58.0 / 851.0, 393, 852, 1, 59, 34);
        assertEquals(0, lastUnsafeTop.pointX());
        assertEquals(58, lastUnsafeTop.pointY());
        assertEquals(58, lastUnsafeTop.pixelY());
        assertFalse(lastUnsafeTop.insideSafeArea());

        MappedApplePoint firstSafeTop = AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                0.0, 59.0 / 851.0, 393, 852, 2, 59, 34);
        assertEquals(59, firstSafeTop.pointY());
        assertEquals(118, firstSafeTop.pixelY());
        assertTrue(firstSafeTop.insideSafeArea());

        MappedApplePoint lastSafeBottom = AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                1.0, 817.0 / 851.0, 393, 852, 2, 59, 34);
        assertEquals(392, lastSafeBottom.pointX());
        assertEquals(784, lastSafeBottom.pixelX());
        assertEquals(817, lastSafeBottom.pointY());
        assertEquals(1634, lastSafeBottom.pixelY());
        assertTrue(lastSafeBottom.insideSafeArea());

        MappedApplePoint firstUnsafeBottom = AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                1.0, 818.0 / 851.0, 393, 852, 2, 59, 34);
        assertEquals(818, firstUnsafeBottom.pointY());
        assertFalse(firstUnsafeBottom.insideSafeArea());

        // Minimal 1x1 viewport with zero insets and negative zero input.
        MappedApplePoint minimal = AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                -0.0, 1.0, 1, 1, 1, 0, 0);
        assertEquals(0, minimal.pointX());
        assertEquals(0, minimal.pointY());
        assertEquals(0, minimal.pixelX());
        assertEquals(0, minimal.pixelY());
        assertTrue(minimal.insideSafeArea());
    }

    @Test
    void rejectsInvalidCoordinatesDimensionsScaleAndInsets() {
        // Non-finite or out-of-range normalized coordinates
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        Double.NaN, 0.5, 393, 852, 3, 59, 34));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, Double.POSITIVE_INFINITY, 393, 852, 3, 59, 34));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        -0.001, 0.5, 393, 852, 3, 59, 34));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 1.001, 393, 852, 3, 59, 34));

        // Invalid scale factor
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 0.5, 393, 852, 0, 59, 34));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 0.5, 393, 852, 4, 59, 34));

        // Non-positive or overflow-prone dimensions
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 0.5, 0, 852, 3, 59, 34));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 0.5, 393, -10, 3, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        1.0, 0.5, 1_000_000_000, 852, 3, 59, 34));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 1.0, 393, 1_000_000_000, 3, 59, 34));

        // Negative, saturating, or overflowing insets
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 0.5, 393, 852, 3, -1, 34));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 0.5, 393, 852, 3, 59, -1));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 0.5, 393, 100, 2, 60, 40));
        assertThrows(IllegalArgumentException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.mapNormalizedToAppleRetina(
                        0.5, 0.5, 393, 852, 2, Integer.MAX_VALUE, 1));
    }

    @Test
    void verifiesHeadlessSimulatorKbdReadinessWithin35sCeiling() {
        assertTrue(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, true, 0, "ios-simulator"));
        assertTrue(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, true, 18_000, "ios-simulator"));
        assertTrue(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, true, 35_000, "  IOS-SIMULATOR  "));

        assertFalse(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                false, true, 18_000, "ios-simulator"));
        assertFalse(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, false, 18_000, "ios-simulator"));
        assertFalse(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, true, -1, "ios-simulator"));
        assertFalse(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, true, 35_001, "ios-simulator"));
        assertFalse(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, true, 40_000, "ios-simulator"));
        assertFalse(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, true, 18_000, "ios-device"));
        assertFalse(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, true, 18_000, "macos"));
        assertFalse(AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                true, true, 18_000, "\u0130os-simulator"));
        assertThrows(NullPointerException.class,
                () -> AppleSimulatorAndRetinaCoordinateOracle.isSimulatorKeyboardReady(
                        true, true, 18_000, null));
    }
}
