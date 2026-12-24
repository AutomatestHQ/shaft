package com.shaft.heal.internal;

import com.shaft.heal.BlastRadiusScorer;
import com.shaft.heal.HealingConfiguration;
import com.shaft.heal.model.HealingCandidate;
import com.shaft.heal.model.HealingDecision;
import com.shaft.heal.model.HealingScore;
import com.shaft.heal.model.LocatorFingerprint;
import org.openqa.selenium.By;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class BlastRadiusHealingDecisionEngineTest {
    @Test
    public void highFanInRaisesConfidenceAndFlagsReview() {
        Assert.assertTrue(BlastRadiusScorer.requiredConfidence(0.75, 20) > BlastRadiusScorer.requiredConfidence(0.75, 1));
        Assert.assertTrue(BlastRadiusScorer.highBlastRadius(12));
        Assert.assertTrue(BlastRadiusScorer.requiredMargin(0.10, 20) >= BlastRadiusScorer.requiredMargin(0.10, 1));
        HealingConfiguration configuration = configuration();
        RankedCandidate candidate = candidate("a", 0.80);
        HealingDecisionEngine.DecisionResult low = HealingDecisionEngine.decide(
                List.of(candidate), configuration, true, 1);
        HealingDecisionEngine.DecisionResult high = HealingDecisionEngine.decide(
                List.of(candidate), configuration, true, 20);
        Assert.assertEquals(low.decision().status(), HealingDecision.Status.RECOVERED);
        Assert.assertEquals(high.decision().status(), HealingDecision.Status.BELOW_THRESHOLD);
        Assert.assertTrue(high.decision().reason().contains("HIGH_BLAST_RADIUS_REVIEW"));
        Assert.assertTrue(high.decision().reason().contains("impactedTests=20"));

        RankedCandidate highConfidence = candidate("b", 0.99);
        HealingDecisionEngine.DecisionResult highConfReview = HealingDecisionEngine.decide(
                List.of(highConfidence), configuration, true, 20);
        Assert.assertEquals(highConfReview.decision().status(), HealingDecision.Status.BELOW_THRESHOLD);
        Assert.assertNull(highConfReview.selected());
        Assert.assertTrue(highConfReview.decision().reason().contains("HIGH_BLAST_RADIUS_REVIEW"));
        Assert.assertTrue(highConfReview.decision().reason().contains("impactedTests=20"));
        Assert.assertTrue(highConfReview.decision().reason().contains("requires review before auto-commit"));
    }

    private static HealingConfiguration configuration() {
        return new HealingConfiguration(0.75, 0.10, Set.of("accessibility"), List.of("data-testid"),
                false, Path.of("target"), 10, Duration.ofDays(1),
                false, false, HealingConfiguration.AiTrigger.NEVER, false, Duration.ZERO);
    }

    private static RankedCandidate candidate(String id, double score) {
        LocatorFingerprint fingerprint = new LocatorFingerprint(
                LocatorFingerprint.CURRENT_SCHEMA_VERSION,
                "button",
                "Login",
                "Login",
                "Login",
                id,
                id,
                "button",
                "button",
                "",
                "",
                Map.of(),
                Map.of(),
                "");
        HealingCandidate report = new HealingCandidate(
                id, By.id(id).toString(), fingerprint,
                new HealingScore(score, null, null, score, Map.of("accessibility", 1.0)),
                List.of("accessibility=1.000"), true, true, true, true);
        return new RankedCandidate(null, By.id(id), report);
    }
}
