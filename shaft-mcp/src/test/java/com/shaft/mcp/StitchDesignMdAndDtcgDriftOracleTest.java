package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link StitchDesignMdAndDtcgDriftOracle}. */
class StitchDesignMdAndDtcgDriftOracleTest {

    @Test
    void parsesDtcgHexTokensAndDetectsMissingStitchSections() {
        String json = "{\"bg\":{\"$type\":\"color\",\"$value\":\"#0f172a\"},"
                + "\"fg\":{\"$value\":\"#F8FAFC\"},\"accent\":{\"$value\":\"#3C8527\"}}";
        Map<String, String> tokens = StitchDesignMdAndDtcgDriftOracle.parseDtcgHexTokens(json);
        assertEquals(3, tokens.size());
        assertEquals("#0F172A", tokens.get("bg"));
        assertEquals("#F8FAFC", tokens.get("fg"));
        assertEquals("#3C8527", tokens.get("accent"));
        assertThrows(UnsupportedOperationException.class, () -> tokens.put("x", "#000000"));
        assertTrue(StitchDesignMdAndDtcgDriftOracle.parseDtcgHexTokens("{}").isEmpty());

        String completeMd = "## " + String.join("\n## ", StitchDesignMdAndDtcgDriftOracle.STITCH_9_SECTIONS);
        assertTrue(StitchDesignMdAndDtcgDriftOracle.missingStitchSections(completeMd).isEmpty());

        List<String> missing = StitchDesignMdAndDtcgDriftOracle.missingStitchSections("# Only One");
        assertEquals(9, missing.size());
        assertThrows(UnsupportedOperationException.class, () -> missing.add("extra"));
    }

    @Test
    void computesHexToRgbLuminanceContrastAndWcagAa() {
        assertArrayEquals(new int[] {0, 0, 0}, StitchDesignMdAndDtcgDriftOracle.hexToRgb("000000"));
        assertArrayEquals(new int[] {255, 255, 255}, StitchDesignMdAndDtcgDriftOracle.hexToRgb(" #FFFFFF "));
        assertEquals(0.0, StitchDesignMdAndDtcgDriftOracle.relativeLuminance("#000000"), 1e-9);
        assertEquals(1.0, StitchDesignMdAndDtcgDriftOracle.relativeLuminance("#FFFFFF"), 1e-9);
        assertEquals(21.0, StitchDesignMdAndDtcgDriftOracle.contrastRatio("#000000", "#FFFFFF"), 1e-6);

        assertTrue(StitchDesignMdAndDtcgDriftOracle.meetsWcagAa("#F8FAFC", "#0F172A", true));
        assertFalse(StitchDesignMdAndDtcgDriftOracle.meetsWcagAa("#1E293B", "#0F172A", true));
        assertTrue(StitchDesignMdAndDtcgDriftOracle.meetsWcagAa("#767676", "#FFFFFF", false));
        assertFalse(StitchDesignMdAndDtcgDriftOracle.meetsWcagAa("#999999", "#FFFFFF", false));

        String legacyBlue = "#" + "005" + "596";
        assertFalse(StitchDesignMdAndDtcgDriftOracle.meetsWcagAa("#FFFFFF", legacyBlue, true));
        assertFalse(StitchDesignMdAndDtcgDriftOracle.meetsWcagAa(legacyBlue, "#FFFFFF", false));
        assertFalse(StitchDesignMdAndDtcgDriftOracle.meetsWcagAa("005" + "596", "#FFFFFF", true));
        assertFalse(StitchDesignMdAndDtcgDriftOracle.meetsWcagAa("#FFFFFF", "005" + "596", false));
        assertThrows(IllegalArgumentException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.meetsWcagAa(legacyBlue, "bad", true));

        assertThrows(IllegalArgumentException.class, () -> StitchDesignMdAndDtcgDriftOracle.hexToRgb("#FFF"));
        assertThrows(IllegalArgumentException.class, () -> StitchDesignMdAndDtcgDriftOracle.hexToRgb("#+10000"));
        assertThrows(IllegalArgumentException.class, () -> StitchDesignMdAndDtcgDriftOracle.hexToRgb("#ZZZZZZ"));
    }

    @Test
    void findsNearestTokenAndEvaluatesOffTokenDrift() {
        Map<String, String> tokens = Map.of(
                "bg", "#0F172A",
                "fg", "#F8FAFC",
                "accent", "#3C8527");
        assertEquals("bg", StitchDesignMdAndDtcgDriftOracle.nearestToken("#10182B", tokens));
        assertEquals("fg", StitchDesignMdAndDtcgDriftOracle.nearestToken("F7F9FB", tokens));
        Map<String, String> tied = new LinkedHashMap<>();
        tied.put("zeta", "#000002");
        tied.put("alpha", "#000000");
        assertEquals("alpha", StitchDesignMdAndDtcgDriftOracle.nearestToken("#000001", tied));
        assertThrows(IllegalArgumentException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.nearestToken("#0F172A", Map.of()));

        StitchDesignMdAndDtcgDriftOracle.DriftReport within =
                StitchDesignMdAndDtcgDriftOracle.evaluateOffTokenDrift(List.of("#0F172A", " #10182b "), tokens, 1);
        assertEquals(1, within.offTokenCount());
        assertTrue(within.withinThreshold());
        assertEquals(List.of("#10182B->bg"), within.suggestions());
        assertThrows(UnsupportedOperationException.class, () -> within.suggestions().add("x"));

        StitchDesignMdAndDtcgDriftOracle.DriftReport exceeded =
                StitchDesignMdAndDtcgDriftOracle.evaluateOffTokenDrift(List.of("#10182B", "#F7F9FB"), tokens, 1);
        assertEquals(2, exceeded.offTokenCount());
        assertFalse(exceeded.withinThreshold());

        StitchDesignMdAndDtcgDriftOracle.DriftReport emptyTokens =
                StitchDesignMdAndDtcgDriftOracle.evaluateOffTokenDrift(List.of("10182B"), Map.of(), 0);
        assertEquals(1, emptyTokens.offTokenCount());
        assertFalse(emptyTokens.withinThreshold());
        assertTrue(emptyTokens.suggestions().isEmpty());

        assertThrows(IllegalArgumentException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.evaluateOffTokenDrift(List.of("#0F172A"), tokens, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new StitchDesignMdAndDtcgDriftOracle.DriftReport(-1, false, List.of()));

        HashMap<String, String> nullKeyMap = new HashMap<>();
        nullKeyMap.put(null, "#0F172A");
        assertThrows(NullPointerException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.nearestToken("#10182B", nullKeyMap));
        assertThrows(NullPointerException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.evaluateOffTokenDrift(List.of("#0F172A"), nullKeyMap, 0));
    }

    @Test
    void detectsMobileFontScaleOverflowAt360And390Viewports() {
        assertTrue(StitchDesignMdAndDtcgDriftOracle.hasMobileFontScaleOverflow(360, 412, 360, 1.25));
        assertTrue(StitchDesignMdAndDtcgDriftOracle.hasMobileFontScaleOverflow(360, 980, 980, 1.25));
        assertFalse(StitchDesignMdAndDtcgDriftOracle.hasMobileFontScaleOverflow(390, 390, 390, 1.25));
        assertFalse(StitchDesignMdAndDtcgDriftOracle.hasMobileFontScaleOverflow(360, 412, 360, 1.0));

        assertThrows(IllegalArgumentException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.hasMobileFontScaleOverflow(414, 414, 414, 1.25));
        assertThrows(IllegalArgumentException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.hasMobileFontScaleOverflow(360, -1, 360, 1.25));
        assertThrows(IllegalArgumentException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.hasMobileFontScaleOverflow(360, 360, 0, 1.25));
        assertThrows(IllegalArgumentException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.hasMobileFontScaleOverflow(360, 360, 360, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> StitchDesignMdAndDtcgDriftOracle.hasMobileFontScaleOverflow(360, 360, 360, 0.0));
    }
}
