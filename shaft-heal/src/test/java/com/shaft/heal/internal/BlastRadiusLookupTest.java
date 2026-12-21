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
            Assert.assertEquals(ReverseCallerIndex.impactedTests(null), 0);
            Assert.assertEquals(ReverseCallerIndex.impactedTests(" "), 0);
            Assert.assertEquals(ReverseCallerIndex.impactedTests("id"), 0);
            Assert.assertEquals(ReverseCallerIndex.impactedTests("By.id: "), 0);
            Assert.assertEquals(ReverseCallerIndex.impactedTests("By.id: x"), 0);
            Assert.assertEquals(ReverseCallerIndex.impactedTests("missing-locator"), 0);
        } finally {
            if (previous == null) {
                System.clearProperty("shaft.heal.blastRadiusRoot");
            } else {
                System.setProperty("shaft.heal.blastRadiusRoot", previous);
            }
        }
    }

    @Test
    public void missingScanRootAndNonTestFilesDoNotCount() throws Exception {
        Path root = Files.createTempDirectory("shaft-blast-miss");
        Files.writeString(root.resolve("Notes.java"), "class Notes { String locator = \"checkout-pay\"; }");
        String previous = System.getProperty("shaft.heal.blastRadiusRoot");
        System.setProperty("shaft.heal.blastRadiusRoot", root.resolve("absent").toString());
        try {
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 0);
            System.setProperty("shaft.heal.blastRadiusRoot", root.toString());
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 0);
            Path tests = root.resolve("src").resolve("test").resolve("java");
            Files.createDirectories(tests);
            Files.writeString(tests.resolve("PayTests.java"), "class PayTests { String locator = \"checkout-pay\"; }");
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 1);
        } finally {
            if (previous == null) {
                System.clearProperty("shaft.heal.blastRadiusRoot");
            } else {
                System.setProperty("shaft.heal.blastRadiusRoot", previous);
            }
        }
    }
}
