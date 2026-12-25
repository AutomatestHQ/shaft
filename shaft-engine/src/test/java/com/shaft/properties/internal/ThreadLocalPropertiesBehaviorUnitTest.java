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

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        Properties.clearForCurrentThread();
        ThreadLocalPropertiesManager.clear();
    }

    @Test
    public void threadLocalOverrideWinsOverGlobalAndClearRestoresGlobalFallback() {
        ThreadLocalPropertiesManager.setGlobalProperty("headlessExecution", "false");
        ThreadLocalPropertiesManager.setProperty("headlessExecution", "true");
        Assert.assertEquals(ThreadLocalPropertiesManager.getProperty("headlessExecution"), "true");

        ThreadLocalPropertiesManager.clear();
        Assert.assertEquals(ThreadLocalPropertiesManager.getProperty("headlessExecution"), "false");
    }

    @Test
    public void threadLocalOverrideDoesNotLeakAcrossThreads() throws InterruptedException {
        ThreadLocalPropertiesManager.setGlobalProperty("headlessExecution", "false");
        ThreadLocalPropertiesManager.setProperty("headlessExecution", "true");

        AtomicReference<String> seenOnWorker = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            seenOnWorker.set(ThreadLocalPropertiesManager.getProperty("headlessExecution"));
            ThreadLocalPropertiesManager.clear();
        });
        worker.start();
        worker.join(5_000);
        Assert.assertEquals(seenOnWorker.get(), "false");
        Assert.assertEquals(ThreadLocalPropertiesManager.getProperty("headlessExecution"), "true");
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
