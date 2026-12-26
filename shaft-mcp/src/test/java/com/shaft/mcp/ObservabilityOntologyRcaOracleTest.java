package com.shaft.mcp;

import com.shaft.mcp.ObservabilityOntologyRcaOracle.AsOfFactBundle;
import com.shaft.mcp.ObservabilityOntologyRcaOracle.CatalogEntry;
import com.shaft.mcp.ObservabilityOntologyRcaOracle.CitationVerificationResult;
import com.shaft.mcp.ObservabilityOntologyRcaOracle.FlywheelStats;
import com.shaft.mcp.ObservabilityOntologyRcaOracle.RawFact;
import com.shaft.mcp.ObservabilityOntologyRcaOracle.RejectedHypothesis;
import com.shaft.mcp.ObservabilityOntologyRcaOracle.ShaclGateResult;
import com.shaft.mcp.ObservabilityOntologyRcaOracle.SignalKind;
import com.shaft.mcp.ObservabilityOntologyRcaOracle.TriClock;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

public class ObservabilityOntologyRcaOracleTest {

    private static final long T0 = 1_766_700_000_000L;

    @Test
    void shaclLiteRejectsGenericServiceStringConfidenceAndBadTimestamps() {
        ObservabilityOntologyRcaOracle oracle = new ObservabilityOntologyRcaOracle(2, 0.01d);
        TriClock okClock = new TriClock(T0 - 60_000L, T0 - 50_000L, T0 - 40_000L);
        RawFact stringConf = new RawFact("ev-str", "obo_dep", SignalKind.SUT_DEPLOY_EVENT,
                "checkout-api", "Microservice", "deploy", "0.92", okClock, List.of("checkout-api"), 1.0d);
        RawFact genericType = new RawFact("ev-gen", "obo_log", SignalKind.CONSOLE_LOG,
                "legacy", "Service", "err", 0.8d, okClock, List.of("legacy"), 1.0d);
        RawFact fanOut = new RawFact("ev-fan", "obo_cfg", SignalKind.SUT_CONFIG_CHANGE,
                "cfg-1", "ConfigMap", "flag", 0.9d, okClock, List.of("a", "b", "c"), 1.0d);
        RawFact valid = new RawFact("ev-ok", "obo_dep", SignalKind.SUT_DEPLOY_EVENT,
                "checkout-api", "Microservice", "rollout v2", 0.95d, okClock, List.of("checkout-api"), 2.0d);

        ShaclGateResult result = oracle.validateWriteGate(List.of(stringConf, genericType, fanOut, valid));
        Assertions.assertEquals(1, result.accepted().size());
        Assertions.assertEquals("ev-ok", result.accepted().get(0).evidenceId());
        Assertions.assertEquals(3, result.violations().size());
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> new TriClock(T0, T0 - 1L, T0));
    }

    @Test
    void biTemporalAsOfFilterExcludesFutureFactsAndCatchesCanaryLeakage() {
        ObservabilityOntologyRcaOracle oracle = new ObservabilityOntologyRcaOracle();
        CatalogEntry active = new CatalogEntry("checkout-api", "Microservice", "payments", 0L, T0 + 100_000L);
        Assertions.assertTrue(active.isActiveAt(T0));
        Assertions.assertFalse(active.isActiveAt(T0 + 200_000L));
        ShaclGateResult gated = oracle.validateWriteGate(List.of(
                new RawFact("ev-past", "obo_dep", SignalKind.SUT_DEPLOY_EVENT,
                        "checkout-api", "Microservice", "pre-T0 deploy", 0.9d,
                        new TriClock(T0 - 120_000L, T0 - 110_000L, T0 - 100_000L), List.of(), 5.0d),
                new RawFact("ev-future", "obo_log", SignalKind.CONSOLE_LOG,
                        "checkout-api", "Microservice", "post-T0 log", 0.9d,
                        new TriClock(T0 - 10_000L, T0 + 5_000L, T0 + 10_000L), List.of(), 5.0d),
                new RawFact("ev-canary", "obo_evi", SignalKind.CANARY_FUTURE_FACT,
                        "checkout-api", "Microservice", "planted canary", 1.0d,
                        new TriClock(T0 - 5_000L, T0 - 4_000L, T0 + 1_000L), List.of(), 99.0d)
        ));
        AsOfFactBundle bundle = oracle.buildAsOfFactBundle(
                T0, gated.accepted(), Map.of("checkout-api", active), Map.of(), Map.of(), List.of());
        Assertions.assertEquals(1, bundle.visibleFacts().size());
        Assertions.assertTrue(ObservabilityOntologyRcaOracle.verifyNoCanaryLeakage(bundle));
        Assertions.assertFalse(bundle.allowedEvidenceIds().contains("ev-future"));
        Assertions.assertEquals(List.of("ev-canary"), bundle.canaryIdsPlanted());
    }

    @Test
    void retiredAndUnknownTargetsRouteToUnregisteredCandidateQuarantine() {
        ObservabilityOntologyRcaOracle oracle = new ObservabilityOntologyRcaOracle();
        CatalogEntry retired = new CatalogEntry("old-auth", "Microservice", "iam", 0L, T0 - 500_000L);
        ShaclGateResult gated = oracle.validateWriteGate(List.of(
                new RawFact("ev-ret", "obo_net", SignalKind.HTTP_GRAPHQL_ERROR,
                        "old-auth", "Microservice", "502", 0.85d,
                        new TriClock(T0 - 30_000L, T0 - 20_000L, T0 - 10_000L), List.of(), 502.0d),
                new RawFact("ev-unk", "obo_dom", SignalKind.WEBDRIVER_DOM_FAILURE,
                        "shadow-ui", "WebApp", "missing btn", 0.8d,
                        new TriClock(T0 - 30_000L, T0 - 20_000L, T0 - 10_000L), List.of(), 1.0d)
        ));
        AsOfFactBundle bundle = oracle.buildAsOfFactBundle(
                T0, gated.accepted(), Map.of("old-auth", retired), Map.of(), Map.of(), List.of());
        Assertions.assertTrue(bundle.visibleFacts().isEmpty());
        Assertions.assertEquals(2, bundle.quarantinedCandidates().size());
    }

    @Test
    void dualHorizonMadScoringSeparatesFastDeployAndSlowDriftWithNoiseFloor() {
        ObservabilityOntologyRcaOracle oracle = new ObservabilityOntologyRcaOracle(10, 0.5d);
        Map<String, CatalogEntry> cat = Map.of(
                "svc-fast", new CatalogEntry("svc-fast", "Microservice", "core", 0L, T0 + 100_000L),
                "svc-slow", new CatalogEntry("svc-slow", "Microservice", "core", 0L, T0 + 100_000L)
        );
        ShaclGateResult gated = oracle.validateWriteGate(List.of(
                new RawFact("ev-fast", "obo_dep", SignalKind.SUT_DEPLOY_EVENT,
                        "svc-fast", "Microservice", "deploy", 0.95d,
                        new TriClock(T0 - 120_000L, T0 - 110_000L, T0 - 100_000L), List.of(), 10.0d),
                new RawFact("ev-slow", "obo_met", SignalKind.SUT_LATENCY_DRIFT,
                        "svc-slow", "Microservice", "p99 drift", 0.85d,
                        new TriClock(T0 - 3_600_000L, T0 - 3_590_000L, T0 - 3_580_000L), List.of(), 10.0d)
        ));
        Map<String, List<Double>> flatBaselines = Map.of(
                "svc-fast", List.of(1.0d, 1.0d, 1.0d),
                "svc-slow", List.of(1.0d, 1.0d, 1.0d)
        );
        AsOfFactBundle bundle = oracle.buildAsOfFactBundle(
                T0, gated.accepted(), cat, flatBaselines, Map.of(), List.of());
        Assertions.assertEquals(2, bundle.rankedHypotheses().size());
        Assertions.assertEquals("svc-fast", bundle.rankedHypotheses().get(0).targetId());
        Assertions.assertEquals("FAST_10M", bundle.rankedHypotheses().get(0).horizon());
        Assertions.assertEquals("SLOW_6H", bundle.rankedHypotheses().get(1).horizon());
        Assertions.assertEquals(0.5d, bundle.targetMadFloors().get("svc-fast"));
    }

    @Test
    void closedWorldEvidenceIdVerifierRejectsHallucinatedCitations() {
        ObservabilityOntologyRcaOracle oracle = new ObservabilityOntologyRcaOracle();
        CatalogEntry cat = new CatalogEntry("cart", "Microservice", "shop", 0L, T0 + 10_000L);
        ShaclGateResult gated = oracle.validateWriteGate(List.of(
                new RawFact("ev-real", "obo_dom", SignalKind.WEBDRIVER_DOM_FAILURE,
                        "cart", "Microservice", "timeout", 0.9d,
                        new TriClock(T0 - 20_000L, T0 - 15_000L, T0 - 10_000L), List.of(), 1.0d)
        ));
        AsOfFactBundle bundle = oracle.buildAsOfFactBundle(
                T0, gated.accepted(), Map.of("cart", cat), Map.of(), Map.of(), List.of());
        CitationVerificationResult res = ObservabilityOntologyRcaOracle.verifyEvidenceIds(
                bundle, List.of("ev-real", "ev-hallucinated"));
        Assertions.assertFalse(res.allVerified());
        Assertions.assertEquals(List.of("ev-real"), res.verifiedIds());
        Assertions.assertEquals(List.of("ev-hallucinated"), res.hallucinatedIds());
    }

    @Test
    void laplaceFlywheelNormalizesBaseRateAndSuppressesRejectedHypotheses() {
        double lowChurnLift = ObservabilityOntologyRcaOracle.computeLaplaceFlywheelLift(
                new FlywheelStats(3, 1, 1));
        double highChurnLift = ObservabilityOntologyRcaOracle.computeLaplaceFlywheelLift(
                new FlywheelStats(3, 1, 200));
        Assertions.assertTrue(lowChurnLift > highChurnLift);

        ObservabilityOntologyRcaOracle oracle = new ObservabilityOntologyRcaOracle();
        CatalogEntry cat = new CatalogEntry("noisy-svc", "Microservice", "ops", 0L, T0 + 10_000L);
        ShaclGateResult gated = oracle.validateWriteGate(List.of(
                new RawFact("ev-n", "obo_dep", SignalKind.SUT_DEPLOY_EVENT,
                        "noisy-svc", "Microservice", "deploy", 0.9d,
                        new TriClock(T0 - 60_000L, T0 - 50_000L, T0 - 40_000L), List.of(), 2.0d)
        ));
        AsOfFactBundle suppressed = oracle.buildAsOfFactBundle(
                T0, gated.accepted(), Map.of("noisy-svc", cat), Map.of(), Map.of(),
                List.of(new RejectedHypothesis("noisy-svc:FAST_10M", "noisy-svc", T0 - 1_000L, "false positive")));
        Assertions.assertTrue(suppressed.rankedHypotheses().get(0).suppressedByNegativeMemory());
    }

    @Test
    void ontologySemVerGateRejectsMajorBumpAndAcceptsMinorPatch() {
        Assertions.assertTrue(ObservabilityOntologyRcaOracle.checkSemVerCompatible("1.0.0", "1.2.3"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("1.2.0", "1.1.9"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("1.2.5", "1.2.0"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("0.1.0", "0.2.0"));
        Assertions.assertTrue(ObservabilityOntologyRcaOracle.checkSemVerCompatible("0.1.0", "0.1.3"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("01.2.3", "1.2.3"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("1.0.0", "2.0.0"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible(null, "1.0.0"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("1.0", "1.0.0"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("1.a.0", "1.0.0"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("1.1234567890.0", "1.0.0"));
        Assertions.assertEquals(14, ObservabilityOntologyRcaOracle.immutableNamespacesSorted().size());
    }

    @Test
    void validationEdgeCasesAndMedianMadCalculationsAndCtorGuards() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> new ObservabilityOntologyRcaOracle(0, 0.1d));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new ObservabilityOntologyRcaOracle(5, Double.NaN));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new TriClock(-1L, 0L, 0L));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new TriClock(10L, 10L, 9L));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new CatalogEntry("a", "App", "t", 10L, 5L));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new FlywheelStats(-1, 0, 0));

        ObservabilityOntologyRcaOracle oracle = new ObservabilityOntologyRcaOracle();
        TriClock ok = new TriClock(T0 - 60_000L, T0 - 50_000L, T0 - 40_000L);
        List<RawFact> badFacts = new java.util.ArrayList<>();
        badFacts.add(null);
        badFacts.add(new RawFact(" ", "obo_dep", SignalKind.SUT_DEPLOY_EVENT, "t", "App", "s", 0.5d, ok, List.of(), 1.0d));
        badFacts.add(new RawFact("e-ns", "unknown", SignalKind.SUT_DEPLOY_EVENT, "t", "App", "s", 0.5d, ok, List.of(), 1.0d));
        badFacts.add(new RawFact("e-kind", "obo_dep", null, "t", "App", "s", 0.5d, ok, List.of(), 1.0d));
        badFacts.add(new RawFact("e-tgt", "obo_dep", SignalKind.SUT_DEPLOY_EVENT, " ", "App", "s", 0.5d, ok, List.of(), 1.0d));
        badFacts.add(new RawFact("e-clk", "obo_dep", SignalKind.SUT_DEPLOY_EVENT, "t", "Microservice", "s", 0.5d, null, List.of(), 1.0d));
        badFacts.add(new RawFact("e-met", "obo_dep", SignalKind.SUT_DEPLOY_EVENT, "t", "Microservice", "s", 0.5d, ok, List.of(), Double.POSITIVE_INFINITY));
        badFacts.add(new RawFact("e-rng", "obo_dep", SignalKind.SUT_DEPLOY_EVENT, "t", "Microservice", "s", 1.5d, ok, List.of(), 1.0d));
        badFacts.add(new RawFact("e-nt", "obo_dep", SignalKind.SUT_DEPLOY_EVENT, "t", null, "s", 0.5d, ok, List.of(), 1.0d));
        badFacts.add(new RawFact("e-dup", "obo_dep", SignalKind.SUT_DEPLOY_EVENT, "t", "Microservice", "s", 0.5d, ok, List.of(), 1.0d));
        badFacts.add(new RawFact("e-dup", "obo_dep", SignalKind.SUT_DEPLOY_EVENT, "t", "Microservice", "s", 0.5d, ok, List.of(), 1.0d));
        ShaclGateResult res = oracle.validateWriteGate(badFacts);
        Assertions.assertEquals(1, res.accepted().size());
        Assertions.assertEquals("e-dup", res.accepted().get(0).evidenceId());
        Assertions.assertEquals(10, res.violations().size());
        Assertions.assertEquals("SH_DUPLICATE_EVIDENCE_ID", res.violations().get(9).ruleCode());

        Assertions.assertEquals(0.0d, ObservabilityOntologyRcaOracle.computeMedian(List.of()));
        Assertions.assertEquals(0.0d, ObservabilityOntologyRcaOracle.computeMedian(List.of(Double.NaN)));
        Assertions.assertEquals(2.5d, ObservabilityOntologyRcaOracle.computeMedian(List.of(1.0d, 2.0d, 3.0d, 4.0d)));
        Assertions.assertEquals(0.25d, ObservabilityOntologyRcaOracle.computeMad(List.of(), 0.0d, 0.25d));
        Assertions.assertEquals(0.25d, ObservabilityOntologyRcaOracle.computeMad(List.of(Double.NaN), 0.0d, 0.25d));
        Assertions.assertEquals(1.0d, ObservabilityOntologyRcaOracle.computeMad(List.of(1.0d, 2.0d, 3.0d), 2.0d, 0.1d));

        CatalogEntry cat = new CatalogEntry("svc", "Microservice", "core", 0L, T0 + 10_000L);
        ShaclGateResult old = oracle.validateWriteGate(List.of(
                new RawFact("ev-old", "obo_log", SignalKind.CONSOLE_LOG, "svc", "Microservice", null, 0.5d,
                        new TriClock(T0 - 8L * 3_600_000L, T0 - 7L * 3_600_000L, T0 - 6L * 3_600_000L), List.of(), 1.0d),
                new RawFact("ev-own", "obo_own", SignalKind.SUITE_OWNERSHIP, "svc", "Microservice", "team", 1.0d,
                        new TriClock(T0 - 60_000L, T0 - 50_000L, T0 - 40_000L), List.of(), 0.0d)
        ));
        AsOfFactBundle b = oracle.buildAsOfFactBundle(T0, old.accepted(), Map.of("svc", cat), null, null, null);
        Assertions.assertTrue(b.rankedHypotheses().isEmpty());
        List<String> cited = new java.util.ArrayList<>();
        cited.add(null);
        CitationVerificationResult cv = ObservabilityOntologyRcaOracle.verifyEvidenceIds(b, cited);
        Assertions.assertEquals(List.of("<null>"), cv.hallucinatedIds());

        AsOfFactBundle leaked = new AsOfFactBundle("1.0.0", T0, List.of(), List.of(), List.of(),
                java.util.Set.of("ev-c"), List.of("ev-c"), Map.of(), Map.of());
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.verifyNoCanaryLeakage(leaked));

        ShaclGateResult multi = oracle.validateWriteGate(List.of(
                new RawFact("e-cfg", "obo_cfg", SignalKind.SUT_CONFIG_CHANGE, "svc", "Microservice", "c", 0.8d,
                        new TriClock(T0 - 5000L, T0 - 4000L, T0 - 3000L), List.of(), 1.0d),
                new RawFact("e-http", "obo_net", SignalKind.HTTP_GRAPHQL_ERROR, "svc", "Microservice", "h", 0.8d,
                        new TriClock(T0 - 5000L, T0 - 4000L, T0 - 3000L), List.of(), 1.0d),
                new RawFact("e-dom", "obo_dom", SignalKind.WEBDRIVER_DOM_FAILURE, "svc", "Microservice", "d", 0.8d,
                        new TriClock(T0 - 5000L, T0 - 4000L, T0 - 3000L), List.of(), 1.0d),
                new RawFact("e-fut-occ", "obo_dom", SignalKind.WEBDRIVER_DOM_FAILURE, "svc", "Microservice", "f", 0.8d,
                        new TriClock(T0 + 5000L, T0 + 5000L, T0 + 5000L), List.of(), 1.0d)
        ));
        List<RejectedHypothesis> neg = new java.util.ArrayList<>();
        neg.add(null);
        neg.add(new RejectedHypothesis("other:FAST_10M", "other", T0 - 1000L, "unrelated"));
        AsOfFactBundle mb = oracle.buildAsOfFactBundle(T0, multi.accepted(), Map.of("svc", cat), null, null, neg);
        Assertions.assertFalse(mb.rankedHypotheses().get(0).suppressedByNegativeMemory());
        AsOfFactBundle futureRej = oracle.buildAsOfFactBundle(T0, multi.accepted(), Map.of("svc", cat), null, null,
                List.of(new RejectedHypothesis("svc:FAST_10M", "svc", T0 + 1_000L, "future hindsight")));
        Assertions.assertFalse(futureRej.rankedHypotheses().get(0).suppressedByNegativeMemory());
        AsOfFactBundle mismatchTargetRej = oracle.buildAsOfFactBundle(T0, multi.accepted(), Map.of("svc", cat), null, null,
                List.of(new RejectedHypothesis("svc:FAST_10M", "other", T0 - 1_000L, "wrong target")));
        Assertions.assertFalse(mismatchTargetRej.rankedHypotheses().get(0).suppressedByNegativeMemory());
        AsOfFactBundle leakedInVis = new AsOfFactBundle("1.0.0", T0, multi.accepted(), List.of(), List.of(),
                java.util.Set.of(), List.of("e-cfg"), Map.of(), Map.of());
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.verifyNoCanaryLeakage(leakedInVis));
        AsOfFactBundle leakedInHyp = new AsOfFactBundle("1.0.0", T0, List.of(), List.of(),
                mb.rankedHypotheses(), java.util.Set.of(), List.of("e-cfg"), Map.of(), Map.of());
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.verifyNoCanaryLeakage(leakedInHyp));
        Assertions.assertTrue(Double.isFinite(ObservabilityOntologyRcaOracle.computeLaplaceFlywheelLift(
                new FlywheelStats(Integer.MAX_VALUE, Integer.MAX_VALUE, 10))));
        Assertions.assertEquals(0.0d, ObservabilityOntologyRcaOracle.computeMedian(null));
        Assertions.assertEquals(0.25d, ObservabilityOntologyRcaOracle.computeMad(null, 0.0d, 0.25d));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("1.0.0", "bad"));
        Assertions.assertFalse(ObservabilityOntologyRcaOracle.checkSemVerCompatible("1.0.0", ""));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new TriClock(10L, 5L, 10L));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new FlywheelStats(0, -1, 0));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new FlywheelStats(0, 0, -1));
    }
}
