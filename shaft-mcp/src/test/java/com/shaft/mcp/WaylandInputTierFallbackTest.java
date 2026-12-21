package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WaylandInputTierFallbackTest {
    @TempDir
    Path temp;

    @Test
    void fallsBackRootlesslyAndPersistsOwnerOnlyToken() throws Exception {
        Path token = temp.resolve("restore.token");
        WaylandPortalEiInjector libei = new WaylandPortalEiInjector(new FakeEis(true, true), token);
        assertEquals("libei", libei.selectTier());
        assertTrue(libei.inject("click"));
        libei.persistToken("tok-1");
        assertEquals("tok-1", libei.readToken());
        try {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(token)));
        } catch (UnsupportedOperationException ignored) {
            assertTrue(Files.isRegularFile(token));
        }

        WaylandPortalEiInjector x11 = new WaylandPortalEiInjector(new FakeEis(false, false), token);
        assertEquals("x11", x11.selectTier());
        assertTrue(x11.inject("click"));
    }

    private record FakeEis(boolean portal, boolean libei) implements WaylandPortalEiInjector.EisProvider {
        @Override
        public boolean remoteDesktopAvailable() { return portal; }
        @Override
        public boolean libeiAvailable() { return libei; }
        @Override
        public boolean inject(String action) { return action != null && !action.isBlank(); }
    }
}
