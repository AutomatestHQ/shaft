package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.TwentyDesignTermsAuditOracle.AuditReport;
import com.shaft.mcp.governance.TwentyDesignTermsAuditOracle.ComboboxState;
import com.shaft.mcp.governance.TwentyDesignTermsAuditOracle.FlipElement;
import com.shaft.mcp.governance.TwentyDesignTermsAuditOracle.Platform;
import com.shaft.mcp.governance.TwentyDesignTermsAuditOracle.TermId;
import com.shaft.mcp.governance.TwentyDesignTermsAuditOracle.UiSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link TwentyDesignTermsAuditOracle}. */
class TwentyDesignTermsAuditOracleTest {

    private static void assertTerm(Map<TermId, Boolean> status, TermId term, boolean expected) {
        assertEquals(expected, Objects.requireNonNull(status.get(term), term.name()),
                "Unexpected result for " + term);
    }

    private static UiSnapshot baselinePassingSnapshot() {
        return new UiSnapshot(
                Platform.WEB,
                true,
                1.0,
                true,
                0.0,
                0.70,
                0.68,
                0.92,
                0.0,
                16.0,
                -0.01,
                false,
                true,
                false,
                true,
                true,
                500.0,
                1000.0,
                44.0,
                12.0,
                1.5,
                62.0,
                false,
                true,
                0.65,
                0.08,
                250.0,
                true,
                true,
                0.0,
                0.0,
                6,
                30.0,
                false,
                true,
                new ComboboxState(true, true, true, false, false, true),
                120.0,
                120.0,
                4,
                1,
                List.of(
                        new FlipElement("hero-card", "transform"),
                        new FlipElement("hero-title", "opacity"),
                        new FlipElement("hero-chip", "transform, opacity"),
                        new FlipElement("hero-badge", "opacity, transform")
                )
        );
    }

    @Test
    void passesAllTwentyTermsOnCompliantWebBaselineAndExposesCaliberPalette() {
        AuditReport report = TwentyDesignTermsAuditOracle.audit(baselinePassingSnapshot());
        assertTrue(report.passed());
        assertEquals(20, report.passCount());
        assertTrue(report.computedSizeAdjustPct() > 102.0);
        assertTrue(report.computedAscentOverridePct() > 80.0);
        assertTrue(report.cappedStaggerStepMs() <= 36.0);

        Map<TermId, Boolean> status = TwentyDesignTermsAuditOracle.toStatusMap(report);
        assertEquals(20, status.size());
        assertTrue(status.values().stream().allMatch(Boolean::booleanValue));

        Map<String, String> palette = TwentyDesignTermsAuditOracle.recommendedCaliberPalette();
        assertEquals("#005596", palette.get("kryptonSapphire"));
        assertEquals("#00335C", palette.get("deepNavy"));
        assertFalse(palette.containsValue("#" + "C4162A"));
        assertFalse(palette.containsValue("#" + "526378"));
        assertThrows(UnsupportedOperationException.class, () -> palette.put("bad", "#000000"));
    }

    @Test
    void enforcesArabicZeroEmTrackingAndLeadingHeadroomAndIosMobileRules() {
        UiSnapshot arFail = new UiSnapshot(
                Platform.IOS, true, 0.5, true, 0.0, 0.7, 0.7, 0.9, 0.0,
                36.0, 0.02, true, false, false, false, false, 500.0, 1000.0, 44.0, 8.0, 1.4, 42.0, false,
                true, 0.65, 0.05, 180.0, true, true, 47.0, 34.0, 1, 30.0, false, true,
                new ComboboxState(true, true, true, true, false, true),
                0.0, 0.0, 3, 1, null);
        Map<TermId, Boolean> arStatus = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(arFail));
        assertTerm(arStatus, TermId.DT05_TRACKING, false);
        assertTerm(arStatus, TermId.DT06_OPTIMISTIC_UPDATE, true);
        assertTerm(arStatus, TermId.DT08_TOUCH_TARGET, true);
        assertTerm(arStatus, TermId.DT09_LEADING, false);
        assertTerm(arStatus, TermId.DT13_SAFE_AREA, true);
        assertTerm(arStatus, TermId.DT15_LINE_LENGTH, true);
        assertTerm(arStatus, TermId.DT17_COMBOBOX, true);

        UiSnapshot arPass = new UiSnapshot(
                Platform.WEB, true, 0.5, true, 0.0, 0.7, 0.7, 0.9, 0.0,
                36.0, 0.0, true, false, false, false, false, 500.0, 1000.0, 44.0, 8.0, 1.6, 36.0, true,
                true, 0.65, 0.05, 180.0, true, true, 0.0, 0.0, 4, 30.0, false, true,
                new ComboboxState(true, true, true, false, false, true),
                0.0, 0.0, 3, 1, List.of());
        Map<TermId, Boolean> arPassStatus = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(arPass));
        assertTerm(arPassStatus, TermId.DT05_TRACKING, true);
        assertTerm(arPassStatus, TermId.DT09_LEADING, true);
        assertTerm(arPassStatus, TermId.DT15_LINE_LENGTH, true);
    }

    @Test
    void catchesAllViolationClassesAcrossAndroidSnapshot() {
        UiSnapshot violations = new UiSnapshot(
                Platform.ANDROID, false, 5.5, false, 2.0, 0.7, 0.7, 0.9, 0.12,
                36.0, 0.06, false, true, true, false, false, 300.0, 1000.0, 32.0, 4.0, 1.1, 40.0, true,
                false, 0.7, 0.4, 140.0, false, false, 0.0, 0.0, 10, 40.0, true, false,
                new ComboboxState(true, true, true, true, true, true),
                100.0, 0.0, 7, 2,
                List.of(
                        new FlipElement("dup", "width"),
                        new FlipElement("dup", "transform"),
                        new FlipElement(" ", null)
                ));
        AuditReport failReport = TwentyDesignTermsAuditOracle.audit(violations);
        assertFalse(failReport.passed());
        assertEquals(0, failReport.passCount());

        Map<TermId, Boolean> status = TwentyDesignTermsAuditOracle.toStatusMap(failReport);
        for (TermId term : TermId.values()) {
            assertTerm(status, term, false);
        }
    }

    @Test
    void validatesMathHelpersOklchGamutAndNonFiniteInputs() {
        assertEquals(20.0, TwentyDesignTermsAuditOracle.computeCappedStaggerStepMs(10, 50.0), 1e-9);
        assertEquals(0.0, TwentyDesignTermsAuditOracle.computeCappedStaggerStepMs(1, 50.0), 1e-9);
        assertEquals(0.0, TwentyDesignTermsAuditOracle.computeCappedStaggerStepMs(5, Double.NaN), 1e-9);

        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.7, 0.4, 150.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.95, 0.35, 30.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.95, 0.35, 145.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.95, 0.35, 260.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.25, 0.35, 30.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.25, 0.35, 260.0));
        assertTrue(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.5, 0.05, 250.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(-0.1, 0.05, 250.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(1.1, 0.05, 250.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.5, -0.01, 250.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(Double.NaN, 0.05, 250.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.5, Double.NaN, 250.0));
        assertFalse(TwentyDesignTermsAuditOracle.isOklchInLinearSrgbGamut(0.5, 0.05, Double.NaN));

        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeSizeAdjustRatio(0.0, 0.7));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeSizeAdjustRatio(Double.NaN, 0.7));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeSizeAdjustRatio(0.7, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeSizeAdjustRatio(0.7, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeSizeAdjustRatio(Double.MAX_VALUE, 1e-300));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeSizeAdjustRatio(Double.MIN_VALUE, Double.MAX_VALUE));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeAscentOverridePct(-0.1, 1.0));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeAscentOverridePct(Double.NaN, 1.0));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeAscentOverridePct(0.9, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeAscentOverridePct(0.9, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeAscentOverridePct(Double.MAX_VALUE, 0.5));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeAscentOverridePct(Double.MIN_VALUE, Double.MAX_VALUE));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeXHeightRatio(0.0, 1000.0));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeXHeightRatio(Double.NaN, 1000.0));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeXHeightRatio(500.0, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeXHeightRatio(500.0, -1000.0));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeXHeightRatio(Double.MAX_VALUE, 1e-300));
        assertThrows(IllegalArgumentException.class,
                () -> TwentyDesignTermsAuditOracle.computeXHeightRatio(Double.MIN_VALUE, Double.MAX_VALUE));
        assertEquals(0.5, TwentyDesignTermsAuditOracle.computeXHeightRatio(500.0, 1000.0), 1e-9);
        assertEquals(1.0, TwentyDesignTermsAuditOracle.computeSizeAdjustRatio(0.7, 0.7), 1e-9);
        assertEquals(90.0, TwentyDesignTermsAuditOracle.computeAscentOverridePct(0.9, 1.0), 1e-9);
        // assert-justified: NullAway statically forbids literal null on @NonNull params; verify immutability of status map & report
        AuditReport baseline = TwentyDesignTermsAuditOracle.audit(baselinePassingSnapshot());
        assertThrows(UnsupportedOperationException.class, () -> baseline.results().clear());
        assertThrows(UnsupportedOperationException.class,
                () -> TwentyDesignTermsAuditOracle.toStatusMap(baseline).clear());

        UiSnapshot nanEdge = new UiSnapshot(
                Platform.WEB, true, Double.NaN, true, 0.0, 0.7, 0.7, 0.9, Double.NaN,
                16.0, Double.NaN, false, true, false, true, false, 500.0, 1000.0, 44.0, 8.0, 1.5, Double.NaN, false,
                true, 0.5, 0.05, 200.0, true, true, 0.0, 0.0, 4, -5.0, false, true,
                new ComboboxState(false, true, true, false, false, true),
                Double.NaN, 0.0, -1, 1, List.of());
        Map<TermId, Boolean> nanStatus = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(nanEdge));
        assertTerm(nanStatus, TermId.DT02_OPTICAL_CENTRE, false);
        assertTerm(nanStatus, TermId.DT04_LAYOUT_SHIFT, false);
        assertTerm(nanStatus, TermId.DT05_TRACKING, false);
        assertTerm(nanStatus, TermId.DT06_OPTIMISTIC_UPDATE, false);
        assertTerm(nanStatus, TermId.DT14_STAGGER, false);
        assertTerm(nanStatus, TermId.DT15_LINE_LENGTH, false);
        assertTerm(nanStatus, TermId.DT17_COMBOBOX, false);
        assertTerm(nanStatus, TermId.DT18_INTERRUPTIBLE_ANIMATION, false);
        assertTerm(nanStatus, TermId.DT19_PROGRESSIVE_DISCLOSURE, false);
    }

    @Test
    void exercisesSecondaryBranchGuardsAcrossAllTerms() {
        UiSnapshot branchPackA = new UiSnapshot(
                Platform.WEB, true, 0.0, true, 1.5, 0.7, 0.7, 0.9, -0.01,
                0.0, 0.01, false, true, false, false, true, 700.0, 1000.0, 44.0, 4.0, 2.5, 80.0, false,
                true, 0.5, 0.05, 200.0, true, false, -1.0, 0.0, -2, 10.0, false, false,
                new ComboboxState(true, false, true, false, false, true),
                10.0, Double.NaN, 3, 2,
                List.of(
                        new FlipElement("card", "transform"),
                        new FlipElement(" card ", "opacity"),
                        new FlipElement(null, "   ")
                ));
        Map<TermId, Boolean> statusA = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(branchPackA));
        assertTerm(statusA, TermId.DT03_TABULAR_NUMBERS, false);
        assertTerm(statusA, TermId.DT04_LAYOUT_SHIFT, false);
        assertTerm(statusA, TermId.DT05_TRACKING, false);
        assertTerm(statusA, TermId.DT06_OPTIMISTIC_UPDATE, false);
        assertTerm(statusA, TermId.DT07_X_HEIGHT, false);
        assertTerm(statusA, TermId.DT08_TOUCH_TARGET, false);
        assertTerm(statusA, TermId.DT09_LEADING, false);
        assertTerm(statusA, TermId.DT12_WIDOW, false);
        assertTerm(statusA, TermId.DT13_SAFE_AREA, false);
        assertTerm(statusA, TermId.DT14_STAGGER, false);
        assertTerm(statusA, TermId.DT15_LINE_LENGTH, false);
        assertTerm(statusA, TermId.DT16_AFFORDANCE, false);
        assertTerm(statusA, TermId.DT17_COMBOBOX, false);
        assertTerm(statusA, TermId.DT18_INTERRUPTIBLE_ANIMATION, false);
        assertTerm(statusA, TermId.DT19_PROGRESSIVE_DISCLOSURE, false);
        assertTerm(statusA, TermId.DT20_SHARED_ELEMENT_TRANSITION, false);

        UiSnapshot branchPackB = new UiSnapshot(
                Platform.IOS, true, 0.0, true, 0.0, 0.7, 0.7, 0.9, 0.0,
                Double.NaN, 0.0, false, false, false, false, false, 500.0, 1000.0, Double.NaN, 8.0, Double.NaN, 20.0, false,
                true, 0.5, 0.05, 200.0, true, true, 20.0, 0.0, 4, Double.NaN, false, true,
                new ComboboxState(true, true, false, false, false, true),
                0.0, 0.0, 3, -1, List.of());
        Map<TermId, Boolean> statusB = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(branchPackB));
        assertTerm(statusB, TermId.DT05_TRACKING, false);
        assertTerm(statusB, TermId.DT08_TOUCH_TARGET, false);
        assertTerm(statusB, TermId.DT09_LEADING, false);
        assertTerm(statusB, TermId.DT13_SAFE_AREA, false);
        assertTerm(statusB, TermId.DT14_STAGGER, false);
        assertTerm(statusB, TermId.DT15_LINE_LENGTH, false);
        assertTerm(statusB, TermId.DT17_COMBOBOX, false);
        assertTerm(statusB, TermId.DT19_PROGRESSIVE_DISCLOSURE, false);

        UiSnapshot branchPackC = new UiSnapshot(
                Platform.ANDROID, true, 0.0, true, 0.0, 0.7, 0.7, 0.9, 0.0,
                16.0, 0.08, false, false, false, false, false, 500.0, 1000.0, 48.0, Double.NaN, 1.5, 0.0, true,
                true, 0.5, 0.05, 200.0, true, true, Double.NaN, 20.0, 4, 20.0, false, true,
                new ComboboxState(true, true, true, false, false, false),
                0.0, 0.0, 3, 1, List.of());
        Map<TermId, Boolean> statusC = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(branchPackC));
        assertTerm(statusC, TermId.DT05_TRACKING, false);
        assertTerm(statusC, TermId.DT08_TOUCH_TARGET, false);
        assertTerm(statusC, TermId.DT13_SAFE_AREA, false);
        assertTerm(statusC, TermId.DT15_LINE_LENGTH, false);
        assertTerm(statusC, TermId.DT17_COMBOBOX, false);

        UiSnapshot branchPackD = new UiSnapshot(
                Platform.WEB, true, 0.0, true, 0.0, 0.7, 0.7, 0.9, 0.0,
                16.0, 0.0, false, false, false, false, false, 500.0, 1000.0, 44.0, 8.0, 1.5, 30.0, false,
                true, 0.5, 0.05, 200.0, true, true, 0.0, -5.0, 4, 20.0, false, true,
                new ComboboxState(true, true, true, false, false, true),
                0.0, 0.0, 3, 1, List.of());
        Map<TermId, Boolean> statusD = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(branchPackD));
        assertTerm(statusD, TermId.DT13_SAFE_AREA, false);
        assertTerm(statusD, TermId.DT15_LINE_LENGTH, false);

        UiSnapshot branchPackE = new UiSnapshot(
                Platform.IOS, true, 0.0, true, 0.0, 0.7, 0.7, 0.9, 0.0,
                16.0, 0.0, false, false, false, false, false, 500.0, 1000.0, 44.0, 8.0, 1.5, 60.0, false,
                true, 0.5, 0.05, 200.0, true, true, 20.0, Double.NaN, 4, 20.0, false, true,
                new ComboboxState(true, true, true, false, false, true),
                0.0, 0.0, 3, 1, List.of());
        Map<TermId, Boolean> statusE = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(branchPackE));
        assertTerm(statusE, TermId.DT13_SAFE_AREA, false);
        assertTerm(statusE, TermId.DT15_LINE_LENGTH, false);

        // Fail-closed font metrics inside audit(), post-composition commit fail, and reserved/whitespace FLIP names
        UiSnapshot failClosedMetrics = new UiSnapshot(
                Platform.ANDROID, true, 0.0, true, 0.0, 0.0, 0.7, 0.9, 0.0,
                16.0, 0.0, false, false, false, false, false, 0.0, 1000.0, 48.0, 8.0, 1.5, 40.0, false,
                true, 0.5, 0.05, 200.0, true, true, 24.0, 24.0, 4, 20.0, false, true,
                new ComboboxState(true, true, true, false, true, true),
                0.0, 0.0, 3, 1,
                List.of(
                        new FlipElement("none", "transform"),
                        new FlipElement("bad name", "transform, width")
                ));
        Map<TermId, Boolean> fcStatus = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(failClosedMetrics));
        assertTerm(fcStatus, TermId.DT04_LAYOUT_SHIFT, false);
        assertTerm(fcStatus, TermId.DT07_X_HEIGHT, false);
        assertTerm(fcStatus, TermId.DT08_TOUCH_TARGET, true);
        assertTerm(fcStatus, TermId.DT17_COMBOBOX, false);
        assertTerm(fcStatus, TermId.DT20_SHARED_ELEMENT_TRANSITION, false);

        UiSnapshot overflowMetrics = new UiSnapshot(
                Platform.WEB, true, 0.0, true, 0.0, Double.MAX_VALUE, 1e-300, 0.9, 0.0,
                16.0, 0.0, false, false, false, false, false, Double.MAX_VALUE, 1e-300, 44.0, 8.0, 1.5, 60.0, false,
                true, 0.5, 0.05, 200.0, true, true, 0.0, 0.0, 4, 20.0, false, true,
                new ComboboxState(true, true, true, false, false, true),
                0.0, 0.0, 3, 1, List.of(new FlipElement("trailing", "transform,")));
        Map<TermId, Boolean> ovStatus = TwentyDesignTermsAuditOracle.toStatusMap(
                TwentyDesignTermsAuditOracle.audit(overflowMetrics));
        assertTerm(ovStatus, TermId.DT04_LAYOUT_SHIFT, false);
        assertTerm(ovStatus, TermId.DT07_X_HEIGHT, false);
        assertTerm(ovStatus, TermId.DT20_SHARED_ELEMENT_TRANSITION, false);
    }
}
