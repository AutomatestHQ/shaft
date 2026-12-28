package com.shaft.listeners;

import com.shaft.driver.SHAFT;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;

/** Properties set in a base class must reach the tests of its child classes. */
public class BaseClassPropertiesTest extends PropertiesBaseClass {
    @Test
    public void propertiesSetInTheBaseClassReachTheTest() {
        assertEquals(SHAFT.Properties.web.targetBrowserName(), "firefox");
        assertEquals(SHAFT.Properties.timeouts.defaultElementIdentificationTimeout(), 7.0);
    }
}

abstract class PropertiesBaseClass {
    @BeforeClass
    public void chooseBrowser() {
        SHAFT.Properties.web.set().targetBrowserName("firefox");
    }

    @BeforeMethod
    public void chooseTimeout() {
        SHAFT.Properties.timeouts.set().defaultElementIdentificationTimeout(7);
    }
}
