package com.shaft.gui.browser;

import com.shaft.driver.SHAFT;
import com.shaft.driver.internal.DriverFactory.DriverFactoryHelper;
import com.shaft.enums.internal.NavigationAction;
import com.shaft.gui.browser.internal.BrowserActionsHelper;
import com.shaft.gui.driver.MobileDeviceActionsContract;
import com.shaft.gui.element.TouchActions;
import com.shaft.gui.element.internal.ElementActionsHelper;
import com.shaft.properties.internal.Properties;
import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.android.nativekey.AndroidKey;
import io.appium.java_client.android.nativekey.KeyEvent;
import io.appium.java_client.ios.IOSDriver;
import io.appium.java_client.remote.SessionId;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.openqa.selenium.UnsupportedCommandException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class NativeMobileNavigationUnitTest {
    @AfterMethod(alwaysRun = true)
    public void resetProperties() {
        Properties.clearForCurrentThread();
    }

    private static void enableNativeMobile(String platformName) {
        Properties.platform.set().targetPlatform(platformName);
        Properties.mobile.set().platformName(platformName);
        Properties.mobile.set().browserName("");
        Properties.visuals.set().createAnimatedGif(false);
        Properties.visuals.set().screenshotParamsWhenToTakeAScreenshot("Never");
        Properties.reporting.set().captureElementName(false);
    }

    private static void enableDesktopWeb() {
        Properties.platform.set().targetPlatform("LINUX");
        Properties.mobile.set().platformName("");
        Properties.mobile.set().browserName("");
        Properties.web.set().targetBrowserName("chrome");
    }

    private static DriverFactoryHelper mockHelper(WebDriver driver) {
        DriverFactoryHelper helper = mock(DriverFactoryHelper.class);
        when(helper.getDriver()).thenReturn(driver);
        return helper;
    }

    @Test(description = "Native Android BACK invokes navigate().back() without calling getCurrentUrl()")
    public void nativeAndroidBackSucceedsWithoutGetCurrentUrl() {
        enableNativeMobile("Android");
        Assert.assertTrue(DriverFactoryHelper.isMobileNativeExecution());

        AndroidDriver driver = mock(AndroidDriver.class);
        WebDriver.Navigation navigation = mock(WebDriver.Navigation.class);
        when(driver.navigate()).thenReturn(navigation);
        BrowserActionsHelper browserActionsHelper = mock(BrowserActionsHelper.class);

        BrowserActionsSupport.performNavigationAction(mockHelper(driver), browserActionsHelper, NavigationAction.BACK);

        verify(navigation).back();
        verify(driver, never()).getCurrentUrl();
        verify(browserActionsHelper).passAction(driver, "Navigate BACK");
    }

    @Test(description = "Native iOS BACK invokes navigate().back() without calling getCurrentUrl()")
    public void nativeIosBackSucceedsWithoutGetCurrentUrl() {
        enableNativeMobile("iOS");
        Assert.assertTrue(DriverFactoryHelper.isMobileNativeExecution());

        IOSDriver driver = mock(IOSDriver.class);
        WebDriver.Navigation navigation = mock(WebDriver.Navigation.class);
        when(driver.navigate()).thenReturn(navigation);
        BrowserActionsHelper browserActionsHelper = mock(BrowserActionsHelper.class);

        BrowserActionsSupport.performNavigationAction(mockHelper(driver), browserActionsHelper, NavigationAction.BACK);

        verify(navigation).back();
        verify(driver, never()).getCurrentUrl();
        verify(browserActionsHelper).passAction(driver, "Navigate BACK");
    }

    @Test(description = "Native Android BACK falls back to AndroidKey.BACK when navigate().back() is unsupported")
    public void nativeAndroidBackFallsBackToAndroidKeyBack() {
        enableNativeMobile("Android");
        AndroidDriver driver = mock(AndroidDriver.class);
        WebDriver.Navigation navigation = mock(WebDriver.Navigation.class);
        when(driver.navigate()).thenReturn(navigation);
        doThrow(new UnsupportedCommandException("back not supported")).when(navigation).back();
        BrowserActionsHelper browserActionsHelper = mock(BrowserActionsHelper.class);

        BrowserActionsSupport.performNavigationAction(mockHelper(driver), browserActionsHelper, NavigationAction.BACK);

        ArgumentCaptor<KeyEvent> keyCaptor = ArgumentCaptor.forClass(KeyEvent.class);
        verify(driver).pressKey(keyCaptor.capture());
        Assert.assertEquals(keyCaptor.getValue().build(), new KeyEvent(AndroidKey.BACK).build());
        verify(driver, never()).getCurrentUrl();
        verify(browserActionsHelper).passAction(driver, "Navigate BACK");
    }

    @Test(description = "Native mobile FORWARD and REFRESH throw UnsupportedOperationException without getCurrentUrl()")
    public void nativeForwardAndRefreshThrowUnsupportedOperationException() {
        enableNativeMobile("Android");
        AndroidDriver android = mock(AndroidDriver.class);
        BrowserActionsHelper browserActionsHelper = mock(BrowserActionsHelper.class);

        UnsupportedOperationException forwardEx = Assert.expectThrows(UnsupportedOperationException.class,
                () -> BrowserActionsSupport.performNavigationAction(mockHelper(android), browserActionsHelper, NavigationAction.FORWARD));
        Assert.assertTrue(String.valueOf(forwardEx.getMessage()).contains("FORWARD"), String.valueOf(forwardEx.getMessage()));

        UnsupportedOperationException refreshEx = Assert.expectThrows(UnsupportedOperationException.class,
                () -> BrowserActionsSupport.performNavigationAction(mockHelper(android), browserActionsHelper, NavigationAction.REFRESH));
        Assert.assertTrue(String.valueOf(refreshEx.getMessage()).contains("REFRESH"), String.valueOf(refreshEx.getMessage()));

        verify(android, never()).getCurrentUrl();
        verify(browserActionsHelper, never()).failAction(any(), anyString(), any());

        enableNativeMobile("iOS");
        IOSDriver ios = mock(IOSDriver.class);
        Assert.expectThrows(UnsupportedOperationException.class,
                () -> BrowserActionsSupport.performNavigationAction(mockHelper(ios), browserActionsHelper, NavigationAction.FORWARD));
        Assert.expectThrows(UnsupportedOperationException.class,
                () -> BrowserActionsSupport.performNavigationAction(mockHelper(ios), browserActionsHelper, NavigationAction.REFRESH));
        verify(ios, never()).getCurrentUrl();
    }

    @Test(description = "DeviceActions.navigateBack() delegates to navigate().back() and falls back to AndroidKey.BACK")
    public void deviceActionsNavigateBackDelegatesAndFallsBack() {
        AndroidDriver driver = mock(AndroidDriver.class);
        WebDriver.Navigation navigation = mock(WebDriver.Navigation.class);
        when(driver.getSessionId()).thenReturn(new SessionId("android-back"));
        when(driver.navigate()).thenReturn(navigation);

        MobileDeviceActionsContract device = new SHAFT.GUI.WebDriver(driver).mobile().device();
        Assert.assertSame(device.navigateBack(), device);
        verify(navigation).back();

        doThrow(new UnsupportedCommandException("unsupported back")).when(navigation).back();
        Assert.assertSame(device.navigateBack(), device);
        ArgumentCaptor<KeyEvent> keyCaptor = ArgumentCaptor.forClass(KeyEvent.class);
        verify(driver).pressKey(keyCaptor.capture());
        Assert.assertEquals(keyCaptor.getValue().build(), new KeyEvent(AndroidKey.BACK).build());
    }

    @Test(description = "TouchActions.navigateBack() delegates to navigate().back() with AndroidKey.BACK fallback")
    public void touchActionsNavigateBackDelegatesAndFallsBack() {
        enableNativeMobile("Android");
        AndroidDriver driver = mock(AndroidDriver.class);
        WebDriver.Navigation navigation = mock(WebDriver.Navigation.class);
        when(driver.navigate()).thenReturn(navigation);
        doThrow(new UnsupportedCommandException("unsupported back")).when(navigation).back();

        try (MockedConstruction<ElementActionsHelper> helpers = Mockito.mockConstruction(ElementActionsHelper.class)) {
            TouchActions touch = new TouchActions(mockHelper(driver));
            Assert.assertSame(touch.navigateBack(), touch);

            verify(navigation).back();
            ArgumentCaptor<KeyEvent> keyCaptor = ArgumentCaptor.forClass(KeyEvent.class);
            verify(driver).pressKey(keyCaptor.capture());
            Assert.assertEquals(keyCaptor.getValue().build(), new KeyEvent(AndroidKey.BACK).build());
            Assert.assertFalse(helpers.constructed().isEmpty());
            verify(helpers.constructed().getFirst()).passAction(eq(driver), isNull(), eq("navigateBack"),
                    eq("Navigate BACK"), isNull(), isNull());
        }
    }

    @Test(description = "Desktop web BACK preserves getCurrentUrl() and URL change verification")
    public void webBackPreservesExistingUrlCheckBehavior() {
        enableDesktopWeb();
        Assert.assertFalse(DriverFactoryHelper.isMobileNativeExecution());

        WebDriver driver = mock(WebDriver.class);
        WebDriver.Navigation navigation = mock(WebDriver.Navigation.class);
        when(driver.navigate()).thenReturn(navigation);
        when(driver.getCurrentUrl()).thenReturn("https://example.com/page2", "https://example.com/page1");
        BrowserActionsHelper browserActionsHelper = mock(BrowserActionsHelper.class);

        BrowserActionsSupport.performNavigationAction(mockHelper(driver), browserActionsHelper, NavigationAction.BACK);

        verify(navigation).back();
        verify(browserActionsHelper).waitUntilUrlIsNot(driver, "https://example.com/page2");
        verify(browserActionsHelper).passAction(driver, "Navigate BACK to https://example.com/page1");
    }

    @Test(description = "Native iOS BACK invokes failAction on UnsupportedCommandException and WebDriverException")
    public void nativeIosBackFailsActionOnUnsupportedAndWebDriverException() {
        enableNativeMobile("iOS");
        IOSDriver driver = mock(IOSDriver.class);
        WebDriver.Navigation navigation = mock(WebDriver.Navigation.class);
        when(driver.navigate()).thenReturn(navigation);
        BrowserActionsHelper browserActionsHelper = mock(BrowserActionsHelper.class);

        UnsupportedCommandException unsupported = new UnsupportedCommandException("unsupported ios back");
        doThrow(unsupported).when(navigation).back();
        NativeMobileNavigationSupport.perform(driver, browserActionsHelper, NavigationAction.BACK);
        verify(browserActionsHelper).failAction(driver, "", unsupported);

        WebDriverException wdError = new WebDriverException("session error");
        doThrow(wdError).when(navigation).back();
        NativeMobileNavigationSupport.perform(driver, browserActionsHelper, NavigationAction.BACK);
        verify(browserActionsHelper).failAction(driver, "", wdError);
    }

    @Test(description = "TouchActions.navigateBack() calls failAction when iOS throws UnsupportedCommandException or WebDriverException")
    public void touchActionsNavigateBackFailsActionOnIosWebDriverException() {
        enableNativeMobile("iOS");
        IOSDriver driver = mock(IOSDriver.class);
        WebDriver.Navigation navigation = mock(WebDriver.Navigation.class);
        when(driver.navigate()).thenReturn(navigation);
        UnsupportedCommandException unsupported = new UnsupportedCommandException("ios back unsupported");
        WebDriverException wdError = new WebDriverException("ios back failed");
        doThrow(unsupported).doThrow(wdError).when(navigation).back();

        try (MockedConstruction<ElementActionsHelper> helpers = Mockito.mockConstruction(ElementActionsHelper.class)) {
            TouchActions touch = new TouchActions(mockHelper(driver));
            Assert.assertSame(touch.navigateBack(), touch);
            Assert.assertSame(touch.navigateBack(), touch);

            Assert.assertFalse(helpers.constructed().isEmpty());
            verify(helpers.constructed().getFirst()).failAction(driver, "Navigate BACK", null, unsupported);
            verify(helpers.constructed().getFirst()).failAction(driver, "Navigate BACK", null, wdError);
        }
    }

    @Test(description = "DeviceActions.navigateBack() propagates UnsupportedCommandException on non-PressesKey iOS driver")
    public void deviceActionsNavigateBackPropagatesUnsupportedOnIos() {
        IOSDriver driver = mock(IOSDriver.class);
        WebDriver.Navigation navigation = mock(WebDriver.Navigation.class);
        when(driver.getSessionId()).thenReturn(new SessionId("ios-back"));
        when(driver.navigate()).thenReturn(navigation);
        doThrow(new UnsupportedCommandException("ios back unsupported")).when(navigation).back();

        MobileDeviceActionsContract device = new SHAFT.GUI.WebDriver(driver).mobile().device();
        Assert.expectThrows(UnsupportedCommandException.class, device::navigateBack);
    }
}
