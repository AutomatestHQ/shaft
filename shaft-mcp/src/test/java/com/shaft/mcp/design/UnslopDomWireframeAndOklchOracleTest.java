package com.shaft.mcp.design;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.design.UnslopDomWireframeAndOklchOracle.OklchReport;
import com.shaft.mcp.design.UnslopDomWireframeAndOklchOracle.SlopReport;
import com.shaft.mcp.design.UnslopDomWireframeAndOklchOracle.WireframeReport;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** JUnit tests for {@link UnslopDomWireframeAndOklchOracle}. */
class UnslopDomWireframeAndOklchOracleTest {

    @Test
    void stripsCssCommentsLinearlyIncludingUnterminatedComment() {
        assertEquals(" .a{padding:8px}",
                UnslopDomWireframeAndOklchOracle.stripCssCommentsLinear("/* linear-gradient(purple) */ .a{padding:8px}"));
        assertEquals("body{}", UnslopDomWireframeAndOklchOracle.stripCssCommentsLinear("body{}/* unterminated"));
        assertEquals("a/b", UnslopDomWireframeAndOklchOracle.stripCssCommentsLinear("a/b"));
        assertEquals("a/", UnslopDomWireframeAndOklchOracle.stripCssCommentsLinear("a/"));
    }

    @Test
    @SuppressWarnings("NullAway")
    void scansSlopAcrossProfilesAndDefensivelyCopiesFindings() {
        SlopReport commented = UnslopDomWireframeAndOklchOracle.scanLinear(
                "/* linear-gradient(purple) */ .a{padding:8px}", "Clear status.", "enterprise_saas");
        assertTrue(commented.ok());
        assertEquals("enterprise_saas", commented.profile());

        String leg = String.format(Locale.ROOT, "%02x%02x%02x", 0x00, 0x55, 0x96);
        SlopReport bad = UnslopDomWireframeAndOklchOracle.scanLinear(
                ".h{background:linear-gradient(#a855f7,purple);animation:bounce 1s infinite}.eyebrow-pill{color:#" + leg + "}",
                "Unlock the power",
                "enterprise_saas");
        assertFalse(bad.ok());
        assertEquals(
                List.of(
                        "purple_cyberpunk_gradient",
                        "infinite_bounce",
                        "eyebrow_pill_clutter",
                        "hype_copy",
                        "legacy_blue_hex"),
                bad.findings());

        SlopReport fuchsiaAndCopyLegacy = UnslopDomWireframeAndOklchOracle.scanLinear(
                ".badge-above-title{background:linear-gradient(fuchsia,black)}",
                "token " + leg,
                "vr_spatial");
        assertFalse(fuchsiaAndCopyLegacy.ok());
        assertTrue(fuchsiaAndCopyLegacy.findings().contains("purple_cyberpunk_gradient"));
        assertTrue(fuchsiaAndCopyLegacy.findings().contains("eyebrow_pill_clutter"));
        assertTrue(fuchsiaAndCopyLegacy.findings().contains("legacy_blue_hex"));

        SlopReport arcade = UnslopDomWireframeAndOklchOracle.scanLinear(
                ".h{background:linear-gradient(#a855f7,purple)}", "Score 100", "arcade_gaming_hud");
        assertTrue(arcade.ok());

        assertThrows(IllegalArgumentException.class,
                () -> UnslopDomWireframeAndOklchOracle.scanLinear("", "", "unknown"));
        assertThrows(NullPointerException.class, () -> new SlopReport(true, null, List.of()));
        assertThrows(NullPointerException.class, () -> new SlopReport(true, "enterprise_saas", null));

        List<String> mutable = new ArrayList<>(List.of("hype_copy"));
        SlopReport copy = new SlopReport(false, "enterprise_saas", mutable);
        mutable.clear();
        assertEquals(List.of("hype_copy"), copy.findings());
    }

    @Test
    void verifiesGreyscaleWireframeStageAndFailsClosedOnNonFiniteInputs() {
        WireframeReport pass = UnslopDomWireframeAndOklchOracle.verifyGreyscaleStage(
                0.004, new double[]{0.72, 0.15, 0.35}, 0.30, 8, 0.85);
        assertTrue(pass.ok());
        assertEquals(0.20, pass.minDeltaL(), 1e-9);
        assertTrue(pass.reasons().isEmpty());

        WireframeReport failAll = UnslopDomWireframeAndOklchOracle.verifyGreyscaleStage(
                0.05, new double[]{0.2, 0.25}, 0.8, 5, 0.5);
        assertFalse(failAll.ok());
        assertEquals(0.0, failAll.minDeltaL());
        assertEquals(List.of("chroma", "tiers", "focal", "grid", "align"), failAll.reasons());

        WireframeReport tightTiers = UnslopDomWireframeAndOklchOracle.verifyGreyscaleStage(
                0.004, new double[]{0.1, 0.2, 0.5}, 0.15, 0, 0.85);
        assertFalse(tightTiers.ok());
        assertEquals(List.of("tiers", "focal", "grid"), tightTiers.reasons());

        WireframeReport nonFinite = UnslopDomWireframeAndOklchOracle.verifyGreyscaleStage(
                Double.NaN, new double[]{0.1, Double.NaN, 0.9}, Double.POSITIVE_INFINITY, 8, Double.NaN);
        assertFalse(nonFinite.ok());
        assertEquals(0.0, nonFinite.minDeltaL());
        assertEquals(List.of("chroma", "tiers", "focal", "align"), nonFinite.reasons());

        List<String> mutable = new ArrayList<>(List.of("grid"));
        WireframeReport copy = new WireframeReport(false, 0.2, mutable);
        mutable.clear();
        assertEquals(List.of("grid"), copy.reasons());
    }

    @Test
    void scoresJakobTopology() {
        assertEquals(1.0, UnslopDomWireframeAndOklchOracle.scoreJakobTopology(Set.of(), Set.of("header")));
        assertEquals(0.75, UnslopDomWireframeAndOklchOracle.scoreJakobTopology(
                Set.of("header", "nav", "main", "footer"), Set.of("header", "nav", "main")), 1e-9);
        assertEquals(0.0, UnslopDomWireframeAndOklchOracle.scoreJakobTopology(Set.of("header"), Set.of()));
    }

    @Test
    void checksOklchGamutAndContrastValidation() {
        assertTrue(UnslopDomWireframeAndOklchOracle.inSrgbGamutOklch(0.65, 0.12, 145.0));
        assertFalse(UnslopDomWireframeAndOklchOracle.inSrgbGamutOklch(0.85, 0.38, 150.0));
        assertFalse(UnslopDomWireframeAndOklchOracle.inSrgbGamutOklch(-0.1, 0.0, 0.0));
        assertFalse(UnslopDomWireframeAndOklchOracle.inSrgbGamutOklch(1.1, 0.0, 0.0));
        assertFalse(UnslopDomWireframeAndOklchOracle.inSrgbGamutOklch(0.5, -0.01, 0.0));
        assertFalse(UnslopDomWireframeAndOklchOracle.inSrgbGamutOklch(Double.NaN, 0.0, 0.0));
        assertFalse(UnslopDomWireframeAndOklchOracle.inSrgbGamutOklch(0.5, Double.POSITIVE_INFINITY, 0.0));
        assertFalse(UnslopDomWireframeAndOklchOracle.inSrgbGamutOklch(0.5, 0.0, Double.NaN));

        OklchReport darkBg = UnslopDomWireframeAndOklchOracle.auditOklchAndContrast(0.95, 0.005, 0.0, "#0F172A");
        assertTrue(darkBg.inGamut());
        assertTrue(darkBg.aaPass());
        assertTrue(darkBg.wcagContrast() >= 4.5);
        assertTrue(darkBg.polarityDelta() > 0.5);

        OklchReport lowContrast = UnslopDomWireframeAndOklchOracle.auditOklchAndContrast(0.5, 0.0, 0.0, "777777");
        assertTrue(lowContrast.inGamut());
        assertFalse(lowContrast.aaPass());

        assertThrows(IllegalArgumentException.class,
                () -> UnslopDomWireframeAndOklchOracle.auditOklchAndContrast(Double.NaN, 0.0, 0.0, "#000000"));
        assertThrows(IllegalArgumentException.class,
                () -> UnslopDomWireframeAndOklchOracle.auditOklchAndContrast(0.5, Double.POSITIVE_INFINITY, 0.0, "#000000"));
        assertThrows(IllegalArgumentException.class,
                () -> UnslopDomWireframeAndOklchOracle.auditOklchAndContrast(0.5, 0.0, Double.NaN, "#000000"));
        assertThrows(IllegalArgumentException.class,
                () -> UnslopDomWireframeAndOklchOracle.auditOklchAndContrast(0.5, 0.0, 0.0, null));
        assertThrows(IllegalArgumentException.class,
                () -> UnslopDomWireframeAndOklchOracle.auditOklchAndContrast(0.5, 0.0, 0.0, "#FFF"));
        assertThrows(IllegalArgumentException.class,
                () -> UnslopDomWireframeAndOklchOracle.auditOklchAndContrast(0.5, 0.0, 0.0, "#ZZZZZZ"));
    }
}
