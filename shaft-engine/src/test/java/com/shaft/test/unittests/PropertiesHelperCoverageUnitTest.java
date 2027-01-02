package com.shaft.test.unittests;

import com.shaft.driver.SHAFT;
import com.shaft.properties.internal.Properties;
import com.shaft.properties.internal.PropertiesHelper;
import com.shaft.properties.internal.ThreadLocalPropertiesManager;
import com.shaft.tools.internal.support.InternalCliBridge;
import org.apache.commons.lang3.SystemUtils;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

@Test(singleThreaded = true)
public class PropertiesHelperCoverageUnitTest {
    private boolean originalAutoMaximizeBrowserWindow;
    private String originalClearBeforeTypingMode;
    private boolean originalClickUsingJavascriptWhenWebDriverClickFails;
    private boolean originalEnableTrueNativeMode;
    private boolean originalForceCheckTextWasTypedCorrectly;
    private boolean originalRespectBuiltInWaitsInNativeMode;
    private boolean originalHandleNonSelectDropDown;
    private boolean originalValidateSwipeToElement;
    private String originalScrollingMode;
    private int originalMaximumPerformanceMode;
    private boolean originalTelemetryEnabled;

    @BeforeMethod(alwaysRun = true)
    public void setup() {
        PropertiesHelper.initialize();
        originalAutoMaximizeBrowserWindow = SHAFT.Properties.flags.autoMaximizeBrowserWindow();
        originalClearBeforeTypingMode = SHAFT.Properties.flags.clearBeforeTypingMode();
        originalClickUsingJavascriptWhenWebDriverClickFails = SHAFT.Properties.flags.clickUsingJavascriptWhenWebDriverClickFails();
        originalEnableTrueNativeMode = SHAFT.Properties.flags.enableTrueNativeMode();
        originalForceCheckTextWasTypedCorrectly = SHAFT.Properties.flags.forceCheckTextWasTypedCorrectly();
        originalRespectBuiltInWaitsInNativeMode = SHAFT.Properties.flags.respectBuiltInWaitsInNativeMode();
        originalHandleNonSelectDropDown = SHAFT.Properties.flags.handleNonSelectDropDown();
        originalValidateSwipeToElement = SHAFT.Properties.flags.validateSwipeToElement();
        originalScrollingMode = SHAFT.Properties.flags.scrollingMode();
        originalMaximumPerformanceMode = SHAFT.Properties.flags.maximumPerformanceMode();
        originalTelemetryEnabled = SHAFT.Properties.flags.telemetryEnabled();
    }

    @AfterMethod(alwaysRun = true)
    public void cleanup() {
        SHAFT.Properties.flags.set().autoMaximizeBrowserWindow(originalAutoMaximizeBrowserWindow);
        SHAFT.Properties.flags.set().clearBeforeTypingMode(originalClearBeforeTypingMode);
        SHAFT.Properties.flags.set().clickUsingJavascriptWhenWebDriverClickFails(originalClickUsingJavascriptWhenWebDriverClickFails);
        SHAFT.Properties.flags.set().enableTrueNativeMode(originalEnableTrueNativeMode);
        SHAFT.Properties.flags.set().forceCheckTextWasTypedCorrectly(originalForceCheckTextWasTypedCorrectly);
        SHAFT.Properties.flags.set().respectBuiltInWaitsInNativeMode(originalRespectBuiltInWaitsInNativeMode);
        SHAFT.Properties.flags.set().handleNonSelectDropDown(originalHandleNonSelectDropDown);
        SHAFT.Properties.flags.set().validateSwipeToElement(originalValidateSwipeToElement);
        SHAFT.Properties.flags.set().scrollingMode(originalScrollingMode);
        SHAFT.Properties.flags.set().maximumPerformanceMode(originalMaximumPerformanceMode);
        SHAFT.Properties.flags.set().telemetryEnabled(originalTelemetryEnabled);
        Properties.clearForCurrentThread();
    }

    @Test
    public void initializeAndSetKeySystemPropertiesShouldLoadPropertyStateAndSystemKeys() {
        PropertiesHelper.initialize();
        PropertiesHelper.setKeySystemProperties();

        Assert.assertTrue(Properties.isInitialized(), "Properties should be marked as initialized.");
        Assert.assertNotNull(System.getProperty("rp.properties.path"));
        Assert.assertEquals(System.getProperty("webdriver.http.factory"), "jdk-http-client");
        Assert.assertNotNull(System.getProperty("log4j.configurationFile"));
        Assert.assertEquals(System.getProperty("allure.testng.hide.configuration.failures"), "true");
        Assert.assertEquals(System.getProperty("allure.testng.hide.disabled.tests"), "true");

        String previousLog4j = System.getProperty("log4j.configurationFile");
        try {
            String customLog4j = "jar:file:/custom/shaft-cli.jar!/META-INF/shaft-cli/log4j2.properties";
            System.setProperty("log4j.configurationFile", customLog4j);
            PropertiesHelper.setKeySystemProperties();
            Assert.assertEquals(System.getProperty("log4j.configurationFile"), customLog4j);
            Assert.assertEquals(ThreadLocalPropertiesManager.getGlobalOverrides().get("log4j.configurationFile"),
                    customLog4j);

            System.setProperty("log4j.configurationFile", "   ");
            PropertiesHelper.setKeySystemProperties();
            String fallbackLog4j = System.getProperty("log4j.configurationFile");
            Assert.assertNotNull(fallbackLog4j);
            Assert.assertTrue(fallbackLog4j.endsWith("log4j2.properties"));

            // Caller override for allure.testng.hide.configuration.failures must be preserved (Issue #8943 / HRSD)
            System.setProperty("allure.testng.hide.configuration.failures", "false");
            PropertiesHelper.setKeySystemProperties();
            Assert.assertEquals(System.getProperty("allure.testng.hide.configuration.failures"), "false");
            Assert.assertEquals(
                    ThreadLocalPropertiesManager.getGlobalOverrides().get("allure.testng.hide.configuration.failures"),
                    "false");
        } finally {
            System.clearProperty("allure.testng.hide.configuration.failures");
            if (previousLog4j == null) {
                System.clearProperty("log4j.configurationFile");
                PropertiesHelper.setKeySystemProperties();
            } else {
                System.setProperty("log4j.configurationFile", previousLog4j);
                ThreadLocalPropertiesManager.setGlobalProperty("log4j.configurationFile", previousLog4j);
                PropertiesHelper.setKeySystemProperties();
            }
        }
    }

    @Test
    public void initializeAiAgentShouldRunForceDownloadInitializationPath() {
        InternalCliBridge.FileOperations realOps = InternalCliBridge.files();
        List<String> requestedUrls = new ArrayList<>();
        InternalCliBridge.FileOperations stubOps = (InternalCliBridge.FileOperations) Proxy.newProxyInstance(
                InternalCliBridge.FileOperations.class.getClassLoader(),
                new Class<?>[]{InternalCliBridge.FileOperations.class},
                (proxy, method, args) -> {
                    if ("downloadFile".equals(method.getName()) && args != null && args.length == 2) {
                        String url = String.valueOf(args[0]);
                        Path destination = Path.of(String.valueOf(args[1]));
                        requestedUrls.add(url);
                        String fileName = url.substring(url.lastIndexOf('/') + 1);
                        Path parent = destination.getParent();
                        if (parent != null) {
                            Files.createDirectories(parent);
                        }
                        try (InputStream bundled = PropertiesHelper.class.getResourceAsStream("/resources/properties/default/" + fileName)) {
                            Assert.assertNotNull(bundled, "Missing bundled default property resource: " + fileName);
                            Files.copy(bundled, destination, StandardCopyOption.REPLACE_EXISTING);
                        }
                        return URI.create(url).toURL();
                    }
                    try {
                        return method.invoke(realOps, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });

        try (MockedStatic<InternalCliBridge> bridge = Mockito.mockStatic(InternalCliBridge.class)) {
            bridge.when(InternalCliBridge::files).thenReturn(stubOps);
            PropertiesHelper.initializeAiAgent();
        }

        Assert.assertFalse(requestedUrls.isEmpty(), "AI-agent initialization should request default property downloads.");
        Assert.assertTrue(Properties.isInitialized(), "AI-agent initialization should load properties.");
        Assert.assertTrue(new File("target" + File.separator + "temp" + File.separator + "properties").exists(),
                "AI-agent initialization should create the temporary properties directory.");
    }

    @Test
    public void aiAgentPathResolverShouldUseConfiguredWorkspaceRootForRelativePaths() throws Exception {
        Path workspaceRoot = Path.of(System.getProperty("user.dir"), "target", "ai-agent-workspace-root-test")
                .toAbsolutePath()
                .normalize();
        Files.createDirectories(workspaceRoot);
        SHAFT.Properties.paths.set().aiAgentWorkspaceRoot(workspaceRoot.toString());

        Method resolver = PropertiesHelper.class.getDeclaredMethod("resolveAiAgentPath", String.class);
        resolver.setAccessible(true);
        String relativePath = "target" + File.separator + "temp" + File.separator + "properties";
        String absolutePath = workspaceRoot.resolve("absolute-properties").toString();

        Assert.assertEquals(resolver.invoke(null, relativePath),
                workspaceRoot.resolve(relativePath).normalize().toString());
        Assert.assertEquals(resolver.invoke(null, absolutePath),
                Path.of(absolutePath).normalize().toString());
    }

    @Test
    public void postProcessingShouldApplyMobileRemoteAnimatedGifAndSafariOverrides() throws Exception {
        resetPostProcessingGuard();
        SHAFT.Properties.platform.set().targetPlatform("android");
        SHAFT.Properties.platform.set().executionAddress("browserstack");
        SHAFT.Properties.web.set().targetBrowserName("safari");
        SHAFT.Properties.visuals.set().createAnimatedGif(true);
        SHAFT.Properties.visuals.set().screenshotParamsScreenshotType("fullPage");
        SHAFT.Properties.flags.set().clearBeforeTypingMode("native");
        SHAFT.Properties.flags.set().enableTrueNativeMode(false);
        SHAFT.Properties.flags.set().scrollingMode("javascript");

        PropertiesHelper.postProcessing();

        Assert.assertEquals(SHAFT.Properties.visuals.screenshotParamsScreenshotType(), "VIEWPORT");
        Assert.assertEquals(SHAFT.Properties.flags.clearBeforeTypingMode(), "off");
        Assert.assertFalse(SHAFT.Properties.flags.clickUsingJavascriptWhenWebDriverClickFails());
        Assert.assertTrue(SHAFT.Properties.flags.enableTrueNativeMode());
        Assert.assertFalse(SHAFT.Properties.flags.forceCheckTextWasTypedCorrectly());
        Assert.assertFalse(SHAFT.Properties.flags.respectBuiltInWaitsInNativeMode());
        Assert.assertFalse(SHAFT.Properties.flags.handleNonSelectDropDown());
        Assert.assertFalse(SHAFT.Properties.flags.validateSwipeToElement());
        Assert.assertEquals(SHAFT.Properties.flags.scrollingMode(), "w3c");
        Assert.assertFalse(SHAFT.Properties.flags.autoMaximizeBrowserWindow());
        Assert.assertEquals(SHAFT.Properties.mobile.platformName(), "android");
    }

    @Test
    public void postProcessingShouldApplyLocalOsForDesktopAndSkipSecondRunWhenGuardIsSet() throws Exception {
        resetPostProcessingGuard();
        SHAFT.Properties.platform.set().executionAddress("local");
        SHAFT.Properties.platform.set().targetPlatform("customDesktop");

        PropertiesHelper.postProcessing();

        String expectedPlatform;
        if (SystemUtils.IS_OS_WINDOWS) {
            expectedPlatform = org.openqa.selenium.Platform.WINDOWS.toString();
        } else if (SystemUtils.IS_OS_MAC) {
            expectedPlatform = org.openqa.selenium.Platform.MAC.toString();
        } else {
            expectedPlatform = org.openqa.selenium.Platform.LINUX.toString();
        }
        Assert.assertEquals(SHAFT.Properties.platform.targetPlatform(), expectedPlatform);

        SHAFT.Properties.platform.set().executionAddress("browserstack");
        SHAFT.Properties.flags.set().autoMaximizeBrowserWindow(true);
        PropertiesHelper.postProcessing();

        Assert.assertTrue(SHAFT.Properties.flags.autoMaximizeBrowserWindow(),
                "Second postProcessing call should not re-apply overrides when guard is set.");
    }

    @Test
    public void postProcessingPreservesIosAndAndroidTargetsOnLocalExecution() throws Exception {
        for (String target : new String[]{"iOS", "IOS", "iPhone", "iPad", "tvOS"}) {
            Properties.clearForCurrentThread();
            resetPostProcessingGuard();
            SHAFT.Properties.platform.set().executionAddress("local").targetPlatform(target);

            PropertiesHelper.postProcessing();

            Assert.assertEquals(SHAFT.Properties.platform.targetPlatform(), "IOS",
                    "Local execution must not clobber iOS target '" + target + "'");
            Assert.assertEquals(SHAFT.Properties.mobile.platformName(), "ios");
        }

        Properties.clearForCurrentThread();
        resetPostProcessingGuard();
        SHAFT.Properties.platform.set().executionAddress("local").targetPlatform("ANDROID");
        PropertiesHelper.postProcessing();
        Assert.assertEquals(SHAFT.Properties.platform.targetPlatform(), "ANDROID");
        Assert.assertEquals(SHAFT.Properties.mobile.platformName(), "android");

        Properties.clearForCurrentThread();
        resetPostProcessingGuard();
        SHAFT.Properties.platform.set().executionAddress("local").targetPlatform("ANDROID");
        com.shaft.properties.internal.ThreadLocalPropertiesManager.setProperty("mobile_platformName", "iOS");
        PropertiesHelper.postProcessing();
        Assert.assertEquals(SHAFT.Properties.platform.targetPlatform(), "IOS");
        Assert.assertEquals(SHAFT.Properties.mobile.platformName(), "ios");
    }

    @Test
    public void postProcessingFailsFastOnConflictingMobilePlatformNameAndExplicitPlatformName() throws Exception {
        Properties.clearForCurrentThread();
        resetPostProcessingGuard();
        SHAFT.Properties.platform.set().executionAddress("local").targetPlatform("ANDROID");
        SHAFT.Properties.mobile.set().platformName("iOS");
        com.shaft.properties.internal.ThreadLocalPropertiesManager.setProperty("mobile_platformName", "Android");

        IllegalArgumentException conflict = Assert.expectThrows(
                IllegalArgumentException.class, PropertiesHelper::postProcessing);
        Assert.assertTrue(String.valueOf(conflict.getMessage()).contains("Conflicting"), conflict.getMessage());

        // Auto-mirrored platformName does not conflict with explicit mobile_platformName
        Properties.clearForCurrentThread();
        resetPostProcessingGuard();
        SHAFT.Properties.platform.set().executionAddress("local").targetPlatform("ANDROID");
        PropertiesHelper.setMobilePlatform();
        Assert.assertEquals(SHAFT.Properties.mobile.platformName(), "android");
        com.shaft.properties.internal.ThreadLocalPropertiesManager.setProperty("mobile_platformName", "iOS");
        PropertiesHelper.postProcessing();
        Assert.assertEquals(SHAFT.Properties.platform.targetPlatform(), "IOS");
        Assert.assertEquals(SHAFT.Properties.mobile.platformName(), "ios");
    }

    @Test
    public void maximumPerformanceModeTwoShouldEnableHeadlessForNonSafariOnly() throws Exception {
        SHAFT.Properties.flags.set().maximumPerformanceMode(2);

        SHAFT.Properties.web.set().targetBrowserName("chrome");
        SHAFT.Properties.web.set().headlessExecution(false);
        invokeMaximumPerformanceModeOverride();
        Assert.assertTrue(SHAFT.Properties.web.headlessExecution(),
                "Mode 2 should enable headless execution for non-Safari browsers.");

        SHAFT.Properties.web.set().targetBrowserName("safari");
        SHAFT.Properties.web.set().headlessExecution(false);
        invokeMaximumPerformanceModeOverride();
        Assert.assertFalse(SHAFT.Properties.web.headlessExecution(),
                "Mode 2 should keep headless execution disabled for Safari.");
    }

    @Test
    public void maximumPerformanceModeZeroShouldNotOverrideExistingHeadlessValue() throws Exception {
        SHAFT.Properties.flags.set().maximumPerformanceMode(0);
        SHAFT.Properties.web.set().headlessExecution(true);

        invokeMaximumPerformanceModeOverride();

        Assert.assertTrue(SHAFT.Properties.web.headlessExecution(),
                "Mode 0 should leave existing headless value unchanged.");
    }

    @Test
    public void setMobilePlatformShouldIgnoreNonMobileTargetOperatingSystems() {
        SHAFT.Properties.platform.set().targetPlatform("linux");
        SHAFT.Properties.mobile.set().platformName("customPlatform");

        PropertiesHelper.setMobilePlatform();

        Assert.assertEquals(SHAFT.Properties.mobile.platformName(), "customPlatform");
    }

    @Test
    public void postProcessingShouldSetViewportScreenshotTypeForParallelExecution() throws Exception {
        try {
            System.setProperty("setParallel", "METHODS");
            PropertiesHelper.initialize();
            resetPostProcessingGuard();
            SHAFT.Properties.visuals.set().screenshotParamsScreenshotType("FULLPAGE");

            PropertiesHelper.postProcessing();

            Assert.assertEquals(SHAFT.Properties.visuals.screenshotParamsScreenshotType(), "VIEWPORT");
        } finally {
            System.clearProperty("setParallel");
        }
    }

    @Test
    public void postProcessingShouldSetViewportScreenshotTypeForMacPlatform() throws Exception {
        resetPostProcessingGuard();
        SHAFT.Properties.platform.set().executionAddress("browserstack");
        SHAFT.Properties.platform.set().targetPlatform("MAC");
        SHAFT.Properties.visuals.set().screenshotParamsScreenshotType("FULLPAGE");

        PropertiesHelper.postProcessing();

        Assert.assertEquals(SHAFT.Properties.visuals.screenshotParamsScreenshotType(), "VIEWPORT");
    }

    @Test
    public void postProcessingShouldHandleWindowsScreenScalingBranchWithoutThrowing() throws Exception {
        resetPostProcessingGuard();
        SHAFT.Properties.platform.set().executionAddress("browserstack");
        SHAFT.Properties.platform.set().targetPlatform("WINDOWS");

        try {
            PropertiesHelper.postProcessing();
        } catch (Throwable throwable) {
            Assert.fail("postProcessing should not throw for WINDOWS branch.", throwable);
        }
    }

    private void invokeMaximumPerformanceModeOverride() throws Exception {
        Method method = PropertiesHelper.class.getDeclaredMethod("overridePropertiesForMaximumPerformanceMode");
        method.setAccessible(true);
        method.invoke(null);
    }

    private void resetPostProcessingGuard() throws Exception {
        Field field = PropertiesHelper.class.getDeclaredField("postProcessingDone");
        field.setAccessible(true);
        ((AtomicBoolean) field.get(null)).set(false);
    }
}
