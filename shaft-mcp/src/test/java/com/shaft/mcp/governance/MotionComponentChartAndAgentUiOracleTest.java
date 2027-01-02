package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.MotionComponentChartAndAgentUiOracle.AuditInput;
import com.shaft.mcp.governance.MotionComponentChartAndAgentUiOracle.AuditVerdict;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit 6 tests for {@link MotionComponentChartAndAgentUiOracle}. */
class MotionComponentChartAndAgentUiOracleTest {

    private static AuditInput valid() {
        return new AuditInput(
                0.0,
                true,
                24.0,
                100.0,
                "مرحبا",
                "<span>مرحبا</span>",
                true,
                true,
                "A".repeat(64),
                List.of("react@19"),
                false);
    }

    @Test
    void compliantInputPassesAllPrimitives() {
        AuditVerdict verdict = MotionComponentChartAndAgentUiOracle.audit(valid());
        assertTrue(verdict.passed());
        assertEquals(List.of(), verdict.findings());
    }

    @Test
    void acceptsBoundaryValuesAndNullOptionalFields() {
        AuditInput edge = new AuditInput(
                0.0, true, 24.0, 120.0, null, null,
                true, true, " " + "f".repeat(64) + " ", null, false);
        AuditVerdict verdict = MotionComponentChartAndAgentUiOracle.audit(edge);
        assertTrue(verdict.passed());
        assertEquals(List.of(), edge.dependencies());

        AuditInput validNullDeps = new AuditInput(
                0.0, true, 24.0, 0.0, "ok", "<span>ok</span>",
                true, true, "0123456789abcdef".repeat(4), null, false);
        assertTrue(MotionComponentChartAndAgentUiOracle.audit(validNullDeps).passed());
    }

    @Test
    void rejectsClsTargetAndReducedMotionViolations() {
        AuditInput bad = new AuditInput(
                0.04, false, 16.0, 200.0, "ok", "<span>ok</span>",
                true, true, "a".repeat(64), List.of(), false);
        AuditVerdict verdict = MotionComponentChartAndAgentUiOracle.audit(bad);
        assertFalse(verdict.passed());
        assertEquals(List.of(
                "FB03_CLS_MUST_BE_ZERO",
                "FB02_SC257_KEYBOARD_FALLBACK_REQUIRED",
                "FB02_SC258_TARGET_BELOW_24PX",
                "FB03_REDUCED_MOTION_SETTLE_EXCEEDS_120MS"), verdict.findings());

        AuditInput negativeSettle = new AuditInput(
                0.0, true, 24.0, -1.0, "ok", "<span>ok</span>",
                true, true, "a".repeat(64), List.of(), false);
        AuditVerdict negVerdict = MotionComponentChartAndAgentUiOracle.audit(negativeSettle);
        assertEquals(List.of("FB03_REDUCED_MOTION_SETTLE_EXCEEDS_120MS"), negVerdict.findings());
    }

    @Test
    void rejectsArabicPerCharSpanButAllowsLatinPerCharSpan() {
        AuditInput badArabic = new AuditInput(
                0.0, true, 24.0, 90.0, "سلام", "<span class=\"c\">س</span><span>ل</span>",
                true, true, "a".repeat(64), List.of(), false);
        AuditVerdict vBad = MotionComponentChartAndAgentUiOracle.audit(badArabic);
        assertEquals(List.of("FB04_ARABIC_PER_CHAR_SPLIT_BANNED"), vBad.findings());

        AuditInput badArabicInMarkupOnly = new AuditInput(
                0.0, true, 24.0, 90.0, null, "<span>س</span>",
                true, true, "a".repeat(64), List.of(), false);
        assertEquals(
                List.of("FB04_ARABIC_PER_CHAR_SPLIT_BANNED"),
                MotionComponentChartAndAgentUiOracle.audit(badArabicInMarkupOnly).findings());

        AuditInput latinSplit = new AuditInput(
                0.0, true, 24.0, 90.0, "OK", "<span>O</span><span>K</span>",
                true, true, "a".repeat(64), List.of(), false);
        assertTrue(MotionComponentChartAndAgentUiOracle.audit(latinSplit).passed());
    }

    @Test
    void rejectsChartA11yUnpinnedRegistryFirewalledDepsAndUnleasedMutation() {
        AuditInput bad = new AuditInput(
                0.0, true, 24.0, 90.0, "ok", "<span>ok</span>",
                false, false, "short",
                List.of("Motion+", "motion-plus", "Kokonut UI Pro", "kokonutui.pro", "manus.im"),
                true);
        AuditVerdict verdict = MotionComponentChartAndAgentUiOracle.audit(bad);
        assertFalse(verdict.passed());
        assertEquals(List.of(
                "FB07_SVG_CHART_ACCESSIBLE_TABLE_REQUIRED",
                "FB07_TABULAR_NUMS_REQUIRED",
                "FB05_REGISTRY_SHA256_PIN_REQUIRED",
                "FB08_HARD_FIREWALLED:motion+",
                "FB08_HARD_FIREWALLED:motion-plus",
                "FB08_HARD_FIREWALLED:kokonut ui pro",
                "FB08_HARD_FIREWALLED:kokonutui.pro",
                "FB08_HARD_FIREWALLED:manus.im",
                "FB08_UNLEASED_MUTATION_FORBIDDEN"), verdict.findings());
    }

    @Test
    void failsClosedOnNanAndInfiniteDoubles() {
        AuditInput nanInput = new AuditInput(
                Double.NaN, true, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY,
                "ok", "<span>ok</span>", true, true, "a".repeat(64), List.of(), false);
        AuditVerdict verdict = MotionComponentChartAndAgentUiOracle.audit(nanInput);
        assertFalse(verdict.passed());
        assertEquals(List.of(
                "FB03_CLS_MUST_BE_ZERO",
                "FB02_SC258_TARGET_BELOW_24PX",
                "FB03_REDUCED_MOTION_SETTLE_EXCEEDS_120MS"), verdict.findings());
    }

    @Test
    @SuppressWarnings("NullAway")
    void enforcesNullCheckAndDefensiveImmutableCopies() {
        assertThrows(NullPointerException.class, () -> MotionComponentChartAndAgentUiOracle.audit(null));
        assertThrows(NullPointerException.class, () -> new AuditVerdict(true, null));

        List<String> mutableDeps = new ArrayList<>(List.of("react@19"));
        AuditInput input = new AuditInput(
                0.0, true, 24.0, 90.0, "ok", "<span>ok</span>",
                true, true, "a".repeat(64), mutableDeps, false);
        mutableDeps.add("manus.im");
        assertEquals(List.of("react@19"), input.dependencies());
        assertThrows(UnsupportedOperationException.class, () -> input.dependencies().add("x"));
        assertTrue(MotionComponentChartAndAgentUiOracle.audit(input).passed());

        List<String> mutableFindings = new ArrayList<>(List.of("FB03_CLS_MUST_BE_ZERO"));
        AuditVerdict verdict = new AuditVerdict(false, mutableFindings);
        mutableFindings.clear();
        assertEquals(List.of("FB03_CLS_MUST_BE_ZERO"), verdict.findings());
        assertThrows(UnsupportedOperationException.class, () -> verdict.findings().add("x"));
    }
}
