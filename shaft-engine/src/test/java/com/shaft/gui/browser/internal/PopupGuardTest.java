package com.shaft.gui.browser.internal;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.LinkedHashSet;
import java.util.Set;

public class PopupGuardTest {
    @Test
    public void closesWindowRestoresASurvivingHandle() {
        Set<String> before = new LinkedHashSet<>(Set.of("main", "popup"));
        Set<String> after = new LinkedHashSet<>(Set.of("main"));
        Assert.assertEquals(ClosesWindowGuard.survivingHandle(before, after, "popup", "main"), "main");
        Assert.assertEquals(ClosesWindowGuard.survivingHandle(before, after, "popup", "popup"), "main");
        Assert.assertNotNull(com.shaft.gui.browser.BrowserActions.class.getMethods());
        java.util.function.BiFunction<com.shaft.gui.browser.BrowserActions, String, com.shaft.gui.browser.BrowserActions> close =
                com.shaft.gui.browser.BrowserActions::closesWindow;
        Assert.assertNotNull(close);
    }
}
