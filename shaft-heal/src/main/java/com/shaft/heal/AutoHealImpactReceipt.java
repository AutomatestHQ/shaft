package com.shaft.heal;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Opt-in AG-UI blast-radius receipt fields. Locators stay hashed by the engine sanitizer.
 */
public final class AutoHealImpactReceipt {
    private AutoHealImpactReceipt() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * @param impact blast-radius impact
     * @return payload fragment with no source locations or DOM
     */
    public static Map<String, Object> payload(BlastRadiusScorer.Impact impact) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("impactedTestCount", impact.impactedTestCount());
        value.put("directCallersCount", impact.directCallersCount());
        value.put("blastRadiusDepth", impact.blastRadiusDepth());
        value.put("graphProvenance", impact.graphProvenance());
        return value;
    }
}
