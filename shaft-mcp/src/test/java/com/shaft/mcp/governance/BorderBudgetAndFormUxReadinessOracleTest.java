package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.BorderBudgetAndFormUxReadinessOracle.AuditVerdict;
import com.shaft.mcp.governance.BorderBudgetAndFormUxReadinessOracle.InputProbe;
import com.shaft.mcp.governance.BorderBudgetAndFormUxReadinessOracle.PanelSnapshot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit tests for {@link BorderBudgetAndFormUxReadinessOracle}. */
class BorderBudgetAndFormUxReadinessOracleTest {

    @Test
    void cleanPanelPassesAllSevenPlusOneAndFormBenchmarks() {
        InputProbe email = new InputProbe("email", "email", "email", "email", 3.45, 3.20, true);
        PanelSnapshot snap = new PanelSnapshot(
                12.0, 40.0, 1, 0.042, true, 1, 0.075, 0.065, 2,
                44.0, 44.0, false, 0, 5, 0,
                true, 0, 48, 0.0, List.of(email));
        AuditVerdict res = BorderBudgetAndFormUxReadinessOracle.evaluate(snap);
        assertTrue(res.ready());
        assertEquals(3.333, res.proximityRatio(), 1e-6);
        assertEquals(List.of(), res.findings());
    }

    @Test
    void clutteredAndWipedFormSurfacesAllFifteenFindingCodes() {
        InputProbe brokenEmail = new InputProbe("user_email", "email", "text", "off", 1.85, 2.10, false);
        PanelSnapshot snap = new PanelSnapshot(
                16.0, 20.0, 3, 0.0, false, 3, 0.25, 0.20, 4,
                40.0, 0.0, true, 5, 10, 4,
                false, 120, 32, 15.0, List.of(brokenEmail));
        AuditVerdict res = BorderBudgetAndFormUxReadinessOracle.evaluate(snap);
        assertFalse(res.ready());
        assertEquals(List.of(
                "UXE_R1_PROXIMITY_RATIO_BELOW_2_5X",
                "UXE_R2_NESTED_CARD_IN_CARD_BORDERS",
                "UXE_R2_INSUFFICIENT_SURFACE_LUMINANCE_STEP",
                "UXE_R2_FORCED_COLORS_OUTLINE_MISSING",
                "UXE_R3_MULTIPLE_DIVIDERS_PER_LEVEL",
                "UXE_R4_DIVIDER_ALPHA_OUTSIDE_6_TO_8_PCT",
                "UXE_R5_DIVIDER_NOT_LOGICAL_TEXT_INSET",
                "UXE_R6_TABLE_VERTICAL_LINES_OR_COLUMN_OVERLOAD",
                "UXE_R7_NON_STATE_DECORATIVE_BORDERS",
                "UXE_EMPTY_STATE_CLEAR_FILTER_CTA_MISSING",
                "UXE_MOBILE_640_OVERFLOW_OR_TOUCH_TARGET_BELOW_44PX",
                "UXE_MODAL_SCROLLBAR_GUTTER_JUMP_DETECTED",
                "UXE_R8_INPUT_BOUNDARY_CONTRAST_BELOW_3_TO_1:user_email",
                "UXE_FORM_WIPED_ON_NETWORK_FAILURE:user_email",
                "UXE_INPUT_SEMANTIC_TYPE_OR_AUTOCOMPLETE_MISMATCH:user_email"), res.findings());
    }

    @Test
    void handlesNullInputsNoDividersAndSecondaryBranches() {
        PanelSnapshot nullInputs = new PanelSnapshot(
                10.0, 30.0, 0, 0.012, true, 1, 0.0, 0.0, 0,
                0.0, 0.0, false, 0, 7, 0,
                true, 0, 44, 1.0, null);
        AuditVerdict ok = BorderBudgetAndFormUxReadinessOracle.evaluate(nullInputs);
        assertTrue(ok.ready());
        assertEquals(3.0, ok.proximityRatio(), 1e-6);

        PanelSnapshot altTriggers = new PanelSnapshot(
                10.0, 30.0, 1, 0.02, true, 1, 0.07, 0.05, 1,
                20.0, 24.0, true, 0, 8, 0,
                true, 0, 44, 0.0, List.of());
        AuditVerdict alt = BorderBudgetAndFormUxReadinessOracle.evaluate(altTriggers);
        assertEquals(List.of(
                "UXE_R4_DIVIDER_ALPHA_OUTSIDE_6_TO_8_PCT",
                "UXE_R5_DIVIDER_NOT_LOGICAL_TEXT_INSET",
                "UXE_R6_TABLE_VERTICAL_LINES_OR_COLUMN_OVERLOAD"), alt.findings());

        PanelSnapshot mobileAndTable = new PanelSnapshot(
                10.0, 30.0, 1, 0.02, true, 1, 0.07, 0.07, 1,
                20.0, 24.0, false, 1, 3, 0,
                true, 1, 48, 0.0, List.of());
        AuditVerdict mt = BorderBudgetAndFormUxReadinessOracle.evaluate(mobileAndTable);
        assertEquals(List.of(
                "UXE_R6_TABLE_VERTICAL_LINES_OR_COLUMN_OVERLOAD",
                "UXE_MOBILE_640_OVERFLOW_OR_TOUCH_TARGET_BELOW_44PX"), mt.findings());
    }

    @Test
    @SuppressWarnings("NullAway")
    void failsClosedOnNanDoublesAndDefensiveVerdictCopy() {
        InputProbe nanInput = new InputProbe("nan", "email", "email", "email", Double.NaN, 4.0, true);
        PanelSnapshot nanSnap = new PanelSnapshot(
                Double.NaN, 40.0, 0, Double.NaN, true, 0, Double.NaN, 0.07, 1,
                Double.NaN, 0.0, false, 0, 2, 0,
                true, 0, 48, Double.NaN, List.of(nanInput));
        AuditVerdict res = BorderBudgetAndFormUxReadinessOracle.evaluate(nanSnap);
        assertFalse(res.ready());
        assertEquals(0.0, res.proximityRatio(), 1e-6);
        assertEquals(List.of(
                "UXE_R1_PROXIMITY_RATIO_BELOW_2_5X",
                "UXE_R2_INSUFFICIENT_SURFACE_LUMINANCE_STEP",
                "UXE_R4_DIVIDER_ALPHA_OUTSIDE_6_TO_8_PCT",
                "UXE_R5_DIVIDER_NOT_LOGICAL_TEXT_INSET",
                "UXE_MODAL_SCROLLBAR_GUTTER_JUMP_DETECTED",
                "UXE_R8_INPUT_BOUNDARY_CONTRAST_BELOW_3_TO_1:nan"), res.findings());

        List<String> mutable = new ArrayList<>(List.of("UXE_R1_PROXIMITY_RATIO_BELOW_2_5X"));
        AuditVerdict verdict = new AuditVerdict(false, 1.0, mutable);
        mutable.clear();
        assertEquals(List.of("UXE_R1_PROXIMITY_RATIO_BELOW_2_5X"), verdict.findings());
        assertThrows(UnsupportedOperationException.class, () -> verdict.findings().add("x"));
        assertThrows(NullPointerException.class, () -> new AuditVerdict(true, 3.0, null));
        assertThrows(NullPointerException.class, () -> BorderBudgetAndFormUxReadinessOracle.evaluate(null));

        InputProbe infContrast = new InputProbe("inf", "email", "email", "email", Double.POSITIVE_INFINITY, 3.5, true);
        List<InputProbe> mutableInputs = new ArrayList<>(List.of(infContrast));
        PanelSnapshot infSnap = new PanelSnapshot(
                Double.NEGATIVE_INFINITY, 40.0, 0, 0.04, true, 0, 0.07, 0.07, 0,
                0.0, 0.0, false, 0, 2, 0,
                true, 0, 48, 0.0, mutableInputs);
        mutableInputs.clear();
        AuditVerdict infRes = BorderBudgetAndFormUxReadinessOracle.evaluate(infSnap);
        assertFalse(infRes.ready());
        assertEquals(0.0, infRes.proximityRatio(), 1e-6);
        assertEquals(List.of(
                "UXE_R1_PROXIMITY_RATIO_BELOW_2_5X",
                "UXE_R8_INPUT_BOUNDARY_CONTRAST_BELOW_3_TO_1:inf"), infRes.findings());
    }

    @Test
    void checksAllFiveSwitchBranchesOfSemanticTypeAndAutocomplete() {
        assertTrue(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(" EMAIL ", "email", "email"));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete("email", "text", "email"));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete("email", "email", "off"));

        assertTrue(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                "current-password", "password", "current-password"));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                "current-password", "text", "current-password"));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                "current-password", "password", "new-password"));

        assertTrue(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                "new-password", "password", "new-password"));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                "new-password", "text", "new-password"));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                "new-password", "password", "current-password"));

        assertTrue(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete("tel", "tel", "tel"));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete("tel", "text", "tel"));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete("tel", "tel", "off"));

        assertTrue(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                "given-name", "text", "given-name"));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                null, null, null));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                "given-name", "text", ""));
        assertFalse(BorderBudgetAndFormUxReadinessOracle.hasMatchingTypeAndAutocomplete(
                "given-name", "text", "off"));
    }
}
