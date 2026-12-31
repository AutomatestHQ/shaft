package com.shaft.pilot.telemetry;

/**
 * Normalized test case execution outcome for open-standard SHAFT Pilot Pulse summary receipts.
 */
public enum PulseCaseOutcome {
    /** Test case passed on its initial attempt. */
    PASS,
    /** Test case failed after all configured retries. */
    FAIL,
    /** Test case failed initially and passed on retry. */
    RETRY_PASS,
    /** Test case was skipped or disabled. */
    SKIP
}
