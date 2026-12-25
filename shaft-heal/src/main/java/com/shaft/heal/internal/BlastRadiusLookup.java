package com.shaft.heal.internal;

import com.shaft.heal.BlastRadiusScorer;

/**
 * Best-effort reverse-caller fan-in for a retained locator fingerprint.
 * Missing graphs keep the one-test default so existing one-shot heals stay unchanged.
 */
final class BlastRadiusLookup {
    private BlastRadiusLookup() {
        throw new IllegalStateException("Utility class");
    }

    static int impactedTestCount(HistoryRecord retained) {
        return impactFor(retained).impactedTestCount();
    }

    static BlastRadiusScorer.Impact impactFor(HistoryRecord retained) {
        if (retained == null || retained.fingerprint() == null) {
            return new BlastRadiusScorer.Impact(1, 1, 1, "asm");
        }
        ReverseCallerIndex.LookupResult lookup = ReverseCallerIndex.lookup(retained.originalLocator());
        if (lookup.impactedTests() > 0) {
            return new BlastRadiusScorer.Impact(
                    lookup.impactedTests(),
                    lookup.impactedTests(),
                    lookup.fromScip() ? 2 : 1,
                    lookup.fromScip() ? "scip" : "asm");
        }
        int outcomes = retained.outcomes() == null ? 0 : retained.outcomes().size();
        int count = Math.max(1, outcomes);
        return new BlastRadiusScorer.Impact(count, count, 1, "asm");
    }
}
