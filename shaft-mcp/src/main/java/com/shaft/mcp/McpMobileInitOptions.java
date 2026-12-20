package com.shaft.mcp;

import com.shaft.driver.MobileLiveAttachFacade;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Optional nested mobile-session request object accepted by {@code driver_initialize} when
 * {@code engine} selects {@link ActiveEngine#MOBILE_NATIVE} or {@link ActiveEngine#MOBILE_WEB}
 * (design doc amendment A9): carries the union of the former {@code mobile_initialize_native} and
 * {@code mobile_initialize_web_emulation} tools' parameters. Every field is optional; unset fields
 * resolve from {@code SHAFT.Properties} exactly as the current mobile init tools do (blank/zero
 * values are passed straight through to {@link MobileService#initializeNative}/
 * {@link MobileService#initializeWebEmulation}, which already default them internally).
 *
 * @param targetUrl       web-emulation only: initial URL; blank leaves the browser on its startup page
 * @param browser         web-emulation only: browser name, defaults to CHROME
 * @param deviceName      web-emulation: Chrome/Edge emulated device name, defaults to Pixel 5;
 *                        native: emulator, simulator, or real device name
 * @param width           web-emulation only: custom device width; requires height
 * @param height          web-emulation only: custom device height; requires width
 * @param pixelRatio      web-emulation only: custom device pixel ratio
 * @param userAgent       web-emulation only: optional custom mobile user agent
 * @param headless        web-emulation only: whether the emulated browser should run headlessly
 * @param platformName    native only: Android or iOS
 * @param appiumServerUrl native only: Appium server URL; blank defaults to http://127.0.0.1:4723
 * @param automationName  native only: Appium automation name; blank selects UiAutomator2/XCUITest
 * @param platformVersion native only: optional platform version
 * @param udid            native only: optional device UDID
 * @param app             native only: optional app path or remote app URL
 * @param appPackage      native only: optional Android app package
 * @param appActivity     native only: optional Android app activity
 * @param bundleId        native only: optional iOS bundle identifier for installed apps
 * @param attachMode      optional attach mode (e.g. LAUNCH or LIVE/ATTACH)
 * @param webDriverAgentUrl optional pre-running iOS WebDriverAgent URL
 * @param usePreinstalledWDA optional flag to reuse an already-installed iOS WDA
 * @param systemPort      optional Android UiAutomator2 system port
 * @param wdaLocalPort    optional iOS WDA local forwarding port
 * @param chromedriverPort optional Android WebView chromedriver port
 * @param displayId       optional target Android display ID for multi-display devices
 */
public record McpMobileInitOptions(
        @ToolParam(required = false) @Nullable String targetUrl,
        @ToolParam(required = false) @Nullable String browser,
        @ToolParam(required = false) @Nullable String deviceName,
        @ToolParam(required = false) @Nullable Integer width,
        @ToolParam(required = false) @Nullable Integer height,
        @ToolParam(required = false) @Nullable Double pixelRatio,
        @ToolParam(required = false) @Nullable String userAgent,
        @ToolParam(required = false) @Nullable Boolean headless,
        @ToolParam(required = false) @Nullable String platformName,
        @ToolParam(required = false) @Nullable String appiumServerUrl,
        @ToolParam(required = false) @Nullable String automationName,
        @ToolParam(required = false) @Nullable String platformVersion,
        @ToolParam(required = false) @Nullable String udid,
        @ToolParam(required = false) @Nullable String app,
        @ToolParam(required = false) @Nullable String appPackage,
        @ToolParam(required = false) @Nullable String appActivity,
        @ToolParam(required = false) @Nullable String bundleId,
        @ToolParam(required = false) @Nullable String attachMode,
        @ToolParam(required = false) @Nullable String webDriverAgentUrl,
        @ToolParam(required = false) @Nullable Boolean usePreinstalledWDA,
        @ToolParam(required = false) @Nullable Integer systemPort,
        @ToolParam(required = false) @Nullable Integer wdaLocalPort,
        @ToolParam(required = false) @Nullable Integer chromedriverPort,
        @ToolParam(required = false) @Nullable Integer displayId) {

    /** Every field unset; equivalent to omitting {@code mobileOptions} entirely. */
    static final McpMobileInitOptions EMPTY = new McpMobileInitOptions(
            null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null);

    /** Backward-compatible 17-argument constructor defaulting the 7 Wave-2 live/port fields to {@code null}. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public McpMobileInitOptions(
            @Nullable String targetUrl,
            @Nullable String browser,
            @Nullable String deviceName,
            @Nullable Integer width,
            @Nullable Integer height,
            @Nullable Double pixelRatio,
            @Nullable String userAgent,
            @Nullable Boolean headless,
            @Nullable String platformName,
            @Nullable String appiumServerUrl,
            @Nullable String automationName,
            @Nullable String platformVersion,
            @Nullable String udid,
            @Nullable String app,
            @Nullable String appPackage,
            @Nullable String appActivity,
            @Nullable String bundleId) {
        this(targetUrl, browser, deviceName, width, height, pixelRatio, userAgent, headless,
                platformName, appiumServerUrl, automationName, platformVersion, udid,
                app, appPackage, appActivity, bundleId,
                null, null, null, null, null, null, null);
    }

    private static String text(@Nullable String value) {
        return value == null ? "" : value;
    }

    private static int intOrZero(@Nullable Integer value) {
        return value == null ? 0 : value;
    }

    private static double doubleOrZero(@Nullable Double value) {
        return value == null ? 0 : value;
    }

    private static boolean boolOrFalse(@Nullable Boolean value) {
        return Boolean.TRUE.equals(value);
    }

    /**
     * Applies this options object to a {@link MobileService}'s web-emulation initializer.
     *
     * @param mobileService target mobile service
     * @return the session result
     */
    McpMobileSessionResult initializeWebEmulation(MobileService mobileService) {
        return mobileService.initializeWebEmulation(
                text(targetUrl), text(browser), text(deviceName),
                intOrZero(width), intOrZero(height), doubleOrZero(pixelRatio),
                text(userAgent), boolOrFalse(headless));
    }

    /**
     * Applies this options object to a {@link MobileService}'s native Appium initializer, binding
     * any configured live-attach and port fields via {@link MobileLiveAttachFacade#withLiveAttachOptions}
     * for the duration of initialization and restoring the prior thread state afterward.
     *
     * @param mobileService target mobile service
     * @return the session result
     */
    McpMobileSessionResult initializeNative(MobileService mobileService) {
        MobileLiveAttachFacade.LiveAttachOptions liveOptions = toLiveAttachOptions();
        if (liveOptions == null) {
            return mobileService.initializeNative(
                    text(platformName), text(deviceName), text(appiumServerUrl), text(automationName),
                    text(platformVersion), text(udid), text(app), text(appPackage), text(appActivity), text(bundleId));
        }
        McpMobileSessionResult[] holder = new McpMobileSessionResult[1];
        MobileLiveAttachFacade.withLiveAttachOptions(liveOptions, () ->
                holder[0] = mobileService.initializeNative(
                        text(platformName), text(deviceName), text(appiumServerUrl), text(automationName),
                        text(platformVersion), text(udid), text(app), text(appPackage), text(appActivity), text(bundleId)));
        return holder[0];
    }

    MobileLiveAttachFacade.@Nullable LiveAttachOptions toLiveAttachOptions() {
        if (attachMode == null && webDriverAgentUrl == null && usePreinstalledWDA == null
                && systemPort == null && wdaLocalPort == null && chromedriverPort == null && displayId == null) {
            return null;
        }
        return new MobileLiveAttachFacade.LiveAttachOptions(
                attachMode, webDriverAgentUrl, usePreinstalledWDA,
                systemPort, wdaLocalPort, chromedriverPort, displayId,
                null, null);
    }
}
