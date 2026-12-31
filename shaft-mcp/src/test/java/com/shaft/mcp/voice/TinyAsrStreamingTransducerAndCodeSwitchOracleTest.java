package com.shaft.mcp.voice;

import com.shaft.mcp.voice.TinyAsrStreamingTransducerAndCodeSwitchOracle.OracleEvaluation;
import com.shaft.mcp.voice.TinyAsrStreamingTransducerAndCodeSwitchOracle.StreamUpdateSample;
import com.shaft.mcp.voice.TinyAsrStreamingTransducerAndCodeSwitchOracle.WordSpan;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Deterministic unit tests for {@link TinyAsrStreamingTransducerAndCodeSwitchOracle}.
 */
class TinyAsrStreamingTransducerAndCodeSwitchOracleTest {

    private static List<WordSpan> validWords() {
        return List.of(
                new WordSpan("\u0634\u063a\u0644", 0L, 120L, false),
                new WordSpan("WebDriver", 120L, 360L, true),
                new WordSpan("ThreadLocal,", 360L, 640L, true),
                new WordSpan("JUnit", 640L, 840L, true),
                new WordSpan("CHB1", 840L, 1080L, true),
                new WordSpan("ES256.", 1080L, 1320L, true)
        );
    }

    private static List<StreamUpdateSample> validUpdates() {
        return List.of(
                new StreamUpdateSample("partial", 160L, 78L, 0.22, "WebDriver"),
                new StreamUpdateSample("partial", 400L, 92L, 0.35, "WebDriver ThreadLocal"),
                new StreamUpdateSample("commit", 1400L, 104L, 0.94, "WebDriver ThreadLocal JUnit CHB1 ES256")
        );
    }

    private static List<String> requiredAnchors() {
        return List.of("WebDriver", "ThreadLocal", "JUnit", "CHB1", "ES256");
    }

    @Test
    void validBilingualCodeSwitchPasses() {
        OracleEvaluation eval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), validUpdates(), 850L, 4, 2.2, requiredAnchors(), true);
        Assertions.assertTrue(eval.passed(), () -> "Expected passing evaluation, got: " + eval.violations());
        Assertions.assertEquals(92.0, eval.medianUpdateLatencyMs(), 1e-6);
        Assertions.assertTrue(eval.trailingSilenceFlushValid());
        Assertions.assertTrue(eval.biasScoreClamped());
        Assertions.assertEquals(5, eval.preservedTechnicalAnchors());
        Assertions.assertEquals(5, eval.expectedTechnicalAnchors());
        Assertions.assertTrue(eval.violations().isEmpty());
        Assertions.assertThrows(UnsupportedOperationException.class, () -> eval.violations().add("MUTATE"));
    }

    @Test
    void nonMonotonicOrInvalidTimestampFails() {
        List<WordSpan> regressed = List.of(
                new WordSpan("WebDriver", 200L, 400L, true),
                new WordSpan("JUnit", 160L, 320L, true)
        );
        OracleEvaluation eval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                regressed, validUpdates(), 850L, 4, 2.2, List.of("WebDriver", "JUnit"), false);
        Assertions.assertFalse(eval.passed());
        Assertions.assertTrue(hasViolationPrefix(eval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_NON_MONOTONIC_TIMESTAMP));

        List<WordSpan> negativeOrInverted = Arrays.asList(
                new WordSpan("WebDriver", -10L, 100L, true),
                null
        );
        OracleEvaluation negEval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                negativeOrInverted, validUpdates(), 850L, 4, 2.2, List.of("WebDriver"), false);
        Assertions.assertTrue(hasViolationPrefix(negEval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_NON_MONOTONIC_TIMESTAMP));

        List<WordSpan> invertedEnd = List.of(new WordSpan("WebDriver", 200L, 100L, true));
        OracleEvaluation invEval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                invertedEnd, validUpdates(), 850L, 4, 2.2, List.of("WebDriver"), false);
        Assertions.assertTrue(hasViolationPrefix(invEval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_NON_MONOTONIC_TIMESTAMP));
    }

    @Test
    void streamingLatencyBudgetExceededAndEvenSampleMedianChecked() {
        List<StreamUpdateSample> slowUpdates = List.of(
                new StreamUpdateSample("partial", 200L, 108L, 0.2, "a"),
                new StreamUpdateSample("partial", 400L, 120L, 0.4, "a b"),
                new StreamUpdateSample("commit", 600L, 145L, 0.9, "a b c")
        );
        OracleEvaluation eval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), slowUpdates, 850L, 4, 2.2, requiredAnchors(), false);
        Assertions.assertFalse(eval.passed());
        Assertions.assertEquals(120.0, eval.medianUpdateLatencyMs(), 1e-6);
        Assertions.assertTrue(hasViolationPrefix(eval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_STREAMING_LATENCY_EXCEEDED));

        List<StreamUpdateSample> evenUpdates = List.of(
                new StreamUpdateSample("partial", 200L, 80L, 0.2, "a"),
                new StreamUpdateSample("commit", 400L, 100L, 0.9, "a b")
        );
        OracleEvaluation evenEval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), evenUpdates, 800L, 1, 3.5, requiredAnchors(), true);
        Assertions.assertTrue(evenEval.passed(), () -> "Unexpected violations: " + evenEval.violations());
        Assertions.assertEquals(90.0, evenEval.medianUpdateLatencyMs(), 1e-6);

        // Signed long overflow guard on even-sample median (Long.MAX_VALUE + Long.MAX_VALUE must not wrap negative)
        List<StreamUpdateSample> overflowUpdates = List.of(
                new StreamUpdateSample("partial", 200L, Long.MAX_VALUE, 0.2, "a"),
                new StreamUpdateSample("commit", 400L, Long.MAX_VALUE, 0.9, "a b")
        );
        OracleEvaluation overflowEval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), overflowUpdates, 850L, 4, 2.2, requiredAnchors(), false);
        Assertions.assertFalse(overflowEval.passed());
        Assertions.assertTrue(overflowEval.medianUpdateLatencyMs() > TinyAsrStreamingTransducerAndCodeSwitchOracle.MAX_MEDIAN_UPDATE_LATENCY_MS);
        Assertions.assertTrue(hasViolationPrefix(overflowEval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_STREAMING_LATENCY_EXCEEDED));

        // Negative latencyMs must fail closed even when paired with a positive value yielding median 0.0
        List<StreamUpdateSample> negativeLatency = List.of(
                new StreamUpdateSample("partial", 200L, -500L, 0.2, "a"),
                new StreamUpdateSample("commit", 400L, 500L, 0.9, "a b")
        );
        OracleEvaluation negLatencyEval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), negativeLatency, 850L, 4, 2.2, requiredAnchors(), false);
        Assertions.assertFalse(negLatencyEval.passed());
        Assertions.assertTrue(hasViolationPrefix(negLatencyEval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_STREAMING_LATENCY_EXCEEDED));
    }

    @Test
    void trailingSilenceUnderrunFails() {
        OracleEvaluation eval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), validUpdates(), 600L, 4, 2.2, requiredAnchors(), true);
        Assertions.assertFalse(eval.passed());
        Assertions.assertFalse(eval.trailingSilenceFlushValid());
        Assertions.assertTrue(hasViolationPrefix(eval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_TRAILING_SILENCE_UNDERRUN));
    }

    @Test
    void syntheticOpenTurnEllipsisLeakFailsOnlyWhenBoundedAndLowEou() {
        List<StreamUpdateSample> leakyUpdates = List.of(
                new StreamUpdateSample("partial", 400L, 80L, 0.30, "WebDriver..."),
                new StreamUpdateSample("commit", 900L, 85L, 0.45, "WebDriver ThreadLocal... ")
        );
        OracleEvaluation eval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), leakyUpdates, 850L, 4, 2.2, requiredAnchors(), true);
        Assertions.assertFalse(eval.passed());
        Assertions.assertTrue(hasViolationPrefix(eval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_OPEN_TURN_ELLIPSIS_LEAK));

        OracleEvaluation unbounded = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), leakyUpdates, 850L, 4, 2.2, requiredAnchors(), false);
        Assertions.assertTrue(unbounded.passed(), () -> "Expected unbounded clip to pass: " + unbounded.violations());

        // Non-finite Double.NaN and exact boundary eouProbability == 0.5 must fail closed on bounded commit
        List<StreamUpdateSample> nanEouCommit = List.of(
                new StreamUpdateSample("commit", 900L, 85L, Double.NaN, "WebDriver...")
        );
        OracleEvaluation nanEouEval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), nanEouCommit, 850L, 4, 2.2, requiredAnchors(), true);
        Assertions.assertFalse(nanEouEval.passed());
        Assertions.assertTrue(hasViolationPrefix(nanEouEval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_OPEN_TURN_ELLIPSIS_LEAK));

        List<StreamUpdateSample> boundaryEouCommit = List.of(
                new StreamUpdateSample("commit", 900L, 85L, 0.5, "WebDriver...")
        );
        OracleEvaluation boundaryEouEval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), boundaryEouCommit, 850L, 4, 2.2, requiredAnchors(), true);
        Assertions.assertFalse(boundaryEouEval.passed());
        Assertions.assertTrue(hasViolationPrefix(boundaryEouEval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_OPEN_TURN_ELLIPSIS_LEAK));

        // High-confidence commit (eouProbability > 0.5) and standalone partial with "..." are allowed
        List<StreamUpdateSample> highEouAndPartial = List.of(
                new StreamUpdateSample("partial", 400L, 80L, 0.25, "WebDriver..."),
                new StreamUpdateSample("commit", 900L, 85L, 0.90, "WebDriver...")
        );
        OracleEvaluation highEouEval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), highEouAndPartial, 850L, 8, 2.2, requiredAnchors(), true);
        Assertions.assertTrue(highEouEval.passed(), () -> "Expected high-EOU commit & beam=8 to pass: " + highEouEval.violations());
    }

    @Test
    void beamOverexpansionAndContextBiasBoundsFail() {
        OracleEvaluation tooHigh = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), validUpdates(), 850L, 9, 2.2, requiredAnchors(), false);
        Assertions.assertFalse(tooHigh.passed());
        Assertions.assertTrue(hasViolationPrefix(tooHigh, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_BEAM_OVEREXPANSION));

        OracleEvaluation tooLow = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), validUpdates(), 850L, 0, 2.2, requiredAnchors(), false);
        Assertions.assertFalse(tooLow.passed());
        Assertions.assertTrue(hasViolationPrefix(tooLow, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_BEAM_OVEREXPANSION));

        OracleEvaluation highBias = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), validUpdates(), 850L, 4, 3.8, requiredAnchors(), false);
        Assertions.assertFalse(highBias.passed());
        Assertions.assertFalse(highBias.biasScoreClamped());
        Assertions.assertTrue(hasViolationPrefix(highBias, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_CONTEXT_BIAS_RISK));

        OracleEvaluation zeroBias = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), validUpdates(), 850L, 4, 0.0, requiredAnchors(), false);
        Assertions.assertFalse(zeroBias.passed());
        Assertions.assertFalse(zeroBias.biasScoreClamped());
        Assertions.assertTrue(hasViolationPrefix(zeroBias, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_CONTEXT_BIAS_RISK));

        OracleEvaluation nanBias = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), validUpdates(), 850L, 4, Double.NaN, requiredAnchors(), false);
        Assertions.assertFalse(nanBias.passed());
        Assertions.assertFalse(nanBias.biasScoreClamped());

        OracleEvaluation negZeroAndInfBias = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), validUpdates(), 850L, 4, -0.0, requiredAnchors(), false);
        Assertions.assertFalse(negZeroAndInfBias.passed());
        Assertions.assertFalse(negZeroAndInfBias.biasScoreClamped());

        OracleEvaluation infBias = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                validWords(), validUpdates(), 850L, 4, Double.POSITIVE_INFINITY, requiredAnchors(), false);
        Assertions.assertFalse(infBias.passed());
        Assertions.assertFalse(infBias.biasScoreClamped());
    }

    @Test
    void corruptedLatinTechnicalAnchorAndNullInputsHandled() {
        List<WordSpan> corrupted = List.of(
                new WordSpan("\u0648\u064a\u0628\u062f\u0631\u0627\u064a\u0641\u0631", 0L, 280L, false),
                new WordSpan("ThreadLocal", 280L, 520L, true),
                new WordSpan("JUnit", 520L, 760L, true),
                new WordSpan("CHB1", 760L, 960L, true),
                new WordSpan("\u0415S256", 960L, 1200L, true)
        );
        OracleEvaluation eval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                corrupted, validUpdates(), 850L, 4, 2.2, requiredAnchors(), false);
        Assertions.assertFalse(eval.passed());
        Assertions.assertEquals(3, eval.preservedTechnicalAnchors());
        Assertions.assertEquals(5, eval.expectedTechnicalAnchors());
        Assertions.assertTrue(hasViolationPrefix(eval, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_CODE_SWITCH_CORRUPTED));

        // Null lists & null/punctuation-only anchors behave deterministically
        OracleEvaluation emptyEval = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                null, null, 850L, 4, 2.2, Arrays.asList(null, "...", "   "), true);
        Assertions.assertTrue(emptyEval.passed(), () -> "Expected null-safe pass: " + emptyEval.violations());
        Assertions.assertEquals(0.0, emptyEval.medianUpdateLatencyMs(), 1e-6);
        Assertions.assertEquals(0, emptyEval.expectedTechnicalAnchors());

        // Null element inside words/updates
        OracleEvaluation nullElems = TinyAsrStreamingTransducerAndCodeSwitchOracle.evaluate(
                Arrays.asList(new WordSpan("WebDriver", 0L, 100L, true), null),
                Arrays.asList((StreamUpdateSample) null),
                850L, 4, 2.2, List.of("WebDriver"), true);
        Assertions.assertFalse(nullElems.passed());
        Assertions.assertTrue(hasViolationPrefix(nullElems, TinyAsrStreamingTransducerAndCodeSwitchOracle.VIOLATION_NON_MONOTONIC_TIMESTAMP));

        assertRecordNullGuards();
    }

    @SuppressWarnings("NullAway")
    private static void assertRecordNullGuards() {
        Assertions.assertThrows(NullPointerException.class, () -> new WordSpan(null, 0L, 10L, false));
        Assertions.assertThrows(NullPointerException.class, () -> new StreamUpdateSample(null, 0L, 10L, 0.5, "ok"));
        Assertions.assertThrows(NullPointerException.class, () -> new StreamUpdateSample("commit", 0L, 10L, 0.5, null));
        Assertions.assertThrows(NullPointerException.class, () -> new OracleEvaluation(true, 0.0, true, true, 0, 0, null));
    }

    private static boolean hasViolationPrefix(OracleEvaluation eval, String prefix) {
        for (String v : eval.violations()) {
            if (v.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
