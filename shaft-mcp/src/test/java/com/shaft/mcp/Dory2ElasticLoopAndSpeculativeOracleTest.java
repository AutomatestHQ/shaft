// SPDX-License-Identifier: MIT
package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JUnit tests for {@link Dory2ElasticLoopAndSpeculativeOracle}. */
class Dory2ElasticLoopAndSpeculativeOracleTest {

    private static final String SAMPLE_SHA = "ce8aed8438f7c3a6987c39e6fe1f75744dbc2d36";

    @Test
    @SuppressWarnings("NullAway")
    void checksLastLoopKvInvarianceAndGuardsInvalidEntries() {
        Map<Integer, Double> lastLoopKv = Map.of(1, 426.3, 2, 426.3, 3, 426.3, 4, 426.3);
        assertTrue(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(lastLoopKv, 0.05));

        Map<Integer, Double> perLoopKv = Map.of(1, 426.3, 2, 639.1, 3, 851.9, 4, 1064.6);
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(perLoopKv, 0.05));

        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(Map.of(1, 426.3), 0.05));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(lastLoopKv, -0.01));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(lastLoopKv, Double.NaN));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(lastLoopKv, Double.POSITIVE_INFINITY));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(Map.of(2, 426.3, 3, 426.3), 0.05));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(Map.of(1, 0.0, 2, 0.0), 0.05));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(Map.of(1, Double.NaN, 2, 426.3), 0.05));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(Map.of(0, 426.3, 1, 426.3), 0.05));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(Map.of(1, 426.3, 5, 426.3), 0.05));

        Map<Integer, Double> nullKeyMap = new HashMap<>();
        nullKeyMap.put(1, 426.3);
        nullKeyMap.put(null, 426.3);
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(nullKeyMap, 0.05));

        Map<Integer, Double> nullValMap = new HashMap<>();
        nullValMap.put(1, 426.3);
        nullValMap.put(2, null);
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(nullValMap, 0.05));

        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(
                Map.of(1, 426.3, 2, Double.POSITIVE_INFINITY), 0.05));
        assertThrows(NullPointerException.class,
                () -> Dory2ElasticLoopAndSpeculativeOracle.isLastLoopKvInvariant(null, 0.05));
    }

    @Test
    void validatesLoopDraftProfitabilityAndNonFiniteInputs() {
        assertTrue(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 4, 4, 0.77, 1.78));
        assertTrue(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 2, 4, 0.65, 1.06));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(0, 4, 4, 0.77, 1.78));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(2, 2, 4, 0.77, 1.78));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 5, 4, 0.77, 1.78));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 4, 2, 0.77, 1.78));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 4, 4, 0.64, 1.78));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 4, 4, 0.77, 1.05));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 4, 4, Double.NaN, 1.78));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 4, 4, Double.POSITIVE_INFINITY, 1.78));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 4, 4, 0.77, Double.NaN));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isLoopDraftProfitable(1, 4, 4, 0.77, Double.POSITIVE_INFINITY));
    }

    @Test
    void buildsIsolatedPrefixCacheKeysAndRejectsInvalidCoordinates() {
        String k2 = Dory2ElasticLoopAndSpeculativeOracle.buildPrefixCacheKey(
                " " + SAMPLE_SHA.toUpperCase(Locale.ROOT) + " ", 2, 4, " LAST_LOOP ");
        String k4 = Dory2ElasticLoopAndSpeculativeOracle.buildPrefixCacheKey(SAMPLE_SHA, 4, 4, "last_loop");
        assertEquals(SAMPLE_SHA + ":k=2:K=4:kv=last_loop", k2);
        assertNotEquals(k2, k4);
        assertEquals(6, Dory2ElasticLoopAndSpeculativeOracle.LAST_LOOP_FA_SLOTS);

        assertThrows(IllegalArgumentException.class,
                () -> Dory2ElasticLoopAndSpeculativeOracle.buildPrefixCacheKey("short", 2, 4, "last_loop"));
        assertThrows(IllegalArgumentException.class,
                () -> Dory2ElasticLoopAndSpeculativeOracle.buildPrefixCacheKey(SAMPLE_SHA, 0, 4, "last_loop"));
        assertThrows(IllegalArgumentException.class,
                () -> Dory2ElasticLoopAndSpeculativeOracle.buildPrefixCacheKey(SAMPLE_SHA, 5, 4, "last_loop"));
        assertThrows(IllegalArgumentException.class,
                () -> Dory2ElasticLoopAndSpeculativeOracle.buildPrefixCacheKey(SAMPLE_SHA, 2, 3, "last_loop"));
    }

    @Test
    @SuppressWarnings("NullAway")
    void rejectsPythonWireLiteralsNullTurnsEmptyListsAndLegacyBlue() {
        assertTrue(Dory2ElasticLoopAndSpeculativeOracle.isToolCallWireClean(
                List.of("<parameter=enabled>true</parameter><parameter=note>null</parameter>"), "#3C8527"));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isToolCallWireClean(
                List.of("<parameter=enabled>True</parameter>"), "#3C8527"));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isToolCallWireClean(
                List.of("<parameter=enabled>False</parameter>"), "#3C8527"));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isToolCallWireClean(
                List.of("<parameter=note>None</parameter>"), "#3C8527"));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isToolCallWireClean(
                Arrays.asList("<parameter=enabled>true</parameter>", null), "#3C8527"));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isToolCallWireClean(List.of(), "#3C8527"));
        assertFalse(Dory2ElasticLoopAndSpeculativeOracle.isToolCallWireClean(
                List.of("<parameter=enabled>true</parameter>"), "#" + "005" + "596"));
        assertThrows(NullPointerException.class,
                () -> Dory2ElasticLoopAndSpeculativeOracle.isToolCallWireClean(null, "#3C8527"));
    }
}
