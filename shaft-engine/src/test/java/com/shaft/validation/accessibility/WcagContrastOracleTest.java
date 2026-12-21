package com.shaft.validation.accessibility;

import org.testng.Assert;
import org.testng.annotations.Test;

public class WcagContrastOracleTest {
    @Test
    public void aaContrastCatchesLowContrastPairs() {
        Assert.assertTrue(WcagContrastOracle.meetsAa(0x000000, 0xFFFFFF, false));
        Assert.assertFalse(WcagContrastOracle.meetsAa(0x777777, 0x888888, false));
        Assert.assertTrue(WcagContrastOracle.contrastRatio(0x000000, 0xFFFFFF) > 20.0);
    }
}
