package com.shaft.tools.internal.support;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Null, charset, sanitization, and deterministic polling contracts for shared support helpers.
 */
public class JavaHelperSupportUnitTest {

    @Test
    public void removeSpecialCharactersAndRegexEscapeHandleNullAndPunctuation() {
        Assert.assertEquals(JavaHelper.removeSpecialCharacters(null), "");
        Assert.assertEquals(JavaHelper.removeSpecialCharacters("A b-1"), "A_b_1");
        Assert.assertEquals(JavaHelper.replaceRegex(new String[]{"@", "#"}, "a@b#c"), "a\\@b\\#c");
    }

    @Test
    public void pollerReturnsImmediatelyWhenConditionHoldsAndBacksOffDeterministically() {
        AtomicInteger attempts = new AtomicInteger();
        AtomicLong clockNanos = new AtomicLong();
        boolean immediate = Poller.await(
                Duration.ofMillis(10),
                Duration.ofMillis(2),
                2.0,
                Duration.ofMillis(5),
                () -> attempts.incrementAndGet() == 1,
                clockNanos::get,
                interval -> clockNanos.addAndGet(interval.toNanos()));
        Assert.assertTrue(immediate);
        Assert.assertEquals(attempts.get(), 1);
        Assert.assertEquals(clockNanos.get(), 0L);

        attempts.set(0);
        boolean recovered = Poller.await(
                Duration.ofMillis(20),
                Duration.ofMillis(2),
                2.0,
                Duration.ofMillis(5),
                () -> attempts.incrementAndGet() >= 3,
                clockNanos::get,
                interval -> clockNanos.addAndGet(interval.toNanos()));
        Assert.assertTrue(recovered);
        Assert.assertEquals(attempts.get(), 3);
        Assert.assertEquals(clockNanos.get(), Duration.ofMillis(6).toNanos());
    }

    @Test
    public void pollerTimesOutCleanlyAndRejectsNullDependencies() {
        Assert.assertFalse(Poller.await(
                Duration.ofMillis(1),
                Duration.ofMillis(1),
                1.0,
                Duration.ofMillis(1),
                () -> false));
        Assert.expectThrows(NullPointerException.class, () -> Poller.await(
                null, Duration.ofMillis(1), 1.0, Duration.ofMillis(1), () -> true));
        Assert.expectThrows(NullPointerException.class, () -> Poller.await(
                Duration.ofMillis(1), Duration.ofMillis(1), 1.0, Duration.ofMillis(1), null));
    }
}
