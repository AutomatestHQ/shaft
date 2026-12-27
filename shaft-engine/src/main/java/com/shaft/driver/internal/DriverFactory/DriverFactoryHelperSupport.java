package com.shaft.driver.internal.DriverFactory;

import com.shaft.driver.DriverFactory.DriverType;
import com.shaft.gui.browser.internal.BidiConsoleLogSource;
import com.shaft.gui.browser.internal.BidiNetworkActivitySource;
import com.shaft.gui.browser.internal.BidiPermissionState;
import com.shaft.gui.browser.internal.BrowserEmulationManager;
import com.shaft.gui.browser.internal.BrowserNetworkInterceptor;
import com.shaft.gui.browser.internal.BrowserStorageStateManager;
import com.shaft.gui.browser.internal.CdpWebSocketTraceSource;
import com.shaft.gui.browser.internal.LegacyConsoleLogSource;
import com.shaft.gui.internal.healing.HealingManager;
import com.shaft.gui.internal.video.RecordManager;
import com.shaft.gui.mobile.internal.MobileLogSource;
import com.shaft.gui.mobile.internal.MobilePerformanceState;
import com.shaft.gui.mobile.internal.MobileRecordingState;
import com.shaft.properties.internal.Properties;
import com.shaft.tools.internal.support.JavaHelper;
import com.shaft.tools.io.ReportManager;
import com.shaft.tools.io.internal.FailureTraceReporter;
import com.shaft.tools.io.internal.ReportManagerHelper;
import io.appium.java_client.AppiumClientConfig;
import io.appium.java_client.AppiumDriver;
import io.appium.java_client.Setting;
import io.appium.java_client.remote.AutomationName;
import org.apache.logging.log4j.Level;
import org.openqa.selenium.Capabilities;
import org.openqa.selenium.HasAuthentication;
import org.openqa.selenium.Platform;
import org.openqa.selenium.Proxy;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.bidi.BiDiProvider;
import org.openqa.selenium.devtools.HasDevTools;
import org.openqa.selenium.remote.Augmenter;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.remote.http.ClientConfig;

import java.lang.reflect.Array;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Package-private augmentation, capability detection, failure classification, URL/timeout helpers,
 * session cleanup, and log-collection helpers extracted from {@link DriverFactoryHelper}.
 */
final class DriverFactoryHelperSupport {
    private static final String REDACTED_SECRET = "***";
    private static final int MAX_CAPABILITY_REDACTION_DEPTH = 32;
    private static final Pattern SENSITIVE_CAPABILITY_KEY = Pattern.compile(
            "(?i)(?:access[._-]?key|password|passwd|passphrase|secret|token|bearer|api[._-]?key|authorization|cookie|credential|private[._-]?key|auth(?!or(?:$|[^a-z]|it)))|(?-i:(?<![a-zA-Z])(?:pwd|PWD|Pwd)(?![a-z])|(?<=[a-z])Pwd(?![a-z])|(?<![a-zA-Z])pwd(?=[A-Z]))");
    private static final Pattern EMBEDDED_URI_CREDENTIALS = Pattern.compile(
            "(?i)([a-z][a-z0-9+.-]*+://)([^/?#\\s]*@)");
    private static final Pattern SCHEMELESS_PROXY_CREDENTIALS = Pattern.compile(
            "(?i)(^|[=\\s,;\"'(\\[])(?!mailto:)([^:/?#\\s=\"'(\\[\\]]+:[^/?#\\s\"')\\]]+@)((?:\\[[0-9a-f:]+\\]|[a-z0-9.-]+)(?::\\d+)?)");

    private DriverFactoryHelperSupport() {
    }

    static RuntimeException createSessionInitializationTimeoutFailure(
            String sessionDescription, long timeoutInSeconds, long startTimeInMillis,
            @javax.annotation.Nullable Throwable primaryCause,
            @javax.annotation.Nullable List<Throwable> priorFailures,
            @javax.annotation.Nullable String targetEndpoint) {
        var message = "BS-TIMEOUT. Timed out while " + sessionDescription + ".";
        var failureCategory = primaryCause == null ? "" : RemoteGridPreflight.classifyRemoteSessionFailure(primaryCause);
        if (isActionableRemoteFailureCategory(failureCategory)) {
            message = message + " Category: " + failureCategory + ".";
        }
        if (timeoutInSeconds > 0) {
            message = message + " Configured timeout: " + timeoutInSeconds + "s.";
        }
        message = message + " Elapsed time: " + (System.currentTimeMillis() - startTimeInMillis) + "ms.";
        var redactedTarget = redactUriCredentials(targetEndpoint);
        if (!redactedTarget.isBlank()) {
            message = message + " Target: `" + redactedTarget + "`.";
        }
        var timeoutException = new java.util.concurrent.TimeoutException(message);
        if (primaryCause != null) {
            timeoutException.initCause(primaryCause);
        }
        addSuppressedFailures(timeoutException, priorFailures, primaryCause);
        var initializationFailure = new RuntimeException(
                "Failed to initialize session before timeout. " + message, timeoutException);
        addSuppressedFailures(initializationFailure, priorFailures, primaryCause);
        return initializationFailure;
    }

    static RuntimeException createSessionInitializationFailure(
            String sessionDescription, long startTimeInMillis,
            @javax.annotation.Nullable Throwable primaryCause,
            @javax.annotation.Nullable List<Throwable> priorFailures,
            @javax.annotation.Nullable String targetEndpoint) {
        var message = "Failed to initialize " + sessionDescription + " session. Elapsed time: "
                + (System.currentTimeMillis() - startTimeInMillis) + "ms.";
        var failureCategory = primaryCause == null ? "" : RemoteGridPreflight.classifyRemoteSessionFailure(primaryCause);
        if (isActionableRemoteFailureCategory(failureCategory)) {
            message = message + " Category: " + failureCategory + ".";
        }
        var redactedTarget = redactUriCredentials(targetEndpoint);
        if (!redactedTarget.isBlank()) {
            message = message + " Target: `" + redactedTarget + "`.";
        }
        var initializationFailure = (primaryCause == null)
                ? new RuntimeException(message)
                : new RuntimeException(message, primaryCause);
        addSuppressedFailures(initializationFailure, priorFailures, primaryCause);
        return initializationFailure;
    }

    private static void addSuppressedFailures(
            @javax.annotation.Nullable Throwable failureTarget,
            @javax.annotation.Nullable List<Throwable> candidateFailures,
            @javax.annotation.Nullable Throwable rootCause) {
        if (failureTarget == null || candidateFailures == null) {
            return;
        }
        for (var candidateFailure : candidateFailures) {
            if (candidateFailure == null || candidateFailure == failureTarget || candidateFailure == rootCause) {
                continue;
            }
            var alreadySuppressed = false;
            for (var suppressedFailure : failureTarget.getSuppressed()) {
                if (suppressedFailure == candidateFailure) {
                    alreadySuppressed = true;
                    break;
                }
            }
            if (!alreadySuppressed) {
                failureTarget.addSuppressed(candidateFailure);
            }
        }
    }

    private static boolean isActionableRemoteFailureCategory(@javax.annotation.Nullable String failureCategory) {
        return failureCategory != null
                && !failureCategory.isBlank()
                && !"unclassified remote failure".equals(failureCategory);
    }

    static boolean isCausedBy(@javax.annotation.Nullable Throwable throwable, Class<? extends Throwable> expectedCauseType) {
        var currentThrowable = throwable;
        while (currentThrowable != null) {
            if (expectedCauseType.isInstance(currentThrowable)) {
                return true;
            }
            currentThrowable = currentThrowable.getCause();
        }
        return false;
    }

    static String normalizeRemoteServerPingBaseUrl(@javax.annotation.Nullable String remoteServerUrl) throws MalformedURLException {
        if (remoteServerUrl == null || remoteServerUrl.isBlank()) {
            throw new MalformedURLException("Remote server URL must not be null or blank.");
        }
        var normalizedUrl = remoteServerUrl.trim();
        if (!normalizedUrl.toLowerCase(Locale.ROOT).startsWith("http")) {
            normalizedUrl = "http://" + normalizedUrl;
        }
        URI uri;
        try {
            uri = URI.create(normalizedUrl);
        } catch (IllegalArgumentException illegalArgumentException) {
            var malformedURLException = new MalformedURLException(
                    "Invalid remote server URL `" + redactUriCredentials(remoteServerUrl) + "`.");
            malformedURLException.addSuppressed(illegalArgumentException);
            throw malformedURLException;
        }
        var path = uri.getPath();
        String normalizedPath = (path == null || path.isBlank()) ? "/" : (path.endsWith("/") ? path : path + "/");
        return uri.resolve(normalizedPath).toString();
    }

    static String redactUriCredentials(@javax.annotation.Nullable String url) {
        if (url == null) {
            return "";
        }
        String candidate = url;
        try {
            URI uri = URI.create(url);
            String rawUserInfo = uri.getRawUserInfo();
            if (rawUserInfo != null && !rawUserInfo.isEmpty()) {
                candidate = url.replace(rawUserInfo + "@", "***:***@");
            }
        } catch (IllegalArgumentException ignored) {
            // Fall through to embedded URI credential redaction.
        }
        return redactEmbeddedUriCredentials(candidate);
    }

    static String redactCapabilitiesForLog(@javax.annotation.Nullable Capabilities capabilities) {
        if (capabilities == null) {
            return "null";
        }
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        visited.add(capabilities);
        Map<String, Object> sanitized = sanitizeCapabilityMap(capabilities.asMap(), visited, 0);
        return "Capabilities " + sanitized;
    }

    private static Map<String, Object> sanitizeCapabilityMap(Map<?, ?> source, Set<Object> visited, int depth) {
        if (depth >= MAX_CAPABILITY_REDACTION_DEPTH) {
            return Map.of("...", "<max-depth>");
        }
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            if (isSensitiveCapabilityKey(key)) {
                sanitized.put(key, value == null ? null : REDACTED_SECRET);
            } else {
                sanitized.put(key, sanitizeCapabilityValue(value, visited, depth + 1));
            }
        }
        return sanitized;
    }

    @javax.annotation.Nullable
    private static Object sanitizeCapabilityValue(@javax.annotation.Nullable Object value, Set<Object> visited, int depth) {
        if (value == null || isPassthroughScalar(value)) {
            return value;
        }
        if (isTextOrUriScalar(value)) {
            return redactEmbeddedUriCredentials(value.toString());
        }
        if (depth >= MAX_CAPABILITY_REDACTION_DEPTH) {
            return "<max-depth>";
        }
        if (!visited.add(value)) {
            return "<circular>";
        }
        try {
            return sanitizeCompositeValue(value, visited, depth + 1);
        } finally {
            visited.remove(value);
        }
    }

    private static boolean isPassthroughScalar(Object value) {
        return value instanceof Boolean
                || value instanceof Number
                || value instanceof Character
                || value instanceof Enum<?>;
    }

    private static boolean isTextOrUriScalar(Object value) {
        return value instanceof CharSequence || value instanceof URI || value instanceof URL;
    }

    private static Object sanitizeCompositeValue(Object value, Set<Object> visited, int nextDepth) {
        if (value instanceof Capabilities nestedCapabilities) {
            return sanitizeCapabilityMap(nestedCapabilities.asMap(), visited, nextDepth);
        }
        if (value instanceof Proxy proxy) {
            return sanitizeProxy(proxy, visited, nextDepth);
        }
        if (value instanceof Map<?, ?> nestedMap) {
            return sanitizeCapabilityMap(nestedMap, visited, nextDepth);
        }
        if (value instanceof Collection<?> collection) {
            return sanitizeCollection(collection, visited, nextDepth);
        }
        if (value.getClass().isArray()) {
            return sanitizeArray(value, visited, nextDepth);
        }
        return redactEmbeddedUriCredentials(String.valueOf(value));
    }

    private static Object sanitizeProxy(Proxy proxy, Set<Object> visited, int nextDepth) {
        try {
            return sanitizeCapabilityMap(proxy.toJson(), visited, nextDepth);
        } catch (RuntimeException ignored) {
            return redactEmbeddedUriCredentials(proxy.toString());
        }
    }

    private static List<Object> sanitizeCollection(Collection<?> collection, Set<Object> visited, int nextDepth) {
        List<Object> sanitizedList = new ArrayList<>(collection.size());
        for (Object item : collection) {
            sanitizedList.add(sanitizeCapabilityValue(item, visited, nextDepth));
        }
        return sanitizedList;
    }

    private static List<Object> sanitizeArray(Object array, Set<Object> visited, int nextDepth) {
        int length = Array.getLength(array);
        List<Object> sanitizedArray = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            sanitizedArray.add(sanitizeCapabilityValue(Array.get(array, i), visited, nextDepth));
        }
        return sanitizedArray;
    }

    private static boolean isSensitiveCapabilityKey(@javax.annotation.Nullable String key) {
        return key != null && SENSITIVE_CAPABILITY_KEY.matcher(key).find();
    }

    private static String redactEmbeddedUriCredentials(String value) {
        if (value.indexOf('@') < 0) {
            return value;
        }
        String redacted = value.indexOf("://") >= 0
                ? EMBEDDED_URI_CREDENTIALS.matcher(value).replaceAll("$1***:***@")
                : value;
        if (redacted.indexOf(':') < 0) {
            return redacted;
        }
        return SCHEMELESS_PROXY_CREDENTIALS.matcher(redacted).replaceAll("$1***:***@$3");
    }

    static ClientConfig createRemoteWebDriverClientConfig(URL targetExecutionUrl) {
        var timeout = Duration.ofSeconds(Properties.timeouts.remoteServerConnectionAttemptTimeout());
        return ClientConfig.defaultConfig()
                .baseUrl(targetExecutionUrl)
                .connectionTimeout(timeout)
                .readTimeout(timeout);
    }

    static AppiumClientConfig createAppiumClientConfig(URL targetExecutionUrl) {
        var attemptTimeoutSeconds = Math.max(1, Properties.timeouts.remoteServerConnectionAttemptTimeout());
        var readTimeout = Duration.ofSeconds(attemptTimeoutSeconds);
        var connectionTimeout = Duration.ofSeconds(Math.min(attemptTimeoutSeconds, 30));
        return AppiumClientConfig.defaultConfig()
                .baseUrl(targetExecutionUrl)
                .connectionTimeout(connectionTimeout)
                .readTimeout(readTimeout);
    }

    static void quitLeakedRemoteDriverBestEffort(
            @javax.annotation.Nullable WebDriver driver,
            @javax.annotation.Nullable Throwable originalFailure) {
        if (driver == null) {
            return;
        }
        try {
            if (!BrowserLiveAttachResolver.isLiveAttached(driver)) {
                driver.quit();
            }
        } catch (Throwable quitFailure) {
            if (originalFailure != null) {
                originalFailure.addSuppressed(quitFailure);
            }
            ReportManagerHelper.logDiscrete(quitFailure, Level.DEBUG);
        } finally {
            BrowserLiveAttachResolver.clearAttachMode(driver);
        }
    }

    static String formatLocalDriverStartLog(DriverType driverType) {
        String targetPlatform = Properties.platform.targetPlatform().toLowerCase(Locale.ROOT);
        String initialLog = "Starting local WebDriver session: \"" + targetPlatform + " | "
                + JavaHelper.convertToSentenceCase(driverType.getValue()) + "\"";
        if (Properties.web.headlessExecution()) {
            initialLog = initialLog + ", headless";
        }
        return initialLog.replace(targetPlatform, JavaHelper.convertToSentenceCase(targetPlatform));
    }

    static boolean isSafariSessionRecoveryError(DriverType driverType, String message) {
        return driverType == DriverType.SAFARI && message != null
                && (message.contains("The Safari instance is already paired")
                || message.contains("The session timed out while connecting to a Safari instance"));
    }

    static void killStaleSafariProcesses() {
        try {
            new com.shaft.cli.TerminalActions().performTerminalCommands(Arrays.asList(
                    "osascript -e 'quit app \"Safari\"'", "osascript -e 'quit app \"safaridriver\"'",
                    "pkill -x Safari", "pkill -x safaridriver",
                    "killall Safari", "killall safaridriver"));
        } catch (Throwable throwable) {
            ReportManagerHelper.logDiscrete(throwable, Level.DEBUG);
        }
    }

    static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ReportManagerHelper.logDiscrete(e, Level.DEBUG);
        }
    }

    // Note: org.openqa.selenium.remote.Augmenter#addDriverAugmentation returns a NEW
    // Augmenter (immutable builder) rather than mutating `this`; every call below must
    // reassign `augmenter`, otherwise the added augmentation is silently discarded.
    //
    // Do NOT add a custom AddHasCdp augmentation here: `new Augmenter()` already
    // ServiceLoader-registers the driver-specific concrete AddHasCdp (org.openqa.selenium.chrome.AddHasCdp /
    // org.openqa.selenium.edge.AddHasCdp, both shipped in the selenium-chrome-driver / selenium-edge-driver
    // jars) for any chromium (chrome/edge) session. Adding a second AddHasCdp on top makes Augmenter#augment
    // collect two Augmentation entries for the same HasCdp interface; ByteBuddy's DynamicType.Builder#implement
    // then throws "IllegalStateException: Already implemented interface ... HasCdp" the moment the second
    // .implement(HasCdp.class) is requested, killing every chromium remote/grid session (issue #3788).
    //
    // Do NOT add a custom AddHasAuthentication augmentation here either, for a different reason (issue
    // #4037): Augmenter#augment captures the ExecuteMethod used by every augmentation registered in the
    // SAME .augment() call BEFORE the final, actually-augmented class exists -- AddHasAuthentication's own
    // register() handler checks `((RemoteExecuteMethod) executeMethod).getWrappedDriver() instanceof
    // HasDevTools`, and getWrappedDriver() always returns the ORIGINAL, pre-augmentation RemoteWebDriver
    // that was captured in that closure, which never implements HasDevTools. So a manually pre-registered
    // AddHasAuthentication's handler is a silent no-op FOREVER, regardless of what the real session
    // capabilities say (confirmed empirically: DriverFactoryHelperAugmentationUnitTest#
    // nativeAuthHandlerShouldAttemptCdpConnectionRatherThanSilentlyNoOp). Selenium's own
    // Augmenter#addDependentAugmentations safety net (which AddHasAuthentication exists specifically to
    // cover, since it is not ServiceLoader-discoverable) does not have this problem: it runs a SEPARATE,
    // LATER .augment() pass using the already-partially-augmented driver, so by the time its
    // RemoteExecuteMethod is built, extractRemoteWebDriver returns an object that already implements
    // HasDevTools (when the session capabilities actually grant it). Leaving AddHasAuthentication
    // unregistered here lets that safety net do the (correctly-sequenced) job instead.
    static WebDriver augmentRemoteWebDriver(RemoteWebDriver driver, boolean enableBiDi) {
        var augmenter = new Augmenter();
        if (enableBiDi) {
            augmenter = augmenter.addDriverAugmentation(new BiDiProvider());
        }
        var augmentedDriver = augmenter.augment(driver);
        ReportManagerHelper.logDiscrete("Remote session capabilities after augmentation: `"
                + redactCapabilitiesForLog(driver.getCapabilities())
                + "`. HasAuthentication=" + (augmentedDriver instanceof HasAuthentication)
                + ", HasDevTools=" + (augmentedDriver instanceof HasDevTools) + ".", Level.DEBUG);
        return augmentedDriver;
    }

    static boolean isWindowsPlatform() {
        return Platform.WINDOWS.toString().equalsIgnoreCase(Properties.platform.targetPlatform())
                || "windows".equalsIgnoreCase(Properties.platform.targetPlatform());
    }

    static boolean isWindowsAppiumExecution(Capabilities capabilities) {
        if (!isWindowsPlatform()) {
            return false;
        }
        String automationName = firstCapabilityValue(
                capabilities, "appium:automationName", "automationName", Properties.mobile.automationName());
        String app = firstCapabilityValue(capabilities, "appium:app", "app", Properties.mobile.app());
        String targetBrowser = Properties.web.targetBrowserName();
        boolean isWindowsTargetBrowser = DriverType.APPIUM_WINDOWS.getValue().equalsIgnoreCase(targetBrowser)
                || DriverType.APPIUM_WINCORE.getValue().equalsIgnoreCase(targetBrowser);
        return "windows".equalsIgnoreCase(automationName)
                || "wincore".equalsIgnoreCase(automationName)
                || (isWindowsTargetBrowser && !app.isBlank());
    }

    static boolean isFlutterAppiumExecution(Capabilities capabilities) {
        String automationName = firstCapabilityValue(
                capabilities, "appium:automationName", "automationName", Properties.mobile.automationName());
        return AutomationName.FLUTTER_INTEGRATION.equalsIgnoreCase(automationName);
    }

    static String firstCapabilityValue(
            Capabilities capabilities, String firstName, String secondName, String fallback) {
        Object first = capabilities == null ? null : capabilities.getCapability(firstName);
        if (first != null && !String.valueOf(first).isBlank()) {
            return String.valueOf(first);
        }
        Object second = capabilities == null ? null : capabilities.getCapability(secondName);
        if (second != null && !String.valueOf(second).isBlank()) {
            return String.valueOf(second);
        }
        return fallback == null ? "" : fallback;
    }

    static boolean isAppiumDriverType(DriverType driverType) {
        return switch (driverType) {
            case APPIUM_BROWSER, APPIUM_CHROME, APPIUM_CHROMIUM, APPIUM_FLUTTER,
                 APPIUM_MOBILE_NATIVE, APPIUM_SAMSUNG_BROWSER, APPIUM_WINDOWS,
                 APPIUM_WINCORE, APPIUM_MAC2, APPIUM_LINUX -> true;
            default -> false;
        };
    }

    static void releaseSessionTrackers(WebDriver driver) {
        HealingManager.clear(driver);
        BrowserNetworkInterceptor.closeAndRemove(driver);
        BidiNetworkActivitySource.closeAndRemove(driver);
        CdpWebSocketTraceSource.closeAndRemove(driver);
        BidiConsoleLogSource.closeAndRemove(driver);
        LegacyConsoleLogSource.closeAndRemove(driver);
        MobileLogSource.closeAndRemove(driver);
        MobilePerformanceState.closeAndRemove(driver);
        MobileRecordingState.closeAndRemove(driver);
        RecordManager.clearVideoRecordingState(driver);
        BidiPermissionState.clearAndRemove(driver);
        BrowserEmulationManager.clearAndRemove(driver);
        FailureTraceReporter.clearPersistentSensitiveBrowserState(driver);
    }

    static void applyAndroidUiAutomatorSettings(AppiumDriver appiumDriver) {
        appiumDriver.setSetting(Setting.WAIT_FOR_IDLE_TIMEOUT, 5000);
        appiumDriver.setSetting(Setting.ALLOW_INVISIBLE_ELEMENTS, true);
        appiumDriver.setSetting(Setting.IGNORE_UNIMPORTANT_VIEWS, false);
        appiumDriver.setSetting("enableMultiWindows", true);
        appiumDriver.setSetting(Setting.MJPEG_SCALING_FACTOR, 25);
        appiumDriver.setSetting(Setting.MJPEG_SERVER_SCREENSHOT_QUALITY, 100);
        appiumDriver.setSetting("mjpegBilinearFiltering", true);
        if (Properties.mobile.verifyRunningLocale()) {
            RunningLocaleCheck.verify(appiumDriver, Properties.mobile.language(), Properties.mobile.locale());
        }
    }

    static String formatRemoteSessionStartLog(DriverType driverType, String redactedHubUrl) {
        String targetPlatform = Properties.platform.targetPlatform();
        boolean isMobile = Platform.ANDROID.toString().equalsIgnoreCase(targetPlatform)
                || Platform.IOS.toString().equalsIgnoreCase(targetPlatform);
        var initialLog = new StringBuilder("Starting remote WebDriver session: \"")
                .append(Properties.platform.targetPlatform());
        if (!isMobile) {
            initialLog.append(" | ").append(JavaHelper.convertToSentenceCase(driverType.getValue()));
        }
        initialLog.append(" | ").append(redactedHubUrl).append("\"");
        if (Properties.web.headlessExecution() && !isMobile) {
            initialLog.append(", headless");
        }
        return initialLog + ".";
    }

    static void attachWebDriverLogs(WebDriver driverToCollectLogsFrom) {
        if (!Properties.reporting.captureWebDriverLogs() || driverToCollectLogsFrom == null) {
            return;
        }
        try {
            var driverLogs = driverToCollectLogsFrom.manage().logs();
            driverLogs.getAvailableLogTypes().forEach(logType -> {
                var logBuilder = new StringBuilder();
                driverLogs.get(logType).getAll().forEach(
                        logEntry -> logBuilder.append(logEntry).append(System.lineSeparator()));
                ReportManagerHelper.attach("Selenium WebDriver Logs", logType, logBuilder.toString());
            });
        } catch (Exception e) {
            ReportManagerHelper.logDiscrete(e, Level.DEBUG);
        }
    }

    static String peekStorageStateOrigin(String filePath) {
        return BrowserStorageStateManager.peekOrigin(filePath);
    }
}
