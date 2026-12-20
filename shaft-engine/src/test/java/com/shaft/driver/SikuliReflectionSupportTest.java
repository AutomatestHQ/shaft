package com.shaft.driver;

import io.restassured.http.Cookie;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SikuliReflectionSupportTest {
    public static final class StubTarget {
        private final String value;

        public StubTarget() {
            this("default");
        }

        public StubTarget(String value) {
            this.value = value;
        }

        public StubTarget(int mode) throws Exception {
            switch (mode) {
                case 1 -> throw new IllegalArgumentException("runtime-boom");
                case 2 -> throw new AssertionError("error-boom");
                case 3 -> throw new NoClassDefFoundError("missing-boom");
                default -> throw new IOException("checked-boom");
            }
        }

        public String greet() {
            return value;
        }

        public String echo(String suffix) {
            return value + ":" + suffix;
        }

        public void fail(int mode) throws Exception {
            switch (mode) {
                case 1 -> throw new IllegalStateException("invoke-runtime");
                case 2 -> throw new NoClassDefFoundError("invoke-missing");
                default -> throw new IOException("invoke-checked");
            }
        }
    }

    private static final class PrivateCtor {
        private PrivateCtor() {
        }
    }

    @Test
    void newInstanceAndInvokeCoverSuccessAndErrorPaths() {
        Object defaultTarget = SikuliReflectionSupport.newInstance(StubTarget.class.getName());
        assertEquals("default", SikuliReflectionSupport.invoke(defaultTarget, "greet"));

        Object argTarget = SikuliReflectionSupport.newInstance(
                StubTarget.class.getName(), new Class<?>[]{String.class}, "ok");
        assertEquals("ok:v", SikuliReflectionSupport.invoke(
                argTarget, "echo", new Class<?>[]{String.class}, "v"));

        assertThrows(IllegalStateException.class,
                () -> SikuliReflectionSupport.newInstance("com.shaft.missing.NoSuchSikuliClass"));
        assertThrows(IllegalStateException.class,
                () -> SikuliReflectionSupport.newInstance(PrivateCtor.class.getName()));

        assertEquals("runtime-boom", assertThrows(IllegalArgumentException.class,
                () -> SikuliReflectionSupport.newInstance(
                        StubTarget.class.getName(), new Class<?>[]{int.class}, 1)).getMessage());
        assertEquals("error-boom", assertThrows(AssertionError.class,
                () -> SikuliReflectionSupport.newInstance(
                        StubTarget.class.getName(), new Class<?>[]{int.class}, 2)).getMessage());
        assertThrows(IllegalStateException.class,
                () -> SikuliReflectionSupport.newInstance(
                        StubTarget.class.getName(), new Class<?>[]{int.class}, 3));
        assertThrows(IllegalStateException.class,
                () -> SikuliReflectionSupport.newInstance(
                        StubTarget.class.getName(), new Class<?>[]{int.class}, 4));

        assertThrows(IllegalStateException.class,
                () -> SikuliReflectionSupport.invoke(argTarget, "noSuchMethod"));
        assertEquals("invoke-runtime", assertThrows(IllegalStateException.class,
                () -> SikuliReflectionSupport.invoke(
                        argTarget, "fail", new Class<?>[]{int.class}, 1)).getMessage());
        assertTrue(assertThrows(IllegalStateException.class,
                () -> SikuliReflectionSupport.invoke(
                        argTarget, "fail", new Class<?>[]{int.class}, 2)).getCause() instanceof NoClassDefFoundError);
        assertSame(IOException.class, assertThrows(IllegalStateException.class,
                () -> SikuliReflectionSupport.invoke(
                        argTarget, "fail", new Class<?>[]{int.class}, 3)).getCause().getClass());
    }

    @Test
    void cookieExportFilterHandlesNullBlankAndLeadingDots() {
        Cookie full = new Cookie.Builder("sid", "1").setDomain(".Example.COM").setPath("/app").build();
        Cookie bare = new Cookie.Builder("sid", "2").build();

        assertTrue(ShaftCookieExportSupport.matchesCookieFilter(full, null, ""));
        assertTrue(ShaftCookieExportSupport.matchesCookieFilter(full, "..example.com", "/app"));
        assertFalse(ShaftCookieExportSupport.matchesCookieFilter(full, "other.com", null));
        assertFalse(ShaftCookieExportSupport.matchesCookieFilter(full, null, "/other"));
        assertFalse(ShaftCookieExportSupport.matchesCookieFilter(bare, "example.com", null));
        assertFalse(ShaftCookieExportSupport.matchesCookieFilter(bare, null, "/app"));
    }

    @Test
    void sikuliOptionalDependencyMissingOrInitializedCleanly() {
        try {
            SHAFT.GUI.SikuliX sikuli = new SHAFT.GUI.SikuliX();
            assertNotNull(sikuli.element());
        } catch (IllegalStateException missing) {
            assertTrue(missing.getMessage().contains("shaft-sikulix"));
        }
    }
}
