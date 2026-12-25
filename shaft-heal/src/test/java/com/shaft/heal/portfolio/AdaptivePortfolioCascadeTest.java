package com.shaft.heal.portfolio;

import com.shaft.heal.OracleLockWitnessVerifier;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class AdaptivePortfolioCascadeTest {

    @Test
    public void adaptiveResidualSieveAchievesSavingsAndRequiresPromotionGate() {
        AdaptiveResidualSieve.ResidualPartition p0 =
                AdaptiveResidualSieve.initialPartition(List.of("s1", "s2", "s3", "s4"));
        Assert.assertEquals(p0.evaluationSavingsRatio(), 0.0d);
        Assert.assertFalse(AdaptiveResidualSieve.isPromotionReady(p0));

        AdaptiveResidualSieve.ResidualPartition p1 = AdaptiveResidualSieve.advanceGeneration(
                p0,
                List.of(
                        new AdaptiveResidualSieve.ScenarioOutcome("s1", true, 1.0, 1L),
                        new AdaptiveResidualSieve.ScenarioOutcome("s2", true, 1.0, 1L),
                        new AdaptiveResidualSieve.ScenarioOutcome("s3", true, 1.0, 1L),
                        new AdaptiveResidualSieve.ScenarioOutcome("s4", false, 0.0, 1L)),
                AdaptiveResidualSieve.EvalMode.ADAPTIVE_RESIDUAL,
                4);
        Assert.assertEquals(p1.activeResidualIds(), List.of("s4"));

        AdaptiveResidualSieve.ResidualPartition p2 = AdaptiveResidualSieve.advanceGeneration(
                p1,
                List.of(new AdaptiveResidualSieve.ScenarioOutcome("s4", true, 1.0, 1L)),
                AdaptiveResidualSieve.EvalMode.ADAPTIVE_RESIDUAL,
                4);
        Assert.assertTrue(p2.evaluationSavingsRatio() >= 0.35d);
        Assert.assertFalse(AdaptiveResidualSieve.isPromotionReady(p2));

        AdaptiveResidualSieve.ResidualPartition regressedGate = AdaptiveResidualSieve.advanceGeneration(
                p2,
                List.of(
                        new AdaptiveResidualSieve.ScenarioOutcome("s1", true, 1.0, 1L),
                        new AdaptiveResidualSieve.ScenarioOutcome("s2", false, 0.0, 1L),
                        new AdaptiveResidualSieve.ScenarioOutcome("s3", true, 1.0, 1L),
                        new AdaptiveResidualSieve.ScenarioOutcome("s4", true, 1.0, 1L)),
                AdaptiveResidualSieve.EvalMode.PROMOTION_GATE,
                4);
        Assert.assertFalse(AdaptiveResidualSieve.isPromotionReady(regressedGate));
        Assert.assertEquals(regressedGate.activeResidualIds(), List.of("s2"));

        AdaptiveResidualSieve.ResidualPartition staticPass = AdaptiveResidualSieve.advanceGeneration(
                regressedGate,
                List.of(
                        new AdaptiveResidualSieve.ScenarioOutcome("s1", true, 1.0, 1L),
                        new AdaptiveResidualSieve.ScenarioOutcome("s2", true, 1.0, 1L),
                        new AdaptiveResidualSieve.ScenarioOutcome("s3", true, 1.0, 1L),
                        new AdaptiveResidualSieve.ScenarioOutcome("s4", true, 1.0, 1L)),
                AdaptiveResidualSieve.EvalMode.STATIC_FULL,
                4);
        Assert.assertTrue(AdaptiveResidualSieve.isPromotionReady(staticPass));
        Assert.assertEquals(staticPass.witnessSetSha256().length(), 64);
        Assert.assertEquals(
                AdaptiveResidualSieve.computeWitnessSha256(staticPass.frozenWitnessIds()),
                staticPass.witnessSetSha256());
    }

    @Test
    public void sieveRejectsInvalidInputs() {
        IllegalArgumentException nanEx = Assert.expectThrows(IllegalArgumentException.class,
                () -> new AdaptiveResidualSieve.ScenarioOutcome("s1", true, Double.NaN, 1L));
        Assert.assertTrue(nanEx.getMessage().contains("finite"));
        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> new AdaptiveResidualSieve.ScenarioOutcome(" ", true, 1.0, 1L)).getMessage().contains("blank"));
        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> new AdaptiveResidualSieve.ScenarioOutcome("s1", true, 1.0, -1L)).getMessage().contains("non-negative"));
        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> AdaptiveResidualSieve.initialPartition(List.of(" "))).getMessage().contains("blank"));
        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> new AdaptiveResidualSieve.ResidualPartition(-1, java.util.Set.of(), List.of(), "abc", 0, 0))
                .getMessage().contains("non-negative"));
        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> new AdaptiveResidualSieve.ResidualPartition(0, java.util.Set.of(), List.of(), "abc", -1, 0))
                .getMessage().contains("non-negative"));
        AdaptiveResidualSieve.ResidualPartition p0 = AdaptiveResidualSieve.initialPartition(List.of("s1"));
        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> AdaptiveResidualSieve.advanceGeneration(p0, List.of(), AdaptiveResidualSieve.EvalMode.ADAPTIVE_RESIDUAL, -1))
                .getMessage().contains("non-negative"));
    }

    @Test
    public void portfolioCapsAtFourVariantsAndOrdersByCostTier() {
        List<CoarseToFineTransitionCascade.StrategyVariant> variants = List.of(
                new CoarseToFineTransitionCascade.StrategyVariant("v4", 40, 100L, 400L, OracleLockWitnessVerifier.Kind.OCULIX),
                new CoarseToFineTransitionCascade.StrategyVariant("v1", 10, 50L, 200L, OracleLockWitnessVerifier.Kind.DOM),
                new CoarseToFineTransitionCascade.StrategyVariant("v5_dropped", 50, 100L, 500L, OracleLockWitnessVerifier.Kind.OCULIX),
                new CoarseToFineTransitionCascade.StrategyVariant("v2", 20, 80L, 300L, OracleLockWitnessVerifier.Kind.DOM),
                new CoarseToFineTransitionCascade.StrategyVariant("v3", 30, 90L, 350L, OracleLockWitnessVerifier.Kind.OS_PREDICATE));
        List<String> tried = new ArrayList<>();
        CoarseToFineTransitionCascade.CascadeVerdict verdict = CoarseToFineTransitionCascade.evaluatePortfolio(
                variants,
                v -> {
                    tried.add(v.variantId());
                    boolean win = "v2".equals(v.variantId());
                    return new CoarseToFineTransitionCascade.ProbeOutcome(
                            true, win, win, win, false, true, 1, "hash_a", win ? "hash_b" : "hash_a", 15L, Map.of());
                });
        Assert.assertTrue(verdict.accepted());
        Assert.assertEquals(verdict.winningVariantId(), "v2");
        Assert.assertEquals(tried, List.of("v1", "v2"));
    }

    @Test
    public void rejectsEmptyPortfolioCoarseQuiescenceFalseGreenAndSameStateHashNoOp() {
        CoarseToFineTransitionCascade.CascadeVerdict empty =
                CoarseToFineTransitionCascade.evaluatePortfolio(List.of(), v -> null);
        Assert.assertFalse(empty.accepted());
        Assert.assertEquals(empty.artifacts().replanAction(), CoarseToFineTransitionCascade.ReplanAction.ABORT_FAIL_CLOSED);

        List<CoarseToFineTransitionCascade.StrategyVariant> single = List.of(
                new CoarseToFineTransitionCascade.StrategyVariant("v1", 1, 50L, 150L, OracleLockWitnessVerifier.Kind.DOM));
        CoarseToFineTransitionCascade.CascadeVerdict coarseFail = CoarseToFineTransitionCascade.evaluatePortfolio(
                single,
                v -> new CoarseToFineTransitionCascade.ProbeOutcome(
                        false, false, false, false, false, false, 0, "h1", "h2", 5L, null));
        Assert.assertEquals(coarseFail.artifacts().replanAction(), CoarseToFineTransitionCascade.ReplanAction.ABORT_FAIL_CLOSED);

        CoarseToFineTransitionCascade.CascadeVerdict quiescenceFail = CoarseToFineTransitionCascade.evaluatePortfolio(
                single,
                v -> new CoarseToFineTransitionCascade.ProbeOutcome(
                        true, false, false, false, false, false, 0, "h1", "h2", 5L, Map.of()));
        Assert.assertEquals(quiescenceFail.artifacts().replanAction(), CoarseToFineTransitionCascade.ReplanAction.PARAMETER_TUNE);

        CoarseToFineTransitionCascade.CascadeVerdict noopVerdict = CoarseToFineTransitionCascade.evaluatePortfolio(
                single,
                v -> new CoarseToFineTransitionCascade.ProbeOutcome(
                        true, true, true, true, false, true, 1, "same_hash", "same_hash", 10L, Map.of()));
        Assert.assertFalse(noopVerdict.accepted());
        Assert.assertEquals(
                noopVerdict.artifacts().replanAction(),
                CoarseToFineTransitionCascade.ReplanAction.SPLIT_INTERMEDIATE_MINIMUM);

        CoarseToFineTransitionCascade.CascadeVerdict bugVerdict = CoarseToFineTransitionCascade.evaluatePortfolio(
                single,
                v -> new CoarseToFineTransitionCascade.ProbeOutcome(
                        true, true, true, true, true, true, 1, "h1", "h2", 10L, Map.of()));
        Assert.assertFalse(bugVerdict.accepted());

        List<CoarseToFineTransitionCascade.StrategyVariant> two = List.of(
                new CoarseToFineTransitionCascade.StrategyVariant("v1", 1, 50L, 150L, OracleLockWitnessVerifier.Kind.DOM),
                new CoarseToFineTransitionCascade.StrategyVariant("v2", 2, 50L, 150L, OracleLockWitnessVerifier.Kind.DOM));
        CoarseToFineTransitionCascade.CascadeVerdict recovered = CoarseToFineTransitionCascade.evaluatePortfolio(
                two,
                v -> {
                    if ("v1".equals(v.variantId())) {
                        throw new IllegalStateException("boom token=\"secret_boom_1\" sk-live-9999999999");
                    }
                    return new CoarseToFineTransitionCascade.ProbeOutcome(
                            true, true, true, true, false, true, 0, "h1", "h2", 5L, Map.of());
                });
        Assert.assertTrue(recovered.accepted());
        Assert.assertEquals(recovered.winningVariantId(), "v2");

        CoarseToFineTransitionCascade.CascadeVerdict allThrow = CoarseToFineTransitionCascade.evaluatePortfolio(
                single,
                v -> {
                    throw new IllegalStateException("err \"api_key\":\"quoted_secret_42\" AIzaSyLeaked1234567890");
                });
        Assert.assertFalse(allThrow.accepted());
        String errDiag = allThrow.artifacts().sanitizedDiagnostics().get("variant_error");
        Assert.assertFalse(errDiag.contains("quoted_secret_42"));
        Assert.assertFalse(errDiag.contains("AIzaSyLeaked1234567890"));
    }

    @Test
    public void splitAtIntermediateMinimumValidationAndDiagnosticScrubbing() {
        List<CoarseToFineTransitionCascade.SubTransition> split =
                CoarseToFineTransitionCascade.splitAtIntermediateMinimum(
                        "CheckoutFlow", "state_cart", "state_sso_modal", "state_paid", OracleLockWitnessVerifier.Kind.DOM);
        Assert.assertEquals(split.size(), 2);
        Assert.assertEquals(split.get(0).toStateHash(), "state_sso_modal");
        Assert.assertEquals(split.get(1).fromStateHash(), "state_sso_modal");

        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> CoarseToFineTransitionCascade.splitAtIntermediateMinimum(
                        " ", "a", "b", "c", OracleLockWitnessVerifier.Kind.DOM)).getMessage().contains("blank"));
        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> new CoarseToFineTransitionCascade.StrategyVariant(" ", 1, 10, 10, OracleLockWitnessVerifier.Kind.DOM))
                .getMessage().contains("blank"));
        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> new CoarseToFineTransitionCascade.StrategyVariant("v", -1, 10, 10, OracleLockWitnessVerifier.Kind.DOM))
                .getMessage().contains("non-negative"));
        Assert.assertTrue(Assert.expectThrows(IllegalArgumentException.class,
                () -> new CoarseToFineTransitionCascade.StrategyVariant("v", 1, 0, 10, OracleLockWitnessVerifier.Kind.DOM))
                .getMessage().contains("positive"));

        CoarseToFineTransitionCascade.EvaluationArtifacts artifacts =
                new CoarseToFineTransitionCascade.EvaluationArtifacts(
                        CoarseToFineTransitionCascade.CascadeStage.STAGE_1_COARSE_DOM_AX,
                        "v1",
                        CoarseToFineTransitionCascade.ReplanAction.ABORT_FAIL_CLOSED,
                        5L,
                        Map.of("hdr", "\u001B[31mBearer eyJhbGciOiJIUzI1NiJ9 Basic dXNlcjpwYXNz token tok_999 "
                                + "apikey key_888 \"secret\":\"my spaced secret value\" 'password':'single quoted secret' token=mySecret123"));
        String cleaned = artifacts.sanitizedDiagnostics().get("hdr");
        Assert.assertFalse(cleaned.contains("\u001B[31m"));
        Assert.assertFalse(cleaned.contains("eyJhbGciOiJIUzI1NiJ9"));
        Assert.assertFalse(cleaned.contains("dXNlcjpwYXNz"));
        Assert.assertFalse(cleaned.contains("tok_999"));
        Assert.assertFalse(cleaned.contains("key_888"));
        Assert.assertFalse(cleaned.contains("my spaced secret value"));
        Assert.assertFalse(cleaned.contains("single quoted secret"));
        Assert.assertFalse(cleaned.contains("mySecret123"));
        Assert.assertEquals(CoarseToFineTransitionCascade.scrubDiagnostic(null), "");
        Assert.assertEquals(CoarseToFineTransitionCascade.scrubDiagnostic(""), "");
    }
}
