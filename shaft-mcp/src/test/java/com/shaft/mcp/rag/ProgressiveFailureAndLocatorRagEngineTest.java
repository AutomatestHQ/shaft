package com.shaft.mcp.rag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.rag.ProgressiveFailureAndLocatorRagEngine.CragVerdict;
import com.shaft.mcp.rag.ProgressiveFailureAndLocatorRagEngine.MultiHopTrace;
import com.shaft.mcp.rag.ProgressiveFailureAndLocatorRagEngine.RagDocument;
import com.shaft.mcp.rag.ProgressiveFailureAndLocatorRagEngine.ScoredHit;
import com.shaft.mcp.rag.ProgressiveFailureAndLocatorRagEngine.SelfRagGateResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link ProgressiveFailureAndLocatorRagEngine}. */
class ProgressiveFailureAndLocatorRagEngineTest {

    @Test
    void tokenizesLowercaseIdentifiersAndHandlesNullOrBlank() {
        assertEquals(List.of(), ProgressiveFailureAndLocatorRagEngine.tokenize(null));
        assertEquals(List.of(), ProgressiveFailureAndLocatorRagEngine.tokenize("   "));
        assertEquals(
                List.of("login", "submit_btn", "404"),
                ProgressiveFailureAndLocatorRagEngine.tokenize("--Login!! submit_btn / 404--"));
    }

    @Test
    void computesBm25CosineAndHybridRrfOrdering() {
        RagDocument d1 = new RagDocument(
                "test_login",
                "NoSuchElementException login submit button css selector",
                "fp_login_404",
                "61afed8",
                "en-US",
                "linux",
                List.of("pom_login"));
        RagDocument d2 = new RagDocument(
                "pom_login",
                "LoginPage submitBtn data-testid auth-submit",
                "fp_pom_01",
                "61afed8",
                "en-US",
                "linux",
                List.of("har_auth"));
        RagDocument d3 = new RagDocument(
                "har_auth",
                "POST /api/auth 500 timeout",
                "fp_har_500",
                "61afed8",
                "en-US",
                "linux",
                List.of("test_login"));
        RagDocument d4 = new RagDocument(
                "unrelated",
                "checkout cart discount coupon banner",
                "fp_cart_01",
                "61afed8",
                "",
                "linux",
                List.of());

        List<RagDocument> docs = List.of(d1, d2, d3, d4);
        Map<String, Double> bm25 = ProgressiveFailureAndLocatorRagEngine.computeBm25Scores(
                "login submit button fp_login_404", docs);
        Map<String, Double> cosine = ProgressiveFailureAndLocatorRagEngine.computeTokenCosineScores(
                "login submit button fp_login_404", docs);
        List<ScoredHit> hits = ProgressiveFailureAndLocatorRagEngine.hybridBm25CosineRrf(
                "login submit button fp_login_404", docs);

        assertEquals(4, hits.size());
        assertEquals("test_login", hits.get(0).docId());
        assertTrue(hits.get(0).rrfScore() > hits.get(3).rrfScore());
        assertTrue(bm25.getOrDefault("test_login", 0.0) > bm25.getOrDefault("unrelated", 0.0));
        assertTrue(cosine.getOrDefault("test_login", 0.0) > cosine.getOrDefault("unrelated", 0.0));
        assertEquals(hits.get(0).bm25Score(), bm25.getOrDefault("test_login", -1.0));
        assertEquals(hits.get(0).cosineScore(), cosine.getOrDefault("test_login", -1.0));
    }

    @Test
    void handlesEmptyQueriesEmptyDocsAndZeroNormDocuments() {
        RagDocument punctOnly = new RagDocument("punct", "!!!", null, null, null, null, List.of());

        assertTrue(ProgressiveFailureAndLocatorRagEngine.computeBm25Scores("", List.of(punctOnly)).isEmpty());
        assertTrue(ProgressiveFailureAndLocatorRagEngine.computeBm25Scores("query", List.of()).isEmpty());
        assertTrue(ProgressiveFailureAndLocatorRagEngine.computeTokenCosineScores(null, List.of(punctOnly)).isEmpty());
        assertTrue(ProgressiveFailureAndLocatorRagEngine.computeTokenCosineScores("query", List.of()).isEmpty());

        Map<String, Double> cosine = ProgressiveFailureAndLocatorRagEngine.computeTokenCosineScores(
                "query", List.of(punctOnly));
        assertEquals(0.0, cosine.get("punct"));

        Map<String, Double> bm25 = ProgressiveFailureAndLocatorRagEngine.computeBm25Scores(
                "query", List.of(punctOnly));
        assertEquals(0.0, bm25.get("punct"));
        assertThrows(UnsupportedOperationException.class, () -> punctOnly.nextHopIds().add("x"));
    }

    @Test
    void gradesLocatorHealStripsWithFailClosedNonFiniteGuard() {
        assertEquals(CragVerdict.CORRECT, ProgressiveFailureAndLocatorRagEngine.gradeLocatorHealStrip(0.85, true));
        assertEquals(CragVerdict.AMBIGUOUS, ProgressiveFailureAndLocatorRagEngine.gradeLocatorHealStrip(0.85, false));
        assertEquals(CragVerdict.AMBIGUOUS, ProgressiveFailureAndLocatorRagEngine.gradeLocatorHealStrip(0.55, false));
        assertEquals(CragVerdict.INCORRECT, ProgressiveFailureAndLocatorRagEngine.gradeLocatorHealStrip(0.20, false));
        assertEquals(CragVerdict.INCORRECT, ProgressiveFailureAndLocatorRagEngine.gradeLocatorHealStrip(Double.NaN, true));
        assertEquals(
                CragVerdict.INCORRECT,
                ProgressiveFailureAndLocatorRagEngine.gradeLocatorHealStrip(Double.POSITIVE_INFINITY, true));
    }

    @Test
    void evaluatesSelfRagHealGatePredicates() {
        SelfRagGateResult okGate = ProgressiveFailureAndLocatorRagEngine.evaluateSelfRagHealGate(
                "login submit button",
                "login submit button css selector data-testid auth-submit",
                "login submit button data-testid",
                true);
        assertTrue(okGate.isRel());
        assertTrue(okGate.isSup());
        assertTrue(okGate.isUse());
        assertTrue(okGate.approved());
        assertTrue(okGate.confidence() > 0.7);

        SelfRagGateResult badGate = ProgressiveFailureAndLocatorRagEngine.evaluateSelfRagHealGate(
                "login submit button",
                "footer copyright link",
                "delete database",
                false);
        assertFalse(badGate.isRel());
        assertFalse(badGate.isSup());
        assertFalse(badGate.isUse());
        assertFalse(badGate.approved());

        SelfRagGateResult emptyQuery = ProgressiveFailureAndLocatorRagEngine.evaluateSelfRagHealGate(
                null, "snippet", "heal", true);
        assertFalse(emptyQuery.approved());
        assertEquals(0.0, emptyQuery.confidence());
    }

    @Test
    void tracesRootCauseChainsDetectsCyclesAndValidatesMetadata() {
        RagDocument d1 = new RagDocument("test_login", "a", "fp1", "61afed8", "en-US", "linux", List.of("pom_login"));
        RagDocument d2 = new RagDocument("pom_login", "b", "fp2", "61afed8", "en-US", "linux", List.of("har_auth"));
        RagDocument d3 = new RagDocument("har_auth", "c", "fp3", "61afed8", "en-US", "linux", List.of("test_login"));
        RagDocument d4 = new RagDocument("unrelated", "d", "fp4", "61afed8", "", "linux", List.of());
        RagDocument d5 = new RagDocument("missing_next", "e", "fp5", "61afed8", "en-US", "linux", List.of("absent"));
        Map<String, RagDocument> index = Map.of(
                "test_login", d1,
                "pom_login", d2,
                "har_auth", d3,
                "unrelated", d4,
                "missing_next", d5);

        MultiHopTrace cycle = ProgressiveFailureAndLocatorRagEngine.traceRootCauseChain("test_login", index, 4);
        assertTrue(cycle.cycleDetected());
        assertEquals(List.of("test_login", "pom_login", "har_auth"), cycle.chain());
        assertEquals(2, cycle.hopsUsed());
        assertTrue(cycle.metadataComplete());
        assertThrows(UnsupportedOperationException.class, () -> cycle.chain().add("extra"));

        MultiHopTrace capped = ProgressiveFailureAndLocatorRagEngine.traceRootCauseChain("test_login", index, 0);
        assertFalse(capped.cycleDetected());
        assertEquals(List.of("test_login", "pom_login"), capped.chain());
        assertEquals(1, capped.hopsUsed());

        MultiHopTrace incomplete = ProgressiveFailureAndLocatorRagEngine.traceRootCauseChain("unrelated", index, 2);
        assertFalse(incomplete.metadataComplete());
        assertEquals(0, incomplete.hopsUsed());

        MultiHopTrace missingNext = ProgressiveFailureAndLocatorRagEngine.traceRootCauseChain("missing_next", index, 9);
        assertEquals(List.of("missing_next"), missingNext.chain());
        assertFalse(missingNext.cycleDetected());

        MultiHopTrace nullStart = ProgressiveFailureAndLocatorRagEngine.traceRootCauseChain(null, index, 2);
        assertEquals(List.of(), nullStart.chain());
        assertEquals(0, nullStart.hopsUsed());
        assertEquals(60, ProgressiveFailureAndLocatorRagEngine.RRF_K);
        assertEquals(4, ProgressiveFailureAndLocatorRagEngine.MAX_HOPS);
    }
}
