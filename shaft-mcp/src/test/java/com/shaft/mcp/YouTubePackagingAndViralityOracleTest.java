package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 5 unit tests for YouTubePackagingAndViralityOracle (YTS-SHF-E1).
 */
class YouTubePackagingAndViralityOracleTest {

    @Test
    void testShelfTruncationBalancesBdiAndFitsMobileShorts() {
        var res = YouTubePackagingAndViralityOracle.simulateShelfTruncation(
                "سر <bdi dir=\"ltr\">PS2</bdi> المخفي في <bdi dir=\"ltr\">60fps</bdi>"
        );
        assertTrue(res.bidiBalanced());
        assertTrue(res.fitsDesktopHome());
        assertTrue(res.fitsMobileHome());
        assertTrue(res.fitsShortsShelf());
        assertEquals(0, res.defects().size());
    }

    @Test
    void testShelfTruncationFlagsOverridesUnbalancedIsolatesEmDashAndEmpty() {
        var res = YouTubePackagingAndViralityOracle.simulateShelfTruncation(
                "Injected \u202E title with <bdi dir=\"ltr\">unclosed tag"
        );
        assertFalse(res.bidiBalanced());
        assertTrue(res.defects().contains("RAW_BIDI_DIRECTIONAL_OVERRIDE_FORBIDDEN"));
        assertTrue(res.defects().contains("UNCLOSED_BDI_TAG"));

        var badClose = YouTubePackagingAndViralityOracle.simulateShelfTruncation(
                "a </bdi> <bdi\tdir=\"ltr\">ok</bdi> \u2069 \u2066 \u2014\u2014 \uD83D\uDE80 \u4E2D"
        );
        assertFalse(badClose.bidiBalanced());
        assertTrue(badClose.defects().contains("UNBALANCED_BDI_CLOSING_TAG"));
        assertTrue(badClose.defects().contains("UNBALANCED_UNICODE_BIDI_ISOLATE"));
        assertTrue(badClose.defects().contains("UNCLOSED_UNICODE_BIDI_ISOLATE"));
        assertTrue(badClose.defects().contains("HB5_EM_DASH_FORBIDDEN"));

        var interleaved = YouTubePackagingAndViralityOracle.simulateShelfTruncation("<bdi>\u2066</bdi>\u2069");
        assertFalse(interleaved.bidiBalanced());

        var unclosedMany = YouTubePackagingAndViralityOracle.simulateShelfTruncation("<bdi ".repeat(2000));
        assertTrue(unclosedMany.bidiBalanced());

        var empty = YouTubePackagingAndViralityOracle.simulateShelfTruncation(null);
        assertTrue(empty.defects().contains("EMPTY_VISIBLE_TITLE"));
        assertFalse(empty.fitsDesktopHome());
    }

    @Test
    void testShelfTruncationDetectsOverlongShortsTitle() {
        var res = YouTubePackagingAndViralityOracle.simulateShelfTruncation(
                "Why Every Enterprise Selenium WebDriver Grid Eventually Hits Socket Exhaustion"
        );
        assertFalse(res.fitsShortsShelf());
        assertFalse(res.fitsMobileHome());
    }

    @Test
    void testWcagSquintContrastCaliberTokens() {
        // Caliber Ink #181D27 over Calm Canvas #FFFFFF -> 16.88:1 AAA
        var pass = YouTubePackagingAndViralityOracle.computeWcagSquintContrast(0x181D27, 0xFFFFFF, 3);
        assertTrue(pass.passesAaNormal());
        assertTrue(pass.passesAaaBadge());
        assertTrue(pass.badgeWordsWithinCap());

        var low = YouTubePackagingAndViralityOracle.computeWcagSquintContrast(0x777777, 0x999999, 7);
        assertFalse(low.passesAaNormal());
        assertFalse(low.badgeWordsWithinCap());
        assertTrue(low.defects().contains("SQUINT_CONTRAST_BELOW_4_5"));
        assertTrue(low.defects().contains("THUMBNAIL_BADGE_WORD_COUNT_OUT_OF_1_TO_5"));
    }

    @Test
    void testLexicalDuplicationBlocksRepeatedTitleWordsAndEmDash() {
        var dup = YouTubePackagingAndViralityOracle.detectTitleThumbnailDuplication(
                "Why Selenium Tests Flake Under Load",
                "Selenium Tests Flake"
        );
        assertTrue(dup.contains("THUMBNAIL_REPEATS_TITLE_WORDS"));

        var distinct = YouTubePackagingAndViralityOracle.detectTitleThumbnailDuplication(
                "Why Selenium Tests Flake Under Load",
                "ZERO SLEEP()"
        );
        assertEquals(0, distinct.size());

        var emDash = YouTubePackagingAndViralityOracle.detectTitleThumbnailDuplication("A\u2014B", null);
        assertTrue(emDash.contains("HB5_EM_DASH_FORBIDDEN"));
    }

    @Test
    void testViralityGateShipFixKillAnd48hLag() {
        var zeroWords = YouTubePackagingAndViralityOracle.computeWcagSquintContrast(0x000000, 0xFFFFFF, 0);
        assertFalse(zeroWords.badgeWordsWithinCap());

        // #767776 on #FFFFFF has raw WCAG ratio ~4.496 (rounds to 4.50, must fail AA)
        var nearEdge = YouTubePackagingAndViralityOracle.computeWcagSquintContrast(0x767776, 0xFFFFFF, 2);
        assertEquals(4.5, nearEdge.contrastRatio(), 1e-9);
        assertFalse(nearEdge.passesAaNormal());

        var nanGate = YouTubePackagingAndViralityOracle.validateViralityAndRetentionGate(
                5, true, true, 1, Double.NaN, -1.0, true,
                Double.NaN, -14.0, -1.8, true,
                null, false
        );
        assertEquals("FIX", nanGate.verdict());
        assertTrue(nanGate.findings().contains("G5_SQUINT_CONTRAST_BELOW_4_5"));
        assertTrue(nanGate.findings().contains("G6_STATIC_SPAN_EXCEEDS_LIMIT"));
        assertTrue(nanGate.findings().contains("G7_BROADCAST_AUDIO_OUT_OF_RANGE"));

        List<Double> badCurve = new ArrayList<>(Collections.nCopies(101, 50.0));
        badCurve.set(10, Double.NaN);
        var invalidCurve = YouTubePackagingAndViralityOracle.validateViralityAndRetentionGate(
                5, true, true, 1, 8.5, 2.0, true,
                -16.0, -14.0, -1.8, true,
                badCurve, false
        );
        assertEquals("INVALID_RETENTION_DATA", invalidCurve.analyticsLagStatus());

        var lagNull = YouTubePackagingAndViralityOracle.validateViralityAndRetentionGate(
                5, true, true, 1, 8.5, 2.4, true,
                -16.0, -14.0, -1.8, true,
                null, true
        );
        assertEquals("NOT_RETURNED_48H_LAG", lagNull.analyticsLagStatus());

        var longFormSlow = YouTubePackagingAndViralityOracle.validateViralityAndRetentionGate(
                5, true, true, 1, 8.5, 10.0, false,
                -16.0, -13.5, -1.8, true,
                null, false
        );
        assertEquals("FIX", longFormSlow.verdict());
        assertTrue(longFormSlow.findings().contains("G6_STATIC_SPAN_EXCEEDS_LIMIT"));
        assertEquals("UNAVAILABLE", longFormSlow.analyticsLagStatus());

        var lagShip = YouTubePackagingAndViralityOracle.validateViralityAndRetentionGate(
                5, true, true, 1, 8.5, 2.4, true,
                -16.0, -14.0, -1.8, true,
                Collections.emptyList(), true
        );
        assertEquals("SHIP", lagShip.verdict());
        assertEquals("NOT_RETURNED_48H_LAG", lagShip.analyticsLagStatus());

        var fix = YouTubePackagingAndViralityOracle.validateViralityAndRetentionGate(
                3, true, true, 2, 3.5, 4.0, true,
                -18.0, -12.0, -0.5, true,
                List.of(100.0, 95.0), false
        );
        assertEquals("FIX", fix.verdict());
        assertEquals("UNAVAILABLE", fix.analyticsLagStatus());
        assertTrue(fix.findings().contains("G2_FEWER_THAN_5_PACKAGING_PAIRS"));
        assertTrue(fix.findings().contains("G4_SINGLE_VARIABLE_ISOLATION_REQUIRED"));
        assertTrue(fix.findings().contains("G5_SQUINT_CONTRAST_BELOW_4_5"));
        assertTrue(fix.findings().contains("G6_STATIC_SPAN_EXCEEDS_LIMIT"));
        assertTrue(fix.findings().contains("G7_BROADCAST_AUDIO_OUT_OF_RANGE"));

        var kill = YouTubePackagingAndViralityOracle.validateViralityAndRetentionGate(
                5, false, false, 1, 8.5, 2.4, true,
                -16.0, -14.0, -1.8, false,
                Collections.emptyList(), false
        );
        assertEquals("KILL", kill.verdict());
        assertTrue(kill.findings().contains("G1_MISSING_OUTLIER_OR_COMMENT_DEMAND"));
        assertTrue(kill.findings().contains("G3_DELIVER_PROMISE_BROKEN"));
        assertTrue(kill.findings().contains("G8_ADR008_DRAFT_ONLY_CEILING_BREACH"));
    }

    @Test
    void testRetentionCurveDetectsFivePointCliffs() {
        List<Double> curve = new ArrayList<>(101);
        for (int i = 0; i < 101; i++) {
            double v = 100.0 - (i * 0.2);
            if (i >= 42) {
                v -= 6.5;
            }
            curve.add(v);
        }
        var rep = YouTubePackagingAndViralityOracle.validateViralityAndRetentionGate(
                5, true, true, 1, 7.1, 6.0, false,
                -16.0, -14.0, -1.6, true,
                curve, false
        );
        assertEquals("SHIP", rep.verdict());
        assertEquals("READY_101_BINS", rep.analyticsLagStatus());
        assertEquals(1, rep.detectedCliffCount());
        assertEquals(42, rep.cliffBins().get(0));
    }
}
