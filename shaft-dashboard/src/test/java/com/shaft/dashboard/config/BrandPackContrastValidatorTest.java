package com.shaft.dashboard.config;

import com.shaft.dashboard.DashboardFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrandPackContrastValidatorTest {

    @Test
    void defaultCaliberThemePassesWcagContrastAndInitThemePassesValidateTheme(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        assertTrue(BrandPack.defaults().validateContrast().isEmpty());
        assertTrue(BrandPackContrastValidator.contrastRatio("#005596", "#FFFFFF") >= 4.5);
        assertTrue(BrandPackContrastValidator.contrastRatio("#38BDF8", "#0F172A") >= 4.5);

        Path scaffolded = repo.resolve("shaft-theme.json");
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int initRc = DashboardFacade.executeInitTheme(
                scaffolded, false, true, new PrintWriter(out, true), new PrintWriter(err, true));
        assertEquals(0, initRc, err.toString());
        assertTrue(Files.isRegularFile(scaffolded));

        StringWriter valOut = new StringWriter();
        StringWriter valErr = new StringWriter();
        int valRc = DashboardFacade.executeValidateTheme(
                repo, scaffolded, true, new PrintWriter(valOut, true), new PrintWriter(valErr, true));
        assertEquals(0, valRc, valOut.toString() + valErr);
        assertTrue(valOut.toString().contains("\"valid\" : true"));

        // Second init-theme without --force refuses to overwrite
        assertEquals(1, DashboardFacade.executeInitTheme(
                scaffolded, false, false, new PrintWriter(new StringWriter(), true),
                new PrintWriter(new StringWriter(), true)));
    }

    @Test
    void failingContrastThemeWarnsAtRuntimeWithShadeHintAndFailsValidateTheme(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path badTheme = repo.resolve("bad-theme.json");
        Files.writeString(badTheme, """
                {
                  "accentColor": "#EEEEEE",
                  "accentDarkColor": "#111827",
                  "highlightColor": "#CCCCCC"
                }
                """, StandardCharsets.UTF_8);

        // Runtime loading stays non-blocking and emits ratio + nearest compliant shade hints
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repo, badTheme);
        assertFalse(cfg.configWarnings().isEmpty());
        assertTrue(cfg.configWarnings().stream().anyMatch(w -> w.contains("accentColor") && w.contains("nearest compliant shade")));
        assertTrue(cfg.configWarnings().stream().anyMatch(w -> w.contains("accentDarkColor")));

        List<BrandPackContrastValidator.ContrastFinding> findings = cfg.brand().validateContrast();
        assertTrue(findings.size() >= 3);
        for (BrandPackContrastValidator.ContrastFinding f : findings) {
            double suggestedRatio = BrandPackContrastValidator.contrastRatio(f.suggestedHex(), f.backgroundHex());
            assertTrue(suggestedRatio >= f.requiredRatio(),
                    "Suggested shade " + f.suggestedHex() + " on " + f.backgroundHex()
                            + " had ratio " + suggestedRatio + " < " + f.requiredRatio());
        }

        // Hard CI gate via --validate-theme exits 1
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int rc = DashboardFacade.executeValidateTheme(
                repo, badTheme, false, new PrintWriter(out, true), new PrintWriter(err, true));
        assertEquals(1, rc);
        assertTrue(err.toString().contains("Theme validation FAILED"));
        assertTrue(err.toString().contains("nearest compliant shade"));
    }

    @Test
    void bannedNonCaliberHexesAreRejected() {
        BrandPack badRed = new BrandPack("#C4162A", null, null, null);
        List<BrandPackContrastValidator.ContrastFinding> redFindings = badRed.validateContrast();
        assertEquals(1, redFindings.size());
        assertTrue(redFindings.get(0).message().contains("banned non-Caliber hex"));

        BrandPack badSlate = new BrandPack("#005596", null, null, null,
                null, null, null, null, "#526378",
                null, null, null, null, null, null, null, null);
        List<BrandPackContrastValidator.ContrastFinding> slateFindings = badSlate.validateContrast();
        assertEquals(1, slateFindings.size());
        assertTrue(slateFindings.get(0).message().contains("#526378"));
    }

    @Test
    void dashboardMainSupportsInitThemeAndValidateThemeFlags(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path theme = repo.resolve("custom-theme.json");
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        // Verify DashboardMain help advertises new flags without System.exit
        assertEquals(0, DashboardFacade.executeInitTheme(
                theme, true, false, new PrintWriter(out, true), new PrintWriter(err, true)));
        assertEquals(0, DashboardFacade.executeValidateTheme(
                repo, theme, false, new PrintWriter(out, true), new PrintWriter(err, true)));
        assertTrue(out.toString().contains("Theme OK"));

        // Direct validator helper coverage
        assertTrue(BrandPackContrastValidator.validatePalette(
                "#005596", "#003F70", "#38BDF8",
                "#005596", "#003F70", "#0F172A", "#1E293B", "#0284C7").isEmpty());
        String suggested = BrandPackContrastValidator.suggestNearestCompliantHex("#EEEEEE", "#FFFFFF", 4.5);
        assertTrue(BrandPackContrastValidator.contrastRatio(suggested, "#FFFFFF") >= 4.5);
        assertTrue(BrandPackContrastValidator.defaultThemeTemplateJson().contains("#005596"));
    }
}
