package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DesktopHudWindowIdsTest {
    @Test
    void parseReadsDecimalAndHexIdentifiersAndSkipsJunk() {
        assertEquals(Set.of(), DesktopHudWindowIds.parse(null));
        assertEquals(Set.of(), DesktopHudWindowIds.parse("  "));
        assertEquals(Set.of(42L, 255L), DesktopHudWindowIds.parse("42, 0xff, nope, 0"));
        String previous = System.getProperty(DesktopHudWindowIds.PROPERTY);
        System.setProperty(DesktopHudWindowIds.PROPERTY, "7,8");
        try {
            assertEquals(Set.of(7L, 8L), DesktopHudWindowIds.current());
        } finally {
            if (previous == null) {
                System.clearProperty(DesktopHudWindowIds.PROPERTY);
            } else {
                System.setProperty(DesktopHudWindowIds.PROPERTY, previous);
            }
        }
        assertEquals(Set.of(), DesktopHudWindowIds.parse(", ,"));
        assertThrows(IllegalStateException.class, DesktopHudWindowIds::new);
        String previousProperty = System.getProperty(DesktopHudWindowIds.PROPERTY);
        System.clearProperty(DesktopHudWindowIds.PROPERTY);
        try {
            String env = System.getenv(DesktopHudWindowIds.ENVIRONMENT);
            if (env == null || env.isBlank()) {
                assertEquals(Set.of(), DesktopHudWindowIds.current());
            } else {
                assertEquals(DesktopHudWindowIds.parse(env), DesktopHudWindowIds.current());
            }
        } finally {
            if (previousProperty != null) {
                System.setProperty(DesktopHudWindowIds.PROPERTY, previousProperty);
            }
        }
    }
}
