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

        int[] kept = MacOsNativeFrameSource.filterExcludedWindowIds(
                new long[]{10L, highId, 20L, 30L, 0L}, Set.of(highId, 30L));
        assertArrayEquals(new int[]{10, 20}, kept);
        assertEquals(2, MacOsNativeFrameSource.filterExcludedWindowIds(new long[]{10L, 20L}, null).length);

        assertNull(MacOsWindowBoundsLookup.parseBounds("999999999999, 0, 100, 100"));
        assertNull(MacOsWindowBoundsLookup.parseBounds("0, 0, 999999999999, 100"));
    }

    @Test
    // assert-justified: test payload string literal contains escaped braces verified by 3 assertions
    void gnomeScannerResistsBraceInTitleAndSpoofedWindowDict() {
        String tricky = "({uint64 5000: {'title': <'spoof } 7001: {\"x\": <int32 999>}'>, "
                + "'x': <int32 1>, 'y': <int32 2>, 'width': <int32 10>, 'height': <int32 10>}, "
                + "uint64 7001: {'title': <'HUD } \\'quoted\\' {x: <int32 999>}'>, "
                + "'x': <int32 48>, 'y': <int32 64>, 'width': <int32 96>, 'height': <int32 32>}},)";
        assertEquals(new Rectangle(48, 64, 96, 32), WaylandWindowBoundsLookup.parseGnomeWindows(tricky, 7001L));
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

        try (FakePortalDbusDaemon daemon = FakePortalDbusDaemon.start(socketPath, calls, true)) {
            assertEquals(socketPath, PortalDbusClient.resolveSessionBusPath("unix:path=" + socketPath, null));
            assertEquals(tempDir.resolve("bus"), PortalDbusClient.resolveSessionBusPath(null, tempDir.toString()));
            assertNull(PortalDbusClient.resolveSessionBusPath("unix:abstract=/tmp/dbus-abs", null));

            var fallback = new DesktopFrameCapturer.MockFrameSource(
                    new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB));
            WaylandPipeWireFrameSource pw = new WaylandPipeWireFrameSource(
                    null, tokenFile, fallback,
                    () -> connectQuietly(socketPath),
                    node -> new byte[0],
                    TimeUnit.SECONDS.toNanos(10));
            WaylandPipeWireFrameSource.ScreenCastDiscovery disc = pw.discoverPortalStream();
            assertEquals("/org/freedesktop/portal/desktop/session/1_1/sc1", disc.sessionHandle());
            assertEquals("108", disc.nodeId());
            assertEquals("pw-tok-0600", disc.restoreToken());
            assertTrue(disc.pipeWireRemoteOpened());
            assertEquals("pw-tok-0600", pw.loadRestoreToken());
            assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE), Files.getPosixFilePermissions(tokenFile.getParent()));
            assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                    Files.getPosixFilePermissions(tokenFile));

            assertTrue(calls.contains("org.freedesktop.DBus.AddMatch:/org/freedesktop/DBus:s"));
            assertTrue(calls.contains("org.freedesktop.portal.ScreenCast.CreateSession:/org/freedesktop/portal/desktop:a{sv}"));
            assertTrue(calls.contains("org.freedesktop.portal.ScreenCast.SelectSources:/org/freedesktop/portal/desktop:oa{sv}"));
            assertTrue(calls.contains("org.freedesktop.portal.ScreenCast.Start:/org/freedesktop/portal/desktop:osa{sv}"));
            assertTrue(calls.contains("org.freedesktop.portal.ScreenCast.OpenPipeWireRemote:/org/freedesktop/portal/desktop:oa{sv}"));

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
    void failedPortalDiscoveryAppliesBackoffInsteadOfRespawningEveryFrame() {
        var fallback = new DesktopFrameCapturer.MockFrameSource(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB));
        AtomicInteger attempts = new AtomicInteger();
        WaylandPipeWireFrameSource pw = new WaylandPipeWireFrameSource(
                null, null, fallback,
                () -> {
                    attempts.incrementAndGet();
                    return null;
                },
                node -> new byte[0],
                TimeUnit.SECONDS.toNanos(30));
        assertNull(pw.resolveActiveNodeId());
        assertNull(pw.resolveActiveNodeId());
        assertNull(pw.resolveActiveNodeId());
        assertEquals(1, attempts.get(), "Failed discovery must back off instead of retrying every frame");
    }

    private static PortalDbusClient connectQuietly(Path socketPath) {
        try {
            return PortalDbusClient.connect(socketPath, "1000", TimeUnit.SECONDS.toNanos(3));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Minimal real Unix-domain-socket D-Bus daemon for wire-level portal protocol tests. */
    private static final class FakePortalDbusDaemon implements AutoCloseable {
        private final ServerSocketChannel server;
        private final Thread thread;
        private volatile boolean running = true;

        private FakePortalDbusDaemon(ServerSocketChannel server, Thread thread) {
            this.server = server;
            this.thread = thread;
        }

        static FakePortalDbusDaemon start(Path socketPath, List<String> recordedCalls, boolean allowPortal)
                throws IOException {
            ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            server.bind(UnixDomainSocketAddress.of(socketPath));
            FakePortalDbusDaemon[] ref = new FakePortalDbusDaemon[1];
            Thread t = new Thread(() -> acceptLoop(server, recordedCalls, allowPortal, ref), "fake-dbus");
            t.setDaemon(true);
            FakePortalDbusDaemon daemon = new FakePortalDbusDaemon(server, t);
            ref[0] = daemon;
            t.start();
            return daemon;
        }

        private static void acceptLoop(
                ServerSocketChannel server, List<String> calls, boolean allowPortal, FakePortalDbusDaemon[] ref) {
            while (ref[0].running) {
                try (SocketChannel client = server.accept()) {
                    serveClient(client, calls, allowPortal);
                } catch (IOException ignored) {
                    return;
                }
            }
        }

        private static void serveClient(SocketChannel ch, List<String> calls, boolean allowPortal) throws IOException {
            if (!readLine(ch).contains("AUTH EXTERNAL")) {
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
                serverSerial = handleMethod(ch, msg, serverSerial, allowPortal);
            }
        }

        private static int handleMethod(
                SocketChannel ch, PortalDbusClient.Message msg, int serial, boolean allowPortal) throws IOException {
            String member = msg.member() == null ? "" : msg.member();
            if ("Hello".equals(member)) {
                PortalDbusClient.Writer w = new PortalDbusClient.Writer();
                w.writeString(":1.1");
                sendReply(ch, ++serial, msg.serial(), "s", w.toBytes());
                return serial;
            }
            if ("AddMatch".equals(member) || "OpenPipeWireRemote".equals(member)
                    || member.startsWith("Notify")) {
                sendReply(ch, ++serial, msg.serial(), "", new byte[0]);
                return serial;
            }
            if ("Introspect".equals(member)) {
                PortalDbusClient.Writer w = new PortalDbusClient.Writer();
                w.writeString(allowPortal ? "<node><interface name='org.freedesktop.portal.RemoteDesktop'>"
                        + "<method name='NotifyPointerMotionAbsolute'/><method name='NotifyKeyboardKeysym'/>"
                        + "<method name='ConnectToEIS'/></interface></node>" : "<node/>");
                sendReply(ch, ++serial, msg.serial(), "s", w.toBytes());
                return serial;
            }
            String reqPath = "/org/freedesktop/portal/desktop/request/1_1/r" + msg.serial();
            PortalDbusClient.Writer reqReply = new PortalDbusClient.Writer();
            reqReply.writeString(reqPath);
            sendReply(ch, ++serial, msg.serial(), "o", reqReply.toBytes());
            sendPortalResponseSignal(ch, ++serial, reqPath, msg.iface(), member);
            return serial;
        }

        private static void sendPortalResponseSignal(
                SocketChannel ch, int serial, String reqPath, String iface, String member) throws IOException {
            PortalDbusClient.Writer body = new PortalDbusClient.Writer();
            body.writeInt(0);
            if ("CreateSession".equals(member)) {
                String session = PortalDbusClient.SCREENCAST_IFACE.equals(iface)
                        ? "/org/freedesktop/portal/desktop/session/1_1/sc1"
                        : "/org/freedesktop/portal/desktop/session/1_1/rd1";
                body.writeDict(java.util.Map.of("session_handle", PortalDbusClient.Variant.str(session)));
            } else if ("Start".equals(member)) {
                writeStartResultsDict(body, PortalDbusClient.SCREENCAST_IFACE.equals(iface) ? 108 : 77,
                        PortalDbusClient.SCREENCAST_IFACE.equals(iface) ? "pw-tok-0600" : null);
            } else {
                body.writeDict(java.util.Map.of());
            }
            byte[] sig = PortalDbusClient.encodeMessage(
                    PortalDbusClient.MSG_SIGNAL, serial, 0, null, reqPath,
                    PortalDbusClient.REQUEST_IFACE, "Response", "ua{sv}", body.toBytes());
            writeAll(ch, sig);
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
                    default -> r.skipValue(vsig);
                }
            }
            return new PortalDbusClient.Message(type, serial, 0, path, iface, member, null, sig, body);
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
