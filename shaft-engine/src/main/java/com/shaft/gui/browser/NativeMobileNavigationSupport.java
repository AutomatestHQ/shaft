package com.shaft.gui.browser;

import com.shaft.enums.internal.NavigationAction;
import com.shaft.gui.browser.internal.BrowserActionsHelper;
import io.appium.java_client.android.nativekey.AndroidKey;
import io.appium.java_client.android.nativekey.KeyEvent;
import io.appium.java_client.android.nativekey.PressesKey;
import org.openqa.selenium.UnsupportedCommandException;
import org.openqa.selenium.WebDriver;

/**
 * Package-private native mobile navigation support for {@link BrowserActionsSupport}.
 */
final class NativeMobileNavigationSupport {
    private NativeMobileNavigationSupport() {
    }

    static void perform(WebDriver driver, BrowserActionsHelper browserActionsHelper,
                        NavigationAction navigationAction) {
        if (navigationAction != NavigationAction.BACK) {
            throw new UnsupportedOperationException(
                    "Browser history action " + navigationAction
                            + " is a browser-only action and is not supported in native mobile execution context. "
                            + "Use NavigationAction.BACK or device/touch navigateBack() instead.");
        }
        try {
            navigateBack(driver);
            browserActionsHelper.passAction(driver, "Navigate BACK");
        } catch (UnsupportedOperationException unsupportedOperationException) {
            throw unsupportedOperationException;
        } catch (Exception rootCauseException) {
            browserActionsHelper.failAction(driver, "", rootCauseException);
        }
    }

    static void navigateBack(WebDriver driver) {
        try {
            driver.navigate().back();
        } catch (UnsupportedCommandException unsupportedCommandException) {
            if (driver instanceof PressesKey pressesKey) {
                pressesKey.pressKey(new KeyEvent(AndroidKey.BACK));
                return;
            }
            throw unsupportedCommandException;
        }
    }
}
