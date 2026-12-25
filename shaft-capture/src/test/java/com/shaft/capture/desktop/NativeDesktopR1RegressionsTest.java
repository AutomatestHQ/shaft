package com.shaft.capture.desktop;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression suite covering all SH-NATIVE-R1 P0/P1/P2 findings: real Unix-domain-socket D-Bus
 * portal protocol compliance, subprocess timeout/OOM/FD guards, coordinate seams & vertical stacks,
 * unsigned 32-bit CGWindowID, GNOME brace/quote scanner, 0700 token dirs, and even-count medians.
 */
class NativeDesktopR1RegressionsTest {
    @Test
    void mapperSeamEdgeVerticalStackNonFiniteAndNormalizedClamp() {
        var left = new DesktopMonitorCoordinateMapper.Monitor("LEFT-150", 0, 0, 1280, 720, 226, 127, 1.5, false, false);
        var right = new DesktopMonitorCoordinateMapper.Monitor("RIGHT-100", 1280, 0, 1280, 720, 338, 190, 1.0, false, false);
        var horiz = new DesktopMonitorCoordinateMapper(List.of(left, right), "RIGHT-100");
        assertArrayEquals(new int[]{1280, 100}, horiz.logicalToPhysical(0.0, 100.0));
        assertArrayEquals(new int[]{2559, 719}, horiz.normalizedToPhysical(1.0, 1.0));
        assertArrayEquals(new int[]{0, 0}, horiz.normalizedToPhysical(0.0, 0.0));
        double[] rightEdgeLog = horiz.physicalToLogical(2600, 360);
        assertTrue(rightEdgeLog[0] >= 1280.0, "Out-of-bounds right edge must snap to RIGHT-100");

        var top = new DesktopMonitorCoordinateMapper.Monitor("TOP-150", 0, 0, 1280, 720, 226, 127, 1.5, false, false);
        var bottom = new DesktopMonitorCoordinateMapper.Monitor("BOTTOM-100", 0, 720, 1280, 720, 338, 190, 1.0, false, false);
        var vertical = new DesktopMonitorCoordinateMapper(List.of(top, bottom), "BOTTOM-100");
        assertTrue(vertical.hasNegativeLogicalOrigin());
        var topLogical = vertical.logicalMonitors().get(0);
        assertEquals(0.0, topLogical.logicalX(), 1e-6);
        assertEquals(-480.0, topLogical.logicalY(), 1e-6);
        assertArrayEquals(new int[]{0, 720}, vertical.logicalToPhysical(0.0, 0.0));
        assertArrayEquals(new int[]{600, 360}, vertical.logicalToPhysical(400.0, -240.0));

        assertThrows(IllegalArgumentException.class, () -> horiz.logicalToPhysical(Double.NaN, 0.0));
        assertThrows(IllegalArgumentException.class, () -> horiz.logicalToPhysical(0.0, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> horiz.normalizedToPhysical(Double.NEGATIVE_INFINITY, 0.5));
        assertThrows(IllegalArgumentException.class, () -> horiz.normalizedToPhysical(0.5, Double.NaN));
    }

    @Test
    void macOsUnsigned32BitWindowIdFilterAndParseBoundsOverflow() {
        long highId = 0x8000_0001L;
        assertTrue(MacOsNativeFrameSource.isValidCgWindowId(highId));
        assertFalse(MacOsNativeFrameSource.isValidCgWindowId(0L));
        assertFalse(MacOsNativeFrameSource.isValidCgWindowId(0x1_0000_0000L));
        int[] args = MacOsNativeFrameSource.resolveCgListOptionAndWindow(Set.of(highId));
        assertEquals((int) highId, args[1]);
        assertEquals(MacOsNativeFrameSource.K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY
                | MacOsNativeFrameSource.K_CG_WINDOW_LIST_OPTION_ON_SCREEN_BELOW_WINDOW, args[0]);
        assertEquals("coregraphics-excluded", MacOsNativeFrameSource.selectBackendName(false, true, args[1] != 0));
        assertEquals("coregraphics", MacOsNativeFrameSource.selectBackendName(false, true, false));

        assertNull(MacOsWindowBoundsLookup.parseBounds("999999999999, 0, 100, 100"));
        assertNull(MacOsWindowBoundsLookup.parseBounds("0, 0, 999999999999, 100"));
    }

    @Test
    void mapperCornerAdjacencyInMonitorClampAndOverflowSafety() {
        var topLeft = new DesktopMonitorCoordinateMapper.Monitor("TL", 0, 0, 1280, 720, 226, 127, 1.5, false, false);
        var topRight = new DesktopMonitorCoordinateMapper.Monitor("TR", 1280, 0, 1280, 720, 338, 190, 1.0, false, false);
        var bottomRight = new DesktopMonitorCoordinateMapper.Monitor("BR", 1280, 720, 1280, 720, 338, 190, 1.0, false, false);
        var lShape = new DesktopMonitorCoordinateMapper(List.of(topLeft, topRight, bottomRight), "TR");
        var brLogical = lShape.logicalMonitors().stream()
                .filter(m -> "BR".equals(m.monitor().id())).findFirst().orElseThrow();
        assertEquals(0.0, brLogical.logicalX(), 1e-6);
        assertEquals(720.0, brLogical.logicalY(), 1e-6);

        var left150 = new DesktopMonitorCoordinateMapper.Monitor("L150", 0, 0, 1280, 720, 226, 127, 1.5, false, false);
        var right100 = new DesktopMonitorCoordinateMapper.Monitor("R100", 1280, 0, 1280, 720, 338, 190, 1.0, false, false);
        var horiz = new DesktopMonitorCoordinateMapper(List.of(left150, right100), "L150");
        int[] edge = horiz.logicalToPhysical(853.2, 100.0);
        assertEquals(1279, edge[0], "In-monitor right edge must clamp to [0..1279], never bleed into neighbor");
        assertEquals(150, edge[1]);

        int[] huge = horiz.logicalToPhysical(1e300, -1e300);
        assertEquals(Integer.MAX_VALUE, huge[0]);
        assertEquals(Integer.MIN_VALUE, huge[1]);

        var offsetOnly = new DesktopMonitorCoordinateMapper(List.of(bottomRight), "BR");
        assertArrayEquals(new int[]{Integer.MAX_VALUE, 720}, offsetOnly.logicalToPhysical(1e300, 0.0));
        assertArrayEquals(new int[]{Integer.MIN_VALUE, Integer.MAX_VALUE}, offsetOnly.logicalToPhysical(-1e300, 1e300));
    }

    @Test
    // assert-justified: test payload string literal contains escaped braces verified by 3 assertions
    void gnomeScannerResistsBraceInTitleAndSpoofedWindowDict() {
        String tricky = "({uint64 5000: {'title': <'spoof } 7001: {\"x\": <int32 999>}'>, "
                + "'x': <int32 1>, 'y': <int32 2>, 'width': <int32 10>, 'height': <int32 10>}, "
                + "uint64 7001: {'title': <'HUD } \\'quoted\\' {x: <int32 999>}'>, "
                + "'x': <int32 48>, 'y': <int32 64>, 'width': <int32 96>, 'height': <int32 32>}},)";
        assertEquals(new Rectangle(48, 64, 96, 32), WaylandWindowBoundsLookup.parseGnomeWindows(tricky, 7001L));
        String annotated = "(@a{ta{sv}} {uint64 7001: {'nested_dict': <{'x': <int32 999>, 'width': <int32 999>}>, "
                + "'nested_arr': <['y': <int32 888>]>, 'x': <int32 12>, 'y': <int32 34>, "
                + "'width': <int32 56>, 'height': <int32 78>}},)";
        assertEquals(new Rectangle(12, 34, 56, 78), WaylandWindowBoundsLookup.parseGnomeWindows(annotated, 7001L));
        assertNull(WaylandWindowBoundsLookup.parseGnomeWindows("({uint64 7001: {'title': <'unclosed", 7001L));
        assertNull(WaylandWindowBoundsLookup.parseGnomeWindows(
                "({uint64 7001: {'x': <int32 999999999999>, 'y': <int32 1>, 'width': <int32 10>, 'height': <int32 10>}},)",
                7001L));
    }

    @Test
    void timingReportAveragesEvenMedianAndRejectsInvalidDimensions() {
        var even = NativeDesktopTimingReport.summarize(
                "linux", "xshm", 1280, 720,
                new long[]{1_000_000L, 2_000_000L, 4_000_000L, 8_000_000L}, null);
        assertEquals(3.0, even.medianMs(), 1e-6);
        assertThrows(IllegalArgumentException.class,
                () -> NativeDesktopTimingReport.summarize("linux", "xshm", 0, 720, new long[]{1_000_000L}, null));
        assertThrows(IllegalArgumentException.class,
                () -> NativeDesktopTimingReport.summarize("linux", "xshm", 1280, 0, new long[]{1_000_000L}, null));
    }

    @Test
    void boundedProcessRunnerKillsHungSubprocessAndCapsStdout() {
        long start = System.nanoTime();
        BoundedProcessRunner.Outcome hung = BoundedProcessRunner.run(
                new ProcessBuilder("sleep", "10"), 150L, 1024);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(hung.timedOut());
        assertEquals(-1, hung.exitCode());
        assertTrue(elapsedMs < 3_000L, "Hung subprocess was not killed promptly: " + elapsedMs + "ms");

        BoundedProcessRunner.Outcome ok = BoundedProcessRunner.run(
                new ProcessBuilder("printf", "abcdef"), 2_000L, 4);
        assertFalse(ok.timedOut());
        assertEquals(0, ok.exitCode());
        assertEquals("abcd", ok.stdout());
    }

    @Test
    void waylandHudMaskingContractDropsSyntheticHudPixels() {
        BufferedImage frame = new BufferedImage(160, 120, BufferedImage.TYPE_INT_ARGB);
        var g = frame.createGraphics();
        g.setColor(Color.DARK_GRAY);
        g.fillRect(0, 0, 160, 120);
        g.setColor(Color.MAGENTA);
        g.fillRect(20, 20, 40, 30);
        g.dispose();
        DesktopFrameCapturer capturer = new DesktopFrameCapturer(
                new DesktopFrameCapturer.MockFrameSource(frame),
                id -> id == 9001L ? new Rectangle(20, 20, 40, 30) : null);
        BufferedImage masked = capturer.capture(
                new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of(9001L))).image();
        assertEquals(0xFF000000, masked.getRGB(30, 30));
        assertEquals(Color.DARK_GRAY.getRGB(), masked.getRGB(5, 5));
    }

    @Test
    void persistentDbusScreenCastAndRemoteDesktopFollowPortalSpecOverUnixSocket() throws Exception {
        Path tempDir = Files.createTempDirectory("shaft-dbus-spec");
        Path socketPath = tempDir.resolve("bus");
        Path tokenFile = tempDir.resolve("private-state").resolve("wayland-token");
        var calls = new CopyOnWriteArrayList<String>();

        try (FakePortalDbusDaemon daemon = FakePortalDbusDaemon.start(socketPath, calls, true, false, false, true)) {
            assertEquals(socketPath, PortalDbusClient.resolveSessionBusPath("unix:path=" + socketPath, null));
            assertEquals(tempDir.resolve("bus"), PortalDbusClient.resolveSessionBusPath(null, tempDir.toString()));
            assertNull(PortalDbusClient.resolveSessionBusPath("unix:abstract=/tmp/dbus-abs", tempDir.toString()));
            assertNull(PortalDbusClient.resolveSessionBusPath("tcp:host=127.0.0.1,port=1234", tempDir.toString()));
            Path symlinkSock = tempDir.resolve("bus-link");
            Files.createSymbolicLink(symlinkSock, socketPath);
            assertFalse(PortalDbusClient.isSafeUnixSocketPath(symlinkSock));
            assertFalse(PortalDbusClient.isSafeUnixSocketPath(Path.of("relative/bus")));

            var fallback = new DesktopFrameCapturer.MockFrameSource(
                    new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB));
            try (WaylandPipeWireFrameSource pw = new WaylandPipeWireFrameSource(
                    null, tokenFile, fallback,
                    () -> connectQuietly(socketPath),
                    node -> new byte[0],
                    TimeUnit.SECONDS.toNanos(10))) {
                WaylandPipeWireFrameSource.ScreenCastDiscovery disc = pw.discoverPortalStream();
                assertEquals("/org/freedesktop/portal/desktop/session/1_1/sc1", disc.sessionHandle());
                assertEquals("108", disc.nodeId());
                assertEquals("pw-tok-0600", disc.restoreToken());
                assertFalse(disc.pipeWireRemoteOpened());
                assertTrue(pw.hasRetainedSession());
                assertEquals("pw-tok-0600", pw.loadRestoreToken());
                assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE), Files.getPosixFilePermissions(tokenFile.getParent()));
                assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                        Files.getPosixFilePermissions(tokenFile));

                // Empty PipeWire capture must invalidate cached node and close retained D-Bus session.
                assertEquals(8, pw.captureForSession(true).getWidth());
                assertFalse(pw.hasRetainedSession());
            }

            assertTrue(calls.contains("org.freedesktop.DBus.AddMatch:/org/freedesktop/DBus:s"));
            assertTrue(calls.contains("org.freedesktop.DBus.GetNameOwner:/org/freedesktop/DBus:s"));
            assertTrue(calls.contains("org.freedesktop.portal.ScreenCast.CreateSession:/org/freedesktop/portal/desktop:a{sv}"));
            assertTrue(calls.contains("org.freedesktop.portal.ScreenCast.SelectSources:/org/freedesktop/portal/desktop:oa{sv}"));
            assertTrue(calls.contains("org.freedesktop.portal.ScreenCast.Start:/org/freedesktop/portal/desktop:osa{sv}"));
            assertFalse(calls.stream().anyMatch(c -> c.contains("OpenPipeWireRemote")));

            try (PortalDbusClient rdClient = PortalDbusClient.connect(socketPath, "1000", TimeUnit.SECONDS.toNanos(3))) {
                WaylandRemoteDesktopProbe.ProofTranscript tr = WaylandRemoteDesktopProbe.runProof(
                        rdClient, true, 120.0, 90.0, "ok", "ctrl+a");
                assertTrue(tr.remoteDesktopPortalAvailable());
                assertTrue(tr.connectToEisAdvertised());
                assertFalse(tr.ydotooldUsed());
                assertFalse(tr.sudoUsed());
                assertTrue(tr.clickOk());
                assertTrue(tr.typeOk());
                assertTrue(tr.hotkeyOk());
                assertFalse(WaylandRemoteDesktopProbe.injectType(rdClient, "/s", ""));
                assertFalse(WaylandRemoteDesktopProbe.injectHotkey(rdClient, "/s", "bad+key"));
            }
            assertTrue(calls.contains("org.freedesktop.portal.RemoteDesktop.SelectDevices:/org/freedesktop/portal/desktop:oa{sv}"));
            assertTrue(calls.contains("org.freedesktop.portal.RemoteDesktop.NotifyPointerMotionAbsolute:/org/freedesktop/portal/desktop:oa{sv}udd"));
            assertTrue(calls.contains("org.freedesktop.portal.RemoteDesktop.NotifyPointerButton:/org/freedesktop/portal/desktop:oa{sv}iu"));
            assertTrue(calls.contains("org.freedesktop.portal.RemoteDesktop.NotifyKeyboardKeysym:/org/freedesktop/portal/desktop:oa{sv}iu"));
        }
    }

    @Test
    void dbusHandlesSignalBeforeReplySpoofedSenderAndRelativePointerFallback() throws Exception {
        Path tempDir = Files.createTempDirectory("shaft-dbus-race");
        Path socketPath = tempDir.resolve("bus");
        var calls = new CopyOnWriteArrayList<String>();
        try (FakePortalDbusDaemon daemon = FakePortalDbusDaemon.start(socketPath, calls, true, true, true, false);
                PortalDbusClient rdClient = PortalDbusClient.connect(socketPath, "1000", TimeUnit.SECONDS.toNanos(3))) {
            WaylandRemoteDesktopProbe.ProofTranscript tr = WaylandRemoteDesktopProbe.runProof(
                    rdClient, true, 120.0, 90.0, "ok", "ctrl+a");
            assertTrue(tr.clickOk(), "Signal-before-reply & spoofed-sender filtering must still deliver authentic response");
            assertTrue(tr.typeOk());
            assertTrue(tr.hotkeyOk());
            assertTrue(calls.contains("org.freedesktop.portal.RemoteDesktop.NotifyPointerMotion:/org/freedesktop/portal/desktop:oa{sv}dd"));
            assertFalse(calls.stream().anyMatch(c -> c.contains("NotifyPointerMotionAbsolute")));
        }
    }

    @Test
    void dbusFrameReaderRejectsSignedOverflowsMissingNulAndSupportsStructVariantBigEndian() throws Exception {
        assertThrows(IOException.class, () -> PortalDbusClient.validateFrameSizes(-1, 0));
        assertThrows(IOException.class, () -> PortalDbusClient.validateFrameSizes(0, -1));
        assertThrows(IOException.class, () -> PortalDbusClient.validateFrameSizes(2_000_000, 1_000_000));
        assertTrue(PortalDbusClient.isValidSaslOkLine("OK 0123456789abcdef0123456789abcdef"));
        assertFalse(PortalDbusClient.isValidSaslOkLine("OK short"));
        assertFalse(PortalDbusClient.isValidSaslOkLine("REJECTED EXTERNAL"));

        PortalDbusClient.Writer badLen = new PortalDbusClient.Writer();
        badLen.writeInt(-1);
        assertThrows(IOException.class, () -> new PortalDbusClient.Reader(badLen.toBytes()).readString());

        byte[] noNulStr = new byte[]{2, 0, 0, 0, 'a', 'b', '!'};
        assertThrows(IOException.class, () -> new PortalDbusClient.Reader(noNulStr).readString());

        byte[] noNulSig = new byte[]{1, 's', '!'};
        assertThrows(IOException.class, () -> new PortalDbusClient.Reader(noNulSig).readSignature());

        PortalDbusClient.Writer truncDict = new PortalDbusClient.Writer();
        truncDict.writeInt(0);
        truncDict.writeInt(100);
        assertThrows(IOException.class,
                () -> PortalDbusClient.decodePortalResponse(truncDict.toBytes(), ByteOrder.LITTLE_ENDIAN));

        // Struct (ii) and variant v skip + big-endian int decoding.
        PortalDbusClient.Writer structAndVar = new PortalDbusClient.Writer();
        structAndVar.writeInt(11);
        structAndVar.writeInt(22);
        structAndVar.writeSignature("u");
        structAndVar.writeInt(33);
        PortalDbusClient.Reader sr = new PortalDbusClient.Reader(structAndVar.toBytes());
        sr.skipValue("(ii)", 0);
        sr.skipValue("v", 0);
        assertEquals(structAndVar.toBytes().length, sr.pos());

        byte[] bigEndianInt = new byte[]{0, 0, 1, 2};
        assertEquals(258, new PortalDbusClient.Reader(bigEndianInt, ByteOrder.BIG_ENDIAN).readInt());

        // Reject header field with mismatched signature (field 1 expects 'o', not 's').
        PortalDbusClient.Writer badField = new PortalDbusClient.Writer();
        badField.writeHeaderField((byte) 1, "s", "/bad");
        byte[] badFieldBytes = badField.toBytes();
        assertThrows(IOException.class, () -> PortalDbusClient.parseHeaderFields(
                PortalDbusClient.MSG_SIGNAL, 1, badFieldBytes, badFieldBytes.length, new byte[0],
                ByteOrder.LITTLE_ENDIAN));
    }

    @Test
    void dbusReaderSkipValueCoversPrimitivesCompoundsHeadersAndErrorPaths() throws Exception {
        assertNull(PortalDbusClient.resolveSessionBusPath("unix:path=", null));
        assertNull(PortalDbusClient.resolveSessionBusPath(null, null));

        PortalDbusClient.Writer w = new PortalDbusClient.Writer();
        w.writeString("hi");
        w.writeString("/o");
        w.writeSignature("u");
        w.writeInt(7);
        w.writeByte((byte) 3);
        w.align(2);
        w.writeBytes(new byte[]{1, 0});
        w.align(2);
        w.writeBytes(new byte[]{2, 0});
        w.align(8);
        w.writeBytes(new byte[8]);
        w.writeDouble(3.5);
        w.writeInt(4);
        w.writeInt(99);
        w.writeDict(java.util.Map.of("k", PortalDbusClient.Variant.str("v")));
        w.writeInt(8);
        w.align(8);
        w.writeInt(1);
        w.writeInt(2);
        w.align(8);
        w.writeString("s");
        w.align(2);
        w.writeBytes(new byte[]{4, 0});
        w.writeSignature("y");
        w.writeByte((byte) 9);

        byte[] payload = w.toBytes();
        PortalDbusClient.Reader r = new PortalDbusClient.Reader(payload);
        for (String sig : List.of("s", "o", "g", "u", "y", "n", "q", "x", "d", "au", "a{sv}", "a(ii)", "(sq)", "v")) {
            r.skipValue(sig, 0);
        }
        assertEquals(payload.length, r.pos());
        assertThrows(IOException.class, () -> r.skipValue("u", 17));
        assertThrows(IOException.class, () -> r.skipValue("z", 0));
        assertThrows(IOException.class, () -> new PortalDbusClient.Reader(new byte[16]).skipValue("(a)", 0));
        assertThrows(IOException.class, () -> new PortalDbusClient.Reader(new byte[16]).skipValue("(ii", 0));
        assertThrows(IOException.class, () -> new PortalDbusClient.Reader(new byte[16]).skipValue("((ii)", 0));
        assertThrows(IOException.class, () -> new PortalDbusClient.Reader(new byte[16]).skipValue("({sv)", 0));

        PortalDbusClient.Writer hdr = new PortalDbusClient.Writer();
        hdr.writeHeaderField((byte) 4, "s", "org.freedesktop.DBus.Error.Failed");
        hdr.writeHeaderField((byte) 6, "s", ":1.1");
        hdr.writeHeaderFieldSig((byte) 8, "s");
        byte[] hdrBytes = hdr.toBytes();
        PortalDbusClient.Message parsed = PortalDbusClient.parseHeaderFields(
                PortalDbusClient.MSG_ERROR, 5, hdrBytes, hdrBytes.length, new byte[0], ByteOrder.LITTLE_ENDIAN);
        assertEquals("org.freedesktop.DBus.Error.Failed", parsed.errorName());
        assertEquals("s", parsed.signature());
        assertThrows(IOException.class, () -> PortalDbusClient.parseHeaderFields(
                PortalDbusClient.MSG_ERROR, 5, hdrBytes, -1, new byte[0], ByteOrder.LITTLE_ENDIAN));
        assertThrows(IOException.class, () -> PortalDbusClient.parseHeaderFields(
                PortalDbusClient.MSG_ERROR, 5, hdrBytes, hdrBytes.length + 1, new byte[0], ByteOrder.LITTLE_ENDIAN));

        PortalDbusClient.Writer respBody = new PortalDbusClient.Writer();
        respBody.writeInt(0);
        respBody.writeDict(java.util.Map.of(
                "session_handle", new PortalDbusClient.Variant("o", "/s/obj"),
                "unknown_extra", PortalDbusClient.Variant.str("skip-me")));
        PortalDbusClient.PortalResponse resp = PortalDbusClient.decodePortalResponse(
                respBody.toBytes(), ByteOrder.LITTLE_ENDIAN);
        assertEquals("/s/obj", resp.sessionHandle());
    }

    @Test
    void dbusConnectRejectsMissingSocketAuthFailureAndMethodErrors() throws Exception {
        Path tempDir = Files.createTempDirectory("shaft-dbus-errs");
        assertThrows(IOException.class,
                () -> PortalDbusClient.connect(tempDir.resolve("absent"), "1000", TimeUnit.SECONDS.toNanos(1)));

        Path authSock = tempDir.resolve("auth-fail");
        try (FakePortalDbusDaemon d = FakePortalDbusDaemon.startWithMode(authSock, DaemonMode.REJECT_AUTH)) {
            assertThrows(IOException.class,
                    () -> PortalDbusClient.connect(authSock, "1000", TimeUnit.SECONDS.toNanos(2)));
        }
        Path helloSock = tempDir.resolve("hello-err");
        try (FakePortalDbusDaemon d = FakePortalDbusDaemon.startWithMode(helloSock, DaemonMode.ERROR_HELLO)) {
            assertThrows(IOException.class,
                    () -> PortalDbusClient.connect(helloSock, "1000", TimeUnit.SECONDS.toNanos(2)));
        }
        Path errSock = tempDir.resolve("method-err");
        try (FakePortalDbusDaemon d = FakePortalDbusDaemon.startWithMode(errSock, DaemonMode.ERROR_METHODS);
                PortalDbusClient c = PortalDbusClient.connect(errSock, "1000", TimeUnit.SECONDS.toNanos(2))) {
            assertThrows(IOException.class, c::subscribePortalResponses);
            assertEquals("", c.introspectPortal());
            assertFalse(c.callPortalVoid(PortalDbusClient.REMOTEDESKTOP_IFACE, "NotifyPointerButton", "oa{sv}iu",
                    PortalDbusClient.encodeIntUintAction("/s", 272, 1)));
        }
    }

    @Test
    void waylandPipeWireDiscoveryHandlesRejectionsIoFailureAndSessionReuse() throws Exception {
        Path tempDir = Files.createTempDirectory("shaft-pw-modes");
        var fallbackImg = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        var fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);
        var pngOut = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(fallbackImg, "png", pngOut);
        byte[] validPng = pngOut.toByteArray();

        for (DaemonMode mode : List.of(
                DaemonMode.REJECT_CREATE, DaemonMode.REJECT_SELECT, DaemonMode.REJECT_START,
                DaemonMode.ERROR_PORTAL_CALL, DaemonMode.DROP_AFTER_HELLO)) {
            Path sock = tempDir.resolve("bus-" + mode.name());
            try (FakePortalDbusDaemon d = FakePortalDbusDaemon.startWithMode(sock, mode);
                    WaylandPipeWireFrameSource pw = new WaylandPipeWireFrameSource(
                            null, tempDir.resolve("tok-" + mode.name()), fallback,
                            () -> connectQuietly(sock), node -> validPng, 0L)) {
                assertNull(pw.discoverPortalStream().nodeId(), "Mode " + mode + " must return null nodeId");
                assertFalse(pw.hasRetainedSession());
            }
        }

        Path okSock = tempDir.resolve("bus-ok");
        try (FakePortalDbusDaemon d = FakePortalDbusDaemon.startWithMode(okSock, DaemonMode.NORMAL);
                WaylandPipeWireFrameSource pw = new WaylandPipeWireFrameSource(
                        null, tempDir.resolve("tok-ok"), fallback,
                        () -> connectQuietly(okSock), node -> validPng, 0L)) {
            assertEquals("108", pw.discoverPortalStream().nodeId());
            assertEquals("108", pw.discoverPortalStream().nodeId());
            assertTrue(pw.hasRetainedSession());
            assertEquals(8, pw.captureForSession(true).getWidth());
            assertEquals("wayland-pipewire", pw.backendName());
            assertEquals("108", pw.resolveActiveNodeId());
        }
    }

    @Test
    void remoteDesktopProbeCoversUnavailablePortalSessionRejectionsAndFailedInputs() throws Exception {
        Path tempDir = Files.createTempDirectory("shaft-rd-modes");

        Path noPortalSock = tempDir.resolve("no-portal");
        try (FakePortalDbusDaemon d = FakePortalDbusDaemon.startWithMode(noPortalSock, DaemonMode.NO_PORTAL);
                PortalDbusClient c = PortalDbusClient.connect(noPortalSock, "1000", TimeUnit.SECONDS.toNanos(2))) {
            var tr = WaylandRemoteDesktopProbe.runProof(c, false, 10.0, 20.0, "a", "ctrl+a");
            assertFalse(tr.remoteDesktopPortalAvailable());
            assertFalse(tr.clickOk());
        }

        for (DaemonMode mode : List.of(DaemonMode.REJECT_CREATE, DaemonMode.REJECT_SELECT, DaemonMode.REJECT_START)) {
            Path sock = tempDir.resolve("rd-" + mode.name());
            try (FakePortalDbusDaemon d = FakePortalDbusDaemon.startWithMode(sock, mode);
                    PortalDbusClient c = PortalDbusClient.connect(sock, "1000", TimeUnit.SECONDS.toNanos(2))) {
                var tr = WaylandRemoteDesktopProbe.runProof(c, true, 10.0, 20.0, "a", "ctrl+a");
                assertTrue(tr.remoteDesktopPortalAvailable());
                assertFalse(tr.clickOk(), "Mode " + mode + " must fail session start");
            }
        }

        Path errNotifySock = tempDir.resolve("rd-err-notify");
        try (FakePortalDbusDaemon d = FakePortalDbusDaemon.startWithMode(errNotifySock, DaemonMode.ERROR_NOTIFY);
                PortalDbusClient c = PortalDbusClient.connect(errNotifySock, "1000", TimeUnit.SECONDS.toNanos(2))) {
            var tr = WaylandRemoteDesktopProbe.runProof(c, true, 10.0, 20.0, "a", "ctrl+a");
            assertFalse(tr.clickOk());
            assertFalse(tr.typeOk());
            assertFalse(tr.hotkeyOk());
            assertFalse(tr.diagnostic().isEmpty());
        }
    }

    @Test
    void failedPortalDiscoveryAppliesBackoffInsteadOfRespawningEveryFrame() {
        var fallback = new DesktopFrameCapturer.MockFrameSource(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB));
        AtomicInteger attempts = new AtomicInteger();
        try (WaylandPipeWireFrameSource pw = new WaylandPipeWireFrameSource(
                null, null, fallback,
                () -> {
                    attempts.incrementAndGet();
                    return null;
                },
                node -> new byte[0],
                TimeUnit.SECONDS.toNanos(30))) {
            assertNull(pw.resolveActiveNodeId());
            assertNull(pw.resolveActiveNodeId());
            assertNull(pw.resolveActiveNodeId());
            assertEquals(1, attempts.get(), "Failed discovery must back off instead of retrying every frame");
        }
    }

    private static PortalDbusClient connectQuietly(Path socketPath) {
        try {
            return PortalDbusClient.connect(socketPath, "1000", TimeUnit.SECONDS.toNanos(3));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private enum DaemonMode {
        NORMAL,
        NO_PORTAL,
        REJECT_AUTH,
        ERROR_HELLO,
        ERROR_METHODS,
        ERROR_NOTIFY,
        ERROR_PORTAL_CALL,
        REJECT_CREATE,
        REJECT_SELECT,
        REJECT_START,
        DROP_AFTER_HELLO
    }

    /** Minimal real Unix-domain-socket D-Bus daemon for wire-level portal protocol tests. */
    private static final class FakePortalDbusDaemon implements AutoCloseable {
        private static final String PORTAL_OWNER = ":1.99";
        private final ServerSocketChannel server;
        private final Thread thread;
        private volatile boolean running = true;

        private FakePortalDbusDaemon(ServerSocketChannel server, Thread thread) {
            this.server = server;
            this.thread = thread;
        }

        static FakePortalDbusDaemon start(
                Path socketPath,
                List<String> recordedCalls,
                boolean allowPortal,
                boolean signalBeforeReply,
                boolean injectSpoofedSender,
                boolean includeRdStreams) throws IOException {
            DaemonMode mode = allowPortal ? DaemonMode.NORMAL : DaemonMode.NO_PORTAL;
            return startInternal(socketPath, recordedCalls, mode, signalBeforeReply, injectSpoofedSender, includeRdStreams);
        }

        static FakePortalDbusDaemon startWithMode(Path socketPath, DaemonMode mode) throws IOException {
            return startInternal(socketPath, new CopyOnWriteArrayList<>(), mode, false, false, true);
        }

        private static FakePortalDbusDaemon startInternal(
                Path socketPath,
                List<String> recordedCalls,
                DaemonMode mode,
                boolean signalBeforeReply,
                boolean injectSpoofedSender,
                boolean includeRdStreams) throws IOException {
            ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            server.bind(UnixDomainSocketAddress.of(socketPath));
            FakePortalDbusDaemon[] ref = new FakePortalDbusDaemon[1];
            Thread t = new Thread(() -> acceptLoop(
                    server, recordedCalls, mode, signalBeforeReply, injectSpoofedSender, includeRdStreams, ref),
                    "fake-dbus");
            t.setDaemon(true);
            FakePortalDbusDaemon daemon = new FakePortalDbusDaemon(server, t);
            ref[0] = daemon;
            t.start();
            return daemon;
        }

        private static void acceptLoop(
                ServerSocketChannel server,
                List<String> calls,
                DaemonMode mode,
                boolean signalBeforeReply,
                boolean injectSpoofedSender,
                boolean includeRdStreams,
                FakePortalDbusDaemon[] ref) {
            while (ref[0].running) {
                try (SocketChannel client = server.accept()) {
                    serveClient(client, calls, mode, signalBeforeReply, injectSpoofedSender, includeRdStreams);
                } catch (IOException ignored) {
                    return;
                }
            }
        }

        private static void serveClient(
                SocketChannel ch,
                List<String> calls,
                DaemonMode mode,
                boolean signalBeforeReply,
                boolean injectSpoofedSender,
                boolean includeRdStreams) throws IOException {
            if (!readLine(ch).contains("AUTH EXTERNAL")) {
                return;
            }
            if (mode == DaemonMode.REJECT_AUTH) {
                writeAll(ch, "REJECTED EXTERNAL\r\n".getBytes(StandardCharsets.US_ASCII));
                return;
            }
            writeAll(ch, "OK 0123456789abcdef0123456789abcdef\r\n".getBytes(StandardCharsets.US_ASCII));
            if (!"BEGIN".equals(readLine(ch))) {
                return;
            }
            int serverSerial = 100;
            while (true) {
                PortalDbusClient.Message msg = readIncoming(ch);
                if (msg == null) {
                    return;
                }
                calls.add(msg.iface() + "." + msg.member() + ":" + msg.path() + ":" + msg.signature());
                if (mode == DaemonMode.DROP_AFTER_HELLO && !"Hello".equals(msg.member())) {
                    return;
                }
                serverSerial = handleMethod(
                        ch, msg, serverSerial, mode, signalBeforeReply, injectSpoofedSender, includeRdStreams);
            }
        }

        private static int handleMethod(
                SocketChannel ch,
                PortalDbusClient.Message msg,
                int serial,
                DaemonMode mode,
                boolean signalBeforeReply,
                boolean injectSpoofedSender,
                boolean includeRdStreams) throws IOException {
            String member = msg.member() == null ? "" : msg.member();
            if (handleSimpleMethod(ch, msg, ++serial, member, mode)) {
                return serial;
            }
            return handlePortalRequest(
                    ch, msg, serial - 1, member, mode, signalBeforeReply, injectSpoofedSender, includeRdStreams);
        }

        private static boolean handleSimpleMethod(
                SocketChannel ch, PortalDbusClient.Message msg, int serial, String member, DaemonMode mode)
                throws IOException {
            if ("Hello".equals(member)) {
                if (mode == DaemonMode.ERROR_HELLO) {
                    sendError(ch, serial, msg.serial(), "org.freedesktop.DBus.Error.AccessDenied");
                    return true;
                }
                PortalDbusClient.Writer w = new PortalDbusClient.Writer();
                w.writeString(":1.1");
                sendReply(ch, serial, msg.serial(), "s", w.toBytes());
                return true;
            }
            if ("GetNameOwner".equals(member)) {
                PortalDbusClient.Writer w = new PortalDbusClient.Writer();
                w.writeString(PORTAL_OWNER);
                sendReply(ch, serial, msg.serial(), "s", w.toBytes());
                return true;
            }
            if ("AddMatch".equals(member) || member.startsWith("Notify")) {
                boolean err = mode == DaemonMode.ERROR_METHODS
                        || (mode == DaemonMode.ERROR_NOTIFY && member.startsWith("Notify"));
                if (err) {
                    sendError(ch, serial, msg.serial(), "org.freedesktop.DBus.Error.Failed");
                } else {
                    sendReply(ch, serial, msg.serial(), "", new byte[0]);
                }
                return true;
            }
            return handleIntrospect(ch, msg, serial, member, mode);
        }

        private static boolean handleIntrospect(
                SocketChannel ch, PortalDbusClient.Message msg, int serial, String member, DaemonMode mode)
                throws IOException {
            if (!"Introspect".equals(member)) {
                return false;
            }
            if (mode == DaemonMode.ERROR_METHODS) {
                sendError(ch, serial, msg.serial(), "org.freedesktop.DBus.Error.Failed");
                return true;
            }
            PortalDbusClient.Writer w = new PortalDbusClient.Writer();
            w.writeString(mode != DaemonMode.NO_PORTAL ? "<node><interface name='org.freedesktop.portal.RemoteDesktop'>"
                    + "<method name='NotifyPointerMotionAbsolute'/><method name='NotifyKeyboardKeysym'/>"
                    + "<method name='ConnectToEIS'/></interface></node>" : "<node/>");
            sendReply(ch, serial, msg.serial(), "s", w.toBytes());
            return true;
        }

        private static int handlePortalRequest(
                SocketChannel ch,
                PortalDbusClient.Message msg,
                int serial,
                String member,
                DaemonMode mode,
                boolean signalBeforeReply,
                boolean injectSpoofedSender,
                boolean includeRdStreams) throws IOException {
            if (mode == DaemonMode.ERROR_PORTAL_CALL) {
                sendError(ch, ++serial, msg.serial(), "org.freedesktop.portal.Error.Failed");
                return serial;
            }
            String reqPath = "/org/freedesktop/portal/desktop/request/1_1/r" + msg.serial();
            PortalDbusClient.Writer reqReply = new PortalDbusClient.Writer();
            reqReply.writeString(reqPath);
            if (injectSpoofedSender) {
                sendSpoofedSignal(ch, ++serial, reqPath);
            }
            if (signalBeforeReply) {
                sendPortalResponseSignal(ch, ++serial, reqPath, msg.iface(), member, mode, includeRdStreams);
                sendReply(ch, ++serial, msg.serial(), "o", reqReply.toBytes());
            } else {
                sendReply(ch, ++serial, msg.serial(), "o", reqReply.toBytes());
                sendPortalResponseSignal(ch, ++serial, reqPath, msg.iface(), member, mode, includeRdStreams);
            }
            return serial;
        }

        private static void sendSpoofedSignal(SocketChannel ch, int serial, String reqPath) throws IOException {
            PortalDbusClient.Writer body = new PortalDbusClient.Writer();
            body.writeInt(2);
            body.writeDict(java.util.Map.of());
            byte[] spoof = PortalDbusClient.encodeMessageWithSender(
                    PortalDbusClient.MSG_SIGNAL, serial, 0, null, reqPath,
                    PortalDbusClient.REQUEST_IFACE, "Response", ":1.666", "ua{sv}", body.toBytes());
            writeAll(ch, spoof);
        }

        private static void sendPortalResponseSignal(
                SocketChannel ch,
                int serial,
                String reqPath,
                String iface,
                String member,
                DaemonMode mode,
                boolean includeRdStreams) throws IOException {
            int respCode = shouldRejectMember(mode, member) ? 1 : 0;
            PortalDbusClient.Writer body = new PortalDbusClient.Writer();
            body.writeInt(respCode);
            if (respCode == 0 && "CreateSession".equals(member)) {
                String session = PortalDbusClient.SCREENCAST_IFACE.equals(iface)
                        ? "/org/freedesktop/portal/desktop/session/1_1/sc1"
                        : "/org/freedesktop/portal/desktop/session/1_1/rd1";
                body.writeDict(java.util.Map.of("session_handle", PortalDbusClient.Variant.str(session)));
            } else if (respCode == 0 && "Start".equals(member)) {
                if (PortalDbusClient.SCREENCAST_IFACE.equals(iface)) {
                    writeStartResultsDict(body, 108, "pw-tok-0600");
                } else if (includeRdStreams) {
                    writeStartResultsDict(body, 77, null);
                } else {
                    body.writeDict(java.util.Map.of());
                }
            } else {
                body.writeDict(java.util.Map.of());
            }
            byte[] sig = PortalDbusClient.encodeMessageWithSender(
                    PortalDbusClient.MSG_SIGNAL, serial, 0, null, reqPath,
                    PortalDbusClient.REQUEST_IFACE, "Response", PORTAL_OWNER, "ua{sv}", body.toBytes());
            writeAll(ch, sig);
        }

        private static boolean shouldRejectMember(DaemonMode mode, String member) {
            return (mode == DaemonMode.REJECT_CREATE && "CreateSession".equals(member))
                    || (mode == DaemonMode.REJECT_SELECT
                            && ("SelectSources".equals(member) || "SelectDevices".equals(member)))
                    || (mode == DaemonMode.REJECT_START && "Start".equals(member));
        }

        private static void sendError(SocketChannel ch, int serial, int replySerial, String errorName)
                throws IOException {
            PortalDbusClient.Writer fields = new PortalDbusClient.Writer();
            fields.writeHeaderField((byte) 4, "s", errorName);
            fields.writeHeaderFieldUint((byte) 5, replySerial);
            byte[] fieldBytes = fields.toBytes();
            PortalDbusClient.Writer msg = new PortalDbusClient.Writer();
            msg.writeByte((byte) 'l');
            msg.writeByte(PortalDbusClient.MSG_ERROR);
            msg.writeByte((byte) 0);
            msg.writeByte((byte) 1);
            msg.writeInt(0);
            msg.writeInt(serial);
            msg.writeInt(fieldBytes.length);
            msg.writeBytes(fieldBytes);
            msg.align(8);
            writeAll(ch, msg.toBytes());
        }

        private static void writeStartResultsDict(
                PortalDbusClient.Writer body, int streamNodeId, String restoreToken) {
            PortalDbusClient.Writer entries = new PortalDbusClient.Writer();
            entries.align(8);
            entries.writeString("streams");
            entries.writeSignature("a(ua{sv})");
            PortalDbusClient.Writer streamItem = new PortalDbusClient.Writer();
            streamItem.align(8);
            streamItem.writeInt(streamNodeId);
            streamItem.writeDict(java.util.Map.of());
            byte[] streamBytes = streamItem.toBytes();
            entries.writeInt(streamBytes.length);
            entries.align(8);
            entries.writeBytes(streamBytes);
            if (restoreToken != null) {
                entries.align(8);
                entries.writeString("restore_token");
                entries.writeSignature("s");
                entries.writeString(restoreToken);
            }
            byte[] dictBytes = entries.toBytes();
            body.writeInt(dictBytes.length);
            body.align(8);
            body.writeBytes(dictBytes);
        }

        private static void sendReply(
                SocketChannel ch, int serial, int replySerial, String sig, byte[] body) throws IOException {
            byte[] raw = PortalDbusClient.encodeMessage(
                    PortalDbusClient.MSG_METHOD_RETURN, serial, replySerial, null, null, null, null, sig, body);
            writeAll(ch, raw);
        }

        private static PortalDbusClient.Message readIncoming(SocketChannel ch) throws IOException {
            byte[] prefix = readExact(ch, 16);
            if (prefix == null) {
                return null;
            }
            ByteBuffer hdr = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN);
            hdr.get();
            byte type = hdr.get();
            hdr.get();
            hdr.get();
            int bodyLen = hdr.getInt();
            int serial = hdr.getInt();
            int fieldsLen = hdr.getInt();
            int pad = (8 - ((16 + fieldsLen) % 8)) % 8;
            byte[] fbuf = readExact(ch, fieldsLen + pad);
            byte[] body = bodyLen > 0 ? readExact(ch, bodyLen) : new byte[0];
            if (fbuf == null || body == null) {
                return null;
            }
            PortalDbusClient.Reader r = new PortalDbusClient.Reader(fbuf);
            String path = null;
            String iface = null;
            String member = null;
            String sig = "";
            while (r.pos() < fieldsLen) {
                r.align(8);
                byte code = r.readByte();
                String vsig = r.readSignature();
                switch (code) {
                    case 1 -> path = r.readString();
                    case 2 -> iface = r.readString();
                    case 3 -> member = r.readString();
                    case 8 -> sig = r.readSignature();
                    default -> r.skipValue(vsig, 0);
                }
            }
            return new PortalDbusClient.Message(
                    type, serial, 0, path, iface, member, null, null, sig, body, ByteOrder.LITTLE_ENDIAN);
        }

        private static String readLine(SocketChannel ch) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteBuffer b = ByteBuffer.allocate(1);
            while (true) {
                b.clear();
                if (ch.read(b) < 0) {
                    return "";
                }
                if (b.get(0) == '\n') {
                    return out.toString(StandardCharsets.US_ASCII).trim();
                }
                out.write(b.get(0));
            }
        }

        private static byte[] readExact(SocketChannel ch, int n) throws IOException {
            byte[] buf = new byte[n];
            ByteBuffer bb = ByteBuffer.wrap(buf);
            while (bb.hasRemaining()) {
                if (ch.read(bb) < 0) {
                    return null;
                }
            }
            return buf;
        }

        private static void writeAll(SocketChannel ch, byte[] data) throws IOException {
            ByteBuffer bb = ByteBuffer.wrap(data);
            while (bb.hasRemaining()) {
                ch.write(bb);
            }
        }

        @Override
        public void close() throws IOException {
            running = false;
            server.close();
            thread.interrupt();
        }
    }
}
