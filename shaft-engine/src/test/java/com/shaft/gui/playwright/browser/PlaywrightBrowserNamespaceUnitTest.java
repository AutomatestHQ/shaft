package com.shaft.gui.playwright.browser;

import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Hermetic Playwright browser-namespace contract checks that do not start a browser.
 */
public class PlaywrightBrowserNamespaceUnitTest {

    @Test
    public void guardedBrowserNamespacesRejectNullBrowserOwner() {
        Assert.expectThrows(NullPointerException.class, () -> new AuthenticationActions(null));
        Assert.expectThrows(NullPointerException.class, () -> new ConsoleActions(null));
        Assert.expectThrows(NullPointerException.class, () -> new ContextActions(null));
        Assert.expectThrows(NullPointerException.class, () -> new DialogActions(null));
        Assert.expectThrows(NullPointerException.class, () -> new NetworkActions(null));
        Assert.expectThrows(NullPointerException.class, () -> new PermissionActions(null));
        Assert.expectThrows(NullPointerException.class, () -> new ScriptActions(null));
        Assert.expectThrows(NullPointerException.class, () -> new StorageActions(null));
    }

    @Test
    public void emulationSubNamespacesReturnOwningEmulationFacade() {
        EmulationActions emulation = new EmulationActions(null);
        Assert.assertSame(emulation.screen().and(), emulation);
        Assert.assertSame(emulation.location().and(), emulation);
        Assert.assertSame(emulation.media().and(), emulation);
        Assert.assertSame(emulation.runtime().and(), emulation);
    }
}
