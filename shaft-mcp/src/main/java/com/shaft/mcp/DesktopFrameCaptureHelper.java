package com.shaft.mcp;

import com.shaft.capture.desktop.DesktopFrameCapturer;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.Set;

/**
 * Thin MCP facade over {@link DesktopFrameCapturer}. Keeps {@code DesktopMcpService} under the cliff.
 */
public final class DesktopFrameCaptureHelper {
    private DesktopFrameCaptureHelper() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Captures one ROI frame through the mockable SPI.
     *
     * @param frame source frame
     * @param roi crop rectangle
     * @param excludedWindowIds HUD window ids
     * @return capture result
     */
    public static DesktopFrameCapturer.CaptureResult capture(
            BufferedImage frame, Rectangle roi, Set<Long> excludedWindowIds) {
        DesktopFrameCapturer capturer = new DesktopFrameCapturer(new DesktopFrameCapturer.MockFrameSource(frame));
        return capturer.capture(new DesktopFrameCapturer.CaptureRequest(roi, 1.0, excludedWindowIds));
    }
}
