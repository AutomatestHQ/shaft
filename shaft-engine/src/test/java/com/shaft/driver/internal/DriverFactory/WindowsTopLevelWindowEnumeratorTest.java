package com.shaft.driver.internal.DriverFactory;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Locale;

/**
 * Windows smoke coverage for {@link WindowsTopLevelWindowEnumerator#inspectProcessName(int)} (#8529).
 */
public class WindowsTopLevelWindowEnumeratorTest {

    @Test
    public void inspectProcessWithNonZeroPidIsSafeAndWindowsSpecific() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        int pid = (int) ProcessHandle.current().pid();
        Assert.assertTrue(pid != 0, "current process pid must be non-zero");

        String processName = WindowsTopLevelWindowEnumerator.inspectProcessName(pid);
        Assert.assertEquals(WindowsTopLevelWindowEnumerator.inspectProcessName(0), "");
        if (osName.contains("win")) {
            Assert.assertFalse(processName.isBlank(), "Windows inspectProcess(pid != 0) must return a process name");
        } else {
            Assert.assertEquals(processName, "");
        }
    }
}
