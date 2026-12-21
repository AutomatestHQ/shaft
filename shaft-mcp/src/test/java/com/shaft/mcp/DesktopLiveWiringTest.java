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
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "hotkey", Map.of("keys", "ENTER")));
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "click", Map.of("x", 4)));
        assertFalse(WaylandRemoteDesktopInput.tryInject(portal, temp, Map.of(), "unknown", Map.of()));

        LinuxDisplayServerBridge.SystemPortalProvider provider = new LinuxDisplayServerBridge.SystemPortalProvider(
                portal, temp, Map.of("XDG_SESSION_TYPE", "wayland"));
        assertTrue(provider.remoteDesktopAvailable());
        assertTrue(provider.libeiAvailable());
        assertTrue(provider.sendInput("click", Map.of("x", 4, "y", 5)));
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
