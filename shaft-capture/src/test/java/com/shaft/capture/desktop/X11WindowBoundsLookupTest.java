package com.shaft.capture.desktop;

import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class X11WindowBoundsLookupTest {
    private static final String STDOUT = """
            xwininfo: Window id: 0x2a "hud"
              Absolute upper-left X:  12
              Absolute upper-left Y:  8
              Width: 6
              Height: 4
            """;

    @Test
    void injectedRunnerResolvesBoundsOnAnX11Host() {
        X11WindowBoundsLookup lookup = new X11WindowBoundsLookup(
                windowId -> STDOUT,
                host(Map.of("DISPLAY", ":0", "XDG_SESSION_TYPE", "x11"), "Linux"));
        assertEquals(new Rectangle(12, 8, 6, 4), lookup.bounds(42L));
        assertNull(lookup.bounds(0L));
        assertNull(new X11WindowBoundsLookup(windowId -> "", host(Map.of("DISPLAY", ":0"), "Linux")).bounds(42L));
    }

    @Test
    void hostChecksCoverMissingDisplayWaylandAndNonLinux() {
        assertFalse(X11WindowBoundsLookup.x11Available(host(Map.of(), "Linux")));
        assertFalse(X11WindowBoundsLookup.x11Available(host(Map.of("DISPLAY", "  "), "Linux")));
        assertFalse(X11WindowBoundsLookup.x11Available(host(
                Map.of("DISPLAY", ":0", "XDG_SESSION_TYPE", "wayland", "WAYLAND_DISPLAY", "wayland-0"),
                "Linux")));
        assertTrue(X11WindowBoundsLookup.x11Available(host(
                Map.of("DISPLAY", ":0", "XDG_SESSION_TYPE", "wayland"),
                "Linux")));
        assertTrue(X11WindowBoundsLookup.x11Available(host(
                Map.of("DISPLAY", ":0", "XDG_SESSION_TYPE", "wayland", "WAYLAND_DISPLAY", "  "),
                "Linux")));
        assertFalse(X11WindowBoundsLookup.x11Available(host(Map.of("DISPLAY", ":0"), "Windows 11")));
        assertTrue(X11WindowBoundsLookup.x11Available(host(Map.of("DISPLAY", ":0"), "Linux")));
        assertTrue(X11WindowBoundsLookup.x11Available(host(Map.of("DISPLAY", ":0"), "Unix")));
        assertNull(new X11WindowBoundsLookup(windowId -> STDOUT, host(Map.of(), "Linux")).bounds(42L));
    }

    @Test
    void parserRejectsEachMissingField() {
        assertNull(X11WindowBoundsLookup.parse(
                "Absolute upper-left Y:  1\nWidth: 6\nHeight: 4"));
        assertNull(X11WindowBoundsLookup.parse(
                "Absolute upper-left X:  1\nWidth: 6\nHeight: 4"));
        assertNull(X11WindowBoundsLookup.parse(
                "Absolute upper-left X:  1\nAbsolute upper-left Y:  1\nHeight: 4"));
        assertNull(X11WindowBoundsLookup.parse(
                "Absolute upper-left X:  1\nAbsolute upper-left Y:  1\nWidth: 6"));
    }

    @Test
    void liveXwininfoReturnsTextOrEmptyWithoutThrowing() {
        String stdout = X11WindowBoundsLookup.runXwininfo(1L);
        assertNotNull(stdout);
        new X11WindowBoundsLookup().bounds(1L);
    }

    private static X11WindowBoundsLookup.Host host(Map<String, String> values, String osName) {
        Map<String, String> env = new HashMap<>(values);
        return new X11WindowBoundsLookup.Host() {
            @Override
            public String getenv(String key) {
                return env.get(key);
            }

            @Override
            public String osName() {
                return osName;
            }
        };
    }
}
