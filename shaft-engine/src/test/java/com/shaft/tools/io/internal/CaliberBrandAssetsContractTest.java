package com.shaft.tools.io.internal;

import com.shaft.driver.SHAFT;
import com.shaft.tools.internal.support.HTMLHelper;
import com.shaft.tools.internal.support.ReportHtmlTheme;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Contract tests for the Caliber Design System v2.0 ({@code caliber-v1}) pure two-tone
 * Deep Navy ({@code #00335C}) + Krypton Sapphire ({@code #005596}) SHAFT brand rollout (#8624).
 */
class CaliberBrandAssetsContractTest {

    private static final String CANONICAL_SHAFT_SYMBOL_SHA256 =
            "ee937ab59c15bec03b13e5f20cebc45619f4d35e4834896f54218c0ab1a60fbf";

    private static final Map<String, String> VERIFIED_CALIBER_DUO_WOFF2_SHA256 = Map.of(
            "CaliberDisplay-Bold.woff2", "d3b3cecc85144a915fd491552df144804591939157b4354d8febcc92c3b3ce31",
            "CaliberDisplay-SemiBold.woff2", "83b6920ba5acbdad10f682b60ff8e4a8c27f4c7cea34f96962f5195db43547ec",
            "CaliberText-Medium.woff2", "17bac170c7a0a3197c4520844452e5ae56e72536401a2b5cd0e386385f67b350",
            "CaliberText-Regular.woff2", "6f0f5df375a4bb02c858ca0442a0f302f4a0cb47788824372b03003c928bdbe5");

    private static final Map<String, Integer> VERIFIED_CALIBER_DUO_WOFF2_BYTES = Map.of(
            "CaliberDisplay-Bold.woff2", 3504,
            "CaliberDisplay-SemiBold.woff2", 3480,
            "CaliberText-Medium.woff2", 3952,
            "CaliberText-Regular.woff2", 4832);

    private static final Map<String, String> VERIFIED_CALIBER_DUO_TTF_SHA256 = Map.of(
            "CaliberDisplay-Bold.ttf", "d2bb192e105cab655f994dc8d05ffd6c05692679c4cf8ea3a56c7c1ff9d10103",
            "CaliberDisplay-SemiBold.ttf", "c7505163ccbb416bfc1d366fe00483146a7d4f8127d4315f1409f775fc848871",
            "CaliberText-Medium.ttf", "e6764964dd36e892f7decf14a3fcdc3b09761014796e950bb8c7bd76226e63d6",
            "CaliberText-Regular.ttf", "a090ddf5f2051a67bf31ba1a3b27a580e80c64980e3b3d00f3855a20ad346891");

    private static final Map<String, Integer> VERIFIED_CALIBER_DUO_TTF_BYTES = Map.of(
            "CaliberDisplay-Bold.ttf", 8076,
            "CaliberDisplay-SemiBold.ttf", 8152,
            "CaliberText-Medium.ttf", 9404,
            "CaliberText-Regular.ttf", 10464);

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
            "#e11d48",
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
                "shaft-symbol-dark.svg")) {
            Path svgPath = imagesDir.resolve(svgName);
            Assertions.assertTrue(Files.isRegularFile(svgPath), "Missing canonical Caliber SVG: " + svgPath);
            byte[] raw = Files.readAllBytes(svgPath);
            if ("shaft-symbol.svg".equals(svgName)) {
                Assertions.assertEquals(CANONICAL_SHAFT_SYMBOL_SHA256, sha256Hex(raw),
                        "shaft-symbol.svg must match canonical Caliber v2.0 SHA-256");
            }
            assertCaliberSvg(new String(raw, StandardCharsets.UTF_8), svgName);
        }

        for (String lockupName : List.of("shaft-lockup-light.svg", "shaft-lockup-dark.svg")) {
            Path lockupPath = imagesDir.resolve(lockupName);
            Assertions.assertTrue(Files.isRegularFile(lockupPath), "Missing canonical Caliber lockup SVG: " + lockupPath);
            assertCaliberLockupSvg(Files.readString(lockupPath, StandardCharsets.UTF_8), lockupName);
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
        Assertions.assertTrue(themeCss.contains("--caliber-font-display:"),
                "ReportHtmlTheme must declare --caliber-font-display token");
        Assertions.assertTrue(themeCss.contains("--caliber-font-text:"),
                "ReportHtmlTheme must declare --caliber-font-text token");
        Assertions.assertTrue(themeCss.contains("--shaft-bg: #f8fafc;"),
                "ReportHtmlTheme light canvas must use #F8FAFC");
        Assertions.assertTrue(themeCss.contains("--shaft-control-border: #64748b;"),
                "ReportHtmlTheme must declare SC 1.4.11 control border #64748B");
        Assertions.assertTrue(themeCss.contains("100svh") && !themeCss.contains("100vh"),
                "ReportHtmlTheme must use 100svh with zero bare 100vh");
        Assertions.assertTrue(themeCss.contains("tabular-nums slashed-zero"),
                "ReportHtmlTheme must format numeric metrics with tabular-nums slashed-zero");
        Assertions.assertTrue(themeCss.contains(":focus-visible"),
                "ReportHtmlTheme must declare :focus-visible outlines");
        Assertions.assertTrue(themeCss.contains("0ms !important"),
                "ReportHtmlTheme must clamp reduced-motion durations to 0ms !important");
        Assertions.assertTrue(themeCss.contains("env(safe-area-inset-bottom)"),
                "ReportHtmlTheme must reserve env(safe-area-inset-bottom)");
        Assertions.assertTrue(themeCss.contains("'ibm plex sans'") && themeCss.contains("'ibm plex mono'"),
                "ReportHtmlTheme must include Caliber v2.1 IBM Plex Sans / IBM Plex Mono fallback stacks");
        assertCaliberV21ThemeTypographyAndRtl(themeCss);
        assertNoForbiddenHexes(themeCss, "ReportHtmlTheme.style()");

        Path engineRoot = resolveShaftEngineRoot();
        Path repoRoot = engineRoot.toAbsolutePath().normalize().getParent();
        String javadocCss = Files.readString(
                engineRoot.resolve("src/main/javadoc/resources/caliber-javadoc.css"), StandardCharsets.UTF_8);
        Assertions.assertTrue(javadocCss.contains(".top-nav a:hover"), "caliber-javadoc.css must style .top-nav a:hover");
        Assertions.assertTrue(javadocCss.contains("#CBD5E1"), "caliber-javadoc.css top-nav hover must use #CBD5E1");
        Assertions.assertTrue(javadocCss.contains("--table-header-color:"), "caliber-javadoc.css must set JDK 25 --table-header-color");
        Assertions.assertTrue(javadocCss.contains("--caliber-font-display:"), "caliber-javadoc.css must declare --caliber-font-display");
        Assertions.assertFalse(javadocCss.toLowerCase(Locale.ROOT).contains("ibm plex"), "caliber-javadoc.css must not use retired IBM Plex");
        assertNoForbiddenHexes(javadocCss.toLowerCase(Locale.ROOT), "caliber-javadoc.css");

        String viewerCss = Files.readString(
                engineRoot.resolve("src/main/resources/META-INF/shaft/trace-viewer/viewer.css"), StandardCharsets.UTF_8)
                .toLowerCase(Locale.ROOT);
        Assertions.assertTrue(viewerCss.contains("--shaft-primary:#005596"), "viewer.css must use Caliber #005596");
        Assertions.assertTrue(viewerCss.contains("--shaft-deep:#00335c"), "viewer.css must use Caliber #00335C");
        Assertions.assertTrue(viewerCss.contains("--shaft-surface:#162033"), "viewer.css dark theme must use #162033");
        Assertions.assertTrue(viewerCss.contains("--shaft-control-border:#64748b"),
                "viewer.css must define WCAG SC 1.4.11 #64748B control border");
        Assertions.assertTrue(viewerCss.contains("--shaft-link:#38bdf8"),
                "viewer.css dark theme must define Caliber v2.1 #38BDF8 link accent");
        Assertions.assertTrue(viewerCss.contains("caliberconfirmpulse") && viewerCss.contains("220ms"),
                "viewer.css must declare Caliber v2.1 ConfirmPulse (220ms)");
        Assertions.assertTrue(viewerCss.contains("caliberopticaliconswap") && viewerCss.contains("180ms"),
                "viewer.css must declare Caliber v2.1 OpticalIconSwap (180ms)");
        Assertions.assertTrue(viewerCss.contains("ibm plex sans") && viewerCss.contains("ibm plex mono"),
                "viewer.css must include IBM Plex Sans and IBM Plex Mono typography stacks");
        assertCaliberV21ViewerRtlAndTabular(viewerCss);
        assertNoForbiddenHexes(viewerCss, "viewer.css");

        String reportComponentsCss = Files.readString(
                engineRoot.resolve("src/main/resources/report-templates/caliber-v21-report-components.css"),
                StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        Assertions.assertTrue(reportComponentsCss.contains("--caliber-link: #38bdf8"),
                "caliber-v21-report-components.css dark mode must use #38BDF8 link token");
        Assertions.assertTrue(reportComponentsCss.contains("caliberconfirmpulse")
                && reportComponentsCss.contains("caliberopticaliconswap"),
                "caliber-v21-report-components.css must define ConfirmPulse and OpticalIconSwap");
        Assertions.assertTrue(reportComponentsCss.contains("ibm plex sans")
                && reportComponentsCss.contains("ibm plex mono"),
                "caliber-v21-report-components.css must include IBM Plex Sans and IBM Plex Mono");
        assertNoForbiddenHexes(reportComponentsCss, "caliber-v21-report-components.css");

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
                Assertions.assertTrue(scriptText.contains("caliber text"),
                        "assemble_javadocs.py must use Caliber Text font stack");
                Assertions.assertFalse(scriptText.contains("ibm plex"),
                        "assemble_javadocs.py must not reference retired IBM Plex font");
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
            for (String relPath : List.of(
                    "shaft-dashboard/src/main/resources/com/shaft/dashboard/web/styles.css",
                    "shaft-dashboard/src/main/java/com/shaft/dashboard/internal/DashboardSelfCheck.java",
                    "shaft-capture/src/main/java/com/shaft/capture/generate/CaptureWorkbenchHtml.java",
                    "shaft-mcp/src/main/java/com/shaft/mcp/McpDemoOverlayHelper.java")) {
                Path target = repoRoot.resolve(relPath);
                Assertions.assertTrue(Files.isRegularFile(target), "Missing Caliber v2.0 audited file: " + target);
                assertNoForbiddenHexes(
                        Files.readString(target, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT),
                        relPath);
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
    void caliberDuoFontBundleMatchesVerifiedManifest() throws Exception {
        Path fontsDir = resolveShaftEngineRoot().resolve("src/main/resources/fonts");
        Assertions.assertTrue(Files.isDirectory(fontsDir), "fonts resource directory must exist");

        for (Map.Entry<String, String> entry : VERIFIED_CALIBER_DUO_WOFF2_SHA256.entrySet()) {
            String fileName = entry.getKey();
            byte[] repoBytes = Files.readAllBytes(fontsDir.resolve(fileName));
            Assertions.assertEquals(VERIFIED_CALIBER_DUO_WOFF2_BYTES.getOrDefault(fileName, -1), repoBytes.length,
                    fileName + " byte length mismatch");
            Assertions.assertEquals(entry.getValue(), sha256Hex(repoBytes), fileName + " SHA-256 mismatch");
            Assertions.assertEquals("wOF2", new String(repoBytes, 0, 4, StandardCharsets.US_ASCII),
                    fileName + " must carry wOF2 header");

            try (InputStream cp = CaliberBrandAssetsContractTest.class.getResourceAsStream("/fonts/" + fileName)) {
                Assertions.assertNotNull(cp, "Missing classpath font: /fonts/" + fileName);
                Assertions.assertEquals(entry.getValue(), sha256Hex(cp.readAllBytes()),
                        "classpath:/fonts/" + fileName + " SHA-256 mismatch");
            }
        }

        for (Map.Entry<String, String> entry : VERIFIED_CALIBER_DUO_TTF_SHA256.entrySet()) {
            String fileName = entry.getKey();
            byte[] repoBytes = Files.readAllBytes(fontsDir.resolve(fileName));
            Assertions.assertEquals(VERIFIED_CALIBER_DUO_TTF_BYTES.getOrDefault(fileName, -1), repoBytes.length,
                    fileName + " byte length mismatch");
            Assertions.assertEquals(entry.getValue(), sha256Hex(repoBytes), fileName + " SHA-256 mismatch");
            Assertions.assertEquals("00010000", HexFormat.of().formatHex(repoBytes, 0, 4),
                    fileName + " must carry TrueType sfnt 00010000 header");
        }

        String css = Files.readString(fontsDir.resolve("caliber-duo.css"), StandardCharsets.UTF_8);
        String cssNoComments = css.replaceAll("(?s)/\\*.*?\\*/", "");
        String cssLower = css.toLowerCase(Locale.ROOT);
        String cssNoCommentsLower = cssNoComments.toLowerCase(Locale.ROOT);
        boolean hasPairedBoldFace = false;
        Matcher duoFaceMatcher = Pattern.compile("@font-face\\s*\\{[^}]*\\}", Pattern.CASE_INSENSITIVE).matcher(cssNoComments);
        while (duoFaceMatcher.find()) {
            String block = duoFaceMatcher.group().toLowerCase(Locale.ROOT);
            if (Pattern.compile("url\\([^)]*caliberdisplay-bold\\.woff2(?:['\"]|\\))").matcher(block).find()
                    && Pattern.compile("font-weight\\s*:\\s*700\\s*[;}]").matcher(block).find()) {
                hasPairedBoldFace = true;
            }
        }
        Assertions.assertTrue(hasPairedBoldFace,
                "caliber-duo.css must pair CaliberDisplay-Bold.woff2 and font-weight: 700 in the same @font-face block");
        Assertions.assertTrue(cssNoCommentsLower.contains("caliberdisplay-semibold.woff2"), "caliber-duo.css missing SemiBold");
        Assertions.assertTrue(cssNoCommentsLower.contains("calibertext-medium.woff2"), "caliber-duo.css missing Medium");
        Assertions.assertTrue(cssNoCommentsLower.contains("calibertext-regular.woff2"), "caliber-duo.css missing Regular");
        Assertions.assertTrue(cssNoCommentsLower.contains("'jetbrains mono'"), "caliber-duo.css must preserve JetBrains Mono");
        Assertions.assertFalse(cssLower.contains("3503") || cssLower.contains("61f8be32") || cssLower.contains("1l1tp2_"),
                "caliber-duo.css must not carry stale corrupt Bold references");
        Assertions.assertFalse(cssLower.contains("ibm plex"), "caliber-duo.css must not reference IBM Plex");
        Assertions.assertFalse(cssLower.contains("http://") || cssLower.contains("https://"),
                "caliber-duo.css must perform 0 external fetches");
        assertNoForbiddenHexes(cssLower, "caliber-duo.css");

        JsonNode manifest = JsonMapper.builder().build()
                .readTree(Files.readString(fontsDir.resolve("caliber-duo-font-manifest.json"), StandardCharsets.UTF_8));
        Assertions.assertEquals("SHAFT Engine", manifest.path("namingAndCasingRule").path("canonicalNames").path("shaft").asString());
        Set<String> verifiedWoff2 = new HashSet<>();
        Set<String> verifiedTtf = new HashSet<>();
        for (JsonNode font : manifest.path("fonts")) {
            JsonNode woff2 = font.path("woff2");
            String woff2File = woff2.path("file").asString();
            if (VERIFIED_CALIBER_DUO_WOFF2_SHA256.containsKey(woff2File)) {
                Assertions.assertEquals(VERIFIED_CALIBER_DUO_WOFF2_BYTES.getOrDefault(woff2File, -1),
                        woff2.path("bytes").asInt(), woff2File + " manifest bytes mismatch");
                Assertions.assertEquals(VERIFIED_CALIBER_DUO_WOFF2_SHA256.get(woff2File),
                        woff2.path("sha256").asString(), woff2File + " manifest sha256 mismatch");
                Assertions.assertTrue(verifiedWoff2.add(woff2File), "Duplicate manifest WOFF2 entry: " + woff2File);
            }
            JsonNode ttf = font.path("ttf");
            String ttfFile = ttf.path("file").asString();
            if (VERIFIED_CALIBER_DUO_TTF_SHA256.containsKey(ttfFile)) {
                Assertions.assertEquals(VERIFIED_CALIBER_DUO_TTF_BYTES.getOrDefault(ttfFile, -1),
                        ttf.path("bytes").asInt(), ttfFile + " manifest bytes mismatch");
                Assertions.assertEquals(VERIFIED_CALIBER_DUO_TTF_SHA256.get(ttfFile),
                        ttf.path("sha256").asString(), ttfFile + " manifest sha256 mismatch");
                Assertions.assertTrue(verifiedTtf.add(ttfFile), "Duplicate manifest TTF entry: " + ttfFile);
            }
        }
        Assertions.assertEquals(VERIFIED_CALIBER_DUO_WOFF2_SHA256.keySet(), verifiedWoff2,
                "manifest must list all 4 unique verified Caliber Duo WOFF2 files");
        Assertions.assertEquals(VERIFIED_CALIBER_DUO_TTF_SHA256.keySet(), verifiedTtf,
                "manifest must list all 4 unique verified Caliber Duo TTF masters");
        Assertions.assertTrue(manifest.path("pendingUpstream").isMissingNode(),
                "manifest must not retain pendingUpstream after full Caliber Duo v1.0.0 sync");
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
        Assertions.assertTrue(lower.contains("--color-border-control: #64748b;"),
                "Patched Allure HTML must declare dark SC 1.4.11 control border #64748B");
        Assertions.assertTrue(lower.contains("--color-link-text: #38bdf8;"),
                "Patched Allure HTML dark theme must declare #38BDF8 link accent");
        Assertions.assertTrue(lower.contains("--caliber-surface-l0: #0f172a;")
                && lower.contains("--caliber-surface-l1: #162033;"),
                "Patched Allure HTML dark theme must enforce Obsidian #0F172A canvas and #162033 cards");
        Assertions.assertTrue(lower.contains("caliberconfirmpulse") && lower.contains("caliberopticaliconswap"),
                "Patched Allure HTML must define ConfirmPulse and OpticalIconSwap transitions");
        Assertions.assertTrue(lower.contains("ibm plex sans") && lower.contains("ibm plex mono"),
                "Patched Allure HTML must include IBM Plex Sans and IBM Plex Mono stacks");
        Assertions.assertTrue(lower.contains("100svh") && !lower.contains("100vh"),
                "Patched Allure HTML must use 100svh with zero bare 100vh");
        Assertions.assertTrue(lower.contains("tabular-nums slashed-zero"),
                "Patched Allure HTML must apply tabular-nums slashed-zero to numeric badges");
        Assertions.assertTrue(lower.contains("0ms !important"),
                "Patched Allure HTML must clamp reduced-motion durations to 0ms !important");
        Assertions.assertTrue(lower.contains("src=\"data:image/svg+xml;base64,"),
                "Header brand lockups must be inline SVG data URIs");
        Assertions.assertTrue(lower.contains("shaft-header-lockup--light") && lower.contains("shaft-header-lockup--dark"),
                "Header must embed paired zero-CLS light and dark Caliber vector lockups");
        Assertions.assertTrue(lower.contains("data:font/woff2;base64,"),
                "Patched Allure HTML must inline Caliber Duo WOFF2 @font-face rules offline");
        Assertions.assertTrue(lower.contains("--color-status-passed-text: #14804a;")
                && lower.contains("--color-status-passed-text: #68d391;"),
                "Patched Allure HTML must map light and dark semantic status tokens");
        Assertions.assertTrue(lower.contains("margin-inline-end: auto;")
                && lower.contains("padding-inline: 24px;")
                && lower.contains("text-align: start;")
                && lower.contains("line-height: 0;"),
                "Patched Allure header must enforce RTL logical spacing and zero-drift optical alignment");
        Assertions.assertTrue(lower.contains("data-caliber-state=\"pending\"")
                && lower.contains("data-caliber-state=\"confirmed\""),
                "Patched Allure HTML must wire CaliberAsyncAction 4-phase zero-deformation states");
        Assertions.assertTrue(patched.contains("var lightFavicon = 'data:image/svg+xml,"),
                "Theme script must embed light SVG favicon data URI");
        Assertions.assertFalse(
                Pattern.compile("var (?:light|dark)(?:Favicon|Symbol) = '[^']*\\n").matcher(patched).find(),
                "Theme script data-URI string literals must remain single-line valid JavaScript");
        Assertions.assertFalse(
                patched.contains("var lightFavicon = 'data:image/svg+xml,%3Csvg xmlns='http://"),
                "Theme script lightFavicon literal must escape embedded single quotes to avoid JS SyntaxError");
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
        Assertions.assertTrue(lower.contains("data:font/woff2;base64,"),
                label + " must inline verified Caliber Duo WOFF2 @font-face rules offline");
        Matcher fontFaceMatcher = Pattern.compile("@font-face\\s*\\{[^}]*\\}", Pattern.CASE_INSENSITIVE).matcher(html);
        Set<String> declaredFaces = new HashSet<>();
        int fontFaceCount = 0;
        while (fontFaceMatcher.find()) {
            fontFaceCount++;
            String block = fontFaceMatcher.group().toLowerCase(Locale.ROOT);
            Matcher familyMatcher = Pattern.compile("font-family\\s*:\\s*['\"]?([^'\";]+)['\"]?").matcher(block);
            Matcher weightMatcher = Pattern.compile("font-weight\\s*:\\s*(\\d+)").matcher(block);
            if (familyMatcher.find() && weightMatcher.find()) {
                declaredFaces.add(familyMatcher.group(1).trim() + ":" + weightMatcher.group(1));
            }
        }
        Assertions.assertEquals(4, fontFaceCount, label + " must inline exactly 4 verified Caliber Duo @font-face rules");
        Assertions.assertEquals(
                Set.of("caliber display:700", "caliber display:600", "caliber text:500", "caliber text:400"),
                declaredFaces,
                label + " must inline Caliber Display 700/600 and Caliber Text 500/400");
        assertNoForbiddenHexes(lower, label);
        Assertions.assertFalse(EXTERNAL_RESOURCE_TAG.matcher(html).find(),
                label + " must perform 0 external http(s) image/script/stylesheet fetches");
    }

    private static void assertCaliberLockupSvg(String svg, String label) {
        String lower = svg.toLowerCase(Locale.ROOT);
        boolean isDark = label.contains("dark");
        Assertions.assertTrue(lower.contains("width=\"1077.8\"") && lower.contains("height=\"240\"")
                && lower.contains("viewbox=\"0 0 1077.8 240\""), label + " must use 1077.8x240 wide-header geometry");
        Assertions.assertTrue(lower.contains("data-geometry=\"caliber-v1\""), label + " missing data-geometry=caliber-v1");
        Assertions.assertTrue(lower.contains("role=\"img\"") && svg.contains("aria-label=\"SHAFT Engine\""),
                label + " must declare role=img and Space-Separated Title Case aria-label");
        Assertions.assertFalse(lower.contains("<text") || lower.contains("ibm plex") || lower.contains("shaft_engine"),
                label + " must use outlined Caliber wordmark with zero <text>, IBM Plex, or SHAFT_ENGINE");
        Assertions.assertTrue(lower.contains("#00335c") && lower.contains("#005596") && lower.contains("#ffffff"),
                label + " missing canonical SHAFT emblem colors");
        if (isDark) {
            Assertions.assertTrue(lower.contains("#334155") && lower.contains("#f8fafc"),
                    label + " missing dark lockup keyline #334155 / Crisp White #F8FAFC");
        } else {
            Assertions.assertTrue(lower.contains("#cbd5e1") && lower.contains("#181d27"),
                    label + " missing light lockup keyline #CBD5E1 / Caliber Ink #181D27");
        }
        Assertions.assertTrue(lower.contains("fill-rule=\"evenodd\""),
                label + " wordmark path must preserve fill-rule=evenodd for hollow counters");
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
        Assertions.assertEquals(4, pathCount, label + " must contain 3 canonical emblem paths + 1 outlined wordmark path");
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

    private static void assertCaliberV21ThemeTypographyAndRtl(String themeCss) {
        Assertions.assertTrue(themeCss.contains("line-height: 1.48;"),
                "ReportHtmlTheme must enforce Caliber v2.1 body line-height 1.48");
        Assertions.assertTrue(themeCss.contains("line-height: 1.15;"),
                "ReportHtmlTheme must enforce Caliber v2.1 heading line-height 1.15");
        Assertions.assertTrue(themeCss.contains("data-caliber-state=\"pending\""),
                "ReportHtmlTheme must define CaliberAsyncAction pending state hook");
        Assertions.assertTrue(themeCss.contains("data-caliber-state=\"confirmed\""),
                "ReportHtmlTheme must define CaliberAsyncAction confirmed state hook");
        Assertions.assertTrue(themeCss.contains("text-align: start;"),
                "ReportHtmlTheme must use RTL-safe logical alignment");
    }

    private static void assertCaliberV21ViewerRtlAndTabular(String viewerCss) {
        Assertions.assertTrue(viewerCss.contains("border-inline-start"),
                "viewer.css must use RTL logical border-inline-start");
        Assertions.assertTrue(viewerCss.contains("text-align:start"),
                "viewer.css must use RTL logical text-align:start");
        Assertions.assertTrue(viewerCss.contains("tabular-nums slashed-zero"),
                "viewer.css must use tabular-nums slashed-zero for numeric timestamps and counts");
    }

    private static void assertNoForbiddenHexes(String lowerContent, String label) {
        for (String hex : FORBIDDEN_HEXES) {
            Assertions.assertFalse(lowerContent.contains(hex), label + " must not contain forbidden hex " + hex);
        }
    }
}
