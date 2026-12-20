package com.shaft.driver.internal.DriverFactory;

import com.shaft.driver.DriverFactory;
import com.shaft.driver.MobileLiveAttachFacade;
import com.shaft.driver.MobileLiveAttachFacade.LiveAttachOptions;
import com.shaft.driver.SHAFT;
import com.shaft.properties.internal.Properties;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import io.appium.java_client.remote.AutomationName;
import io.appium.java_client.windows.WindowsDriver;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.openqa.selenium.MutableCapabilities;
import org.openqa.selenium.Platform;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

@Test(singleThreaded = true)
public class FiveOsLiveAttachCapabilitiesTest {

    @BeforeMethod(alwaysRun = true)
    public void setUp() {
        Properties.clearForCurrentThread();
        SHAFT.Properties.platform.set().executionAddress("local").targetPlatform("android");
        SHAFT.Properties.mobile.set().browserName("").app("").appPackage("").appActivity("");
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        Properties.clearForCurrentThread();
    }

    @Test
    public void driverTypesExposeAllDesktopTargetsWhileKeepingLegacyWindowsValue() {
        Assert.assertEquals(DriverFactory.DriverType.APPIUM_WINDOWS.getValue(), "WindowsApp");
        Assert.assertEquals(DriverFactory.DriverType.APPIUM_WINCORE.getValue(), "WincoreApp");
        Assert.assertEquals(DriverFactory.DriverType.APPIUM_MAC2.getValue(), "Mac2App");
        Assert.assertEquals(DriverFactory.DriverType.APPIUM_LINUX.getValue(), "LinuxApp");
    }

    @Test
    public void windowsEnumeratorFormatsAndValidatesHwndAndClassifiesUipi() {
        Assert.assertEquals(WindowsTopLevelWindowEnumerator.formatHwndHex(0x1a2bL), "0x1A2B");
        Assert.assertEquals(WindowsTopLevelWindowEnumerator.formatHwndHex(Long.MAX_VALUE), "0x7FFFFFFFFFFFFFFF");
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.formatHwndHex(0L));
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.formatHwndHex(-1L));
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.formatHwndHex(-42L));
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.formatHwndHex(Long.MIN_VALUE));

        Assert.assertEquals(WindowsTopLevelWindowEnumerator.normalizeHwndHex("0x00ff"), "0xFF");
        Assert.assertEquals(WindowsTopLevelWindowEnumerator.normalizeHwndHex("0x7fffffffffffffff"), "0x7FFFFFFFFFFFFFFF");
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.normalizeHwndHex(""));
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.normalizeHwndHex(null));
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.normalizeHwndHex("0x0"));
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.normalizeHwndHex("0xFFFFFFFFFFFFFFFF"));
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.normalizeHwndHex("0x8000000000000000"));
        Assert.assertThrows(IllegalArgumentException.class, () -> WindowsTopLevelWindowEnumerator.normalizeHwndHex("1234"));

        Assert.assertEquals(
                WindowsTopLevelWindowEnumerator.classifyUipi(true),
                WindowsTopLevelWindowEnumerator.ELEVATED_TARGET_UIPI_BLOCKED);
        Assert.assertEquals(WindowsTopLevelWindowEnumerator.classifyUipi(false), "");

        var elevatedInfo = new WindowsTopLevelWindowEnumerator.WindowInfo("0x10", 123L, null, null, true, "");
        Assert.assertEquals(elevatedInfo.hwndHex(), "0x10");
        Assert.assertEquals(elevatedInfo.title(), "");
        Assert.assertEquals(elevatedInfo.processName(), "");
        Assert.assertEquals(elevatedInfo.warningCode(), WindowsTopLevelWindowEnumerator.ELEVATED_TARGET_UIPI_BLOCKED);

        var normalInfo = new WindowsTopLevelWindowEnumerator.WindowInfo(null, 456L, "Calc", "calc.exe", false, "X");
        Assert.assertEquals(normalInfo.hwndHex(), "");
        Assert.assertEquals(normalInfo.warningCode(), "");

        if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            List<WindowsTopLevelWindowEnumerator.WindowInfo> windows =
                    WindowsTopLevelWindowEnumerator.enumerateTopLevelWindows();
            Assert.assertTrue(windows.isEmpty());
        }
    }

    @Test
    public void coversFiveOsCapabilityMatrix() {
        // 1. Windows Wincore
        MutableCapabilities wincore = MobileLiveAttachFacade.applyWincoreCapabilities(
                new MutableCapabilities(), "0x002a4f", false);
        Assert.assertEquals(wincore.getPlatformName(), Platform.WINDOWS);
        Assert.assertEquals(wincore.getCapability("appium:automationName"), "Wincore");
        Assert.assertEquals(wincore.getCapability("appium:appTopLevelWindow"), "0x2A4F");

        IllegalStateException uipi = Assert.expectThrows(
                IllegalStateException.class,
                () -> MobileLiveAttachFacade.applyWincoreCapabilities(new MutableCapabilities(), "0x2A4F", true));
        Assert.assertTrue(uipi.getMessage().contains(MobileLiveAttachFacade.ELEVATED_TARGET_UIPI_BLOCKED));

        // 2. macOS Mac2
        MutableCapabilities mac2 = MobileLiveAttachFacade.applyMac2Capabilities(new MutableCapabilities(), true);
        Assert.assertEquals(mac2.getPlatformName(), Platform.MAC);
        Assert.assertEquals(mac2.getCapability("appium:automationName"), "Mac2");
        Assert.assertEquals(mac2.getCapability("appium:skipAppKill"), true);

        // 3. Linux AT-SPI2
        MutableCapabilities linux = MobileLiveAttachFacade.applyLinuxCapabilities(new MutableCapabilities(), true);
        Assert.assertEquals(linux.getPlatformName(), Platform.LINUX);
        Assert.assertEquals(linux.getCapability("appium:automationName"), "Linux");
        Assert.assertEquals(linux.getCapability("appium:noReset"), true);
        Assert.assertEquals(linux.getCapability("shaft:accessibilityHint"), MobileLiveAttachFacade.LINUX_ATSPI2_HINT);

        // 4. Android UiAutomator2 & Espresso
        for (String automation : List.of(AutomationName.ANDROID_UIAUTOMATOR2, AutomationName.ESPRESSO)) {
            MutableCapabilities android = new MutableCapabilities();
            android.setCapability("appium:automationName", automation);
            LiveAttachOptions androidOpts = new LiveAttachOptions(
                    "LIVE_ATTACH", "http://127.0.0.1:8100", true, 8205, 8105, 9515, 2, null, null);
            MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(android, "Android", androidOpts);
            Assert.assertEquals(android.getCapability("appium:forceAppLaunch"), false);
            Assert.assertEquals(android.getCapability("appium:noReset"), true);
            Assert.assertEquals(android.getCapability("appium:shouldTerminateApp"), false);
            Assert.assertEquals(android.getCapability("appium:autoLaunch"), false);
            Assert.assertEquals(android.getCapability("appium:dontStopAppOnReset"), true);
            Assert.assertEquals(android.getCapability("appium:systemPort"), 8205);
            Assert.assertEquals(android.getCapability("appium:chromedriverPort"), 9515);
            Assert.assertEquals(android.getCapability("appium:displayId"), 2);
            Assert.assertNull(android.getCapability("appium:webDriverAgentUrl"));
            Assert.assertNull(android.getCapability("appium:wdaLocalPort"));
        }

        // 5. iOS XCUITest
        MutableCapabilities ios = new MutableCapabilities();
        ios.setCapability("appium:automationName", AutomationName.IOS_XCUI_TEST);
        LiveAttachOptions iosOpts = new LiveAttachOptions(
                "LIVE", "http://127.0.0.1:8100", true, 8205, 8106, 9515, 1, null, null);
        MobileLiveAttachFacade.applyMobileLiveAttachCapabilities(ios, "iOS", iosOpts);
        Assert.assertEquals(ios.getCapability("appium:forceAppLaunch"), false);
        Assert.assertEquals(ios.getCapability("appium:noReset"), true);
        Assert.assertEquals(ios.getCapability("appium:shouldTerminateApp"), false);
        Assert.assertEquals(ios.getCapability("appium:autoLaunch"), false);
        Assert.assertEquals(ios.getCapability("appium:webDriverAgentUrl"), "http://127.0.0.1:8100");
        Assert.assertEquals(ios.getCapability("appium:usePreinstalledWDA"), true);
        Assert.assertEquals(ios.getCapability("appium:wdaLocalPort"), 8106);
        Assert.assertNull(ios.getCapability("appium:dontStopAppOnReset"));
        Assert.assertNull(ios.getCapability("appium:systemPort"));
        Assert.assertNull(ios.getCapability("appium:chromedriverPort"));
        Assert.assertNull(ios.getCapability("appium:displayId"));
    }

    @Test
    public void optionsManagerGatesFlutterForceAppLaunchAndAppliesLiveAttach() {
        SHAFT.Properties.platform.set().executionAddress("local").targetPlatform("android");
        SHAFT.Properties.mobile.set()
                .browserName("")
                .automationName(AutomationName.FLUTTER_INTEGRATION)
                .flutterServerLaunchTimeout(20)
                .flutterElementWaitTimeout(5);

        // Baseline without live-attach keeps forceAppLaunch=true
        OptionsManager baseline = new OptionsManager();
        baseline.setDriverOptions(DriverFactory.DriverType.APPIUM_FLUTTER, new MutableCapabilities());
        baseline.initializeMobileDesiredCapabilities();
        Assert.assertEquals(baseline.getAppiumCapabilities().getCapability("appium:forceAppLaunch"), true);

        // Live-attach suppresses forceAppLaunch=true and applies zero-reset + ports
        LiveAttachOptions live = new LiveAttachOptions(
                "LIVE", null, null, 8210, null, 9520, 0, null, null);
        MobileLiveAttachFacade.withLiveAttachOptions(live, () -> {
            OptionsManager liveManager = new OptionsManager();
            liveManager.setDriverOptions(DriverFactory.DriverType.APPIUM_FLUTTER, new MutableCapabilities());
            liveManager.initializeMobileDesiredCapabilities();
            MutableCapabilities caps = liveManager.getAppiumCapabilities();
            Assert.assertEquals(caps.getCapability("appium:forceAppLaunch"), false);
            Assert.assertEquals(caps.getCapability("appium:noReset"), true);
            Assert.assertEquals(caps.getCapability("appium:shouldTerminateApp"), false);
            Assert.assertEquals(caps.getCapability("appium:autoLaunch"), false);
            Assert.assertEquals(caps.getCapability("appium:dontStopAppOnReset"), true);
            Assert.assertEquals(caps.getCapability("appium:systemPort"), 8210);
            Assert.assertEquals(caps.getCapability("appium:chromedriverPort"), 9520);
            Assert.assertEquals(caps.getCapability("appium:displayId"), 0);
        });
        Assert.assertNull(MobileLiveAttachFacade.currentLiveAttachOptions());

        // Non-live options keep Flutter forceAppLaunch=true while still applying explicit systemPort
        LiveAttachOptions launch = new LiveAttachOptions(
                "LAUNCH", null, null, 8211, null, null, null, null, null);
        MobileLiveAttachFacade.withLiveAttachOptions(launch, () -> {
            OptionsManager launchManager = new OptionsManager();
            launchManager.setDriverOptions(DriverFactory.DriverType.APPIUM_FLUTTER, new MutableCapabilities());
            launchManager.initializeMobileDesiredCapabilities();
            MutableCapabilities caps = launchManager.getAppiumCapabilities();
            Assert.assertEquals(caps.getCapability("appium:forceAppLaunch"), true);
            Assert.assertEquals(caps.getCapability("appium:systemPort"), 8211);
            Assert.assertNull(caps.getCapability("appium:noReset"));
        });
        Assert.assertNull(MobileLiveAttachFacade.currentLiveAttachOptions());

        // iOS live-attach through OptionsManager
        Properties.clearForCurrentThread();
        SHAFT.Properties.platform.set().executionAddress("local").targetPlatform("ios");
        SHAFT.Properties.mobile.set().browserName("").automationName(AutomationName.IOS_XCUI_TEST);
        LiveAttachOptions iosLive = new LiveAttachOptions(
                "LIVE_ATTACH", "https://127.0.0.1:8101", true, null, 8101, null, null, null, null);
        MobileLiveAttachFacade.withLiveAttachOptions(iosLive, () -> {
            OptionsManager iosManager = new OptionsManager();
            iosManager.setDriverOptions(DriverFactory.DriverType.APPIUM_MOBILE_NATIVE, new MutableCapabilities());
            iosManager.initializeMobileDesiredCapabilities();
            MutableCapabilities caps = iosManager.getAppiumCapabilities();
            Assert.assertEquals(caps.getCapability("appium:forceAppLaunch"), false);
            Assert.assertEquals(caps.getCapability("appium:noReset"), true);
            Assert.assertEquals(caps.getCapability("appium:shouldTerminateApp"), false);
            Assert.assertEquals(caps.getCapability("appium:autoLaunch"), false);
            Assert.assertEquals(caps.getCapability("appium:webDriverAgentUrl"), "https://127.0.0.1:8101");
            Assert.assertEquals(caps.getCapability("appium:usePreinstalledWDA"), true);
            Assert.assertEquals(caps.getCapability("appium:wdaLocalPort"), 8101);
        });
        Assert.assertNull(MobileLiveAttachFacade.currentLiveAttachOptions());
    }

    @Test
    public void windowsAppiumExecutionIncludesWincoreTargetAndAutomationName() {
        SHAFT.Properties.platform.set().targetPlatform(Platform.WINDOWS.name());
        SHAFT.Properties.web.set().targetBrowserName(DriverFactory.DriverType.APPIUM_WINCORE.getValue());
        SHAFT.Properties.mobile.set().automationName("").app("");
        Assert.assertTrue(DriverFactoryHelper.isWindowsAppiumExecution());

        MutableCapabilities wincoreAutomation = new MutableCapabilities();
        wincoreAutomation.setCapability("appium:automationName", "wincore");
        Assert.assertTrue(DriverFactoryHelperSupport.isWindowsAppiumExecution(wincoreAutomation));

        MutableCapabilities blankCapsWithApp = new MutableCapabilities();
        blankCapsWithApp.setCapability("appium:app", "C:\\Windows\\System32\\calc.exe");
        Assert.assertTrue(DriverFactoryHelperSupport.isWindowsAppiumExecution(blankCapsWithApp));

        Assert.assertFalse(DriverFactoryHelperSupport.isWindowsAppiumExecution(new MutableCapabilities()));

        SHAFT.Properties.platform.set().targetPlatform(Platform.LINUX.name());
        Assert.assertFalse(DriverFactoryHelper.isWindowsAppiumExecution());
        Assert.assertFalse(DriverFactoryHelperSupport.isWindowsAppiumExecution(wincoreAutomation));
    }

    @Test
    public void initializeDriverRestoresTargetPlatformWhenDesktopInitializationFails() {
        SHAFT.Properties.platform.set().executionAddress("http://127.0.0.1:4723").targetPlatform("ANDROID");
        SHAFT.Properties.timeouts.set().waitForRemoteServerToBeUp(false);
        SHAFT.Properties.healenium.set().healEnabled(false);
        SHAFT.Properties.mobile.set().browserName("").automationName("").app("");

        DriverFactoryHelper helper = new DriverFactoryHelper();
        try (MockedConstruction<WindowsDriver> ignoredWindows = Mockito.mockConstruction(
                WindowsDriver.class,
                (mock, ctx) -> {
                    throw new RuntimeException("simulated wincore failure");
                });
             MockedConstruction<RemoteWebDriver> ignoredRemote = Mockito.mockConstruction(
                     RemoteWebDriver.class,
                     (mock, ctx) -> {
                         throw new RuntimeException("simulated desktop failure");
                     })) {
            for (DriverFactory.DriverType type : List.of(
                    DriverFactory.DriverType.APPIUM_WINDOWS,
                    DriverFactory.DriverType.APPIUM_WINCORE,
                    DriverFactory.DriverType.APPIUM_MAC2,
                    DriverFactory.DriverType.APPIUM_LINUX)) {
                SHAFT.Properties.platform.set().targetPlatform("ANDROID");
                Assert.expectThrows(RuntimeException.class, () -> helper.initializeDriver(type, new MutableCapabilities()));
                Assert.assertEquals(SHAFT.Properties.platform.targetPlatform(), "ANDROID",
                        "Expected targetPlatform restored after failed init for " + type);
            }
        }
    }

    @Test
    public void win32BridgeGuardsShortTokenBufferAndSkipsUnreadableWindows() throws Exception {
        ClassLoader loader = WindowsTopLevelWindowEnumerator.class.getClassLoader();
        Class<?> bridgeClass = Class.forName(
                WindowsTopLevelWindowEnumerator.class.getName() + "$Win32Bridge", false, loader);
        Class<?> advapiClass = Class.forName(bridgeClass.getName() + "$WinAdvapi32", false, loader);
        Class<?> user32Class = Class.forName(bridgeClass.getName() + "$WinUser32", false, loader);

        Method isHighIntegrityToken = bridgeClass.getDeclaredMethod("isHighIntegrityToken", advapiClass, Pointer.class);

        Object shortFirstCall = Proxy.newProxyInstance(
                advapiClass.getClassLoader(),
                new Class<?>[]{advapiClass},
                (proxy, method, args) -> {
                    if ("GetTokenInformation".equals(method.getName())) {
                        ((IntByReference) args[4]).setValue(Native.POINTER_SIZE - 1);
                        return false;
                    }
                    return null;
                });
        Assert.assertFalse((Boolean) isHighIntegrityToken.invoke(null, shortFirstCall, new Pointer(1L)));

        Object shortSecondCall = Proxy.newProxyInstance(
                advapiClass.getClassLoader(),
                new Class<?>[]{advapiClass},
                (proxy, method, args) -> {
                    if ("GetTokenInformation".equals(method.getName())) {
                        if (args[2] == Pointer.NULL) {
                            ((IntByReference) args[4]).setValue(Native.POINTER_SIZE + 8);
                            return false;
                        }
                        ((IntByReference) args[4]).setValue(Native.POINTER_SIZE - 1);
                        return true;
                    }
                    return null;
                });
        Assert.assertFalse((Boolean) isHighIntegrityToken.invoke(null, shortSecondCall, new Pointer(1L)));

        Method collectWindow = bridgeClass.getDeclaredMethod("collectWindow", user32Class, Pointer.class, List.class);
        Object throwingUser32 = Proxy.newProxyInstance(
                user32Class.getClassLoader(),
                new Class<?>[]{user32Class},
                (proxy, method, args) -> {
                    if ("IsWindowVisible".equals(method.getName())) {
                        return true;
                    }
                    if ("GetWindowTextLengthW".equals(method.getName())) {
                        throw new RuntimeException("unreadable window");
                    }
                    return 0;
                });
        List<WindowsTopLevelWindowEnumerator.WindowInfo> windows = new ArrayList<>();
        collectWindow.invoke(null, throwingUser32, new Pointer(0x100L), windows);
        Assert.assertTrue(windows.isEmpty());
    }
}
