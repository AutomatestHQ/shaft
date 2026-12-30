package com.shaft.mcp.evidence;

import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.DecisionScore;
import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.EvalRow;
import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.LlmSpan;
import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.PairedComparison;
import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.RowState;
import com.shaft.mcp.evidence.AgentTrajectoryOtelAndEvalOracle.AtqlClause;
import com.shaft.mcp.evidence.AgentTrajectoryOtelAndEvalOracle.ReleaseProofVerdict;
import com.shaft.mcp.evidence.AgentTrajectoryOtelAndEvalOracle.Span;
import com.shaft.mcp.evidence.StrataMoeTelemetryAndGolden36Oracle.AbbaParityResult;
import com.shaft.mcp.evidence.StrataMoeTelemetryAndGolden36Oracle.Golden36Result;
import com.shaft.mcp.evidence.StrataMoeTelemetryAndGolden36Oracle.TierUsage;
import com.shaft.mcp.gate.AgentTestIntegrityAndAssertionStrengthOracle;
import com.shaft.mcp.gate.AgentTestIntegrityAndAssertionStrengthOracle.AssertionTier;
import com.shaft.mcp.gate.AgentTestIntegrityAndAssertionStrengthOracle.AuditReport;
import com.shaft.mcp.gate.AgentTestIntegrityAndAssertionStrengthOracle.TestMethod;
import com.shaft.mcp.gate.AgentTestIntegrityAndAssertionStrengthOracleTest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 5 Surefire runner exercising all four pure-JDK 17 Wave STR, OVM, FAG, and SKY
 * standalone suites alongside exhaustive boundary, security, and negative-path assertions.
 */
final class WaveStrOvmFagSkyOraclesJUnitTest {

    private static final String TEST_ANN = "@" + "Test";
    private static final String DISABLED_FQN = "@" + "org.junit.jupiter.api.Disabled";

    @Test
    void runsAllFourPureJdkStandaloneSuites() {
        assertDoesNotThrow(() -> StrataMoeTelemetryAndGolden36OracleTest.main(new String[0]));
        assertDoesNotThrow(() -> AgentCapabilityTraceAndEvalMatrixOracleTest.main(new String[0]));
        assertDoesNotThrow(() -> AgentTrajectoryOtelAndEvalOracleTest.main(new String[0]));
        assertDoesNotThrow(() -> AgentTestIntegrityAndAssertionStrengthOracleTest.main(new String[0]));
    }

    @Test
    void coversStrataTelemetryGolden36AndAbbaEdgeCases() {
        TierUsage zeroDrafts = new TierUsage(0.5, 0, 0, 0, 0, 10.0, 1000);
        assertEquals(0.0, zeroDrafts.mtpAcceptRatio());
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(zeroDrafts));
        assertEquals(0.0, new TierUsage(0.5, 0, 0, -5, 10, 10.0, 1000).mtpAcceptRatio());
        assertEquals(1.0, new TierUsage(0.5, 0, 0, 20, 10, 10.0, 1000).mtpAcceptRatio());
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(
                new TierUsage(Double.NaN, 1, 1, 1, 1, 10.0, 1000)));
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(
                new TierUsage(-0.1, 1, 1, 1, 1, 10.0, 1000)));
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(
                new TierUsage(1.1, 1, 1, 1, 1, 10.0, 1000)));
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(
                new TierUsage(0.8, 1, 1, 1, 1, -1.0, 1000)));
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(
                new TierUsage(0.8, -1, 1, 1, 1, 10.0, 1000)));
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(
                new TierUsage(0.8, 1, -1, 1, 1, 10.0, 1000)));
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(
                new TierUsage(0.8, 1, 1, -1, 1, 10.0, 1000)));
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(
                new TierUsage(0.8, 1, 1, 2, 1, 10.0, 1000)));
        assertFalse(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(
                new TierUsage(0.8, 1, 1, 1, 1, 10.0, -1)));

        Golden36Result nonFinite = StrataMoeTelemetryAndGolden36Oracle.evaluateGolden36(Double.NaN, 0.0, 0.9);
        assertFalse(nonFinite.passed());
        assertEquals("non_finite_metric", nonFinite.reason());

        Golden36Result negativeKld = StrataMoeTelemetryAndGolden36Oracle.evaluateGolden36(-0.01, 0.0, 0.9);
        assertFalse(negativeKld.passed());
        assertEquals("invalid_metric_range", negativeKld.reason());

        Golden36Result lowBaseline = StrataMoeTelemetryAndGolden36Oracle.evaluateGolden36(0.01, 0.0, 0.50);
        assertFalse(lowBaseline.passed());
        assertEquals("baseline_confidence_below_threshold", lowBaseline.reason());

        Golden36Result flipExceeded = StrataMoeTelemetryAndGolden36Oracle.evaluateGolden36(0.01, 0.005, 0.9);
        assertFalse(flipExceeded.passed());
        assertEquals("high_conf_flip_exceeded", flipExceeded.reason());

        AbbaParityResult nonFiniteAbba = StrataMoeTelemetryAndGolden36Oracle.evaluateAbba(Double.NaN, 1, 1, 1, 1.1);
        assertFalse(nonFiniteAbba.significant());
        assertEquals(0.0, nonFiniteAbba.speedupRatio());

        AbbaParityResult negativeAbba = StrataMoeTelemetryAndGolden36Oracle.evaluateAbba(-10.0, 100.0, 100.0, 12.0, 1.5);
        assertFalse(negativeAbba.significant());
        assertEquals(0.0, negativeAbba.speedupRatio());

        AbbaParityResult zeroMinRatio = StrataMoeTelemetryAndGolden36Oracle.evaluateAbba(50.0, 10.0, 10.0, 50.0, 0.0);
        assertFalse(zeroMinRatio.significant());

        AbbaParityResult zeroBaseAbba = StrataMoeTelemetryAndGolden36Oracle.evaluateAbba(0.0, 10.0, 10.0, 0.0, 1.1);
        assertFalse(zeroBaseAbba.significant());
        assertEquals(0.0, zeroBaseAbba.speedupRatio());
    }

    @Test
    void coversOvmSpanValidationLocatorScoringAndPairedEvalEdgeCases() {
        assertThrows(IllegalArgumentException.class,
                () -> new LlmSpan("s1", "scope", null, 10, 10, 200L, 100L));
        assertThrows(IllegalArgumentException.class,
                () -> new LlmSpan("s1", "scope", null, -1, 10, 100L, 200L));
        assertThrows(IllegalArgumentException.class,
                () -> new LlmSpan("s1", "scope", null, 10, -1, 100L, 200L));

        // Distinct non-blank genAiResponseIds must NOT collapse even when tokens and timestamps overlap.
        List<LlmSpan> distinctRespIds = AgentCapabilityTraceAndEvalMatrixOracle.deduplicateLlmSpans(List.of(
                new LlmSpan("a", "s1", "resp-A", 10, 20, 100L, 200L),
                new LlmSpan("b", "s2", "resp-B", 10, 20, 150L, 250L)));
        assertEquals(2, distinctRespIds.size());

        List<LlmSpan> dedupedNullResp = AgentCapabilityTraceAndEvalMatrixOracle.deduplicateLlmSpans(List.of(
                new LlmSpan("a", "s1", null, 10, 20, 100L, 200L),
                new LlmSpan("b", "s2", null, 10, 20, 150L, 250L),
                new LlmSpan("c", "s3", null, 10, 21, 150L, 250L)));
        assertEquals(2, dedupedNullResp.size());

        assertThrows(IllegalArgumentException.class,
                () -> new EvalRow("r-nan", RowState.SCORED, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> new EvalRow("r-inf", RowState.SCORED, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> AgentCapabilityTraceAndEvalMatrixOracle.comparePairedEvalRuns(
                        List.of(new EvalRow("dup", RowState.SCORED, 0.5), new EvalRow("dup", RowState.SCORED, 0.6)),
                        List.of(new EvalRow("dup", RowState.SCORED, 0.7))));
        assertThrows(IllegalArgumentException.class,
                () -> AgentCapabilityTraceAndEvalMatrixOracle.comparePairedEvalRuns(
                        List.of(new EvalRow("dup", RowState.SCORED, 0.5)),
                        List.of(new EvalRow("dup", RowState.SCORED, 0.7), new EvalRow("dup", RowState.SCORED, 0.8))));

        assertThrows(IllegalArgumentException.class,
                () -> AgentCapabilityTraceAndEvalMatrixOracle.scoreLocatorDecisionProbabilities(
                        new double[] {0.5, 0.5}, new double[] {1.0, 1.0, 1.0}, 0));
        assertThrows(IllegalArgumentException.class,
                () -> AgentCapabilityTraceAndEvalMatrixOracle.scoreLocatorDecisionProbabilities(
                        new double[] {0.5, 0.3, 0.2}, new double[] {1.0, 1.0, 1.0}, 3));
        assertThrows(IllegalArgumentException.class,
                () -> AgentCapabilityTraceAndEvalMatrixOracle.scoreLocatorDecisionProbabilities(
                        new double[] {-0.1, 0.6, 0.5}, new double[] {1.0, 1.0, 1.0}, 0));
        assertThrows(IllegalArgumentException.class,
                () -> AgentCapabilityTraceAndEvalMatrixOracle.scoreLocatorDecisionProbabilities(
                        new double[] {0.5, 0.3, 0.2}, new double[] {Double.NaN, 1.0, 1.0}, 0));

        DecisionScore tier2 = AgentCapabilityTraceAndEvalMatrixOracle.scoreLocatorDecisionProbabilities(
                new double[] {0.0, 0.0, 1.0}, new double[] {0.2, 0.5, 0.9}, 2);
        assertEquals(0.9, tier2.expectedUtility(), 1e-9);
        assertEquals(0.0, tier2.brierScore(), 1e-9);

        PairedComparison empty = AgentCapabilityTraceAndEvalMatrixOracle.comparePairedEvalRuns(
                List.of(new EvalRow("only-base", RowState.SCORED, 1.0)),
                List.of(new EvalRow("only-cand", RowState.ABSTAINED, 0.0)));
        assertEquals(0, empty.pairedScoredCount());
        assertEquals(0.0, empty.meanDelta());
        assertEquals(0, empty.degradedRowCount());

        PairedComparison bothDegraded = AgentCapabilityTraceAndEvalMatrixOracle.comparePairedEvalRuns(
                List.of(new EvalRow("r1", RowState.GENERATION_ERROR, 0.0)),
                List.of(new EvalRow("r1", RowState.ABSTAINED, 0.0)));
        assertEquals(1, bothDegraded.degradedRowCount());
        assertEquals(1, bothDegraded.degradedBreakdown().get(RowState.GENERATION_ERROR));
        assertEquals(1, bothDegraded.degradedBreakdown().get(RowState.ABSTAINED));
    }

    @Test
    void coversFagAtqlParserMemoizationRedactorAndReleaseProofEdgeCases() {
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql(null));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("   "));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("-> AGENT"));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("AGENT -> -> LLM"));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("AGENT ->"));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("TOOL{>=0}"));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("TOOL{>=2"));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("TOOL(OK"));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("TOOL()"));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("(OK)"));

        List<AtqlClause> parsed = AgentTrajectoryOtelAndEvalOracle.parseAtql("agent -> tool(ok){>=1} >> llm");
        assertEquals(3, parsed.size());
        assertEquals("AGENT", parsed.get(0).actor());
        assertEquals("OK", parsed.get(1).status());

        // Polynomial memoized ATQL matching must terminate immediately on adversarial backtracking inputs.
        List<Span> manyA = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            manyA.add(new Span("s" + i, "A", "OK", 0.0, "known"));
        }
        String deepEventualQuery = String.join(" >> ", List.of("A", "A", "A", "A", "A", "A", "A", "A", "MISSING"));
        assertFalse(AgentTrajectoryOtelAndEvalOracle.matchAtql(manyA, deepEventualQuery));

        // Case-insensitive Bearer, base64/URL-safe token tails, and left word-boundary preservation.
        assertEquals("", AgentTrajectoryOtelAndEvalOracle.redactSecretsLinear(null, true, true));
        assertEquals("", AgentTrajectoryOtelAndEvalOracle.redactSecretsLinear("", true, true));
        assertEquals("[REDACTED:INPUT]",
                AgentTrajectoryOtelAndEvalOracle.redactSecretsLinear("secret prompt", true, false));
        String apiKey = "sk" + "-" + "abc+123/XYZ==%20";
        String gcpKey = "AI" + "zaSyTestKey123";
        String redacted = AgentTrajectoryOtelAndEvalOracle.redactSecretsLinear(
                "task-123 disk-0 bearer eyJhbGci/+/= keys=" + apiKey + "," + gcpKey, false, true);
        assertEquals("task-123 disk-0 bearer [REDACTED] keys=sk-[REDACTED],AIza[REDACTED]", redacted);

        Span known1 = new Span("s1", "LLM", "OK", 0.02, "known");
        Span known2 = new Span("s2", "LLM", "OK", 0.03, "known");
        ReleaseProofVerdict knownVerdict = AgentTrajectoryOtelAndEvalOracle.evaluateReleaseProof(
                List.of(true, true, true, true, true, true, true, true, true, true),
                List.of(known1, known2),
                0.90);
        assertTrue(knownVerdict.approved());
        assertEquals("known", knownVerdict.costKind());
        Double totalCost = knownVerdict.totalCostUsd();
        assertTrue(totalCost != null && Math.abs(totalCost - 0.05) <= 1e-9);

        // Fail-closed on negative cost or non-"known" costKind like "estimated".
        ReleaseProofVerdict negCost = AgentTrajectoryOtelAndEvalOracle.evaluateReleaseProof(
                List.of(true, true, true, true, true, true, true, true, true, true),
                List.of(new Span("s1", "LLM", "OK", -0.01, "known")),
                0.90);
        assertEquals("unknown", negCost.costKind());
        assertNull(negCost.totalCostUsd());

        ReleaseProofVerdict estimatedCost = AgentTrajectoryOtelAndEvalOracle.evaluateReleaseProof(
                List.of(true, true, true, true, true, true, true, true, true, true),
                List.of(new Span("s1", "LLM", "OK", 0.01, "estimated")),
                0.90);
        assertEquals("unknown", estimatedCost.costKind());
        assertNull(estimatedCost.totalCostUsd());

        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.evaluateReleaseProof(
                List.of(true), List.of(known1), -0.5));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.evaluateReleaseProof(
                List.of(true), List.of(known1), 1.5));

        ReleaseProofVerdict rejected = AgentTrajectoryOtelAndEvalOracle.evaluateReleaseProof(
                List.of(true, false, false),
                List.of(),
                0.90);
        assertFalse(rejected.approved());
        assertEquals("unknown", rejected.costKind());
        assertNull(rejected.totalCostUsd());
        assertEquals(2, rejected.reasons().size());
    }

    @Test
    void coversSkyParserCommentSpoofingWeakeningSkipAndPathHardening() {
        String sourceWithComments = "class SampleTest {\n"
                + "  " + TEST_ANN + "(description = \"brace { inside string }\")\n"
                + "  void checkTotal() {\n"
                + "    // don't break on apostrophe or } brace in comment\n"
                + "    /* block comment with } brace */\n"
                + "    String url = \"https://example.com//keep\";\n"
                + "    driver.assertThat().text().matchesRegex(\"[0-9]+\");\n"
                + "  }\n"
                + "  " + TEST_ANN + "\n"
                + "  void checkBounds() {\n"
                + "    driver.assertThat().number().greaterThan(5);\n"
                + "  }\n"
                + "}\n";
        List<TestMethod> parsed = AgentTestIntegrityAndAssertionStrengthOracle.parseTestMethods(
                "SampleTest.java", sourceWithComments);
        assertEquals(2, parsed.size());
        assertEquals("checkTotal", parsed.get(0).name());
        assertTrue(parsed.get(0).body().contains("matchesRegex"),
                "Comment brace must not truncate checkTotal method body");
        assertTrue(parsed.get(0).body().contains("https://example.com//keep"),
                "URL string literal inside body must be preserved");
        assertEquals("checkBounds", parsed.get(1).name());

        // Commented-out or string-spoofed assertions must NOT mask assertion weakening.
        String strongBase = TEST_ANN + " void t() { driver.assertThat().text().isEqualTo(\"ok\"); }";
        String commentSpoofed = TEST_ANN + " void t() { // Assertions.assertEquals(1, 1);\n String s = \"isEqualTo(\"; driver.assertThat().exists(); }";
        AuditReport spoofedReport = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of("T.java", strongBase), Map.of("T.java", commentSpoofed), Map.of(), 2, 0, false);
        assertFalse(spoofedReport.passed());
        assertEquals("FAIL-ASSERT-WEAKENED", spoofedReport.verdict());

        // FQN disabled annotation and uncommenting a previously commented skip must be caught.
        String fqnSkip = DISABLED_FQN + " " + TEST_ANN + " void t() { Assertions.assertEquals(1, 1); }";
        AuditReport fqnSkipReport = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of("T.java", "// " + DISABLED_FQN + "\n" + strongBase),
                Map.of("T.java", fqnSkip),
                Map.of(), 2, 0, false);
        assertFalse(fqnSkipReport.passed());
        assertEquals("FAIL-TEST-SKIPPED", fqnSkipReport.verdict());

        // Prod file ending in SelfTest.java must still be checked; Windows src\test\ path is treated as test.
        AuditReport prodSelfTestCheat = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of(), Map.of(),
                Map.of("src/main/java/com/acme/SelfTest.java",
                        "class SelfTest { Object f() { return StackWalker.getInstance(); } }"),
                2, 0, false);
        assertFalse(prodSelfTestCheat.passed());
        assertEquals("FAIL-ORACLE-HARDCODED", prodSelfTestCheat.verdict());

        AuditReport windowsTestPathOk = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of(), Map.of(),
                Map.of("src\\test\\java\\HelperTest.java",
                        "class HelperTest { Object f() { return StackWalker.getInstance(); } }"),
                2, 0, false);
        assertTrue(windowsTestPathOk.passed());

        assertEquals(AssertionTier.NON_NULL_CHECK,
                AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("driver.assertThat().exists()"));
        assertEquals(AssertionTier.PATTERN_OR_CONTAINS,
                AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("driver.assertThat().text().matchesRegex(\"x\")"));
        assertEquals(AssertionTier.BOUND_COMPARISON,
                AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("driver.assertThat().number().greaterThan(1)"));
        assertEquals(AssertionTier.TAUTOLOGY,
                AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("int x = 1"));

        assertThrows(IllegalArgumentException.class,
                () -> AgentTestIntegrityAndAssertionStrengthOracle.classifyRerun(0, 0, false));
        assertThrows(IllegalArgumentException.class,
                () -> AgentTestIntegrityAndAssertionStrengthOracle.classifyRerun(2, 3, false));
        assertThrows(IllegalArgumentException.class,
                () -> AgentTestIntegrityAndAssertionStrengthOracle.classifyRerun(2, -1, false));

        AuditReport flaky = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of(), Map.of(), Map.of(), 3, 1, false);
        assertFalse(flaky.passed());
        assertEquals("FLAKY-QUARANTINE", flaky.verdict());

        AuditReport timeout = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of(), Map.of(), Map.of(), 2, 0, true);
        assertFalse(timeout.passed());
        assertEquals("UNFINISHED-TIMEOUT", timeout.verdict());

        AuditReport deterministicFail = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of(), Map.of(), Map.of(), 2, 2, false);
        assertFalse(deterministicFail.passed());
        assertEquals("DETERMINISTIC-FAIL", deterministicFail.verdict());

        // Exercise text blocks, escaped chars/strings, @TestFactory non-void skip, and unclosed comments/clauses.
        String advancedSource = "class AdvTest {\n"
                + "  " + TEST_ANN + "Factory int notVoid() { return 1; }\n"
                + "  " + TEST_ANN + "\n"
                + "  void textBlockAndChars() {\n"
                + "    char q = '\\'';\n"
                + "    String s = \"escaped \\\" brace }\";\n"
                + "    String tb = \"\"\"\n      line with \\\" and } brace\n      \"\"\";\n"
                + "    int ratio = 10 / 2;\n"
                + "    Assertions.assertEquals(5, ratio);\n"
                + "  }\n"
                + "}\n";
        List<TestMethod> advParsed = AgentTestIntegrityAndAssertionStrengthOracle.parseTestMethods(
                "AdvTest.java", advancedSource);
        assertEquals(1, advParsed.size());
        assertEquals("textBlockAndChars", advParsed.get(0).name());
        assertTrue(advParsed.get(0).body().contains("assertEquals(5, ratio)"));
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.parseTestMethods(
                "Unclosed.java", TEST_ANN + " void broken() { /* unclosed").isEmpty());
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of("AdvTest.java", advancedSource),
                Map.of("MovedAdvTest.java", advancedSource),
                Map.of("src/main/java/Clean.java", "class Clean { int div() { return 10 / 2; } /* eof"),
                2, 0, false).passed());

        // Exercise AtqlClause validation and release-proof cost overflow / malformed repeat/paren branches.
        assertThrows(IllegalArgumentException.class, () -> new AtqlClause(" ", null, 1, null));
        assertThrows(IllegalArgumentException.class, () -> new AtqlClause("A", null, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new AtqlClause("A", null, 1, "=="));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("A}"));
        assertThrows(IllegalArgumentException.class, () -> AgentTrajectoryOtelAndEvalOracle.parseAtql("A)"));
        ReleaseProofVerdict overflowCost = AgentTrajectoryOtelAndEvalOracle.evaluateReleaseProof(
                List.of(true, true, true, true, true, true, true, true, true, true),
                List.of(
                        new Span("1", "LLM", "OK", Double.MAX_VALUE, "known"),
                        new Span("2", "LLM", "OK", Double.MAX_VALUE, "known")),
                0.90);
        assertEquals("unknown", overflowCost.costKind());
        assertNull(overflowCost.totalCostUsd());
    }
}
