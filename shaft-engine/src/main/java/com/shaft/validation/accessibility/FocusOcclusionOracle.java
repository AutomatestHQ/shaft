package com.shaft.validation.accessibility;

/**
 * Deterministic sticky-header focus-occlusion check using bounding boxes.
 */
public final class FocusOcclusionOracle {
    private FocusOcclusionOracle() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Axis-aligned box in CSS pixels.
     *
     * @param x left
     * @param y top
     * @param width width
     * @param height height
     */
    public record Box(double x, double y, double width, double height) {
        double right() { return x + width; }
        double bottom() { return y + height; }
    }

    /**
     * Reports whether a sticky header fully covers the focused control.
     *
     * @param focused focused control box
     * @param stickyHeader sticky header box
     * @return {@code true} when the focused control is fully covered by the header
     */
    public static boolean isOccluded(Box focused, Box stickyHeader) {
        if (focused == null || stickyHeader == null) {
            return false;
        }
        boolean overlap = focused.x() < stickyHeader.right()
                && focused.right() > stickyHeader.x()
                && focused.y() < stickyHeader.bottom()
                && focused.bottom() > stickyHeader.y();
        if (!overlap) {
            return false;
        }
        return focused.y() < stickyHeader.bottom() && focused.bottom() <= stickyHeader.bottom() + 0.5;
    }
}
