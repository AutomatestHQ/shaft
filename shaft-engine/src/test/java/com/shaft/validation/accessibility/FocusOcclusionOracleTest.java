package com.shaft.validation.accessibility;

import org.testng.Assert;
import org.testng.annotations.Test;

public class FocusOcclusionOracleTest {
    @Test
    public void stickyHeaderOccludesFocusedControl() {
        FocusOcclusionOracle.Box header = new FocusOcclusionOracle.Box(0, 0, 800, 80);
        FocusOcclusionOracle.Box focused = new FocusOcclusionOracle.Box(20, 10, 120, 30);
        FocusOcclusionOracle.Box visible = new FocusOcclusionOracle.Box(20, 120, 120, 30);
        Assert.assertTrue(FocusOcclusionOracle.isOccluded(focused, header));
        Assert.assertFalse(FocusOcclusionOracle.isOccluded(visible, header));
    }
}
