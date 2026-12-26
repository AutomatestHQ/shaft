package com.shaft.tools.io.internal;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Verifies {@link AllureManagerThemePatches#patchGeneratedAllureReportIndex(Path)} strips Allure
 * 3.34.1's unconditional Google Tag Manager telemetry scripts in streaming fashion without harming
 * adjacent report scripts.
 */
public class AllureTelemetryStripTest {
    private static final String SHELL_HEAD = """
            <html>
            <head></head>
            <body>
            <div id="app"></div>
            """;
    private static final String AWESOME_GTAG = """
                <script async src="https://www.googletagmanager.com/gtag/js?id=G-LNDJ3J7WT0"></script>
                <script>
                    window.dataLayer = window.dataLayer || [];
                    function gtag(){dataLayer.push(arguments);}
                    gtag('js', new Date());
                    gtag('config', 'G-LNDJ3J7WT0', {
                      "report": "awesome",
                      "allureVersion": "3.34.1",
                      "reportUuid": "f5ce2180-74e0-4611-8c06-213b4718cccb",
                      "single_file": "true"
                    });
                </script>
            """;

    private static final String ALLURE2_GTAG = """
                <script async src='https://www.googletagmanager.com/gtag/js?id=G-FVWC4GKEYS'></script>
                <script>
                    window.dataLayer = window.dataLayer || [];
                    function gtag(){dataLayer.push(arguments);}
                    gtag('js', new Date());
                    gtag('config', 'G-FVWC4GKEYS', {
                      'allureVersion': '3.34.1',
                      'reportUuid': 'abc',
                      'single_file': true
                    });
                </script>
            """;

    @Test
    public void stripsAwesomeAndAllure2GtagBlocksAndPreservesAdjacentScripts() throws Exception {
        Path dir = Files.createTempDirectory("shaft-allure-gtag-test");
        try {
            Path index = dir.resolve("index.html");
            String html = SHELL_HEAD
                    + "<script>window.keepBefore = true;</script>\n"
                    + AWESOME_GTAG
                    + "<script>window.keepBetween = true;</script>\n"
                    + ALLURE2_GTAG
                    + "<script>window.keepAfter = true;</script></body></html>";
            Files.writeString(index, html, StandardCharsets.UTF_8);

            AllureManagerThemePatches.patchGeneratedAllureReportIndex(dir);
            String patched = Files.readString(index, StandardCharsets.UTF_8);

            Assert.assertFalse(patched.contains("googletagmanager.com"), patched);
            Assert.assertFalse(patched.contains("G-LNDJ3J7WT0"), patched);
            Assert.assertFalse(patched.contains("G-FVWC4GKEYS"), patched);
            Assert.assertFalse(patched.contains("window.dataLayer"), patched);
            Assert.assertTrue(patched.contains("window.keepBefore = true;"));
            Assert.assertTrue(patched.contains("window.keepBetween = true;"));
            Assert.assertTrue(patched.contains("window.keepAfter = true;"));

            AllureManagerThemePatches.patchGeneratedAllureReportIndex(dir);
            Assert.assertEquals(Files.readString(index, StandardCharsets.UTF_8), patched);
        } finally {
            Files.deleteIfExists(dir.resolve("index.html"));
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void stripsGtagBlockStraddlingWindowBoundaryAndAlreadyThemedIndex() throws Exception {
        Path dir = Files.createTempDirectory("shaft-allure-gtag-boundary");
        try {
            Path index = dir.resolve("index.html");
            String alreadyMarked = "id=\"" + AllureManagerThemePatches.ALLURE_ATTACHMENT_PREVIEW_FIX_ID + "\" "
                    + "id=\"" + AllureManagerThemePatches.ALLURE_ATTACHMENT_PREVIEW_SCRIPT_ID + "\" "
                    + "id=\"" + AllureManagerThemePatches.ALLURE_THEME_COLORS_ID + "\" "
                    + "id=\"" + AllureManagerThemePatches.ALLURE_OVERVIEW_PANEL_ID + "\" "
                    + "id=\"" + AllureManagerThemePatches.ALLURE_HEADER_BUTTONS_ID + "\"";
            // Straddle the 65536 + 4096 streaming window end so carry overlap merges loader + inline block.
            String prefix = SHELL_HEAD + "<!-- " + alreadyMarked + " "
                    + "x".repeat(AllureManagerThemePatches.INDEX_PATCH_BUFFER_SIZE + 4096 - 400) + " -->\n";
            String tail = "<script>window.tailOk = 1;</script></body></html>";
            Files.writeString(index, prefix + AWESOME_GTAG + tail, StandardCharsets.UTF_8);

            AllureManagerThemePatches.patchGeneratedAllureReportIndex(dir);
            String once = Files.readString(index, StandardCharsets.UTF_8);

            Assert.assertFalse(once.contains("googletagmanager.com"));
            Assert.assertFalse(once.contains("G-LNDJ3J7WT0"));
            Assert.assertFalse(once.contains("gtag('config'"));
            Assert.assertTrue(once.contains("window.tailOk = 1;"));

            AllureManagerThemePatches.patchGeneratedAllureReportIndex(dir);
            Assert.assertEquals(Files.readString(index, StandardCharsets.UTF_8), once);
        } finally {
            Files.deleteIfExists(dir.resolve("index.html"));
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void stripsLoaderOnlyWithoutRemovingUnrelatedFollowingScript() throws Exception {
        Path dir = Files.createTempDirectory("shaft-allure-gtag-loader");
        try {
            Path index = dir.resolve("index.html");
            String html = SHELL_HEAD
                    + "<script async src=\"https://www.googletagmanager.com/gtag/js?id=G-LNDJ3J7WT0\"></script>\n"
                    + "<script>window.unrelated = 'safe';</script></body></html>";
            Files.writeString(index, html, StandardCharsets.UTF_8);

            AllureManagerThemePatches.patchGeneratedAllureReportIndex(dir);
            String patched = Files.readString(index, StandardCharsets.UTF_8);

            Assert.assertFalse(patched.contains("googletagmanager.com"));
            Assert.assertTrue(patched.contains("window.unrelated = 'safe';"));
        } finally {
            Files.deleteIfExists(dir.resolve("index.html"));
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void stripsMixedCaseLoaderAndHandlesMissingTagShell() throws Exception {
        Path dir = Files.createTempDirectory("shaft-allure-gtag-case");
        try {
            Path index = dir.resolve("index.html");
            String html = "<html><head></head><body>"
                    + "<SCRIPT async src=\"https://www.GOOGLETAGMANAGER.COM/gtag/js?id=G-LNDJ3J7WT0\"></SCRIPT>\n"
                    + "<script>window.afterCase = true;</script></body></html>";
            Files.writeString(index, html, StandardCharsets.UTF_8);

            AllureManagerThemePatches.patchGeneratedAllureReportIndex(dir);
            String patched = Files.readString(index, StandardCharsets.UTF_8);

            Assert.assertFalse(patched.toLowerCase(java.util.Locale.ROOT).contains("googletagmanager.com"));
            Assert.assertTrue(patched.contains("window.afterCase = true;"));
        } finally {
            Files.deleteIfExists(dir.resolve("index.html"));
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void stripsProtocolRelativeAndDataLayerParamGtagBlocks() throws Exception {
        Path dir = Files.createTempDirectory("shaft-allure-gtag-proto-rel");
        try {
            Path index = dir.resolve("index.html");
            String html = SHELL_HEAD
                    + "<script data-x=\"a>b\" data-src=\"https://other.invalid\" async src=\"//www.googletagmanager.com/gtag/js?id=G-LNDJ3J7WT0&l=dataLayer\"></script>\n"
                    + "<script>window.dataLayer = []; gtag('config', 'G-LNDJ3J7WT0');</script>\n"
                    + "<script async src=\"//www.googletagmanager.com/gtag/js?id=G-ABCDEFGH&amp;l=customLayer\"></script>\n"
                    + "<script data-src=\"https://www.googletagmanager.com/gtag/js?id=G-DECOY\" src=\"/local.js\"></script>\n"
                    + "<script>window.keepProto = true;</script></body></html>";
            Files.writeString(index, html, StandardCharsets.UTF_8);

            AllureManagerThemePatches.patchGeneratedAllureReportIndex(dir);
            String patched = Files.readString(index, StandardCharsets.UTF_8);

            Assert.assertFalse(patched.contains("G-LNDJ3J7WT0"), patched);
            Assert.assertFalse(patched.contains("G-ABCDEFGH"), patched);
            Assert.assertTrue(patched.contains("G-DECOY"), patched);
            Assert.assertTrue(patched.contains("/local.js"), patched);
            Assert.assertTrue(patched.contains("window.keepProto = true;"));
        } finally {
            Files.deleteIfExists(dir.resolve("index.html"));
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void handlesHttpSingleUnquotedAndMalformedGtagEdgeCases() throws Exception {
        Path dir = Files.createTempDirectory("shaft-allure-gtag-edges");
        try {
            Path index = dir.resolve("index.html");
            String hugeInline = "<script>window.dataLayer=[];gtag('config','G-HUGE');/*" + "x".repeat(2100) + "*/</script>";
            String html = SHELL_HEAD
                    + "<script async src='http://www.googletagmanager.com/gtag/js?id=G-HTTP1'></script>\n"
                    + "<script>window.keepNonConfig = true;</script>\n"
                    + "<script src=https://www.googletagmanager.com/gtag/js?id=G-UNQ></script>\n"
                    + hugeInline + "\n"
                    + "<script data-note=\"googletagmanager.com/gtag/js\">window.keepNoSrc = true;</script>\n"
                    + "<script src=\"https://www.googletagmanager.com/gtag/js?id=G-NONEMPTY\">window.keepBody = 1;</script>\n"
                    + "<scriptx src=\"https://www.googletagmanager.com/gtag/js?id=G-BADTAG\"></scriptx>\n"
                    + "<script src=\"https://www.googletagmanager.com/gtag/js?id=G-TAIL\"</body></html>";
            Files.writeString(index, html, StandardCharsets.UTF_8);

            AllureManagerThemePatches.patchGeneratedAllureReportIndex(dir);
            String patched = Files.readString(index, StandardCharsets.UTF_8);

            Assert.assertFalse(patched.contains("G-HTTP1"), patched);
            Assert.assertFalse(patched.contains("G-UNQ"), patched);
            Assert.assertTrue(patched.contains("window.keepNonConfig = true;"), patched);
            Assert.assertTrue(patched.contains("G-HUGE"), patched);
            Assert.assertTrue(patched.contains("window.keepNoSrc = true;"), patched);
            Assert.assertTrue(patched.contains("G-NONEMPTY"), patched);
            Assert.assertTrue(patched.contains("G-BADTAG"), patched);
            Assert.assertTrue(patched.contains("G-TAIL"), patched);
        } finally {
            Files.deleteIfExists(dir.resolve("index.html"));
            Files.deleteIfExists(dir);
        }
    }
}
