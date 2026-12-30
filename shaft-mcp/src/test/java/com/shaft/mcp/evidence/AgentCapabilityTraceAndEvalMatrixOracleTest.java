/*
 * Copyright 2026 AutomatestHQ / SHAFT Engine
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.shaft.mcp.evidence;

import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.DecisionScore;
import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.EvalRow;
import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.LlmSpan;
import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.PairedComparison;
import com.shaft.mcp.evidence.AgentCapabilityTraceAndEvalMatrixOracle.RowState;
import java.util.List;

/** Standalone POJO tests for {@link AgentCapabilityTraceAndEvalMatrixOracle}. */
public final class AgentCapabilityTraceAndEvalMatrixOracleTest {

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void assertClose(double actual, double expected, double tol, String message) {
        assertTrue(Math.abs(actual - expected) <= tol,
                message + " expected=" + expected + " actual=" + actual);
    }

    /** Verifies cross-scope deduplication by response ID and overlapping token intervals. */
    public void testDeduplicateByResponseIdAndOverlap() {
        List<LlmSpan> spans =
                List.of(
                        new LlmSpan("s1", "scope-a", "resp-1", 100, 50, 1000L, 1200L),
                        new LlmSpan("s2", "scope-b", "resp-1", 100, 50, 1010L, 1210L),
                        new LlmSpan("s3", "scope-c", "", 200, 80, 2000L, 2500L),
                        new LlmSpan("s4", "scope-d", "", 200, 80, 2200L, 2600L),
                        new LlmSpan("s5", "scope-e", "", 200, 80, 3000L, 3200L));
        List<LlmSpan> deduped = AgentCapabilityTraceAndEvalMatrixOracle.deduplicateLlmSpans(spans);
        assertTrue(deduped.size() == 3, "Expected 3 unique spans, got " + deduped.size());
    }

    /** Verifies expected utility and Brier calibration score on a valid 3-tier simplex. */
    public void testScoreLocatorDecisionProbabilities() {
        DecisionScore score =
                AgentCapabilityTraceAndEvalMatrixOracle.scoreLocatorDecisionProbabilities(
                        new double[] {0.7, 0.2, 0.1}, new double[] {1.0, 0.6, 0.2}, 0);
        assertTrue(Math.abs(score.expectedUtility() - 0.84) <= 1e-6, "Unexpected expected utility");
        assertClose(score.brierScore(), 0.14, 1e-6, "Unexpected Brier score");
    }

    /** Verifies rejection of unnormalized probability simplices. */
    public void testRejectInvalidSimplex() {
        boolean threw = false;
        try {
            AgentCapabilityTraceAndEvalMatrixOracle.scoreLocatorDecisionProbabilities(
                    new double[] {0.5, 0.5, 0.2}, new double[] {1.0, 0.5, 0.2}, 0);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        assertTrue(threw, "Expected IllegalArgumentException for unnormalized simplex");
    }

    /** Verifies paired comparison strictly over mutually scored rows with degraded breakdown. */
    public void testComparePairedEvalRunsExcludesDegraded() {
        List<EvalRow> base =
                List.of(
                        new EvalRow("r1", RowState.SCORED, 0.50),
                        new EvalRow("r2", RowState.TOKEN_EXHAUSTED, 0.0),
                        new EvalRow("r3", RowState.SCORED, 0.70));
        List<EvalRow> cand =
                List.of(
                        new EvalRow("r1", RowState.SCORED, 0.80),
                        new EvalRow("r2", RowState.SCORED, 0.90),
                        new EvalRow("r3", RowState.SCORE_ERROR, 0.0));
        PairedComparison cmp = AgentCapabilityTraceAndEvalMatrixOracle.comparePairedEvalRuns(base, cand);
        assertTrue(cmp.pairedScoredCount() == 1, "Expected 1 paired scored row");
        assertClose(cmp.meanDelta(), 0.30, 1e-6, "Unexpected mean delta");
        assertTrue(cmp.degradedRowCount() == 2, "Expected 2 degraded rows");
        assertTrue(Integer.valueOf(1).equals(cmp.degradedBreakdown().get(RowState.TOKEN_EXHAUSTED)), "Missing token_exhausted");
        assertTrue(Integer.valueOf(1).equals(cmp.degradedBreakdown().get(RowState.SCORE_ERROR)), "Missing score_error");
    }

    /** Runs all standalone assertions. */
    public static void runAllAssertions() {
        AgentCapabilityTraceAndEvalMatrixOracleTest test =
                new AgentCapabilityTraceAndEvalMatrixOracleTest();
        test.testDeduplicateByResponseIdAndOverlap();
        test.testScoreLocatorDecisionProbabilities();
        test.testRejectInvalidSimplex();
        test.testComparePairedEvalRunsExcludesDegraded();
    }

    /**
     * Standalone entrypoint.
     *
     * @param args CLI arguments (unused)
     */
    public static void main(String[] args) {
        runAllAssertions();
        System.out.println("PASS AgentCapabilityTraceAndEvalMatrixOracleTest (4 assertions)");
    }
}
