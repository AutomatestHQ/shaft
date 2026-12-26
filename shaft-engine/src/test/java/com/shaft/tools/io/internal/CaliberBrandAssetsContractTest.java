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
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Contract tests for the Caliber Design System v2.0 ({@code caliber-v1}) pure two-tone
 * Deep Navy ({@code #00335C}) + Krypton Sapphire ({@code #005596}) SHAFT brand rollout (#8624).
 */
class CaliberBrandAssetsContractTest {

    private static final String CANONICAL_SHAFT_SYMBOL_SHA256 =
            "ee937ab59c15bec03b13e5f20cebc45619f4d35e4834896f54218c0ab1a60fbf";

    private static final List<String> CANONICAL_CALIBER_PATHS = List.of(
            "M 288 256 L 368 176 H 748 L 840 268 V 356 H 696 V 316 H 392 Z",
            "M 736 768 L 656 848 H 276 L 184 756 V 668 H 328 V 708 H 632 Z",
            "M 184 352 L 256 280 L 840 618 V 672 L 768 744 L 184 406 Z");

    private static final List<String> FORBIDDEN_HEXES = List.of(
            "#c4162a",
            "#526378",
            "#06080d",
            "#10141c",
            "#161c28",
            "#f2f7ff",
            "#ff3b4d",
            "#2f7dff",
            "#61d4ff",
            "#1b5fd6",
            "#0a6fbf",
            "#0060a8",
            "#006ec0",
            "#0162ab",
            "#00e5ff",
            "#474747",
            "#484848",
            "#083344",
            "#06b6d4",
            "#0b1220",
            "#07111f",
            "#102a31",
            "#00263f",
            "#af0505",
            "#ffb547",
            "#ffc46b",
            "#7fd8c4",
            "#4cc2ff",
            "#8cc8ff",
            "#7cc4fa",
            "#f5fdff",
            "#dff5f4",
            "#0ea5e9",
            "#14b8a6",
            "#00447a",
            "#b3dcff",
            "#d9eeff");

    private static final List<int[]> FORBIDDEN_RGB = List.of(
            new int[]{0x48, 0x48, 0x48}, // legacy monochrome charcoal
            new int[]{0xC4, 0x16, 0x2A}, // Cyber Garnet (Chaos-only)
            new int[]{0xFF, 0x3B, 0x4D}, // legacy red
            new int[]{0x52, 0x63, 0x78}, // Anodized Titanium (Chaos-only)
            new int[]{0x06, 0x08, 0x0D}, // legacy Quantum Mandate dark
            new int[]{0x10, 0x14, 0x1C}); // legacy Quantum Mandate slate

    private static final Map<String, int[]> EXPECTED_PNG_DIMENSIONS = Map.of(
            "shaft.png", new int[]{1024, 1024},
            "shaft_standard.png", new int[]{1024, 1024},
            "shaft_white.png", new int[]{1024, 1024},
            "shaft_white_bg.png", new int[]{1024, 1024},
            "shaft_white_ramadan.png", new int[]{1200, 512},
            "shaft_report_logo.png", new int[]{512, 512});

    private static final Pattern EXTERNAL_RESOURCE_TAG = Pattern.compile(
            "<(?:img|script|link)\\b[^>]+(?:src|href)=[\"']https?://",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SVG_PATH_D = Pattern.compile("\\bd=\"([^\"]+)\"");
    private static final Pattern PATH_CMD = Pattern.compile("[A-Za-z]");

    @Test
    void classpathCaliberSvgAndReportPngMatchTwoToneContract() throws Exception {
        byte[] svgBytes;
        try (InputStream in = CaliberBrandAssetsContractTest.class.getResourceAsStream("/images/shaft-symbol.svg")) {
            Assertions.assertNotNull(in, "Bundled /images/shaft-symbol.svg must exist on classpath");
            svgBytes = in.readAllBytes();
        }
        Assertions.assertEquals(CANONICAL_SHAFT_SYMBOL_SHA256, sha256Hex(svgBytes),
                "classpath:/images/shaft-symbol.svg must match canonical Caliber v2.0 SHA-256");
        assertCaliberSvg(new String(svgBytes, StandardCharsets.UTF_8), "classpath:/images/shaft-symbol.svg");
        assertCaliberSvg(ReportHtmlTheme.caliberMarkSvg(), "ReportHtmlTheme.caliberMarkSvg()");

        byte[] pngBytes;
        try (InputStream in = CaliberBrandAssetsContractTest.class.getResourceAsStream("/images/shaft_report_logo.png")) {
            Assertions.assertNotNull(in, "Bundled /images/shaft_report_logo.png must exist on classpath");
            pngBytes = in.readAllBytes();
        }
        assertCaliberPngPixels(pngBytes, 512, 512, "classpath:/images/shaft_report_logo.png");
    }

    @Test
    void repositoryCaliberSvgsAndRegeneratedPngsEnforcePalettePartition() throws Exception {
        Path imagesDir = resolveShaftEngineRoot().resolve("src/main/resources/images");
        Assertions.assertTrue(Files.isDirectory(imagesDir), "images resource directory must exist");

        for (String svgName : List.of(
                "shaft-symbol.svg",
                "shaft-symbol-light.svg",
                "shaft-symbol-dark.svg",
                "shaft-lockup-light.svg",
                "shaft-lockup-dark.svg")) {
            Path svgPath = imagesDir.resolve(svgName);
            Assertions.assertTrue(Files.isRegularFile(svgPath), "Missing canonical Caliber SVG: " + svgPath);
            byte[] raw = Files.readAllBytes(svgPath);
            if ("shaft-symbol.svg".equals(svgName)) {
                Assertions.assertEquals(CANONICAL_SHAFT_SYMBOL_SHA256, sha256Hex(raw),
                        "shaft-symbol.svg must match canonical Caliber v2.0 SHA-256");
            }
            assertCaliberSvg(new String(raw, StandardCharsets.UTF_8), svgName);
            if ("shaft-lockup-dark.svg".equals(svgName)) {
                String darkLockup = new String(raw, StandardCharsets.UTF_8);
                Assertions.assertFalse(
                        Pattern.compile("<text[^>]*fill=\"#005596\"", Pattern.CASE_INSENSITIVE).matcher(darkLockup).find(),
                        "shaft-lockup-dark.svg text must not use low-contrast #005596 on #0F172A");
                Assertions.assertTrue(
                        Pattern.compile("<text[^>]*fill=\"#CBD5E1\"[^>]*>\\s*TEST AUTOMATION ENGINE\\s*</text>",
                                Pattern.CASE_INSENSITIVE).matcher(darkLockup).find(),
                        "shaft-lockup-dark.svg subtitle must use AAA #CBD5E1 on #0F172A");
            }
        }

        for (Map.Entry<String, int[]> entry : EXPECTED_PNG_DIMENSIONS.entrySet()) {
            String pngName = entry.getKey();
            int[] dims = entry.getValue();
            Path pngPath = imagesDir.resolve(pngName);
            Assertions.assertTrue(Files.isRegularFile(pngPath), "Missing regenerated Caliber PNG: " + pngPath);
            assertCaliberPngPixels(Files.readAllBytes(pngPath), dims[0], dims[1], pngName);
        }
    }

    @Test
    void reportThemeJavadocCssAndTraceViewerMeetCaliberContrastContracts() throws Exception {
        String themeCss = ReportHtmlTheme.style().toLowerCase(Locale.ROOT);
        Assertions.assertTrue(themeCss.contains("color: #00335c;"),
                ".brand-mark must retain high-contrast Deep Navy text color for letter-badge callers");
        Assertions.assertTrue(themeCss.contains("--shaft-pass: #68d391;"),
                "Dark theme must override --shaft-pass for WCAG AA contrast on #0F172A");
        Assertions.assertTrue(themeCss.contains("--shaft-warn: #f6e05e;"),
                "Dark theme must override --shaft-warn for WCAG AA contrast on #0F172A");
        Assertions.assertTrue(themeCss.contains("--shaft-fail: #feb2b2;"),
                "Dark theme must override --shaft-fail for WCAG AA contrast on #0F172A");
        Assertions.assertTrue(themeCss.contains("--shaft-surface: #162033;"),
                "Dark theme must use obsidian elevated card surface #162033 (never #00335C slab)");
        assertNoForbiddenHexes(themeCss, "ReportHtmlTheme.style()");

        Path engineRoot = resolveShaftEngineRoot();
        Path repoRoot = engineRoot.toAbsolutePath().normalize().getParent();
        String javadocCss = Files.readString(
                engineRoot.resolve("src/main/javadoc/resources/caliber-javadoc.css"), StandardCharsets.UTF_8);
        Assertions.assertTrue(javadocCss.contains(".top-nav a:hover"), "caliber-javadoc.css must style .top-nav a:hover");
        Assertions.assertTrue(javadocCss.contains("#CBD5E1"), "caliber-javadoc.css top-nav hover must use #CBD5E1");
        Assertions.assertTrue(javadocCss.contains("--table-header-color:"), "caliber-javadoc.css must set JDK 25 --table-header-color");
        assertNoForbiddenHexes(javadocCss.toLowerCase(Locale.ROOT), "caliber-javadoc.css");

        String viewerCss = Files.readString(
                engineRoot.resolve("src/main/resources/META-INF/shaft/trace-viewer/viewer.css"), StandardCharsets.UTF_8)
                .toLowerCase(Locale.ROOT);
        Assertions.assertTrue(viewerCss.contains("--shaft-primary:#005596"), "viewer.css must use Caliber #005596");
        Assertions.assertTrue(viewerCss.contains("--shaft-deep:#00335c"), "viewer.css must use Caliber #00335C");
        Assertions.assertTrue(viewerCss.contains("--shaft-surface:#162033"), "viewer.css dark theme must use #162033");
        assertNoForbiddenHexes(viewerCss, "viewer.css");

        String log4jJava = Files.readString(
                engineRoot.resolve("src/main/java/com/shaft/properties/internal/Log4j.java"), StandardCharsets.UTF_8)
                .toLowerCase(Locale.ROOT);
        Assertions.assertTrue(log4jJava.contains("fg_#005596"), "Log4j.java must use #005596");
        assertNoForbiddenHexes(log4jJava, "Log4j.java");

        if (repoRoot != null) {
            Path javadocIndexScript = repoRoot.resolve("scripts/ci/assemble_javadocs.py");
            if (Files.isRegularFile(javadocIndexScript)) {
                String scriptText = Files.readString(javadocIndexScript, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                Assertions.assertFalse(scriptText.contains("li{background:#00335c"),
                        "assemble_javadocs.py dark mode must not use #00335C card slabs");
                Assertions.assertTrue(scriptText.contains("header{background:#0f172a"),
                        "assemble_javadocs.py dark mode must override header to obsidian #0F172A");
                assertNoForbiddenHexes(scriptText, "assemble_javadocs.py");
            }
            Path recorderJs = repoRoot.resolve("shaft-capture/src/main/resources/browser/shaft-capture-recorder.js");
            if (Files.isRegularFile(recorderJs)) {
                assertNoForbiddenHexes(
                        Files.readString(recorderJs, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT),
                        "shaft-capture-recorder.js");
            }
            Path inspectorProxy = repoRoot.resolve("shaft-mcp/src/main/java/com/shaft/mcp/McpAppiumInspectorProxy.java");
            if (Files.isRegularFile(inspectorProxy)) {
                assertNoForbiddenHexes(
                        Files.readString(inspectorProxy, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT),
                        "McpAppiumInspectorProxy.java");
            }
            for (String module : List.of("shaft-engine", "shaft-capture", "shaft-capture-proxy", "shaft-cli")) {
                Path log4jProps = repoRoot.resolve(module + "/src/main/resources/properties/default/log4j2.properties");
                Assertions.assertTrue(Files.isRegularFile(log4jProps),
                        "Missing default/log4j2.properties in " + module + ": " + log4jProps);
                String content = Files.readString(log4jProps, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                Assertions.assertTrue(content.contains("fg_#005596"),
                        module + " default/log4j2.properties must use Caliber fg_#005596");
                assertNoForbiddenHexes(content, module + " default/log4j2.properties");
            }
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
        Assertions.assertFalse(lower.contains("rgba(16, 42, 49"),
                "Patched Allure header bar must not carry legacy teal rgba(16, 42, 49)");
        assertNoForbiddenHexes(lower, "Patched Allure index.html");
        Assertions.assertFalse(EXTERNAL_RESOURCE_TAG.matcher(patched).find(),
                "Patched Allure index.html must perform 0 external http(s) resource fetches");
    }

    private static Path resolveShaftEngineRoot() {
        Path direct = Path.of("src/main/resources/images");
        return Files.isDirectory(direct) ? Path.of(".") : Path.of("shaft-engine");
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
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

        for (String canonicalPath : CANONICAL_CALIBER_PATHS) {
            Assertions.assertTrue(svg.contains("d=\"" + canonicalPath + "\""),
                    label + " missing canonical caliber-v1 path: " + canonicalPath);
        }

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
        Assertions.assertEquals(3, pathCount, label + " must contain exactly the 3 canonical Caliber paths");
    }

    private static void assertCaliberPngPixels(byte[] pngBytes, int expectedWidth, int expectedHeight, String label)
            throws Exception {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(pngBytes));
        Assertions.assertNotNull(image, label + " must decode as a valid PNG image");
        Assertions.assertEquals(expectedWidth, image.getWidth(), label + " width mismatch");
        Assertions.assertEquals(expectedHeight, image.getHeight(), label + " height mismatch");

        boolean sawNavy = false;
        boolean sawSapphire = false;
        boolean sawWhite = false;
        int forbiddenPixels = 0;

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
                } else if (isForbiddenRgb(r, g, b)) {
                    forbiddenPixels++;
                }
            }
        }

        Assertions.assertTrue(sawNavy, label + " must contain Deep Navy (#00335C) pixels");
        Assertions.assertTrue(sawSapphire, label + " must contain Krypton Sapphire (#005596) pixels");
        Assertions.assertTrue(sawWhite, label + " must contain Calm Canvas (#FFFFFF) pixels");
        Assertions.assertEquals(0, forbiddenPixels,
                label + " must contain 0 forbidden legacy/Chaos palette pixels");
    }

    private static boolean isForbiddenRgb(int r, int g, int b) {
        for (int[] target : FORBIDDEN_RGB) {
            if (isNear(r, g, b, target[0], target[1], target[2])) {
                return true;
            }
        }
        return false;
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
