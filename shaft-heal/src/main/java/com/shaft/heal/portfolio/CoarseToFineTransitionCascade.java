package com.shaft.heal.portfolio;

import com.shaft.heal.OracleLockWitnessVerifier;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Bounded coarse-to-fine transition cascade composing directly with
 * {@link OracleLockWitnessVerifier} to prevent false-green healing verdicts.
 */
public final class CoarseToFineTransitionCascade {

    /** Hard cap on ordered portfolio variants evaluated per failing transition. */
    public static final int MAX_PORTFOLIO_VARIANTS = 4;

    private static final Pattern ANSI_ESCAPE_PATTERN = Pattern.compile("\u001B\\[[;\\d]*[ -/]*[@-~]");
    private static final Pattern BEARER_PATTERN = Pattern.compile(
            "(?i)((?:bearer|basic|token|apikey)[ \\t]++)[A-Za-z0-9._~+/=-]++");
    private static final Pattern STANDALONE_KEY_PATTERN = Pattern.compile("(?:AIza[0-9A-Za-z_-]{10,}+|sk-[A-Za-z0-9_-]{10,}+)");
    private static final Pattern SECRET_KV_PATTERN = Pattern.compile(
            "(?i)(token|password|passwd|secret|api[_-]?key|authorization)"
                    + "([\"']?[ \\t]*+[:=][ \\t]*+)(?:\"(?:[^\"\\\\]++|\\\\.)*+\"|'(?:[^'\\\\]++|\\\\.)*+'|[^\\s,;\"'\\]}]++)");

    /** Three-stage coarse-to-fine transition ladder. */
    public enum CascadeStage {
        STAGE_1_COARSE_DOM_AX(1),
        STAGE_2_CLIMBING_QUIESCENCE(2),
        STAGE_3_SADDLE_IRC_LOCK(3);

        private final int depth;

        CascadeStage(int depth) {
            this.depth = depth;
        }

        int depth() {
            return depth;
        }
    }

    /** Deterministic replan action emitted alongside cascade diagnostics. */
    public enum ReplanAction {
        CONTINUE,
        PARAMETER_TUNE,
        SPLIT_INTERMEDIATE_MINIMUM,
        ABORT_FAIL_CLOSED
    }

    /**
     * One ordered healing strategy variant in the bounded portfolio.
     *
     * @param variantId unique strategy identifier
     * @param costTier non-negative relative cost tier (lower executes first)
     * @param coarseTimeoutMs positive coarse-stage budget in milliseconds
     * @param fineTimeoutMs positive fine-stage budget in milliseconds
     * @param witnessKind witness source required for lock verification
     */
    public record StrategyVariant(
            String variantId,
            int costTier,
            long coarseTimeoutMs,
            long fineTimeoutMs,
            OracleLockWitnessVerifier.Kind witnessKind) {

        /** Validates strategy metadata and positive timeout bounds. */
        public StrategyVariant {
            Objects.requireNonNull(variantId, "variantId");
            if (variantId.isBlank()) {
                throw new IllegalArgumentException("variantId must not be blank");
            }
            if (costTier < 0) {
                throw new IllegalArgumentException("costTier must be non-negative");
            }
            if (coarseTimeoutMs <= 0L || fineTimeoutMs <= 0L) {
                throw new IllegalArgumentException("timeouts must be positive");
            }
            Objects.requireNonNull(witnessKind, "witnessKind");
        }
    }

    /**
     * Decomposed sub-transition produced when splitting a stalled transition at an intermediate minimum.
     *
     * @param stepId identifier of the sub-transition step
     * @param fromStateHash starting state hash
     * @param toStateHash ending state hash
     * @param witnessKind witness kind used to verify the sub-step
     */
    public record SubTransition(
            String stepId,
            String fromStateHash,
            String toStateHash,
            OracleLockWitnessVerifier.Kind witnessKind) {

        /** Validates non-null sub-transition identifiers and hashes. */
        public SubTransition {
            Objects.requireNonNull(stepId, "stepId");
            Objects.requireNonNull(fromStateHash, "fromStateHash");
            Objects.requireNonNull(toStateHash, "toStateHash");
            Objects.requireNonNull(witnessKind, "witnessKind");
        }
    }

    /**
     * Sanitized execution artifacts from a cascade evaluation.
     *
     * @param terminalStage deepest stage reached during evaluation
     * @param variantId variant ID associated with the terminal outcome
     * @param replanAction recommended next action
     * @param elapsedMs non-negative total elapsed time in milliseconds
     * @param sanitizedDiagnostics immutable map with secrets and ANSI escapes redacted
     */
    public record EvaluationArtifacts(
            CascadeStage terminalStage,
            String variantId,
            ReplanAction replanAction,
            long elapsedMs,
            Map<String, String> sanitizedDiagnostics) {

        /** Scrubs all diagnostic entries before sealing the immutable map. */
        public EvaluationArtifacts {
            Objects.requireNonNull(terminalStage, "terminalStage");
            Objects.requireNonNull(variantId, "variantId");
            Objects.requireNonNull(replanAction, "replanAction");
            if (elapsedMs < 0L) {
                throw new IllegalArgumentException("elapsedMs must be non-negative");
            }
            Map<String, String> cleaned = new LinkedHashMap<>();
            if (sanitizedDiagnostics != null) {
                for (Map.Entry<String, String> entry : sanitizedDiagnostics.entrySet()) {
                    if (entry.getKey() != null) {
                        cleaned.put(entry.getKey(), scrubDiagnostic(entry.getValue()));
                    }
                }
            }
            sanitizedDiagnostics = Map.copyOf(cleaned);
        }
    }

    /**
     * Final verdict produced by {@link #evaluatePortfolio}.
     *
     * @param accepted {@code true} only when witness, assertion, causal delta, and anti-false-green all pass
     * @param winningVariantId winning variant identifier, or {@code ""} when rejected
     * @param witness post-step witness evaluated at Stage 3
     * @param causalPathConfirmed {@code true} when {@code preStateHash != postStateHash}
     * @param artifacts sanitized terminal artifacts and replan directive
     */
    public record CascadeVerdict(
            boolean accepted,
            String winningVariantId,
            OracleLockWitnessVerifier.@Nullable StateWitness witness,
            boolean causalPathConfirmed,
            EvaluationArtifacts artifacts) {

        /** Validates required verdict metadata. */
        public CascadeVerdict {
            Objects.requireNonNull(winningVariantId, "winningVariantId");
            Objects.requireNonNull(artifacts, "artifacts");
        }
    }

    /**
     * Probe result supplied by a caller executing one {@link StrategyVariant}.
     *
     * @param coarseMatched whether Stage 1 coarse DOM/AX matching succeeded
     * @param quiescenceReached whether Stage 2 climbing quiescence converged
     * @param witnessMatched whether Stage 3 post-step witness matched
     * @param productAssertionPassed whether the original product assertion still holds
     * @param productBugPresent whether a seeded/real product bug is present
     * @param locatorHealed whether a locator candidate was found
     * @param repairAttempt zero-based repair attempt count
     * @param preStateHash state hash prior to the transition
     * @param postStateHash state hash after the transition
     * @param elapsedMs elapsed milliseconds for this probe
     * @param rawDiagnostics raw diagnostic key/value pairs (scrubbed before storage)
     */
    public record ProbeOutcome(
            boolean coarseMatched,
            boolean quiescenceReached,
            boolean witnessMatched,
            boolean productAssertionPassed,
            boolean productBugPresent,
            boolean locatorHealed,
            int repairAttempt,
            String preStateHash,
            String postStateHash,
            long elapsedMs,
            Map<String, String> rawDiagnostics) {

        /** Validates hashes, elapsed time, and defensive-copies diagnostics. */
        public ProbeOutcome {
            Objects.requireNonNull(preStateHash, "preStateHash");
            Objects.requireNonNull(postStateHash, "postStateHash");
            if (elapsedMs < 0L) {
                throw new IllegalArgumentException("elapsedMs must be non-negative");
            }
            rawDiagnostics = rawDiagnostics == null ? Map.of() : Map.copyOf(rawDiagnostics);
        }
    }

    /** Functional probe hook invoked per ordered {@link StrategyVariant}. */
    @FunctionalInterface
    public interface VariantProbe {
        /**
         * Executes one strategy variant and returns its structured probe outcome.
         *
         * @param variant strategy variant to execute
         * @return non-null probe outcome
         */
        ProbeOutcome run(StrategyVariant variant);
    }

    private CoarseToFineTransitionCascade() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Executes up to {@link #MAX_PORTFOLIO_VARIANTS} ordered variants, advancing strictly when
     * coarse-to-fine stages or two-part {@link OracleLockWitnessVerifier} + causal delta checks fail.
     *
     * @param variants candidate strategy variants (sorted by cost tier, capped at 4)
     * @param probe execution callback producing a {@link ProbeOutcome} per variant
     * @return immutable {@link CascadeVerdict}
     */
    public static CascadeVerdict evaluatePortfolio(List<StrategyVariant> variants, VariantProbe probe) {
        Objects.requireNonNull(variants, "variants");
        Objects.requireNonNull(probe, "probe");
        if (variants.isEmpty()) {
            EvaluationArtifacts artifacts = new EvaluationArtifacts(
                    CascadeStage.STAGE_1_COARSE_DOM_AX,
                    "",
                    ReplanAction.ABORT_FAIL_CLOSED,
                    0L,
                    Map.of("reason", "empty_portfolio"));
            return new CascadeVerdict(false, "", null, false, artifacts);
        }

        List<StrategyVariant> ordered = new ArrayList<>(variants);
        ordered.sort(Comparator.comparingInt(StrategyVariant::costTier)
                .thenComparing(StrategyVariant::variantId));
        int limit = Math.min(ordered.size(), MAX_PORTFOLIO_VARIANTS);

        long totalElapsed = 0L;
        CascadeStage deepestStage = CascadeStage.STAGE_1_COARSE_DOM_AX;
        String lastVariantId = "";
        OracleLockWitnessVerifier.StateWitness lastWitness = null;
        boolean lastCausal = false;
        Map<String, String> lastDiagnostics = Map.of();

        for (int i = 0; i < limit; i++) {
            StrategyVariant variant = ordered.get(i);
            lastVariantId = variant.variantId();
            ProbeOutcome outcome;
            try {
                outcome = Objects.requireNonNull(probe.run(variant), "probeOutcome");
            } catch (RuntimeException ex) {
                lastDiagnostics = Map.of("variant_error", scrubDiagnostic(ex.getMessage()));
                continue;
            }
            totalElapsed += outcome.elapsedMs();
            lastDiagnostics = outcome.rawDiagnostics();

            CascadeStage stage = stageReached(outcome);
            if (stage.depth() > deepestStage.depth()) {
                deepestStage = stage;
            }
            if (stage != CascadeStage.STAGE_3_SADDLE_IRC_LOCK) {
                continue;
            }
            OracleLockWitnessVerifier.StateWitness witness =
                    new OracleLockWitnessVerifier.StateWitness(variant.witnessKind(), outcome.witnessMatched());
            lastWitness = witness;
            lastCausal = hasCausalDelta(outcome);
            if (isAcceptedAtStage3(witness, outcome, lastCausal)) {
                return acceptedVerdict(variant, witness, outcome, i, totalElapsed);
            }
        }
        return rejectedVerdict(deepestStage, lastVariantId, lastWitness, lastCausal, totalElapsed, limit, lastDiagnostics);
    }

    private static CascadeStage stageReached(ProbeOutcome outcome) {
        if (!outcome.coarseMatched()) {
            return CascadeStage.STAGE_1_COARSE_DOM_AX;
        }
        if (!outcome.quiescenceReached()) {
            return CascadeStage.STAGE_2_CLIMBING_QUIESCENCE;
        }
        return CascadeStage.STAGE_3_SADDLE_IRC_LOCK;
    }

    private static boolean hasCausalDelta(ProbeOutcome outcome) {
        return !outcome.preStateHash().isBlank()
                && !outcome.postStateHash().isBlank()
                && !outcome.preStateHash().equals(outcome.postStateHash());
    }

    private static boolean isAcceptedAtStage3(
            OracleLockWitnessVerifier.StateWitness witness, ProbeOutcome outcome, boolean causalDelta) {
        boolean oracleAccepted = OracleLockWitnessVerifier.acceptHeal(
                witness, outcome.productAssertionPassed(), outcome.repairAttempt());
        boolean falseGreen = OracleLockWitnessVerifier.wouldFalseGreen(
                outcome.productBugPresent(), outcome.locatorHealed());
        return oracleAccepted && causalDelta && !falseGreen;
    }

    private static CascadeVerdict acceptedVerdict(
            StrategyVariant variant,
            OracleLockWitnessVerifier.StateWitness witness,
            ProbeOutcome outcome,
            int attemptIndex,
            long totalElapsed) {
        Map<String, String> merged = new LinkedHashMap<>(outcome.rawDiagnostics());
        merged.put("verdict", "ACCEPTED");
        merged.put("attempt_index", String.valueOf(attemptIndex));
        EvaluationArtifacts artifacts = new EvaluationArtifacts(
                CascadeStage.STAGE_3_SADDLE_IRC_LOCK,
                variant.variantId(),
                ReplanAction.CONTINUE,
                totalElapsed,
                merged);
        return new CascadeVerdict(true, variant.variantId(), witness, true, artifacts);
    }

    private static CascadeVerdict rejectedVerdict(
            CascadeStage deepestStage,
            String lastVariantId,
            OracleLockWitnessVerifier.@Nullable StateWitness lastWitness,
            boolean lastCausal,
            long totalElapsed,
            int limit,
            Map<String, String> lastDiagnostics) {
        ReplanAction fallback = switch (deepestStage) {
            case STAGE_3_SADDLE_IRC_LOCK -> ReplanAction.SPLIT_INTERMEDIATE_MINIMUM;
            case STAGE_2_CLIMBING_QUIESCENCE -> ReplanAction.PARAMETER_TUNE;
            case STAGE_1_COARSE_DOM_AX -> ReplanAction.ABORT_FAIL_CLOSED;
        };
        Map<String, String> merged = new LinkedHashMap<>(lastDiagnostics);
        merged.put("verdict", "REJECTED");
        merged.put("variants_tried", String.valueOf(limit));
        merged.put("portfolio_cap", String.valueOf(MAX_PORTFOLIO_VARIANTS));
        EvaluationArtifacts artifacts = new EvaluationArtifacts(
                deepestStage, lastVariantId, fallback, totalElapsed, merged);
        return new CascadeVerdict(false, "", lastWitness, lastCausal, artifacts);
    }

    /**
     * Decomposes a stalled transition {@code R -> P} into two sub-transitions {@code [R -> M, M -> P]}
     * anchored at an intermediate minimum state hash.
     *
     * @param transitionId parent transition identifier
     * @param reactantStateHash starting state hash ({@code R})
     * @param intermediateStateHash intermediate minimum state hash ({@code M})
     * @param productStateHash target state hash ({@code P})
     * @param witnessKind witness kind verifying both sub-transitions
     * @return immutable two-element list {@code [R -> M, M -> P]}
     */
    public static List<SubTransition> splitAtIntermediateMinimum(
            String transitionId,
            String reactantStateHash,
            String intermediateStateHash,
            String productStateHash,
            OracleLockWitnessVerifier.Kind witnessKind) {
        Objects.requireNonNull(transitionId, "transitionId");
        Objects.requireNonNull(reactantStateHash, "reactantStateHash");
        Objects.requireNonNull(intermediateStateHash, "intermediateStateHash");
        Objects.requireNonNull(productStateHash, "productStateHash");
        Objects.requireNonNull(witnessKind, "witnessKind");
        if (transitionId.isBlank()
                || reactantStateHash.isBlank()
                || intermediateStateHash.isBlank()
                || productStateHash.isBlank()) {
            throw new IllegalArgumentException("transition and state hashes must not be blank");
        }
        String normalized = transitionId.trim().toLowerCase(Locale.ROOT);
        return List.of(
                new SubTransition(
                        normalized + ":step1_to_intermediate",
                        reactantStateHash,
                        intermediateStateHash,
                        witnessKind),
                new SubTransition(
                        normalized + ":step2_to_product",
                        intermediateStateHash,
                        productStateHash,
                        witnessKind));
    }

    /**
     * Redacts ANSI escape sequences, Bearer credentials, and secret key-value tokens.
     *
     * @param raw diagnostic text
     * @return sanitized string with credentials removed
     */
    public static String scrubDiagnostic(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String noAnsi = ANSI_ESCAPE_PATTERN.matcher(raw).replaceAll("");
        String noBearer = BEARER_PATTERN.matcher(noAnsi).replaceAll("$1[REDACTED]");
        String noStandalone = STANDALONE_KEY_PATTERN.matcher(noBearer).replaceAll("[REDACTED]");
        return SECRET_KV_PATTERN.matcher(noStandalone).replaceAll("$1$2[REDACTED]");
    }
}
