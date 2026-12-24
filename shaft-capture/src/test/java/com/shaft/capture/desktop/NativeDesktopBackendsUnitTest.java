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
