package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.Rectangle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves macOS window bounds on live macOS hosts via CoreGraphics/AppleScript window query.
 */
public final class MacOsWindowBoundsLookup implements WindowBoundsLookup {
    private static final Pattern BOUNDS_PATTERN = Pattern.compile("(-?\\d+),\\s*(-?\\d+),\\s*(\\d+),\\s*(\\d+)");

    @Override
    public @Nullable Rectangle bounds(long windowId) {
        // CGWindowID cannot be matched against AppleScript System Events `unix id` (PID).
        // Dedicated CoreGraphics CGWindowListCopyWindowInfo lookup is tracked under #8588.
        return null;
    }

    /**
     * Parses {@code x, y, width, height} bounds text into a rectangle.
     *
     * @param output raw output
     * @return parsed rectangle, or {@code null} when malformed
     */
    public static @Nullable Rectangle parseBounds(String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        Matcher matcher = BOUNDS_PATTERN.matcher(output);
        if (!matcher.find()) {
            return null;
        }
        int x = Integer.parseInt(matcher.group(1));
        int y = Integer.parseInt(matcher.group(2));
        int w = Integer.parseInt(matcher.group(3));
        int h = Integer.parseInt(matcher.group(4));
        return (w > 0 && h > 0) ? new Rectangle(x, y, w, h) : null;
    }
}
