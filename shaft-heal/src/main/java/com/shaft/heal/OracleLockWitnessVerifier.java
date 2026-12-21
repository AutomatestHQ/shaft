package com.shaft.heal;

import java.util.Locale;
import java.util.Objects;

/**
 * Oracle-locked heal verifier. A heal is accepted only when a post-step witness agrees and
 * the product assertion still holds. Repair retries never exceed {@code k = 2}.
 */
public final class OracleLockWitnessVerifier {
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
        if (repairAttempt > 2) {
            return false;
        }
        if (witness == null || !witness.matched()) {
            return false;
        }
        return productAssertionPassed;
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
        return Kind.valueOf(Objects.requireNonNullElse(kindName, "DOM").toUpperCase(Locale.ROOT));
    }
}
