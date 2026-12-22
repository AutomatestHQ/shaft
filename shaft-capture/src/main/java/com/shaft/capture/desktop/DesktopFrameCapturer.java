package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Desktop frame capturer SPI with HUD window-ID exclusion, ROI crop-before-scale, and
 * XXH3 unchanged-frame short-circuit. Native OS backends plug in through {@link FrameSource}.
 */
public final class DesktopFrameCapturer {
    /**
     * Supplies a raw desktop frame. Headless CI uses {@link MockFrameSource}.
     */
    public interface FrameSource {
        /**
         * Captures the latest full virtual-desktop frame.
         *
         * @return latest full virtual-desktop frame
         */
        BufferedImage capture();

        /**
         * Returns the virtual-desktop origin of {@link #capture()} so HUD bounds can be translated.
         *
         * @return capture origin and size, or an empty rectangle when the origin is {@code 0,0}
         */
        default Rectangle captureBounds() {
            return new Rectangle();
        }
    }

    /**
     * Capture request.
     *
     * @param roi optional crop in source pixels; {@code null} captures the full frame
     * @param scale target scale after crop; {@code 1.0} keeps source size
     * @param excludedWindowIds HUD/overlay window IDs to exclude when the backend supports it
     */
        public record CaptureRequest(@Nullable Rectangle roi, double scale, Set<Long> excludedWindowIds) {
        /**
         * Copies the crop rectangle and exclusion set.
         */
        public CaptureRequest {
            roi = roi == null ? null : new Rectangle(roi);
            excludedWindowIds = excludedWindowIds == null ? Set.of() : Set.copyOf(excludedWindowIds);
            scale = scale <= 0 ? 1.0 : scale;
        }

        /**
         * Returns a copy of the crop rectangle.
         *
         * @return crop rectangle, or {@code null} for the full frame
         */
        @Override
        public @Nullable Rectangle roi() {
            Rectangle current = roi;
            if (current == null) {
                return null;
            }
            return new Rectangle(current);
        }
    }

    /**
     * Capture outcome.
     *
     * @param image resulting image, or the previous image on a hash hit
     * @param hash XXH3 hash of the cropped frame
     * @param unchanged {@code true} when the hash matched the previous frame
     * @param excludedWindowIds window IDs requested for exclusion
     * @param croppedBeforeScale {@code true} when ROI crop ran before scaling
     */
    public record CaptureResult(
            BufferedImage image,
            long hash,
            boolean unchanged,
            Set<Long> excludedWindowIds,
            boolean croppedBeforeScale) {
        /**
         * Copies the delivered image and exclusion set.
         */
        public CaptureResult {
            image = copyImage(image);
            excludedWindowIds = excludedWindowIds == null ? Set.of() : Set.copyOf(excludedWindowIds);
        }

        /**
         * Returns a copy of the delivered image.
         *
         * @return delivered image
         */
        @Override
        public BufferedImage image() {
            return copyImage(image);
        }
    }

    private static final WindowBoundsLookup NO_WINDOW_BOUNDS = windowId -> null;

    private final FrameSource source;
    private final WindowBoundsLookup windowBounds;
    private long lastHash;
    private @Nullable BufferedImage lastImage;
    private int downstreamInvocations;

    /**
     * Creates a capturer over the given frame source.
     * HUD bounds lookup stays a no-op unless the two-argument constructor supplies one.
     *
     * @param source frame source
     */
    public DesktopFrameCapturer(FrameSource source) {
        this(source, NO_WINDOW_BOUNDS);
    }

    /**
     * Creates a capturer over the given frame source and HUD bounds lookup.
     *
     * @param source frame source
     * @param windowBounds HUD window bounds lookup
     */
    public DesktopFrameCapturer(FrameSource source, WindowBoundsLookup windowBounds) {
        this.source = Objects.requireNonNull(source, "source");
        this.windowBounds = Objects.requireNonNull(windowBounds, "windowBounds");
    }

    /**
     * Captures one frame, short-circuiting when the cropped XXH3 hash is unchanged.
     *
     * @param request capture request
     * @return capture result
     */
    public CaptureResult capture(CaptureRequest request) {
        BufferedImage raw = source.capture();
        Rectangle origin = source.captureBounds();
        BufferedImage excluded = HudWindowMasker.exclude(
                raw, request.excludedWindowIds(), windowBounds, origin.x, origin.y);
        BufferedImage cropped = crop(excluded, request.roi());
        boolean croppedBeforeScale = request.roi() != null;
        BufferedImage scaled = scale(cropped, request.scale());
        long hash = Xxh3FrameHash.hash64(pixels(scaled));
        boolean unchanged = lastImage != null && hash == lastHash;
        if (!unchanged) {
            lastHash = hash;
            lastImage = scaled;
            downstreamInvocations++;
        }
        BufferedImage delivered = Objects.requireNonNull(lastImage, "lastImage");
        return new CaptureResult(delivered, hash, unchanged, new LinkedHashSet<>(request.excludedWindowIds()),
                croppedBeforeScale || request.roi() == null);
    }

    /**
     * Returns how many changed frames were forwarded downstream.
     *
     * @return number of times a changed frame was forwarded downstream
     */
    public int downstreamInvocations() {
        return downstreamInvocations;
    }

    static BufferedImage crop(BufferedImage source, @Nullable Rectangle roi) {
        if (roi == null) {
            return source;
        }
        int x = Math.max(0, roi.x);
        int y = Math.max(0, roi.y);
        int w = Math.min(roi.width, source.getWidth() - x);
        int h = Math.min(roi.height, source.getHeight() - y);
        return source.getSubimage(x, y, Math.max(1, w), Math.max(1, h));
    }

    static BufferedImage scale(BufferedImage source, double scale) {
        if (Math.abs(scale - 1.0) < 1e-9) {
            return source;
        }
        int w = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(source, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    static byte[] pixels(BufferedImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        byte[] bytes = new byte[w * h * 4];
        int i = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = image.getRGB(x, y);
                bytes[i++] = (byte) (rgb >>> 24);
                bytes[i++] = (byte) (rgb >>> 16);
                bytes[i++] = (byte) (rgb >>> 8);
                bytes[i++] = (byte) rgb;
            }
        }
        return bytes;
    }

    static BufferedImage copyImage(BufferedImage source) {
        BufferedImage input = Objects.requireNonNull(source, "source");
        BufferedImage copy = new BufferedImage(input.getWidth(), input.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = copy.createGraphics();
        graphics.drawImage(input, 0, 0, null);
        graphics.dispose();
        return Objects.requireNonNull(copy, "copy");
    }

    /** Deterministic in-memory frame source for CI. */
    public static final class MockFrameSource implements FrameSource {
        private BufferedImage frame;

        /**
         * @param frame initial frame
         */
        public MockFrameSource(BufferedImage frame) {
            this.frame = copyImage(frame);
        }

        /**
         * Replaces the next captured frame.
         *
         * @param frame next frame
         */
        public void setFrame(BufferedImage frame) {
            this.frame = copyImage(frame);
        }

        @Override
        public BufferedImage capture() {
            return copyImage(frame);
        }
    }
}
