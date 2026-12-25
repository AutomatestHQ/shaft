package com.shaft.properties.internal;

import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Property precedence, thread isolation, and unknown-key suggestion behavior.
 */
public class ThreadLocalPropertiesBehaviorUnitTest {

    private static final String TEST_PRECEDENCE_KEY = "shaft.test.threadLocalPrecedenceKey";

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        Properties.clearForCurrentThread();
        ThreadLocalPropertiesManager.clear();
    }

    @Test
    public void threadLocalOverrideWinsOverGlobalAndClearRestoresGlobalFallback() {
        ThreadLocalPropertiesManager.setGlobalProperty(TEST_PRECEDENCE_KEY, "false");
        ThreadLocalPropertiesManager.setProperty(TEST_PRECEDENCE_KEY, "true");
        Assert.assertEquals(ThreadLocalPropertiesManager.getProperty(TEST_PRECEDENCE_KEY), "true");

        ThreadLocalPropertiesManager.clear();
        Assert.assertEquals(ThreadLocalPropertiesManager.getProperty(TEST_PRECEDENCE_KEY), "false");
    }

    @Test
    public void threadLocalOverrideDoesNotLeakAcrossThreads() throws InterruptedException {
        ThreadLocalPropertiesManager.setGlobalProperty(TEST_PRECEDENCE_KEY, "false");
        ThreadLocalPropertiesManager.setProperty(TEST_PRECEDENCE_KEY, "true");

        AtomicReference<String> seenOnWorker = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            seenOnWorker.set(ThreadLocalPropertiesManager.getProperty(TEST_PRECEDENCE_KEY));
            ThreadLocalPropertiesManager.clear();
        });
        worker.start();
        worker.join(5_000);
        Assert.assertEquals(seenOnWorker.get(), "false");
        Assert.assertEquals(ThreadLocalPropertiesManager.getProperty(TEST_PRECEDENCE_KEY), "true");
    }

    @Test
    public void unknownKeysSuggestClosestMatchAndIgnoreDistantOrBlankCandidates() {
        Assert.assertEquals(UnknownPropertyKeys.suggestion("headlesExecution", Set.of("headlessExecution")).orElse(""),
                "headlessExecution");
        Assert.assertTrue(UnknownPropertyKeys.suggestion("zzzz-not-a-real-key", Set.of("headlessExecution")).isEmpty());
        Assert.assertTrue(UnknownPropertyKeys.suggestion("", Set.of("headlessExecution")).isEmpty());
        Assert.assertTrue(UnknownPropertyKeys.suggestion("headlessExecution", Set.of()).isEmpty());
    }
}
