package com.shaft.validation;

import com.shaft.driver.SHAFT;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

public class KnownDefectAssertionsTest {
    @AfterMethod
    public void reset() {
        KnownDefectAssertions.resetForTests();
    }

    @Test
    public void fourStatesAreRecordedWithoutThrowing() {
        KnownDefectAssertions assertions = new KnownDefectAssertions();
        Assert.assertEquals(assertions.evaluate(true, false, "D-1"), KnownDefectResult.PASS);
        Assert.assertEquals(assertions.evaluate(false, true, "D-1"), KnownDefectResult.KNOWN_DEFECT);
        Assert.assertEquals(assertions.evaluate(true, true, "D-1"), KnownDefectResult.DEFECT_FIXED);
        Assert.assertEquals(assertions.evaluate(false, false, "D-1"), KnownDefectResult.FAIL);
        Assert.assertEquals(KnownDefectAssertions.lastResult(), KnownDefectResult.FAIL);
        Assert.assertEquals(KnownDefectAssertions.allureMetadata("D-1", KnownDefectResult.DEFECT_FIXED)
                .get("knownDefectState"), "DEFECT_FIXED");
        Assert.assertEquals(
                Validations.verifyThat().knownDefect(true, true, "D-1"),
                KnownDefectResult.DEFECT_FIXED);
        Assert.assertEquals(
                SHAFT.Validations.verifyThat().knownDefect(false, true, "D-2"),
                KnownDefectResult.KNOWN_DEFECT);
        Assert.assertEquals(
                SHAFT.Validations.verifyThat().knownDefect(true, true, "D-2"),
                KnownDefectResult.DEFECT_FIXED);
    }
}
