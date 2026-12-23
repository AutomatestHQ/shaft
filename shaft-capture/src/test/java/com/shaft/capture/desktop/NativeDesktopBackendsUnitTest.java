package com.shaft.capture.desktop;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class NativeDesktopBackendsUnitTest {
    @Test
    void parsersAndRestoreTokenPersistCleanly() throws Exception {
        assertEquals(new Rectangle(10, 20, 300, 400),
                MacOsWindowBoundsLookup.parseBounds("10, 20, 300, 400"));
        assertNull(MacOsWindowBoundsLookup.parseBounds("invalid"));

        assertEquals(new Rectangle(100, 50, 640, 480),
                WaylandWindowBoundsLookup.parseRectCsv("100,50,640,480"));
        assertEquals(new Rectangle(12, 34, 800, 600),
                WaylandWindowBoundsLookup.parseSwayTree(
                        "{\"id\":7,\"rect\":{\"x\":12,\"y\":34,\"width\":800,\"height\":600}}", 7L));
        // Must not mis-bind a sibling/child rect to a node without its own rect.
        assertNull(WaylandWindowBoundsLookup.parseSwayTree(
                "{\"id\":7,\"nodes\":[{\"id\":8,\"rect\":{\"x\":1,\"y\":2,\"width\":3,\"height\":4}}]}", 7L));
        assertNull(WaylandWindowBoundsLookup.parseSwayTree("{\"id\":7,\"rect\":{}}", 99L));

        Path tokenFile = Files.createTempDirectory("shaft-pw-token").resolve("token");
        WaylandPipeWireFrameSource pw = new WaylandPipeWireFrameSource(
                null, tokenFile, new DesktopFrameCapturer.MockFrameSource(
                        new java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB)));
        pw.persistRestoreToken("tok-abc-123");
        assertEquals("tok-abc-123", pw.loadRestoreToken());
        try {
            assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                    Files.getPosixFilePermissions(tokenFile));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem.
        }
        assertNotNull(NativeDesktopFrameSourceFactory.createLiveFrameSource());
        assertNotNull(NativeDesktopFrameSourceFactory.createLiveBoundsLookup());
        assertNotNull(NativeDesktopFrameSourceFactory.createLiveCapturer());
        assertEquals(0, WaylandPipeWireFrameSource.capturePipeWirePng("invalid").length);
        assertEquals(false, WindowsNativeFrameSource.excludeWindowFromCapture(0L));
        try (XShmNativeFrameSource xshm = new XShmNativeFrameSource(
                new DesktopFrameCapturer.MockFrameSource(
                        new java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_RGB)))) {
            assertNotNull(Boolean.valueOf(xshm.isNativeAvailable()));
            assertNotNull(xshm.backendName());
            assertNotNull(xshm.capture());
            assertNotNull(xshm.captureBounds());
            assertEquals(true, xshm.lastCaptureNanos() >= 0L);
        }
    }

    @Test
    void coversWaylandParsersTokenGuardsAndFrameSourceFallbackContracts() throws Exception {
        assertNull(WaylandWindowBoundsLookup.parseRectCsv(null));
        assertNull(WaylandWindowBoundsLookup.parseRectCsv(" "));
        assertNull(WaylandWindowBoundsLookup.parseRectCsv("1,2,3"));
        assertNull(WaylandWindowBoundsLookup.parseRectCsv("1,2,0,4"));
        assertNull(WaylandWindowBoundsLookup.parseRectCsv("1,2,bad,4"));
        assertNull(WaylandWindowBoundsLookup.parseSwayTree("", 1L));
        assertNull(WaylandWindowBoundsLookup.parseSwayTree("{bad-json", 1L));
        assertEquals(new Rectangle(5, 6, 70, 80), WaylandWindowBoundsLookup.parseSwayTree(
                "{\"id\":1,\"floating_nodes\":[{\"id\":9,\"rect\":{\"x\":5,\"y\":6,\"width\":70,\"height\":80}}]}", 9L));
        assertNull(WaylandWindowBoundsLookup.parseSwayTree(
                "{\"id\":9,\"rect\":{\"x\":0,\"y\":0,\"width\":0,\"height\":10}}", 9L));

        assertNull(new WaylandWindowBoundsLookup().bounds(0L));
        assertNull(new WindowsWindowBoundsLookup().bounds(0L));
        assertNull(new MacOsWindowBoundsLookup().bounds(0L));
        assertNull(MacOsWindowBoundsLookup.parseBounds(null));
        assertNull(MacOsWindowBoundsLookup.parseBounds("1,2,3"));
        assertNull(MacOsWindowBoundsLookup.parseBounds("1,2,0,4"));

        var fallback = new DesktopFrameCapturer.MockFrameSource(
                new java.awt.image.BufferedImage(16, 12, java.awt.image.BufferedImage.TYPE_INT_RGB));
        Path dir = Files.createTempDirectory("shaft-pw-edge");
        Path missingToken = dir.resolve("missing");
        WaylandPipeWireFrameSource pw = new WaylandPipeWireFrameSource(null, missingToken, fallback);
        pw.persistRestoreToken("   ");
        assertNull(pw.loadRestoreToken());
        assertEquals(16, pw.capture().getWidth());
        assertEquals("fallback", pw.backendName());
        assertEquals(true, pw.lastCaptureNanos() >= 0L);
        assertEquals(fallback.captureBounds(), pw.captureBounds());
        assertEquals(0, WaylandPipeWireFrameSource.capturePipeWirePng(null).length);

        Path symlink = dir.resolve("link-token");
        Path real = dir.resolve("real-token");
        Files.writeString(real, "orig");
        try {
            Files.createSymbolicLink(symlink, real);
            WaylandPipeWireFrameSource linkSource = new WaylandPipeWireFrameSource(null, symlink, fallback);
            org.junit.jupiter.api.Assertions.assertThrows(
                    java.io.IOException.class, () -> linkSource.persistRestoreToken("new-tok"));
        } catch (UnsupportedOperationException ignored) {
            // Non-symlink filesystem.
        }

        MacOsNativeFrameSource mac = new MacOsNativeFrameSource(fallback);
        assertEquals(16, mac.capture().getWidth());
        assertNotNull(mac.backendName());
        assertEquals(true, mac.lastCaptureNanos() >= 0L);
        assertNotNull(mac.captureBounds());
        assertNotNull(Boolean.valueOf(MacOsNativeFrameSource.isMacOs()));

        WindowsNativeFrameSource win = new WindowsNativeFrameSource(fallback);
        assertEquals(16, win.capture().getWidth());
        assertNotNull(win.backendName());
        assertEquals(true, win.lastCaptureNanos() >= 0L);
        assertNotNull(win.captureBounds());
        assertNotNull(Boolean.valueOf(WindowsNativeFrameSource.isWindows()));
    }
}
