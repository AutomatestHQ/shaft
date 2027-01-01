package com.shaft.properties.internal;

import io.appium.java_client.remote.AutomationName;
import org.aeonbits.owner.Config.Sources;
import org.aeonbits.owner.ConfigFactory;

/**
 * Configuration properties interface for mobile and Appium testing in the SHAFT framework.
 * Controls device name, platform version, app path, automation engine, and Appium server settings.
 *
 * <p>Use {@link #set()} to override values programmatically:
 * <pre>{@code
 * SHAFT.Properties.mobile.set().deviceName("Pixel_5").platformVersion("13.0");
 * }</pre>
 */
@SuppressWarnings("unused")
@Sources({"system:properties",
        "file:src/main/resources/properties/MobileCapabilities.properties",
        "file:src/main/resources/properties/default/MobileCapabilities.properties",
        "classpath:MobileCapabilities.properties",
})
public interface Mobile extends EngineProperties<Mobile> {

    private static void setProperty(String key, String value) {
        ThreadLocalPropertiesManager.setProperty(key, value);
        Properties.mobileOverride.set(ConfigFactory.create(Mobile.class, ThreadLocalPropertiesManager.getOverrides()));
        EngineProperties.logPropertyUpdate(key, value);
    }

    /**
     * Raw Appium platformName capability. Usually derived automatically from targetOperatingSystem;
     * set this to override it directly.
     *
     * <p>Possible values: example: Android, iOS.
     *
     * @return the configured value of {@code platformName}
     */
    @Key("platformName")
    @DefaultValue("")
    String platformName();

    /**
     * You can add any property from the List of Appium Capabilities directly to your .property files
     * or via CLI arguments, just make sure to add mobile_ as a prefix.
     *
     * <p>Possible values: example: 11.0, 13.0.
     *
     * @return the configured value of {@code mobile_platformVersion}
     */
    @Key("mobile_platformVersion")
    @DefaultValue("")
    String platformVersion();

    /**
     * You can add any property from the List of Appium Capabilities directly to your .property files
     * or via CLI arguments, just make sure to add mobile_ as a prefix.
     *
     * <p>Possible values: example: ANDROID_EMULATOR.
     *
     * @return the configured value of {@code mobile_deviceName}
     */
    @Key("mobile_deviceName")
    @DefaultValue("")
    String deviceName();

    /**
     * You can add any property from the List of Appium Capabilities directly to your .property files
     * or via CLI arguments, just make sure to add mobile_ as a prefix.
     *
     * <p>Default: {@code UiAutomator2}. Possible values: UiAutomator2, Espresso, XCUITest.
     *
     * @return the configured value of {@code mobile_automationName}
     */
    @Key("mobile_automationName")
    @DefaultValue(AutomationName.ANDROID_UIAUTOMATOR2)
    String automationName();

    /**
     * Unique device identifier of the connected physical device (leave empty if not applicable). You
     * can add any property from the List of Appium Capabilities directly to your .property files or
     * via CLI arguments, just make sure to add mobile_ as a prefix.
     *
     * <p>Possible values: example: RQ3005TAQP.
     *
     * @return the configured value of {@code mobile_udid}
     */
    @Key("mobile_udid")
    @DefaultValue("")
    String udid();

    /**
     * You can add any property from the List of Appium Capabilities directly to your .property files
     * or via CLI arguments, just make sure to add mobile_ as a prefix.
     *
     * <p>Possible values: chrome, Chromium, Browser, Safari, samsung.
     *
     * @return the configured value of {@code browserName}
     */
    @Key("browserName")
    @DefaultValue("")
    String browserName();

    /**
     * The WebDriver executable version compatible with the target mobile browser. Check Selenium
     * driver requirements for browser-specific compatibility. You can add any property from the List
     * of Appium Capabilities directly to your .property files or via CLI arguments, just make sure to
     * add mobile_ as a prefix.
     *
     * <p>Possible values: example: 83.0.4103.39.
     *
     * @return the configured value of {@code MobileBrowserVersion}
     */
    @Key("MobileBrowserVersion")
    @DefaultValue("")
    String browserVersion();

    /**
     * You can add any property from the List of Appium Capabilities directly to your .property files
     * or via CLI arguments, just make sure to add mobile_ as a prefix.
     *
     * <p>Possible values: relativePath/to/myApp.apk, absolutePath/to/myApp.apk,
     * http://myapp.com/app.ipa.
     *
     * @return the configured value of {@code mobile_app}
     */
    @Key("mobile_app")
    @DefaultValue("")
    String app();

    /**
     * You can add any property from the List of Appium Capabilities directly to your .property files
     * or via CLI arguments, just make sure to add mobile_ as a prefix.
     *
     * <p>Possible values: example: com.example.android.myApp.
     *
     * @return the configured value of {@code mobile_appPackage}
     */
    @Key("mobile_appPackage")
    @DefaultValue("")
    String appPackage();

    /**
     * You can add any property from the List of Appium Capabilities directly to your .property files
     * or via CLI arguments, just make sure to add mobile_ as a prefix.
     *
     * <p>Possible values: example: .MainActivity.
     *
     * @return the configured value of {@code mobile_appActivity}
     */
    @Key("mobile_appActivity")
    @DefaultValue("")
    String appActivity();

    /**
     * iOS bundle identifier for launching an already installed app without providing mobile_app. You
     * can add any property from the List of Appium Capabilities directly to your .property files or
     * via CLI arguments, just make sure to add mobile_ as a prefix.
     *
     * <p>Possible values: example: com.example.ios.myApp.
     *
     * @return the configured value of {@code mobile_bundleId}
     */
    @Key("mobile_bundleId")
    @DefaultValue("")
    String bundleId();

    /**
     * Language the Appium session should run the app in, sent as the {@code appium:language}
     * capability. Unlike an {@code adb} app-locale change, it survives Appium's default app reset and
     * also works on BrowserStack. Leave empty to keep the device language.
     *
     * <p>Possible values: example: ar, en.
     *
     * @return the configured value of {@code mobile_language}
     */
    @Key("mobile_language")
    @DefaultValue("")
    String language();

    /**
     * Locale (region) the Appium session should run the app in, sent as the {@code appium:locale}
     * capability. Use together with {@link #language()}. Leave empty to keep the device locale.
     *
     * <p>Possible values: example: EG, US.
     *
     * @return the configured value of {@code mobile_locale}
     */
    @Key("mobile_locale")
    @DefaultValue("")
    String locale();

    /**
     * Runs a cheap preflight before each new native mobile session endpoint: Appium {@code /status}
     * is ready and, for a local Appium with {@code adb}, the device finished booting and resolves every
     * host in {@link #preflightResolveHosts()}. Fails fast with one {@code Preflight:} message.
     *
     * @return the configured value of {@code mobile_preflight}
     */
    @Key("mobile_preflight")
    @DefaultValue("true")
    boolean preflight();

    /**
     * Comma-separated host names the device must resolve before the first mobile session, checked with
     * {@code adb shell ping} by its {@code PING host (ip)} header. Empty skips the DNS check.
     *
     * <p>Possible values: example: api.example.com,auth.example.com.
     *
     * @return the configured value of {@code mobile_preflightResolveHosts}
     */
    @Key("mobile_preflightResolveHosts")
    @DefaultValue("")
    String preflightResolveHosts();

    /**
     * After an Android session starts with {@link #language()} set, reads the running locale from
     * {@code mobile: deviceInfo} and fails fast when the device still runs another language.
     *
     * @return the configured value of {@code mobile_verifyRunningLocale}
     */
    @Key("mobile_verifyRunningLocale")
    @DefaultValue("true")
    boolean verifyRunningLocale();

    /** Maximum time in seconds to wait for a Flutter element. Zero keeps the default wait behavior. */
    @Key("mobile_flutterElementWaitTimeout")
    @DefaultValue("60")
    int flutterElementWaitTimeout();

    /** Maximum time in seconds to wait for the Flutter driver server to start. */
    @Key("mobile_flutterServerLaunchTimeout")
    @DefaultValue("60")
    int flutterServerLaunchTimeout();

    /** Local system port used by the Flutter driver; zero lets the driver choose. */
    @Key("mobile_flutterSystemPort")
    @DefaultValue("0")
    int flutterSystemPort();

    /** Whether Flutter tests use a mocked camera instead of the device camera. */
    @Key("mobile_flutterEnableMockCamera")
    @DefaultValue("false")
    boolean flutterEnableMockCamera();

    /** Maximum time in milliseconds to wait for WebDriverAgent to launch on iOS. */
    @Key("mobile_wdaLaunchTimeout")
    @DefaultValue("120000")
    int wdaLaunchTimeout();

    /** Number of retries when starting WebDriverAgent on iOS. */
    @Key("mobile_wdaStartupRetries")
    @DefaultValue("4")
    int wdaStartupRetries();

    /** Delay in milliseconds between WebDriverAgent startup retries on iOS. */
    @Key("mobile_wdaStartupRetryInterval")
    @DefaultValue("15000")
    int wdaStartupRetryInterval();

    /** Local forwarded port for WebDriverAgent on iOS; zero lets Appium pick the default port. */
    @Key("mobile_wdaLocalPort")
    @DefaultValue("0")
    int wdaLocalPort();

    /** Maximum time in milliseconds to wait for iOS Simulator startup. */
    @Key("mobile_simulatorStartupTimeout")
    @DefaultValue("180000")
    int simulatorStartupTimeout();

    /**
     * When {@code true}, preserves app state between Appium sessions without reinstalling
     * ({@code appium:noReset}) (#8915).
     *
     * @return the configured value of {@code mobile_noReset}
     */
    @Key("mobile_noReset")
    @DefaultValue("false")
    boolean noReset();

    /**
     * When {@code true}, uninstalls and resets app state before starting an Appium session
     * ({@code appium:fullReset}) (#8915).
     *
     * @return the configured value of {@code mobile_fullReset}
     */
    @Key("mobile_fullReset")
    @DefaultValue("false")
    boolean fullReset();

    /**
     * Controls whether Appium XCUITest forces a fresh WebDriverAgent build on each session
     * ({@code appium:useNewWDA}) (#8915).
     *
     * @return the configured value of {@code mobile_useNewWDA}
     */
    @Key("mobile_useNewWDA")
    @DefaultValue("false")
    boolean useNewWDA();

    /**
     * Reuses a prebuilt WebDriverAgent bundle from {@link #derivedDataPath()} instead of rebuilding
     * WDA on every iOS session ({@code appium:usePrebuiltWDA}) (#8915).
     *
     * @return the configured value of {@code mobile_usePrebuiltWDA}
     */
    @Key("mobile_usePrebuiltWDA")
    @DefaultValue("false")
    boolean usePrebuiltWDA();

    /**
     * Custom Xcode DerivedData path containing prebuilt WebDriverAgent artifacts for iOS Simulator
     * reuse ({@code appium:derivedDataPath}) (#8915).
     *
     * @return the configured value of {@code mobile_derivedDataPath}
     */
    @Key("mobile_derivedDataPath")
    @DefaultValue("")
    String derivedDataPath();

    /**
     * Keeps the app running between Appium resets when {@code true}
     * ({@code appium:dontStopAppOnReset}) (#8915).
     *
     * @return the configured value of {@code mobile_dontStopAppOnReset}
     */
    @Key("mobile_dontStopAppOnReset")
    @DefaultValue("false")
    boolean dontStopAppOnReset();

    /**
     * When {@code true}, queries a local Appium server before creating a new session and deletes
     * any orphaned sessions ({@code GET /appium/sessions} with {@code /sessions} fallback) (#8871).
     * Intended for sequential/single-session local runs; leave {@code false} when running parallel
     * tests against a shared local Appium server so active sibling sessions are not terminated.
     *
     * @return the configured value of {@code mobile_cleanupOrphanedSessions}
     */
    @Key("mobile_cleanupOrphanedSessions")
    @DefaultValue("false")
    boolean cleanupOrphanedSessions();

    /**
     * Starts a fluent, thread-local override of these properties for the current test thread.
     *
     * @return a new {@link SetProperty} builder
     */
    default SetProperty set() {
        return new SetProperty();
    }

    class SetProperty implements EngineProperties.SetProperty {

        /**
         * Overrides the {@code selfManagedAndroidSDKVersion} property at runtime.
         *
         * @param value the new value of {@code selfManagedAndroidSDKVersion}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty selfManagedAndroidSDKVersion(int value) {
            setProperty("selfManagedAndroidSDKVersion", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code selfManaged} property at runtime.
         *
         * @param value the new value of {@code selfManaged}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty selfManaged(boolean value) {
            setProperty("selfManaged", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code platformName} property at runtime. Raw Appium platformName capability.
         *
         * @param value the new value of {@code platformName}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty platformName(String value) {
            setProperty("platformName", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_platformVersion} property at runtime. You can add any property from
         * the List of Appium Capabilities directly to your .property files or via CLI arguments, just make
         * sure to add mobile_ as a prefix.
         *
         * @param value the new value of {@code mobile_platformVersion}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty platformVersion(String value) {
            setProperty("mobile_platformVersion", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_deviceName} property at runtime. You can add any property from the
         * List of Appium Capabilities directly to your .property files or via CLI arguments, just make
         * sure to add mobile_ as a prefix.
         *
         * @param value the new value of {@code mobile_deviceName}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty deviceName(String value) {
            setProperty("mobile_deviceName", value);
            return this;
        }

        /**
         * @param value io.appium.java_client.remote.AutomationName
         */
        public SetProperty automationName(String value) {
            setProperty("mobile_automationName", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_udid} property at runtime. Unique device identifier of the connected
         * physical device (leave empty if not applicable).
         *
         * @param value the new value of {@code mobile_udid}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty udid(String value) {
            setProperty("mobile_udid", value);
            return this;
        }

        /**
         * Overrides the {@code browserName} property at runtime. You can add any property from the List of
         * Appium Capabilities directly to your .property files or via CLI arguments, just make sure to add
         * mobile_ as a prefix.
         *
         * @param value the new value of {@code browserName}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty browserName(String value) {
            setProperty("browserName", value);
            return this;
        }

        /**
         * Overrides the {@code MobileBrowserVersion} property at runtime. The WebDriver executable version
         * compatible with the target mobile browser.
         *
         * @param value the new value of {@code MobileBrowserVersion}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty browserVersion(String value) {
            setProperty("MobileBrowserVersion", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_app} property at runtime. You can add any property from the List of
         * Appium Capabilities directly to your .property files or via CLI arguments, just make sure to add
         * mobile_ as a prefix.
         *
         * @param value the new value of {@code mobile_app}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty app(String value) {
            setProperty("mobile_app", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_appPackage} property at runtime. You can add any property from the
         * List of Appium Capabilities directly to your .property files or via CLI arguments, just make
         * sure to add mobile_ as a prefix.
         *
         * @param value the new value of {@code mobile_appPackage}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty appPackage(String value) {
            setProperty("mobile_appPackage", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_appActivity} property at runtime. You can add any property from the
         * List of Appium Capabilities directly to your .property files or via CLI arguments, just make
         * sure to add mobile_ as a prefix.
         *
         * @param value the new value of {@code mobile_appActivity}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty appActivity(String value) {
            setProperty("mobile_appActivity", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_bundleId} property at runtime. iOS bundle identifier for launching
         * an already installed app without providing mobile_app.
         *
         * @param value the new value of {@code mobile_bundleId}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty bundleId(String value) {
            setProperty("mobile_bundleId", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_language} property at runtime, sent as the {@code appium:language}
         * capability. Set it before the driver starts.
         *
         * @param value the new value of {@code mobile_language}, example: ar
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty language(String value) {
            setProperty("mobile_language", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_locale} property at runtime, sent as the {@code appium:locale}
         * capability. Set it before the driver starts.
         *
         * @param value the new value of {@code mobile_locale}, example: EG
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty locale(String value) {
            setProperty("mobile_locale", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_preflight} property at runtime.
         *
         * @param value {@code true} to run the mobile preflight before new sessions
         * @return a self-reference to be used to continue setting more properties
         */
        public SetProperty preflight(boolean value) {
            setProperty("mobile_preflight", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_preflightResolveHosts} property at runtime.
         *
         * @param value comma-separated host names the device must resolve
         * @return a self-reference to be used to continue setting more properties
         */
        public SetProperty preflightResolveHosts(String value) {
            setProperty("mobile_preflightResolveHosts", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_verifyRunningLocale} property at runtime.
         *
         * @param value {@code true} to verify the running Android locale after session start
         * @return a self-reference to be used to continue setting more properties
         */
        public SetProperty verifyRunningLocale(boolean value) {
            setProperty("mobile_verifyRunningLocale", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_flutterElementWaitTimeout} property at runtime. Mobile flutter
         * element wait timeout.
         *
         * @param value the new value of {@code mobile_flutterElementWaitTimeout}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty flutterElementWaitTimeout(int value) {
            setProperty("mobile_flutterElementWaitTimeout", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_flutterServerLaunchTimeout} property at runtime. Mobile flutter
         * server launch timeout.
         *
         * @param value the new value of {@code mobile_flutterServerLaunchTimeout}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty flutterServerLaunchTimeout(int value) {
            setProperty("mobile_flutterServerLaunchTimeout", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_flutterSystemPort} property at runtime. Mobile flutter system port.
         *
         * @param value the new value of {@code mobile_flutterSystemPort}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty flutterSystemPort(int value) {
            setProperty("mobile_flutterSystemPort", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_flutterEnableMockCamera} property at runtime. Mobile flutter enable
         * mock camera.
         *
         * @param value the new value of {@code mobile_flutterEnableMockCamera}
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty flutterEnableMockCamera(boolean value) {
            setProperty("mobile_flutterEnableMockCamera", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_wdaLaunchTimeout} property at runtime.
         *
         * @param value timeout in milliseconds
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty wdaLaunchTimeout(int value) {
            setProperty("mobile_wdaLaunchTimeout", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_wdaStartupRetries} property at runtime.
         *
         * @param value number of startup retries
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty wdaStartupRetries(int value) {
            setProperty("mobile_wdaStartupRetries", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_wdaStartupRetryInterval} property at runtime.
         *
         * @param value retry interval in milliseconds
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty wdaStartupRetryInterval(int value) {
            setProperty("mobile_wdaStartupRetryInterval", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_wdaLocalPort} property at runtime.
         *
         * @param value local WDA port
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty wdaLocalPort(int value) {
            setProperty("mobile_wdaLocalPort", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_simulatorStartupTimeout} property at runtime.
         *
         * @param value timeout in milliseconds
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty simulatorStartupTimeout(int value) {
            setProperty("mobile_simulatorStartupTimeout", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_noReset} property at runtime (#8915).
         *
         * @param value whether to preserve app state between sessions
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty noReset(boolean value) {
            setProperty("mobile_noReset", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_fullReset} property at runtime (#8915).
         *
         * @param value whether to perform a full reset before sessions
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty fullReset(boolean value) {
            setProperty("mobile_fullReset", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_useNewWDA} property at runtime (#8915).
         *
         * @param value whether to force a new WebDriverAgent build
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty useNewWDA(boolean value) {
            setProperty("mobile_useNewWDA", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_usePrebuiltWDA} property at runtime (#8915).
         *
         * @param value whether to reuse a prebuilt WebDriverAgent bundle
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty usePrebuiltWDA(boolean value) {
            setProperty("mobile_usePrebuiltWDA", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_derivedDataPath} property at runtime (#8915).
         *
         * @param value custom Xcode DerivedData path
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty derivedDataPath(String value) {
            setProperty("mobile_derivedDataPath", value);
            return this;
        }

        /**
         * Overrides the {@code mobile_dontStopAppOnReset} property at runtime (#8915).
         *
         * @param value whether to keep the app running on reset
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty dontStopAppOnReset(boolean value) {
            setProperty("mobile_dontStopAppOnReset", String.valueOf(value));
            return this;
        }

        /**
         * Overrides the {@code mobile_cleanupOrphanedSessions} property at runtime (#8871).
         *
         * @param value whether to delete orphaned local Appium sessions during preflight
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty cleanupOrphanedSessions(boolean value) {
            setProperty("mobile_cleanupOrphanedSessions", String.valueOf(value));
            return this;
        }

        /**
         * Overrides {@code mobile_processArguments} from a typed {@link MobileProcessArguments} builder (#8871).
         *
         * @param value typed launch arguments and environment variables
         * @return this {@link SetProperty} instance for chaining
         */
        public SetProperty processArguments(MobileProcessArguments value) {
            java.util.Objects.requireNonNull(value, "processArguments");
            setProperty("mobile_processArguments", value.toJson());
            return this;
        }
    }
}
