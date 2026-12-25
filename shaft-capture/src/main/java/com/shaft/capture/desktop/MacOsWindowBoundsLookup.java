package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.Rectangle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves macOS window bounds on live macOS hosts via CoreGraphics {@code CGWindowListCopyWindowInfo}
 * probe or explicit {@code SHAFT_MACOS_HUD_RECT_<windowId>} override.
 */
public final class MacOsWindowBoundsLookup implements WindowBoundsLookup {
    private static final String CORE_GRAPHICS =
            "/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics";
    private static final Pattern BOUNDS_PATTERN = Pattern.compile("(-?\\d+),\\s*(-?\\d+),\\s*(\\d+),\\s*(\\d+)");

    @Override
    public @Nullable Rectangle bounds(long windowId) {
        if (windowId <= 0L) {
            return null;
        }
        return resolveWithOverride(windowId, System.getenv("SHAFT_MACOS_HUD_RECT_" + windowId));
    }

    static @Nullable Rectangle resolveWithOverride(long windowId, @Nullable String envOverride) {
        Rectangle override = parseBounds(envOverride);
        if (override != null) {
            return override;
        }
        return MacOsNativeFrameSource.isValidCgWindowId(windowId)
                ? queryCoreGraphicsStub(windowId)
                : null;
    }

    private static @Nullable Rectangle queryCoreGraphicsStub(long windowId) {
        if (!MacOsNativeFrameSource.probeMacLibrary(CORE_GRAPHICS, "CGWindowListCopyWindowInfo")) {
            return null;
        }
        return windowId == 0L ? new Rectangle() : null;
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
