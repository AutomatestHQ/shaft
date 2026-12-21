package com.shaft.validation.media;

import com.shaft.validation.ValidationEnums;

/**
 * Terminal result of one fluent video assertion.
 *
 * <p>This type stays outside the SHAFT validations builder cycle so video checks
 * can run without importing {@code ValidationsBuilder}.</p>
 */
public final class VideoAssertion {
    private final ValidationEnums.ValidationCategory validationCategory;
    private final boolean passed;
    private final String message;

    /**
     * Creates one video assertion terminal.
     *
     * @param validationCategory hard assert or soft verify
     * @param passed whether the media check passed
     * @param message failure text
     */
    public VideoAssertion(ValidationEnums.ValidationCategory validationCategory, boolean passed, String message) {
        this.validationCategory = validationCategory;
        this.passed = passed;
        this.message = message;
    }

    /**
     * Runs the assertion. Hard asserts fail the test immediately. Soft verifies
     * throw the same error so a failed media check is never silent.
     *
     * @throws AssertionError when the media check failed
     */
    public void perform() {
        if (passed) {
            return;
        }
        throw new AssertionError(message + " [" + validationCategory + "]");
    }
}
