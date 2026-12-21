package com.shaft.validation.accessibility;

import org.testng.Assert;
import org.testng.annotations.Test;

public class RtlBidiOracleTest {
    @Test
    public void arEgRequiresRtlAndBdiIsolation() {
        Assert.assertTrue(RtlBidiOracle.isRtlLayoutValid("ar-EG", "rtl", true));
        Assert.assertFalse(RtlBidiOracle.isRtlLayoutValid("ar-EG", "ltr", true));
        Assert.assertFalse(RtlBidiOracle.isRtlLayoutValid("ar-EG", "rtl", false));
        Assert.assertTrue(RtlBidiOracle.logicalStartIsOnTheRight(400, 40));
    }
}
