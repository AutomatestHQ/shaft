package com.shaft.mcp.aib;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.aib.AiInterfaceBeamStabilityInspector.Finding;
import com.shaft.mcp.aib.AiInterfaceBeamStabilityInspector.FindingCode;
import com.shaft.mcp.aib.AiInterfaceBeamStabilityInspector.Report;
import com.shaft.mcp.aib.AiInterfaceBeamStabilityInspector.Spec;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit tests for {@link AiInterfaceBeamStabilityInspector}. */
class AiInterfaceBeamStabilityInspectorTest {

    @Test
    void passesCleanContract() {
        Report r = AiInterfaceBeamStabilityInspector.inspect(new Spec(
                true, true, "dark", "dark", false, true, true, true,
                "#61D4FF", "#0B1020", 8.0, 16.0, 2.0, 100.0, 100.0, 0.0, 2, "MIT"));
        assertTrue(r.passed());
        assertTrue(r.contrast() >= 3.0);
        assertEquals(List.of(), r.findings());
        assertFalse(r.has(FindingCode.FORBIDDEN_LICENSE));
    }

    @Test
    void detectsAllFailureModesAndWebglCap() {
        Report r = AiInterfaceBeamStabilityInspector.inspect(new Spec(
                true, false, "light", "dark", true, false, true, false,
                "#222233", "#111122", 12.0, 16.0, 2.0, 100.0, 98.5, 0.04, 3, "Apache-2.0"));
        assertFalse(r.passed());
        for (FindingCode code : new FindingCode[] {
                FindingCode.MISSING_USE_CLIENT_BOUNDARY,
                FindingCode.SSR_THEME_HYDRATION_MISMATCH,
                FindingCode.UNBOUNDED_ANIMATION_MASKS_SETTLE,
                FindingCode.REDUCED_MOTION_MISSING_STATIC_INDICATOR,
                FindingCode.LOW_NON_TEXT_CONTRAST,
                FindingCode.FLIP_CORNER_DISTORTION,
                FindingCode.ACCORDION_TRACK_SUM_DRIFT,
                FindingCode.WEBGL_FX_CONTEXT_CAP_EXCEEDED}) {
            assertTrue(r.has(code), "Expected finding " + code);
        }
        assertFalse(r.has(FindingCode.FORBIDDEN_LICENSE));
    }

    @Test
    void blocksForbiddenLicensesAndNullThemesFailClosed() {
        for (String lic : new String[] {
                "Libraries.dev-Model-1.8", "Bencho-Pro", "Commons-Clause", "CC-BY-NC-4.0", "", "   ", null}) {
            assertTrue(AiInterfaceBeamStabilityInspector.isForbiddenLicense(lic));
            Spec s = new Spec(false, false, null, "dark", false, false, false, false,
                    "#FF3B4D", "#0B1020", 8.0, 16.0, 2.0, 100.0, 100.0, 0.0, 1, lic);
            Report r = AiInterfaceBeamStabilityInspector.inspect(s);
            assertTrue(r.has(FindingCode.FORBIDDEN_LICENSE));
            assertTrue(r.has(FindingCode.SSR_THEME_HYDRATION_MISMATCH));
        }
        assertFalse(AiInterfaceBeamStabilityInspector.isForbiddenLicense("MIT"));
        assertFalse(AiInterfaceBeamStabilityInspector.isForbiddenLicense("Apache-2.0"));
    }

    @Test
    @SuppressWarnings("NullAway")
    void handlesContrastEdgesNonHexAndNonFiniteGeometryAndDefensiveReportCopy() {
        assertEquals(21.0, AiInterfaceBeamStabilityInspector.contrastRatio("#FFFFFF", "#000000"), 1e-6);
        assertEquals(21.0, AiInterfaceBeamStabilityInspector.contrastRatio("FFFFFF", "000000"), 1e-6);
        assertEquals(1.0, AiInterfaceBeamStabilityInspector.contrastRatio(null, "#123"), 1e-6);
        assertEquals(1.0, AiInterfaceBeamStabilityInspector.contrastRatio("zzzzzz", "+10000"), 1e-6);
        assertEquals(1.0, AiInterfaceBeamStabilityInspector.contrastRatio("#12345g", "##000000"), 1e-6);
        assertTrue(AiInterfaceBeamStabilityInspector.contrastRatio("#050505", "#000000") > 1.0);

        Report nan = AiInterfaceBeamStabilityInspector.inspect(new Spec(
                false, true, "dark", "dark", true, true, false, false,
                "#FFFFFF", "#000000", Double.NaN, 16.0, 0.0, 100.0, Double.NaN, Double.NaN, 0, "MIT"));
        assertTrue(nan.has(FindingCode.FLIP_CORNER_DISTORTION));
        assertTrue(nan.has(FindingCode.ACCORDION_TRACK_SUM_DRIFT));

        Report badScale = AiInterfaceBeamStabilityInspector.inspect(new Spec(
                false, true, "dark", "", false, true, false, false,
                "#FFFFFF", "#000000", 8.0, Double.NaN, 2.0, 100.0, 100.0, 0.01, 0, "MIT"));
        assertTrue(badScale.has(FindingCode.SSR_THEME_HYDRATION_MISMATCH));
        assertTrue(badScale.has(FindingCode.FLIP_CORNER_DISTORTION));
        assertTrue(badScale.has(FindingCode.ACCORDION_TRACK_SUM_DRIFT));

        List<Finding> mutable = new ArrayList<>(List.of(new Finding(FindingCode.FORBIDDEN_LICENSE, "test")));
        Report report = new Report(false, 21.0, mutable);
        mutable.clear();
        assertTrue(report.has(FindingCode.FORBIDDEN_LICENSE));
        assertThrows(UnsupportedOperationException.class, () -> report.findings().clear());
        assertThrows(NullPointerException.class, () -> new Report(true, 1.0, null));
        assertThrows(NullPointerException.class, () -> AiInterfaceBeamStabilityInspector.inspect(null));
    }
}
