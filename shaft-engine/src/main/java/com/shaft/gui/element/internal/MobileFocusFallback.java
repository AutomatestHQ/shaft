package com.shaft.gui.element.internal;

/**
 * iOS WebDriverAgent custom-field focus fallback and DPR-normalized tap coordinate clamping.
 */
public final class MobileFocusFallback {
    private MobileFocusFallback() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Clamped physical/logical tap coordinate pair.
     *
     * @param x clamped X coordinate
     * @param y clamped Y coordinate
     */
    public record TapPoint(int x, int y) {
    }

    /**
     * Resolves whether an iOS custom-rendered input is focused when WDA {@code activeElement}
     * throws {@code NoSuchElement}, falling back to keyboard visibility and target focus flag.
     *
     * @param activeElementFound {@code true} when WDA returned a valid active element
     * @param keyboardVisible {@code true} when {@code XCUIElementTypeKeyboard} is visible
     * @param targetReportsFocus {@code true} when the tapped element reports focused/hasFocus
     * @return {@code true} when focus is confirmed
     */
    public static boolean isInputFocused(
            boolean activeElementFound, boolean keyboardVisible, boolean targetReportsFocus) {
        if (activeElementFound) {
            return true;
        }
        return keyboardVisible && targetReportsFocus;
    }

    /**
     * Converts logical CSS/UI coordinates into clamped physical pixels for a given DPR and viewport.
     *
     * @param logicalX logical X coordinate
     * @param logicalY logical Y coordinate
     * @param devicePixelRatio positive DPR multiplier
     * @param viewportWidthPx physical viewport width in pixels
     * @param viewportHeightPx physical viewport height in pixels
     * @return clamped physical tap point within {@code [0, width-1] x [0, height-1]}
     */
    public static TapPoint clampDprPoint(
            double logicalX,
            double logicalY,
            double devicePixelRatio,
            int viewportWidthPx,
            int viewportHeightPx) {
        double dpr = devicePixelRatio > 0.0 ? devicePixelRatio : 1.0;
        int maxX = Math.max(0, viewportWidthPx - 1);
        int maxY = Math.max(0, viewportHeightPx - 1);
        int px = (int) Math.round(logicalX * dpr);
        int py = (int) Math.round(logicalY * dpr);
        return new TapPoint(Math.clamp(px, 0, maxX), Math.clamp(py, 0, maxY));
    }
}
