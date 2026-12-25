package com.shaft.heal;

import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Oracle-locked heal verifier. A heal is accepted only when a post-step witness agrees and
 * the product assertion still holds. Repair retries never exceed {@code k = 2}.
 */
public final class OracleLockWitnessVerifier {
    /** Hard upper bound on modal-dismiss or scroll-into-view repair retries ({@code k <= 2}). */
    public static final int MAX_REPAIR_ATTEMPTS = 2;

    /** Witness sources. */
    public enum Kind {
        DOM,
        OCULIX,
        OS_PREDICATE
    }

    /**
     * One post-step witness.
     *
     * @param kind source
     * @param matched whether the witness matched the expected state
     */
    public record StateWitness(Kind kind, boolean matched) {
    }

    /**
     * Evaluates a post-step state witness (DOM, OculiX 4.0, or OS predicate).
     */
    @FunctionalInterface
    public interface StateWitnessEvaluator {
        /**
         * Evaluates the post-step witness for the requested kind.
         *
         * @param witnessKind witness source kind
         * @return observed state witness, or {@code null} when unavailable
         */
        StateWitness evaluate(Kind witnessKind);
    }

    /**
     * Executes one bounded modal-dismiss or scroll-into-view repair step.
     */
    @FunctionalInterface
    public interface RepairAction {
        /**
         * Applies a single bounded repair attempt.
         *
         * @param attemptNumber 1-based repair attempt ({@code 1..MAX_REPAIR_ATTEMPTS})
         * @return {@code true} when a repair action was applied
         */
        boolean apply(int attemptNumber);
    }

    /**
     * Result of an oracle-locked bounded repair verification.
     *
     * @param accepted whether the heal was accepted under Law L6+
     * @param attemptsUsed number of bounded repair attempts executed ({@code 0..2})
     * @param witnessKind witness source kind consulted
     * @param reason deterministic acceptance or fail-closed rejection reason
     */
    public record RepairOutcome(boolean accepted, int attemptsUsed, Kind witnessKind, String reason) {
    }

    private OracleLockWitnessVerifier() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Accepts a heal only when a witness and the product assertion both pass.
     *
     * @param witness post-step witness, required
     * @param productAssertionPassed whether the original product assertion still holds
     * @param repairAttempt 0-based repair attempt
     * @return {@code true} only when the heal is locked to a passing witness and assertion
     */
    public static boolean acceptHeal(StateWitness witness, boolean productAssertionPassed, int repairAttempt) {
        if (repairAttempt < 0 || repairAttempt > MAX_REPAIR_ATTEMPTS) {
            return false;
        }
        if (witness == null || !witness.matched()) {
            return false;
        }
        return productAssertionPassed;
    }

    /**
     * Runs the bounded {@code k <= 2} oracle-locked repair loop. Product assertion failures
     * ({@code D6}) abort immediately so real regressions never heal into false greens.
     *
     * @param witnessKind post-step witness kind ({@code DOM}, {@code OCULIX}, or {@code OS_PREDICATE})
     * @param witnessEvaluator post-step witness evaluator SPI
     * @param productAssertion original product assertion check
     * @param repairAction optional bounded modal/scroll repair callback
     * @return fail-closed {@link RepairOutcome}
     */
    public static RepairOutcome verifyWithBoundedRepair(
            Kind witnessKind,
            StateWitnessEvaluator witnessEvaluator,
            BooleanSupplier productAssertion,
            RepairAction repairAction) {
        Kind resolvedKind = witnessKind == null ? Kind.DOM : witnessKind;
        if (witnessEvaluator == null || productAssertion == null) {
            return new RepairOutcome(false, 0, resolvedKind, "MISSING_WITNESS_OR_ASSERTION");
        }
        int attemptsUsed = 0;
        for (int attempt = 0; attempt <= MAX_REPAIR_ATTEMPTS; attempt++) {
            boolean assertionOk = productAssertion.getAsBoolean();
            if (!assertionOk) {
                return new RepairOutcome(false, attemptsUsed, resolvedKind, "D6_PRODUCT_ASSERTION_FAILED");
            }
            StateWitness observed = witnessEvaluator.evaluate(resolvedKind);
            if (acceptHeal(observed, true, attempt)) {
                return new RepairOutcome(true, attemptsUsed, resolvedKind, "WITNESS_AND_ASSERTION_VERIFIED");
            }
            if (attempt == MAX_REPAIR_ATTEMPTS || repairAction == null) {
                break;
            }
            attemptsUsed = attempt + 1;
            if (!repairAction.apply(attemptsUsed)) {
                return new RepairOutcome(false, attemptsUsed, resolvedKind, "REPAIR_ACTION_UNAVAILABLE");
            }
        }
        return new RepairOutcome(false, attemptsUsed, resolvedKind, "WITNESS_UNVERIFIED_AFTER_BOUNDED_REPAIR");
    }

    /**
     * Bounded modal/scroll repair loop.
     *
     * @param productBugPresent seeded D6 product bug
     * @param locatorHealed whether a locator candidate was found
     * @return {@code true} if a false green would be produced
     */
    public static boolean wouldFalseGreen(boolean productBugPresent, boolean locatorHealed) {
        return productBugPresent && locatorHealed;
    }

    /**
     * Parses a witness kind name, defaulting to DOM.
     *
     * @param kindName witness kind name
     * @return parsed kind
     */
    public static Kind parse(String kindName) {
        if (kindName == null || kindName.isBlank()) {
            return Kind.DOM;
        }
        return Kind.valueOf(kindName.trim().toUpperCase(Locale.ROOT));
    }
}
