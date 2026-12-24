package com.shaft.mcp;

import com.shaft.capture.desktop.DesktopFrameCapturer;
import com.shaft.capture.desktop.NativeDesktopFrameSourceFactory;
import com.shaft.capture.desktop.PngFrameSource;
import org.jspecify.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Objects;
import java.util.Set;

/**
 * Thin MCP facade over {@link DesktopFrameCapturer}. Keeps {@code DesktopMcpService} under the cliff.
 */
public final class DesktopFrameCaptureHelper {
    private DesktopFrameCaptureHelper() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Captures one ROI frame through the mockable SPI when {@code frame} is provided,
     * or delegates to {@link #captureLive(Rectangle, Set)} when {@code frame} is {@code null}.
     *
     * @param frame source frame, or {@code null} to capture via the active native backend
     * @param roi crop rectangle
     * @param excludedWindowIds HUD window ids
     * @return capture result
     */
    public static DesktopFrameCapturer.CaptureResult capture(
            @Nullable BufferedImage frame, Rectangle roi, Set<Long> excludedWindowIds) {
        if (frame == null) {
            return captureLive(roi, excludedWindowIds);
        }
        DesktopFrameCapturer capturer = new DesktopFrameCapturer(new DesktopFrameCapturer.MockFrameSource(frame));
        return capturer.capture(new DesktopFrameCapturer.CaptureRequest(roi, 1.0, excludedWindowIds));
    }

    /**
     * Captures one live ROI frame through the platform-native frame source selected by
     * {@link NativeDesktopFrameSourceFactory#createLiveCapturer()}.
     *
     * @param roi crop rectangle, or {@code null} for the full frame
     * @param excludedWindowIds HUD window ids
     * @return capture result
     */
    public static DesktopFrameCapturer.CaptureResult captureLive(Rectangle roi, Set<Long> excludedWindowIds) {
        DesktopFrameCapturer.FrameSource source = NativeDesktopFrameSourceFactory.createLiveFrameSource();
        try {
            DesktopFrameCapturer capturer = new DesktopFrameCapturer(
                    source, NativeDesktopFrameSourceFactory.createLiveBoundsLookup());
            return capturer.capture(new DesktopFrameCapturer.CaptureRequest(roi, 1.0, excludedWindowIds));
        } finally {
            if (source instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception ignored) {
                    // Best-effort native capture handle cleanup.
                }
            }
        }
    }

    /**
     * Parses a stored {@code x,y,width,height} focus region.
     *
     * @param focusedRegion stored region, or {@code null}
     * @return crop rectangle, or {@code null} when the region is absent or malformed
     */
    public static @Nullable Rectangle roiFromFocusedRegion(@Nullable String focusedRegion) {
        if (Objects.isNull(focusedRegion) || focusedRegion.isBlank()) {
            return null;
        }
        String[] parts = focusedRegion.split(",", -1);
        if (parts.length != 4) {
            return null;
        }
        try {
            int x = Integer.parseInt(parts[0].trim());
            int y = Integer.parseInt(parts[1].trim());
            int width = Integer.parseInt(parts[2].trim());
            int height = Integer.parseInt(parts[3].trim());
            if (width <= 0 || height <= 0) {
                return null;
            }
            return new Rectangle(x, y, width, height);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /**
     * Routes an encoded screenshot through the frame capturer, cropping to the focused region when present.
     *
     * @param png encoded PNG, or empty
     * @param focusedRegion stored focus region
     * @return refined PNG bytes, or the original bytes when decoding fails
     */
    public static byte[] refineScreenshot(byte[] png, @Nullable String focusedRegion) {
        if (Objects.isNull(png) || png.length == 0) {
            return Objects.isNull(png) ? new byte[0] : png;
        }
        try {
            DesktopFrameCapturer capturer = new DesktopFrameCapturer(new PngFrameSource(png));
            DesktopFrameCapturer.CaptureResult result = capturer.capture(
                    new DesktopFrameCapturer.CaptureRequest(
                            roiFromFocusedRegion(focusedRegion), 1.0, Set.of()));
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            if (!ImageIO.write(result.image(), "png", encoded)) {
                return png;
            }
            return encoded.toByteArray();
        } catch (RuntimeException | IOException exception) {
            return png;
        }
    }
}
