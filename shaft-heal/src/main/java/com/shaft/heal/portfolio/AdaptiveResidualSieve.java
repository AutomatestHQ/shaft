package com.shaft.heal.portfolio;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Deterministic adaptive residual sieve that freezes already-validated scenarios across
 * evolutionary generations while keeping full witness re-verification mandatory at promotion.
 */
public final class AdaptiveResidualSieve {

    /** Evaluation mode controlling which scenarios are executed in a generation. */
    public enum EvalMode {
        STATIC_FULL,
        ADAPTIVE_RESIDUAL,
        PROMOTION_GATE
    }

    /**
     * Outcome of evaluating a single scenario in one generation.
     *
     * @param scenarioId stable scenario identifier
     * @param oracleValidated whether the scenario passed its oracle witness check
     * @param score finite scalar quality score (rejects {@code NaN} and {@code Infinity})
     * @param evaluationSteps non-negative count of evaluation steps executed
     */
    public record ScenarioOutcome(
            String scenarioId,
            boolean oracleValidated,
            double score,
            long evaluationSteps) {

        /** Validates non-blank identifier, finite score, and non-negative step count. */
        public ScenarioOutcome {
            Objects.requireNonNull(scenarioId, "scenarioId");
            if (scenarioId.isBlank()) {
                throw new IllegalArgumentException("scenarioId must not be blank");
            }
            if (!Double.isFinite(score)) {
                throw new IllegalArgumentException("score must be finite, got: " + score);
            }
            if (evaluationSteps < 0) {
                throw new IllegalArgumentException("evaluationSteps must be non-negative, got: " + evaluationSteps);
            }
        }
    }

    /**
     * Immutable partition snapshot after one generation of adaptive sieving.
     *
     * @param generation zero-based generation index
     * @param frozenWitnessIds immutable set of validated scenario IDs frozen from prior/current steps
     * @param activeResidualIds immutable ordered list of remaining unresolved scenario IDs
     * @param witnessSetSha256 SHA-256 digest of the canonically sorted frozen witness ID set
     * @param cumulativeEvaluations total evaluation steps spent across all generations so far
     * @param staticEquivalentEvaluations steps a static full-suite baseline would have spent
     * @param lastEvalMode evaluation mode that produced this partition, or {@code null} at generation 0
     */
    public record ResidualPartition(
            int generation,
            Set<String> frozenWitnessIds,
            List<String> activeResidualIds,
            String witnessSetSha256,
            long cumulativeEvaluations,
            long staticEquivalentEvaluations,
            @Nullable EvalMode lastEvalMode) {

        /** Convenience constructor defaulting {@code lastEvalMode} to {@code null}. */
        public ResidualPartition(
                int generation,
                Set<String> frozenWitnessIds,
                List<String> activeResidualIds,
                String witnessSetSha256,
                long cumulativeEvaluations,
                long staticEquivalentEvaluations) {
            this(generation, frozenWitnessIds, activeResidualIds, witnessSetSha256,
                    cumulativeEvaluations, staticEquivalentEvaluations, null);
        }

        /** Normalizes witness and residual collections into immutable snapshots. */
        public ResidualPartition {
            if (generation < 0) {
                throw new IllegalArgumentException("generation must be non-negative");
            }
            frozenWitnessIds = Set.copyOf(new TreeSet<>(Objects.requireNonNull(frozenWitnessIds, "frozenWitnessIds")));
            activeResidualIds = List.copyOf(Objects.requireNonNull(activeResidualIds, "activeResidualIds"));
            Objects.requireNonNull(witnessSetSha256, "witnessSetSha256");
            if (cumulativeEvaluations < 0 || staticEquivalentEvaluations < 0) {
                throw new IllegalArgumentException("evaluation counts must be non-negative");
            }
        }

        /**
         * Fraction of static baseline evaluations saved by freezing validated witnesses.
         *
         * @return value in {@code [0.0, 1.0]} when baseline is positive, or {@code 0.0} otherwise
         */
        public double evaluationSavingsRatio() {
            if (staticEquivalentEvaluations <= 0L) {
                return 0.0d;
            }
            double ratio = 1.0d - ((double) cumulativeEvaluations / (double) staticEquivalentEvaluations);
            return Math.max(0.0d, Math.min(1.0d, ratio));
        }
    }

    private AdaptiveResidualSieve() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Creates an initial generation-0 partition with all scenarios active.
     *
     * @param allScenarioIds ordered scenario identifiers to track
     * @return initial partition with no frozen witnesses
     */
    public static ResidualPartition initialPartition(Collection<String> allScenarioIds) {
        Objects.requireNonNull(allScenarioIds, "allScenarioIds");
        Set<String> deduped = new LinkedHashSet<>();
        for (String id : allScenarioIds) {
            Objects.requireNonNull(id, "scenarioId");
            if (id.isBlank()) {
                throw new IllegalArgumentException("scenarioId must not be blank");
            }
            deduped.add(id);
        }
        return new ResidualPartition(
                0, Set.of(), List.copyOf(deduped), computeWitnessSha256(Set.of()), 0L, 0L);
    }

    /**
     * Advances a partition by one generation according to the requested {@link EvalMode}.
     *
     * @param current current partition snapshot
     * @param outcomes scenario outcomes observed in this generation
     * @param mode evaluation mode governing freezing and verification
     * @param fullSuiteSize total number of scenarios in the static baseline suite
     * @return next immutable {@link ResidualPartition}
     */
    public static ResidualPartition advanceGeneration(
            ResidualPartition current,
            List<ScenarioOutcome> outcomes,
            EvalMode mode,
            int fullSuiteSize) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(outcomes, "outcomes");
        Objects.requireNonNull(mode, "mode");
        if (fullSuiteSize < 0) {
            throw new IllegalArgumentException("fullSuiteSize must be non-negative");
        }

        long stepSum = 0L;
        Set<String> seenIds = new LinkedHashSet<>();
        Set<String> newlyValidated = new TreeSet<>();
        Set<String> failedIds = new TreeSet<>();

        for (ScenarioOutcome outcome : outcomes) {
            Objects.requireNonNull(outcome, "outcome");
            seenIds.add(outcome.scenarioId());
            stepSum += Math.max(1L, outcome.evaluationSteps());
            if (outcome.oracleValidated()) {
                newlyValidated.add(outcome.scenarioId());
            } else {
                failedIds.add(outcome.scenarioId());
            }
        }

        long nextCumulative = current.cumulativeEvaluations() + stepSum;
        long nextStaticEquivalent = current.staticEquivalentEvaluations() + Math.max(fullSuiteSize, seenIds.size());
        Set<String> nextFrozen = new TreeSet<>();
        List<String> nextActive = new ArrayList<>();

        if (mode == EvalMode.PROMOTION_GATE || mode == EvalMode.STATIC_FULL) {
            partitionFullVerification(current, seenIds, newlyValidated, failedIds, nextFrozen, nextActive);
        } else {
            partitionAdaptiveResidual(current, newlyValidated, failedIds, nextFrozen, nextActive);
        }

        nextActive.sort(Comparator.naturalOrder());
        return new ResidualPartition(
                current.generation() + 1,
                Collections.unmodifiableSet(nextFrozen),
                Collections.unmodifiableList(nextActive),
                computeWitnessSha256(nextFrozen),
                nextCumulative,
                nextStaticEquivalent,
                mode);
    }

    private static void partitionFullVerification(
            ResidualPartition current,
            Set<String> seenIds,
            Set<String> newlyValidated,
            Set<String> failedIds,
            Set<String> nextFrozen,
            List<String> nextActive) {
        Set<String> expectedAll = new TreeSet<>(current.frozenWitnessIds());
        expectedAll.addAll(current.activeResidualIds());
        expectedAll.addAll(seenIds);
        for (String id : expectedAll) {
            if (newlyValidated.contains(id) && !failedIds.contains(id)) {
                nextFrozen.add(id);
            } else {
                nextActive.add(id);
            }
        }
    }

    private static void partitionAdaptiveResidual(
            ResidualPartition current,
            Set<String> newlyValidated,
            Set<String> failedIds,
            Set<String> nextFrozen,
            List<String> nextActive) {
        nextFrozen.addAll(current.frozenWitnessIds());
        nextFrozen.addAll(newlyValidated);
        nextFrozen.removeAll(failedIds);
        for (String id : current.activeResidualIds()) {
            if (!nextFrozen.contains(id)) {
                nextActive.add(id);
            }
        }
        for (String failed : failedIds) {
            if (!nextActive.contains(failed)) {
                nextActive.add(failed);
            }
        }
    }

    /**
     * Checks whether a promotion gate partition fully verified every tracked scenario.
     * Requires {@link EvalMode#PROMOTION_GATE} or {@link EvalMode#STATIC_FULL} verification
     * so inner {@link EvalMode#ADAPTIVE_RESIDUAL} generations can never self-promote.
     *
     * @param partition partition produced by {@link #advanceGeneration}
     * @return {@code true} only when full verification passed with zero active residuals
     */
    public static boolean isPromotionReady(ResidualPartition partition) {
        Objects.requireNonNull(partition, "partition");
        EvalMode mode = partition.lastEvalMode();
        boolean fullVerified = mode == EvalMode.PROMOTION_GATE || mode == EvalMode.STATIC_FULL;
        return fullVerified && !partition.frozenWitnessIds().isEmpty() && partition.activeResidualIds().isEmpty();
    }

    /**
     * Computes a deterministic SHA-256 hex digest over canonically sorted witness IDs in UTF-8.
     *
     * @param witnessIds set of witness identifiers
     * @return lowercase 64-char hex digest
     */
    public static String computeWitnessSha256(Set<String> witnessIds) {
        Objects.requireNonNull(witnessIds, "witnessIds");
        TreeSet<String> sorted = new TreeSet<>(witnessIds);
        String canonical = String.join("\n", sorted);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
