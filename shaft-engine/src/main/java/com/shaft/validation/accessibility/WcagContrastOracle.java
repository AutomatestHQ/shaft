package com.shaft.validation.accessibility;

/**
 * WCAG 2.2 AA contrast oracle using relative luminance.
 */
public final class WcagContrastOracle {
    private WcagContrastOracle() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Checks WCAG 2.2 AA contrast for a foreground and background pair.
     *
     * @param foregroundRgb packed 0xRRGGBB foreground
     * @param backgroundRgb packed 0xRRGGBB background
     * @param largeText whether the large-text 3:1 threshold applies
     * @return {@code true} when contrast meets WCAG 2.2 AA
     */
    public static boolean meetsAa(int foregroundRgb, int backgroundRgb, boolean largeText) {
        double ratio = contrastRatio(foregroundRgb, backgroundRgb);
        return largeText ? ratio + 1e-9 >= 3.0 : ratio + 1e-9 >= 4.5;
    }

    /**
     * Computes the WCAG contrast ratio for a foreground and background pair.
     *
     * @param foregroundRgb packed 0xRRGGBB foreground
     * @param backgroundRgb packed 0xRRGGBB background
     * @return contrast ratio
     */
    public static double contrastRatio(int foregroundRgb, int backgroundRgb) {
        double l1 = luminance(foregroundRgb);
        double l2 = luminance(backgroundRgb);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double luminance(int rgb) {
        double r = channel((rgb >> 16) & 0xFF);
        double g = channel((rgb >> 8) & 0xFF);
        double b = channel(rgb & 0xFF);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double channel(int value) {
        double c = value / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
