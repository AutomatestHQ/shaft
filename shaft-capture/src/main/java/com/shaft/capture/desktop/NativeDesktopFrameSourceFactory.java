package com.shaft.capture.desktop;

import java.util.Locale;

/**
 * Selects the optimal live native OS {@link DesktopFrameCapturer.FrameSource} and matching
 * {@link WindowBoundsLookup} for the current platform and display server.
 */
public final class NativeDesktopFrameSourceFactory {
    private NativeDesktopFrameSourceFactory() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Creates a live {@link DesktopFrameCapturer} wired to the native backend for this OS
     * (never {@code MockFrameSource}).
     *
     * @return live desktop frame capturer
     */
    public static DesktopFrameCapturer createLiveCapturer() {
        return new DesktopFrameCapturer(createLiveFrameSource(), createLiveBoundsLookup());
    }

    /**
     * Selects the native {@link DesktopFrameCapturer.FrameSource} for the current host.
     *
     * @return platform-native frame source with safe fallback
     */
    public static DesktopFrameCapturer.FrameSource createLiveFrameSource() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return selectFrameSource(os, WaylandPipeWireFrameSource.isWaylandSession());
    }

    static DesktopFrameCapturer.FrameSource selectFrameSource(String osLower, boolean wayland) {
        if (osLower.contains("mac") || osLower.contains("darwin")) {
            return new MacOsNativeFrameSource();
        }
        if (osLower.startsWith("win")) {
            return new WindowsNativeFrameSource();
        }
        return wayland ? new WaylandPipeWireFrameSource() : new XShmNativeFrameSource();
    }

    /**
     * Selects the native {@link WindowBoundsLookup} for the current host.
     *
     * @return platform-native window bounds lookup
     */
    public static WindowBoundsLookup createLiveBoundsLookup() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return selectBoundsLookup(os, WaylandPipeWireFrameSource.isWaylandSession());
    }

    static WindowBoundsLookup selectBoundsLookup(String osLower, boolean wayland) {
        if (osLower.contains("mac") || osLower.contains("darwin")) {
            return new MacOsWindowBoundsLookup();
        }
        if (osLower.startsWith("win")) {
            return new WindowsWindowBoundsLookup();
        }
        return wayland ? new WaylandWindowBoundsLookup() : new X11WindowBoundsLookup();
    }
}
