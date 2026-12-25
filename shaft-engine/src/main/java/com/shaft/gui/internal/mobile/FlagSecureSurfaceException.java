package com.shaft.gui.internal.mobile;

/**
 * Deterministic exception thrown when Android {@code FLAG_SECURE} blanks a captured surface frame.
 */
public final class FlagSecureSurfaceException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    /**
     * Creates a {@link FlagSecureSurfaceException} with a diagnostic message.
     *
     * @param message actionable root-cause description
     */
    public FlagSecureSurfaceException(String message) {
        super(message);
    }
}
