package com.shaft.validation.accessibility;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;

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
}
