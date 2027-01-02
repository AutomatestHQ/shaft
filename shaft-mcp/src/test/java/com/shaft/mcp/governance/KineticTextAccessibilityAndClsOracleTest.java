package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.KineticTextAccessibilityAndClsOracle.AuditReport;
import com.shaft.mcp.governance.KineticTextAccessibilityAndClsOracle.TelemetrySnapshot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit tests for {@link KineticTextAccessibilityAndClsOracle}. */
class KineticTextAccessibilityAndClsOracleTest {

    private static TelemetrySnapshot cleanBase(String id, String text) {
        return new TelemetrySnapshot(
                id, text, 1, true, true, false, 0.0, 120.0, 120.0, 0.0,
                List.of("transform", "opacity"), 1.0, false, 200, 7.2, 4.1,
                28.0, true, false, false, 500, 2000, true);
    }

    @Test
    void exposesThirtySixEffectsAndPassesCleanBaseline() {
        assertEquals(36, KineticTextAccessibilityAndClsOracle.EFFECTS_36.size());
        AuditReport ok = KineticTextAccessibilityAndClsOracle.audit(cleanBase("TX01", "DESIGN"));
        assertTrue(ok.passed());
        assertEquals(List.of(), ok.violations());

        AuditReport boundary = KineticTextAccessibilityAndClsOracle.audit(new TelemetrySnapshot(
                "TX17", "COPIED", 1, true, true, false, 0.0, 120.0, 120.5, -0.0,
                List.of("filter", "stroke-dashoffset"), 3.0, true, 0, 4.5, 3.0,
                24.0, true, false, false, 400, 5000, false));
        assertTrue(boundary.passed());

        AuditReport unknown = KineticTextAccessibilityAndClsOracle.audit(cleanBase("TX99", "UNKNOWN"));
        assertFalse(unknown.passed());
        assertEquals(List.of("UNKNOWN_KINETIC_EFFECT:TX99"), unknown.violations());
    }

    @Test
    void detectsArabicScriptRangesAndSplitDomViolations() {
        assertTrue(KineticTextAccessibilityAndClsOracle.containsArabicCursive("تصميم"));
        assertTrue(KineticTextAccessibilityAndClsOracle.containsArabicCursive("\u0750"));
        assertTrue(KineticTextAccessibilityAndClsOracle.containsArabicCursive("\u08A0"));
        assertTrue(KineticTextAccessibilityAndClsOracle.containsArabicCursive("\uFB50"));
        assertTrue(KineticTextAccessibilityAndClsOracle.containsArabicCursive("\uFE8D"));
        assertFalse(KineticTextAccessibilityAndClsOracle.containsArabicCursive("DESIGN 123"));
        assertFalse(KineticTextAccessibilityAndClsOracle.containsArabicCursive("\uFE0F\uFEFFHello"));

        TelemetrySnapshot badSplit = new TelemetrySnapshot(
                "TX01", "DESIGN", 6, false, true, false, 0.0, 120.0, 120.0, 0.0,
                List.of("transform"), 0.0, false, 180, 7.0, 4.0, 28.0, true, false, false, 500, 1000, true);
        assertTrue(KineticTextAccessibilityAndClsOracle.audit(badSplit).violations()
                .contains("SPLIT_DOM_MISSING_SR_ONLY_OR_ARIA_HIDDEN"));

        TelemetrySnapshot badArabic = new TelemetrySnapshot(
                "TX22", "تصميم", 5, true, false, true, 0.05, 120.0, 120.0, 0.0,
                List.of("clip-path"), 0.0, false, 180, 7.0, 4.0, 28.0, true, false, false, 500, 1000, true);
        AuditReport arRep = KineticTextAccessibilityAndClsOracle.audit(badArabic);
        assertFalse(arRep.passed());
        assertEquals(List.of(
                "SPLIT_DOM_MISSING_SR_ONLY_OR_ARIA_HIDDEN",
                "ARABIC_CURSIVE_PER_LETTER_SPLIT_FORBIDDEN",
                "ARABIC_NONZERO_LETTER_SPACING_FORBIDDEN",
                "ARABIC_ALREQ_TEXT_STROKE_JOIN_SEVER_FORBIDDEN"), arRep.violations());
    }

    @Test
    void detectsClsMotionContrastHandleAndStreamingViolations() {
        TelemetrySnapshot badCls = new TelemetrySnapshot(
                "TX17", "COPIED", 1, true, true, false, 0.0, 64.0, 88.0, 0.04,
                List.of("width"), 4.2, true, 150, 3.1, 2.0, 16.0, false, false, false, 500, 6000, false);
        assertEquals(List.of(
                "UNRESERVED_INLINE_WIDTH_JUMP",
                "NON_ZERO_CLS_SCORE",
                "LAYOUT_THRASH_ANIMATED_PROPERTY:width",
                "WCAG_2_3_1_FLASH_RATE_EXCEEDED",
                "REDUCED_MOTION_NON_ZERO_DURATION",
                "WCAG_1_4_3_TEXT_CONTRAST_BELOW_4_5",
                "WCAG_2_2_2_MISSING_PAUSE_OR_STOP_CONTROL"),
                KineticTextAccessibilityAndClsOracle.audit(badCls).violations());

        TelemetrySnapshot badHandle = new TelemetrySnapshot(
                "TX15", "TEXT FITS", 1, true, true, false, 0.0, 120.0, 120.0, 0.0,
                List.of("transform"), 0.0, false, 180, 7.0, 2.1, 18.0, false, false, false, 500, 1000, true);
        assertEquals(List.of(
                "WCAG_1_4_11_CONTROL_CONTRAST_BELOW_3_0",
                "WCAG_2_5_8_TARGET_SIZE_BELOW_24PX",
                "WCAG_2_5_7_MISSING_KEYBOARD_FALLBACK"),
                KineticTextAccessibilityAndClsOracle.audit(badHandle).violations());

        TelemetrySnapshot badStream = new TelemetrySnapshot(
                "TX02", "HERE", 1, true, true, false, 0.0, 120.0, 120.0, 0.0,
                List.of("opacity"), 0.5, false, 180, 7.0, 4.0, 28.0, true, true, false, 50, 1000, true);
        assertEquals(List.of(
                "STREAMING_MISSING_ARIA_BUSY",
                "ARIA_LIVE_TOKEN_STORM_BELOW_400MS"),
                KineticTextAccessibilityAndClsOracle.audit(badStream).violations());
    }

    @Test
    @SuppressWarnings("NullAway")
    void failsClosedOnNonFiniteNegativeAndNullInputsAndEnforcesImmutability() {
        TelemetrySnapshot nonFiniteArabic = new TelemetrySnapshot(
                "TX05", "مرحبا", 1, true, true, false, Double.NaN, Double.POSITIVE_INFINITY, 120.0, -0.01,
                List.of("transform"), -0.1, false, -5, Double.NaN, 4.0, 28.0, true, false, false, 500, 1000, true);
        assertEquals(List.of(
                "ARABIC_NONZERO_LETTER_SPACING_FORBIDDEN",
                "UNRESERVED_INLINE_WIDTH_JUMP",
                "NON_ZERO_CLS_SCORE",
                "WCAG_2_3_1_FLASH_RATE_EXCEEDED",
                "REDUCED_MOTION_NON_ZERO_DURATION",
                "WCAG_1_4_3_TEXT_CONTRAST_BELOW_4_5"),
                KineticTextAccessibilityAndClsOracle.audit(nonFiniteArabic).violations());

        TelemetrySnapshot nonFiniteHandle = new TelemetrySnapshot(
                "TX20", "HANDLE", 1, true, true, false, 0.0, 120.0, 120.0, Double.NaN,
                List.of("opacity"), Double.POSITIVE_INFINITY, false, 100, 7.0,
                Double.NEGATIVE_INFINITY, Double.NaN, true, false, false, 500, 1000, true);
        assertEquals(List.of(
                "NON_ZERO_CLS_SCORE",
                "WCAG_2_3_1_FLASH_RATE_EXCEEDED",
                "WCAG_1_4_11_CONTROL_CONTRAST_BELOW_3_0",
                "WCAG_2_5_8_TARGET_SIZE_BELOW_24PX"),
                KineticTextAccessibilityAndClsOracle.audit(nonFiniteHandle).violations());

        List<String> mutableProps = new ArrayList<>(List.of("transform"));
        TelemetrySnapshot snap = new TelemetrySnapshot(
                "TX01", "OK", 1, true, true, false, 0.0, 10.0, 10.0, 0.0,
                mutableProps, 0.0, false, 100, 7.0, 4.0, 28.0, true, false, false, 500, 1000, true);
        mutableProps.add("width");
        assertEquals(List.of("transform"), snap.animatedProperties());
        assertThrows(UnsupportedOperationException.class, () -> snap.animatedProperties().add("height"));

        List<String> mutableViolations = new ArrayList<>(List.of("NON_ZERO_CLS_SCORE"));
        AuditReport report = new AuditReport(false, mutableViolations);
        mutableViolations.clear();
        assertEquals(List.of("NON_ZERO_CLS_SCORE"), report.violations());
        assertThrows(UnsupportedOperationException.class, () -> report.violations().add("x"));

        assertThrows(NullPointerException.class, () -> KineticTextAccessibilityAndClsOracle.audit(null));
        assertThrows(NullPointerException.class, () -> KineticTextAccessibilityAndClsOracle.containsArabicCursive(null));
        assertThrows(NullPointerException.class, () -> new AuditReport(true, null));
        assertThrows(NullPointerException.class, () -> new TelemetrySnapshot(
                null, "OK", 1, true, true, false, 0.0, 10.0, 10.0, 0.0,
                List.of("transform"), 0.0, false, 100, 7.0, 4.0, 28.0, true, false, false, 500, 1000, true));
        assertThrows(NullPointerException.class, () -> new TelemetrySnapshot(
                "TX01", null, 1, true, true, false, 0.0, 10.0, 10.0, 0.0,
                List.of("transform"), 0.0, false, 100, 7.0, 4.0, 28.0, true, false, false, 500, 1000, true));
        assertThrows(NullPointerException.class, () -> new TelemetrySnapshot(
                "TX01", "OK", 1, true, true, false, 0.0, 10.0, 10.0, 0.0,
                null, 0.0, false, 100, 7.0, 4.0, 28.0, true, false, false, 500, 1000, true));
    }
}
