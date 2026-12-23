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
        }
    }
}
