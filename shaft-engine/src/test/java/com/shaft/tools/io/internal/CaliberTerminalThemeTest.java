package com.shaft.tools.io.internal;

import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Unit tests for {@link CaliberTerminalTheme} 5-tier adaptive banners, moat geometry, OSC 8 links,
 * DEC-2026 detection, and canonical URL rendering.
 */
public class CaliberTerminalThemeTest {

    @Test(description = "Default 18x20 Caliber moat matrix preserves zero orthogonal vortex-core touches")
    public void defaultMoatMatrixPreservesZeroTouches() {
        String[] matrix = CaliberTerminalTheme.defaultMoatMatrix();
        Assert.assertEquals(matrix.length, 20);
        Assert.assertEquals(CaliberTerminalTheme.countMoatTouches(matrix), 0);
    }

    @Test(description = "5-tier banner router selects expected tier across width, TTY, screen-reader, and NO_COLOR signals")
    public void bannerRouterSelectsExpectedTiers() {
        Assert.assertEquals(CaliberTerminalTheme.selectBannerTier(120, true, true, false, false), 1);
        Assert.assertEquals(CaliberTerminalTheme.selectBannerTier(72, true, true, false, false), 2);
        Assert.assertEquals(CaliberTerminalTheme.selectBannerTier(44, true, true, false, false), 3);
        Assert.assertEquals(CaliberTerminalTheme.selectBannerTier(120, false, true, false, false), 4);
        Assert.assertEquals(CaliberTerminalTheme.selectBannerTier(120, false, false, false, false), 5);
        Assert.assertEquals(CaliberTerminalTheme.selectBannerTier(120, true, true, true, false), 5);
        Assert.assertEquals(CaliberTerminalTheme.selectBannerTier(120, true, true, false, true), 5);
    }

    @Test(description = "Startup and closure banners enforce Space-Separated Title Case, zero magenta, and canonical URLs")
    public void startupAndClosureBannersEnforceCaliberBrandAndUrls() {
        String tier1 = CaliberTerminalTheme.renderStartupBannerForTier("10.1.20270101", 1, true, true);
        Assert.assertTrue(tier1.contains("SHAFT Engine"));
        Assert.assertTrue(tier1.contains("https://docs.automatest.org/"));
        Assert.assertTrue(tier1.contains("https://www.automatest.org/"));
        Assert.assertFalse(tier1.contains("shafthq.github.io"));
        Assert.assertFalse(tier1.contains("\u001b[1;35m"));

        String tier5 = CaliberTerminalTheme.renderStartupBannerForTier("10.1.20270101", 5, false, false);
        Assert.assertFalse(tier5.contains("\u001b"));
        Assert.assertEquals(CaliberTerminalTheme.stripTerminalEscapes(tier1).contains("SHAFT Engine"), true);

        String closure = CaliberTerminalTheme.formatClosureBanner("10.1.20270101", false);
        Assert.assertTrue(closure.contains("https://docs.automatest.org/"));
        Assert.assertFalse(closure.contains("shafthq.github.io"));
        Assert.assertFalse(closure.contains("\u001b[1;35m"));
    }

    @Test(description = "DEC-2026 and tabular case counter helpers behave deterministically")
    public void dec2026AndCaseCounterHelpersBehaveDeterministically() {
        Assert.assertTrue(CaliberTerminalTheme.supportsDec2026("xterm-ghostty", null, null));
        Assert.assertTrue(CaliberTerminalTheme.supportsDec2026("xterm-256color", "ChaosTerminal", null));
        Assert.assertFalse(CaliberTerminalTheme.supportsDec2026("xterm-256color", null, null));
        Assert.assertTrue(CaliberTerminalTheme.supportsDec2026("xterm-256color", null, "1"));
        Assert.assertEquals(CaliberTerminalTheme.formatCaseCounter(3, 12), "03/12");
        Assert.assertEquals(CaliberTerminalTheme.formatCaseCounter(7, 125), "007/125");
    }

    @Test(description = "OSC 8 hyperlinks and escape sanitizer handle interactive and plain fallback modes cleanly")
    public void osc8HyperlinksAndEscapeSanitizerBehaveDeterministically() {
        String osc8 = CaliberTerminalTheme.formatLink("https://docs.automatest.org/", "Docs", true, true);
        Assert.assertTrue(osc8.contains("\u001b]8;;https://docs.automatest.org/\u001b\\Docs\u001b]8;;\u001b\\"));
        Assert.assertEquals(CaliberTerminalTheme.stripTerminalEscapes(osc8), "Docs");

        String plain = CaliberTerminalTheme.formatLink("https://docs.automatest.org/", "Docs", false, false);
        Assert.assertEquals(plain, "https://docs.automatest.org/");

        String framed = CaliberTerminalTheme.DEC_SYNC_START + "\u001b[36;1mSHAFT\u001b[0m" + CaliberTerminalTheme.DEC_SYNC_END;
        Assert.assertEquals(CaliberTerminalTheme.stripTerminalEscapes(framed), "SHAFT");
        Assert.assertEquals(CaliberTerminalTheme.stripTerminalEscapes(null), "");
        Assert.assertTrue(CaliberTerminalTheme.formatLink("https://docs.automatest.org/", null, false, true)
                .contains(CaliberTerminalTheme.ANSI_UNDERLINE));
    }

    @Test(description = "Additional banner tiers, environment probes, and moat edge validation behave deterministically")
    public void additionalTiersAndEnvironmentProbesBehaveDeterministically() {
        Assert.assertTrue(CaliberTerminalTheme.renderStartupBannerForTier(null, 2, true, false).contains("vdev"));
        Assert.assertTrue(CaliberTerminalTheme.renderStartupBannerForTier("10.1", 3, true, false).contains("SHAFT Engine"));
        Assert.assertTrue(CaliberTerminalTheme.renderStartupBannerForTier("10.1", 4, true, false).contains("User Guide"));
        Assert.assertFalse(CaliberTerminalTheme.formatClosureBanner("10.1", true).contains("\u001b"));
        Assert.assertTrue(CaliberTerminalTheme.formatStartupBanner("10.1", true).contains("[SHAFT Engine]"));
        Assert.assertEquals(CaliberTerminalTheme.formatCaseCounter(5, 0), "5");

        Assert.assertTrue(CaliberTerminalTheme.isNoColorEnvironment("1", "xterm-256color"));
        Assert.assertTrue(CaliberTerminalTheme.isNoColorEnvironment(null, "dumb"));
        Assert.assertFalse(CaliberTerminalTheme.isNoColorEnvironment("", "xterm-256color"));
        Assert.assertTrue(CaliberTerminalTheme.isScreenReaderEnabled("true"));
        Assert.assertFalse(CaliberTerminalTheme.isScreenReaderEnabled(null));
        Assert.assertTrue(CaliberTerminalTheme.supportsOsc8(true, false, "Ghostty"));
        Assert.assertFalse(CaliberTerminalTheme.supportsOsc8(false, false, "Ghostty"));
        Assert.assertFalse(CaliberTerminalTheme.supportsOsc8(true, true, "Ghostty"));

        String[] touching = CaliberTerminalTheme.defaultMoatMatrix();
        touching[1] = "..vvvvvvvs.ssssss.".substring(0, 18);
        Assert.assertTrue(CaliberTerminalTheme.countMoatTouches(touching) > 0);
        Assert.assertThrows(IllegalArgumentException.class, () -> CaliberTerminalTheme.countMoatTouches(null));
        String[] badRow = CaliberTerminalTheme.defaultMoatMatrix();
        badRow[0] = "short";
        Assert.assertThrows(IllegalArgumentException.class, () -> CaliberTerminalTheme.countMoatTouches(badRow));
    }

    @Test(description = "Block-aligned Tier 1 emblem and Tier 2 banners preserve uniform left padding with ANSI/OSC-8 escapes")
    public void reportManagerAddSpacingPreservesBlockAlignedEmblemColumns() {
        String tier1 = CaliberTerminalTheme.renderStartupBannerForTier("10.1.20270101", 1, true, true);
        String spaced = CaliberTerminalTheme.formatReportSpacing(tier1, 144, "\n");
        String[] rows = spaced.stripTrailing().split("\\R");
        int emblemStartCol = -1;
        int checkedRows = 0;
        for (String row : rows) {
            if (row.isEmpty()) {
                continue;
            }
            String visible = CaliberTerminalTheme.stripTerminalEscapes(row);
            int idx = visible.indexOf('╭');
            if (idx < 0) {
                idx = visible.indexOf('│');
            }
            if (idx < 0) {
                idx = visible.indexOf('╰');
            }
            Assert.assertTrue(idx >= 0, "Expected emblem box character in row: " + visible);
            if (emblemStartCol < 0) {
                emblemStartCol = idx;
            } else {
                Assert.assertEquals(idx, emblemStartCol, "Emblem rows must share uniform left padding: " + visible);
            }
            checkedRows++;
        }
        Assert.assertEquals(checkedRows, 5);

        String centered = CaliberTerminalTheme.formatReportSpacing(
                CaliberTerminalTheme.ANSI_CALIBER_SAPPHIRE + "Hello" + CaliberTerminalTheme.ANSI_RESET, 21, "\n");
        Assert.assertTrue(centered.contains("        " + CaliberTerminalTheme.ANSI_CALIBER_SAPPHIRE + "Hello"), centered);
    }
}
