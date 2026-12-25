package com.shaft.tools.io.internal;

import com.shaft.driver.SHAFT;
import com.shaft.tools.internal.support.HTMLHelper;
import com.shaft.tools.internal.support.ReportHtmlTheme;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Contract tests for the Caliber Design System v2.0 ({@code caliber-v1}) pure two-tone
 * Deep Navy ({@code #00335C}) + Krypton Sapphire ({@code #005596}) SHAFT brand rollout (#8624).
 */
class CaliberBrandAssetsContractTest {

    private static final List<String> FORBIDDEN_HEXES = List.of(
            "#c4162a",
            "#ff3b4d",
            "#526378",
            "#484848",
            "#06080d",
            "#10141c");

    private static final Pattern EXTERNAL_RESOURCE_TAG = Pattern.compile(
            "<(?:img|script|link)\\b[^>]+(?:src|href)=[\"']https?://",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SVG_PATH_D = Pattern.compile("\\bd=\"([^\"]+)\"");
    private static final Pattern PATH_CMD = Pattern.compile("[A-Za-z]");

    @Test
    void classpathCaliberSvgAndReportPngMatchTwoToneContract() throws Exception {
        String svg;
        try (InputStream in = CaliberBrandAssetsContractTest.class.getResourceAsStream("/images/shaft-symbol.svg")) {
            Assertions.assertNotNull(in, "Bundled /images/shaft-symbol.svg must exist on classpath");
            svg = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertCaliberSvg(svg, "classpath:/images/shaft-symbol.svg");

        byte[] pngBytes;
        try (InputStream in = CaliberBrandAssetsContractTest.class.getResourceAsStream("/images/shaft_report_logo.png")) {
            Assertions.assertNotNull(in, "Bundled /images/shaft_report_logo.png must exist on classpath");
            pngBytes = in.readAllBytes();
        }
        assertCaliberPngPixels(pngBytes, "classpath:/images/shaft_report_logo.png");
    }

    @Test
    void repositoryCaliberSvgsAndRegeneratedPngsEnforcePalettePartition() throws Exception {
        Path imagesDir = Path.of("src/main/resources/images");
        if (!Files.isDirectory(imagesDir)) {
            imagesDir = Path.of("shaft-engine/src/main/resources/images");
        }
        Assertions.assertTrue(Files.isDirectory(imagesDir), "images resource directory must exist");

        for (String svgName : List.of(
                "shaft-symbol.svg",
                "shaft-symbol-light.svg",
                "shaft-symbol-dark.svg",
                "shaft-lockup-light.svg",
                "shaft-lockup-dark.svg")) {
            Path svgPath = imagesDir.resolve(svgName);
            Assertions.assertTrue(Files.isRegularFile(svgPath), "Missing canonical Caliber SVG: " + svgPath);
            assertCaliberSvg(Files.readString(svgPath, StandardCharsets.UTF_8), svgName);
        }

        for (String pngName : List.of(
                "shaft.png",
                "shaft_standard.png",
                "shaft_white.png",
                "shaft_white_bg.png",
                "shaft_white_ramadan.png",
                "shaft_report_logo.png")) {
            Path pngPath = imagesDir.resolve(pngName);
            Assertions.assertTrue(Files.isRegularFile(pngPath), "Missing regenerated Caliber PNG: " + pngPath);
            assertCaliberPngPixels(Files.readAllBytes(pngPath), pngName);
        }
    }

    @Test
    void executionSummaryAndCheckpointReportsEmbedInlineCaliberSvgAndFaviconOffline(@TempDir Path tempDir)
            throws Exception {
        String previousFolder = SHAFT.Properties.paths.executionSummaryReport();
        boolean previousOpen = SHAFT.Properties.reporting.openExecutionSummaryReportAfterExecution();
        try {
            ExecutionSummaryReport.reset();
            SHAFT.Properties.reporting.set().openExecutionSummaryReportAfterExecution(false);
            SHAFT.Properties.paths.set().executionSummaryReport(tempDir.toAbsolutePath() + "/");

            long now = System.currentTimeMillis();
            ExecutionSummaryReport.generateExecutionSummaryReport(1, 0, 0, now - 500L, now);

            Path latestHtml = tempDir.resolve("latest.html");
            Assertions.assertTrue(Files.isRegularFile(latestHtml), "ExecutionSummaryReport must write latest.html");
            String summaryHtml = Files.readString(latestHtml, StandardCharsets.UTF_8);
            assertCaliberReportHtml(summaryHtml, "ExecutionSummaryReport latest.html");
            assertCaliberReportHtml(HTMLHelper.CHECKPOINT_COUNTER.getValue(), "HTMLHelper.CHECKPOINT_COUNTER");
        } finally {
            ExecutionSummaryReport.reset();
            if (previousFolder != null) {
                SHAFT.Properties.paths.set().executionSummaryReport(previousFolder);
            }
            SHAFT.Properties.reporting.set().openExecutionSummaryReportAfterExecution(previousOpen);
        }
    }

    @Test
    void allureThemeAndHeaderPatchEnforceCaliberPaletteWithZeroExternalImageFetches(@TempDir Path tempDir)
            throws Exception {
        Path reportDir = tempDir.resolve("allure-report");
        Files.createDirectories(reportDir);
        Path index = reportDir.resolve("index.html");
        String fixtureHtml = String.join(System.lineSeparator(),
                "<!DOCTYPE html>",
                "<html>",
                "<head></head>",
                "<body>",
                "<div id=\"app\"></div>",
                "</body>",
                "</html>");
        Files.writeString(index, fixtureHtml, StandardCharsets.UTF_8);

        AllureManagerThemePatches.patchGeneratedAllureReportIndex(reportDir);
        String patched = Files.readString(index, StandardCharsets.UTF_8);
        String lower = patched.toLowerCase(Locale.ROOT);

        Assertions.assertTrue(lower.contains("#00335c"), "Patched Allure HTML must include #00335C");
        Assertions.assertTrue(lower.contains("#005596"), "Patched Allure HTML must include #005596");
        Assertions.assertTrue(lower.contains("src=\"data:image/png;base64,"), "Header brand logo must be inline data URI");
        Assertions.assertFalse(lower.contains("filter: brightness(0) invert(1)"),
                "Dark theme must preserve #FFFFFF-plated Caliber tile without destructive invert filter");
        assertNoForbiddenHexes(lower, "Patched Allure index.html");
        Assertions.assertFalse(EXTERNAL_RESOURCE_TAG.matcher(patched).find(),
                "Patched Allure index.html must perform 0 external http(s) resource fetches");
    }

    private static void assertCaliberReportHtml(String html, String label) {
        String lower = html.toLowerCase(Locale.ROOT);
        Assertions.assertTrue(lower.contains("data-geometry=\"caliber-v1\""), label + " must embed caliber-v1 SVG");
        Assertions.assertTrue(lower.contains("data-product=\"shaft\""), label + " must embed shaft product mark");
        Assertions.assertTrue(lower.contains("#00335c"), label + " must include Deep Navy #00335C");
        Assertions.assertTrue(lower.contains("#005596"), label + " must include Krypton Sapphire #005596");
        Assertions.assertTrue(html.contains(ReportHtmlTheme.caliberFaviconDataUri()),
                label + " must embed inline 32x32 rx=7.5 Caliber SVG favicon");
        Assertions.assertTrue(html.contains(ReportHtmlTheme.caliberMarkSvg()),
                label + " must embed inline Caliber SHAFT SVG mark");
        assertNoForbiddenHexes(lower, label);
        Assertions.assertFalse(EXTERNAL_RESOURCE_TAG.matcher(html).find(),
                label + " must perform 0 external http(s) image/script/stylesheet fetches");
    }

    private static void assertCaliberSvg(String svg, String label) {
        String lower = svg.toLowerCase(Locale.ROOT);
        Assertions.assertTrue(lower.contains("data-geometry=\"caliber-v1\""), label + " missing data-geometry=caliber-v1");
        Assertions.assertTrue(lower.contains("data-product=\"shaft\""), label + " missing data-product=shaft");
        Assertions.assertTrue(lower.contains("#00335c"), label + " missing Deep Navy #00335C");
        Assertions.assertTrue(lower.contains("#005596"), label + " missing Krypton Sapphire #005596");
        Assertions.assertTrue(lower.contains("#ffffff"), label + " missing Calm Canvas #FFFFFF");
        Assertions.assertFalse(lower.replace("http://www.w3.org/2000/svg", "").contains("http://"),
                label + " must not reference external http:// URIs");
        Assertions.assertFalse(lower.contains("https://"), label + " must not reference external https:// URIs");
        assertNoForbiddenHexes(lower, label);

        Matcher pathMatcher = SVG_PATH_D.matcher(svg);
        int pathCount = 0;
        while (pathMatcher.find()) {
            pathCount++;
            Matcher cmdMatcher = PATH_CMD.matcher(pathMatcher.group(1));
            while (cmdMatcher.find()) {
                String cmd = cmdMatcher.group();
                Assertions.assertTrue("MLHVZ".contains(cmd),
                        label + " path uses non-MLHVZ command: " + cmd);
            }
        }
        Assertions.assertTrue(pathCount >= 3, label + " must contain the 3 canonical Caliber paths");
    }

    private static void assertCaliberPngPixels(byte[] pngBytes, String label) throws Exception {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(pngBytes));
        Assertions.assertNotNull(image, label + " must decode as a valid PNG image");
        Assertions.assertTrue(image.getWidth() >= 512 && image.getHeight() >= 512,
                label + " must be high-DPI (>=512px): " + image.getWidth() + "x" + image.getHeight());

        boolean sawNavy = false;
        boolean sawSapphire = false;
        boolean sawWhite = false;
        int legacyCharcoalPixels = 0;
        int garnetPixels = 0;

        for (int y = 0; y < image.getHeight(); y += 2) {
            for (int x = 0; x < image.getWidth(); x += 2) {
                int argb = image.getRGB(x, y);
                int a = (argb >>> 24) & 0xFF;
                if (a < 240) {
                    continue;
                }
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                if (isNear(r, g, b, 0x00, 0x33, 0x5C)) {
                    sawNavy = true;
                } else if (isNear(r, g, b, 0x00, 0x55, 0x96)) {
                    sawSapphire = true;
                } else if (isNear(r, g, b, 0xFF, 0xFF, 0xFF)) {
                    sawWhite = true;
                } else if (isNear(r, g, b, 0x48, 0x48, 0x48)) {
                    legacyCharcoalPixels++;
                } else if (isNear(r, g, b, 0xC4, 0x16, 0x2A)) {
                    garnetPixels++;
                }
            }
        }

        Assertions.assertTrue(sawNavy, label + " must contain Deep Navy (#00335C) pixels");
        Assertions.assertTrue(sawSapphire, label + " must contain Krypton Sapphire (#005596) pixels");
        Assertions.assertTrue(sawWhite, label + " must contain Calm Canvas (#FFFFFF) pixels");
        Assertions.assertEquals(0, legacyCharcoalPixels, label + " must contain 0 legacy #484848 pixels");
        Assertions.assertEquals(0, garnetPixels, label + " must contain 0 Cyber Garnet #C4162A pixels");
    }

    private static boolean isNear(int r, int g, int b, int tr, int tg, int tb) {
        return Math.abs(r - tr) <= 4 && Math.abs(g - tg) <= 4 && Math.abs(b - tb) <= 4;
    }

    private static void assertNoForbiddenHexes(String lowerContent, String label) {
        for (String hex : FORBIDDEN_HEXES) {
            Assertions.assertFalse(lowerContent.contains(hex), label + " must not contain forbidden hex " + hex);
        }
    }
}
