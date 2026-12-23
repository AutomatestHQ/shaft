package com.shaft.gui.element.internal;

import org.testng.Assert;
import org.testng.annotations.Test;

public class MobileFocusFallbackTest {
    @Test
    public void confirmsIosKeyboardFocusAndClampsDprCoordinates() {
        Assert.assertTrue(MobileFocusFallback.isInputFocused(true, false, false));
        Assert.assertTrue(MobileFocusFallback.isInputFocused(false, true, true));
        Assert.assertFalse(MobileFocusFallback.isInputFocused(false, false, true));
        Assert.assertFalse(MobileFocusFallback.isInputFocused(false, true, false));

        Assert.assertEquals(MobileFocusFallback.clampDprPoint(100, 200, 3.0, 1170, 2532),
                new MobileFocusFallback.TapPoint(300, 600));
        Assert.assertEquals(MobileFocusFallback.clampDprPoint(-5, 9999, 2.0, 1080, 1920),
                new MobileFocusFallback.TapPoint(0, 1919));
    }
}
