package com.shaft.capture.desktop;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HudWindowExclusionTest {
    @Test
    void parserReadsAbsoluteBoundsAndRejectsIncompleteOutput() {
        String stdout = """
                xwininfo: Window id: 0x2a "hud"
                  Absolute upper-left X:  12
                  Absolute upper-left Y:  8
                  Width: 6
                  Height: 4
                """;
        Rectangle bounds = X11WindowBoundsLookup.parse(stdout);
        assertEquals(new Rectangle(12, 8, 6, 4), bounds);
        assertNull(X11WindowBoundsLookup.parse(null));
        assertNull(X11WindowBoundsLookup.parse("Width: 6"));
        assertNull(X11WindowBoundsLookup.parse("Absolute upper-left X:  1\nAbsolute upper-left Y:  1\nWidth: 0\nHeight: 4"));
        assertNull(new X11WindowBoundsLookup().bounds(0L));
        assertNull(X11WindowBoundsLookup.parse("   "));
        assertNull(X11WindowBoundsLookup.parse(
                "Absolute upper-left X:  1\nAbsolute upper-left Y:  1\nWidth: 6\nHeight: 0"));
        assertNull(X11WindowBoundsLookup.parse(
                "Absolute upper-left X:  999999999999\nAbsolute upper-left Y:  1\nWidth: 6\nHeight: 4"));
        if (X11WindowBoundsLookup.x11Available()) {
            assertNull(new X11WindowBoundsLookup().bounds(0x7fffffffL));
        } else {
            assertFalse(X11WindowBoundsLookup.x11Available());
        }
    }

    @Test
    void maskerSkipsUnknownWindowsAndUtilityConstructorStaysClosed() {
        assertThrows(IllegalStateException.class, HudWindowMasker::new);
        BufferedImage frame = solid(8, 8, 0xFFFF00FF);
        Set<Long> ids = new HashSet<>();
        ids.add(null);
        ids.add(7L);
        WindowBoundsLookup lookup = id -> id == 7L ? new Rectangle(0, 0, 0, 4) : null;
        BufferedImage masked = HudWindowMasker.exclude(frame, ids, lookup, 0, 0);
        assertEquals(0xFFFF00FF, masked.getRGB(0, 0));
        assertEquals(0xFFFF00FF, HudWindowMasker.exclude(frame, ids, null, 0, 0).getRGB(0, 0));
        assertEquals(0xFFFF00FF, HudWindowMasker.exclude(frame, null, lookup, 0, 0).getRGB(0, 0));
        WindowBoundsLookup missing = id -> null;
        assertEquals(0xFFFF00FF, HudWindowMasker.exclude(frame, Set.of(7L), missing, 0, 0).getRGB(0, 0));
        WindowBoundsLookup zeroHeight = id -> new Rectangle(0, 0, 4, 0);
        assertEquals(0xFFFF00FF, HudWindowMasker.exclude(frame, Set.of(7L), zeroHeight, 0, 0).getRGB(0, 0));
        Rectangle bounds = new RobotFrameSource().captureBounds();
        assertTrue(bounds.width >= 0);
        assertTrue(bounds.height >= 0);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            assertTrue(bounds.width > 0);
            assertTrue(bounds.height > 0);
        }
    }

    @Test
    void capturerMasksHudPixelsBeforeHashAndRoiCrop() {
        BufferedImage frame = solid(20, 16, 0xFFFF00FF);
        DesktopFrameCapturer.MockFrameSource source = new DesktopFrameCapturer.MockFrameSource(frame);
        WindowBoundsLookup lookup = id -> id == 42L ? new Rectangle(4, 4, 6, 4) : null;
        DesktopFrameCapturer capturer = new DesktopFrameCapturer(source, lookup);
        DesktopFrameCapturer.CaptureResult result = capturer.capture(
                new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of(42L)));
        assertEquals(0xFF000000, result.image().getRGB(4, 4));
        assertEquals(0xFFFF00FF, result.image().getRGB(0, 0));
        assertTrue(result.excludedWindowIds().contains(42L));

        BufferedImage untouched = HudWindowMasker.exclude(frame, Set.of(), lookup, 0, 0);
        assertEquals(0xFFFF00FF, untouched.getRGB(4, 4));
        BufferedImage shifted = HudWindowMasker.exclude(frame, Set.of(42L), lookup, 2, 2);
        assertEquals(0xFF000000, shifted.getRGB(2, 2));
        assertEquals(0xFFFF00FF, shifted.getRGB(0, 0));
        assertEquals(frame.getRGB(4, 4), HudWindowMasker.exclude(frame, Set.of(99L), lookup, 0, 0).getRGB(4, 4));
        assertNotEquals(0, result.image().getWidth());
        DesktopFrameCapturer mockDefault = new DesktopFrameCapturer(source);
        DesktopFrameCapturer.CaptureResult mockResult = mockDefault.capture(
                new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of(42L)));
        assertEquals(0xFFFF00FF, mockResult.image().getRGB(4, 4));
    }

    @Test
    void liveX11HudWindowPixelsAreExcludedWhenDisplayIsPresent() throws Exception {
        if (java.awt.GraphicsEnvironment.isHeadless() || !X11WindowBoundsLookup.x11Available()) {
            return;
        }
        java.awt.Frame hud = new java.awt.Frame("shaft-hud-exclusion-proof");
        hud.setUndecorated(true);
        hud.setAlwaysOnTop(true);
        hud.setBackground(Color.MAGENTA);
        hud.setBounds(40, 40, 48, 32);
        hud.setVisible(true);
        try {
            hud.toFront();
            Long windowId = waitForWindowId("shaft-hud-exclusion-proof");
            if (windowId == null) {
                return;
            }
            Rectangle bounds = new X11WindowBoundsLookup().bounds(windowId);
            if (bounds == null) {
                return;
            }
            BufferedImage raw = waitForMagenta(bounds);
            Rectangle origin = RobotFrameSource.virtualDesktopBounds();
            int sampleX = Math.max(0, bounds.x - origin.x + bounds.width / 2);
            int sampleY = Math.max(0, bounds.y - origin.y + bounds.height / 2);
            int rawHits = countColor(raw, Color.MAGENTA.getRGB(), bounds, origin);
            DesktopFrameCapturer capturer = new DesktopFrameCapturer(new RobotFrameSource(), new X11WindowBoundsLookup());
            BufferedImage excluded = capturer.capture(
                    new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of(windowId))).image();
            int excludedHits = countColor(excluded, Color.MAGENTA.getRGB(), bounds, origin);
            assertTrue(rawHits > 0, "raw capture should include the magenta HUD");
            assertEquals(0, excludedHits, "excluded capture should drop magenta HUD pixels");
            assertEquals(0xFF000000, excluded.getRGB(sampleX, sampleY));
        } finally {
            hud.dispose();
        }
    }

    private static Long waitForWindowId(String title) throws Exception {
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < deadline) {
            Long found = findWindowId(title);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static BufferedImage waitForMagenta(Rectangle bounds) {
        long deadline = System.nanoTime() + 2_000_000_000L;
        BufferedImage last = new RobotFrameSource().capture();
        Rectangle origin = RobotFrameSource.virtualDesktopBounds();
        while (System.nanoTime() < deadline) {
            last = new RobotFrameSource().capture();
            if (countColor(last, Color.MAGENTA.getRGB(), bounds, origin) > 0) {
                return last;
            }
        }
        return last;
    }

    private static Long findWindowId(String title) throws Exception {
        Process process = new ProcessBuilder("xwininfo", "-root", "-tree").start();
        String stdout = new String(process.getInputStream().readAllBytes());
        process.waitFor();
        for (String line : stdout.split("\n")) {
            if (line.contains("\"" + title + "\"")) {
                String windowIdText = line.trim().split("\\s+")[0];
                return Long.decode(windowIdText);
            }
        }
        return null;
    }

    private static int countColor(BufferedImage image, int rgb, Rectangle bounds, Rectangle origin) {
        int hits = 0;
        int x0 = Math.max(0, bounds.x - origin.x);
        int y0 = Math.max(0, bounds.y - origin.y);
        int x1 = Math.min(image.getWidth(), x0 + bounds.width);
        int y1 = Math.min(image.getHeight(), y0 + bounds.height);
        int expected = rgb | 0xFF000000;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                if ((image.getRGB(x, y) | 0xFF000000) == expected) {
                    hits++;
                }
            }
        }
        return hits;
    }

    private static BufferedImage solid(int w, int h, int argb) {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(new Color(argb, true));
        graphics.fillRect(0, 0, w, h);
        graphics.dispose();
        return image;
    }
}
