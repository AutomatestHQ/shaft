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

        // Exercise pure-Java OS selector branches without mocking native libraries.
        assertEquals(WindowsNativeFrameSource.class, NativeDesktopFrameSourceFactory.selectFrameSource("windows 11", false).getClass());
        assertEquals(MacOsNativeFrameSource.class, NativeDesktopFrameSourceFactory.selectFrameSource("mac os x", false).getClass());
        assertEquals(WaylandPipeWireFrameSource.class, NativeDesktopFrameSourceFactory.selectFrameSource("linux", true).getClass());
        assertEquals(XShmNativeFrameSource.class, NativeDesktopFrameSourceFactory.selectFrameSource("linux", false).getClass());
        assertEquals(WindowsWindowBoundsLookup.class, NativeDesktopFrameSourceFactory.selectBoundsLookup("windows 11", false).getClass());
        assertEquals(MacOsWindowBoundsLookup.class, NativeDesktopFrameSourceFactory.selectBoundsLookup("darwin", false).getClass());
        assertEquals(WaylandWindowBoundsLookup.class, NativeDesktopFrameSourceFactory.selectBoundsLookup("linux", true).getClass());
        assertEquals(X11WindowBoundsLookup.class, NativeDesktopFrameSourceFactory.selectBoundsLookup("linux", false).getClass());

        // Exercise real FFM memory-segment pixel decoders & geometry validators.
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment bgra = arena.allocate(24L, 4L);
            // Row 0: pixel (0,0) BGRA = (10,20,30,255), pixel (1,0) = (40,50,60,255), 4-byte padding.
            bgra.set(java.lang.foreign.ValueLayout.JAVA_BYTE, 0, (byte) 10);
            bgra.set(java.lang.foreign.ValueLayout.JAVA_BYTE, 1, (byte) 20);
            bgra.set(java.lang.foreign.ValueLayout.JAVA_BYTE, 2, (byte) 30);
            bgra.set(java.lang.foreign.ValueLayout.JAVA_BYTE, 4, (byte) 40);
            bgra.set(java.lang.foreign.ValueLayout.JAVA_BYTE, 5, (byte) 50);
            bgra.set(java.lang.foreign.ValueLayout.JAVA_BYTE, 6, (byte) 60);
            bgra.set(java.lang.foreign.ValueLayout.JAVA_BYTE, 12, (byte) 1);
            bgra.set(java.lang.foreign.ValueLayout.JAVA_BYTE, 13, (byte) 2);
            bgra.set(java.lang.foreign.ValueLayout.JAVA_BYTE, 14, (byte) 3);
            var decoded = MacOsNativeFrameSource.decodeBgra(bgra, 24L, 2, 2, 12);
            assertEquals(0xFF1E140A, decoded.getRGB(0, 0));
            assertEquals(0xFF3C3228, decoded.getRGB(1, 0));
            assertEquals(0xFF030201, decoded.getRGB(0, 1));
            MacOsNativeFrameSource.requireValidGeometry(2, 2, 12);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> MacOsNativeFrameSource.requireValidGeometry(0, 2, 8));
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> MacOsNativeFrameSource.requireNonNullSegment(java.lang.foreign.MemorySegment.NULL, "null"));
            assertEquals(bgra, MacOsNativeFrameSource.requireNonNullSegment(bgra, "ok"));
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> WindowsNativeFrameSource.requireHandle(java.lang.foreign.MemorySegment.NULL, "null"));
            assertEquals(bgra, WindowsNativeFrameSource.requireHandle(bgra, "ok"));

            java.lang.foreign.MemorySegment rectSeg = arena.allocate(16L, 4L);
            rectSeg.set(java.lang.foreign.ValueLayout.JAVA_INT, 0L, 10);
            rectSeg.set(java.lang.foreign.ValueLayout.JAVA_INT, 4L, 20);
            rectSeg.set(java.lang.foreign.ValueLayout.JAVA_INT, 8L, 110);
            rectSeg.set(java.lang.foreign.ValueLayout.JAVA_INT, 12L, 70);
            assertEquals(new Rectangle(10, 20, 100, 50), WindowsWindowBoundsLookup.rectFromSegment(rectSeg));
            rectSeg.set(java.lang.foreign.ValueLayout.JAVA_INT, 8L, 10);
            assertNull(WindowsWindowBoundsLookup.rectFromSegment(rectSeg));

            java.lang.foreign.MemorySegment shm = arena.allocate(24L, 4L);
            shm.set(java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED, 0L, 0x00112233);
            shm.set(java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED, 4L, 0x00445566);
            shm.set(java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED, 12L, 0x00778899);
            int[] tight = new int[2];
            XShmNativeFrameSource.copyPixels(shm, tight, 2, 1, 32, 8);
            assertEquals(0x00112233, tight[0]);
            assertEquals(0x00445566, tight[1]);
            int[] padded = new int[2];
            XShmNativeFrameSource.copyPixels(shm, padded, 1, 2, 24, 12);
            assertEquals(0x00112233, padded[0]);
            assertEquals(0x00778899, padded[1]);
        }

        // Exercise empty token file, null token file, and non-numeric nodeId fallback.
        Path emptyTok = dir.resolve("empty-tok");
        Files.writeString(emptyTok, "   ");
        assertNull(new WaylandPipeWireFrameSource(null, emptyTok, fallback).loadRestoreToken());
        new WaylandPipeWireFrameSource(null, null, fallback).persistRestoreToken("ignored");
        assertEquals(0, WaylandPipeWireFrameSource.capturePipeWirePng("999999999").length);
    }
}
