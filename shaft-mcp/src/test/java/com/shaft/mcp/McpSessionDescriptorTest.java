package com.shaft.mcp;

import com.shaft.cli.TerminalActions;
import com.shaft.driver.SHAFT;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class McpSessionDescriptorTest {

    @AfterEach
    void tearDown() {
        McpSessionRegistry.setSessionsBaseDir(null);
    }

    @Test
    void persistLoadOverwriteAndPermissionsRoundTrip(@TempDir Path tempDir) throws IOException {
        McpSessionRegistry.setSessionsBaseDir(tempDir);
        McpSessionRegistry.ActiveDriverDescriptor first = new McpSessionRegistry.ActiveDriverDescriptor(
                "live-01",
                ActiveEngine.WEB.name(),
                "live",
                "http://127.0.0.1:4444/wd/hub",
                "drv-abc",
                "ws://127.0.0.1:9222/devtools/browser/123",
                "win-1",
                1.5,
                1_700_000_000_000L);

        McpSessionRegistry.persistDriverDescriptor(first);
        Path target = McpSessionRegistry.descriptorPath("live-01");
        assertTrue(Files.isRegularFile(target));

        McpSessionRegistry.ActiveDriverDescriptor loaded = McpSessionRegistry.loadDriverDescriptor("live-01");
        assertNotNull(loaded);
        assertEquals("live-01", loaded.sessionId());
        assertEquals("WEB", loaded.engine());
        assertEquals("LIVE", loaded.attachMode());
        assertEquals("http://127.0.0.1:4444/wd/hub", loaded.remoteExecutorUrl());
        assertEquals("drv-abc", loaded.driverSessionId());
        assertEquals("ws://127.0.0.1:9222/devtools/browser/123", loaded.cdpWsEndpoint());
        assertEquals("win-1", loaded.attachedWindowHandle());
        assertEquals(1.5, loaded.scaleFactor());
        assertEquals(1_700_000_000_000L, loaded.updatedAtEpochMs());

        McpSessionRegistry.ActiveDriverDescriptor updated = new McpSessionRegistry.ActiveDriverDescriptor(
                "live-01",
                ActiveEngine.PLAYWRIGHT.name(),
                "LIVE",
                null,
                "drv-def",
                "ws://127.0.0.1:9222/devtools/browser/456",
                "win-2",
                2.0,
                0L);
        McpSessionRegistry.persistDriverDescriptor(updated);
        McpSessionRegistry.ActiveDriverDescriptor reloaded = McpSessionRegistry.loadDriverDescriptor("live-01");
        assertNotNull(reloaded);
        assertEquals("PLAYWRIGHT", reloaded.engine());
        assertEquals("drv-def", reloaded.driverSessionId());
        assertTrue(reloaded.updatedAtEpochMs() > 0L);

        try (Stream<Path> files = Files.list(target.getParent())) {
            List<Path> remaining = files.toList();
            assertEquals(1, remaining.size());
            assertEquals("active-drivers.json", remaining.getFirst().getFileName().toString());
        }

        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Set<PosixFilePermission> dirPerms = Files.getPosixFilePermissions(target.getParent());
            Set<PosixFilePermission> filePerms = Files.getPosixFilePermissions(target);
            assertEquals(Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE), dirPerms);
            assertEquals(Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE), filePerms);
        }
    }

    @Test
    void rejectsPathTraversalAndInvalidSessionIds(@TempDir Path tempDir) {
        McpSessionRegistry.setSessionsBaseDir(tempDir);
        List<String> invalid = List.of("", "   ", ".", "..", "../escape", "a/b", "a\\b", "bad id!", "foo..bar");
        for (String id : invalid) {
            assertThrows(IllegalArgumentException.class, () -> McpSessionRegistry.validateSessionId(id),
                    "Expected rejection for: " + id);
            assertThrows(IllegalArgumentException.class, () -> McpSessionRegistry.descriptorPath(id));
            assertThrows(IllegalArgumentException.class, () -> McpSessionRegistry.loadDriverDescriptor(id));
            assertThrows(IllegalArgumentException.class, () -> McpSessionRegistry.deleteDriverDescriptor(id));
            assertThrows(IllegalArgumentException.class, () -> McpSessionRegistry.rehydrateSession(id));
            assertThrows(IllegalArgumentException.class, () -> new McpSessionRegistry.ActiveDriverDescriptor(
                    id, "WEB", "LIVE", null, null, null, null, null, 1L));
        }
    }

    @Test
    void closeRetainsLiveDescriptorWithoutQuittingAndRehydrates(@TempDir Path tempDir) {
        McpSessionRegistry.setSessionsBaseDir(tempDir);
        String sessionId = "desc-live-close";
        SHAFT.GUI.WebDriver webMock = mock(SHAFT.GUI.WebDriver.class);
        McpSessionContext ctx = McpSessionRegistry.session(sessionId);
        ctx.setActiveEngine(ActiveEngine.WEB);
        ctx.setWebDriver(webMock);

        McpSessionRegistry.ActiveDriverDescriptor descriptor = new McpSessionRegistry.ActiveDriverDescriptor(
                sessionId,
                ActiveEngine.WEB.name(),
                McpSessionRegistry.ATTACH_MODE_LIVE,
                null,
                "live-drv-1",
                "ws://127.0.0.1:9222/devtools/browser/live-1",
                "main-win",
                1.0,
                100L);
        McpSessionRegistry.persistDriverDescriptor(descriptor);

        assertTrue(McpSessionRegistry.closeSession(sessionId));
        verify(webMock, never()).quit();
        assertNull(McpSessionRegistry.existingSession(sessionId));
        assertTrue(Files.isRegularFile(McpSessionRegistry.descriptorPath(sessionId)));

        McpSessionContext rehydrated = McpSessionRegistry.rehydrateSession(sessionId);
        assertNotNull(rehydrated);
        assertEquals(ActiveEngine.WEB, rehydrated.activeEngine());
        McpSessionRegistry.ActiveDriverDescriptor rehydratedDesc = rehydrated.activeDriverDescriptor();
        assertNotNull(rehydratedDesc);
        assertEquals("live-drv-1", rehydratedDesc.driverSessionId());

        // Flipping out of live attach causes closeSession to delete the descriptor automatically.
        rehydrated.setActiveDriverDescriptor(null);
        assertTrue(McpSessionRegistry.closeSession(sessionId));
        assertFalse(Files.exists(McpSessionRegistry.descriptorPath(sessionId)));
    }

    @Test
    void closeDeletesNonLiveDescriptorAndQuitsDriver(@TempDir Path tempDir) {
        McpSessionRegistry.setSessionsBaseDir(tempDir);
        String sessionId = "desc-launched-close";
        SHAFT.GUI.WebDriver webMock = mock(SHAFT.GUI.WebDriver.class);
        McpSessionContext ctx = McpSessionRegistry.session(sessionId);
        ctx.setActiveEngine(ActiveEngine.WEB);
        ctx.setWebDriver(webMock);

        McpSessionRegistry.persistDriverDescriptor(new McpSessionRegistry.ActiveDriverDescriptor(
                sessionId, ActiveEngine.WEB.name(), "LAUNCHED", null, "drv-nonlive", null, null, 1.0, 200L));

        assertTrue(McpSessionRegistry.closeSession(sessionId));
        verify(webMock).quit();
        assertFalse(Files.exists(McpSessionRegistry.descriptorPath(sessionId)));
        Path sessionDir = McpSessionRegistry.descriptorPath(sessionId).getParent();
        assertNotNull(sessionDir);
        assertFalse(Files.exists(sessionDir));
    }

    @Test
    void pruneExpiredRetainsLiveAndDeletesNonLive(@TempDir Path tempDir) {
        McpSessionRegistry.setSessionsBaseDir(tempDir);
        String liveId = "desc-prune-live";
        String launchedId = "desc-prune-launched";
        SHAFT.GUI.WebDriver liveWeb = mock(SHAFT.GUI.WebDriver.class);
        SHAFT.GUI.WebDriver launchedWeb = mock(SHAFT.GUI.WebDriver.class);

        McpSessionContext liveCtx = McpSessionRegistry.session(liveId);
        liveCtx.setIdleTtl(Duration.ofSeconds(10));
        liveCtx.setWebDriver(liveWeb);
        McpSessionRegistry.persistDriverDescriptor(new McpSessionRegistry.ActiveDriverDescriptor(
                liveId, ActiveEngine.WEB.name(), "LIVE", null, "live-p", null, null, 1.0, 300L));

        McpSessionContext launchedCtx = McpSessionRegistry.session(launchedId);
        launchedCtx.setIdleTtl(Duration.ofSeconds(10));
        launchedCtx.setWebDriver(launchedWeb);
        McpSessionRegistry.persistDriverDescriptor(new McpSessionRegistry.ActiveDriverDescriptor(
                launchedId, ActiveEngine.WEB.name(), "LAUNCHED", null, "launched-p", null, null, 1.0, 300L));

        int pruned = McpSessionRegistry.pruneExpired(Instant.now().plusSeconds(60));
        assertTrue(pruned >= 2);
        verify(liveWeb, never()).quit();
        verify(launchedWeb).quit();
        assertTrue(Files.isRegularFile(McpSessionRegistry.descriptorPath(liveId)));
        assertFalse(Files.exists(McpSessionRegistry.descriptorPath(launchedId)));
    }

    @Test
    void engineServiceRehydrateActionAndDeleteLeavesNonEmptyDir(@TempDir Path tempDir) throws IOException {
        McpSessionRegistry.setSessionsBaseDir(tempDir);
        EngineService engineService = new EngineService(mock(PlaywrightService.class), mock(MobileService.class));

        Map<String, Object> missing = engineService.manageSessions("rehydrate", "desc-missing", null);
        assertEquals(false, missing.get("rehydrated"));

        String sessionId = "desc-engine-rehydrate";
        McpSessionRegistry.persistDriverDescriptor(new McpSessionRegistry.ActiveDriverDescriptor(
                sessionId, "UNKNOWN_ENGINE", "LIVE", null, "drv-eng", null, null, null, 400L));
        Path sessionDir = McpSessionRegistry.descriptorPath(sessionId).getParent();
        assertNotNull(sessionDir);
        Path extraFile = sessionDir.resolve("keep.txt");
        Files.writeString(extraFile, "keep");

        Map<String, Object> restored = engineService.manageSessions("rehydrate", sessionId, 120);
        assertEquals(true, restored.get("rehydrated"));
        assertEquals(sessionId, restored.get("sessionId"));
        assertEquals("NONE", restored.get("activeEngine"));
        assertEquals("LIVE", restored.get("attachMode"));
        assertEquals(120L, restored.get("idleTtlSeconds"));

        assertTrue(McpSessionRegistry.deleteDriverDescriptor(sessionId));
        assertFalse(McpSessionRegistry.deleteDriverDescriptor(sessionId));
        assertTrue(Files.isRegularFile(extraFile));

        McpSessionContext ctx = McpSessionRegistry.existingSession(sessionId);
        assertNotNull(ctx);
        ctx.setActiveDriverDescriptor(null);
        McpSessionRegistry.closeSession(sessionId);
    }

    @Test
    void closingSessionContextClosesAllSshSessions() {
        McpSessionContext ctx = new McpSessionContext("ctx-ssh-close", false, Duration.ofMinutes(5));
        TerminalActions terminal = mock(TerminalActions.class);
        ctx.putSshSession(new McpSessionContext.SshSessionHandle(
                "ssh-1", "example.com", 22, "tester", "ssh-1", false, terminal));
        assertEquals(List.of("ssh-1"), ctx.sshSessionIds());

        ctx.setFocusedRegion("10,20,300,200");
        assertEquals("10,20,300,200", ctx.focusedRegion());
        ctx.close();
        verify(terminal).quit();
        assertTrue(ctx.sshSessionIds().isEmpty());
        assertNull(ctx.focusedRegion());
    }
}
