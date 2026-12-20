package com.shaft.driver;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.WebDriver;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class BrowserLiveAttachFacadeTest {

    @Test
    void attachModeAndDriverLifecycleRoundTrip() {
        assertFalse(BrowserLiveAttachFacade.AttachMode.LAUNCH.isLive());
        assertFalse(BrowserLiveAttachFacade.AttachMode.PERSISTENT_PROFILE.isLive());
        assertTrue(BrowserLiveAttachFacade.AttachMode.LIVE_CHROME_AUTO_CONNECT.isLive());
        assertTrue(BrowserLiveAttachFacade.AttachMode.LIVE_CDP_ENDPOINT.isLive());

        WebDriver driver = mock(WebDriver.class);
        assertEquals(BrowserLiveAttachFacade.AttachMode.LAUNCH, BrowserLiveAttachFacade.getAttachMode(driver));
        assertFalse(BrowserLiveAttachFacade.isLiveAttached(driver));

        BrowserLiveAttachFacade.markAttachMode(driver, BrowserLiveAttachFacade.AttachMode.LIVE_CDP_ENDPOINT);
        assertEquals(BrowserLiveAttachFacade.AttachMode.LIVE_CDP_ENDPOINT, BrowserLiveAttachFacade.getAttachMode(driver));
        assertTrue(BrowserLiveAttachFacade.isLiveAttached(driver));

        BrowserLiveAttachFacade.markAttachMode(driver, BrowserLiveAttachFacade.AttachMode.PERSISTENT_PROFILE);
        assertEquals(BrowserLiveAttachFacade.AttachMode.PERSISTENT_PROFILE, BrowserLiveAttachFacade.getAttachMode(driver));
        assertFalse(BrowserLiveAttachFacade.isLiveAttached(driver));

        BrowserLiveAttachFacade.clearAttachMode(driver);
        assertEquals(BrowserLiveAttachFacade.AttachMode.LAUNCH, BrowserLiveAttachFacade.getAttachMode(driver));
        BrowserLiveAttachFacade.markAttachMode(driver, null);
        assertFalse(BrowserLiveAttachFacade.isLiveAttached(null));
    }

    @Test
    void validatesCdpTimeoutAndProfileAndDiscoversActivePort(@TempDir Path tempDir) throws IOException {
        URI uri = BrowserLiveAttachFacade.validateCdpEndpoint("ws://127.0.0.1:9222/devtools/browser/abc", false);
        assertEquals(9222, uri.getPort());
        assertThrows(IllegalArgumentException.class,
                () -> BrowserLiveAttachFacade.validateCdpEndpoint("ws://example.com:9222/devtools/browser/abc", false));
        assertEquals(15_000, BrowserLiveAttachFacade.DEFAULT_ATTACH_CONSENT_TIMEOUT_MS);
        assertEquals(5_000, BrowserLiveAttachFacade.validateAttachConsentTimeoutMs(5_000));

        Path portFile = tempDir.resolve("DevToolsActivePort");
        Files.writeString(portFile, "9333\n/devtools/browser/test-id\n", StandardCharsets.UTF_8);
        Optional<BrowserLiveAttachFacade.DevToolsActivePort> found =
                BrowserLiveAttachFacade.discoverDevToolsActivePort(tempDir.toString());
        assertTrue(found.isPresent());
        assertEquals(9333, found.get().port());
        assertEquals("ws://127.0.0.1:9333/devtools/browser/test-id", found.get().webSocketUrl());
        assertEquals("/devtools/browser/test-id", found.get().wsPath());
        assertEquals(portFile, found.get().sourceFile());

        String profileName = "facade-test-" + System.nanoTime();
        Path profileDir = BrowserLiveAttachFacade.resolvePersistentProfileDir(profileName);
        try {
            assertTrue(Files.isDirectory(profileDir));
            assertEquals(profileName, profileDir.getFileName().toString());
            BrowserLiveAttachFacade.withPersistentUserDataDir(profileDir, () ->
                    assertEquals(profileDir, BrowserLiveAttachFacade.currentPersistentUserDataDir()));
            assertEquals(null, BrowserLiveAttachFacade.currentPersistentUserDataDir());

            assertThrows(NullPointerException.class,
                    () -> BrowserLiveAttachFacade.withLiveCdp(null, "ws://127.0.0.1:9222/devtools/browser/live", () -> { }));
            BrowserLiveAttachFacade.withLiveCdp(
                    BrowserLiveAttachFacade.AttachMode.LIVE_CDP_ENDPOINT,
                    "ws://127.0.0.1:9222/devtools/browser/live",
                    () -> {
                        assertEquals("ws://127.0.0.1:9222/devtools/browser/live",
                                BrowserLiveAttachFacade.currentLiveCdpEndpoint());
                        assertEquals("127.0.0.1:9222", BrowserLiveAttachFacade.currentLiveDebuggerAddress());
                        assertEquals(BrowserLiveAttachFacade.AttachMode.LIVE_CDP_ENDPOINT,
                                BrowserLiveAttachFacade.currentLiveAttachMode());
                    });
            assertEquals(null, BrowserLiveAttachFacade.currentLiveCdpEndpoint());
            assertEquals(BrowserLiveAttachFacade.AttachMode.LAUNCH, BrowserLiveAttachFacade.currentLiveAttachMode());
        } finally {
            Files.deleteIfExists(profileDir);
        }
    }
}
