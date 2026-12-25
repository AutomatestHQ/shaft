package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolExecutionCostGateTest {

    @Test
    void enforcesSessionUnitBudgetAtomicallyAndFailsClosedOnOverflow() {
        ToolExecutionCostGate gate = new ToolExecutionCostGate(10L);
        assertEquals(10L, gate.maxSessionUnits());

        ToolExecutionCostGate.CostDecision first = gate.tryReserve(
                "browser_capture", 6L, Map.of("url", "https://docs.automatest.org"));
        assertTrue(first.allowed());
        assertEquals("OK", first.code());
        assertEquals(6L, first.totalConsumedUnits());
        assertEquals(4L, first.remainingUnits());

        ToolExecutionCostGate.CostDecision overflow = gate.tryReserve("browser_capture", 5L, Map.of());
        assertFalse(overflow.allowed());
        assertEquals(ToolExecutionCostGate.ERR_BUDGET_EXCEEDED, overflow.code());
        assertEquals(6L, gate.consumedUnits());

        // Long.MAX_VALUE must fail closed with ERR_BUDGET_EXCEEDED instead of ArithmeticException
        ToolExecutionCostGate.CostDecision longMax = gate.tryReserve("browser_capture", Long.MAX_VALUE, null);
        assertFalse(longMax.allowed());
        assertEquals(ToolExecutionCostGate.ERR_BUDGET_EXCEEDED, longMax.code());
        assertEquals(6L, gate.consumedUnits());
    }

    @Test
    @SuppressWarnings("NullAway")
    void rejectsInvalidConstructorBoundsNegativeCostAndBlankToolNames() {
        assertThrows(IllegalArgumentException.class, () -> new ToolExecutionCostGate(0L));
        assertThrows(IllegalArgumentException.class, () -> new ToolExecutionCostGate(-5L));

        ToolExecutionCostGate gate = new ToolExecutionCostGate(10L);
        assertThrows(NullPointerException.class, () -> gate.tryReserve(null, 1L, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> gate.tryReserve("   ", 1L, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> gate.tryReserve("tool", -1L, Map.of()));
    }

    @Test
    void rejectsRawApiSecretsInFlatNestedArrayCharArrayAndDeeplyNestedArguments() {
        ToolExecutionCostGate gate = new ToolExecutionCostGate(50L);
        String syntheticPat = "ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2";
        String syntheticSk = "sk-" + "Z9y8X7w6V5u4T3s2R1q0P9o8";

        ToolExecutionCostGate.CostDecision flat = gate.tryReserve(
                "api_request", 2L, Map.of("authorization", "Bearer " + syntheticPat));
        assertFalse(flat.allowed());
        assertEquals(ToolExecutionCostGate.ERR_RAW_SECRET_ECHO, flat.code());

        ToolExecutionCostGate.CostDecision nestedList = gate.tryReserve(
                "api_request", 2L, Map.of("headers", List.of(Map.of("x-api-key", syntheticSk))));
        assertFalse(nestedList.allowed());
        assertEquals(ToolExecutionCostGate.ERR_RAW_SECRET_ECHO, nestedList.code());

        ToolExecutionCostGate.CostDecision charArray = gate.tryReserve(
                "api_request", 2L, Map.of("secretChars", syntheticPat.toCharArray()));
        assertFalse(charArray.allowed());
        assertEquals(ToolExecutionCostGate.ERR_RAW_SECRET_ECHO, charArray.code());

        ToolExecutionCostGate.CostDecision objectArray = gate.tryReserve(
                "api_request", 2L, Map.of("items", new Object[] {"ok", syntheticPat}));
        assertFalse(objectArray.allowed());
        assertEquals(ToolExecutionCostGate.ERR_RAW_SECRET_ECHO, objectArray.code());

        // Cyclic map must not StackOverflow
        Map<String, Object> cyclic = new HashMap<>();
        cyclic.put("self", cyclic);
        cyclic.put("safe", "value");
        ToolExecutionCostGate.CostDecision cyclicAllowed = gate.tryReserve("safe_tool", 1L, cyclic);
        assertTrue(cyclicAllowed.allowed());

        // Nesting bomb (> 16 levels) fails closed
        Map<String, Object> deep = Map.of("leaf", "safe");
        for (int i = 0; i < 20; i++) {
            deep = Map.of("nested", deep);
        }
        ToolExecutionCostGate.CostDecision deepDenied = gate.tryReserve("deep_tool", 1L, deep);
        assertFalse(deepDenied.allowed());
        assertEquals(ToolExecutionCostGate.ERR_RAW_SECRET_ECHO, deepDenied.code());
        assertEquals(1L, gate.consumedUnits());
    }

    @Test
    void concurrentReservationsNeverExceedCeilingAndSessionsAreIsolated() throws Exception {
        ToolExecutionCostGate tenantA = new ToolExecutionCostGate(20L);
        ToolExecutionCostGate tenantB = new ToolExecutionCostGate(5L);

        int threads = 8;
        int attempts = 40;
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < attempts; i++) {
                tasks.add(() -> tenantA.tryReserve("capture", 1L, Map.of("n", 1)).allowed());
            }
            int granted = 0;
            for (Future<Boolean> future : pool.invokeAll(tasks)) {
                if (future.get()) {
                    granted++;
                }
            }
            assertEquals(20, granted);
            assertEquals(20L, tenantA.consumedUnits());
            assertEquals(0L, tenantB.consumedUnits());
        }
    }

    @Test
    void memoizesSharedDagContainersLinearlyAndFailsClosedOnNodeBudgetExhaustion() {
        ToolExecutionCostGate gate = new ToolExecutionCostGate(100L);
        // Depth 14, fanout 3 DAG => 3^14 = 4,782,969 paths, only 15 distinct nodes
        List<Object> current = List.of("safe-leaf");
        for (int level = 0; level < 14; level++) {
            current = List.of(current, current, current);
        }
        long startNanos = System.nanoTime();
        ToolExecutionCostGate.CostDecision dagDecision = gate.tryReserve("dag_tool", 1L, Map.of("dag", current));
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertTrue(dagDecision.allowed());
        assertTrue(elapsedMs < 100L, "DAG scan took too long: " + elapsedMs + " ms");

        // Distinct node flood (> 4,096 nodes) fails closed
        List<String> flood = new ArrayList<>(5_000);
        for (int i = 0; i < 5_000; i++) {
            flood.add("v" + i);
        }
        ToolExecutionCostGate.CostDecision floodDecision = gate.tryReserve("flood_tool", 1L, Map.of("items", flood));
        assertFalse(floodDecision.allowed());
        assertEquals(ToolExecutionCostGate.ERR_RAW_SECRET_ECHO, floodDecision.code());
        assertEquals(1L, gate.consumedUnits());
    }
}
