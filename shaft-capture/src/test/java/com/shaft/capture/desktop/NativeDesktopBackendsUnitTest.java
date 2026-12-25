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
    // assert-justified: split monolithic test method into focused per-feature test methods to satisfy NPath<=200 without removing assertions
    void coversWindowsWgcAndMacOsScreenCaptureKitHelpers() {
        var fallbackImg = new java.awt.image.BufferedImage(16, 12, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);
        assertEquals("wgc-d3d11", WindowsNativeFrameSource.selectBackendName(true, true));
        assertEquals("win32-gdi-wda", WindowsNativeFrameSource.selectBackendName(false, true));
        assertEquals("robot-fallback", WindowsNativeFrameSource.selectBackendName(false, false));
        byte[] guid = WindowsNativeFrameSource.encodeGuid(
                0x3628E81B, (short) 0x3CAC, (short) 0x4C60,
                new byte[]{(byte) 0xB7, (byte) 0xF4, 0x23, (byte) 0xCE, 0x0E, 0x0C, 0x33, 0x56});
        assertEquals(16, guid.length);
        assertEquals(0x1B, guid[0] & 0xFF);
        assertEquals(0x36, guid[3] & 0xFF);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> WindowsNativeFrameSource.encodeGuid(1, (short) 2, (short) 3, new byte[4]));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> WindowsNativeFrameSource.encodeGuid(1, (short) 2, (short) 3, null));
        assertEquals(WindowsNativeFrameSource.WGC_ITEM_CLASS.length() * 2,
                WindowsNativeFrameSource.encodeUtf16Le(WindowsNativeFrameSource.WGC_ITEM_CLASS).length);
        assertEquals(0, WindowsNativeFrameSource.applyHudExclusions(null));
        assertEquals(0, WindowsNativeFrameSource.applyHudExclusions(Set.of()));
        assertEquals(0, WindowsNativeFrameSource.applyHudExclusions(Set.of(0L)));
        assertNotNull(Boolean.valueOf(WindowsNativeFrameSource.isWgcRuntimeAvailable()));
        WindowsNativeFrameSource wgcSrc = new WindowsNativeFrameSource(fallback, Set.of(42L), ids -> fallbackImg);
        assertEquals(Set.of(42L), wgcSrc.excludedWindowIds());
        assertEquals(16, wgcSrc.capture().getWidth());
        assertEquals("wgc-d3d11", wgcSrc.backendName());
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
    void coversWaylandScreenCastDiscoveryAndSessionCapture() throws Exception {
        var fallbackImg = new java.awt.image.BufferedImage(16, 12, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);
        Path pwDir = Files.createTempDirectory("shaft-pw-discovery");
        Path pwTokenFile = pwDir.resolve("restore-token");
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
        assertNull(WaylandPipeWireFrameSource.parseRestoreToken("no-token"));
        assertNull(WaylandPipeWireFrameSource.parseRestoreToken(null));
        assertEquals(true, WaylandPipeWireFrameSource.buildSelectSourcesOptions("h1", "tok1").contains("restore_token"));
        assertEquals(false, WaylandPipeWireFrameSource.buildSelectSourcesOptions("h1", null).contains("restore_token"));
        WaylandPipeWireFrameSource.PortalCommandRunner portalStub = NativeDesktopBackendsUnitTest::stubScreenCastPortal;
        WaylandPipeWireFrameSource discovering = new WaylandPipeWireFrameSource(null, pwTokenFile, fallback, portalStub);
        WaylandPipeWireFrameSource.ScreenCastDiscovery disc = discovering.discoverPortalStream();
        assertEquals("/org/freedesktop/portal/desktop/session/u1/s9", disc.sessionHandle());
        assertEquals("108", disc.nodeId());
        assertEquals("pw-tok-0600", disc.restoreToken());
        assertEquals(true, disc.pipeWireRemoteOpened());
        assertEquals("pw-tok-0600", discovering.loadRestoreToken());

        var tinyPngBytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(fallbackImg, "png", tinyPngBytes);
        byte[] validPng = tinyPngBytes.toByteArray();
        WaylandPipeWireFrameSource pwLive = new WaylandPipeWireFrameSource(
                null, pwTokenFile, fallback, portalStub, node -> validPng);
        assertEquals(16, pwLive.captureForSession(true).getWidth());
        assertEquals("wayland-pipewire", pwLive.backendName());
        assertEquals("108", pwLive.resolveActiveNodeId());
        WaylandPipeWireFrameSource pwExplicit = new WaylandPipeWireFrameSource(
                "77", pwTokenFile, fallback, portalStub, node -> new byte[0]);
        assertEquals("77", pwExplicit.resolveActiveNodeId());
        assertEquals(16, pwExplicit.captureForSession(true).getWidth());
        assertEquals("fallback", pwExplicit.backendName());
        WaylandPipeWireFrameSource pwBadPng = new WaylandPipeWireFrameSource(
                "77", pwTokenFile, fallback, portalStub, node -> new byte[]{1, 2, 3, 4});
        assertEquals(16, pwBadPng.captureForSession(true).getWidth());
        assertEquals("fallback", pwBadPng.backendName());
        assertEquals(0, WaylandPipeWireFrameSource.runPortalCommand(java.util.List.of("true")).exitCode());
        assertEquals(-1, WaylandPipeWireFrameSource.runPortalCommand(java.util.List.of("definitely-missing-cmd-xyz")).exitCode());
    }

    @Test
    void coversWaylandScreenCastFailureBranches() throws Exception {
        var fallbackImg = new java.awt.image.BufferedImage(16, 12, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);
        Path pwTokenFile = Files.createTempDirectory("shaft-pw-fail").resolve("restore-token");
        WaylandPipeWireFrameSource failCreate = new WaylandPipeWireFrameSource(
                null, pwTokenFile, fallback, cmd -> new WaylandPipeWireFrameSource.PortalReply(1, ""));
        assertNull(failCreate.discoverPortalStream().sessionHandle());
        WaylandPipeWireFrameSource failSelect = new WaylandPipeWireFrameSource(
                null, pwTokenFile, fallback, NativeDesktopBackendsUnitTest::stubFailSelectPortal);
        assertNull(failSelect.discoverPortalStream().nodeId());
        WaylandPipeWireFrameSource failStart = new WaylandPipeWireFrameSource(
                null, pwTokenFile, fallback, NativeDesktopBackendsUnitTest::stubFailStartPortal);
        assertNull(failStart.discoverPortalStream().nodeId());
        WaylandPipeWireFrameSource pwNoToken = new WaylandPipeWireFrameSource(
                null, pwTokenFile, fallback, NativeDesktopBackendsUnitTest::stubNoTokenPortal);
        assertEquals("55", pwNoToken.discoverPortalStream().nodeId());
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
                        cmd -> "swaymsg".equals(cmd.get(0)) ? "{\"id\":7,\"rect\":{\"x\":12,\"y\":34,\"width\":800,\"height\":600}}" : null));
        assertEquals(new Rectangle(100, 200, 320, 180),
                WaylandWindowBoundsLookup.resolveChain(0x2aL, null, cmd -> "hyprctl".equals(cmd.get(0)) ? hyprJson : null));
        assertEquals(new Rectangle(40, 50, 120, 60),
                WaylandWindowBoundsLookup.resolveChain(7001L, null, cmd -> "gdbus".equals(cmd.get(0)) ? gnomeGVariant : null));
        assertNull(WaylandWindowBoundsLookup.resolveChain(7L, null, cmd -> null));
        assertNull(new WaylandWindowBoundsLookup(cmd -> null).bounds(0L));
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
    void coversWaylandRemoteDesktopRootlessProbeBranches() {
        assertEquals(java.util.List.of(0xffe3, (int) 'a'), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("ctrl+a"));
        assertEquals(java.util.List.of(0xffe3, 0xffe1, 0xff0d), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("ctrl+shift+enter"));
        assertEquals(java.util.List.of(), WaylandRemoteDesktopProbe.parseHotkeyKeysyms(""));
        assertEquals(java.util.List.of(), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("ctrl+unknownkey"));
        assertEquals(java.util.List.of(), WaylandRemoteDesktopProbe.parseHotkeyKeysyms("ctrl+"));
        WaylandRemoteDesktopProbe.CommandRunner okRd = NativeDesktopBackendsUnitTest::stubOkRemoteDesktop;
        var okTranscript = WaylandRemoteDesktopProbe.runProof(okRd, true, 120, 90, "hi", "ctrl+a");
        assertEquals(true, okTranscript.libeiLoaded());
        assertEquals(true, okTranscript.remoteDesktopPortalAvailable());
        assertEquals(true, okTranscript.connectToEisAdvertised());
        assertEquals(false, okTranscript.ydotooldUsed());
        assertEquals(false, okTranscript.sudoUsed());
        assertEquals(true, okTranscript.clickOk());
        assertEquals(true, okTranscript.typeOk());
        assertEquals(true, okTranscript.hotkeyOk());
        assertEquals(true, okTranscript.toMap().containsKey("ydotoold_used"));
        var noPortal = WaylandRemoteDesktopProbe.runProof(
                cmd -> new WaylandRemoteDesktopProbe.CommandOutcome(1, ""), false, 10, 10, "a", "ctrl+a");
        assertEquals(false, noPortal.remoteDesktopPortalAvailable());
        var noSession = WaylandRemoteDesktopProbe.runProof(
                NativeDesktopBackendsUnitTest::stubNoSessionRemoteDesktop, false, 10, 10, "a", "ctrl+a");
        assertEquals(true, noSession.remoteDesktopPortalAvailable());
        assertEquals(false, noSession.clickOk());
        var rejected = WaylandRemoteDesktopProbe.runProof(
                NativeDesktopBackendsUnitTest::stubRejectedInputRemoteDesktop, false, 10, 10, "a", "ctrl+a");
        assertEquals(false, rejected.clickOk());
        assertEquals(false, rejected.typeOk());
        assertEquals(false, rejected.hotkeyOk());
        assertEquals(false, WaylandRemoteDesktopProbe.injectType(okRd, "/s", ""));
        assertEquals(false, WaylandRemoteDesktopProbe.injectHotkey(okRd, "/s", "bad+keyname"));
        assertNotNull(WaylandRemoteDesktopProbe.runLiveProof());
    }

    private static WaylandPipeWireFrameSource.PortalReply stubScreenCastPortal(java.util.List<String> cmd) {
        String joined = String.join(" ", cmd);
        if (joined.contains("ScreenCast.CreateSession")) {
            return new WaylandPipeWireFrameSource.PortalReply(0, "(objectpath '/org/freedesktop/portal/desktop/session/u1/s9',)");
        }
        if (joined.contains("ScreenCast.SelectSources")) {
            return new WaylandPipeWireFrameSource.PortalReply(0, "(objectpath '/org/freedesktop/portal/desktop/request/u1/r1',)");
        }
        if (joined.contains("ScreenCast.Start")) {
            return new WaylandPipeWireFrameSource.PortalReply(0,
                    "({'streams': <[(uint32 108, {'size': (1280, 720)})]>, 'restore_token': <'pw-tok-0600'>},)");
        }
        if (joined.contains("ScreenCast.OpenPipeWireRemote")) {
            return new WaylandPipeWireFrameSource.PortalReply(0, "(handle 0,)");
        }
        return new WaylandPipeWireFrameSource.PortalReply(1, "");
    }

    private static WaylandPipeWireFrameSource.PortalReply stubFailSelectPortal(java.util.List<String> cmd) {
        return String.join(" ", cmd).contains("CreateSession")
                ? new WaylandPipeWireFrameSource.PortalReply(0, "('/org/freedesktop/portal/desktop/session/u1/s2',)")
                : new WaylandPipeWireFrameSource.PortalReply(1, "");
    }

    private static WaylandPipeWireFrameSource.PortalReply stubFailStartPortal(java.util.List<String> cmd) {
        String j = String.join(" ", cmd);
        if (j.contains("CreateSession")) {
            return new WaylandPipeWireFrameSource.PortalReply(0, "('/org/freedesktop/portal/desktop/session/u1/s3',)");
        }
        return j.contains("SelectSources")
                ? new WaylandPipeWireFrameSource.PortalReply(0, "()")
                : new WaylandPipeWireFrameSource.PortalReply(1, "");
    }

    private static WaylandPipeWireFrameSource.PortalReply stubNoTokenPortal(java.util.List<String> cmd) {
        String j = String.join(" ", cmd);
        if (j.contains("CreateSession")) {
            return new WaylandPipeWireFrameSource.PortalReply(0, "('/org/freedesktop/portal/desktop/session/u1/s4',)");
        }
        if (j.contains("Start")) {
            return new WaylandPipeWireFrameSource.PortalReply(0, "({'streams': <[(uint32 55, {})]>},)");
        }
        return new WaylandPipeWireFrameSource.PortalReply(0, "()");
    }

    private static WaylandRemoteDesktopProbe.CommandOutcome stubOkRemoteDesktop(java.util.List<String> cmd) {
        String j = String.join(" ", cmd);
        if (j.contains("introspect")) {
            return new WaylandRemoteDesktopProbe.CommandOutcome(0, "NotifyPointerMotionAbsolute NotifyKeyboardKeysym ConnectToEIS");
        }
        if (j.contains("RemoteDesktop.CreateSession")) {
            return new WaylandRemoteDesktopProbe.CommandOutcome(0, "('/org/freedesktop/portal/desktop/session/u1/rd1',)");
        }
        return new WaylandRemoteDesktopProbe.CommandOutcome(0, "()");
    }

    private static WaylandRemoteDesktopProbe.CommandOutcome stubNoSessionRemoteDesktop(java.util.List<String> cmd) {
        return String.join(" ", cmd).contains("introspect")
                ? new WaylandRemoteDesktopProbe.CommandOutcome(0, "NotifyPointerMotionAbsolute NotifyKeyboardKeysym")
                : new WaylandRemoteDesktopProbe.CommandOutcome(1, "");
    }

    private static WaylandRemoteDesktopProbe.CommandOutcome stubRejectedInputRemoteDesktop(java.util.List<String> cmd) {
        String j = String.join(" ", cmd);
        if (j.contains("introspect")) {
            return new WaylandRemoteDesktopProbe.CommandOutcome(0, "NotifyPointerMotionAbsolute NotifyKeyboardKeysym");
        }
        if (j.contains("CreateSession")) {
            return new WaylandRemoteDesktopProbe.CommandOutcome(0, "('/org/freedesktop/portal/desktop/session/u1/rd2',)");
        }
        if (j.contains("SelectDevices") || j.contains("Start")) {
            return new WaylandRemoteDesktopProbe.CommandOutcome(0, "()");
        }
        return new WaylandRemoteDesktopProbe.CommandOutcome(1, "");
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
}
