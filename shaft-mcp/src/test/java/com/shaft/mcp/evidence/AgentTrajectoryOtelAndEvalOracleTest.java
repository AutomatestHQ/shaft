package com.shaft.mcp.evidence;

import java.util.List;

/**
 * Pure-JDK standalone verification suite for {@link AgentTrajectoryOtelAndEvalOracle}.
 */
public final class AgentTrajectoryOtelAndEvalOracleTest {

    private AgentTrajectoryOtelAndEvalOracleTest() {
    }

    /** Runs all deterministic assertions without relying on {@code -ea}. */
    public static void runAllAssertions() {
        // 1. Default privacy flags must be true
        assertTrue(AgentTrajectoryOtelAndEvalOracle.DEFAULT_HIDE_INPUTS, "DEFAULT_HIDE_INPUTS must be true");
        assertTrue(AgentTrajectoryOtelAndEvalOracle.DEFAULT_PII_REDACTION, "DEFAULT_PII_REDACTION must be true");

        // 2. ATQL direct, eventual, and loop matching
        List<AgentTrajectoryOtelAndEvalOracle.Span> spans = List.of(
                new AgentTrajectoryOtelAndEvalOracle.Span("1", "AGENT", "OK", null, "unknown"),
                new AgentTrajectoryOtelAndEvalOracle.Span("2", "TOOL", "ERROR", 0.0, "known"),
                new AgentTrajectoryOtelAndEvalOracle.Span("3", "TOOL", "ERROR", 0.0, "known"),
                new AgentTrajectoryOtelAndEvalOracle.Span("4", "LLM", "OK", 0.01, "known")
        );
        assertTrue(AgentTrajectoryOtelAndEvalOracle.matchAtql(spans, "AGENT -> TOOL(ERROR){>=2} >> LLM"),
                "Expected ATQL query to match >=2 TOOL(ERROR) spans");
        assertTrue(!AgentTrajectoryOtelAndEvalOracle.matchAtql(spans, "AGENT -> TOOL(ERROR){>=3} >> LLM"),
                "Expected ATQL query requiring >=3 TOOL(ERROR) spans to fail");

        // 3. Linear O(n) redactor
        String fakeTok = "ghp" + "_" + "1234567890abcdef";
        String redacted = AgentTrajectoryOtelAndEvalOracle.redactSecretsLinear(
                "Authorization: Bearer abc.def-123 and " + fakeTok,
                true,
                true
        );
        assertTrue(redacted.equals("Authorization: Bearer [REDACTED] and ghp_[REDACTED]"),
                "Unexpected redacted string: " + redacted);

        // 4. Honest unknown cost in release proof
        var verdict = AgentTrajectoryOtelAndEvalOracle.evaluateReleaseProof(
                List.of(true, true, true, true, true, true, true, true, true, true),
                spans,
                0.95
        );
        assertTrue(verdict.approved(), "Expected release proof to be approved");
        assertTrue("unknown".equals(verdict.costKind()), "Expected unknown costKind");
        assertTrue(verdict.totalCostUsd() == null, "Expected null totalCostUsd when costKind is unknown");
    }

    /**
     * Standalone entrypoint.
     *
     * @param args CLI arguments (unused)
     */
    public static void main(String[] args) {
        runAllAssertions();
        System.out.println("AgentTrajectoryOtelAndEvalOracleTest: PASS (4/4)");
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
