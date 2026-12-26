package com.shaft.mcp.fleet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CrossOsFleetDisplayCoordinateOracleTest {

    @Test
    void mixedDpiSecondaryMonitorMapsLogicalAndPhysicalPixelsDeterministically() {
        var mon = new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                "mon-rog-ext", 2560, 0, 1920, 1080, 2.0, true);
        var pt = CrossOsFleetDisplayCoordinateOracle.mapNormalizedToMixedDpi(mon, 0.5, 1.0);
        assertEquals(2560 + 960, pt.desktopX());
        assertEquals(1079, pt.desktopY());
        assertEquals(1920, pt.streamPixelX());
        assertEquals(2159, pt.streamPixelY());
        assertEquals(3840, mon.physicalWidth());
        assertEquals(2160, mon.physicalHeight());

        var oneByOne = new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                "mon-1x1", -1920, -1080, 1, 1, 1.0, true);
        var corner = CrossOsFleetDisplayCoordinateOracle.mapNormalizedToMixedDpi(oneByOne, 1.0, 1.0);
        assertEquals(-1920, corner.desktopX());
        assertEquals(-1080, corner.desktopY());
        assertEquals(0, corner.streamPixelX());
        assertEquals(0, corner.streamPixelY());
    }

    @Test
    void displayGeometryAndNormalizedCoordinatesFailClosedOnInvalidBounds() {
        assertThrows(IllegalArgumentException.class,
                () -> new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(" ", 0, 0, 100, 100, 1.0, true));
        assertThrows(IllegalArgumentException.class,
                () -> new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                        "m", 0, 0, 100, 100, Double.NaN, true));
        assertThrows(IllegalArgumentException.class,
                () -> new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                        "m", 0, 0, 0, 100, 1.0, true));
        assertThrows(IllegalArgumentException.class,
                () -> new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                        "m", 0, 0, Integer.MAX_VALUE, 100, 2.0, true));
        assertThrows(IllegalArgumentException.class,
                () -> new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                        "m", Integer.MAX_VALUE, 0, 1920, 1080, 1.0, true));
        assertThrows(IllegalArgumentException.class,
                () -> new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                        "m", 0, Integer.MAX_VALUE, 1920, 1080, 1.0, true));
        assertThrows(IllegalArgumentException.class,
                () -> new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                        "m", 0, 0, 100, 100, 1e-10, true));

        var mon = new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry("m", 0, 0, 100, 100, 1.0, true);
        assertThrows(IllegalArgumentException.class,
                () -> CrossOsFleetDisplayCoordinateOracle.mapNormalizedToMixedDpi(mon, Double.NaN, 0.5));
        assertThrows(IllegalArgumentException.class,
                () -> CrossOsFleetDisplayCoordinateOracle.mapNormalizedToMixedDpi(mon, -0.01, 0.5));
        assertThrows(IllegalArgumentException.class,
                () -> CrossOsFleetDisplayCoordinateOracle.mapNormalizedToMixedDpi(mon, 0.5, Double.POSITIVE_INFINITY));
    }

    @Test
    void captureOracleFlagsHudLeakSlowCaptureBframesAndUnlabeledFlagSecure() {
        var clean = new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                "mon-0", 0, 0, 2560, 1600, 1.5, true);
        assertTrue(CrossOsFleetDisplayCoordinateOracle
                .auditCaptureParityAndLatency(clean, 4.2, 0, true, true)
                .isEmpty());

        var bad = new CrossOsFleetDisplayCoordinateOracle.DisplayGeometry(
                "mon-1", 0, 0, 1920, 1080, 1.0, false);
        var errs = CrossOsFleetDisplayCoordinateOracle
                .auditCaptureParityAndLatency(bad, 9.5, 2, true, false);
        assertEquals(List.of(
                "GUIDE_HUD_LEAKED_INTO_STREAM:mon-1",
                "CAPTURE_P50_EXCEEDS_6MS_BUDGET:9.5",
                "NON_ZERO_BFRAMES_IN_INTERACTIVE_STREAM:2",
                "SILENT_BLACK_FRAME_WITHOUT_SECURE_SURFACE_BANNER"), errs);

        var nanLatency = CrossOsFleetDisplayCoordinateOracle
                .auditCaptureParityAndLatency(clean, Double.NaN, 0, false, false);
        assertEquals(List.of("INVALID_CAPTURE_P50_MILLIS:NaN"), nanLatency);

        var negLatency = CrossOsFleetDisplayCoordinateOracle
                .auditCaptureParityAndLatency(clean, -1.0, 0, false, false);
        assertEquals(List.of("INVALID_CAPTURE_P50_MILLIS:-1.0"), negLatency);

        var exactBudget = CrossOsFleetDisplayCoordinateOracle
                .auditCaptureParityAndLatency(clean, 6.0, -1, false, false);
        assertEquals(List.of(
                "CAPTURE_P50_EXCEEDS_6MS_BUDGET:6.0",
                "NON_ZERO_BFRAMES_IN_INTERACTIVE_STREAM:-1"), exactBudget);
        assertTrue(CrossOsFleetDisplayCoordinateOracle
                .auditCaptureParityAndLatency(clean, 0.0, 0, false, false)
                .isEmpty());
    }
}
