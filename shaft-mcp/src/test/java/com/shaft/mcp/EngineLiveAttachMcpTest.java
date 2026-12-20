package com.shaft.mcp;

import com.shaft.driver.BrowserLiveAttachFacade;
import com.shaft.driver.SHAFT;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.WebDriver;
import org.springframework.ai.tool.annotation.Tool;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EngineLiveAttachMcpTest {

    @AfterEach
    void tearDown() {
        McpSessionRegistry.setSessionsBaseDir(null);
        McpEngineSessionState.setActiveEngine(null);
        SHAFT.Properties.clearForCurrentThread();
    }

    @Test
    void liveAttachOptionsRecordAndEmptyConstant() {
        assertNull(McpLiveAttachOptions.EMPTY.attachMode());
        assertNull(McpLiveAttachOptions.EMPTY.cdpEndpoint());
        assertNull(McpLiveAttachOptions.EMPTY.userDataDir());
        assertNull(McpLiveAttachOptions.EMPTY.profileName());
        assertNull(McpLiveAttachOptions.EMPTY.allowNonLoopbackCdp());
        assertNull(McpLiveAttachOptions.EMPTY.attachConsentTimeoutMs());

        McpLiveAttachOptions opts = new McpLiveAttachOptions(
                "LIVE_CDP_ENDPOINT", "ws://127.0.0.1:9222/devtools/browser/1",
                "/tmp/chrome", "qa", true, 5000);
        assertEquals("LIVE_CDP_ENDPOINT", opts.attachMode());
        assertEquals("ws://127.0.0.1:9222/devtools/browser/1", opts.cdpEndpoint());
        assertEquals("/tmp/chrome", opts.userDataDir());
        assertEquals("qa", opts.profileName());
        assertEquals(true, opts.allowNonLoopbackCdp());
        assertEquals(5000, opts.attachConsentTimeoutMs());
    }

    @Test
    void autoConnectDiscoversDevToolsActivePortAndPersistsLiveDescriptor(@TempDir Path tempDir) throws Exception {
        McpSessionRegistry.setSessionsBaseDir(tempDir.resolve("sessions"));
        Path userDataDir = Files.createDirectories(tempDir.resolve("chrome-data"));
        Files.writeString(userDataDir.resolve("DevToolsActivePort"), "9333\n/devtools/browser/abc-123\n");

        PlaywrightService pw = mock(PlaywrightService.class);
        EngineService engine = new EngineService(pw, mock(MobileService.class));

        String sessionId = "live-auto-1";
        McpLiveAttachOptions opts = new McpLiveAttachOptions(
                "LIVE_CHROME_AUTO_CONNECT", null, userDataDir.toString(), null, false, 10_000);
        engine.initializeDriver(
                BrowserType.CHROME, ActiveEngine.PLAYWRIGHT, null, true,
                null, null, null, null, true, false, false, sessionId, opts);

        verify(pw).initialize("CHROME", true);
        McpSessionContext stagedCtx = McpSessionRegistry.existingSession(sessionId);
        assertNotNull(stagedCtx);
        assertTrue(stagedCtx.isLiveAttach());
        McpSessionRegistry.ActiveDriverDescriptor desc = McpSessionRegistry.loadDriverDescriptor(sessionId);
        assertNotNull(desc);
        assertEquals("LIVE", desc.attachMode());
        assertEquals("PLAYWRIGHT", desc.engine());
        assertEquals("ws://127.0.0.1:9333/devtools/browser/abc-123", desc.cdpWsEndpoint());
        assertTrue(desc.updatedAtEpochMs() > 0L);

        // Missing DevToolsActivePort fails closed.
        Path emptyDir = Files.createDirectories(tempDir.resolve("empty-chrome"));
        McpLiveAttachOptions missing = new McpLiveAttachOptions(
                "LIVE_CHROME_AUTO_CONNECT", null, emptyDir.toString(), null, false, null);
        assertThrows(IllegalStateException.class, () -> engine.initializeDriver(
                BrowserType.CHROME, ActiveEngine.PLAYWRIGHT, null, true,
                null, null, null, null, true, false, false, "live-auto-missing", missing));

        // Clean up descriptor after test.
        McpSessionContext ctx = McpSessionRegistry.existingSession(sessionId);
        if (ctx != null) {
            ctx.setActiveDriverDescriptor(null);
        }
        McpSessionRegistry.closeSession(sessionId);
    }

    @Test
    void cdpEndpointValidationAndPersistentProfileAndOverloads(@TempDir Path tempDir) throws Exception {
        McpSessionRegistry.setSessionsBaseDir(tempDir.resolve("sessions"));
        PlaywrightService pw = mock(PlaywrightService.class);
        EngineService engine = new EngineService(pw, mock(MobileService.class));

        // Reject unknown attach mode and invalid timeout.
        assertThrows(IllegalArgumentException.class, () -> engine.initializeDriver(
                BrowserType.CHROME, ActiveEngine.PLAYWRIGHT, null, true,
                null, null, null, null, true, false, false, "bad-mode",
                new McpLiveAttachOptions("BOGUS", null, null, null, false, null)));
        assertThrows(IllegalArgumentException.class, () -> engine.initializeDriver(
                BrowserType.CHROME, ActiveEngine.PLAYWRIGHT, null, true,
                null, null, null, null, true, false, false, "bad-timeout",
                new McpLiveAttachOptions("LAUNCH", null, null, null, false, 0)));

        // Non-loopback CDP blocked unless explicitly allowed.
        assertThrows(IllegalArgumentException.class, () -> engine.initializeDriver(
                BrowserType.CHROME, ActiveEngine.PLAYWRIGHT, null, true,
                null, null, null, null, true, false, false, "cdp-remote-blocked",
                new McpLiveAttachOptions("LIVE_CDP_ENDPOINT", "wss://example.com:9222/devtools/browser/1",
                        null, null, false, null)));

        assertThrows(IllegalArgumentException.class, () -> engine.initializeDriver(
                BrowserType.CHROME, ActiveEngine.DESKTOP, null, true,
                null, null, null, null, true, false, false, "cdp-desktop-rejected",
                new McpLiveAttachOptions("LIVE_CDP_ENDPOINT", "ws://127.0.0.1:9222/devtools/browser/1",
                        null, null, false, null)));

        String remoteSession = "cdp-remote-ok";
        engine.initializeDriver(
                BrowserType.CHROME, ActiveEngine.PLAYWRIGHT, null, true,
                null, null, null, null, true, false, false, remoteSession,
                new McpLiveAttachOptions("LIVE_CDP_ENDPOINT", "wss://example.com:9222/devtools/browser/1",
                        null, null, true, 15_000));
        McpSessionRegistry.ActiveDriverDescriptor remoteDesc = McpSessionRegistry.loadDriverDescriptor(remoteSession);
        assertNotNull(remoteDesc);
        assertEquals("LIVE", remoteDesc.attachMode());
        assertEquals("wss://example.com:9222/devtools/browser/1", remoteDesc.cdpWsEndpoint());
        verify(pw).initialize("CHROME", true);

        // Path traversal in profileName rejected.
        assertThrows(IllegalArgumentException.class, () -> engine.initializeDriver(
                BrowserType.CHROME, ActiveEngine.PLAYWRIGHT, null, true,
                null, null, null, null, true, false, false, "prof-bad",
                new McpLiveAttachOptions("PERSISTENT_PROFILE", null, null, "../escape", false, null)));

        // PERSISTENT_PROFILE rejects non-WEB engines (no silent no-op for Playwright/Desktop).
        assertThrows(IllegalArgumentException.class, () -> engine.initializeDriver(
                BrowserType.CHROME, ActiveEngine.PLAYWRIGHT, null, true,
                null, null, null, null, true, false, false, "prof-pw-rejected",
                new McpLiveAttachOptions("PERSISTENT_PROFILE", null, null, "pw-prof", false, null)));

        String profileName = "mcp-test-profile-" + System.nanoTime();
        Path profileDir = Path.of(System.getProperty("user.home", "."), ".shaft", "browser-profiles", profileName);
        String profSession = "prof-ok";
        AtomicReference<Path> seenUserDataDir = new AtomicReference<>();
        McpEngineSessionState state = mock(McpEngineSessionState.class);
        EngineService webEngine = new EngineService(pw, mock(MobileService.class), state);
        doAnswer(inv -> {
            seenUserDataDir.set(BrowserLiveAttachFacade.currentPersistentUserDataDir());
            return null;
        }).when(state).initializeConfiguredDriver("CHROME", ActiveEngine.WEB);
        try {
            webEngine.initializeDriver(
                    BrowserType.CHROME, ActiveEngine.WEB, null, true,
                    null, null, null, null, true, false, false, profSession,
                    new McpLiveAttachOptions("PERSISTENT_PROFILE", null, null, profileName, false, null));
            assertTrue(Files.isDirectory(profileDir));
            assertEquals(profileDir, seenUserDataDir.get());
            assertNull(BrowserLiveAttachFacade.currentPersistentUserDataDir());
            McpSessionRegistry.ActiveDriverDescriptor profDesc = McpSessionRegistry.loadDriverDescriptor(profSession);
            assertNotNull(profDesc);
            assertEquals("PERSISTENT_PROFILE", profDesc.attachMode());
            verify(state).initializeConfiguredDriver("CHROME", ActiveEngine.WEB);
        } finally {
            Files.deleteIfExists(profileDir);
            McpSessionRegistry.closeSession(profSession);
        }

        // 12-arg overload delegates with null liveAttachOptions.
        engine.initializeDriver(
                BrowserType.FIREFOX, ActiveEngine.PLAYWRIGHT, null, true,
                null, null, null, null, true, false, false, "overload-12");
        verify(pw).initialize("FIREFOX", true);
        McpSessionRegistry.closeSession("overload-12");

        McpSessionContext remoteCtx = McpSessionRegistry.existingSession(remoteSession);
        if (remoteCtx != null) {
            remoteCtx.setActiveDriverDescriptor(null);
        }
        McpSessionRegistry.closeSession(remoteSession);
    }

    @Test
    void quitDriverDetachesLiveSessionAndPreservesDescriptorForRehydrate(@TempDir Path tempDir) throws Exception {
        McpSessionRegistry.setSessionsBaseDir(tempDir.resolve("sessions"));
        PlaywrightService pw = mock(PlaywrightService.class);
        EngineService engine = new EngineService(pw, mock(MobileService.class));

        String sessionId = "live-detach-1";
        SHAFT.GUI.WebDriver webMock = mock(SHAFT.GUI.WebDriver.class);
        SHAFT.GUI.Playwright pwMock = mock(SHAFT.GUI.Playwright.class);
        WebDriver rawMock = mock(WebDriver.class);
        when(webMock.getDriver()).thenReturn(rawMock);

        McpSessionRegistry.runInScope(sessionId, false, () -> {
            McpSessionContext ctx = McpSessionRegistry.currentSession();
            ctx.setActiveEngine(ActiveEngine.WEB);
            ctx.setWebDriver(webMock);
            ctx.setPlaywrightDriver(pwMock);
            McpSessionRegistry.persistDriverDescriptor(new McpSessionRegistry.ActiveDriverDescriptor(
                    sessionId, ActiveEngine.WEB.name(), McpSessionRegistry.ATTACH_MODE_LIVE,
                    null, null, "ws://127.0.0.1:9222/devtools/browser/live", null, 1.0, 500L));
            engine.quitDriver();
            assertNull(ctx.webDriver());
            assertNull(ctx.playwrightDriver());
            assertEquals(ActiveEngine.NONE, ctx.activeEngine());
            assertNotNull(ctx.activeDriverDescriptor());
        });

        verify(webMock, never()).quit();
        verify(pwMock, never()).quit();
        verify(pw, never()).quit();
        assertTrue(Files.isRegularFile(McpSessionRegistry.descriptorPath(sessionId)));

        Map<String, Object> rehydrated = engine.manageSessions("rehydrate", sessionId, null);
        assertEquals(true, rehydrated.get("rehydrated"));
        assertEquals("LIVE", rehydrated.get("attachMode"));

        // Direct WebDriver marked live-attached via BrowserLiveAttachFacade is also detach-only.
        String directSession = "live-direct-marker";
        SHAFT.GUI.WebDriver markedWeb = mock(SHAFT.GUI.WebDriver.class);
        WebDriver markedRaw = mock(WebDriver.class);
        when(markedWeb.getDriver()).thenReturn(markedRaw);
        BrowserLiveAttachFacade.markAttachMode(markedRaw, BrowserLiveAttachFacade.AttachMode.LIVE_CDP_ENDPOINT);
        try {
            McpSessionRegistry.runInScope(directSession, false, () -> {
                McpSessionContext ctx = McpSessionRegistry.currentSession();
                ctx.setActiveEngine(ActiveEngine.WEB);
                ctx.setWebDriver(markedWeb);
                McpEngineSessionState.shared().quitWebDriver();
                assertNull(ctx.webDriver());
                assertEquals(ActiveEngine.NONE, ctx.activeEngine());
            });
            verify(markedWeb, never()).quit();
        } finally {
            BrowserLiveAttachFacade.clearAttachMode(markedRaw);
            McpSessionRegistry.closeSession(directSession);
        }

        // Verify @Tool description advertises rehydrate.
        Method manageMethod = EngineService.class.getMethod("manageSessions", String.class, String.class, Integer.class);
        Tool tool = manageMethod.getAnnotation(Tool.class);
        assertNotNull(tool);
        assertTrue(tool.description().contains("rehydrate"));
        assertFalse(tool.description().isBlank());

        McpSessionContext ctx = McpSessionRegistry.existingSession(sessionId);
        if (ctx != null) {
            ctx.setActiveDriverDescriptor(null);
        }
        McpSessionRegistry.closeSession(sessionId);
    }

    @Test
    void closeAndPruneNeverQuitDirectMarkerLiveAttachedWebDriver(@TempDir Path tempDir) {
        McpSessionRegistry.setSessionsBaseDir(tempDir.resolve("sessions"));
        String closeSessionId = "live-direct-close";
        String pruneSessionId = "live-direct-prune";
        SHAFT.GUI.WebDriver closeWeb = mock(SHAFT.GUI.WebDriver.class);
        WebDriver closeRaw = mock(WebDriver.class);
        when(closeWeb.getDriver()).thenReturn(closeRaw);
        SHAFT.GUI.WebDriver pruneWeb = mock(SHAFT.GUI.WebDriver.class);
        WebDriver pruneRaw = mock(WebDriver.class);
        when(pruneWeb.getDriver()).thenReturn(pruneRaw);

        BrowserLiveAttachFacade.markAttachMode(closeRaw, BrowserLiveAttachFacade.AttachMode.LIVE_CDP_ENDPOINT);
        BrowserLiveAttachFacade.markAttachMode(pruneRaw, BrowserLiveAttachFacade.AttachMode.LIVE_CHROME_AUTO_CONNECT);
        try {
            McpSessionContext closeCtx = McpSessionRegistry.session(closeSessionId);
            closeCtx.setActiveEngine(ActiveEngine.WEB);
            closeCtx.setWebDriver(closeWeb);
            assertTrue(McpSessionRegistry.closeSession(closeSessionId));
            verify(closeWeb, never()).quit();
            assertNull(McpSessionRegistry.existingSession(closeSessionId));

            McpSessionContext pruneCtx = McpSessionRegistry.session(pruneSessionId);
            pruneCtx.setIdleTtl(Duration.ofSeconds(5));
            pruneCtx.setActiveEngine(ActiveEngine.WEB);
            pruneCtx.setWebDriver(pruneWeb);
            int pruned = McpSessionRegistry.pruneExpired(Instant.now().plusSeconds(30));
            assertTrue(pruned >= 1);
            verify(pruneWeb, never()).quit();
            assertNull(McpSessionRegistry.existingSession(pruneSessionId));
        } finally {
            BrowserLiveAttachFacade.clearAttachMode(closeRaw);
            BrowserLiveAttachFacade.clearAttachMode(pruneRaw);
        }
    }
}
