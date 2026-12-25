package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.Rectangle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves macOS HUD window bounds via explicit {@code SHAFT_MACOS_HUD_RECT_<windowId>} override.
 * Native CoreGraphics {@code CGWindowListCopyWindowInfo} dictionary decoding remains deferred
 * until verified directly on a live macOS runner (tracked under #8588).
 */
public final class MacOsWindowBoundsLookup implements WindowBoundsLookup {
    private static final Pattern BOUNDS_PATTERN = Pattern.compile("(-?\\d+),\\s*(-?\\d+),\\s*(\\d+),\\s*(\\d+)");

    @Override
    public @Nullable Rectangle bounds(long windowId) {
        if (!MacOsNativeFrameSource.isValidCgWindowId(windowId)) {
            return null;
        }
        return resolveWithOverride(windowId, System.getenv("SHAFT_MACOS_HUD_RECT_" + windowId));
    }

    static @Nullable Rectangle resolveWithOverride(long windowId, @Nullable String envOverride) {
        return MacOsNativeFrameSource.isValidCgWindowId(windowId) ? parseBounds(envOverride) : null;
    }

    /**
     * Parses {@code x, y, width, height} bounds text into a rectangle.
     *
     * @param output raw output
     * @return parsed rectangle, or {@code null} when malformed or overflowing
     */
    public static @Nullable Rectangle parseBounds(@Nullable String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        Matcher matcher = BOUNDS_PATTERN.matcher(output);
        if (!matcher.find()) {
            return null;
        }
        try {
            int x = Integer.parseInt(matcher.group(1));
            int y = Integer.parseInt(matcher.group(2));
            int w = Integer.parseInt(matcher.group(3));
            int h = Integer.parseInt(matcher.group(4));
            return (w > 0 && h > 0) ? new Rectangle(x, y, w, h) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
