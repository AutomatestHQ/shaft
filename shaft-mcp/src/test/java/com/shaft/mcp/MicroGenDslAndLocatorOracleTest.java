package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** JUnit 5 tests for {@link MicroGenDslAndLocatorOracle}. */
class MicroGenDslAndLocatorOracleTest {

    @TempDir
    Path tmp;

    @Test
    void verifiesRegularCartridgeAndRejectsSymlinkDirectoryEmptyAndOversized() throws IOException {
        Path cart = tmp.resolve("oracle.cmg1");
        Files.write(cart, new byte[]{'C', 'M', 'G', '1', 1, 2});
        assertEquals(6L, MicroGenDslAndLocatorOracle.verifyCartridgeNoFollow(cart));

        Path empty = tmp.resolve("empty.cmg1");
        Files.write(empty, new byte[0]);
        assertThrows(IllegalArgumentException.class, () -> MicroGenDslAndLocatorOracle.verifyCartridgeNoFollow(empty));

        Path oversized = tmp.resolve("oversized.cmg1");
        Files.write(oversized, new byte[MicroGenDslAndLocatorOracle.MAX_CARTRIDGE_BYTES]);
        assertThrows(
                IllegalArgumentException.class, () -> MicroGenDslAndLocatorOracle.verifyCartridgeNoFollow(oversized));

        Path dir = tmp.resolve("subdir");
        Files.createDirectory(dir);
        assertThrows(IllegalArgumentException.class, () -> MicroGenDslAndLocatorOracle.verifyCartridgeNoFollow(dir));

        Path missing = tmp.resolve("missing.cmg1");
        assertThrows(IllegalArgumentException.class, () -> MicroGenDslAndLocatorOracle.verifyCartridgeNoFollow(missing));

        Path symlink = tmp.resolve("link.cmg1");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(symlink, cart);
            symlinkCreated = true;
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Filesystem or security policy disallows symbolic links on this host.
        }
        if (symlinkCreated) {
            assertThrows(
                    IllegalArgumentException.class, () -> MicroGenDslAndLocatorOracle.verifyCartridgeNoFollow(symlink));
        }
    }

    @Test
    void computesShannonEntropyAndRejectsInvalidProbabilities() {
        double h = MicroGenDslAndLocatorOracle.shannonEntropyBits(new double[]{0.25, 0.25, 0.25, 0.25});
        assertEquals(2.0, h, 1e-6);
        assertEquals(0.0, MicroGenDslAndLocatorOracle.shannonEntropyBits(new double[]{1.0, 0.0, 1e-13}), 1e-12);
        assertThrows(
                IllegalArgumentException.class,
                () -> MicroGenDslAndLocatorOracle.shannonEntropyBits(new double[]{-0.1, 1.1}));
        assertThrows(
                IllegalArgumentException.class,
                () -> MicroGenDslAndLocatorOracle.shannonEntropyBits(new double[]{1.5}));
        assertThrows(
                IllegalArgumentException.class,
                () -> MicroGenDslAndLocatorOracle.shannonEntropyBits(new double[]{Double.NaN}));
        assertThrows(
                IllegalArgumentException.class,
                () -> MicroGenDslAndLocatorOracle.shannonEntropyBits(new double[]{Double.POSITIVE_INFINITY}));
    }

    @Test
    void synthesizesLocatorsWithPriorityAndFailsClosedOnNonFiniteEntropy() {
        assertEquals(
                "role=button[name='Submit'] // @n1",
                MicroGenDslAndLocatorOracle.synthesizeLocator(
                        Map.of("role", "button", "name", " \"Submit\"\n"), "@n1", 0.2, 1.5));
        assertEquals(
                "css=#submit // @n2",
                MicroGenDslAndLocatorOracle.synthesizeLocator(
                        Map.of("role", "button", "css", "#submit"), "@n2", 0.5, 1.5));
        assertEquals(
                "xpath=//button[@id='go'] // @n3",
                MicroGenDslAndLocatorOracle.synthesizeLocator(
                        Map.of("xpath", "//button[@id='go']"), "@n3", 0.5, 1.5));
        assertEquals(
                MicroGenDslAndLocatorOracle.ABSTAIN_AMBIGUOUS_DOM,
                MicroGenDslAndLocatorOracle.synthesizeLocator(Map.of(), "@n4", 0.1, 1.5));
        assertEquals(
                MicroGenDslAndLocatorOracle.ABSTAIN_AMBIGUOUS_DOM,
                MicroGenDslAndLocatorOracle.synthesizeLocator(
                        Map.of("role", "button", "name", "Submit"), "@n5", 1.9, 1.5));
        assertEquals(
                MicroGenDslAndLocatorOracle.ABSTAIN_AMBIGUOUS_DOM,
                MicroGenDslAndLocatorOracle.synthesizeLocator(
                        Map.of("css", "#ok"), "@n6", Double.NaN, 1.5));
        assertEquals(
                MicroGenDslAndLocatorOracle.ABSTAIN_AMBIGUOUS_DOM,
                MicroGenDslAndLocatorOracle.synthesizeLocator(
                        Map.of("css", "#ok"), "@n7", 0.2, Double.POSITIVE_INFINITY));
    }

    @Test
    void synthesizesFluentStepsAndEstimatesThroughput() {
        String pw = MicroGenDslAndLocatorOracle.synthesizeFluentStep("playwright", "click", "#submit\r\n");
        assertEquals("await page.locator(\"#submit\").click();", pw);

        String shaft = MicroGenDslAndLocatorOracle.synthesizeFluentStep("shaft", "click", "#submit");
        assertEquals("driver.element().click(By.cssSelector(\"#submit\"));", shaft);

        String nullEngine = MicroGenDslAndLocatorOracle.synthesizeFluentStep(null, "click", "#go");
        assertEquals("driver.element().click(By.cssSelector(\"#go\"));", nullEngine);

        assertEquals(
                MicroGenDslAndLocatorOracle.ABSTAIN_AMBIGUOUS_DOM,
                MicroGenDslAndLocatorOracle.synthesizeFluentStep(
                        "playwright", "click", MicroGenDslAndLocatorOracle.ABSTAIN_AMBIGUOUS_DOM));

        assertTrue(MicroGenDslAndLocatorOracle.estimateO200kTokensPerSec(List.of(pw), 1_000_000L) > 100.0);
        assertEquals(
                0.0,
                MicroGenDslAndLocatorOracle.estimateO200kTokensPerSec(Arrays.asList((String) null), 0L));
    }
}
