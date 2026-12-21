package com.shaft.heal.internal;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;

public class BlastRadiusLookupTest {
    @Test
    public void reverseCallersReplaceOutcomeCountWhenLocatorAppearsInTests() throws Exception {
        Path root = Files.createTempDirectory("shaft-blast");
        Path tests = root.resolve("src").resolve("test").resolve("java");
        Files.createDirectories(tests);
        Files.writeString(tests.resolve("LoginTest.java"), "class LoginTest { String locator = \"checkout-pay\"; }");
        Files.writeString(tests.resolve("CartTest.java"), "class CartTest { String locator = \"checkout-pay\"; }");
        String previous = System.getProperty("shaft.heal.blastRadiusRoot");
        System.setProperty("shaft.heal.blastRadiusRoot", root.toString());
        try {
            HistoryRecord retained = new HistoryRecord(
                    HistoryRecord.CURRENT_SCHEMA_VERSION,
                    "key",
                    "page",
                    "checkout-pay",
                    "",
                    DeterministicScorerTest.fingerprint("pay", "Pay"),
                    "",
                    "now",
                    "sum");
            Assert.assertEquals(BlastRadiusLookup.impactedTestCount(retained), 2);
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 2);
            Assert.assertEquals(ReverseCallerIndex.impactedTests("By.id: checkout-pay"), 2);
            Assert.assertEquals(BlastRadiusLookup.impactedTestCount(null), 1);
        } finally {
            if (previous == null) {
                System.clearProperty("shaft.heal.blastRadiusRoot");
            } else {
                System.setProperty("shaft.heal.blastRadiusRoot", previous);
            }
        }
    }
}
