package com.shaft.gui.internal.perf;

import org.testng.Assert;
import org.testng.annotations.Test;

public class CoreWebVitalsGateTest {
    @Test
    public void reportsExactClsScoreAndCulpritSelector() {
        String script = CoreWebVitalsGate.observerScript();
        Assert.assertTrue(script.contains("layout-shift"));
        Assert.assertTrue(script.contains("largest-contentful-paint"));
        Assert.assertTrue(script.contains("buffered:true"));

        CoreWebVitalsGate.CwvVerdict pass = CoreWebVitalsGate.evaluate(
                new CoreWebVitalsGate.CwvSnapshot(0.02, "img.hero", 1200, "img.hero", 80, "button.buy"),
                0.1, 2500, 200);
        Assert.assertTrue(pass.passed());

        CoreWebVitalsGate.CwvVerdict fail = CoreWebVitalsGate.evaluate(
                new CoreWebVitalsGate.CwvSnapshot(0.24, "img.banner-unsized", 3100, "img.hero", 260, "button.pay"),
                0.1, 2500, 200);
        Assert.assertFalse(fail.passed());
        Assert.assertEquals(fail.violations().size(), 3);
        Assert.assertTrue(fail.violations().getFirst().contains("0.24"));
        Assert.assertTrue(fail.violations().getFirst().contains("img.banner-unsized"));
    }
}
