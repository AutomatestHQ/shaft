package com.shaft.tools.internal.support;

import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Null, charset, and sanitization contracts for shared support helpers.
 */
public class JavaHelperSupportUnitTest {

    @Test
    public void removeSpecialCharactersAndRegexEscapeHandleNullAndPunctuation() {
        Assert.assertEquals(JavaHelper.removeSpecialCharacters(null), "");
        Assert.assertEquals(JavaHelper.removeSpecialCharacters("A b-1"), "A_b_1");
        Assert.assertEquals(JavaHelper.replaceRegex(new String[]{"@", "#"}, "a@b#c"), "a\\@b\\#c");
    }

    @Test
    public void pollerRejectsInvalidBackoffAndTimesOutCleanly() {
        Assert.assertFalse(Poller.await(
                java.time.Duration.ofMillis(1),
                java.time.Duration.ofMillis(1),
                1.0,
                java.time.Duration.ofMillis(1),
                () -> false));
    }
}
