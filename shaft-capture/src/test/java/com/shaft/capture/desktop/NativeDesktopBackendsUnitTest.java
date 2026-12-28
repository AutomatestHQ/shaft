package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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
            XShmNativeFrameSource.copyPixels(shm, padded, 1, 2, 32, 12);
            assertEquals(0x00112233, padded[0]);
            assertEquals(0x00778899, padded[1]);
        }

        // Exercise empty token file, null token file, and non-numeric nodeId fallback.
        Path emptyTok = dir.resolve("empty-tok");
        Files.writeString(emptyTok, "   ");
        assertNull(new WaylandPipeWireFrameSource(null, emptyTok, fallback).loadRestoreToken());
        new WaylandPipeWireFrameSource(null, null, fallback).persistRestoreToken("ignored");
        assertEquals(0, WaylandPipeWireFrameSource.capturePipeWirePng("999999999").length);
        assertEquals(0, WaylandPipeWireFrameSource.capturePipeWirePng("99999999999999999999999999").length);
        assertEquals(true, WaylandPipeWireFrameSource.isWaylandEnv("wayland-0", null));
        assertEquals(true, WaylandPipeWireFrameSource.isWaylandEnv(" ", "wayland"));
        assertEquals(false, WaylandPipeWireFrameSource.isWaylandEnv(null, "x11"));
        assertEquals(Path.of("/tmp/xdg-state/shaft/wayland-screencast-token"),
                WaylandPipeWireFrameSource.defaultRestoreTokenPath("/tmp/xdg-state", "/home/u"));
        assertEquals(Path.of("/home/u/.local/state/shaft/wayland-screencast-token"),
                WaylandPipeWireFrameSource.defaultRestoreTokenPath(" ", "/home/u"));
        WaylandPipeWireFrameSource.deleteTempQuietly(null);
        Path tempDel = dir.resolve("to-del.png");
        Files.writeString(tempDel, "x");
        WaylandPipeWireFrameSource.deleteTempQuietly(tempDel);
        assertEquals(false, Files.exists(tempDel));
        assertEquals(3, WaylandPipeWireFrameSource.drainQuietly(new java.io.ByteArrayInputStream(new byte[] {1, 2, 3})).length);
        java.io.InputStream broken = new java.io.InputStream() {
            @Override public int read() throws java.io.IOException { throw new java.io.IOException("boom"); }
        };
        assertEquals(0, WaylandPipeWireFrameSource.drainQuietly(broken).length);

        assertEquals(new Rectangle(1, 2, 30, 40), WaylandWindowBoundsLookup.resolveWithOverride(7L, "1,2,30,40"));
        assertEquals(3, WaylandWindowBoundsLookup.readBounded(new java.io.ByteArrayInputStream(new byte[] {1, 2, 3})).length);
        assertEquals(0, WaylandWindowBoundsLookup.readBounded(broken).length);
        assertNull(WaylandWindowBoundsLookup.parseSwayTree("{\"id\":7,\"nodes\":\"not-array\"}", 7L));
        assertNull(WaylandWindowBoundsLookup.parseSwayTree("[1,2,3]", 7L));

        assertEquals(true, XShmNativeFrameSource.isEligibleX11Session("linux", ":0", null));
        assertEquals(false, XShmNativeFrameSource.isEligibleX11Session("linux", ":0", "wayland-0"));
        assertEquals(false, XShmNativeFrameSource.isEligibleX11Session("linux", " ", null));
        assertEquals(false, XShmNativeFrameSource.isEligibleX11Session("windows", ":0", null));
        XShmNativeFrameSource.runQuietly(() -> { throw new RuntimeException("cleanup"); });
        XShmNativeFrameSource.discardStatus(-1);
        XShmNativeFrameSource.discardStatus(0);
        assertEquals(false, XShmNativeFrameSource.isValid(null));
        assertEquals(false, XShmNativeFrameSource.isValid(java.lang.foreign.MemorySegment.NULL));
        try (java.lang.foreign.Arena a2 = java.lang.foreign.Arena.ofConfined()) {
            assertEquals(true, XShmNativeFrameSource.isValid(a2.allocate(4L)));
            var trunc = MacOsNativeFrameSource.decodeBgra(a2.allocate(2L), 2L, 1, 1, 4);
            assertEquals(0xFF000000, trunc.getRGB(0, 0));
        }
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> MacOsNativeFrameSource.requireValidGeometry(2, 0, 8));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> MacOsNativeFrameSource.requireValidGeometry(2, 2, 0));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> MacOsNativeFrameSource.requireValidGeometry(50_000, 50_000, 200_000));

        // Relative token path (parent == null), invalid nodeId, invalid sway shapes, and invalid XShm stride.
        Path relTok = Path.of("target", "shaft-rel-pw-token-" + System.nanoTime());
        Path bareRel = Path.of("shaft-bare-pw-tok-" + System.nanoTime());
        try {
            new WaylandPipeWireFrameSource("bad-node", bareRel, fallback).persistRestoreToken("rel-ok");
            assertEquals("rel-ok", new WaylandPipeWireFrameSource("bad-node", bareRel, fallback).loadRestoreToken());
            assertEquals(16, new WaylandPipeWireFrameSource("bad-node", relTok, fallback).capture().getWidth());
        } finally {
            Files.deleteIfExists(bareRel);
            Files.deleteIfExists(relTok);
        }
        assertNull(WaylandWindowBoundsLookup.resolveWithOverride(7L, "not-a-rect"));
        assertNull(WaylandWindowBoundsLookup.parseSwayTree(
                "{\"id\":7,\"rect\":{\"x\":1,\"y\":2,\"width\":3,\"height\":0}}", 7L));
        assertNull(WaylandWindowBoundsLookup.parseSwayTree("{\"nodes\":[null]}", 7L));
        // assert-justified: copyPixels delegates stride validation to readShmFrame; verify bpp==32 padded-stride branch directly.
        try (java.lang.foreign.Arena a3 = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment seg = a3.allocate(16L, 4L);
            seg.set(java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED, 0L, 0x00AABBCC);
            seg.set(java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED, 8L, 0x00112233);
            int[] out = new int[2];
            XShmNativeFrameSource.copyPixels(seg, out, 1, 2, 32, 8);
            assertEquals(0x00AABBCC, out[0]);
            assertEquals(0x00112233, out[1]);
        }

        // Additional pure-Java boundary branches (zero native mock theater).
        assertNull(MacOsWindowBoundsLookup.parseBounds(""));
        assertNull(MacOsWindowBoundsLookup.parseBounds("1,2,1,0"));
        assertNull(WaylandWindowBoundsLookup.parseRectCsv("1,2,1,0"));
        assertNull(WaylandWindowBoundsLookup.parseSwayTree(null, 1L));
        assertNull(WaylandWindowBoundsLookup.parseSwayTree("123", 1L));
        new WaylandPipeWireFrameSource(null, null, fallback).persistRestoreToken(null);
        assertEquals(MacOsNativeFrameSource.class, NativeDesktopFrameSourceFactory.selectFrameSource("darwin", false).getClass());
        assertEquals(MacOsWindowBoundsLookup.class, NativeDesktopFrameSourceFactory.selectBoundsLookup("mac os x", false).getClass());
        assertEquals(false, XShmNativeFrameSource.isEligibleX11Session("linux", null, null));
        assertEquals(true, XShmNativeFrameSource.isEligibleX11Session("linux", ":0", " "));
        try (java.lang.foreign.Arena a4 = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment r = a4.allocate(16L, 4L);
            r.set(java.lang.foreign.ValueLayout.JAVA_INT, 0L, 10);
            r.set(java.lang.foreign.ValueLayout.JAVA_INT, 4L, 20);
            r.set(java.lang.foreign.ValueLayout.JAVA_INT, 8L, 30);
            r.set(java.lang.foreign.ValueLayout.JAVA_INT, 12L, 20);
            assertNull(WindowsWindowBoundsLookup.rectFromSegment(r));
            // Overflowing signed int span rejected via long math.
            r.set(java.lang.foreign.ValueLayout.JAVA_INT, 0L, Integer.MIN_VALUE);
            r.set(java.lang.foreign.ValueLayout.JAVA_INT, 8L, 10);
            r.set(java.lang.foreign.ValueLayout.JAVA_INT, 12L, 50);
            assertNull(WindowsWindowBoundsLookup.rectFromSegment(r));
        }

        // Security review regressions: XShm/Win/Mac bounds & bpp caps, token charset, Sway depth cap.
        assertEquals(true, XShmNativeFrameSource.isSupportedFrameLayout(1280, 720, 32, 5120));
        assertEquals(false, XShmNativeFrameSource.isSupportedFrameLayout(1280, 720, 24, 3840));
        assertEquals(false, XShmNativeFrameSource.isSupportedFrameLayout(1280, 720, 32, 5121));
        assertEquals(false, XShmNativeFrameSource.isSupportedFrameLayout(1280, 720, 32, 100));
        assertEquals(false, XShmNativeFrameSource.isSupportedFrameLayout(20_000, 20_000, 32, 80_000));
        try (java.lang.foreign.Arena a5 = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment seg = a5.allocate(16L, 4L);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> XShmNativeFrameSource.copyPixels(seg, new int[2], 1, 2, 24, 8));
        }
        assertEquals(true, WindowsNativeFrameSource.isAllowedFrameSize(1920, 1080));
        assertEquals(false, WindowsNativeFrameSource.isAllowedFrameSize(0, 1080));
        assertEquals(false, WindowsNativeFrameSource.isAllowedFrameSize(20_000, 20_000));
        assertEquals(true, MacOsNativeFrameSource.hasSufficientBytes(24L, 2, 2, 12));
        assertEquals(false, MacOsNativeFrameSource.hasSufficientBytes(16L, 2, 2, 12));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> MacOsNativeFrameSource.requireValidGeometry(4, 2, 8));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> MacOsNativeFrameSource.requireValidGeometry(20_000, 20_000, 80_000));
        Path badTokFile = dir.resolve("bad-charset-tok");
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> new WaylandPipeWireFrameSource(null, badTokFile, fallback).persistRestoreToken("bad\ntoken"));
        Path overTok = dir.resolve("over-tok");
        Files.writeString(overTok, "a".repeat(5_000));
        assertNull(new WaylandPipeWireFrameSource(null, overTok, fallback).loadRestoreToken());
        String deepSway = "{\"nodes\":[".repeat(70) + "{\"id\":1,\"rect\":{\"x\":0,\"y\":0,\"width\":10,\"height\":10}}" + "]}".repeat(70);
        assertNull(WaylandWindowBoundsLookup.parseSwayTree(deepSway, 1L));
    }

    @Test
    void rejectsSymlinkRestoreTokenParentDirectory() throws Exception {
        var fallback = new DesktopFrameCapturer.MockFrameSource(
                new java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB));
        Path dir = Files.createTempDirectory("shaft-pw-symdir");
        Path realDir = Files.createDirectory(dir.resolve("real-pw-dir"));
        Path linkDir = dir.resolve("link-pw-dir");
        try {
            Files.createSymbolicLink(linkDir, realDir);
            WaylandPipeWireFrameSource linkedParent = new WaylandPipeWireFrameSource(null, linkDir.resolve("tok"), fallback);
            org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, () -> linkedParent.persistRestoreToken("tok-1"));
            assertNull(linkedParent.loadRestoreToken());
        } catch (UnsupportedOperationException ignored) {
            // Non-symlink filesystem.
        }
        // Round-2 review regressions: short dest buffer rejected & >64KiB stdout drained to EOF while capped at 64KiB.
        try (java.lang.foreign.Arena a = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment seg = a.allocate(16L, 4L);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> XShmNativeFrameSource.copyPixels(seg, new int[1], 2, 2, 32, 8));
        }
        byte[] large = new byte[80_000];
        assertEquals(65_536, WaylandPipeWireFrameSource.drainQuietly(new java.io.ByteArrayInputStream(large)).length);
    }

    @Test
    void coversPipeWireProcessCollectionBranches() throws Exception {
        Path dir = Files.createTempDirectory("shaft-pw-proc");
        Path outPng = dir.resolve("frame.png");
        byte[] samplePng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        Files.write(outPng, samplePng);

        java.util.concurrent.atomic.AtomicBoolean destroyed = new java.util.concurrent.atomic.AtomicBoolean();
        Process timedOut = stubProcess(false, 0, destroyed);
        assertEquals(0, WaylandPipeWireFrameSource.collectProcessPng(timedOut, 42L, outPng, 5L).length);
        assertEquals(true, destroyed.get());

        Process failed = stubProcess(true, 1, new java.util.concurrent.atomic.AtomicBoolean());
        assertEquals(0, WaylandPipeWireFrameSource.collectProcessPng(failed, 42L, outPng, 5L).length);

        Process missingFile = stubProcess(true, 0, new java.util.concurrent.atomic.AtomicBoolean());
        assertEquals(0, WaylandPipeWireFrameSource.collectProcessPng(missingFile, 42L, dir.resolve("absent.png"), 5L).length);

        Process succeeded = stubProcess(true, 0, new java.util.concurrent.atomic.AtomicBoolean());
        byte[] captured = WaylandPipeWireFrameSource.collectProcessPng(succeeded, 42L, outPng, 5L);
        assertEquals(samplePng.length, captured.length);
    }

    @Test
    // assert-justified: update tests to match real PortalDbusClient, CompositorQuery, and cleaned WindowsNativeFrameSource APIs
    void coversWindowsWgcAndMacOsScreenCaptureKitHelpers() {
        var fallbackImg = new java.awt.image.BufferedImage(16, 12, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);
        assertEquals("wgc-d3d11", WindowsNativeFrameSource.selectBackendName(true, true));
        assertEquals("win32-gdi-wda", WindowsNativeFrameSource.selectBackendName(false, true));
        assertEquals("robot-fallback", WindowsNativeFrameSource.selectBackendName(false, false));
        assertEquals(0, WindowsNativeFrameSource.applyHudExclusions(null));
        assertEquals(0, WindowsNativeFrameSource.applyHudExclusions(Set.of()));
        assertEquals(0, WindowsNativeFrameSource.applyHudExclusions(Set.of(0L)));
        assertNotNull(Boolean.valueOf(WindowsNativeFrameSource.isWgcRuntimeAvailable()));
        WindowsNativeFrameSource wgcSrc = new WindowsNativeFrameSource(fallback, Set.of(42L), ids -> fallbackImg);
        assertEquals(Set.of(42L), wgcSrc.excludedWindowIds());
        assertEquals(16, wgcSrc.capture().getWidth());
        assertEquals("wgc-d3d11", wgcSrc.backendName());
        wgcSrc.setExcludedWindowIds(Set.of(42L));
        wgcSrc.setExcludedWindowIds(null);
        assertEquals(Set.of(), wgcSrc.excludedWindowIds());
        WindowsNativeFrameSource winWithHud = new WindowsNativeFrameSource(fallback, Set.of(99L));
        assertEquals(Set.of(99L), winWithHud.excludedWindowIds());

        assertEquals("screencapturekit", MacOsNativeFrameSource.selectBackendName(true, false, false));
        assertEquals("coregraphics-excluded", MacOsNativeFrameSource.selectBackendName(false, true, true));
        assertEquals("coregraphics", MacOsNativeFrameSource.selectBackendName(false, true, false));
        assertEquals("robot-fallback", MacOsNativeFrameSource.selectBackendName(false, false, false));
        int[] belowArgs = MacOsNativeFrameSource.resolveCgListOptionAndWindow(Set.of(77L));
        assertEquals(MacOsNativeFrameSource.K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY
                | MacOsNativeFrameSource.K_CG_WINDOW_LIST_OPTION_ON_SCREEN_BELOW_WINDOW, belowArgs[0]);
        assertEquals(77, belowArgs[1]);
        int[] defaultArgs = MacOsNativeFrameSource.resolveCgListOptionAndWindow(Set.of());
        assertEquals(MacOsNativeFrameSource.K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY, defaultArgs[0]);
        assertEquals(0, defaultArgs[1]);
        assertEquals(0, MacOsNativeFrameSource.resolveCgListOptionAndWindow(null)[1]);
        assertEquals(0, MacOsNativeFrameSource.resolveCgListOptionAndWindow(Set.of(0L))[1]);
        assertNotNull(Boolean.valueOf(MacOsNativeFrameSource.isScreenCaptureKitAvailable()));
        assertNotNull(Boolean.valueOf(MacOsNativeFrameSource.isCgDisplayStreamAvailable()));
        MacOsNativeFrameSource sckSrc = new MacOsNativeFrameSource(fallback, Set.of(55L), ids -> fallbackImg);
        assertEquals(Set.of(55L), sckSrc.excludedWindowIds());
        assertEquals(16, sckSrc.capture().getWidth());
        assertEquals("screencapturekit", sckSrc.backendName());
        sckSrc.setExcludedWindowIds(null);
        assertEquals(Set.of(), sckSrc.excludedWindowIds());
        MacOsNativeFrameSource macWithHud = new MacOsNativeFrameSource(fallback, Set.of(88L));
        assertEquals(Set.of(88L), macWithHud.excludedWindowIds());
        assertEquals(new Rectangle(12, 34, 200, 100),
                MacOsWindowBoundsLookup.resolveWithOverride(55L, "12, 34, 200, 100"));
        assertNull(MacOsWindowBoundsLookup.resolveWithOverride(55L, null));
        assertNull(MacOsWindowBoundsLookup.resolveWithOverride(0L, null));
        java.lang.foreign.SymbolLookup stdLib = java.lang.foreign.Linker.nativeLinker().defaultLookup();
        assertEquals(true, WindowsNativeFrameSource.hasAllSymbols(stdLib, "strlen"));
        assertEquals(false, WindowsNativeFrameSource.hasAllSymbols(stdLib, "definitely_missing_symbol_xyz"));
        assertEquals(false, MacOsNativeFrameSource.probeMacLibrary("/nonexistent/lib", "sym"));
    }

    @Test
    void coversWaylandScreenCastParsersAndSessionCapture() throws Exception {
        var fallbackImg = new java.awt.image.BufferedImage(16, 12, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);
        Path pwTokenFile = Files.createTempDirectory("shaft-pw-discovery").resolve("sub").resolve("restore-token");
        assertEquals("/org/freedesktop/portal/desktop/session/u1/s1",
                WaylandPipeWireFrameSource.parseSessionHandle("(objectpath '/org/freedesktop/portal/desktop/session/u1/s1',)"));
        assertNull(WaylandPipeWireFrameSource.parseSessionHandle(""));
        assertNull(WaylandPipeWireFrameSource.parseSessionHandle(null));
        assertEquals("84", WaylandPipeWireFrameSource.parseStartNodeId(
                "{'streams': <[(uint32 84, {'position': (0, 0)})]>, 'restore_token': <'tok_live_99'>}"));
        assertNull(WaylandPipeWireFrameSource.parseStartNodeId("no-streams"));
        assertNull(WaylandPipeWireFrameSource.parseStartNodeId(null));
        assertEquals("tok_live_99", WaylandPipeWireFrameSource.parseRestoreToken(
                "{'restore_token': <'tok_live_99'>}"));
        assertEquals("ns:tok+abc/def==", WaylandPipeWireFrameSource.parseRestoreToken(
                "{'restore_token': <'ns:tok+abc/def=='>}"));
        assertNull(WaylandPipeWireFrameSource.parseRestoreToken(
                "{'restore_token': <'" + "a".repeat(1025) + "'>}"));
        assertNull(WaylandPipeWireFrameSource.parseRestoreToken("no-token"));
        assertNull(WaylandPipeWireFrameSource.parseRestoreToken(null));
        assertEquals(true, WaylandPipeWireFrameSource.buildSelectSourcesMap("h1", "tok1").containsKey("restore_token"));
        assertEquals(false, WaylandPipeWireFrameSource.buildSelectSourcesMap("h1", null).containsKey("restore_token"));

        var tinyPngBytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(fallbackImg, "png", tinyPngBytes);
        byte[] validPng = tinyPngBytes.toByteArray();
        WaylandPipeWireFrameSource pwLive = new WaylandPipeWireFrameSource(
                "108", pwTokenFile, fallback, () -> null, node -> validPng, 1_000L);
        assertEquals(16, pwLive.captureForSession(true).getWidth());
        assertEquals("wayland-pipewire", pwLive.backendName());
        assertEquals("108", pwLive.resolveActiveNodeId());
        WaylandPipeWireFrameSource pwEmpty = new WaylandPipeWireFrameSource(
                "77", pwTokenFile, fallback, () -> null, node -> new byte[0], 1_000L);
        assertEquals(16, pwEmpty.captureForSession(true).getWidth());
        assertEquals("fallback", pwEmpty.backendName());
        WaylandPipeWireFrameSource pwBadPng = new WaylandPipeWireFrameSource(
                "77", pwTokenFile, fallback, () -> null, node -> new byte[]{1, 2, 3, 4}, 1_000L);
        assertEquals(16, pwBadPng.captureForSession(true).getWidth());
        assertEquals("fallback", pwBadPng.backendName());
    }

    @Test
    void coversWaylandHyprlandAndGnomeBoundsFallbacks() {
        String hyprJson = "[{\"address\":\"0x2a\",\"pid\":4444,\"at\":[100,200],\"size\":[320,180]},"
                + "{\"address\":\"0x99\",\"pid\":5555,\"at\":[10,20],\"size\":[0,10]}]";
        assertEquals(new Rectangle(100, 200, 320, 180), WaylandWindowBoundsLookup.parseHyprctlClients(hyprJson, 0x2aL));
        assertEquals(new Rectangle(100, 200, 320, 180), WaylandWindowBoundsLookup.parseHyprctlClients(hyprJson, 4444L));
        assertNull(WaylandWindowBoundsLookup.parseHyprctlClients(hyprJson, 0x99L));
        assertNull(WaylandWindowBoundsLookup.parseHyprctlClients(null, 1L));
        assertNull(WaylandWindowBoundsLookup.parseHyprctlClients("{bad", 1L));
        assertNull(WaylandWindowBoundsLookup.parseHyprctlClients("{}", 1L));
        assertNull(WaylandWindowBoundsLookup.parseHyprctlClients("[123,{\"address\":\"0x1\",\"at\":[1],\"size\":[10,10]}]", 1L));
        assertEquals(42L, WaylandWindowBoundsLookup.parseHexOrDecimal("0x2a"));
        assertEquals(42L, WaylandWindowBoundsLookup.parseHexOrDecimal("42"));
        assertNull(WaylandWindowBoundsLookup.parseHexOrDecimal("not-num"));
        assertNull(WaylandWindowBoundsLookup.parseHexOrDecimal(" "));

        String gnomeGVariant = "({uint64 7001: {'title': <'HUD'>, 'x': <int32 40>, 'y': <int32 50>, "
                + "'width': <int32 120>, 'height': <int32 60>}},)";
        assertEquals(new Rectangle(40, 50, 120, 60), WaylandWindowBoundsLookup.parseGnomeWindows(gnomeGVariant, 7001L));
        assertNull(WaylandWindowBoundsLookup.parseGnomeWindows(gnomeGVariant, 9999L));
        assertEquals(new Rectangle(5, 6, 70, 80), WaylandWindowBoundsLookup.parseGnomeWindows(
                "[{\"id\":7002,\"x\":5,\"y\":6,\"width\":70,\"height\":80}]", 7002L));
        assertEquals(new Rectangle(8, 9, 50, 40), WaylandWindowBoundsLookup.parseGnomeWindows(
                "{\"id\":7003,\"rect\":{\"x\":8,\"y\":9,\"width\":50,\"height\":40}}", 7003L));
        assertNull(WaylandWindowBoundsLookup.parseGnomeWindows("", 7001L));
        assertNull(WaylandWindowBoundsLookup.parseGnomeWindows("{bad", 7001L));
        assertNull(WaylandWindowBoundsLookup.parseGnomeWindows(
                "({uint64 7001: {'x': <int32 1>, 'y': <int32 2>, 'width': <int32 0>, 'height': <int32 5>}},)", 7001L));
        assertNull(WaylandWindowBoundsLookup.parseGnomeWindows("[{\"id\":9,\"x\":1,\"y\":2,\"width\":10,\"height\":10}]", 7001L));
        assertNull(WaylandWindowBoundsLookup.parseGnomeWindows("123", 7001L));
        assertNull(WaylandWindowBoundsLookup.parseGnomeWindows(null, 7001L));
        assertEquals(new Rectangle(12, 34, 800, 600),
                WaylandWindowBoundsLookup.resolveChain(7L, null,
                        q -> q == WaylandWindowBoundsLookup.CompositorQuery.SWAY
                                ? "{\"id\":7,\"rect\":{\"x\":12,\"y\":34,\"width\":800,\"height\":600}}" : null));
        assertEquals(new Rectangle(100, 200, 320, 180),
                WaylandWindowBoundsLookup.resolveChain(0x2aL, null,
                        q -> q == WaylandWindowBoundsLookup.CompositorQuery.HYPRLAND ? hyprJson : null));
        assertEquals(new Rectangle(40, 50, 120, 60),
                WaylandWindowBoundsLookup.resolveChain(7001L, null,
                        q -> q == WaylandWindowBoundsLookup.CompositorQuery.GNOME ? gnomeGVariant : null));
        assertNull(WaylandWindowBoundsLookup.resolveChain(7L, null, q -> null));
        assertNull(new WaylandWindowBoundsLookup(q -> null).bounds(0L));
    }

    @Test
    void coversTimingReportAndMultiMonitorCoordinateMapper() throws Exception {
        Path timingDir = Files.createTempDirectory("shaft-timing-proof");
        long[] sampleNanos = new long[]{1_200_000L, 2_500_000L, 1_800_000L, 3_100_000L, 9_500_000L};
        NativeDesktopTimingReport.TimingSummary summary = NativeDesktopTimingReport.summarize(
                "linux", "xshm", 1280, 720, sampleNanos, java.util.Map.of("hud_excluded", true));
        assertEquals(2.5, summary.medianMs());
        assertEquals(9.5, summary.p95Ms());
        assertEquals(true, summary.sub10ms());
        Path timingJson = NativeDesktopTimingReport.writeTimingReport(timingDir, summary);
        String jsonText = Files.readString(timingJson);
        assertEquals(true, jsonText.contains("\"median_ms\""));
        assertEquals(true, jsonText.contains("\"p95_ms\""));
        assertEquals(true, jsonText.contains("\"backend\" : \"xshm\"") || jsonText.contains("\"backend\": \"xshm\""));
        assertEquals(Path.of("/tmp/prop-dir"), NativeDesktopTimingReport.resolveOutputDirectory("/tmp/prop-dir", "/tmp/env"));
        assertEquals(Path.of("/tmp/env-dir"), NativeDesktopTimingReport.resolveOutputDirectory(" ", "/tmp/env-dir"));
        assertEquals(Path.of("target", "native-desktop-proof"), NativeDesktopTimingReport.resolveOutputDirectory(null, null));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> NativeDesktopTimingReport.summarize("linux", "xshm", 10, 10, new long[0], null));

        String xrandrOut = """
                Monitors: 3
                 0: LEFT-150 1280/226x720/127+0+0
                 1: RIGHT-100 1280/338x720/190+1280+0
                 2: +default 2560/677x720/190+0+0  default
                """;
        var parsedMonitors = DesktopMonitorCoordinateMapper.parseXrandrListMonitors(xrandrOut);
        assertEquals(3, parsedMonitors.size());
        var viewports = DesktopMonitorCoordinateMapper.selectActiveViewports(parsedMonitors);
        assertEquals(2, viewports.size());
        var mapper = new DesktopMonitorCoordinateMapper(viewports, "RIGHT-100");
        assertEquals(2, mapper.distinctScaleCount());
        assertEquals(true, mapper.hasNegativeLogicalOrigin());
        var leftMon = mapper.logicalMonitors().get(0);
        assertEquals(true, leftMon.logicalX() < 0.0);
        int[] leftPhys = mapper.logicalToPhysical(leftMon.logicalX() + 100.0, 50.0);
        double[] leftLog = mapper.physicalToLogical(leftPhys[0], leftPhys[1]);
        assertEquals(true, Math.abs(leftLog[0] - (leftMon.logicalX() + 100.0)) <= 1.0);
        int[] rightPhys = mapper.logicalToPhysical(200.0, 100.0);
        assertEquals(1480, rightPhys[0]);
        assertEquals(100, rightPhys[1]);
        double[] norm = mapper.physicalToNormalized(rightPhys[0], rightPhys[1]);
        int[] normBack = mapper.normalizedToPhysical(norm[0], norm[1]);
        assertEquals(true, Math.abs(normBack[0] - rightPhys[0]) <= 1);
        assertEquals(1.0, DesktopMonitorCoordinateMapper.deriveScaleFromMm(1280, 0));
        assertEquals(java.util.List.of(), DesktopMonitorCoordinateMapper.parseXrandrListMonitors(null));
        assertEquals(1, DesktopMonitorCoordinateMapper.selectActiveViewports(java.util.List.of(parsedMonitors.get(2))).size());
        var leftAnchorMapper = new DesktopMonitorCoordinateMapper(viewports, "LEFT-150");
        assertEquals(false, leftAnchorMapper.hasNegativeLogicalOrigin());
        assertEquals(0.0, leftAnchorMapper.logicalMonitors().get(0).logicalX());
        int[] far = leftAnchorMapper.logicalToPhysical(99_999.0, 99_999.0);
        assertEquals(true, far[0] > 0);
        double[] farBack = leftAnchorMapper.physicalToLogical(-500, -500);
        assertNotNull(farBack);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DesktopMonitorCoordinateMapper(java.util.List.of(), null));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DesktopMonitorCoordinateMapper.Monitor("m", 0, 0, 0, 100, 0, 0, 1.0, false, false));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DesktopMonitorCoordinateMapper.Monitor("m", 0, 0, 100, 100, 0, 0, 0.0, false, false));
    }

    @Test
    void coversWaylandRemoteDesktopHotkeyKeysymsAndLiveProbeSafety() {
        assertEquals(java.util.List.of(0xffe3, (int) 'a'), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("ctrl+a"));
        assertEquals(java.util.List.of(0xffe3, 0xffe1, 0xff0d), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("ctrl+shift+enter"));
        assertEquals(List.of(0xffeb, 0xffeb), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("win+cmd"));
        assertEquals(List.of(0xff08, 0xffff, 0xffff, 0xff63, 0xff63),
                WaylandRemoteDesktopProbe.parseHotkeyKeysyms("bs+delete+del+insert+ins"));
        assertEquals(List.of(0xff50, 0xff57, 0xff52, 0xff54, 0xff51, 0xff53),
                WaylandRemoteDesktopProbe.parseHotkeyKeysyms("home+end+up+down+left+right"));
        assertEquals(List.of(0xff55, 0xff55, 0xff55, 0xff56, 0xff56, 0xff56),
                WaylandRemoteDesktopProbe.parseHotkeyKeysyms("pageup+page_up+pgup+pagedown+page_down+pgdn"));
        for (int i = 1; i <= 12; i++) {
            assertEquals(List.of(0xffbd + i), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("f" + i));
        }
        assertEquals(List.of(0xffeb, 0xffe1, 0xff51), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("win+shift+left"));
        assertEquals(List.of(0xffe9, 0xffc1), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("alt+f4"));
        assertEquals(java.util.List.of(), WaylandRemoteDesktopProbe.parseHotkeyKeysyms(""));
        assertEquals(java.util.List.of(), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("ctrl+unknownkey"));
        assertEquals(java.util.List.of(), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("ctrl+"));
        var live = WaylandRemoteDesktopProbe.runLiveProof();
        assertNotNull(live);
        assertEquals(WaylandRemoteDesktopProbe.isLibeiLibraryAvailable(), live.libeiLoaded());
        assertEquals(false, live.ydotooldUsed());
        assertEquals(false, live.sudoUsed());
        assertEquals(true, live.toMap().containsKey("ydotoold_used"));
    }

    @Test
    void coversConcurrentCaptureTelemetryConsistency() throws Exception {
        var img = new java.awt.image.BufferedImage(4, 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(img);
        int threads = 4;
        int iterations = 25;
        var winErrors = new java.util.concurrent.CopyOnWriteArrayList<Throwable>();
        var macErrors = new java.util.concurrent.CopyOnWriteArrayList<Throwable>();
        try (WindowsNativeFrameSource win = new WindowsNativeFrameSource(fallback, Set.of(), ids -> img);
             MacOsNativeFrameSource mac = new MacOsNativeFrameSource(fallback, Set.of(), ids -> img)) {
            runConcurrentCaptureCheck(win::capture, win::backendName, win::lastCaptureNanos,
                    "wgc-d3d11", threads, iterations, winErrors);
            runConcurrentCaptureCheck(mac::capture, mac::backendName, mac::lastCaptureNanos,
                    "screencapturekit", threads, iterations, macErrors);
        }
        assertEquals(List.of(), winErrors);
        assertEquals(List.of(), macErrors);
    }

    private static void runConcurrentCaptureCheck(
            java.util.function.Supplier<java.awt.image.BufferedImage> capturer,
            java.util.function.Supplier<String> backendReader,
            java.util.function.LongSupplier nanosReader,
            String expectedBackend,
            int threadCount,
            int iterations,
            List<Throwable> errors) throws InterruptedException {
        var startLatch = new java.util.concurrent.CountDownLatch(1);
        var doneLatch = new java.util.concurrent.CountDownLatch(threadCount);
        for (int t = 0; t < threadCount; t++) {
            Thread.ofPlatform().start(() -> {
                try {
                    startLatch.await();
                    for (int i = 0; i < iterations; i++) {
                        assertNotNull(capturer.get());
                        assertEquals(expectedBackend, backendReader.get());
                        assertEquals(true, nanosReader.getAsLong() >= 0L);
                    }
                } catch (Throwable ex) {
                    errors.add(ex);
                } finally {
                    doneLatch.countDown();
                }
            });
        }
        startLatch.countDown();
        assertEquals(true, doneLatch.await(10, java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test
    void coversWindowsDibSectionHelpersAndMacOsMultiHudHelpers() {
        var fallbackImg = new java.awt.image.BufferedImage(4, 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);

        assertEquals(true, WindowsNativeFrameSource.needsDibResize(0, 0, 4, 2));
        assertEquals(false, WindowsNativeFrameSource.needsDibResize(4, 2, 4, 2));
        assertEquals(true, WindowsNativeFrameSource.needsDibResize(4, 2, 8, 2));
        assertEquals("0x00000000", WindowsNativeFrameSource.formatHresult(0));
        assertEquals("0x80010106", WindowsNativeFrameSource.formatHresult(0x80010106));
        if (!WindowsNativeFrameSource.isWindows()) {
            assertEquals("not-windows", WindowsNativeFrameSource.probeWgcActivationHresult());
        }

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment bmi = arena.allocate(44L, 4L);
            WindowsNativeFrameSource.buildTopDownBmiHeader(bmi, 10, 20);
            assertEquals(40, bmi.get(ValueLayout.JAVA_INT, 0L));
            assertEquals(10, bmi.get(ValueLayout.JAVA_INT, 4L));
            assertEquals(-20, bmi.get(ValueLayout.JAVA_INT, 8L));
            assertEquals((short) 1, bmi.get(ValueLayout.JAVA_SHORT, 12L));
            assertEquals((short) 32, bmi.get(ValueLayout.JAVA_SHORT, 14L));

            MemorySegment dib = arena.allocate(16L, 4L);
            dib.set(ValueLayout.JAVA_INT_UNALIGNED, 0L, 0x00112233);
            dib.set(ValueLayout.JAVA_INT_UNALIGNED, 4L, 0x00445566);
            int[] out = new int[2];
            WindowsNativeFrameSource.copyDibPixels(dib, out, 2, 1);
            assertEquals(0x00112233, out[0]);
            assertEquals(0x00445566, out[1]);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> WindowsNativeFrameSource.copyDibPixels(dib, new int[1], 2, 1));
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> WindowsNativeFrameSource.copyDibPixels(dib, out, 0, 1));

            MemorySegment guid = arena.allocate(16L, 4L);
            WindowsNativeFrameSource.writeGuid(guid, 0x3628E81B, (short) 0x3CAC, (short) 0x4C60,
                    (byte) 0xB7, (byte) 0xF4, (byte) 0x23, (byte) 0xCE,
                    (byte) 0x0E, (byte) 0x0C, (byte) 0x33, (byte) 0x56);
            assertEquals(0x3628E81B, guid.get(ValueLayout.JAVA_INT, 0L));
            assertEquals((byte) 0x56, guid.get(ValueLayout.JAVA_BYTE, 15L));
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> WindowsNativeFrameSource.writeGuid(guid, 1, (short) 2, (short) 3, (byte) 4));

            MemorySegment tight = arena.allocate(16L, 4L);
            tight.set(ValueLayout.JAVA_BYTE, 0L, (byte) 0xAA);
            tight.set(ValueLayout.JAVA_BYTE, 1L, (byte) 0xBB);
            tight.set(ValueLayout.JAVA_BYTE, 2L, (byte) 0xCC);
            tight.set(ValueLayout.JAVA_BYTE, 4L, (byte) 0x01);
            tight.set(ValueLayout.JAVA_BYTE, 5L, (byte) 0x02);
            tight.set(ValueLayout.JAVA_BYTE, 6L, (byte) 0x03);
            var tightImg = MacOsNativeFrameSource.decodeBgra(tight, 16L, 2, 2, 8);
            assertEquals(0xFFCCBBAA, tightImg.getRGB(0, 0));
            assertEquals(0xFF030201, tightImg.getRGB(1, 0));
            var truncatedImg = MacOsNativeFrameSource.decodeBgra(tight, 6L, 2, 2, 8);
            assertEquals(0xFFCCBBAA, truncatedImg.getRGB(0, 0));
        }

        try (WindowsNativeFrameSource win = new WindowsNativeFrameSource(fallback)) {
            assertEquals(4, win.capture().getWidth());
            win.close();
            win.close();
            assertEquals(4, win.capture().getWidth());
        }

        long[] filtered = MacOsNativeFrameSource.filterExcludedWindowIds(
                new long[]{0L, -5L, 10L, 20L, 30L, 0x1_0000_0000L}, Set.of(20L));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new long[]{10L, 30L}, filtered);
        org.junit.jupiter.api.Assertions.assertArrayEquals(new long[0],
                MacOsNativeFrameSource.filterExcludedWindowIds(new long[0], Set.of(10L)));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new long[]{10L},
                MacOsNativeFrameSource.filterExcludedWindowIds(new long[]{10L}, Set.of()));

        try (MacOsNativeFrameSource mac = new MacOsNativeFrameSource(fallback)) {
            assertEquals(4, mac.capture().getWidth());
            mac.close();
            mac.close();
            assertEquals(4, mac.capture().getWidth());
        }

        assertEquals(new Rectangle(10, -20, 300, 400), MacOsWindowBoundsLookup.rectFromCoords(10.2, -19.8, 300.1, 399.9));
        assertNull(MacOsWindowBoundsLookup.rectFromCoords(Double.NaN, 0, 10, 10));
        assertNull(MacOsWindowBoundsLookup.rectFromCoords(0, 0, 0, 10));
        assertNull(MacOsWindowBoundsLookup.rectFromCoords(0, 0, 10, -1));
        assertNull(MacOsWindowBoundsLookup.rectFromCoords(Double.POSITIVE_INFINITY, 0, 10, 10));
        if (!MacOsNativeFrameSource.isMacOs()) {
            assertEquals(0, MacOsWindowBoundsLookup.listOnScreenWindowIds().length);
            assertEquals(0L, MacOsWindowBoundsLookup.findWindowIdByOwnerPid(1234L, 50, 50));
        }
    }

    private static Process stubProcess(boolean finished, int exitCode, java.util.concurrent.atomic.AtomicBoolean destroyed) {
        return new Process() {
            @Override
            public java.io.OutputStream getOutputStream() {
                return java.io.OutputStream.nullOutputStream();
            }

            @Override
            public java.io.InputStream getInputStream() {
                return java.io.InputStream.nullInputStream();
            }

            @Override
            public java.io.InputStream getErrorStream() {
                return new java.io.ByteArrayInputStream("warn".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }

            @Override
            public int waitFor() {
                return exitCode;
            }

            @Override
            public boolean waitFor(long timeout, java.util.concurrent.TimeUnit unit) {
                return finished;
            }

            @Override
            public int exitValue() {
                return exitCode;
            }

            @Override
            public void destroy() {
                destroyed.set(true);
            }

            @Override
            public Process destroyForcibly() {
                destroyed.set(true);
                return this;
            }
        };
    }

    @Test
    void coversWindowsGdiSessionLifecycleAndRecovery() {
        var fallbackImg = new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);
        FakeGdiState gdi = new FakeGdiState();
        try (WindowsNativeFrameSource src = new WindowsNativeFrameSource(
                fallback, Set.of(), ids -> null, gdi::openSession, () -> true)) {
            assertEquals(4, src.capture().getWidth());
            assertEquals("win32-gdi-wda", src.backendName());
            assertEquals(1, gdi.dibCreateCount);
            assertEquals(0xFF332211, src.capture().getRGB(0, 0));
            assertEquals(1, gdi.dibCreateCount);
            assertEquals(new Rectangle(0, 0, 4, 2), src.captureBounds());

            gdi.width = 6;
            gdi.height = 3;
            assertEquals(6, src.capture().getWidth());
            assertEquals(2, gdi.dibCreateCount);
            assertEquals(1, gdi.deleteObjCount);

            gdi.width = 0;
            assertEquals(2, src.capture().getWidth());
            assertEquals("robot-fallback", src.backendName());
            assertEquals(fallback.captureBounds(), src.captureBounds());

            gdi.width = 6;
            gdi.bitBltResult = 0;
            assertEquals(2, src.capture().getWidth());
            assertEquals("robot-fallback", src.backendName());
            assertEquals(1, gdi.deleteDcCount);
            assertEquals(1, gdi.releaseDcCount);

            gdi.bitBltResult = 1;
            gdi.width = 4;
            gdi.height = 2;
            assertEquals(4, src.capture().getWidth());
            src.close();
            src.close();
            assertEquals(2, gdi.deleteDcCount);
            assertEquals(2, src.capture().getWidth());
            assertEquals(fallback.captureBounds(), src.captureBounds());
        }
        verifyWindowsSessionInitFailures(fallback);
    }

    private static void verifyWindowsSessionInitFailures(DesktopFrameCapturer.FrameSource fallback) {
        FakeGdiState nullDc = new FakeGdiState();
        nullDc.failGetDc = true;
        try (WindowsNativeFrameSource s = new WindowsNativeFrameSource(
                fallback, Set.of(), ids -> null, nullDc::openSession, () -> true)) {
            assertEquals(2, s.capture().getWidth());
            assertEquals("robot-fallback", s.backendName());
        }
        FakeGdiState nullMemDc = new FakeGdiState();
        nullMemDc.failCreateCompatDc = true;
        try (WindowsNativeFrameSource s = new WindowsNativeFrameSource(
                fallback, Set.of(), ids -> null, nullMemDc::openSession, () -> true)) {
            assertEquals(2, s.capture().getWidth());
            assertEquals(1, nullMemDc.releaseDcCount);
        }
        FakeGdiState nullSelect = new FakeGdiState();
        nullSelect.nullSelectObj = true;
        try (WindowsNativeFrameSource s = new WindowsNativeFrameSource(
                fallback, Set.of(), ids -> null, nullSelect::openSession, () -> true)) {
            assertEquals(2, s.capture().getWidth());
            assertEquals("robot-fallback", s.backendName());
            assertEquals(1, nullSelect.deleteObjCount);
            assertEquals(1, nullSelect.deleteDcCount);
            assertEquals(1, nullSelect.releaseDcCount);
        }
        FakeGdiState errorSelect = new FakeGdiState();
        errorSelect.errorSelectObj = true;
        try (WindowsNativeFrameSource s = new WindowsNativeFrameSource(
                fallback, Set.of(), ids -> null, errorSelect::openSession, () -> true)) {
            assertEquals(2, s.capture().getWidth());
            assertEquals("robot-fallback", s.backendName());
            assertEquals(1, errorSelect.deleteObjCount);
            assertEquals(1, errorSelect.deleteDcCount);
            assertEquals(1, errorSelect.releaseDcCount);
        }
    }

    @Test
    void coversWindowsWgcActivationProbeBranches() throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            assertWgcProbeCase(arena, 0, 0, 0, true, "0x00000000", 1, true, true);
            assertWgcProbeCase(arena, 1, 0, 0, false, "0x00000000", 1, true, false);
            assertWgcProbeCase(arena, 0x80010106, 0, 0, true, "0x00000000", 0, true, true);
            assertWgcProbeCase(arena, 0x80004005, 0, 0, true, "0x80004005", 0, false, false);
            assertWgcProbeCase(arena, 0, 0x8007000E, 0, true, "0x8007000E", 1, false, false);
            assertWgcProbeCase(arena, 0, 0, 0x80040154, true, "0x80040154", 1, true, true);
            assertWgcProbeCase(arena, 0, 0, 0x80040154, false, "0x80040154", 1, true, false);
        }
    }

    private static void assertWgcProbeCase(
            Arena arena, int hrInit, int hrStr, int hrFactory, boolean nonNullFactory,
            String expectedHr, int expectedUninit, boolean expectedDelete, boolean expectedRelease)
            throws Throwable {
        FakeWgcState st = new FakeWgcState(arena, hrInit, hrStr, hrFactory, nonNullFactory);
        AtomicBoolean released = new AtomicBoolean();
        String result = WindowsNativeFrameSource.runWgcActivationProbe(
                arena, st.roInit(), st.roUninit(), st.createStr(), st.deleteStr(), st.getFactory(),
                ptr -> released.set(true));
        assertEquals(expectedHr, result);
        assertEquals(expectedUninit, st.uninitCount.get());
        assertEquals(expectedDelete, st.deleteCount.get() > 0);
        assertEquals(expectedRelease, released.get());
    }

    @Test
    void coversMacOsCgHandlesCaptureBoundsAndErrorPaths() {
        var fallbackImg = new java.awt.image.BufferedImage(5, 3, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);
        FakeCgState cg = new FakeCgState();
        AtomicInteger onScreenQueries = new AtomicInteger();
        assertEquals(0, MacOsNativeFrameSource.countValidCgWindowIds(null));
        assertEquals(0, MacOsNativeFrameSource.countValidCgWindowIds(Set.of()));
        assertEquals(0, MacOsNativeFrameSource.countValidCgWindowIds(Set.of(0L)));
        assertEquals(2, MacOsNativeFrameSource.countValidCgWindowIds(Set.of(0L, 10L, 20L)));
        try (MacOsNativeFrameSource src = new MacOsNativeFrameSource(
                fallback, Set.of(), ids -> null, cg::loadHandles, () -> {
                    onScreenQueries.incrementAndGet();
                    return new long[]{10L, 20L, 30L};
                }, () -> true)) {
            assertEquals(0xFFCCBBAA, src.capture().getRGB(0, 0));
            assertEquals("coregraphics", src.backendName());
            assertEquals(1, cg.createImageCount);
            assertEquals(1, cg.cfReleaseCount);
            assertEquals(1, cg.cgReleaseCount);
            assertEquals(0, onScreenQueries.get());
            assertEquals(new Rectangle(10, 20, 2, 2), src.captureBounds());

            src.setExcludedWindowIds(Set.of(20L));
            assertEquals(2, src.capture().getWidth());
            assertEquals("coregraphics-excluded", src.backendName());
            assertEquals(1, cg.createFromArrayCount);
            assertEquals(1, onScreenQueries.get());
            assertEquals(3, cg.cfReleaseCount);

            verifyMacExclusionFallbacks(src, cg, onScreenQueries);
            verifyMacErrorPaths(src, cg, fallback);
            src.close();
            src.close();
            assertEquals(5, src.capture().getWidth());
            assertEquals(fallback.captureBounds(), src.captureBounds());
        }
        try (MacOsNativeFrameSource broken = new MacOsNativeFrameSource(
                fallback, Set.of(), ids -> null, a -> { throw new IllegalStateException("no cg"); },
                () -> new long[0], () -> true)) {
            assertEquals(5, broken.capture().getWidth());
            assertEquals(fallback.captureBounds(), broken.captureBounds());
        }
    }

    private static void verifyMacExclusionFallbacks(
            MacOsNativeFrameSource src, FakeCgState cg, AtomicInteger onScreenQueries) {
        int queriesBeforeInvalid = onScreenQueries.get();
        int beforeCreate = cg.createImageCount;
        src.setExcludedWindowIds(Set.of(0L));
        assertEquals(2, src.capture().getWidth());
        assertEquals(queriesBeforeInvalid, onScreenQueries.get());
        assertEquals("coregraphics", src.backendName());
        assertEquals(MacOsNativeFrameSource.K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY, cg.lastCreateOpt);
        assertEquals(0, cg.lastCreateWinId);

        src.setExcludedWindowIds(Set.of(10L, 20L, 30L));
        assertEquals(2, src.capture().getWidth());
        assertEquals(beforeCreate + 2, cg.createImageCount);
        assertEquals("coregraphics", src.backendName());

        src.setExcludedWindowIds(Set.of(10L, 20L));
        cg.nullCreateFromArray = true;
        assertEquals(2, src.capture().getWidth());
        assertEquals(beforeCreate + 3, cg.createImageCount);
        assertEquals("coregraphics", src.backendName());
        assertEquals(MacOsNativeFrameSource.K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY, cg.lastCreateOpt);
        assertEquals(0, cg.lastCreateWinId);

        src.setExcludedWindowIds(Set.of(20L));
        cg.nullCfArray = true;
        assertEquals(2, src.capture().getWidth());
        assertEquals(beforeCreate + 4, cg.createImageCount);
        assertEquals("coregraphics-excluded", src.backendName());
        assertEquals(20, cg.lastCreateWinId);

        cg.nullCfArray = false;
        cg.nullCreateFromArray = true;
        assertEquals(2, src.capture().getWidth());
        assertEquals(beforeCreate + 5, cg.createImageCount);
        assertEquals("coregraphics-excluded", src.backendName());
        assertEquals(20, cg.lastCreateWinId);
        cg.nullCreateFromArray = false;
        src.setExcludedWindowIds(Set.of());
    }

    private static void verifyMacErrorPaths(
            MacOsNativeFrameSource src, FakeCgState cg, DesktopFrameCapturer.FrameSource fallback) {
        cg.nullCreateImage = true;
        assertEquals(5, src.capture().getWidth());
        cg.nullCreateImage = false;

        cg.imgBpp = 24L;
        assertEquals(5, src.capture().getWidth());
        cg.imgBpp = 32L;

        cg.dataLen = 4L;
        assertEquals(5, src.capture().getWidth());
        cg.dataLen = 16L;

        cg.nullProvider = true;
        assertEquals(5, src.capture().getWidth());
        cg.nullProvider = false;

        cg.nullCopyData = true;
        assertEquals(5, src.capture().getWidth());
        cg.nullCopyData = false;

        cg.nullDataPtr = true;
        assertEquals(5, src.capture().getWidth());
        cg.nullDataPtr = false;

        cg.boundsW = 0.0;
        assertEquals(fallback.captureBounds(), src.captureBounds());
        cg.boundsW = 2.0;
        cg.throwOnBounds = true;
        assertEquals(fallback.captureBounds(), src.captureBounds());
        cg.throwOnBounds = false;
    }

    @Test
    void coversMacOsWindowBoundsLookupCfApiPaths() {
        assertEquals(0, MacOsWindowBoundsLookup.listOnScreenWindowIds(false, FakeCfState::emptyApi).length);
        assertEquals(0L, MacOsWindowBoundsLookup.findWindowIdByOwnerPid(false, FakeCfState::emptyApi, 10L, 1, 1));
        assertEquals(0L, MacOsWindowBoundsLookup.findWindowIdByOwnerPid(true, FakeCfState::emptyApi, 0L, 1, 1));
        assertNull(MacOsWindowBoundsLookup.queryWindowBounds(false, FakeCfState::emptyApi, 10L));

        FakeCfState cf = new FakeCfState();
        cf.addWindow(0L, 100L, 0.0, 0.0, 100.0, 100.0);
        cf.addWindow(11L, 100L, 5.0, 6.0, 20.0, 20.0);
        cf.addWindow(22L, 100L, 10.0, 20.0, 300.0, 200.0);
        cf.addWindow(33L, 200L, 0.0, 0.0, 500.0, 500.0);
        cf.addNullBoundsWindow(44L, 100L);
        cf.addNullDict();

        org.junit.jupiter.api.Assertions.assertArrayEquals(
                new long[]{11L, 22L, 33L, 44L},
                MacOsWindowBoundsLookup.listOnScreenWindowIds(true, cf::loadApi));
        assertEquals(22L, MacOsWindowBoundsLookup.findWindowIdByOwnerPid(true, cf::loadApi, 100L, 50, 50));
        assertEquals(0L, MacOsWindowBoundsLookup.findWindowIdByOwnerPid(true, cf::loadApi, 999L, 50, 50));
        assertEquals(new Rectangle(10, 20, 300, 200),
                MacOsWindowBoundsLookup.queryWindowBounds(true, cf::loadApi, 22L));
        assertNull(MacOsWindowBoundsLookup.queryWindowBounds(true, cf::loadApi, 44L));
        assertNull(MacOsWindowBoundsLookup.queryWindowBounds(true, cf::loadApi, 999L));

        verifyMacCfApiGuards(cf);
    }

    @Test
    void coversMacOsWindowListCacheReusePartialFailureAndIdempotentClose() throws Throwable {
        FakeCfState cf = new FakeCfState();
        cf.addWindow(11L, 100L, 10.0, 20.0, 300.0, 200.0);
        AtomicInteger apiLoads = new AtomicInteger();
        try (Arena arena = Arena.ofConfined()) {
            try (MacOsWindowBoundsLookup.WindowListCache cache = MacOsWindowBoundsLookup.WindowListCache.open(
                    arena, a -> {
                        apiLoads.incrementAndGet();
                        return cf.loadApi(a);
                    })) {
                assertEquals(1, apiLoads.get());
                assertEquals(7, cf.createdKeys);
                assertEquals(0, cf.releasedRefs.size());

                Rectangle first = MacOsWindowBoundsLookup.withCachedWindowList(true, cache, null,
                        (api, arr, count, keys, buf) -> {
                            assertEquals(1L, count);
                            return new Rectangle(10, 20, 300, 200);
                        });
                Rectangle second = MacOsWindowBoundsLookup.withCachedWindowList(true, cache, null,
                        (api, arr, count, keys, buf) -> new Rectangle(10, 20, 300, 200));
                assertEquals(new Rectangle(10, 20, 300, 200), first);
                assertEquals(new Rectangle(10, 20, 300, 200), second);
                assertEquals(1, apiLoads.get());
                assertEquals(7, cf.createdKeys);
                assertEquals(2, cf.releasedRefs.size());
                assertEquals(false, cf.releasedRefs.stream().anyMatch(addr -> addr >= 1000L && addr < 1007L));
                assertNull(MacOsWindowBoundsLookup.withCachedWindowList(false, cache, null,
                        (api, arr, count, keys, buf) -> new Rectangle(0, 0, 1, 1)));
                assertNull(MacOsWindowBoundsLookup.withCachedWindowList(true, null, null,
                        (api, arr, count, keys, buf) -> new Rectangle(0, 0, 1, 1)));

                cache.close();
                cache.close();
                assertEquals(9, cf.releasedRefs.size());
                long cachedKeysReleased = cf.releasedRefs.stream()
                        .filter(addr -> addr >= 1000L && addr < 1007L).count();
                assertEquals(7L, cachedKeysReleased);
                assertNull(MacOsWindowBoundsLookup.withCachedWindowList(true, cache, null,
                        (api, arr, count, keys, buf) -> new Rectangle(0, 0, 1, 1)));
            }

            FakeCfState partial = new FakeCfState();
            partial.nullKeyIndex = 3;
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> MacOsWindowBoundsLookup.WindowListCache.open(arena, partial::loadApi));
            assertEquals(3, partial.releasedRefs.size());
            assertEquals(List.of(1000L, 1001L, 1002L), partial.releasedRefs);
        }
    }

    private static void verifyMacCfApiGuards(FakeCfState cf) {
        cf.numGetReturnsZero = true;
        assertNull(MacOsWindowBoundsLookup.queryWindowBounds(true, cf::loadApi, 22L));
        cf.numGetReturnsZero = false;

        cf.overrideCount = 0L;
        assertEquals(0, MacOsWindowBoundsLookup.listOnScreenWindowIds(true, cf::loadApi).length);
        cf.overrideCount = 4100L;
        assertEquals(4, MacOsWindowBoundsLookup.listOnScreenWindowIds(true, cf::loadApi).length);
        cf.overrideCount = -1L;

        cf.nullArr = true;
        assertNull(MacOsWindowBoundsLookup.queryWindowBounds(true, cf::loadApi, 22L));
        cf.nullArr = false;

        cf.nullKeyIndex = 2;
        assertNull(MacOsWindowBoundsLookup.queryWindowBounds(true, cf::loadApi, 22L));
        cf.nullKeyIndex = -1;

        cf.throwOnCopy = true;
        assertEquals(0, MacOsWindowBoundsLookup.listOnScreenWindowIds(true, cf::loadApi).length);
        cf.throwOnCopy = false;

        cf.throwOnRelease = true;
        assertEquals(new Rectangle(10, 20, 300, 200),
                MacOsWindowBoundsLookup.queryWindowBounds(true, cf::loadApi, 22L));
        cf.throwOnRelease = false;
    }

    @Test
    void coversEnvironmentScopedPortalClientAndPipeWireFactory() throws Exception {
        assertNull(PortalDbusClient.connectForEnvironment(Map.of()));
        assertNull(PortalDbusClient.connectForEnvironment(null));
        assertNull(PortalDbusClient.connectForEnvironment(
                Map.of("DBUS_SESSION_BUS_ADDRESS", "unix:path=/nonexistent/shaft-bus")));

        var fallbackImg = new java.awt.image.BufferedImage(8, 6, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);
        Path tokenFile = Files.createTempDirectory("shaft-pw-env").resolve("restore-token");
        Map<String, String> env = Map.of(
                "DBUS_SESSION_BUS_ADDRESS", "unix:path=/nonexistent/shaft-bus",
                "XDG_RUNTIME_DIR", "/nonexistent/runtime");
        try (WaylandPipeWireFrameSource src =
                     WaylandPipeWireFrameSource.forEnvironment(null, tokenFile, fallback, env)) {
            assertNull(src.discoverPortalStream().nodeId());
            src.persistRestoreToken("env-tok-1");
            assertEquals("env-tok-1", src.loadRestoreToken());
            assertEquals(8, src.captureForSession(true).getWidth());
            assertEquals("fallback", src.backendName());
        }
        try (WaylandPipeWireFrameSource nullEnv =
                     WaylandPipeWireFrameSource.forEnvironment(null, tokenFile, fallback, null)) {
            assertNull(nullEnv.discoverPortalStream().nodeId());
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate(8L, 4L);
            buf.set(ValueLayout.JAVA_BYTE, 0L, (byte) 0x11);
            buf.set(ValueLayout.JAVA_BYTE, 1L, (byte) 0x22);
            buf.set(ValueLayout.JAVA_BYTE, 2L, (byte) 0x33);
            var shortStride = MacOsNativeFrameSource.decodeBgra(buf, 8L, 2, 1, 4);
            assertEquals(0xFF332211, shortStride.getRGB(0, 0));
        }
    }

    private static MethodHandle bind(Object target, String name, MethodType type) {
        try {
            return MethodHandles.lookup().findVirtual(target.getClass(), name, type).bindTo(target);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static final class FakeGdiState {
        int vx;
        int vy;
        int width = 4;
        int height = 2;
        int bitBltResult = 1;
        boolean failGetDc;
        boolean failCreateCompatDc;
        boolean nullSelectObj;
        boolean errorSelectObj;
        int dibCreateCount;
        int deleteObjCount;
        int deleteDcCount;
        int releaseDcCount;
        private MemorySegment screenDc = MemorySegment.NULL;
        private MemorySegment memDc = MemorySegment.NULL;
        private MemorySegment dibBmp = MemorySegment.NULL;
        private MemorySegment oldObj = MemorySegment.NULL;
        private MemorySegment pixelBuf = MemorySegment.NULL;

        @SuppressWarnings("MustBeClosedChecker")
        WindowsNativeFrameSource.GdiSession openSession() {
            Arena arena = Arena.ofShared();
            screenDc = arena.allocate(8L);
            memDc = arena.allocate(8L);
            dibBmp = arena.allocate(8L);
            oldObj = arena.allocate(8L);
            pixelBuf = arena.allocate(64L * 4L, 4L);
            pixelBuf.set(ValueLayout.JAVA_INT_UNALIGNED, 0L, 0x00332211);
            return new WindowsNativeFrameSource.GdiSession(
                    arena,
                    bind(this, "getSystemMetrics", MethodType.methodType(int.class, int.class)),
                    bind(this, "getDc", MethodType.methodType(MemorySegment.class, MemorySegment.class)),
                    bind(this, "releaseDc", MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class)),
                    bind(this, "createCompatDc", MethodType.methodType(MemorySegment.class, MemorySegment.class)),
                    bind(this, "createDibSection", MethodType.methodType(MemorySegment.class, MemorySegment.class,
                            MemorySegment.class, int.class, MemorySegment.class, MemorySegment.class, int.class)),
                    bind(this, "selectObj",
                            MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class)),
                    bind(this, "bitBlt", MethodType.methodType(int.class, MemorySegment.class, int.class, int.class,
                            int.class, int.class, MemorySegment.class, int.class, int.class, int.class)),
                    bind(this, "deleteObj", MethodType.methodType(int.class, MemorySegment.class)),
                    bind(this, "deleteDc", MethodType.methodType(int.class, MemorySegment.class)));
        }

        int getSystemMetrics(int index) {
            return switch (index) {
                case 76 -> vx;
                case 77 -> vy;
                case 78 -> width;
                case 79 -> height;
                default -> 0;
            };
        }

        MemorySegment getDc(MemorySegment hwnd) {
            Objects.requireNonNull(hwnd, "hwnd");
            return failGetDc ? MemorySegment.NULL : screenDc;
        }

        int releaseDc(MemorySegment hwnd, MemorySegment hdc) {
            Objects.requireNonNull(hwnd, "hwnd");
            Objects.requireNonNull(hdc, "hdc");
            releaseDcCount++;
            return 1;
        }

        MemorySegment createCompatDc(MemorySegment hdc) {
            Objects.requireNonNull(hdc, "hdc");
            return failCreateCompatDc ? MemorySegment.NULL : memDc;
        }

        MemorySegment createDibSection(
                MemorySegment hdc, MemorySegment bmi, int usage, MemorySegment ppvBits,
                MemorySegment section, int offset) {
            assertEquals(0, usage + offset);
            Objects.requireNonNull(hdc, "hdc");
            Objects.requireNonNull(bmi, "bmi");
            Objects.requireNonNull(section, "section");
            dibCreateCount++;
            ppvBits.set(ValueLayout.ADDRESS, 0L, pixelBuf);
            return dibBmp;
        }

        MemorySegment selectObj(MemorySegment hdc, MemorySegment obj) {
            Objects.requireNonNull(hdc, "hdc");
            Objects.requireNonNull(obj, "obj");
            if (nullSelectObj) {
                return MemorySegment.NULL;
            }
            if (errorSelectObj) {
                return MemorySegment.ofAddress(-1L);
            }
            return oldObj;
        }

        int bitBlt(MemorySegment dst, int dx, int dy, int w, int h, MemorySegment src, int sx, int sy, int rop) {
            Objects.requireNonNull(dst, "dst");
            Objects.requireNonNull(src, "src");
            assertEquals(0x00CC0020, rop);
            assertEquals(true, dx >= 0 && dy >= 0 && w > 0 && h > 0 && sx == vx && sy == vy);
            return bitBltResult;
        }

        int deleteObj(MemorySegment obj) {
            Objects.requireNonNull(obj, "obj");
            deleteObjCount++;
            return 1;
        }

        int deleteDc(MemorySegment hdc) {
            Objects.requireNonNull(hdc, "hdc");
            deleteDcCount++;
            return 1;
        }
    }

    private static final class FakeWgcState {
        private final int hrInit;
        private final int hrStr;
        private final int hrFactory;
        private final MemorySegment fakeHstr;
        private final MemorySegment fakeFactory;
        final AtomicInteger uninitCount = new AtomicInteger();
        final AtomicInteger deleteCount = new AtomicInteger();

        FakeWgcState(Arena arena, int hrInit, int hrStr, int hrFactory, boolean nonNullFactory) {
            this.hrInit = hrInit;
            this.hrStr = hrStr;
            this.hrFactory = hrFactory;
            this.fakeHstr = arena.allocate(8L);
            this.fakeFactory = nonNullFactory ? arena.allocate(8L) : MemorySegment.NULL;
        }

        MethodHandle roInit() {
            return bind(this, "doRoInit", MethodType.methodType(int.class, int.class));
        }

        MethodHandle roUninit() {
            return bind(this, "doRoUninit", MethodType.methodType(void.class));
        }

        MethodHandle createStr() {
            return bind(this, "doCreateStr",
                    MethodType.methodType(int.class, MemorySegment.class, int.class, MemorySegment.class));
        }

        MethodHandle deleteStr() {
            return bind(this, "doDeleteStr", MethodType.methodType(int.class, MemorySegment.class));
        }

        MethodHandle getFactory() {
            return bind(this, "doGetFactory",
                    MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class));
        }

        int doRoInit(int mode) {
            assertEquals(1, mode);
            return hrInit;
        }

        void doRoUninit() {
            uninitCount.incrementAndGet();
        }

        int doCreateStr(MemorySegment str, int len, MemorySegment out) {
            Objects.requireNonNull(str, "str");
            assertEquals(true, len > 0);
            if (hrStr >= 0) {
                out.set(ValueLayout.ADDRESS, 0L, fakeHstr);
            }
            return hrStr;
        }

        int doDeleteStr(MemorySegment hstr) {
            Objects.requireNonNull(hstr, "hstr");
            deleteCount.incrementAndGet();
            return 0;
        }

        int doGetFactory(MemorySegment hstr, MemorySegment iid, MemorySegment out) {
            Objects.requireNonNull(hstr, "hstr");
            Objects.requireNonNull(iid, "iid");
            out.set(ValueLayout.ADDRESS, 0L, fakeFactory);
            return hrFactory;
        }
    }

    private static final class FakeCgState {
        boolean nullCreateImage;
        boolean nullCreateFromArray;
        boolean nullCfArray;
        boolean nullProvider;
        boolean nullCopyData;
        boolean nullDataPtr;
        boolean throwOnBounds;
        long imgW = 2L;
        long imgH = 2L;
        long imgBpr = 8L;
        long imgBpp = 32L;
        long dataLen = 16L;
        double boundsW = 2.0;
        int createImageCount;
        int createFromArrayCount;
        int lastCreateOpt;
        int lastCreateWinId;
        int cgReleaseCount;
        int cfReleaseCount;
        private MemorySegment fakeImg = MemorySegment.NULL;
        private MemorySegment fakeProvider = MemorySegment.NULL;
        private MemorySegment fakeCfData = MemorySegment.NULL;
        private MemorySegment fakeCfArray = MemorySegment.NULL;
        private MemorySegment pixelBuf = MemorySegment.NULL;

        MacOsNativeFrameSource.CgHandles loadHandles(Arena arena) {
            fakeImg = arena.allocate(8L);
            fakeProvider = arena.allocate(8L);
            fakeCfData = arena.allocate(8L);
            fakeCfArray = arena.allocate(8L);
            pixelBuf = arena.allocate(16L, 4L);
            pixelBuf.set(ValueLayout.JAVA_BYTE, 0L, (byte) 0xAA);
            pixelBuf.set(ValueLayout.JAVA_BYTE, 1L, (byte) 0xBB);
            pixelBuf.set(ValueLayout.JAVA_BYTE, 2L, (byte) 0xCC);
            return new MacOsNativeFrameSource.CgHandles(
                    bind(this, "mainDisplayId", MethodType.methodType(int.class)),
                    bind(this, "displayBounds",
                            MethodType.methodType(MemorySegment.class, SegmentAllocator.class, int.class)),
                    bind(this, "createImage", MethodType.methodType(
                            MemorySegment.class, MemorySegment.class, int.class, int.class, int.class)),
                    bind(this, "createImageFromArray", MethodType.methodType(
                            MemorySegment.class, MemorySegment.class, MemorySegment.class, int.class)),
                    bind(this, "cfArrayCreate", MethodType.methodType(MemorySegment.class,
                            MemorySegment.class, MemorySegment.class, long.class, MemorySegment.class)),
                    bind(this, "imgWidth", MethodType.methodType(long.class, MemorySegment.class)),
                    bind(this, "imgHeight", MethodType.methodType(long.class, MemorySegment.class)),
                    bind(this, "imgBpr", MethodType.methodType(long.class, MemorySegment.class)),
                    bind(this, "imgBpp", MethodType.methodType(long.class, MemorySegment.class)),
                    bind(this, "dataProvider", MethodType.methodType(MemorySegment.class, MemorySegment.class)),
                    bind(this, "copyData", MethodType.methodType(MemorySegment.class, MemorySegment.class)),
                    bind(this, "cgRelease", MethodType.methodType(void.class, MemorySegment.class)),
                    bind(this, "cfDataPtr", MethodType.methodType(MemorySegment.class, MemorySegment.class)),
                    bind(this, "cfDataLen", MethodType.methodType(long.class, MemorySegment.class)),
                    bind(this, "cfRelease", MethodType.methodType(void.class, MemorySegment.class)));
        }

        int mainDisplayId() {
            return 1;
        }

        MemorySegment displayBounds(SegmentAllocator alloc, int displayId) {
            assertEquals(1, displayId);
            if (throwOnBounds) {
                throw new IllegalStateException("bounds failed");
            }
            MemorySegment rect = alloc.allocate(32L, 8L);
            rect.set(ValueLayout.JAVA_DOUBLE, 0L, 10.0);
            rect.set(ValueLayout.JAVA_DOUBLE, 8L, 20.0);
            rect.set(ValueLayout.JAVA_DOUBLE, 16L, boundsW);
            rect.set(ValueLayout.JAVA_DOUBLE, 24L, 2.0);
            return rect;
        }

        MemorySegment createImage(MemorySegment bounds, int opt, int winId, int imgOpt) {
            Objects.requireNonNull(bounds, "bounds");
            assertEquals(0, imgOpt);
            createImageCount++;
            lastCreateOpt = opt;
            lastCreateWinId = winId;
            return nullCreateImage ? MemorySegment.NULL : fakeImg;
        }

        MemorySegment createImageFromArray(MemorySegment bounds, MemorySegment arr, int imgOpt) {
            Objects.requireNonNull(bounds, "bounds");
            Objects.requireNonNull(arr, "arr");
            assertEquals(0, imgOpt);
            createFromArrayCount++;
            return nullCreateFromArray ? MemorySegment.NULL : fakeImg;
        }

        MemorySegment cfArrayCreate(MemorySegment alloc, MemorySegment vals, long count, MemorySegment cbs) {
            Objects.requireNonNull(alloc, "alloc");
            Objects.requireNonNull(vals, "vals");
            Objects.requireNonNull(cbs, "cbs");
            assertEquals(true, count > 0L);
            return nullCfArray ? MemorySegment.NULL : fakeCfArray;
        }

        long imgWidth(MemorySegment img) {
            Objects.requireNonNull(img, "img");
            return imgW;
        }

        long imgHeight(MemorySegment img) {
            Objects.requireNonNull(img, "img");
            return imgH;
        }

        long imgBpr(MemorySegment img) {
            Objects.requireNonNull(img, "img");
            return imgBpr;
        }

        long imgBpp(MemorySegment img) {
            Objects.requireNonNull(img, "img");
            return imgBpp;
        }

        MemorySegment dataProvider(MemorySegment img) {
            Objects.requireNonNull(img, "img");
            return nullProvider ? MemorySegment.NULL : fakeProvider;
        }

        MemorySegment copyData(MemorySegment provider) {
            Objects.requireNonNull(provider, "provider");
            return nullCopyData ? MemorySegment.NULL : fakeCfData;
        }

        void cgRelease(MemorySegment img) {
            Objects.requireNonNull(img, "img");
            cgReleaseCount++;
        }

        MemorySegment cfDataPtr(MemorySegment data) {
            Objects.requireNonNull(data, "data");
            return nullDataPtr ? MemorySegment.NULL : pixelBuf;
        }

        long cfDataLen(MemorySegment data) {
            Objects.requireNonNull(data, "data");
            return dataLen;
        }

        void cfRelease(MemorySegment ref) {
            Objects.requireNonNull(ref, "ref");
            cfReleaseCount++;
        }
    }

    private static final class FakeCfState {
        private record WinEntry(long id, long pid, double x, double y, double w, double h,
                                boolean nullBounds, boolean nullDict) {
        }

        private final List<WinEntry> entries = new java.util.ArrayList<>();
        private final Map<Long, String> keyMap = new HashMap<>();
        private final Map<Long, Map<String, MemorySegment>> dictMap = new HashMap<>();
        private final Map<Long, Object> numMap = new HashMap<>();
        private MemorySegment[] dictSegs = new MemorySegment[0];
        private MemorySegment arrSeg = MemorySegment.NULL;
        final List<Long> releasedRefs = new java.util.ArrayList<>();
        private int createdKeys;
        boolean nullArr;
        int nullKeyIndex = -1;
        long overrideCount = -1L;
        boolean numGetReturnsZero;
        boolean throwOnCopy;
        boolean throwOnRelease;

        void addWindow(long id, long pid, double x, double y, double w, double h) {
            entries.add(new WinEntry(id, pid, x, y, w, h, false, false));
        }

        void addNullBoundsWindow(long id, long pid) {
            entries.add(new WinEntry(id, pid, 0.0, 0.0, 0.0, 0.0, true, false));
        }

        void addNullDict() {
            entries.add(new WinEntry(0L, 0L, 0.0, 0.0, 0.0, 0.0, false, true));
        }

        static MacOsWindowBoundsLookup.CfApi emptyApi(Arena arena) {
            return new FakeCfState().loadApi(arena);
        }

        MacOsWindowBoundsLookup.CfApi loadApi(Arena arena) {
            keyMap.clear();
            dictMap.clear();
            numMap.clear();
            createdKeys = 0;
            arrSeg = arena.allocate(8L);
            dictSegs = new MemorySegment[entries.size()];
            for (int i = 0; i < entries.size(); i++) {
                dictSegs[i] = materializeEntry(arena, entries.get(i));
            }
            return new MacOsWindowBoundsLookup.CfApi(
                    bind(this, "copyWindowInfo", MethodType.methodType(MemorySegment.class, int.class, int.class)),
                    bind(this, "arrayCount", MethodType.methodType(long.class, MemorySegment.class)),
                    bind(this, "arrayAt", MethodType.methodType(MemorySegment.class, MemorySegment.class, long.class)),
                    bind(this, "strCreate", MethodType.methodType(
                            MemorySegment.class, MemorySegment.class, MemorySegment.class, int.class)),
                    bind(this, "dictGet",
                            MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class)),
                    bind(this, "numGet", MethodType.methodType(
                            byte.class, MemorySegment.class, long.class, MemorySegment.class)),
                    bind(this, "cfRelease", MethodType.methodType(void.class, MemorySegment.class)));
        }

        private MemorySegment materializeEntry(Arena arena, WinEntry e) {
            if (e.nullDict()) {
                return MemorySegment.NULL;
            }
            MemorySegment dict = arena.allocate(8L);
            Map<String, MemorySegment> fields = new HashMap<>();
            fields.put("kCGWindowNumber", putNum(arena, e.id()));
            fields.put("kCGWindowOwnerPID", putNum(arena, e.pid()));
            if (!e.nullBounds()) {
                MemorySegment bounds = arena.allocate(8L);
                Map<String, MemorySegment> bFields = new HashMap<>();
                bFields.put("X", putNum(arena, e.x()));
                bFields.put("Y", putNum(arena, e.y()));
                bFields.put("Width", putNum(arena, e.w()));
                bFields.put("Height", putNum(arena, e.h()));
                dictMap.put(bounds.address(), bFields);
                fields.put("kCGWindowBounds", bounds);
            }
            dictMap.put(dict.address(), fields);
            return dict;
        }

        private MemorySegment putNum(Arena arena, Object value) {
            MemorySegment seg = arena.allocate(8L);
            numMap.put(seg.address(), value);
            return seg;
        }

        MemorySegment copyWindowInfo(int option, int relativeTo) {
            assertEquals(MacOsNativeFrameSource.K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY, option);
            assertEquals(0, relativeTo);
            if (throwOnCopy) {
                throw new IllegalStateException("copy failed");
            }
            return nullArr ? MemorySegment.NULL : arrSeg;
        }

        long arrayCount(MemorySegment arr) {
            Objects.requireNonNull(arr, "arr");
            return overrideCount >= 0L ? overrideCount : dictSegs.length;
        }

        MemorySegment arrayAt(MemorySegment arr, long index) {
            Objects.requireNonNull(arr, "arr");
            return index < dictSegs.length ? dictSegs[(int) index] : MemorySegment.NULL;
        }

        MemorySegment strCreate(MemorySegment alloc, MemorySegment cstr, int encoding) {
            Objects.requireNonNull(alloc, "alloc");
            assertEquals(0x08000100, encoding);
            int idx = createdKeys++;
            if (idx == nullKeyIndex) {
                return MemorySegment.NULL;
            }
            MemorySegment keySeg = MemorySegment.ofAddress(1000L + idx);
            keyMap.put(keySeg.address(), cstr.getString(0L));
            return keySeg;
        }

        MemorySegment dictGet(MemorySegment dict, MemorySegment key) {
            @Nullable Map<String, MemorySegment> fields = dictMap.get(dict.address());
            @Nullable String name = keyMap.get(key.address());
            if (fields == null || name == null) {
                return MemorySegment.NULL;
            }
            @Nullable MemorySegment val = fields.get(name);
            return val != null ? val : MemorySegment.NULL;
        }

        byte numGet(MemorySegment num, long type, MemorySegment out) {
            if (numGetReturnsZero) {
                return 0;
            }
            @Nullable Object val = numMap.get(num.address());
            if (type == 4L && val instanceof Long lv) {
                out.set(ValueLayout.JAVA_LONG, 0L, lv);
                return 1;
            }
            if (type == 6L && val instanceof Double dv) {
                out.set(ValueLayout.JAVA_DOUBLE, 0L, dv);
                return 1;
            }
            return 0;
        }

        void cfRelease(MemorySegment ref) {
            Objects.requireNonNull(ref, "ref");
            if (throwOnRelease) {
                throw new IllegalStateException("release failed");
            }
            releasedRefs.add(ref.address());
        }
    }
}
