package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopDeliveryCoverageTest {
    @TempDir
    Path temp;

    @Test
    void helperPredicatesCoverFallbackAndBoundaryBranches() {
        assertTrue(ProcessTreeReaper.reap(null));
        assertEquals(0, Win32SendInputPacer.expectedEvents(null));
        assertEquals("", Win32SendInputPacer.simulateType(null, 4));
        assertEquals(4, Win32SendInputPacer.pacedIntervalMs(4));

        assertThrows(IllegalArgumentException.class, () -> new MultiMonitorCoordinateMapper(List.of()));
        MultiMonitorCoordinateMapper flat = new MultiMonitorCoordinateMapper(List.of(
                new MultiMonitorCoordinateMapper.Monitor("only", 10, 20, 0, 0, 1.0)));
        assertEquals(0.0, flat.toNormalized(10, 20)[0]);
        assertEquals(10, flat.toPhysical(-1, 2)[0]);

        Map<String, Object> miss = CoordinateMapperOcclusionPreflight.preflight(500, 500, null, List.of(
                new CoordinateMapperOcclusionPreflight.Window("app", 0, 0, 10, 10)));
        assertEquals("", miss.get("hitWindowId"));
        assertEquals("", miss.get("targetWindowId"));
        assertFalse((Boolean) miss.get("focusOk"));

        Map<String, Object> contained = DualContainmentEvaluator.score(
                new DualContainmentEvaluator.Flags(true, true, true, false), true);
        assertEquals(true, contained.get("contained"));
        assertEquals(true, DualContainmentEvaluator.score(
                new DualContainmentEvaluator.Flags(false, true, false, false), false).get("false_block"));

        BufferedImage frame = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        assertFalse(DesktopFrameCaptureHelper.capture(frame, new Rectangle(0, 0, 4, 4), Set.of(7L)).unchanged()
                && DesktopFrameCaptureHelper.capture(frame, new Rectangle(0, 0, 4, 4), Set.of(7L)).unchanged());
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            assertThrows(IllegalStateException.class, () -> DesktopFrameCaptureHelper.captureLive(null, Set.of()));
        } else {
            assertTrue(DesktopFrameCaptureHelper.captureLive(new Rectangle(0, 0, 2, 2), Set.of(1L)).image().getWidth() > 0);
        }

        assertTrue(LinuxDisplayServerBridge.portalHandle(null, "session").isEmpty());
        assertTrue(LinuxDisplayServerBridge.portalHandle("no marker", "session").isEmpty());
        assertEquals("/org/freedesktop/portal/desktop/session/1_2",
                LinuxDisplayServerBridge.portalHandle(
                        "reply /org/freedesktop/portal/desktop/session/1_2 done", "session").orElseThrow());
        assertTrue(LinuxDisplayServerBridge.portalHandle("session-without-slash", "session").isEmpty());

        WaylandPortalEiInjector remote = new WaylandPortalEiInjector(
                new WaylandPortalEiInjector.EisProvider() {
                    @Override public boolean remoteDesktopAvailable() { return true; }
                    @Override public boolean libeiAvailable() { return false; }
                    @Override public boolean inject(String action) { return action.startsWith("remote-desktop:"); }
                },
                temp.resolve("missing").resolve("token"));
        assertEquals("remote-desktop", remote.selectTier());
        assertTrue(remote.inject("move"));
        remote.persistToken(null);
        assertEquals("", remote.readToken());
        assertEquals("", new WaylandPortalEiInjector(remoteProvider(), temp.resolve("absent.token")).readToken());
        assertTrue(WaylandPortalEiInjector.isLinux("Linux"));
        assertFalse(WaylandPortalEiInjector.isLinux(null));
        assertTrue(WaylandLiveInputDelegate.inject(new LinuxDisplayServerBridge.PortalProvider() {
            @Override public boolean isWayland() { return true; }
            @Override public java.util.Optional<String> createScreenCastSession(String restoreToken) {
                return java.util.Optional.empty();
            }
            @Override public byte[] captureFramePng(String sessionHandle) { return new byte[0]; }
            @Override public boolean sendInput(String action, Map<String, Object> payload) {
                return "click".equals(action);
            }
        }, temp.resolve("wayland.token"), "click", Map.of("x", 1, "y", 2)));
        assertTrue(WaylandLiveInputDelegate.inject(new LinuxDisplayServerBridge.PortalProvider() {
            @Override public boolean isWayland() { return false; }
            @Override public java.util.Optional<String> createScreenCastSession(String restoreToken) {
                return java.util.Optional.empty();
            }
            @Override public byte[] captureFramePng(String sessionHandle) { return new byte[0]; }
            @Override public boolean sendInput(String action, Map<String, Object> payload) {
                return payload.isEmpty() && action.isEmpty();
            }
        }, temp.resolve("wayland-fallback.token"), null, null));

        Map<String, Object> empty = new DesktopMcpService().speculativeBatch(" ");
        assertEquals(1, empty.get("completedSteps"));
        Map<String, Object> bad = new DesktopMcpService().speculativeBatch("{");
        assertEquals(0, bad.get("completedSteps"));
        Map<String, Object> stable = new DesktopMcpService().speculativeBatch("""
                [{"name":"geo","kind":"WINDOW_GEOMETRY_STABLE","after":{"geometryDigest":"geo0"}},
                 {"name":"roi","kind":"OCULIX_ROI_CHANGED","after":{"roiHash":"roi1"}}]
                """);
        assertEquals(2, stable.get("completedSteps"));
        assertFalse(OsPredicateEvaluator.holds(
                OsPredicateEvaluator.Kind.OCULIX_ROI_CHANGED,
                new OsPredicateEvaluator.Snapshot("a", "d", "r", "g"),
                new OsPredicateEvaluator.Snapshot("a", "d", "r", "g")));
    }

    private static WaylandPortalEiInjector.EisProvider remoteProvider() {
        return new WaylandPortalEiInjector.EisProvider() {
            @Override public boolean remoteDesktopAvailable() { return false; }
            @Override public boolean libeiAvailable() { return false; }
            @Override public boolean inject(String action) { return false; }
        };
    }
}
