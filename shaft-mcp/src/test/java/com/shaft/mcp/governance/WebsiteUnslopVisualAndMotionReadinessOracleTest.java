package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.WebsiteUnslopVisualAndMotionReadinessOracle.Telemetry;
import com.shaft.mcp.governance.WebsiteUnslopVisualAndMotionReadinessOracle.Verdict;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit tests for {@link WebsiteUnslopVisualAndMotionReadinessOracle}. */
class WebsiteUnslopVisualAndMotionReadinessOracleTest {

    @Test
    void passesCleanTelemetry() {
        Telemetry good = new Telemetry(
                2,
                false,
                2.5,
                7.2,
                -78.0,
                0.88,
                0.035,
                true,
                0.0,
                280.0,
                100.0,
                false,
                WebsiteUnslopVisualAndMotionReadinessOracle.MONOTONIC_PASS_DAG);
        Verdict verdict = WebsiteUnslopVisualAndMotionReadinessOracle.evaluate(good);
        assertTrue(verdict.ready());
        assertEquals(List.of(), verdict.violations());
    }

    @Test
    void detectsAllLayoutColorMotionAndDagViolations() {
        Telemetry bad = new Telemetry(
                3,
                true,
                1.5,
                3.2,
                42.0,
                0.50,
                0.08,
                false,
                0.12,
                450.0,
                250.0,
                true,
                List.of("P3_TYPE_SCALE", "P0_SUBTRACT", "P0_SUBTRACT"));
        Verdict verdict = WebsiteUnslopVisualAndMotionReadinessOracle.evaluate(bad);
        assertFalse(verdict.ready());
        assertEquals(List.of(
                "US02:max_card_nesting_depth_gt_2",
                "US03:emoji_eyebrow_badge_present",
                "US04:cta_weight_ratio_lt_2.2",
                "US06:worst_stop_wcag_lt_4.5",
                "US06:worst_stop_apca_lt_60.0",
                "US06:mid_gradient_chroma_ratio_lt_0.72",
                "US07:grain_opacity_out_of_bounds",
                "US08:missing_tabular_nums",
                "US10:cls_score_nonzero",
                "US09:stagger_total_ms_gt_320",
                "US09:reduced_motion_ms_gt_120",
                "US09:reduced_motion_has_translate",
                "DAG:non_monotonic_pass:P0_SUBTRACT",
                "DAG:non_monotonic_pass:P0_SUBTRACT"), verdict.violations());
    }

    @Test
    void failsClosedOnNanAndNonFiniteAndOutOfRangeValues() {
        Telemetry nan = new Telemetry(
                0,
                false,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NaN,
                Double.NEGATIVE_INFINITY,
                -0.01,
                true,
                Double.NaN,
                -1.0,
                Double.NaN,
                false,
                Arrays.asList("P0_SUBTRACT", "UNKNOWN_PASS", null, "P2_SILHOUETTE_LAYOUT"));
        Verdict verdict = WebsiteUnslopVisualAndMotionReadinessOracle.evaluate(nan);
        assertFalse(verdict.ready());
        assertEquals(List.of(
                "US04:cta_weight_ratio_lt_2.2",
                "US06:worst_stop_wcag_lt_4.5",
                "US06:worst_stop_apca_lt_60.0",
                "US06:mid_gradient_chroma_ratio_lt_0.72",
                "US07:grain_opacity_out_of_bounds",
                "US10:cls_score_nonzero",
                "US09:stagger_total_ms_gt_320",
                "US09:reduced_motion_ms_gt_120",
                "DAG:unknown_pass:UNKNOWN_PASS",
                "DAG:unknown_pass:null"), verdict.violations());
    }

    @Test
    @SuppressWarnings("NullAway")
    void handlesNullAndEmptyExecutedPassesAndDefensiveVerdictCopy() {
        Telemetry nullPasses = new Telemetry(
                2, false, 2.2, 4.5, 60.0, 0.72, 0.0, true, 0.0, 0.0, 0.0, false, null);
        assertEquals(List.of("DAG:empty_executed_passes"),
                WebsiteUnslopVisualAndMotionReadinessOracle.evaluate(nullPasses).violations());

        Telemetry emptyPasses = new Telemetry(
                2, false, 2.2, 4.5, 60.0, 0.72, 0.045, true, 0.0, 320.0, 120.0, false, List.of());
        assertEquals(List.of("DAG:empty_executed_passes"),
                WebsiteUnslopVisualAndMotionReadinessOracle.evaluate(emptyPasses).violations());

        List<String> mutablePasses = new ArrayList<>(Arrays.asList("P0_SUBTRACT", null));
        Telemetry defensiveTelemetry = new Telemetry(
                2, false, 2.2, 4.5, 60.0, 0.72, 0.045, true, 0.0, 320.0, 120.0, false, mutablePasses);
        mutablePasses.clear();
        assertEquals(Arrays.asList("P0_SUBTRACT", null), defensiveTelemetry.executedPasses());

        List<String> mutable = new ArrayList<>(List.of("US02:max_card_nesting_depth_gt_2"));
        Verdict verdict = new Verdict(false, mutable);
        mutable.clear();
        assertEquals(List.of("US02:max_card_nesting_depth_gt_2"), verdict.violations());
        assertThrows(UnsupportedOperationException.class, () -> verdict.violations().add("x"));
        assertThrows(NullPointerException.class, () -> new Verdict(true, null));
        assertThrows(NullPointerException.class, () -> WebsiteUnslopVisualAndMotionReadinessOracle.evaluate(null));
    }
}
