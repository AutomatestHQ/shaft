package com.shaft.driver;

import com.shaft.driver.internal.DriverFactory.BrowserLiveAttachResolver;
import org.jspecify.annotations.Nullable;
import org.openqa.selenium.WebDriver;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Public facade over {@link BrowserLiveAttachResolver} for downstream modules such as
 * {@code shaft-mcp} so they never import {@code com.shaft.driver.internal..}.
 */
public final class BrowserLiveAttachFacade {
    /** Default timeout in milliseconds when waiting for interactive browser attach consent. */
    public static final int DEFAULT_ATTACH_CONSENT_TIMEOUT_MS =
            BrowserLiveAttachResolver.DEFAULT_ATTACH_CONSENT_TIMEOUT_MS;

    /** Public ownership/attachment mode mirroring {@link BrowserLiveAttachResolver.AttachMode}. */
    public enum AttachMode {
        /** SHAFT launches and owns the browser process (default). */
        LAUNCH,
        /** SHAFT attaches to an existing Chromium browser discovered via {@code DevToolsActivePort}. */
        LIVE_CHROME_AUTO_CONNECT,
        /** SHAFT attaches to an existing browser through an explicit CDP endpoint URI. */
        LIVE_CDP_ENDPOINT,
        /** SHAFT launches a browser backed by an isolated persistent profile directory. */
        PERSISTENT_PROFILE;

        /** Returns {@code true} when SHAFT must detach without killing the user's browser process. */
        public boolean isLive() {
            return this == LIVE_CHROME_AUTO_CONNECT || this == LIVE_CDP_ENDPOINT;
        }

        private BrowserLiveAttachResolver.AttachMode toInternal() {
            return switch (this) {
                case LAUNCH -> BrowserLiveAttachResolver.AttachMode.LAUNCH;
                case LIVE_CHROME_AUTO_CONNECT -> BrowserLiveAttachResolver.AttachMode.LIVE_CHROME_AUTO_CONNECT;
                case LIVE_CDP_ENDPOINT -> BrowserLiveAttachResolver.AttachMode.LIVE_CDP_ENDPOINT;
                case PERSISTENT_PROFILE -> BrowserLiveAttachResolver.AttachMode.PERSISTENT_PROFILE;
            };
        }

        private static AttachMode fromInternal(BrowserLiveAttachResolver.AttachMode mode) {
            return switch (mode) {
                case LAUNCH -> LAUNCH;
                case LIVE_CHROME_AUTO_CONNECT -> LIVE_CHROME_AUTO_CONNECT;
                case LIVE_CDP_ENDPOINT -> LIVE_CDP_ENDPOINT;
                case PERSISTENT_PROFILE -> PERSISTENT_PROFILE;
            };
        }
    }

    /** Public parsed representation of a Chromium {@code DevToolsActivePort} file. */
    public record DevToolsActivePort(int port, String wsPath, String webSocketUrl, Path sourceFile) {
    }

    private BrowserLiveAttachFacade() {
        throw new IllegalStateException("Utility class");
    }

    /** Discovers and parses {@code DevToolsActivePort} without probing {@code /json/version}. */
    public static Optional<DevToolsActivePort> discoverDevToolsActivePort(@Nullable String userDataDir)
            throws IOException {
        return BrowserLiveAttachResolver.discoverDevToolsActivePort(userDataDir)
                .map(found -> new DevToolsActivePort(
                        found.port(), found.wsPath(), found.webSocketUrl(), found.sourceFile()));
    }

    /** Validates an explicit CDP endpoint URI, blocking non-loopback hosts unless opted in. */
    public static URI validateCdpEndpoint(String endpoint, boolean allowNonLoopback) {
        return BrowserLiveAttachResolver.validateCdpEndpoint(endpoint, allowNonLoopback);
    }

    /** Resolves and creates an isolated {@code 0700} persistent browser profile directory. */
    public static Path resolvePersistentProfileDir(String profileName) throws IOException {
        return BrowserLiveAttachResolver.resolvePersistentProfileDir(profileName);
    }

    /** Validates an attach-consent timeout in milliseconds. */
    public static int validateAttachConsentTimeoutMs(int timeoutMs) {
        return BrowserLiveAttachResolver.validateAttachConsentTimeoutMs(timeoutMs);
    }

    /** Marks the attachment mode for a live or owned {@link WebDriver} instance. */
    public static void markAttachMode(WebDriver driver, @Nullable AttachMode mode) {
        BrowserLiveAttachResolver.markAttachMode(driver, mode == null ? null : mode.toInternal());
    }

    /** Returns the recorded attachment mode for a {@link WebDriver} instance. */
    public static AttachMode getAttachMode(@Nullable WebDriver driver) {
        return AttachMode.fromInternal(BrowserLiveAttachResolver.getAttachMode(driver));
    }

    /** Returns {@code true} when {@code driver} is marked as live-attached (detach-only teardown). */
    public static boolean isLiveAttached(@Nullable WebDriver driver) {
        return BrowserLiveAttachResolver.isLiveAttached(driver);
    }

    /** Clears recorded attachment metadata for {@code driver}. */
    public static void clearAttachMode(@Nullable WebDriver driver) {
        BrowserLiveAttachResolver.clearAttachMode(driver);
    }

    /** Runs {@code action} with a thread-local Chromium {@code --user-data-dir} override. */
    public static void withPersistentUserDataDir(Path userDataDir, Runnable action) {
        BrowserLiveAttachResolver.withPersistentUserDataDir(userDataDir, action);
    }

    /** Returns the current thread's persistent Chromium {@code --user-data-dir} override, if any. */
    public static @Nullable Path currentPersistentUserDataDir() {
        return BrowserLiveAttachResolver.currentPersistentUserDataDir();
    }

    /** Runs {@code action} with a thread-local live CDP endpoint for Playwright/Selenium attach. */
    public static void withLiveCdp(AttachMode mode, String cdpEndpoint, Runnable action) {
        BrowserLiveAttachResolver.withLiveCdp(
                java.util.Objects.requireNonNull(mode, "mode").toInternal(), cdpEndpoint, action);
    }

    /** Returns the current live CDP endpoint, or {@code null} when SHAFT owns the browser process. */
    public static @Nullable String currentLiveCdpEndpoint() {
        return BrowserLiveAttachResolver.currentLiveCdpEndpoint();
    }

    /** Returns the current Selenium {@code debuggerAddress} ({@code host:port}), or {@code null}. */
    public static @Nullable String currentLiveDebuggerAddress() {
        return BrowserLiveAttachResolver.currentLiveDebuggerAddress();
    }

    /** Returns the current live attach mode, or {@link AttachMode#LAUNCH} when unset. */
    public static AttachMode currentLiveAttachMode() {
        return AttachMode.fromInternal(BrowserLiveAttachResolver.currentLiveAttachMode());
    }
}
