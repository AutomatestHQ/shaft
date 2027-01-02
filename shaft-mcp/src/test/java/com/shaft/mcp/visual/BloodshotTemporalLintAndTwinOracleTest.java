package com.shaft.mcp.visual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.visual.BloodshotTemporalLintAndTwinOracle.RectSample;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link BloodshotTemporalLintAndTwinOracle}. */
class BloodshotTemporalLintAndTwinOracleTest {

    @Test
    void detectsCleanFramesInvalidGeometrySafeZoneContrastOverlapAndMotion() {
        List<RectSample> cleanPrev = List.of(new RectSample("card", 120, 300, 320, 140, 7.2, 20));
        List<RectSample> cleanCurr = List.of(new RectSample("card", 130, 305, 320, 140, 7.2, 20));
        assertTrue(BloodshotTemporalLintAndTwinOracle.evaluateFramePair(cleanPrev, cleanCurr, 30.0).isEmpty());

        List<RectSample> badCurr = List.of(
                new RectSample("card", 520, 700, 320, 140, 2.5, 18),
                new RectSample("overlap", 540, 720, 150, 100, 6.0, 26),
                new RectSample("edge", 20, 100, 100, 60, 6.0, 26));
        List<String> issues = BloodshotTemporalLintAndTwinOracle.evaluateFramePair(cleanPrev, badCurr, 30.0);
        assertEquals(
                List.of("CONTRAST_LOW:card", "OVERLAP:card+overlap", "SAFE_ZONE_CUT:edge", "TELEPORT:card"),
                issues);
    }

    @Test
    void distinguishesSnapVelocityFromTeleportAndCoversAllSafeZoneAndGeometryBounds() {
        List<RectSample> prev = List.of(new RectSample("box", 200, 300, 100, 80, 5.0, 18));
        // Move 100pt at 30fps => speed 3000pt/s >= 2800pt/s, dist < 300 => SNAP
        List<RectSample> snapCurr = List.of(new RectSample("box", 300, 300, 100, 80, 5.0, 18));
        assertEquals(
                List.of("SNAP:box"),
                BloodshotTemporalLintAndTwinOracle.evaluateFramePair(prev, snapCurr, 30.0));

        // Exact threshold boundaries: dist = 100pt at 20fps => 2000 < 2800 (no finding)
        assertTrue(BloodshotTemporalLintAndTwinOracle.evaluateFramePair(prev, snapCurr, 20.0).isEmpty());

        // Large font threshold: >= 24pt allows contrast 3.0, rejects < 3.0
        List<RectSample> largeOk = List.of(new RectSample("h1", 100, 200, 200, 80, 3.0, 24.0));
        assertTrue(BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), largeOk, 30.0).isEmpty());
        List<RectSample> largeLow = List.of(new RectSample("h1", 100, 200, 200, 80, 2.9, 24.0));
        assertEquals(
                List.of("CONTRAST_LOW:h1"),
                BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), largeLow, 30.0));
        List<RectSample> nanContrast = List.of(new RectSample("nanC", 100, 200, 200, 80, Double.NaN, 24.0));
        assertEquals(
                List.of("CONTRAST_LOW:nanC"),
                BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), nanContrast, 30.0));

        // Invalid geometry: non-finite x/y/w/h and non-positive w/h
        List<RectSample> invalid = List.of(
                new RectSample("nanX", Double.NaN, 200, 50, 50, 5.0, 16),
                new RectSample("nanY", 100, Double.POSITIVE_INFINITY, 50, 50, 5.0, 16),
                new RectSample("nanW", 100, 200, Double.NaN, 50, 5.0, 16),
                new RectSample("nanH", 100, 200, 50, Double.NEGATIVE_INFINITY, 5.0, 16),
                new RectSample("zeroW", 100, 200, 0, 50, 5.0, 16),
                new RectSample("negH", 100, 200, 50, -1, 5.0, 16));
        assertEquals(
                List.of(
                        "INVALID_GEOMETRY:nanH",
                        "INVALID_GEOMETRY:nanW",
                        "INVALID_GEOMETRY:nanX",
                        "INVALID_GEOMETRY:nanY",
                        "INVALID_GEOMETRY:negH",
                        "INVALID_GEOMETRY:zeroW"),
                BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), invalid, 30.0));
    }

    @Test
    void checksAllSafeZoneEdgesAndSeparationAxesAndInvalidFps() {
        List<RectSample> edges = List.of(
                new RectSample("left", 71, 200, 50, 50, 5.0, 16),
                new RectSample("right", 960, 200, 50, 50, 5.0, 16),
                new RectSample("top", 300, 179, 50, 50, 5.0, 16),
                new RectSample("bottom", 300, 1460, 50, 50, 5.0, 16));
        assertEquals(
                List.of(
                        "SAFE_ZONE_CUT:bottom",
                        "SAFE_ZONE_CUT:left",
                        "SAFE_ZONE_CUT:right",
                        "SAFE_ZONE_CUT:top"),
                BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), edges, 30.0));

        // Separated vertically and horizontally (touching edges do not overlap)
        List<RectSample> nonOverlapping = List.of(
                new RectSample("a", 100, 200, 100, 100, 5.0, 16),
                new RectSample("b", 200, 200, 100, 100, 5.0, 16),
                new RectSample("c", 100, 300, 100, 100, 5.0, 16),
                new RectSample("d", 100, 180, 100, 20, 5.0, 16),
                new RectSample("e", 72, 200, 28, 100, 5.0, 16));
        assertTrue(BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), nonOverlapping, 30.0).isEmpty());

        assertThrows(
                IllegalArgumentException.class,
                () -> BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), List.of(), 0.0));
        assertThrows(
                IllegalArgumentException.class,
                () -> BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), List.of(), -30.0));
        assertThrows(
                IllegalArgumentException.class,
                () -> BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), List.of(), Double.NaN));

        // Previous frame contains an unrelated id
        List<RectSample> otherPrev = List.of(new RectSample("other", 100, 200, 50, 50, 5.0, 16));
        List<RectSample> curr = List.of(new RectSample("card", 100, 200, 50, 50, 5.0, 16));
        assertTrue(BloodshotTemporalLintAndTwinOracle.evaluateFramePair(otherPrev, curr, 30.0).isEmpty());
    }

    @Test
    void verifiesBilingualBilabialClosureAndSemanticApiCompatibility() {
        // "Mohab مرحبا": M, b, م, ب => 4 bilabials
        assertTrue(BloodshotTemporalLintAndTwinOracle.verifyBilingualBilabialClosure("Mohab \u0645\u0631\u062d\u0628\u0627", 4));
        assertFalse(BloodshotTemporalLintAndTwinOracle.verifyBilingualBilabialClosure("Mohab \u0645\u0631\u062d\u0628\u0627", 2));
        // Persian/Loanword p/پ and uppercase ASCII
        assertTrue(BloodshotTemporalLintAndTwinOracle.verifyBilingualBilabialClosure("MAP \u067e", 3));
        assertFalse(BloodshotTemporalLintAndTwinOracle.verifyBilingualBilabialClosure("MAP \u067e", 2));
        assertTrue(BloodshotTemporalLintAndTwinOracle.verifyBilingualBilabialClosure("no close", 0));

        // Valid rect paired with invalid-geometry rect must not emit a spurious OVERLAP
        List<RectSample> mixedValidInvalid = List.of(
                new RectSample("ok", 100, 200, 50, 50, 5.0, 16),
                new RectSample("bad", Double.NaN, 200, 50, 50, 5.0, 16));
        assertEquals(
                List.of("INVALID_GEOMETRY:bad"),
                BloodshotTemporalLintAndTwinOracle.evaluateFramePair(List.of(), mixedValidInvalid, 30.0));

        Map<String, String> v1 = Map.of("draw", "(Stage,Sample)->Frame");
        Map<String, String> v2 = Map.of("draw", "(Stage,Sample)->Frame", "preview", "(Int)->Png");
        assertTrue(BloodshotTemporalLintAndTwinOracle.isSemanticApiCompatible(v1, v2));
        assertFalse(BloodshotTemporalLintAndTwinOracle.isSemanticApiCompatible(v1, Map.of("draw", "(Stage)->Frame")));
        assertFalse(BloodshotTemporalLintAndTwinOracle.isSemanticApiCompatible(v1, Map.of()));
    }
}
