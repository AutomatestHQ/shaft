package com.shaft.capture.desktop;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopFrameCapturerTest {
    @Test
    void unchangedFramesShortCircuitAndRoiCropsBeforeScale() {
        BufferedImage frame = solid(32, 32, 0xFF112233);
        DesktopFrameCapturer.MockFrameSource source = new DesktopFrameCapturer.MockFrameSource(frame);
        DesktopFrameCapturer capturer = new DesktopFrameCapturer(source);
        DesktopFrameCapturer.CaptureRequest request = new DesktopFrameCapturer.CaptureRequest(
                new Rectangle(4, 4, 8, 8), 0.5, Set.of(42L));
        DesktopFrameCapturer.CaptureResult first = capturer.capture(request);
        DesktopFrameCapturer.CaptureResult second = capturer.capture(request);
        assertFalse(first.unchanged());
        assertTrue(second.unchanged());
        assertEquals(1, capturer.downstreamInvocations());
        assertTrue(first.excludedWindowIds().contains(42L));
        assertEquals(4, first.image().getWidth());
        source.setFrame(solid(32, 32, 0xFF445566));
        assertFalse(capturer.capture(request).unchanged());
        assertEquals(2, capturer.downstreamInvocations());
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> new RobotFrameSource().capture());
        } else {
            assertTrue(RobotFrameSource.virtualDesktopBounds().getWidth() > 0);
            assertTrue(new RobotFrameSource().capture().getWidth() > 0);
        }
        assertEquals(Xxh3FrameHash.hash64(new byte[] {1, 2, 3}), Xxh3FrameHash.hash64(new byte[] {1, 2, 3}));
        assertEquals(Xxh3FrameHash.hash64(null), Xxh3FrameHash.hash64(new byte[0]));
        assertTrue(Xxh3FrameHash.hash64(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9}) != 0L);

        DesktopFrameCapturer full = new DesktopFrameCapturer(new DesktopFrameCapturer.MockFrameSource(frame));
        DesktopFrameCapturer.CaptureResult uncropped = full.capture(
                new DesktopFrameCapturer.CaptureRequest(null, 1.0, null));
        assertEquals(32, uncropped.image().getWidth());
        assertTrue(uncropped.croppedBeforeScale());
        DesktopFrameCapturer.CaptureResult scaled = full.capture(
                new DesktopFrameCapturer.CaptureRequest(new Rectangle(-2, -2, 8, 8), 0.5, Set.of()));
        assertEquals(4, scaled.image().getWidth());
    }

    private static BufferedImage solid(int w, int h, int argb) {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                image.setRGB(x, y, argb);
            }
        }
        return image;
    }
}
