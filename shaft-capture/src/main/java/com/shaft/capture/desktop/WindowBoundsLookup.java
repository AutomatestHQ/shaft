package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.Rectangle;

/**
 * Resolves on-screen bounds for a HUD or overlay window ID.
 */
@FunctionalInterface
public interface WindowBoundsLookup {
    /**
     * Looks up the current bounds of one window.
     *
     * @param windowId platform window identifier
     * @return window bounds in virtual-desktop coordinates, or {@code null} when unknown
     */
    @Nullable Rectangle bounds(long windowId);
}
