package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.ArticulatoryCoarticulationAndFormantOracle.AuditReport;
import com.shaft.mcp.governance.ArticulatoryCoarticulationAndFormantOracle.GateMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** JUnit 6 tests for {@link ArticulatoryCoarticulationAndFormantOracle}. */
class ArticulatoryCoarticulationAndFormantOracleTest {

    private static String legacyBlue() {
        return "#" + String.format(Locale.ROOT, "%02x%02x%02x", 0x00, 0x55, 0x96);
    }

    @Test
    void passesAllSixteenGatesWithCleanPaletteAndMatchedRates() {
        GateMetrics good = new GateMetrics(
                12, 80.0, 5.2, 1.1, 1.5, 0.22, 48000, 48000, "#0F172A,#3C8527,#4ADE32,#C4162A");
        AuditReport report = ArticulatoryCoarticulationAndFormantOracle.evaluate(good);
        assertTrue(report.allPassed());
        assertEquals(16, report.passedCount());
        assertEquals(List.of(), report.failures());
    }

    @Test
    void acceptsExactBoundaryValuesAndNullPalette() {
        GateMetrics lowEdge = new GateMetrics(12, 40.0, 4.0, 0.0, 0.8, 0.0, 1, 1, null);
        AuditReport rLow = ArticulatoryCoarticulationAndFormantOracle.evaluate(lowEdge);
        assertTrue(rLow.allPassed());
        assertEquals(16, rLow.passedCount());

        GateMetrics highEdge = new GateMetrics(12, 120.0, 4.0, 1.4, 2.2, 0.35, 96000, 96000, "");
        AuditReport rHigh = ArticulatoryCoarticulationAndFormantOracle.evaluate(highEdge);
        assertTrue(rHigh.allPassed());
        assertEquals(16, rHigh.passedCount());
    }

    @Test
    void reportsAllFailureCodesAndClampsBaselineCount() {
        GateMetrics bad = new GateMetrics(
                11, 20.0, 2.0, 2.5, 0.2, 0.60, 48000, 192000, legacyBlue().toUpperCase(Locale.ROOT));
        AuditReport report = ArticulatoryCoarticulationAndFormantOracle.evaluate(bad);
        assertFalse(report.allPassed());
        assertEquals(11, report.passedCount());
        assertEquals(List.of(
                "v50_baseline_gates_incomplete:11/12",
                "pre_phonation_bilabial_lead_out_of_range",
                "emphatic_width_separation_too_small",
                "shadda_hold_gap_exceeded",
                "clause_breath_parting_out_of_range",
                "jnd_formant_cost_exceeded",
                "audioworklet_sample_rate_mismatch",
                "legacy_sapphire_blue_forbidden"), report.failures());

        GateMetrics negativeAndZeroRate = new GateMetrics(
                -5, 121.0, 3.9, -0.1, 2.3, -0.01, 0, 0, "#FFFFFF");
        AuditReport rNeg = ArticulatoryCoarticulationAndFormantOracle.evaluate(negativeAndZeroRate);
        assertFalse(rNeg.allPassed());
        assertEquals(0, rNeg.passedCount());
        assertTrue(rNeg.failures().contains("v50_baseline_gates_incomplete:0/12"));
        assertTrue(rNeg.failures().contains("audioworklet_sample_rate_mismatch"));

        GateMetrics clampedHigh = new GateMetrics(
                99, 80.0, 5.0, 0.5, 1.5, 0.1, 48000, 48000, null);
        AuditReport rClamp = ArticulatoryCoarticulationAndFormantOracle.evaluate(clampedHigh);
        assertTrue(rClamp.allPassed());
        assertEquals(16, rClamp.passedCount());
    }

    @Test
    void failsClosedOnNanAndInfiniteMetrics() {
        GateMetrics nanMetrics = new GateMetrics(
                12, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                Double.NaN, Double.NaN, 48000, 48000, null);
        AuditReport report = ArticulatoryCoarticulationAndFormantOracle.evaluate(nanMetrics);
        assertFalse(report.allPassed());
        assertEquals(12, report.passedCount());
        assertEquals(List.of(
                "pre_phonation_bilabial_lead_out_of_range",
                "emphatic_width_separation_too_small",
                "shadda_hold_gap_exceeded",
                "clause_breath_parting_out_of_range",
                "jnd_formant_cost_exceeded"), report.failures());

        GateMetrics negInfSep = new GateMetrics(
                12, 80.0, Double.NEGATIVE_INFINITY, 0.5, 1.5, 0.1, 48000, 48000, null);
        AuditReport rSep = ArticulatoryCoarticulationAndFormantOracle.evaluate(negInfSep);
        assertFalse(rSep.allPassed());
        assertEquals(List.of("emphatic_width_separation_too_small"), rSep.failures());
    }

    @Test
    @SuppressWarnings("NullAway")
    void enforcesNullChecksAndImmutableFailureList() {
        assertThrows(NullPointerException.class, () -> ArticulatoryCoarticulationAndFormantOracle.evaluate(null));
        assertThrows(NullPointerException.class, () -> new AuditReport(true, 16, null));

        List<String> mutable = new ArrayList<>(List.of("jnd_formant_cost_exceeded"));
        AuditReport report = new AuditReport(false, 16, mutable);
        mutable.clear();
        assertEquals(List.of("jnd_formant_cost_exceeded"), report.failures());
        assertThrows(UnsupportedOperationException.class, () -> report.failures().add("x"));
    }
}
