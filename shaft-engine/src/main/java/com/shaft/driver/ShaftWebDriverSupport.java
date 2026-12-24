package com.shaft.driver;

import com.shaft.tools.io.internal.TestFrameworkBridge;
import io.appium.java_client.AppiumDriver;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.support.events.EventFiringDecorator;

/**
 * Package-private WebDriver decoration helper backing {@link SHAFT.GUI.WebDriver#getDriver()}.
 */
final class ShaftWebDriverSupport {
    private ShaftWebDriverSupport() {
    }

    static WebDriver decorateDriver(WebDriver rawDriver, boolean enableTrueNativeMode) {
        if (rawDriver instanceof AppiumDriver || rawDriver instanceof RemoteWebDriver) {
            return rawDriver;
        }
        if (!enableTrueNativeMode) {
            return new EventFiringDecorator<>(WebDriver.class,
                    TestFrameworkBridge.createWebDriverListener()).decorate(rawDriver);
        }
        return rawDriver;
    }
}
