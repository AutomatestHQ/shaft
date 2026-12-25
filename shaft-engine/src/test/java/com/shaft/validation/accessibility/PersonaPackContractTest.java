package com.shaft.validation.accessibility;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class PersonaPackContractTest {
    @Test
    public void eightPersonaPackAndDriftTrackExist() throws Exception {
        Path personas = Path.of("src/test/resources/accessibility/personas-8.json");
        if (!Files.isRegularFile(personas)) {
            personas = Path.of("shaft-engine/src/test/resources/accessibility/personas-8.json");
        }
        Path drift = personas.getParent().resolve("d1-d6-drift.json");
        Assert.assertTrue(Files.readString(personas).contains("\"id\": \"p8\"")
                || Files.readString(personas).contains("\"id\":\"p8\""));
        String driftJson = Files.readString(drift);
        Assert.assertTrue(driftJson.contains("D6"));
        Assert.assertTrue(driftJson.contains("product_bug"));
    }

    @Test
    public void runtimePersonaPackAndCombinedOraclesValidateCleanly() {
        List<AccessibilityPersonaPack.Persona> personas = AccessibilityPersonaPack.loadPersonas();
        Assert.assertEquals(personas.size(), 8);
        Assert.assertTrue(personas.stream().anyMatch(p -> "p4".equals(p.id()) && "ar-EG".equals(p.locale())));
        Assert.assertTrue(personas.stream().anyMatch(p -> "p8".equals(p.id())));

        List<AccessibilityPersonaPack.DriftTask> tasks = AccessibilityPersonaPack.loadDriftTasks();
        Assert.assertEquals(tasks.size(), 6);
        Assert.assertTrue(tasks.stream().anyMatch(t -> "D6".equals(t.id()) && t.negativeOracle()));
        Assert.assertTrue(tasks.stream().filter(t -> !"D6".equals(t.id())).noneMatch(AccessibilityPersonaPack.DriftTask::negativeOracle));

        AccessibilityPersonaPack.OracleReport clean = AccessibilityPersonaPack.evaluateOracles(
                0x111111, 0xFFFFFF, false,
                new FocusOcclusionOracle.Box(10, 120, 100, 40),
                new FocusOcclusionOracle.Box(0, 0, 1200, 64),
                "ar-EG", "rtl", true, 900, 120);
        Assert.assertTrue(clean.passed());
        Assert.assertTrue(clean.contrastMeetsAa());
        Assert.assertFalse(clean.focusOccluded());
        Assert.assertTrue(clean.rtlValid());
        Assert.assertTrue(clean.rtlLogicalOrderValid());

        AccessibilityPersonaPack.OracleReport failing = AccessibilityPersonaPack.evaluateOracles(
                0xAAAAAA, 0xFFFFFF, false,
                new FocusOcclusionOracle.Box(10, 10, 100, 40),
                new FocusOcclusionOracle.Box(0, 0, 1200, 64),
                "ar-EG", "ltr", false, 100, 900);
        Assert.assertFalse(failing.passed());
        Assert.assertTrue(failing.violations().contains("WCAG_2_2_AA_CONTRAST_FAIL"));
        Assert.assertTrue(failing.violations().contains("STICKY_HEADER_FOCUS_OCCLUSION"));
        Assert.assertTrue(failing.violations().contains("RTL_BIDI_LAYOUT_FAIL"));
        Assert.assertTrue(failing.violations().contains("RTL_LOGICAL_ORDER_FAIL"));

        AccessibilityPersonaPack.Persona normalizedPersona = new AccessibilityPersonaPack.Persona(null, null, null, null);
        Assert.assertEquals(normalizedPersona.locale(), "en-US");
        Assert.assertTrue(normalizedPersona.focusChecks().isEmpty());
        AccessibilityPersonaPack.DriftTask normalizedDrift = new AccessibilityPersonaPack.DriftTask(null, null, false);
        Assert.assertEquals(normalizedDrift.id(), "");
        AccessibilityPersonaPack.OracleReport normalizedReport = new AccessibilityPersonaPack.OracleReport(
                5.0, true, false, true, true, null);
        Assert.assertTrue(normalizedReport.passed());
    }
}
