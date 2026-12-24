package com.shaft.heal.internal;

import com.shaft.heal.HealingConfiguration;
import com.shaft.heal.model.HealingCandidate;
import com.shaft.heal.model.HealingDecision;

import java.util.Comparator;
import java.util.List;

final class HealingDecisionEngine {
    private HealingDecisionEngine() {
        throw new IllegalStateException("Utility class");
    }

    static DecisionResult decide(
            List<RankedCandidate> candidates,
            HealingConfiguration configuration,
            boolean visibilityRequired) {
        return decide(candidates, configuration, visibilityRequired, 1);
    }

    /**
     * Blast-radius-aware decision. High fan-in locators raise the required confidence
     * and fail closed to review instead of auto-committing a shared heal.
     *
     * @param candidates ranked candidates
     * @param configuration heal configuration
     * @param visibilityRequired whether visibility is required
     * @param impactedTestCount reverse-caller fan-in
     * @return decision
     */
    static DecisionResult decide(
            List<RankedCandidate> candidates,
            HealingConfiguration configuration,
            boolean visibilityRequired,
            int impactedTestCount) {
        if (candidates.isEmpty()) {
            return result(HealingDecision.Status.NO_CANDIDATES, null, 0,
                    "No candidates matched the retained deterministic evidence.");
        }
        final HealingConfiguration effective;
        if (impactedTestCount > 1) {
            double required = com.shaft.heal.BlastRadiusScorer.requiredConfidence(
                    configuration.minimumConfidence(), impactedTestCount);
            double margin = com.shaft.heal.BlastRadiusScorer.requiredMargin(
                    configuration.ambiguityMargin(), impactedTestCount);
            effective = new HealingConfiguration(
                    required,
                    margin,
                    configuration.evidenceCategories(),
                    configuration.testIdAttributes(),
                    configuration.historyEnabled(),
                    configuration.historyPath(),
                    configuration.historyMaxEntries(),
                    configuration.historyRetention(),
                    configuration.visualEnabled(),
                    configuration.aiEnabled(),
                    configuration.aiTrigger(),
                    configuration.sourcePatchEnabled(),
                    configuration.ladderBudget());
        } else {
            effective = configuration;
        }
        List<RankedCandidate> ranked = candidates.stream()
                .sorted(rankingOrder())
                .toList();
        List<RankedCandidate> eligible = ranked.stream()
                .filter(candidate -> candidate.report().unique())
                .filter(candidate -> candidate.report().contextMatched())
                .filter(candidate -> !visibilityRequired || candidate.report().interactable())
                .toList();
        if (eligible.isEmpty()) {
            return result(HealingDecision.Status.REJECTED_PRECONDITION, null, 0,
                    "Candidates failed uniqueness, context, visibility, or interactability checks.");
        }
        List<RankedCandidate> deterministicEligible = eligible.stream()
                .filter(candidate -> candidate.report().score().deterministicScore() >= effective.minimumConfidence())
                .toList();
        if (deterministicEligible.isEmpty()) {
            RankedCandidate top = eligible.getFirst();
            double confidence = top.report().score().finalScore();
            // Issue #4194: a low-confidence best candidate is the wired trigger for a reviewable
            // SHAFT Doctor advisory proposal -- never an auto-applied replacement.
            String reason = com.shaft.heal.BlastRadiusScorer.highBlastRadius(impactedTestCount)
                    ? "HIGH_BLAST_RADIUS_REVIEW (impactedTests=" + impactedTestCount
                            + "): shared locator fan-in raised the required confidence."
                    : "The best deterministic candidate did not meet the minimum confidence.";
            return new DecisionResult(
                    new HealingDecision(HealingDecision.Status.BELOW_THRESHOLD, "", confidence,
                            reason,
                            true, true),
                    null);
        }
        List<RankedCandidate> finalEligible = deterministicEligible.stream()
                .sorted(rankingOrder())
                .toList();
        RankedCandidate top = finalEligible.getFirst();
        double confidence = top.report().score().finalScore();
        if (finalEligible.size() > 1) {
            double margin = confidence - finalEligible.get(1).report().score().finalScore();
            if (margin < effective.ambiguityMargin()) {
                return result(HealingDecision.Status.AMBIGUOUS, null, confidence,
                        "The leading candidate was not sufficiently separated from the next candidate.");
            }
        }
        if (com.shaft.heal.BlastRadiusScorer.highBlastRadius(impactedTestCount)) {
            return new DecisionResult(
                    new HealingDecision(HealingDecision.Status.BELOW_THRESHOLD, "", confidence,
                            "HIGH_BLAST_RADIUS_REVIEW (impactedTests=" + impactedTestCount
                                    + "): shared locator fan-in requires review before auto-commit.",
                            true, true),
                    null);
        }
        HealingDecision decision = new HealingDecision(
                HealingDecision.Status.RECOVERED,
                top.report().candidateId(),
                confidence,
                "A unique candidate passed deterministic confidence and action preconditions.",
                true,
                false);
        return new DecisionResult(decision, top);
    }

    static Comparator<RankedCandidate> rankingOrder() {
        return Comparator
                .comparingDouble((RankedCandidate candidate) -> candidate.report().score().finalScore())
                .reversed()
                .thenComparing(Comparator.comparingDouble(
                        (RankedCandidate candidate) -> candidate.report().score().deterministicScore()).reversed())
                .thenComparing(candidate -> candidate.report().candidateId());
    }

    private static DecisionResult result(
            HealingDecision.Status status,
            RankedCandidate candidate,
            double confidence,
            String reason) {
        return new DecisionResult(
                new HealingDecision(status, "", confidence, reason, true, false),
                candidate);
    }

    record DecisionResult(HealingDecision decision, RankedCandidate selected) {
    }
}
