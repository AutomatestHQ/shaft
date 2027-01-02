package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link EgyptianDialectAndHarakatRetentionOracle}. */
class EgyptianDialectAndHarakatRetentionOracleTest {

    @Test
    void enforcesDialectRetentionRulesAndNullSafety() {
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isDialectRetained(null, "ar", true));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isDialectRetained("arz", null, true));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isDialectRetained(" ARZ ", " ar ", true));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isDialectRetained("arz", "ar", false));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isDialectRetained("arz", "arz", false));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isDialectRetained("avl", "ar", false));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isDialectRetained("avl", "avl", false));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isDialectRetained("en", "en", false));
    }

    @Test
    void identifiesCombiningMarkBoundaries() {
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isCombiningMark('\u064A'));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isCombiningMark('\u064B'));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isCombiningMark('\u065F'));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isCombiningMark('\u0660'));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isCombiningMark('\u0670'));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isCombiningMark('\u0671'));
    }

    @Test
    void validatesChunkHarakatIntegrity() {
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.areChunksHarakatSafe(null));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.areChunksHarakatSafe(List.of()));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.areChunksHarakatSafe(Arrays.asList("مَرْ", null)));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.areChunksHarakatSafe(List.of("مَرْ", "")));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.areChunksHarakatSafe(List.of("مَر", "\u064Eحَباً")));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.areChunksHarakatSafe(List.of("مَرْحَباً", "بِكُمْ")));
    }

    @Test
    void enforcesHardVramCeilingAndCheckpointing() {
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isVramWithinCeiling(-1, true));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isVramWithinCeiling(0, true));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isVramWithinCeiling(2150, true));
        assertTrue(EgyptianDialectAndHarakatRetentionOracle.isVramWithinCeiling(4740, true));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isVramWithinCeiling(4741, true));
        assertFalse(EgyptianDialectAndHarakatRetentionOracle.isVramWithinCeiling(2150, false));
    }
}
