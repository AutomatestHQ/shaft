package com.shaft.driver;

import com.shaft.driver.internal.DriverFactory.WindowsTopLevelWindowEnumerator;
import org.jspecify.annotations.Nullable;
import org.openqa.selenium.MutableCapabilities;
import org.openqa.selenium.remote.CapabilityType;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Public facade for desktop window enumeration and live-attach capability configuration across
 * Windows (Wincore), macOS (Mac2), Linux (AT-SPI2), Android, and iOS so downstream modules such
 * as {@code shaft-mcp} never import {@code com.shaft.driver.internal..}.
 */
public final class MobileLiveAttachFacade {
    /** Warning code thrown or reported when a target Windows window is elevated (UIPI blocked). */
    public static final String ELEVATED_TARGET_UIPI_BLOCKED =
            WindowsTopLevelWindowEnumerator.ELEVATED_TARGET_UIPI_BLOCKED;

    /** Guidance note attached to Linux AT-SPI2 sessions (including Electron apps). */
    public static final String LINUX_ATSPI2_HINT =
            "Ensure the AT-SPI2 accessibility bus is active; launch Electron apps with --force-renderer-accessibility.";

    private static final int MIN_PORT = 1;
    private static final int MAX_PORT = 65_535;
    private static final ThreadLocal<@Nullable LiveAttachOptions> LIVE_ATTACH_OPTIONS = new ThreadLocal<>();

    /**
     * Public snapshot of a visible top-level Windows window.
     *
     * @param hwndHex     hexadecimal window handle string ({@code 0x...})
     * @param pid         owning process ID
     * @param title       window title text
     * @param processName executable base name
     * @param elevated    {@code true} when the target process is elevated
     * @param warningCode {@link #ELEVATED_TARGET_UIPI_BLOCKED} when {@code elevated} is {@code true}, else {@code ""}
     */
    public record WindowInfo(
            String hwndHex,
            long pid,
            String title,
            String processName,
            boolean elevated,
            String warningCode) {

        /** Normalizes nullable strings and enforces the UIPI warning code invariant. */
        public WindowInfo {
            hwndHex = hwndHex == null ? "" : hwndHex;
            title = title == null ? "" : title;
            processName = processName == null ? "" : processName;
            warningCode = WindowsTopLevelWindowEnumerator.classifyUipi(elevated);
        }
    }

    /**
     * Thread-scoped mobile and desktop live-attach options.
     *
     * @param attachMode         {@code "LIVE"} or {@code "LIVE_ATTACH"} to enable detach/zero-reset behavior
     * @param webDriverAgentUrl  optional pre-running iOS WebDriverAgent URL
     * @param usePreinstalledWDA optional iOS {@code appium:usePreinstalledWDA} flag
     * @param systemPort         optional Android UiAutomator2 per-worker {@code systemPort}
     * @param wdaLocalPort       optional iOS per-worker {@code wdaLocalPort}
     * @param chromedriverPort   optional Android per-worker {@code chromedriverPort}
     * @param displayId          optional Android {@code displayId}
     * @param appTopLevelWindow  optional Windows hexadecimal HWND ({@code 0x...})
     * @param skipAppKill        optional macOS {@code appium:skipAppKill} flag
     */
    public record LiveAttachOptions(
            @Nullable String attachMode,
            @Nullable String webDriverAgentUrl,
            @Nullable Boolean usePreinstalledWDA,
            @Nullable Integer systemPort,
            @Nullable Integer wdaLocalPort,
            @Nullable Integer chromedriverPort,
            @Nullable Integer displayId,
            @Nullable String appTopLevelWindow,
            @Nullable Boolean skipAppKill) {

        /**
         * Returns {@code true} when {@code attachMode} requests live attachment without app reset.
         *
         * @return {@code true} for {@code LIVE} or {@code LIVE_ATTACH} (case-insensitive)
         */
        public boolean isLive() {
            if (attachMode == null) {
                return false;
            }
            String normalized = attachMode.trim();
            return "LIVE".equalsIgnoreCase(normalized) || "LIVE_ATTACH".equalsIgnoreCase(normalized);
        }
    }

    private MobileLiveAttachFacade() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Executes {@code action} with the given thread-local {@link LiveAttachOptions} active,
     * restoring the previous thread state on exit.
     *
     * @param options live-attach options to bind, or {@code null} to clear temporarily
     * @param action  action to execute
     */
    public static void withLiveAttachOptions(@Nullable LiveAttachOptions options, Runnable action) {
        Objects.requireNonNull(action, "action must not be null");
        LiveAttachOptions previous = LIVE_ATTACH_OPTIONS.get();
        setThreadLocalOptions(options);
        try {
            action.run();
        } finally {
            setThreadLocalOptions(previous);
        }
    }

    /**
     * Returns the current thread's bound {@link LiveAttachOptions}, if any.
     *
     * @return current thread's live-attach options or {@code null}
     */
    public static @Nullable LiveAttachOptions currentLiveAttachOptions() {
        return LIVE_ATTACH_OPTIONS.get();
    }

    /**
     * Applies Windows Wincore desktop automation capabilities, refusing elevated targets blocked by UIPI.
     *
     * @param capabilities      mutable capabilities object to update
     * @param appTopLevelWindow optional hexadecimal HWND ({@code 0x...}) to attach to
     * @param elevated          {@code true} if the target window runs elevated and is blocked by UIPI
     * @return the updated {@code capabilities}
     * @throws IllegalStateException    if {@code elevated} is {@code true}
     * @throws IllegalArgumentException if {@code appTopLevelWindow} is non-null and not a valid non-zero hex handle
     */
    public static MutableCapabilities applyWincoreCapabilities(
            MutableCapabilities capabilities,
            @Nullable String appTopLevelWindow,
            boolean elevated) {
        Objects.requireNonNull(capabilities, "capabilities must not be null");
        if (elevated) {
            throw new IllegalStateException(
                    ELEVATED_TARGET_UIPI_BLOCKED + ": Cannot attach to an elevated Windows target under UIPI.");
        }
        capabilities.setCapability(CapabilityType.PLATFORM_NAME, "Windows");
        capabilities.setCapability("appium:automationName", "Wincore");
        if (appTopLevelWindow != null) {
            capabilities.setCapability(
                    "appium:appTopLevelWindow",
                    WindowsTopLevelWindowEnumerator.normalizeHwndHex(appTopLevelWindow));
        }
        return capabilities;
    }

    /**
     * Applies macOS Mac2 desktop automation capabilities.
     *
     * @param capabilities mutable capabilities object to update
     * @param skipAppKill  whether Appium should avoid terminating the app on session teardown
     * @return the updated {@code capabilities}
     */
    public static MutableCapabilities applyMac2Capabilities(MutableCapabilities capabilities, boolean skipAppKill) {
        Objects.requireNonNull(capabilities, "capabilities must not be null");
        capabilities.setCapability(CapabilityType.PLATFORM_NAME, "macOS");
        capabilities.setCapability("appium:automationName", "Mac2");
        capabilities.setCapability("appium:skipAppKill", skipAppKill);
        return capabilities;
    }

    /**
     * Applies Linux AT-SPI2 desktop automation capabilities.
     *
     * @param capabilities   mutable capabilities object to update
     * @param attachExisting whether to attach to an existing process with {@code appium:noReset=true}
     * @return the updated {@code capabilities}
     */
    public static MutableCapabilities applyLinuxCapabilities(
            MutableCapabilities capabilities, boolean attachExisting) {
        Objects.requireNonNull(capabilities, "capabilities must not be null");
        capabilities.setCapability(CapabilityType.PLATFORM_NAME, "Linux");
        capabilities.setCapability("appium:automationName", "Linux");
        if (attachExisting) {
            capabilities.setCapability("appium:noReset", true);
        }
        capabilities.setCapability("shaft:accessibilityHint", LINUX_ATSPI2_HINT);
        return capabilities;
    }

    /**
     * Applies zero-reset live-attach flags and platform-specific port/attach overrides to {@code capabilities}.
     *
     * @param capabilities mutable capabilities object to update
     * @param platformName target platform name (e.g., {@code "android"}, {@code "ios"}, {@code "windows"})
     * @param options      live-attach configuration
     * @return the updated {@code capabilities}
     */
    public static MutableCapabilities applyMobileLiveAttachCapabilities(
            MutableCapabilities capabilities,
            @Nullable String platformName,
            LiveAttachOptions options) {
        Objects.requireNonNull(capabilities, "capabilities must not be null");
        Objects.requireNonNull(options, "options must not be null");
        if (options.isLive()) {
            capabilities.setCapability("appium:forceAppLaunch", false);
            capabilities.setCapability("appium:noReset", true);
            capabilities.setCapability("appium:shouldTerminateApp", false);
            capabilities.setCapability("appium:autoLaunch", false);
        }
        String normalizedPlatform = platformName == null ? "" : platformName.trim().toLowerCase(Locale.ROOT);
        if ("android".equals(normalizedPlatform)) {
            applyAndroidLiveAttachOptions(capabilities, options);
        } else if ("ios".equals(normalizedPlatform)) {
            applyIosLiveAttachOptions(capabilities, options);
        } else {
            applyDesktopLiveAttachOptions(capabilities, options);
        }
        return capabilities;
    }

    /**
     * Enumerates visible top-level Windows windows (returns an empty list on non-Windows hosts).
     *
     * @return immutable list of discovered windows
     */
    public static List<WindowInfo> enumerateWindows() {
        return WindowsTopLevelWindowEnumerator.enumerateTopLevelWindows().stream()
                .map(window -> new WindowInfo(
                        window.hwndHex(),
                        window.pid(),
                        window.title(),
                        window.processName(),
                        window.elevated(),
                        window.warningCode()))
                .toList();
    }

    private static void setThreadLocalOptions(@Nullable LiveAttachOptions options) {
        if (options == null) {
            LIVE_ATTACH_OPTIONS.remove();
        } else {
            LIVE_ATTACH_OPTIONS.set(options);
        }
    }

    private static void applyAndroidLiveAttachOptions(MutableCapabilities capabilities, LiveAttachOptions options) {
        if (options.isLive()) {
            capabilities.setCapability("appium:dontStopAppOnReset", true);
        }
        setValidatedPort(capabilities, "appium:systemPort", options.systemPort());
        setValidatedPort(capabilities, "appium:chromedriverPort", options.chromedriverPort());
        Integer displayId = options.displayId();
        if (displayId != null) {
            if (displayId < 0) {
                throw new IllegalArgumentException("displayId must be non-negative: " + displayId);
            }
            capabilities.setCapability("appium:displayId", displayId);
        }
    }

    private static void applyIosLiveAttachOptions(MutableCapabilities capabilities, LiveAttachOptions options) {
        String webDriverAgentUrl = options.webDriverAgentUrl();
        if (webDriverAgentUrl != null && !webDriverAgentUrl.isBlank()) {
            capabilities.setCapability("appium:webDriverAgentUrl", validateWdaUrl(webDriverAgentUrl));
        }
        Boolean usePreinstalledWDA = options.usePreinstalledWDA();
        if (usePreinstalledWDA != null) {
            capabilities.setCapability("appium:usePreinstalledWDA", usePreinstalledWDA);
        }
        setValidatedPort(capabilities, "appium:wdaLocalPort", options.wdaLocalPort());
    }

    private static void applyDesktopLiveAttachOptions(MutableCapabilities capabilities, LiveAttachOptions options) {
        if (options.appTopLevelWindow() != null) {
            capabilities.setCapability(
                    "appium:appTopLevelWindow",
                    WindowsTopLevelWindowEnumerator.normalizeHwndHex(options.appTopLevelWindow()));
        }
        if (options.skipAppKill() != null) {
            capabilities.setCapability("appium:skipAppKill", options.skipAppKill());
        }
    }

    private static void setValidatedPort(MutableCapabilities capabilities, String key, @Nullable Integer port) {
        if (port == null) {
            return;
        }
        if (port < MIN_PORT || port > MAX_PORT) {
            throw new IllegalArgumentException(key + " out of range (1..65535): " + port);
        }
        capabilities.setCapability(key, port);
    }

    private static String validateWdaUrl(String rawUrl) {
        String trimmed = rawUrl.trim();
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid webDriverAgentUrl: " + rawUrl, e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ((!"http".equals(scheme) && !"https".equals(scheme))
                || uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException(
                    "webDriverAgentUrl must be an http/https URL with a non-empty host: " + rawUrl);
        }
        return trimmed;
    }
}
