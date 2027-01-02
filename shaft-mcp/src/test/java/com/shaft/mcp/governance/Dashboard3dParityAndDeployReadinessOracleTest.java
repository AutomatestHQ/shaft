package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.Dashboard3dParityAndDeployReadinessOracle.AuditReport;
import com.shaft.mcp.governance.Dashboard3dParityAndDeployReadinessOracle.BrandTokenPair;
import com.shaft.mcp.governance.Dashboard3dParityAndDeployReadinessOracle.DeployReadinessProbe;
import com.shaft.mcp.governance.Dashboard3dParityAndDeployReadinessOracle.OklchColor;
import com.shaft.mcp.governance.Dashboard3dParityAndDeployReadinessOracle.WebGlDashboardProbe;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** JUnit Jupiter 6 tests for {@link Dashboard3dParityAndDeployReadinessOracle}. */
class Dashboard3dParityAndDeployReadinessOracleTest {

    private static WebGlDashboardProbe okWebGl() {
        return new WebGlDashboardProbe(true, true, true, true, true, 0.0, true, 3.0, true);
    }

    private static List<BrandTokenPair> okTokens() {
        return List.of(
                new BrandTokenPair("surface.bg", "#06080D", "#06080D"),
                new BrandTokenPair("surface.card", "#10141C", "#10141C"),
                new BrandTokenPair("text.primary", "#F2F7FF", "#F2F7FF"),
                new BrandTokenPair("accent.primary", "#FF3B4D", "#FF3B4D"),
                new BrandTokenPair("radius.card", "12px", "12px"),
                new BrandTokenPair("font.display", "Caliber Display", "Caliber Display"));
    }

    private static DeployReadinessProbe okDeploy() {
        return new DeployReadinessProbe(
                true, 1600, 800, 2.0, 350_000, "private, no-store",
                "USING (auth.uid() = owner_id)", "PUBLIC_API=https://api.automatest.org", 0, "0.0% No source");
    }

    private static String legacySapphireHex() {
        return String.format(Locale.ROOT, "#%02X%02X%02X", 0x00, 0x55, 0x96);
    }

    @Test
    void compliantSurfacePassesAllPillars() {
        AuditReport r = Dashboard3dParityAndDeployReadinessOracle.evaluate(okWebGl(), okTokens(), okDeploy());
        assertTrue(r.passed(), () -> "Unexpected: " + r.violations());
        assertEquals(0.0, r.maxDeltaEOk(), 1e-9);
        assertEquals(List.of(), r.violations());
    }

    @Test
    void rejectsWebGlAndWcagViolationsIncludingNonFiniteValues() {
        WebGlDashboardProbe bad = new WebGlDashboardProbe(false, false, false, false, false, 0.05, false, 2.1, false);
        AuditReport r = Dashboard3dParityAndDeployReadinessOracle.evaluate(bad, okTokens(), okDeploy());
        assertFalse(r.passed());
        assertEquals(7, r.violations().size());

        WebGlDashboardProbe nonFinite = new WebGlDashboardProbe(
                true, true, true, true, true, Double.NaN, true, Double.NaN, true);
        AuditReport nf = Dashboard3dParityAndDeployReadinessOracle.evaluate(nonFinite, okTokens(), okDeploy());
        assertFalse(nf.passed());
        assertEquals(List.of("WEBGL_CLS_ZERO", "WCAG_1_4_11_CONTRAST"), nf.violations());
    }

    @Test
    void rejectsTokenDriftDuplicatesMissingInvalidLegacyAndPurpleSlop() {
        String legacy = legacySapphireHex();
        List<BrandTokenPair> bad = List.of(
                new BrandTokenPair("surface.bg", "#06080D", "#FFFFFF"),
                new BrandTokenPair("SURFACE.BG", "#06080D", "#06080D"),
                new BrandTokenPair("surface.card", legacy, legacy),
                new BrandTokenPair("text.primary", "not-hex", "#F2F7FF"),
                new BrandTokenPair("accent.primary", "#8B5CF6", "#8B5CF6"),
                new BrandTokenPair("radius.card", "12px", "8px"));
        AuditReport r = Dashboard3dParityAndDeployReadinessOracle.evaluate(okWebGl(), bad, okDeploy());
        assertFalse(r.passed());
        assertTrue(r.maxDeltaEOk() > Dashboard3dParityAndDeployReadinessOracle.MAX_DELTA_E_OK);
        assertTrue(r.violations().contains("TOKEN_DUPLICATE: surface.bg"));
        assertTrue(r.violations().contains("TOKEN_HEX_INVALID: text.primary"));
        assertTrue(r.violations().contains("TOKEN_MISSING: font.display"));
        assertTrue(r.violations().stream().anyMatch(s -> s.startsWith("TOKEN_LEGACY_HEX")));
        assertTrue(r.violations().stream().anyMatch(s -> s.startsWith("TOKEN_PURPLE_SLOP")));
        assertTrue(r.violations().stream().anyMatch(s -> s.startsWith("TOKEN_STYLE_DRIFT")));
    }

    @Test
    void rejectsDeployLeaksPlaceholderKpiNullHeadersAndInvalidDpr() {
        DeployReadinessProbe bad = new DeployReadinessProbe(
                false, 600, 800, 2.0, 900_000, "public, max-age=3600",
                "USING (true)", "KEY=service_role_x", 0, "$45,231.89");
        AuditReport r = Dashboard3dParityAndDeployReadinessOracle.evaluate(okWebGl(), okTokens(), bad);
        assertFalse(r.passed());
        assertEquals(5, r.violations().size());

        DeployReadinessProbe nullFields = new DeployReadinessProbe(
                true, 1600, 800, Double.NaN, 145_000, null, null, null, 0, null);
        AuditReport nr = Dashboard3dParityAndDeployReadinessOracle.evaluate(okWebGl(), okTokens(), nullFields);
        assertFalse(nr.passed());
        assertEquals(List.of("DEPLOY_IMAGE_BOUNDS", "DEPLOY_CACHE_CONTROL", "DATA_STATE_HONESTY"), nr.violations());

        DeployReadinessProbe zeroDpr = new DeployReadinessProbe(
                true, 1600, 800, 0.0, 145_000, "no-store", null, null, 2, "$45,231.89");
        AuditReport zr = Dashboard3dParityAndDeployReadinessOracle.evaluate(okWebGl(), okTokens(), zeroDpr);
        assertEquals(List.of("DEPLOY_IMAGE_BOUNDS"), zr.violations());
    }

    @Test
    @SuppressWarnings("NullAway")
    void oklchBoundsNonFiniteGuardsNullChecksAndImmutability() {
        OklchColor w = Dashboard3dParityAndDeployReadinessOracle.hexToOklch("#FFFFFF");
        OklchColor b = Dashboard3dParityAndDeployReadinessOracle.hexToOklch("#000000");
        assertEquals(1.0, Dashboard3dParityAndDeployReadinessOracle.deltaEOk(w, b), 0.005);
        assertThrows(IllegalArgumentException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.hexToOklch("bad"));
        assertThrows(IllegalArgumentException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.hexToOklch(null));

        assertThrows(IllegalArgumentException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.deltaEOk(new OklchColor(Double.NaN, 0.0, 0.0), b));
        assertThrows(IllegalArgumentException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.deltaEOk(w, new OklchColor(0.5, Double.POSITIVE_INFINITY, 0.0)));
        assertThrows(IllegalArgumentException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.deltaEOk(w, new OklchColor(0.5, 0.1, Double.NEGATIVE_INFINITY)));
        assertThrows(NullPointerException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.deltaEOk(null, b));
        assertThrows(NullPointerException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.deltaEOk(w, null));

        assertThrows(NullPointerException.class, () -> new BrandTokenPair(null, "#000000", "#000000"));
        assertThrows(NullPointerException.class, () -> new BrandTokenPair("a", null, "#000000"));
        assertThrows(NullPointerException.class, () -> new BrandTokenPair("a", "#000000", null));
        assertThrows(NullPointerException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.evaluate(null, okTokens(), okDeploy()));
        assertThrows(NullPointerException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.evaluate(okWebGl(), null, okDeploy()));
        assertThrows(NullPointerException.class,
                () -> Dashboard3dParityAndDeployReadinessOracle.evaluate(okWebGl(), okTokens(), null));
        assertThrows(NullPointerException.class, () -> new AuditReport(true, 0.0, null));

        List<String> mutableViolations = new ArrayList<>(List.of("WEBGL_CLS_ZERO"));
        AuditReport manual = new AuditReport(false, 0.0, mutableViolations);
        mutableViolations.clear();
        assertEquals(List.of("WEBGL_CLS_ZERO"), manual.violations());
        assertThrows(UnsupportedOperationException.class, () -> manual.violations().add("x"));

        AuditReport r = Dashboard3dParityAndDeployReadinessOracle.evaluate(okWebGl(), okTokens(), okDeploy());
        assertThrows(UnsupportedOperationException.class, () -> r.violations().add("x"));
    }
}
