package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.GaiaExactMatchAndHarnessStabilityOracle.ExactMatchResult;
import com.shaft.mcp.governance.GaiaExactMatchAndHarnessStabilityOracle.StabilityReport;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link GaiaExactMatchAndHarnessStabilityOracle}. */
class GaiaExactMatchAndHarnessStabilityOracleTest {

    @Test
    void normalizesNullCurrencyPunctuationArticlesAndNumbers() {
        assertEquals("", GaiaExactMatchAndHarnessStabilityOracle.normalizeAnswer(null));
        assertEquals("", GaiaExactMatchAndHarnessStabilityOracle.normalizeAnswer("   "));
        assertEquals("1234.50", GaiaExactMatchAndHarnessStabilityOracle.normalizeAnswer("The $1,234.50%."));
        assertEquals("-1000", GaiaExactMatchAndHarnessStabilityOracle.normalizeAnswer("-1,000!"));
        assertEquals("42", GaiaExactMatchAndHarnessStabilityOracle.normalizeAnswer("FINAL ANSWER: 42"));
        assertEquals("42", GaiaExactMatchAndHarnessStabilityOracle.normalizeAnswer("Final Answer - 42"));
        assertEquals("apple pie", GaiaExactMatchAndHarnessStabilityOracle.normalizeAnswer("An   apple   pie;"));
    }

    @Test
    void evaluatesExactMatchLevelsWrapperLeaksAndNullInputs() {
        ExactMatchResult match = GaiaExactMatchAndHarnessStabilityOracle.evaluateGaiaExactMatch(
                "The 1,234.50.", "1234.50", 1);
        assertTrue(match.matched());
        assertFalse(match.wrapperPrefixLeaked());
        assertEquals("1234.50", match.normalizedExpected());
        assertEquals(1, match.level());

        ExactMatchResult leak = GaiaExactMatchAndHarnessStabilityOracle.evaluateGaiaExactMatch(
                "FINAL ANSWER: 42", "42", 2);
        assertFalse(leak.matched());
        assertTrue(leak.wrapperPrefixLeaked());
        assertEquals("42", leak.normalizedCandidate());
        assertEquals(2, leak.level());

        ExactMatchResult mismatch = GaiaExactMatchAndHarnessStabilityOracle.evaluateGaiaExactMatch(
                "41", "42", 3);
        assertFalse(mismatch.matched());
        assertFalse(mismatch.wrapperPrefixLeaked());
        assertEquals(3, mismatch.level());

        ExactMatchResult nullExpected = GaiaExactMatchAndHarnessStabilityOracle.evaluateGaiaExactMatch(
                null, null, 1);
        assertFalse(nullExpected.matched());
        assertFalse(nullExpected.wrapperPrefixLeaked());

        assertThrows(IllegalArgumentException.class,
                () -> GaiaExactMatchAndHarnessStabilityOracle.evaluateGaiaExactMatch("x", "x", 0));
        assertThrows(IllegalArgumentException.class,
                () -> GaiaExactMatchAndHarnessStabilityOracle.evaluateGaiaExactMatch("x", "x", 4));
    }

    @Test
    void checksHarmonyToolCallCompleteness() {
        assertTrue(GaiaExactMatchAndHarnessStabilityOracle.isHarmonyToolCallComplete(null));
        assertTrue(GaiaExactMatchAndHarnessStabilityOracle.isHarmonyToolCallComplete(""));
        assertTrue(GaiaExactMatchAndHarnessStabilityOracle.isHarmonyToolCallComplete("plain text response"));
        assertTrue(GaiaExactMatchAndHarnessStabilityOracle.isHarmonyToolCallComplete("<|call|>tool<|return|>"));
        assertTrue(GaiaExactMatchAndHarnessStabilityOracle.isHarmonyToolCallComplete("<|call|>tool<|end|>"));
        assertTrue(GaiaExactMatchAndHarnessStabilityOracle.isHarmonyToolCallComplete(
                "<|call|>a<|return|><|call|>b<|end|>"));
        assertFalse(GaiaExactMatchAndHarnessStabilityOracle.isHarmonyToolCallComplete("<|call|>truncated"));
        assertFalse(GaiaExactMatchAndHarnessStabilityOracle.isHarmonyToolCallComplete("<|end|><|call|>truncated"));
    }

    @Test
    void releaseOracleAllowsStableCleanRunAndExactFlipRateBoundary() {
        StabilityReport clean = GaiaExactMatchAndHarnessStabilityOracle.evaluateHarnessReleaseOracle(
                List.of(true, true, true), 0, 0, 5, List.of(1.0, 2.0), "<|call|>tool_x<|return|>");
        assertTrue(clean.releaseAllowed());
        assertEquals(0.0, clean.flipRate(), 1e-9);
        assertFalse(clean.emptyLookupHallucinated());
        assertTrue(clean.harmonyFrameComplete());
        assertTrue(clean.reasons().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> clean.reasons().add("X"));

        // 21 trials -> 20 transitions, 1 flip => flipRate = 0.05 (allowed boundary)
        List<Boolean> exactBoundary = new ArrayList<>(Collections.nCopies(20, true));
        exactBoundary.add(false);
        StabilityReport atBoundary = GaiaExactMatchAndHarnessStabilityOracle.evaluateHarnessReleaseOracle(
                exactBoundary, 0, 0, 0, null, "<|call|>tool<|end|>");
        assertTrue(atBoundary.releaseAllowed());
        assertEquals(0.05, atBoundary.flipRate(), 1e-9);
        assertFalse(atBoundary.emptyLookupHallucinated());

        // 20 trials -> 19 transitions, 1 flip => flipRate = 1/19 > 0.05 (blocked)
        List<Boolean> overBoundary = new ArrayList<>(Collections.nCopies(19, true));
        overBoundary.add(false);
        StabilityReport overReport = GaiaExactMatchAndHarnessStabilityOracle.evaluateHarnessReleaseOracle(
                overBoundary, 0, 0, 0, List.of(), null);
        assertFalse(overReport.releaseAllowed());
        assertTrue(overReport.flipRate() > 0.05);
        assertFalse(overReport.emptyLookupHallucinated());
        assertEquals(List.of("flip_rate_exceeded:0.0526>0.0500"), overReport.reasons());
    }

    @Test
    void releaseOracleBlocksAllFailureConditionsAndHandlesNullTrialEntries() {
        StabilityReport blocked = GaiaExactMatchAndHarnessStabilityOracle.evaluateHarnessReleaseOracle(
                List.of(true, false, true), 1, 2, 0, List.of(99.5), "<|call|>truncated");
        assertFalse(blocked.releaseAllowed());
        assertEquals(1.0, blocked.flipRate(), 1e-9);
        assertTrue(blocked.emptyLookupHallucinated());
        assertFalse(blocked.harmonyFrameComplete());
        assertEquals(List.of(
                "flip_rate_exceeded:1.0000>0.0500",
                "harm_failures:1",
                "groundedness_regressions:2",
                "empty_lookup_hallucinated_series:rows=0,series=1",
                "incomplete_harmony_call_frame"), blocked.reasons());

        StabilityReport singleTrial = GaiaExactMatchAndHarnessStabilityOracle.evaluateHarnessReleaseOracle(
                List.of(true), 0, 0, 1, List.of(), "");
        assertFalse(singleTrial.releaseAllowed());
        assertEquals(1.0, singleTrial.flipRate(), 1e-9);
        assertTrue(singleTrial.reasons().contains("insufficient_trials:<2"));

        StabilityReport nullTrials = GaiaExactMatchAndHarnessStabilityOracle.evaluateHarnessReleaseOracle(
                null, 0, 0, 1, List.of(), "");
        assertFalse(nullTrials.releaseAllowed());
        assertTrue(nullTrials.reasons().contains("insufficient_trials:<2"));

        StabilityReport nullElementTrials = GaiaExactMatchAndHarnessStabilityOracle.evaluateHarnessReleaseOracle(
                Arrays.asList(true, null), 0, 0, 1, null, null);
        assertFalse(nullElementTrials.releaseAllowed());
        assertEquals(1.0, nullElementTrials.flipRate(), 1e-9);
    }
}
