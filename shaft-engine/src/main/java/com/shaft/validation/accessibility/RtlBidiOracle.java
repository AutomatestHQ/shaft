package com.shaft.validation.accessibility;

import java.util.Locale;

/**
 * Deterministic {@code ar-EG} RTL layout and bidi isolation checks.
 */
public final class RtlBidiOracle {
    private RtlBidiOracle() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Checks Arabic locale documents for RTL direction and isolated Latin tokens.
     *
     * @param localeTag document locale, for example {@code ar-EG}
     * @param direction computed CSS direction
     * @param inlineLtrWrapped whether Latin tokens are wrapped in {@code bdi} or {@code dir=ltr}
     * @return {@code true} when RTL layout is consistent
     */
    public static boolean isRtlLayoutValid(String localeTag, String direction, boolean inlineLtrWrapped) {
        String locale = localeTag == null ? "" : localeTag.toLowerCase(Locale.ROOT);
        boolean arabic = locale.startsWith("ar");
        if (!arabic) {
            return true;
        }
        return "rtl".equalsIgnoreCase(direction) && inlineLtrWrapped;
    }

    /**
     * Checks that logical order advances right-to-left on the x axis.
     *
     * @param firstLogicalX x-coordinate of the first logical item
     * @param lastLogicalX x-coordinate of the last logical item
     * @return {@code true} when the first logical item sits to the right of the last
     */
    public static boolean logicalStartIsOnTheRight(double firstLogicalX, double lastLogicalX) {
        return firstLogicalX > lastLogicalX;
    }
}
