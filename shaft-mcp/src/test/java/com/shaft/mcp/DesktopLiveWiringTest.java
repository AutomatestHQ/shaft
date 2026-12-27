package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopLiveWiringTest {
    @TempDir
    Path temp;

    @Test
    void screenshotRefineCropsFocusedRegionAndKeepsUndecodableBytes() throws Exception {
        BufferedImage frame = new BufferedImage(8, 6, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 6; y++) {
            for (int x = 0; x < 8; x++) {
                frame.setRGB(x, y, 0xFF000000 | (x << 8) | y);
            }
        }
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        ImageIO.write(frame, "png", encoded);
        byte[] refined = DesktopFrameCaptureHelper.refineScreenshot(encoded.toByteArray(), "2,1,3,2");
        BufferedImage cropped = ImageIO.read(new ByteArrayInputStream(refined));
        assertEquals(3, cropped.getWidth());
        assertEquals(2, cropped.getHeight());
        assertEquals(frame.getRGB(2, 1), cropped.getRGB(0, 0));
        assertNull(DesktopFrameCaptureHelper.roiFromFocusedRegion("bad"));
        assertNull(DesktopFrameCaptureHelper.roiFromFocusedRegion(null));
        Rectangle roi = DesktopFrameCaptureHelper.roiFromFocusedRegion("1,2,3,4");
        assertEquals(new Rectangle(1, 2, 3, 4), roi);
        byte[] garbage = new byte[] {9, 8, 7};
        assertEquals(garbage.length, DesktopFrameCaptureHelper.refineScreenshot(garbage, "0,0,1,1").length);
        assertEquals(0, DesktopFrameCaptureHelper.refineScreenshot(new byte[0], null).length);
        assertEquals(0, DesktopFrameCaptureHelper.refineScreenshot(null, null).length);
        assertNull(DesktopFrameCaptureHelper.roiFromFocusedRegion(" "));
        assertNull(DesktopFrameCaptureHelper.roiFromFocusedRegion("1,2,0,4"));
        assertNull(DesktopFrameCaptureHelper.roiFromFocusedRegion("1,2,x,4"));
        BufferedImage captured = DesktopFrameCaptureHelper.capture(frame, new Rectangle(0, 0, 2, 2), java.util.Set.of()).image();
        assertEquals(2, captured.getWidth());
        try {
            var delegated = DesktopFrameCaptureHelper.capture(null, new Rectangle(0, 0, 2, 2), java.util.Set.of());
            assertTrue(delegated.image().getWidth() > 0 && delegated.image().getHeight() > 0);
        } catch (IllegalStateException expectedWhenHeadless) {
            assertTrue(expectedWhenHeadless.getMessage() != null);
        }
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            try {
                var live = DesktopFrameCaptureHelper.captureLive(null, java.util.Set.of());
                assertTrue(live.image().getWidth() > 0 && live.image().getHeight() > 0);
            } catch (IllegalStateException expectedWhenNoDisplay) {
                assertTrue(expectedWhenNoDisplay.getMessage() != null);
            }
        }
    }

    @Test
    void liveMapperRoundTripsNegativeOriginLayoutAndLeavesOutsidePoints() {
        List<MultiMonitorCoordinateMapper.Monitor> monitors = List.of(
                new MultiMonitorCoordinateMapper.Monitor("left", -100, 0, 100, 50, 1.25),
                new MultiMonitorCoordinateMapper.Monitor("primary", 0, 0, 200, 100, 1.5));
        int[] aligned = DesktopLiveCoordinateMapper.alignAgainst(-40, 10, monitors);
        assertTrue(Math.abs(aligned[0] + 40) <= 1);
        assertTrue(Math.abs(aligned[1] - 10) <= 1);
        int[] outside = DesktopLiveCoordinateMapper.alignAgainst(500, 500, monitors);
        assertEquals(500, outside[0]);
        assertEquals(500, outside[1]);
        int[] headlessOrLive = DesktopLiveCoordinateMapper.alignClick(12, 16);
        assertEquals(2, headlessOrLive.length);
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            assertEquals("", DesktopLiveCoordinateMapper.liveGeometryDigest());
            assertTrue(DesktopLiveCoordinateMapper.liveMonitors().isEmpty());
        } else {
            assertFalse(DesktopLiveCoordinateMapper.liveGeometryDigest().isBlank());
            assertFalse(DesktopLiveCoordinateMapper.liveMonitors().isEmpty());
        }
        assertTrue(DesktopLiveCoordinateMapper.monitorsFromDevices(null).isEmpty());
        assertTrue(DesktopLiveCoordinateMapper.monitorsFromDevices(new java.awt.GraphicsDevice[] {null}).isEmpty());
        java.awt.GraphicsDevice device = new StubDevice(new Rectangle(-20, 10, 80, 40), 0.0);
        List<MultiMonitorCoordinateMapper.Monitor> live = DesktopLiveCoordinateMapper.monitorsFromDevices(
                new java.awt.GraphicsDevice[] {device});
        assertEquals(1, live.size());
        assertEquals(-20, live.get(0).originX());
        assertEquals(1.0, live.get(0).scale());
    }

    @Test
    void remoteDesktopProbeFallsBackAndCanInjectWithoutYdotool() {
        McpProcessRunner absent = runner("", 127);
        assertFalse(WaylandRemoteDesktopInput.remoteDesktopAvailable(absent, temp, Map.of()));
        assertFalse(WaylandRemoteDesktopInput.libeiAvailable(absent, temp, Map.of()));
        assertFalse(WaylandRemoteDesktopInput.tryInject(absent, temp, Map.of(), "click", Map.of("x", 1, "y", 2)));

        String introspect = "NotifyPointerMotionAbsolute ConnectToEIS";
        McpProcessRunner portal = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (command.contains("introspect")) {
                    return new ProcessResult(0, introspect, "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.CreateSession")) {
                    return new ProcessResult(0,
                            "(objectpath '/org/freedesktop/portal/desktop/session/live',)", "", false);
                }
                return new ProcessResult(0, "()", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
        assertTrue(WaylandRemoteDesktopInput.remoteDesktopAvailable(portal, temp, Map.of()));
        assertTrue(WaylandRemoteDesktopInput.libeiAvailable(portal, temp, Map.of()));
        assertTrue(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "click", Map.of("x", 4, "y", 5)));
        assertTrue(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "type", Map.of("text", "a")));
        // assert-justified: WaylandRemoteDesktopInput now injects hotkey chords via NotifyKeyboardKeysym
        assertTrue(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "hotkey", Map.of("keys", "ENTER")));
        assertTrue(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "hotkey", Map.of("keys", "CTRL+A")));
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "hotkey", Map.of("keys", "CTRL+UNKNOWNKEY")));
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "hotkey", Map.of("keys", "   ")));
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "hotkey", Map.of()));
        assertFalse(WaylandRemoteDesktopInput.tryInject(
                keysymPortal(introspect, 1, 0), temp, Map.of(), "hotkey", Map.of("keys", "CTRL+A")));
        assertFalse(WaylandRemoteDesktopInput.tryInject(
                keysymPortal(introspect, 0, 1), temp, Map.of(), "hotkey", Map.of("keys", "CTRL+A")));
        assertFalse(WaylandRemoteDesktopInput.tryInject(
                keysymPortal(introspect, 1, 0), temp, Map.of(), "type", Map.of("text", "a")));
        assertFalse(WaylandRemoteDesktopInput.tryInject(
                keysymPortal(introspect, 0, 1), temp, Map.of(), "type", Map.of("text", "a")));
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "click", Map.of("x", 4)));
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "type", Map.of()));
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "unknown", Map.of()));
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "click", null));

        McpProcessRunner brokenSession = portalLike(introspect, 0, "()", 1, "()", 0, "()");
        assertFalse(WaylandRemoteDesktopInput.tryInject(brokenSession, temp, Map.of(), "click", Map.of("x", 1, "y", 2)));
        McpProcessRunner sessionExitFailed = portalLike(introspect, 1, "()", 0, "()", 0, "()");
        assertFalse(WaylandRemoteDesktopInput.tryInject(sessionExitFailed, temp, Map.of(), "click", Map.of("x", 1, "y", 2)));
        McpProcessRunner selectDevicesFailed = portalLike(introspect,
                0, "(objectpath '/org/freedesktop/portal/desktop/session/live',)",
                0, "()",
                1, "()");
        assertFalse(WaylandRemoteDesktopInput.tryInject(selectDevicesFailed, temp, Map.of(), "click", Map.of("x", 1, "y", 2)));
        McpProcessRunner asyncStart = portalLike(introspect,
                0, "(objectpath '/org/freedesktop/portal/desktop/session/live',)",
                0, "(objectpath '/org/freedesktop/portal/desktop/request/1',)",
                0, "()");
        assertFalse(WaylandRemoteDesktopInput.tryInject(asyncStart, temp, Map.of(), "click", Map.of("x", 1, "y", 2)));
        McpProcessRunner asyncResolved = asyncPortal(
                "(objectpath '/org/freedesktop/portal/desktop/request/session',)",
                "The portal replied\n/org/freedesktop/portal/desktop/request/session: org.freedesktop.portal.Request.Response (uint32 0, {'session_handle': <'/org/freedesktop/portal/desktop/session/live'>})\n",
                "(objectpath '/org/freedesktop/portal/desktop/request/start',)",
                "The portal replied\n/org/freedesktop/portal/desktop/request/start: org.freedesktop.portal.Request.Response (uint32 0, {})\n");
        assertTrue(WaylandRemoteDesktopInput.tryInject(asyncResolved, temp, Map.of(), "click", Map.of("x", 4, "y", 5)));
        McpProcessRunner asyncDenied = asyncPortal(
                "(objectpath '/org/freedesktop/portal/desktop/request/session',)",
                "The portal replied\n/org/freedesktop/portal/desktop/request/session: org.freedesktop.portal.Request.Response (uint32 1, {})\n",
                "()",
                "");
        assertFalse(WaylandRemoteDesktopInput.tryInject(asyncDenied, temp, Map.of(), "click", Map.of("x", 4, "y", 5)));
        McpProcessRunner throwing = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                throw new IllegalStateException("portal down");
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
        assertFalse(WaylandRemoteDesktopInput.remoteDesktopAvailable(throwing, temp, Map.of()));
        McpProcessRunner nullOut = runner(null, 0);
        assertFalse(WaylandRemoteDesktopInput.libeiAvailable(nullOut, temp, Map.of()));

        LinuxDisplayServerBridge.SystemPortalProvider provider = new LinuxDisplayServerBridge.SystemPortalProvider(
                portal, temp, Map.of("XDG_SESSION_TYPE", "wayland"));
        assertTrue(provider.remoteDesktopAvailable());
        assertTrue(provider.libeiAvailable());
        assertTrue(provider.sendInput("click", Map.of("x", 4, "y", 5)));
    }

    @Test
    void remoteDesktopUsesPortalObjectPathAndReleasesPressedKeysWithoutShortCircuit() {
        String introspect = "NotifyPointerMotionAbsolute ConnectToEIS";
        String session = "/org/freedesktop/portal/desktop/session/live";
        String portalPath = "/org/freedesktop/portal/desktop";
        List<List<String>> calls = new ArrayList<>();
        McpProcessRunner recorder = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                calls.add(command);
                if (command.contains("introspect")) {
                    return new ProcessResult(0, introspect, "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.CreateSession")) {
                    return new ProcessResult(0, "(objectpath '" + session + "',)", "", false);
                }
                return new ProcessResult(0, "()", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
        assertTrue(WaylandRemoteDesktopInput.tryInject(recorder, temp, Map.of(), "click", Map.of("x", 4, "y", 5)));
        assertTrue(WaylandRemoteDesktopInput.tryInject(
                recorder, temp, Map.of(), "click", Map.of("streamId", 42, "x", 10, "y", 20)));
        assertTrue(WaylandRemoteDesktopInput.tryInject(recorder, temp, Map.of(), "hotkey", Map.of("keys", "CTRL+A")));
        assertEquals("42", WaylandRemoteDesktopInput.parsePositiveStreamId(42));
        assertEquals(null, WaylandRemoteDesktopInput.parsePositiveStreamId(0));
        assertEquals(null, WaylandRemoteDesktopInput.parsePositiveStreamId("abc"));
        assertEquals(null, WaylandRemoteDesktopInput.parsePositiveStreamId("99999999999999999999"));
        for (String method : List.of(
                "org.freedesktop.portal.RemoteDesktop.SelectDevices",
                "org.freedesktop.portal.RemoteDesktop.Start",
                "org.freedesktop.portal.RemoteDesktop.NotifyPointerMotion",
                "org.freedesktop.portal.RemoteDesktop.NotifyPointerMotionAbsolute",
                "org.freedesktop.portal.RemoteDesktop.NotifyPointerButton",
                "org.freedesktop.portal.RemoteDesktop.NotifyKeyboardKeysym")) {
            List<String> matched = calls.stream().filter(c -> c.contains(method)).findFirst().orElseThrow();
            assertEquals(portalPath, matched.get(matched.indexOf("--object-path") + 1));
            assertEquals(session, matched.get(matched.indexOf("--method") + 2));
        }

        List<String> downFailEvents = new ArrayList<>();
        McpProcessRunner failOnADown = recordingKeysymPortal(introspect, session, downFailEvents, "97", "1");
        assertFalse(WaylandRemoteDesktopInput.tryInject(
                failOnADown, temp, Map.of(), "hotkey", Map.of("keys", "CTRL+A")));
        assertEquals(List.of("65507:1", "97:1", "65507:0"), downFailEvents);

        List<String> upFailEvents = new ArrayList<>();
        McpProcessRunner failOnAUp = recordingKeysymPortal(introspect, session, upFailEvents, "97", "0");
        assertFalse(WaylandRemoteDesktopInput.tryInject(
                failOnAUp, temp, Map.of(), "hotkey", Map.of("keys", "CTRL+SHIFT+A")));
        assertEquals(List.of("65507:1", "65505:1", "97:1", "97:0", "65505:0", "65507:0"), upFailEvents);

        Map<String, List<String>> expectedHotkeys = new java.util.LinkedHashMap<>();
        expectedHotkeys.put("ALT+F4", List.of("65513:1", "65473:1", "65473:0", "65513:0"));
        expectedHotkeys.put("WIN+LEFT", List.of("65515:1", "65361:1", "65361:0", "65515:0"));
        expectedHotkeys.put("CMD+F12", List.of("65515:1", "65481:1", "65481:0", "65515:0"));
        expectedHotkeys.put("CTRL+SHIFT+DELETE", List.of("65507:1", "65505:1", "65535:1", "65535:0", "65505:0", "65507:0"));
        expectedHotkeys.put("HOME", List.of("65360:1", "65360:0"));
        expectedHotkeys.put("END", List.of("65367:1", "65367:0"));
        expectedHotkeys.put("UP", List.of("65362:1", "65362:0"));
        expectedHotkeys.put("DOWN", List.of("65364:1", "65364:0"));
        expectedHotkeys.put("RIGHT", List.of("65363:1", "65363:0"));
        expectedHotkeys.put("PAGEUP", List.of("65365:1", "65365:0"));
        expectedHotkeys.put("PAGEDOWN", List.of("65366:1", "65366:0"));
        expectedHotkeys.put("INSERT", List.of("65379:1", "65379:0"));
        for (Map.Entry<String, List<String>> entry : expectedHotkeys.entrySet()) {
            List<String> events = new ArrayList<>();
            McpProcessRunner symRecorder = recordingKeysymPortal(introspect, session, events, "-1", "-1");
            assertTrue(WaylandRemoteDesktopInput.tryInject(
                    symRecorder, temp, Map.of(), "hotkey", Map.of("keys", entry.getKey())),
                    "Expected hotkey injection to succeed for " + entry.getKey());
            assertEquals(entry.getValue(), events, "Unexpected keysym sequence for " + entry.getKey());
        }
    }

    private static McpProcessRunner recordingKeysymPortal(
            String introspect, String session, List<String> events, String failSym, String failState) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (command.contains("introspect")) {
                    return new ProcessResult(0, introspect, "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.CreateSession")) {
                    return new ProcessResult(0, "(objectpath '" + session + "',)", "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.NotifyKeyboardKeysym")) {
                    String sym = command.get(command.size() - 2);
                    String state = command.getLast();
                    events.add(sym + ":" + state);
                    int exit = (failSym.equals(sym) && failState.equals(state)) ? 1 : 0;
                    return new ProcessResult(exit, "()", "", false);
                }
                return new ProcessResult(0, "()", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
    }

    private static McpProcessRunner keysymPortal(String introspect, int downExit, int upExit) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (command.contains("introspect")) {
                    return new ProcessResult(0, introspect, "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.CreateSession")) {
                    return new ProcessResult(0,
                            "(objectpath '/org/freedesktop/portal/desktop/session/live',)", "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.NotifyKeyboardKeysym")) {
                    int exit = "1".equals(command.getLast()) ? downExit : upExit;
                    return new ProcessResult(exit, "()", "", false);
                }
                return new ProcessResult(0, "()", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
    }

    private static McpProcessRunner portalLike(
            String introspect,
            int sessionExit, String sessionOut,
            int startExit, String startOut,
            int otherExit, String otherOut) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (command.contains("introspect")) {
                    return new ProcessResult(0, introspect, "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.CreateSession")) {
                    return new ProcessResult(sessionExit, sessionOut, "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.Start")) {
                    return new ProcessResult(startExit, startOut, "", false);
                }
                return new ProcessResult(otherExit, otherOut, "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
    }

    private static final class StubDevice extends java.awt.GraphicsDevice {
        private final Rectangle bounds;
        private final double scale;

        private StubDevice(Rectangle bounds, double scale) {
            this.bounds = bounds;
            this.scale = scale;
        }

        @Override
        public int getType() {
            return TYPE_RASTER_SCREEN;
        }

        @Override
        public String getIDstring() {
            return "stub";
        }

        @Override
        public java.awt.GraphicsConfiguration[] getConfigurations() {
            return new java.awt.GraphicsConfiguration[] {getDefaultConfiguration()};
        }

        @Override
        public java.awt.GraphicsConfiguration getDefaultConfiguration() {
            return new java.awt.GraphicsConfiguration() {
                @Override
                public java.awt.GraphicsDevice getDevice() {
                    return StubDevice.this;
                }

                @Override
                public java.awt.image.ColorModel getColorModel() {
                    return java.awt.image.ColorModel.getRGBdefault();
                }

                @Override
                public java.awt.image.ColorModel getColorModel(int transparency) {
                    return getColorModel();
                }

                @Override
                public java.awt.geom.AffineTransform getDefaultTransform() {
                    return java.awt.geom.AffineTransform.getScaleInstance(scale, scale);
                }

                @Override
                public java.awt.geom.AffineTransform getNormalizingTransform() {
                    return new java.awt.geom.AffineTransform();
                }

                @Override
                public Rectangle getBounds() {
                    return new Rectangle(bounds);
                }
            };
        }

        @Override
        public java.awt.DisplayMode getDisplayMode() {
            return new java.awt.DisplayMode(bounds.width, bounds.height, 32, 60);
        }

        @Override
        public java.awt.DisplayMode[] getDisplayModes() {
            return new java.awt.DisplayMode[] {getDisplayMode()};
        }

        @Override
        public void setDisplayMode(java.awt.DisplayMode dm) {
            // Stub screen; mode changes are unused.
        }

        @Override
        public int getAvailableAcceleratedMemory() {
            return 0;
        }

        @Override
        public void setFullScreenWindow(java.awt.Window w) {
            // Stub screen; fullscreen is unused.
        }

        @Override
        public java.awt.Window getFullScreenWindow() {
            return null;
        }
    }

    private static McpProcessRunner asyncPortal(
            String sessionOut, String sessionResponse, String startOut, String startResponse) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (command.contains("introspect")) {
                    return new ProcessResult(0, "NotifyPointerMotionAbsolute ConnectToEIS", "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.CreateSession")) {
                    return new ProcessResult(0, sessionOut, "", false);
                }
                if (command.contains("org.freedesktop.portal.RemoteDesktop.Start")) {
                    return new ProcessResult(0, startOut, "", false);
                }
                return new ProcessResult(0, "()", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                String path = command.get(command.size() - 1);
                String body;
                if (path.contains("/request/session")) {
                    body = sessionResponse;
                } else if (path.contains("/request/start")) {
                    body = startResponse;
                } else if (sessionServed) {
                    body = startResponse;
                } else {
                    sessionServed = true;
                    body = sessionResponse;
                }
                return new FinishedProcess(body);
            }

            private boolean sessionServed;
        };
    }

    private static final class FinishedProcess extends Process {
        private final ByteArrayInputStream stdout;

        private FinishedProcess(String stdout) {
            this.stdout = new ByteArrayInputStream(
                    stdout == null ? new byte[0] : stdout.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }

        @Override public java.io.OutputStream getOutputStream() { return java.io.OutputStream.nullOutputStream(); }
        @Override public java.io.InputStream getInputStream() { return stdout; }
        @Override public java.io.InputStream getErrorStream() { return java.io.InputStream.nullInputStream(); }
        @Override public int waitFor() { return 0; }
        @Override public int exitValue() { return 0; }
        @Override public void destroy() { }
        @Override public boolean isAlive() { return false; }
    }

    private static McpProcessRunner runner(String stdout, int exit) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                return new ProcessResult(exit, stdout, "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
    }
}
