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

    @Test
    public void shaftCheckoutRootDoesNotScanLibraryTests() throws Exception {
        Path root = Files.createTempDirectory("shaft-blast-repo");
        Files.createDirectories(root.resolve("shaft-heal"));
        Files.createDirectories(root.resolve("shaft-engine"));
        Path tests = root.resolve("shaft-heal").resolve("src").resolve("test").resolve("java");
        Files.createDirectories(tests);
        Files.writeString(tests.resolve("PayTest.java"), "class PayTest { String locator = \"checkout-pay\"; }");
        String previousRoot = System.getProperty("shaft.heal.blastRadiusRoot");
        String previousDir = System.getProperty("user.dir");
        System.clearProperty("shaft.heal.blastRadiusRoot");
        System.setProperty("user.dir", root.toString());
        try {
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 0);
            Path healOnly = Files.createTempDirectory("shaft-blast-heal-only");
            Files.createDirectories(healOnly.resolve("shaft-heal"));
            Path healTests = healOnly.resolve("src").resolve("test").resolve("java");
            Files.createDirectories(healTests);
            Files.writeString(healTests.resolve("PayTest.java"), "class PayTest { String locator = \"checkout-pay\"; }");
            System.setProperty("user.dir", healOnly.toString());
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 1);
            Path namedHeal = Files.createTempDirectory("shaft-blast-named").resolve("shaft-heal");
            Files.createDirectories(namedHeal);
            System.setProperty("user.dir", namedHeal.toString());
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 0);
            Path engineOnly = Files.createTempDirectory("shaft-blast-engine-only");
            Files.createDirectories(engineOnly.resolve("shaft-engine"));
            Path engineTests = engineOnly.resolve("src").resolve("test").resolve("java");
            Files.createDirectories(engineTests);
            Files.writeString(engineTests.resolve("PayTest.java"), "class PayTest { String locator = \"checkout-pay\"; }");
            System.setProperty("user.dir", engineOnly.toString());
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 1);
        } finally {
            if (previousDir == null) {
                System.clearProperty("user.dir");
            } else {
                System.setProperty("user.dir", previousDir);
            }
            if (previousRoot == null) {
                System.clearProperty("shaft.heal.blastRadiusRoot");
            } else {
                System.setProperty("shaft.heal.blastRadiusRoot", previousRoot);
            }
        }
    }

    @Test
    public void blankRootFallsBackToUserDirAndUnreadableTestsAreIgnored() throws Exception {
        Path root = Files.createTempDirectory("shaft-blast-cwd");
        Path tests = root.resolve("src").resolve("test").resolve("java");
        Files.createDirectories(tests);
        Path readable = tests.resolve("PayTest.java");
        Files.writeString(readable, "class PayTest { String locator = \"checkout-pay\"; }");
        Path unreadable = tests.resolve("HiddenTest.java");
        Files.writeString(unreadable, "class HiddenTest { String locator = \"checkout-pay\"; }");
        String previousRoot = System.getProperty("shaft.heal.blastRadiusRoot");
        String previousDir = System.getProperty("user.dir");
        System.clearProperty("shaft.heal.blastRadiusRoot");
        System.setProperty("user.dir", root.toString());
        try {
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 2);
            Assert.assertTrue(unreadable.toFile().setReadable(false, false));
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 1);
        } finally {
            unreadable.toFile().setReadable(true, false);
            if (previousDir == null) {
                System.clearProperty("user.dir");
            } else {
                System.setProperty("user.dir", previousDir);
            }
            if (previousRoot == null) {
                System.clearProperty("shaft.heal.blastRadiusRoot");
            } else {
                System.setProperty("shaft.heal.blastRadiusRoot", previousRoot);
            }
        }
    }

    @Test
    public void scanStopsAfterTheFileCap() throws Exception {
        Path root = Files.createTempDirectory("shaft-blast-cap");
        Path tests = root.resolve("src").resolve("test").resolve("java");
        Files.createDirectories(tests);
        for (int i = 0; i < 4001; i++) {
            Files.writeString(tests.resolve("Cap" + i + "Test.java"), "class Cap" + i + "Test {}");
        }
        String previous = System.getProperty("shaft.heal.blastRadiusRoot");
        System.setProperty("shaft.heal.blastRadiusRoot", root.toString());
        try {
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 0);
        } finally {
            if (previous == null) {
                System.clearProperty("shaft.heal.blastRadiusRoot");
            } else {
                System.setProperty("shaft.heal.blastRadiusRoot", previous);
            }
        }
    }

    @Test
    public void scipIndexReferencesEnrichBlastRadiusFanIn() throws Exception {
        Path root = Files.createTempDirectory("shaft-blast-scip");
        Path scipDir = root.resolve(".shaft");
        Files.createDirectories(scipDir);
        Path scip = scipDir.resolve("scip.index");
        Files.writeString(scip, "CheckoutTest#pay By.id: checkout-pay\nOrderTest#pay checkout-pay\nOtherTest#noop other\n");
        String previous = System.getProperty("shaft.heal.blastRadiusRoot");
        System.setProperty("shaft.heal.blastRadiusRoot", root.toString());
        try {
            Assert.assertEquals(ReverseCallerIndex.impactedTests("By.id: checkout-pay"), 2);
            HistoryRecord retained = new HistoryRecord(
                    HistoryRecord.CURRENT_SCHEMA_VERSION,
                    "key",
                    "page",
                    "By.id: checkout-pay",
                    "",
                    DeterministicScorerTest.fingerprint("pay", "Pay"),
                    "",
                    "now",
                    "sum");
            com.shaft.heal.BlastRadiusScorer.Impact impact = BlastRadiusLookup.impactFor(retained);
            Assert.assertEquals(impact.impactedTestCount(), 2);
            Assert.assertEquals(impact.graphProvenance(), "scip");
            Assert.assertEquals(impact.blastRadiusDepth(), 2);
            Assert.assertEquals(com.shaft.heal.AutoHealImpactReceipt.payload(impact).get("graphProvenance"), "scip");
            Assert.assertEquals(ReverseCallerIndex.impactedTests("missing-scip-ref"), 0);
            Assert.assertTrue(scip.toFile().setReadable(false, false));
            Assert.assertEquals(ReverseCallerIndex.impactedTests("By.id: checkout-pay"), 0);
        } finally {
            scip.toFile().setReadable(true, false);
            if (previous == null) {
                System.clearProperty("shaft.heal.blastRadiusRoot");
            } else {
                System.setProperty("shaft.heal.blastRadiusRoot", previous);
            }
        }
    }

    @Test
    public void scipIndexRejectsBinaryInvalidUtf8SymlinksAndOversizedFiles() throws Exception {
        String previous = System.getProperty("shaft.heal.blastRadiusRoot");
        try {
            // Binary / invalid UTF-8 SCIP index returns 0 without throwing UncheckedIOException.
            Path binaryRoot = Files.createTempDirectory("shaft-blast-scip-bin");
            Path binaryDir = Files.createDirectories(binaryRoot.resolve(".shaft"));
            Files.write(binaryDir.resolve("scip.index"), new byte[]{(byte) 0xFF, (byte) 0xFE, 0x00, (byte) 0x80, 0x0A});
            System.setProperty("shaft.heal.blastRadiusRoot", binaryRoot.toString());
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 0);

            // Oversized (> 4 MiB) SCIP index returns 0.
            Path bigRoot = Files.createTempDirectory("shaft-blast-scip-big");
            Path bigDir = Files.createDirectories(bigRoot.resolve(".shaft"));
            byte[] oversized = new byte[4 * 1024 * 1024 + 16];
            byte[] marker = "checkout-pay\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            System.arraycopy(marker, 0, oversized, 0, marker.length);
            Files.write(bigDir.resolve("scip.index"), oversized);
            System.setProperty("shaft.heal.blastRadiusRoot", bigRoot.toString());
            Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 0);

            // Symlinked scip.index returns 0.
            Path symFileRoot = Files.createTempDirectory("shaft-blast-scip-symfile");
            Path targetFile = symFileRoot.resolve("real-scip.index");
            Files.writeString(targetFile, "CheckoutTest#pay checkout-pay\n");
            Path symFileDir = Files.createDirectories(symFileRoot.resolve(".shaft"));
            try {
                Files.createSymbolicLink(symFileDir.resolve("scip.index"), targetFile);
                System.setProperty("shaft.heal.blastRadiusRoot", symFileRoot.toString());
                Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 0);
            } catch (UnsupportedOperationException ignored) {
                // Non-symlink filesystem.
            }

            // Symlinked .shaft directory returns 0.
            Path symDirRoot = Files.createTempDirectory("shaft-blast-scip-symdir");
            Path realDir = Files.createDirectories(symDirRoot.resolve("real-shaft"));
            Files.writeString(realDir.resolve("scip.index"), "CheckoutTest#pay checkout-pay\n");
            try {
                Files.createSymbolicLink(symDirRoot.resolve(".shaft"), realDir);
                System.setProperty("shaft.heal.blastRadiusRoot", symDirRoot.toString());
                Assert.assertEquals(ReverseCallerIndex.impactedTests("checkout-pay"), 0);
            } catch (UnsupportedOperationException ignored) {
                // Non-symlink filesystem.
            }
        } finally {
            if (previous == null) {
                System.clearProperty("shaft.heal.blastRadiusRoot");
            } else {
                System.setProperty("shaft.heal.blastRadiusRoot", previous);
            }
        }
    }
}
