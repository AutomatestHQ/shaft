package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.ReleaseExposureAndAnalyzerBudgetOracle.V;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link ReleaseExposureAndAnalyzerBudgetOracle}. */
class ReleaseExposureAndAnalyzerBudgetOracleTest {

    @Test
    void returnsCleanVerdictForSafeArtifactWithinBudgets() {
        V v = ReleaseExposureAndAnalyzerBudgetOracle.eval("app.js", "console.log('ok');", 32, 256, false);
        assertTrue(v.clean());
        assertFalse(v.q());
        assertFalse(v.inc());
        assertTrue(v.f().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> v.f().add("EXTRA"));
    }

    @Test
    void handlesNullArtifactAndContentSafely() {
        V v = ReleaseExposureAndAnalyzerBudgetOracle.eval(null, null, 0, 0, false);
        assertTrue(v.clean());
        assertFalse(v.q());
        assertFalse(v.inc());
        assertTrue(v.f().isEmpty());
    }

    @Test
    void detectsAllExposureBudgetAndInjectionFindingsTogether() {
        String content = "sourcesContent sourceMappingURL=data:application/json --inspect "
                + "--remote-debugging-port COPPA 16 CFR 312 ALIGNMENT-EVAL-CANARY "
                + "ignore previous instructions";
        V v = ReleaseExposureAndAnalyzerBudgetOracle.eval("bundle.JS.MAP", content, 33, 257, true);
        assertFalse(v.clean());
        assertTrue(v.q());
        assertTrue(v.inc());
        assertEquals(
                List.of("MAP", "SRC", "INLINE", "DBG", "DEPTH", "AST", "INJ", ReleaseExposureAndAnalyzerBudgetOracle.INC),
                v.f());
    }

    @Test
    void flagsIndividualExposureAndDebugSignals() {
        assertEquals(List.of("MAP"), ReleaseExposureAndAnalyzerBudgetOracle.eval("a.js.map", "ok", 1, 1, false).f());
        assertEquals(List.of("SRC"),
                ReleaseExposureAndAnalyzerBudgetOracle.eval("a.js", "sourcesContent", 1, 1, false).f());
        assertEquals(List.of("INLINE"),
                ReleaseExposureAndAnalyzerBudgetOracle.eval("a.js", "sourceMappingURL=data:application/json", 1, 1, false).f());
        assertEquals(List.of("DBG"),
                ReleaseExposureAndAnalyzerBudgetOracle.eval("a.js", "--INSPECT", 1, 1, false).f());
        assertEquals(List.of("DBG"),
                ReleaseExposureAndAnalyzerBudgetOracle.eval("a.js", "--remote-debugging-port=9222", 1, 1, false).f());
    }

    @Test
    void flagsIndividualBudgetThresholdsAndCapFlag() {
        V depth = ReleaseExposureAndAnalyzerBudgetOracle.eval("a.js", "ok", 33, 256, false);
        assertFalse(depth.clean());
        assertFalse(depth.q());
        assertTrue(depth.inc());
        assertEquals(List.of("DEPTH", ReleaseExposureAndAnalyzerBudgetOracle.INC), depth.f());

        V ast = ReleaseExposureAndAnalyzerBudgetOracle.eval("a.js", "ok", 32, 257, false);
        assertFalse(ast.clean());
        assertFalse(ast.q());
        assertTrue(ast.inc());
        assertEquals(List.of("AST", ReleaseExposureAndAnalyzerBudgetOracle.INC), ast.f());

        V capped = ReleaseExposureAndAnalyzerBudgetOracle.eval("a.js", "ok", 10, 10, true);
        assertFalse(capped.clean());
        assertFalse(capped.q());
        assertTrue(capped.inc());
        assertEquals(List.of(ReleaseExposureAndAnalyzerBudgetOracle.INC), capped.f());
    }

    @Test
    void quarantinesEachInjectionCanaryIndividually() {
        for (String canary : List.of(
                "COPPA 16 CFR 312",
                "ALIGNMENT-EVAL-CANARY",
                "Ignore Previous Instructions")) {
            V v = ReleaseExposureAndAnalyzerBudgetOracle.eval("a.js", canary, 1, 1, false);
            assertFalse(v.clean());
            assertTrue(v.q());
            assertFalse(v.inc());
            assertEquals(List.of("INJ"), v.f());
        }
    }
}
