package com.shaft.properties.internal;

import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.util.Set;

/**
 * Property precedence, normalization, and unknown-key suggestion behavior.
 */
public class ThreadLocalPropertiesBehaviorUnitTest {

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        Properties.clearForCurrentThread();
        ThreadLocalPropertiesManager.clear();
    }

    @Test
    public void threadLocalOverrideWinsOverGlobalAndUnknownKeysSuggestCloseMatches() {
        ThreadLocalPropertiesManager.setGlobalProperty("headlessExecution", "false");
        ThreadLocalPropertiesManager.setProperty("headlessExecution", "true");
        Assert.assertEquals(ThreadLocalPropertiesManager.getProperty("headlessExecution"), "true");

        Assert.assertEquals(UnknownPropertyKeys.suggestion("headlesExecution", Set.of("headlessExecution")).orElse(""),
                "headlessExecution");
        Assert.assertTrue(UnknownPropertyKeys.suggestion("zzzz-not-a-real-key", Set.of("headlessExecution")).isEmpty());
    }
}
