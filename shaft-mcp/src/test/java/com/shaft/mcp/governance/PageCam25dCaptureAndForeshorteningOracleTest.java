package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.PageCam25dCaptureAndForeshorteningOracle.AuditResult;
import com.shaft.mcp.governance.PageCam25dCaptureAndForeshorteningOracle.CameraPose;
import com.shaft.mcp.governance.PageCam25dCaptureAndForeshorteningOracle.DomRect;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit 6 tests for {@link PageCam25dCaptureAndForeshorteningOracle}. */
class PageCam25dCaptureAndForeshorteningOracleTest {

    private static final List<DomRect> GOOD_RECTS = List.of(
            new DomRect("cta", 100, 120, 140, 44, true),
            new DomRect("hero", 0, 0, 1920, 1080, false));
    private static final CameraPose GOOD_POSE = new CameraPose(1200.0, 8.0, -10.0, 120.0);

    @Test
    void validHidpiPoseAndBdiCaptionPasses() {
        AuditResult res = PageCam25dCaptureAndForeshorteningOracle.audit(
                2.0, GOOD_RECTS, GOOD_POSE, 24.0, 0.02, 7.2,
                "تجربة <bdi dir=\"ltr\">PageCam 2.5D</bdi>", 0.0);
        assertTrue(res.pass());
        assertTrue(res.effectiveGlyphPx() >= 18.0);
        assertEquals(List.of(), res.violations());
    }

    @Test
    void rejectsLowDsfDetachedNullNonFiniteAndSmallRects() {
        List<DomRect> badRects = Arrays.asList(
                null,
                new DomRect("ghost", 0, 0, 0, 0, false),
                new DomRect("nan", Double.NaN, 0, 100, 40, true),
                new DomRect("tiny", 10, 10, 16, 16, true),
                new DomRect("tiny-passive", 10, 10, 10, 10, false));
        AuditResult res = PageCam25dCaptureAndForeshorteningOracle.audit(
                1.0, badRects, GOOD_POSE, 24.0, 0.01, 6.0, "OK", 0.0);
        assertFalse(res.pass());
        assertEquals(List.of(
                "hidpi_dsf_below_2x",
                "null_rect",
                "detached_zero_rect:ghost",
                "non_finite_rect:nan",
                "interactive_target_below_24px:tiny"), res.violations());

        AuditResult nullRects = PageCam25dCaptureAndForeshorteningOracle.audit(
                2.0, null, GOOD_POSE, 24.0, 0.05, 4.5, null, -0.5);
        assertTrue(nullRects.pass());
    }

    @Test
    void rejectsExcessiveTiltLowPerspectiveJitterAndContrast() {
        CameraPose badPose = new CameraPose(500.0, 25.0, -30.0, 200.0);
        AuditResult res = PageCam25dCaptureAndForeshorteningOracle.audit(
                2.0, GOOD_RECTS, badPose, 22.0, 0.12, 3.8, "OK", 0.0);
        assertFalse(res.pass());
        assertEquals(List.of(
                "perspective_below_800px",
                "rotate_x_exceeds_18deg",
                "rotate_y_exceeds_22deg",
                "effective_glyph_below_18px",
                "rest_frame_jitter_exceeds_0.05px",
                "wcag_contrast_below_4.5"), res.violations());
    }

    @Test
    void validatesArabicHelpersAndBdiRules() {
        assertTrue(PageCam25dCaptureAndForeshorteningOracle.containsArabic("مرحبا"));
        assertFalse(PageCam25dCaptureAndForeshorteningOracle.containsArabic("Hello"));
        assertFalse(PageCam25dCaptureAndForeshorteningOracle.containsArabic(""));
        assertFalse(PageCam25dCaptureAndForeshorteningOracle.containsArabic(null));

        assertTrue(PageCam25dCaptureAndForeshorteningOracle.isBdiIsolated("<bdi dir=\"ltr\">ABC</bdi>"));
        assertTrue(PageCam25dCaptureAndForeshorteningOracle.isBdiIsolated(
                "تجربة <bdi dir=\"ltr\">PageCam</bdi> و <bdi dir=\"ltr\">2.5D</bdi>"));
        assertFalse(PageCam25dCaptureAndForeshorteningOracle.isBdiIsolated("<bdi>ABC</bdi>"));
        assertFalse(PageCam25dCaptureAndForeshorteningOracle.isBdiIsolated("</bdi><bdi dir=\"ltr\">"));
        assertFalse(PageCam25dCaptureAndForeshorteningOracle.isBdiIsolated("ABC <bdi dir=\"ltr\">OK</bdi>"));
        assertFalse(PageCam25dCaptureAndForeshorteningOracle.isBdiIsolated("<bdi dir=\"ltr\">OK</bdi> XYZ"));
        assertFalse(PageCam25dCaptureAndForeshorteningOracle.isBdiIsolated("<bdi dir=\"ltr\">UNCLOSED"));
        assertFalse(PageCam25dCaptureAndForeshorteningOracle.isBdiIsolated(null));

        AuditResult spacingFail = PageCam25dCaptureAndForeshorteningOracle.audit(
                2.0, GOOD_RECTS, GOOD_POSE, 24.0, 0.01, 6.0, "مرحبا", 1.5);
        assertEquals(List.of("arabic_positive_letter_spacing_breaks_cursive"), spacingFail.violations());

        AuditResult missingBdi = PageCam25dCaptureAndForeshorteningOracle.audit(
                2.0, GOOD_RECTS, GOOD_POSE, 24.0, 0.01, 6.0, "تشغيل Remotion", 0.0);
        assertEquals(List.of("mixed_arabic_latin_missing_bdi_ltr"), missingBdi.violations());

        AuditResult digitsNoBdi = PageCam25dCaptureAndForeshorteningOracle.audit(
                2.0, GOOD_RECTS, GOOD_POSE, 24.0, 0.01, 6.0, "نسخة 2", 0.0);
        assertEquals(List.of("mixed_arabic_latin_missing_bdi_ltr"), digitsNoBdi.violations());
    }

    @Test
    void computeForeshorteningFactorHandlesValidAndDegeneratePoses() {
        double unit = PageCam25dCaptureAndForeshorteningOracle.computeForeshorteningFactor(
                new CameraPose(1000.0, 0.0, 0.0, 0.0));
        assertEquals(1.0, unit, 1e-9);

        assertEquals(0.0, PageCam25dCaptureAndForeshorteningOracle.computeForeshorteningFactor(
                new CameraPose(0.0, 0.0, 0.0, 10.0)));
        assertEquals(0.0, PageCam25dCaptureAndForeshorteningOracle.computeForeshorteningFactor(
                new CameraPose(500.0, 0.0, 0.0, -500.0)));
        assertEquals(0.0, PageCam25dCaptureAndForeshorteningOracle.computeForeshorteningFactor(
                new CameraPose(Double.NaN, 0.0, 0.0, 0.0)));
        assertEquals(0.0, PageCam25dCaptureAndForeshorteningOracle.computeForeshorteningFactor(
                new CameraPose(1000.0, Double.POSITIVE_INFINITY, 0.0, 0.0)));
        assertEquals(0.0, PageCam25dCaptureAndForeshorteningOracle.computeForeshorteningFactor(
                new CameraPose(1000.0, 0.0, Double.NEGATIVE_INFINITY, 0.0)));
        assertEquals(0.0, PageCam25dCaptureAndForeshorteningOracle.computeForeshorteningFactor(
                new CameraPose(1000.0, 0.0, 0.0, Double.NaN)));
        assertEquals(0.0, PageCam25dCaptureAndForeshorteningOracle.computeForeshorteningFactor(
                new CameraPose(1000.0, 120.0, 0.0, 0.0)));
    }

    @Test
    void failsClosedOnAllNonFiniteAuditInputs() {
        CameraPose nanPose = new CameraPose(Double.NaN, Double.NaN, Double.NaN, Double.NaN);
        AuditResult res = PageCam25dCaptureAndForeshorteningOracle.audit(
                Double.NaN, GOOD_RECTS, nanPose, Double.NaN, Double.NaN, Double.NaN, "OK", Double.NaN);
        assertFalse(res.pass());
        assertEquals(0.0, res.foreshorteningFactor());
        assertEquals(0.0, res.effectiveGlyphPx());
        assertEquals(List.of(
                "hidpi_dsf_below_2x",
                "perspective_below_800px",
                "rotate_x_exceeds_18deg",
                "rotate_y_exceeds_22deg",
                "effective_glyph_below_18px",
                "rest_frame_jitter_exceeds_0.05px",
                "wcag_contrast_below_4.5",
                "non_finite_letter_spacing"), res.violations());

        AuditResult arabicNanSpacing = PageCam25dCaptureAndForeshorteningOracle.audit(
                2.0, GOOD_RECTS, GOOD_POSE, 24.0, -0.01, 6.0, "مرحبا", Double.POSITIVE_INFINITY);
        assertEquals(List.of(
                "rest_frame_jitter_exceeds_0.05px",
                "arabic_positive_letter_spacing_breaks_cursive"), arabicNanSpacing.violations());
    }

    @Test
    @SuppressWarnings("NullAway")
    void enforcesNullChecksAndImmutableViolationsList() {
        assertThrows(
                NullPointerException.class,
                () -> PageCam25dCaptureAndForeshorteningOracle.computeForeshorteningFactor(null));
        assertThrows(
                NullPointerException.class,
                () -> PageCam25dCaptureAndForeshorteningOracle.audit(
                        2.0, GOOD_RECTS, null, 24.0, 0.0, 7.0, "OK", 0.0));
        assertThrows(NullPointerException.class, () -> new AuditResult(true, 1.0, 24.0, null));

        List<String> mutable = new ArrayList<>(List.of("hidpi_dsf_below_2x"));
        AuditResult result = new AuditResult(false, 0.8, 19.2, mutable);
        mutable.clear();
        assertEquals(List.of("hidpi_dsf_below_2x"), result.violations());
        assertThrows(UnsupportedOperationException.class, () -> result.violations().add("x"));
    }
}
