package com.shaft.mcp.design;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AstryxDesignSystemContractOracleTest {

    @Test
    void mechanicalKebabCatchesSilentRunTogetherSelectorsAndAcronyms() {
        var miss = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "astryx", "ProgressBar", null, "astryx-progressbar");
        assertFalse(miss.valid());
        assertEquals("astryx-progress-bar", miss.expectedSelector());
        assertEquals("SILENT_RUN_TOGETHER_COMPOUND_TARGET", miss.code());

        var ok = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "caliber", "CodeBlock", "title", ".caliber-code-block-title");
        assertTrue(ok.valid());
        assertEquals("OK", ok.code());

        var mismatch = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "caliber", "CodeBlock", " ", "caliber-other");
        assertFalse(mismatch.valid());
        assertEquals("THEME_TARGET_MISMATCH", mismatch.code());

        var partRunTogether = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "astryx", "Card", "HeaderTitle", "astryx-card-headertitle");
        assertFalse(partRunTogether.valid());
        assertEquals("astryx-card-header-title", partRunTogether.expectedSelector());
        assertEquals("SILENT_RUN_TOGETHER_COMPOUND_TARGET", partRunTogether.code());

        var mixedComp = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "astryx", "ProgressBar", "HeaderTitle", "astryx-progressbar-header-title");
        assertEquals("SILENT_RUN_TOGETHER_COMPOUND_TARGET", mixedComp.code());

        var mixedPart = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "astryx", "ProgressBar", "HeaderTitle", "astryx-progress-bar-headertitle");
        assertEquals("SILENT_RUN_TOGETHER_COMPOUND_TARGET", mixedPart.code());

        var sepRunTogether = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "astryx", "Progress_Bar", null, "astryx-progressbar");
        assertEquals("SILENT_RUN_TOGETHER_COMPOUND_TARGET", sepRunTogether.code());

        assertEquals("xml-http-request", AstryxDesignSystemContractOracle.toMechanicalKebab("XMLHttpRequest"));
        assertEquals("grid2-column", AstryxDesignSystemContractOracle.toMechanicalKebab("Grid2Column_"));
        assertThrows(IllegalArgumentException.class, () -> AstryxDesignSystemContractOracle.toMechanicalKebab("  "));
        assertThrows(IllegalArgumentException.class, () -> AstryxDesignSystemContractOracle.toMechanicalKebab("---"));
    }

    @Test
    void pluralContainerAndSharedPrimitiveMappingsMatchContract() {
        var tab = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "caliber", "TabList", null, "caliber-tab");
        assertTrue(tab.valid());

        var ind = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "caliber", "Indicator", null, "caliber-checkbox-indicator");
        assertTrue(ind.valid());

        var tabMiss = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "caliber", "TabList", null, "caliber-tablist");
        assertFalse(tabMiss.valid());
        assertEquals("THEME_TARGET_MISMATCH", tabMiss.code());

        var indMiss = AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "caliber", "Indicator", null, "caliber-indicator");
        assertFalse(indMiss.valid());
        assertEquals("THEME_TARGET_MISMATCH", indMiss.code());

        assertTrue(AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "caliber", "BreadcrumbList", null, "caliber-breadcrumb").valid());
        assertTrue(AstryxDesignSystemContractOracle.verifyThemeTargetSelector(
                "caliber", "RadioGroup", null, "caliber-radio").valid());
    }

    @Test
    void dualThemeAndTemplateHydrationCatchesBlankMountsAndGothicDarkOnly() {
        var blank = AstryxDesignSystemContractOracle.auditDualThemeAndTemplateHydration(
                "dashboard-shell", 0, "#181D27", "#FFFFFF", "#FFFFFF", "#0F172A", true, false);
        assertFalse(blank.valid());
        assertTrue(blank.errors().contains("BLANK_TEMPLATE_HYDRATION_FAILURE:dashboard-shell"));
        assertFalse(blank.errors().contains("MISSING_LIGHT_THEME_PARITY"));
        assertTrue(blank.errors().contains("MISSING_DARK_THEME_PARITY"));

        var noLight = AstryxDesignSystemContractOracle.auditDualThemeAndTemplateHydration(
                "dark-only", 3, "#181D27", "#FFFFFF", "#FFFFFF", "#0F172A", false, true);
        assertTrue(noLight.errors().contains("MISSING_LIGHT_THEME_PARITY"));

        var caliberAaa = AstryxDesignSystemContractOracle.auditDualThemeAndTemplateHydration(
                "caliber-overview", 12, "#181D27", "#FFFFFF", "#FFFFFF", "#0F172A", true, true);
        assertTrue(caliberAaa.valid());
        assertTrue(caliberAaa.passesAaa());
        assertTrue(caliberAaa.lightContrast() > 16.0);
    }

    @Test
    void containerBleedAndRtlLogicalPropsRejectPhysicalDirectionsDeterministically() {
        var errs = AstryxDesignSystemContractOracle.auditContainerBleedAndRtlLogicalProps(
                Map.of(
                        "--container-padding-inline-start", "16px",
                        "--container-padding-inline-end", "px"),
                List.of("leftIcon", "paddingRight", "padding-left", "border-right", "startIcon", "copyright", " ", "---"));
        assertEquals(List.of(
                "MISSING_BLEED_VAR:--container-padding-inline-end",
                "MISSING_BLEED_VAR:--container-padding-block-start",
                "MISSING_BLEED_VAR:--container-padding-block-end",
                "PHYSICAL_DIRECTIONAL_PROP:leftIcon",
                "PHYSICAL_DIRECTIONAL_PROP:paddingRight",
                "PHYSICAL_DIRECTIONAL_PROP:padding-left",
                "PHYSICAL_DIRECTIONAL_PROP:border-right"), errs);

        var clean = AstryxDesignSystemContractOracle.auditContainerBleedAndRtlLogicalProps(
                Map.of(
                        "--container-padding-inline-start", "16px",
                        "--container-padding-inline-end", "16.5px",
                        "--container-padding-block-start", "12px",
                        "--container-padding-block-end", "0px"),
                List.of("startIcon", "endIcon", "inlineAlign", "borderColor"));
        assertEquals(List.of(), clean);
    }

    @Test
    void componentApiAndAriaOracleBlocksOnOpenChangeOnButton() {
        var bad = AstryxDesignSystemContractOracle.auditComponentApiAndAriaConventions(
                "Button", false,
                List.of("disabled", "isolated", "hash", "allowance", "defaults", "is", "has", "allow", "default", "isopen"),
                List.of("onOpenChange"), true, false);
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:disabled"));
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:isolated"));
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:hash"));
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:allowance"));
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:defaults"));
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:is"));
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:has"));
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:allow"));
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:default"));
        assertTrue(bad.contains("UNPREFIXED_BOOLEAN_PROP:isopen"));
        assertTrue(bad.contains("FORBIDDEN_ON_OPEN_CHANGE_ON_NON_LAYER:Button"));
        assertTrue(bad.contains("INTERACTIVE_MISSING_ACCESSIBLE_LABEL:Button"));
        assertThrows(UnsupportedOperationException.class, () -> bad.add("x"));

        var forcedOverlayButton = AstryxDesignSystemContractOracle.auditComponentApiAndAriaConventions(
                "Button", true, List.of("allowFocus", "defaultPressed"), List.of("onOpenChange"), false, false);
        assertEquals(List.of("FORBIDDEN_ON_OPEN_CHANGE_ON_NON_LAYER:Button"), forcedOverlayButton);

        var dialogOk = AstryxDesignSystemContractOracle.auditComponentApiAndAriaConventions(
                "Dialog", true, List.of("isOpen", "hasCloseButton"), List.of("onOpenChange", "onDismiss"), true, true);
        assertEquals(List.of(), dialogOk);
    }

    @Test
    void contrastRatioRejectsLowContrastAndInvalidHexColors() {
        var lowLight = AstryxDesignSystemContractOracle.auditDualThemeAndTemplateHydration(
                "low-light", 4, "#777777", "#888888", "#FFFFFF", "#0F172A", true, true);
        assertFalse(lowLight.passesAa());
        assertTrue(lowLight.errors().contains("WCAG_22_AA_CONTRAST_FAILURE"));

        var lowDark = AstryxDesignSystemContractOracle.auditDualThemeAndTemplateHydration(
                "low-dark", 4, "#181D27", "#FFFFFF", "#777777", "#888888", true, true);
        assertFalse(lowDark.passesAa());
        assertFalse(lowDark.passesAaa());

        var aaOnly = AstryxDesignSystemContractOracle.auditDualThemeAndTemplateHydration(
                "aa-only", 4, "#666666", "#FFFFFF", "#FFFFFF", "#0F172A", true, true);
        assertTrue(aaOnly.passesAa());
        assertFalse(aaOnly.passesAaa());

        assertThrows(IllegalArgumentException.class, () -> AstryxDesignSystemContractOracle.relativeLuminance("#FFF"));
        assertThrows(IllegalArgumentException.class, () -> AstryxDesignSystemContractOracle.relativeLuminance("#+10000"));
        assertEquals(0.0, AstryxDesignSystemContractOracle.relativeLuminance("000000"));
        assertEquals(1.0, AstryxDesignSystemContractOracle.relativeLuminance("#FFFFFF"), 1e-9);
    }
}
