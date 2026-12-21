package com.shaft.validation;

/**
 * Four-state outcome for a {@code verifyThat().knownDefect()} flip assertion.
 */
public enum KnownDefectResult {
    /** The asserted condition held and the defect is not currently expected. */
    PASS,
    /** The asserted condition failed and the defect is currently expected. */
    KNOWN_DEFECT,
    /** The asserted condition now holds even though the defect was expected. */
    DEFECT_FIXED,
    /** The asserted condition failed and no known-defect expectation applies. */
    FAIL
}
