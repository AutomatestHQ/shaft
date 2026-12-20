package com.shaft.gui.playwright.browser;

import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Hermetic Playwright browser-namespace contract checks that do not start a browser.
 */
public class PlaywrightBrowserNamespaceUnitTest {

    @Test
    public void dialogAndPermissionNamespacesRejectNullBrowser() {
        Assert.expectThrows(NullPointerException.class, () -> new DialogActions(null));
        Assert.expectThrows(NullPointerException.class, () -> new PermissionActions(null));
    }
}
