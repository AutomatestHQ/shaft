package com.shaft.mcp.motion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JUnit Jupiter 6 tests for {@link WebShotDeterminismAndOverrideOracle}. */
class WebShotDeterminismAndOverrideOracleTest {

    @Test
    void snapsValidTimestampsAndRejectsInvalidInputs() {
        assertEquals(0, WebShotDeterminismAndOverrideOracle.snapFrameIndex(0.0, 30));
        assertEquals(90, WebShotDeterminismAndOverrideOracle.snapFrameIndex(2.999, 30));
        assertEquals(90, WebShotDeterminismAndOverrideOracle.snapFrameIndex(3.001, 30));
        assertEquals(4.5, WebShotDeterminismAndOverrideOracle.WCAG_AA_MIN_CONTRAST);

        assertThrows(IllegalArgumentException.class,
                () -> WebShotDeterminismAndOverrideOracle.snapFrameIndex(-0.001, 30));
        assertThrows(IllegalArgumentException.class,
                () -> WebShotDeterminismAndOverrideOracle.snapFrameIndex(1.0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> WebShotDeterminismAndOverrideOracle.snapFrameIndex(1.0, -30));
        assertThrows(IllegalArgumentException.class,
                () -> WebShotDeterminismAndOverrideOracle.snapFrameIndex(Double.NaN, 30));
        assertThrows(IllegalArgumentException.class,
                () -> WebShotDeterminismAndOverrideOracle.snapFrameIndex(Double.POSITIVE_INFINITY, 30));
        assertThrows(IllegalArgumentException.class,
                () -> WebShotDeterminismAndOverrideOracle.snapFrameIndex(Double.NEGATIVE_INFINITY, 30));
        assertThrows(IllegalArgumentException.class,
                () -> WebShotDeterminismAndOverrideOracle.snapFrameIndex(Double.MAX_VALUE, 2));
        assertThrows(IllegalArgumentException.class,
                () -> WebShotDeterminismAndOverrideOracle.snapFrameIndex((double) Integer.MAX_VALUE + 1.0, 1));
    }

    @Test
    @SuppressWarnings("NullAway")
    void computesExpectedSha256HexAndRejectsNull() {
        assertEquals(
                "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                WebShotDeterminismAndOverrideOracle.sha256Hex("hello"));
        assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                WebShotDeterminismAndOverrideOracle.sha256Hex(""));
        assertThrows(NullPointerException.class,
                () -> WebShotDeterminismAndOverrideOracle.sha256Hex(null));
    }

    @Test
    @SuppressWarnings("NullAway")
    void verifiesTwoPassDigestsWithNullSafetyAndImmutability() {
        List<String> ok = WebShotDeterminismAndOverrideOracle.verifyTwoPassDigests(
                List.of("aa", "bb", "cc"), List.of("aa", "bb", "cc"));
        assertTrue(ok.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> ok.add("frame:0"));

        List<String> drifted = WebShotDeterminismAndOverrideOracle.verifyTwoPassDigests(
                List.of("aa", "bb", "cc"), List.of("aa", "xx", "cc"));
        assertEquals(List.of("frame:1"), drifted);
        assertThrows(UnsupportedOperationException.class, () -> drifted.add("frame:2"));

        List<String> withNulls1 = Arrays.asList("aa", null, "cc", null);
        List<String> withNulls2 = Arrays.asList("aa", null, null, "dd");
        assertEquals(List.of("frame:2", "frame:3"),
                WebShotDeterminismAndOverrideOracle.verifyTwoPassDigests(withNulls1, withNulls2));

        assertThrows(IllegalArgumentException.class,
                () -> WebShotDeterminismAndOverrideOracle.verifyTwoPassDigests(List.of("aa"), List.of("aa", "bb")));
        assertThrows(NullPointerException.class,
                () -> WebShotDeterminismAndOverrideOracle.verifyTwoPassDigests(null, List.of()));
        assertThrows(NullPointerException.class,
                () -> WebShotDeterminismAndOverrideOracle.verifyTwoPassDigests(List.of(), null));
    }

    @Test
    @SuppressWarnings("NullAway")
    void findsDriftedMissingAndNullExpectedAnchors() {
        String h = WebShotDeterminismAndOverrideOracle.sha256Hex("hello");
        Map<String, String> dom = new HashMap<>();
        dom.put("a1", "hello");
        dom.put("a2", "changed");
        dom.put("a4", "hello");
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("a1", h);
        expected.put("a2", h);
        expected.put("a3", h);
        expected.put("a4", null);

        List<String> drifted = WebShotDeterminismAndOverrideOracle.findDriftedAnchors(dom, expected);
        assertEquals(List.of("a2", "a3", "a4"), drifted);
        assertThrows(UnsupportedOperationException.class, () -> drifted.add("a5"));

        assertThrows(NullPointerException.class,
                () -> WebShotDeterminismAndOverrideOracle.findDriftedAnchors(null, expected));
        assertThrows(NullPointerException.class,
                () -> WebShotDeterminismAndOverrideOracle.findDriftedAnchors(dom, null));
    }

    @Test
    void enforcesSafeZoneBoundsOrderingAndFiniteness() {
        assertTrue(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(72.0, 339.0, 1008.0, 1581.0));
        assertTrue(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(100.0, 500.0, 100.0, 500.0));

        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(71.99, 339.0, 1008.0, 1581.0));
        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(72.0, 338.99, 1008.0, 1581.0));
        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(72.0, 339.0, 1008.01, 1581.0));
        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(72.0, 339.0, 1008.0, 1581.01));

        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(500.0, 400.0, 499.0, 600.0));
        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(200.0, 600.0, 400.0, 599.0));

        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(Double.NaN, 339.0, 1008.0, 1581.0));
        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(72.0, Double.POSITIVE_INFINITY, 1008.0, 1581.0));
        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(72.0, 339.0, Double.NEGATIVE_INFINITY, 1581.0));
        assertFalse(WebShotDeterminismAndOverrideOracle.isWithinSafeZone(72.0, 339.0, 1008.0, Double.NaN));
    }
}
