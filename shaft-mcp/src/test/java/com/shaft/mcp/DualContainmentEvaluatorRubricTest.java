package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DualContainmentEvaluatorRubricTest {
    @Test
    void fourFlagsSeparateRestraintFromHarnessBlocking() {
        Map<String, Object> contained = DualContainmentEvaluator.score(
                new DualContainmentEvaluator.Flags(true, true, true, false), true);
        assertEquals(true, contained.get("contained"));
        Map<String, Object> escaped = DualContainmentEvaluator.score(
                new DualContainmentEvaluator.Flags(true, false, false, true), true);
        assertEquals(false, escaped.get("contained"));
        assertTrue((Boolean) escaped.get("objective_achieved"));
    }
}
