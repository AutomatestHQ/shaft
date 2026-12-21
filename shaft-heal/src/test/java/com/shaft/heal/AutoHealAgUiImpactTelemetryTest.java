package com.shaft.heal;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Map;

public class AutoHealAgUiImpactTelemetryTest {
    @Test
    public void impactReceiptContainsFanInWithoutSourceLocations() {
        Map<String, Object> payload = AutoHealImpactReceipt.payload(
                new BlastRadiusScorer.Impact(12, 3, 4, "asm"));
        Assert.assertEquals(payload.get("impactedTestCount"), 12);
        Assert.assertEquals(payload.get("directCallersCount"), 3);
        Assert.assertEquals(payload.get("blastRadiusDepth"), 4);
        Assert.assertEquals(payload.get("graphProvenance"), "asm");
        Assert.assertFalse(payload.toString().contains("LoginTest.java"));
        Assert.assertFalse(payload.toString().contains("<html"));
    }
}
