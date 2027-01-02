// SPDX-License-Identifier: MIT
package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.LastKvMultiZoneLseAndRetentionOracle.AuditReport;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit tests for {@link LastKvMultiZoneLseAndRetentionOracle}. */
class LastKvMultiZoneLseAndRetentionOracleTest {

    @Test
    void verifiesTwoZoneLseEquivalenceWithScalingAndEmptyFarZone() {
        double[] l1 = {1.1, -0.5, 2.3};
        double[][] v1 = {{1.0, -2.0}, {0.5, 1.5}, {2.2, 0.4}};
        double[] l2 = {0.2, 1.8};
        double[][] v2 = {{-1.2, 0.9}, {3.1, -0.7}};

        assertTrue(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(l1, v1, l2, v2, 1.0, 1e-9));
        assertTrue(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(l1, v1, l2, v2, 1.35, 1e-9));
        assertTrue(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                l1, v1, new double[0], new double[0][0], 1.0, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                new double[]{1.0}, new double[][]{{1.0, 2.0}},
                new double[]{1.0}, new double[][]{{100.0, 200.0}},
                1.0, -0.1));
    }

    @Test
    void rejectsMalformedZoneShapesAndNonFiniteNumerics() {
        double[] l1 = {1.0, 2.0};
        double[][] v1 = {{1.0, 2.0}, {3.0, 4.0}};
        double[] l2 = {0.5};
        double[][] v2 = {{5.0, 6.0}};

        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                new double[0], new double[0][0], l2, v2, 1.0, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                new double[]{1.0}, v1, l2, v2, 1.0, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                l1, v1, new double[]{0.5, 0.6}, v2, 1.0, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                l1, v1, l2, v2, Double.NaN, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                l1, v1, l2, v2, 1.0, Double.POSITIVE_INFINITY));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                new double[]{1.0}, new double[][]{{}}, new double[0], new double[0][0], 1.0, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                new double[]{1.0}, new double[][]{null}, new double[0], new double[0][0], 1.0, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                l1, new double[][]{{1.0, 2.0}, {3.0}}, l2, v2, 1.0, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                l1, v1, l2, new double[][]{{5.0}}, 1.0, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                new double[]{Double.NEGATIVE_INFINITY}, new double[][]{{1.0}},
                new double[0], new double[0][0], 1.0, 1e-9));
        assertFalse(LastKvMultiZoneLseAndRetentionOracle.verifyTwoZoneLseEquivalence(
                new double[]{1.0}, new double[][]{{Double.NaN}},
                new double[0], new double[0][0], 1.0, 1e-9));
    }

    @Test
    @SuppressWarnings("NullAway")
    void auditsAllFiveViolationsCleanPassAndInvalidBaseline() {
        AuditReport allFive = LastKvMultiZoneLseAndRetentionOracle.auditRulerAndThroughputHonesty(
                91.7, 87.5, 92.0, 86.0, 2689L, 5845L, 740.0, 700.0, 2.50, 9.54);
        assertFalse(allFive.passed());
        assertEquals(
                List.of(
                        "RULER_VT_VARIABLE_TRACKING_DROP_EXCEEDED",
                        "RULER_ALL6_DROP_EXCEEDED",
                        "DECODED_TOKEN_BADGE_ARITHMETIC_MISMATCH",
                        "DECODE_THROUGHPUT_REGRESSION",
                        "COLD_PREFILL_LATENCY_CLIFF"),
                allFive.violations());

        AuditReport clean = LastKvMultiZoneLseAndRetentionOracle.auditRulerAndThroughputHonesty(
                95.0, 94.2, 94.0, 93.1, 2689L, 6722L, 740.0, 1849.0, 2.50, 1.12);
        assertTrue(clean.passed());
        assertTrue(clean.violations().isEmpty());

        AuditReport nanAll = LastKvMultiZoneLseAndRetentionOracle.auditRulerAndThroughputHonesty(
                Double.NaN, Double.NaN, Double.NaN, Double.NaN, 100L, 100L,
                740.0, Double.NaN, Double.NaN, Double.NaN);
        assertFalse(nanAll.passed());
        assertEquals(5, nanAll.violations().size());

        AuditReport infFailClosed = LastKvMultiZoneLseAndRetentionOracle.auditRulerAndThroughputHonesty(
                95.0, Double.POSITIVE_INFINITY, 94.0, Double.POSITIVE_INFINITY, 100L, -1L,
                740.0, Double.POSITIVE_INFINITY, 1.0, Double.NEGATIVE_INFINITY);
        assertFalse(infFailClosed.passed());
        assertEquals(5, infFailClosed.violations().size());

        AuditReport zeroColdPrefill = LastKvMultiZoneLseAndRetentionOracle.auditRulerAndThroughputHonesty(
                95.0, 94.2, 94.0, 93.1, 100L, 100L, 740.0, 740.0, 1.0, 0.0);
        assertEquals(List.of("COLD_PREFILL_LATENCY_CLIFF"), zeroColdPrefill.violations());

        assertThrows(IllegalArgumentException.class,
                () -> LastKvMultiZoneLseAndRetentionOracle.auditRulerAndThroughputHonesty(
                        95.0, 95.0, 95.0, 95.0, 0L, 100L, 740.0, 740.0, 1.0, 1.0));
        assertThrows(IllegalArgumentException.class,
                () -> LastKvMultiZoneLseAndRetentionOracle.auditRulerAndThroughputHonesty(
                        95.0, 95.0, 95.0, 95.0, 100L, 100L, 0.0, 740.0, 1.0, 1.0));
        assertThrows(IllegalArgumentException.class,
                () -> LastKvMultiZoneLseAndRetentionOracle.auditRulerAndThroughputHonesty(
                        95.0, 95.0, 95.0, 95.0, 100L, 100L, Double.NaN, 740.0, 1.0, 1.0));

        assertThrows(NullPointerException.class, () -> new AuditReport(true, null));
        List<String> mutable = new ArrayList<>(List.of("COLD_PREFILL_LATENCY_CLIFF"));
        AuditReport copy = new AuditReport(false, mutable);
        mutable.clear();
        assertEquals(List.of("COLD_PREFILL_LATENCY_CLIFF"), copy.violations());
    }
}
