package com.shaft.gui.internal.image;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Plans bounded {@code <= 8,192 px} CDP screenshot clip tiles to avoid Skia/GPU texture crashes
 * on tall pages ({@code > 16,384 px}), and preserves structured JS exception stack descriptions.
 */
public final class TiledScreenshotFallback {
    /** Maximum height per CDP screenshot tile in CSS pixels. */
    public static final int MAX_TILE_HEIGHT_PX = 8_192;
    /** Document height threshold above which tiled capture is required. */
    public static final int TILING_THRESHOLD_PX = 16_384;

    private TiledScreenshotFallback() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * One rectangular CDP {@code clip} region.
     *
     * @param x left offset
     * @param y top offset
     * @param width tile width
     * @param height tile height ({@code <= MAX_TILE_HEIGHT_PX})
     */
    public record ClipTile(int x, int y, int width, int height) {
    }

    /**
     * Computes contiguous vertical CDP screenshot tiles guaranteeing every tile is
     * {@code <= MAX_TILE_HEIGHT_PX} pixels tall.
     *
     * @param width document width in pixels
     * @param totalHeight document height in pixels
     * @return ordered clip tiles covering {@code [0, totalHeight)}
     */
    public static List<ClipTile> planTiles(int width, int totalHeight) {
        if (width <= 0 || totalHeight <= 0) {
            return List.of();
        }
        int clampedTotal = Math.max(1, totalHeight);
        if (clampedTotal <= MAX_TILE_HEIGHT_PX) {
            return List.of(new ClipTile(0, 0, width, clampedTotal));
        }
        List<ClipTile> tiles = new ArrayList<>();
        for (int y = 0; y < clampedTotal; ) {
            int h = Math.min(MAX_TILE_HEIGHT_PX, clampedTotal - y);
            tiles.add(new ClipTile(0, y, width, h));
            if (y > Integer.MAX_VALUE - h) {
                break;
            }
            y += h;
        }
        return List.copyOf(tiles);
    }

    /**
     * Extracts the richest human-readable message from CDP {@code Runtime.exceptionDetails},
     * preferring {@code exceptionDescription} over generic {@code "Uncaught"} text.
     *
     * @param summaryText {@code exceptionDetails.text}
     * @param exceptionDescription {@code exceptionDetails.exception.description}
     * @return non-empty diagnostic description
     */
    public static String formatExceptionDetails(@Nullable String summaryText, @Nullable String exceptionDescription) {
        if (exceptionDescription != null && !exceptionDescription.isBlank()) {
            return exceptionDescription.trim();
        }
        if (summaryText != null && !summaryText.isBlank()) {
            return summaryText.trim();
        }
        return "Unknown JavaScript runtime exception";
    }
}
