package com.shaft.gui.browser.internal;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.LinkedHashSet;
import java.util.List;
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

    @Test
    public void survivingHandleCoversEmptyAfterAndOrderedSurvivors() {
        try {
            ClosesWindowGuard.survivingHandle(Set.of("main"), Set.of(), "popup", "main");
            Assert.fail("expected no surviving handle");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("No surviving window"));
        }
        Set<String> before = new LinkedHashSet<>(List.of("main", "popup", "other"));
        Set<String> after = new LinkedHashSet<>(List.of("other", "popup"));
        Assert.assertEquals(ClosesWindowGuard.survivingHandle(before, after, "main", "gone"), "popup");
        Assert.assertEquals(ClosesWindowGuard.survivingHandle(null, Set.of("kept"), "closed", null), "kept");
    }
}
