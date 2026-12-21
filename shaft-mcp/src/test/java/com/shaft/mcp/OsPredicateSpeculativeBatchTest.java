package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OsPredicateSpeculativeBatchTest {
    @Test
    void batchHaltsAtTheExactDivergedStep() {
        OsPredicateEvaluator.Snapshot start = new OsPredicateEvaluator.Snapshot("a", "d1", "r1", "g1");
        OsPredicateEvaluator.Snapshot focus = new OsPredicateEvaluator.Snapshot("b", "d1", "r1", "g1");
        OsPredicateEvaluator.Snapshot stale = new OsPredicateEvaluator.Snapshot("b", "d1", "r1", "g1");
        Map<String, Object> result = OsPredicateEvaluator.speculativeBatch(start, List.of(
                new OsPredicateEvaluator.Step("focus", OsPredicateEvaluator.Kind.FOCUS_CHANGED, focus),
                new OsPredicateEvaluator.Step("mutate", OsPredicateEvaluator.Kind.A11Y_SUBTREE_MUTATED, stale)));
        org.junit.jupiter.api.Assertions.assertTrue(OsPredicateEvaluator.holds(
                OsPredicateEvaluator.Kind.FOCUS_CHANGED, start, focus));
        assertEquals(1, result.get("completedSteps"));
        assertEquals("mutate", result.get("haltedAt"));
        assertEquals(stale, result.get("freshState"));

        Map<String, Object> mcp = new DesktopMcpService().speculativeBatch("""
                [{"name":"focus","kind":"FOCUS_CHANGED","after":{"focusOwner":"b","a11yDigest":"d1","roiHash":"r1","geometryDigest":"g1"}},
                 {"name":"mutate","kind":"A11Y_SUBTREE_MUTATED","after":{"focusOwner":"b","a11yDigest":"d1","roiHash":"r1","geometryDigest":"g1"}}]
                """);
        assertEquals(1, mcp.get("completedSteps"));
        assertEquals("mutate", mcp.get("haltedAt"));
    }
}
