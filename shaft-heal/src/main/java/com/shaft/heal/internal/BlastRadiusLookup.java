package com.shaft.heal.internal;

/**
 * Best-effort reverse-caller fan-in for a retained locator fingerprint.
 * Missing graphs keep the one-test default so existing one-shot heals stay unchanged.
 */
final class BlastRadiusLookup {
    private BlastRadiusLookup() {
        throw new IllegalStateException("Utility class");
    }

    static int impactedTestCount(HistoryRecord retained) {
        if (retained == null || retained.fingerprint() == null) {
            return 1;
        }
        int callers = ReverseCallerIndex.impactedTests(retained.originalLocator());
        if (callers > 0) {
            return callers;
        }
        int outcomes = retained.outcomes() == null ? 0 : retained.outcomes().size();
        return Math.max(1, outcomes);
    }
}
