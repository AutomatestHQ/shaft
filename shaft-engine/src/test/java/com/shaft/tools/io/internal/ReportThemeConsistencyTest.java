package com.shaft.tools.io.internal;

import com.shaft.tools.internal.support.HTMLHelper;
import com.shaft.tools.internal.support.ReportHtmlTheme;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Locale;

/**
 * Enforces the single SHAFT brand palette across both report theme surfaces (issue #3504 R3):
 * {@link ReportHtmlTheme#style()} (the {@code --shaft-*} tokens used by SHAFT's own offline HTML
 * reports) and {@link AllureManager#allureThemeColorsStyle()} (the {@code --color-*} overrides
 * injected into the generated Allure report). Both historically hardcoded the same hex palette
 * independently; this test is the drift-guard so the two can never diverge silently.
 */
public class ReportThemeConsistencyTest {

    /** Core Caliber v2.0 Obsidian-first brand hexes that must appear in BOTH theme surfaces. */
    private static final String[] SHARED_BRAND_HEXES = {
            "#005596", // Krypton Sapphire primary accent
            "#00335c", // Deep Navy structural steel (light)
            "#0f172a", // Stealth Obsidian dark canvas
            "#162033", // Obsidian elevated card surface (dark)
            "#1e293b", // Obsidian secondary surface (dark)
            "#334155", // Obsidian hairline border (dark)
            "#cbd5e1", // Neutral keyline / muted text
            "#ffffff", // Calm Canvas light bg / dark primary text
    };

    /** Status hexes owned by the SHAFT report tokens (not part of the Allure structural block). */
    private static final String[] STATUS_HEXES = {"#14804a", "#b7791f", "#c53030"};

    @Test(description = "The SHAFT report tokens and the Allure theme override must share one brand palette")
    public void reportHtmlThemeAndAllureThemeShareTheBrandPalette() {
        String shaftTheme = ReportHtmlTheme.style().toLowerCase();
        String allureTheme = AllureManager.allureThemeColorsStyle().toLowerCase();

        for (String hex : SHARED_BRAND_HEXES) {
            Assert.assertTrue(shaftTheme.contains(hex),
                    "ReportHtmlTheme.style() must carry the shared brand hex " + hex);
            Assert.assertTrue(allureTheme.contains(hex),
                    "The Allure theme override must carry the shared brand hex " + hex
                            + " (palette drift between the two report surfaces).");
        }
        for (String hex : STATUS_HEXES) {
            Assert.assertTrue(shaftTheme.contains(hex),
                    "ReportHtmlTheme.style() must carry the status hex " + hex);
        }
        // Both surfaces default to OS scheme (prefers-color-scheme) and honor explicit light/dark overrides.
        Assert.assertTrue(shaftTheme.contains("prefers-color-scheme: dark"),
                "ReportHtmlTheme must keep its dark-mode media query.");
        Assert.assertTrue(shaftTheme.contains(":root[data-theme=\"light\"]"),
                "ReportHtmlTheme must support explicit light override.");
        Assert.assertTrue(allureTheme.contains("prefers-color-scheme: dark"),
                "The Allure theme override must honor OS dark mode.");
        Assert.assertTrue(allureTheme.contains(":root[data-theme=\"light\"]"),
                "The Allure theme override must support explicit light override.");
        Assert.assertTrue(allureTheme.contains("[data-theme=\"dark\"]"),
                "The Allure theme override must keep its dark-mode block.");
        String headerPatch = AllureManagerThemePatches.allureHeaderButtonsPatch().toLowerCase(Locale.ROOT);
        Assert.assertTrue(headerPatch.contains("id=\"shaft-theme-select\""),
                "Allure header patch must include the 3-state theme selector.");
        Assert.assertTrue(headerPatch.contains("value=\"system\"") && headerPatch.contains("value=\"light\"")
                        && headerPatch.contains("value=\"dark\""),
                "Allure theme selector must expose system/light/dark modes.");
        Assert.assertTrue(shaftTheme.contains("--shaft-control-border: #64748b;"),
                "ReportHtmlTheme must define --shaft-control-border: #64748b.");
        Assert.assertTrue(allureTheme.contains("--color-border-control: #64748b;")
                        && allureTheme.contains("--color-border-medium: #64748b;"),
                "Allure dark theme must define #64748b control/medium borders.");
        Assert.assertTrue(shaftTheme.contains("100svh") && !shaftTheme.contains("100vh"),
                "ReportHtmlTheme must use 100svh with zero bare 100vh.");
        Assert.assertTrue(headerPatch.contains("100svh") && !headerPatch.contains("100vh"),
                "Allure header patch must use 100svh with zero bare 100vh.");
        Assert.assertTrue(shaftTheme.contains("tabular-nums slashed-zero")
                        && headerPatch.contains("tabular-nums slashed-zero"),
                "Both report surfaces must apply tabular-nums slashed-zero.");
        Assert.assertTrue(shaftTheme.contains("0ms !important") && headerPatch.contains("0ms !important"),
                "Both report surfaces must use 0ms !important for prefers-reduced-motion.");
        Assert.assertTrue(shaftTheme.contains("env(safe-area-inset-bottom)"),
                "ReportHtmlTheme must reserve env(safe-area-inset-bottom).");
        assertCaliberV21MotionAndDarkLinks(shaftTheme, allureTheme, headerPatch);
        String summaryHtml = HTMLHelper.EXECUTION_SUMMARY.getValue().toLowerCase(Locale.ROOT);
        Assert.assertTrue(summaryHtml.contains("value=\"system\"") && summaryHtml.contains("prefers-color-scheme: dark"),
                "Execution summary report must expose 3-state system/light/dark theme tracking.");
    }

    private static void assertCaliberV21MotionAndDarkLinks(String shaftTheme, String allureTheme, String headerPatch) {
        Assert.assertTrue(shaftTheme.contains("#38bdf8"), "ReportHtmlTheme must use #38BDF8 dark-mode link accent.");
        Assert.assertTrue(allureTheme.contains("#38bdf8"), "Allure theme must use #38BDF8 dark-mode link accent.");
        Assert.assertTrue(shaftTheme.contains("caliberconfirmpulse"), "ReportHtmlTheme must expose ConfirmPulse.");
        Assert.assertTrue(allureTheme.contains("caliberconfirmpulse"), "Allure theme must expose ConfirmPulse.");
        Assert.assertTrue(shaftTheme.contains("caliberopticaliconswap"), "ReportHtmlTheme must expose OpticalIconSwap.");
        Assert.assertTrue(allureTheme.contains("caliberopticaliconswap"), "Allure theme must expose OpticalIconSwap.");
        for (String banned : new String[]{"#c4162a", "#526378", "#484848", "#e11d48"}) {
            Assert.assertFalse(shaftTheme.contains(banned), "ReportHtmlTheme must not contain banned hex " + banned);
            Assert.assertFalse(allureTheme.contains(banned), "Allure theme must not contain banned hex " + banned);
            Assert.assertFalse(headerPatch.contains(banned), "Allure header patch must not contain banned hex " + banned);
        }
    }
}
