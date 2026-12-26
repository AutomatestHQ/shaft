package com.shaft.tools.internal.support;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Behavioral unit coverage for {@link StaleApkSignatureCleaner}, {@link XmlFormatHelper},
 * and {@link ReportHtmlTheme} (#8531).
 */
public class SupportHelpersBehaviorUnitTest {

    @Test
    public void staleApkSignatureCleanerDeletesOlderIdsigAndKeepsNewerOrNonApk() throws Exception {
        Assert.assertTrue(StaleApkSignatureCleaner.removeStaleSignature(null).isEmpty());

        Path dir = Files.createTempDirectory("shaft-apk-cleaner-");
        try {
            File nonApk = dir.resolve("app.zip").toFile();
            Files.writeString(nonApk.toPath(), "zip", StandardCharsets.UTF_8);
            Assert.assertTrue(StaleApkSignatureCleaner.removeStaleSignature(nonApk).isEmpty());
            Assert.assertTrue(StaleApkSignatureCleaner.removeStaleSignature(dir.resolve("missing.apk").toFile()).isEmpty());

            File apk = dir.resolve("demo.APK").toFile();
            Files.writeString(apk.toPath(), "apk", StandardCharsets.UTF_8);
            Assert.assertTrue(StaleApkSignatureCleaner.removeStaleSignature(apk).isEmpty());

            File idsig = dir.resolve("demo.APK.idsig").toFile();
            Files.writeString(idsig.toPath(), "sig", StandardCharsets.UTF_8);
            long now = System.currentTimeMillis();
            Assert.assertTrue(apk.setLastModified(now));
            Assert.assertTrue(idsig.setLastModified(now + 10_000));
            Assert.assertTrue(StaleApkSignatureCleaner.removeStaleSignature(apk).isEmpty());
            Assert.assertTrue(idsig.exists(), "Newer .idsig must be preserved");

            Assert.assertTrue(idsig.setLastModified(now - 10_000));
            Optional<File> deleted = StaleApkSignatureCleaner.removeStaleSignature(apk);
            Assert.assertTrue(deleted.isPresent());
            Assert.assertEquals(deleted.get(), idsig);
            Assert.assertFalse(idsig.exists(), "Stale .idsig older than APK must be deleted");
        } finally {
            try (var stream = Files.list(dir)) {
                for (Path p : stream.toList()) {
                    Files.deleteIfExists(p);
                }
            }
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void xmlFormatHelperPrettyPrintsValidXmlAndReturnsMalformedUnchanged() {
        String formatted = XmlFormatHelper.formatXml("<root><item id=\"1\">ok</item></root>");
        Assert.assertTrue(formatted.contains("<root>"), formatted);
        Assert.assertTrue(formatted.contains("<item id=\"1\">ok</item>"), formatted);

        String malformed = "<root><unclosed>";
        Assert.assertEquals(XmlFormatHelper.formatXml(malformed), malformed);
    }

    @Test
    public void reportHtmlThemeEscapesSpecialCharactersAndMapsStatusClasses() {
        Assert.assertEquals(ReportHtmlTheme.escapeHtml(null), "");
        Assert.assertEquals(
                ReportHtmlTheme.escapeHtml("<a href=\"x\">&</a>"),
                "&lt;a href=&quot;x&quot;&gt;&amp;&lt;/a&gt;");

        Assert.assertEquals(ReportHtmlTheme.statusClass("PASSED"), "passed");
        Assert.assertEquals(ReportHtmlTheme.statusClass("warning"), "warn");
        Assert.assertEquals(ReportHtmlTheme.statusClass("skipped"), "warn");
        Assert.assertEquals(ReportHtmlTheme.statusClass("not_configured"), "warn");
        Assert.assertEquals(ReportHtmlTheme.statusClass("failed"), "failed");
        Assert.assertEquals(ReportHtmlTheme.statusClass("ERROR"), "failed");
        Assert.assertEquals(ReportHtmlTheme.statusClass("pending"), "neutral");
        Assert.assertEquals(ReportHtmlTheme.statusClass(null), "neutral");
    }

    @Test
    public void reportHtmlThemeWoff2FontFaceFailsClosedOnMissingOrUnreadableResource() {
        IllegalStateException missing = Assert.expectThrows(
                IllegalStateException.class,
                () -> ReportHtmlTheme.woff2FontFace("Caliber Display", 600, "/fonts/missing.woff2"));
        Assert.assertTrue(missing.getMessage().contains("/fonts/missing.woff2"), missing.getMessage());

        InputStream failingStream = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("simulated read failure");
            }
        };
        IllegalStateException unreadable = Assert.expectThrows(
                IllegalStateException.class,
                () -> ReportHtmlTheme.woff2FontFace("Caliber Display", 600, failingStream, "/fonts/bad.woff2"));
        Assert.assertTrue(unreadable.getMessage().contains("/fonts/bad.woff2"), unreadable.getMessage());
        Assert.assertTrue(unreadable.getCause() instanceof IOException, String.valueOf(unreadable.getCause()));
    }
}
