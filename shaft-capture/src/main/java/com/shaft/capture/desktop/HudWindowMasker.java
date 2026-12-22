package com.shaft.capture.desktop;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.Objects;
import java.util.Set;

/**
 * Paints excluded HUD window rectangles out of a captured desktop frame.
 */
public final class HudWindowMasker {
    HudWindowMasker() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Copies {@code source} and fills each resolved excluded window with opaque black.
     *
     * @param source captured frame
     * @param excludedWindowIds HUD window identifiers
     * @param lookup bounds resolver
     * @param originX virtual-desktop origin X of {@code source}
     * @param originY virtual-desktop origin Y of {@code source}
     * @return masked copy, or the original copy when nothing could be excluded
     */
    public static BufferedImage exclude(
            BufferedImage source,
            Set<Long> excludedWindowIds,
            WindowBoundsLookup lookup,
            int originX,
            int originY) {
        BufferedImage copy = copyImage(Objects.requireNonNull(source, "source"));
        if (excludedWindowIds == null || excludedWindowIds.isEmpty() || lookup == null) {
            return copy;
        }
        Graphics2D graphics = copy.createGraphics();
        try {
            graphics.setColor(java.awt.Color.BLACK);
            for (Long windowId : excludedWindowIds) {
                if (windowId == null) {
                    continue;
                }
                Rectangle bounds = lookup.bounds(windowId);
                if (bounds == null || bounds.width <= 0 || bounds.height <= 0) {
                    continue;
                }
                int x = bounds.x - originX;
                int y = bounds.y - originY;
                graphics.fillRect(x, y, bounds.width, bounds.height);
            }
        } finally {
            graphics.dispose();
        }
        return copy;
    }

    private static BufferedImage copyImage(BufferedImage source) {
        BufferedImage copy = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = copy.createGraphics();
        graphics.drawImage(source, 0, 0, null);
        graphics.dispose();
        return copy;
    }
}
