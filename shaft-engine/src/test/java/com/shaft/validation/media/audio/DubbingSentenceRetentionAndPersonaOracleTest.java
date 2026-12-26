package com.shaft.validation.media.audio;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.testng.Assert;
import org.testng.annotations.Test;

public class DubbingSentenceRetentionAndPersonaOracleTest {

    @Test
    public void countsSentencesTokenSafeAcrossLatinArabicAndCjk() {
        String mixed = "Open report.pdf on v4.0.3 or visit https://automatest.org/a.b now! Did it pass? (Yes.)";
        Assert.assertEquals(DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe(mixed), 3);

        String arabic = "\u0647\u0644 \u064A\u0639\u0645\u0644 \u0627\u0644\u0646\u0638\u0627\u0645\u061F \u0646\u0639\u0645\u060C \u062A\u0645 \u0627\u0644\u062A\u062D\u0642\u0642\u06D4";
        Assert.assertEquals(DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe(arabic), 2);

        String cjk = "\u4ECA\u5929\u6D4B\u8BD5\u5B8C\u6210\u3002\u51C6\u5907\u53D1\u5E03\uFF01\u786E\u8BA4\u5417\uFF1F";
        Assert.assertEquals(DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe(cjk), 3);

        Assert.assertEquals(DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe("www.example.com/a.b... trailing"), 2);
        Assert.assertEquals(DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe("No trailing punctuation"), 1);
        Assert.assertEquals(DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe("   "), 0);
        Assert.assertEquals(DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe(null), 0);
        Assert.assertEquals(DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe("https://example.org/" + "a.".repeat(500)), 1);
    }

    @Test
    public void detectsDroppedUntranslatedUnspokenAndCutoffLines() {
        List<DubbingSentenceRetentionAndPersonaOracle.DubLineRecord> lines = List.of(
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        1, "First sentence. Second sentence.", "Only first sentence.", "en", "ar", true, 3000L, 2500L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        2, "Hello world", "Hello   world", "en", "th", true, 2000L, 1500L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        3, "Render me", "Rendered", "en", "fr", false, 2000L, 0L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        4, "Long spoken line", "Translated long line", "en", "es", true, 1500L, 1800L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        5, "Truncated line", "Translated truncated", "en", "de", true, 1500L, 1400L, true));
        DubbingSentenceRetentionAndPersonaOracle.DubBatchVerdict verdict =
                DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(lines);
        Assert.assertEquals(verdict.status(), DubbingSentenceRetentionAndPersonaOracle.VERDICT_NEEDS_ATTENTION);
        Assert.assertFalse(verdict.isClean());
        Assert.assertEquals(verdict.totalLines(), 5);
        Assert.assertEquals(verdict.droppedSentenceLines(), 1);
        Assert.assertEquals(verdict.untranslatedLines(), 1);
        Assert.assertEquals(verdict.unspokenLines(), 1);
        Assert.assertEquals(verdict.overrunCutoffLines(), 2);
    }

    @Test
    @SuppressWarnings("NullAway")
    public void returnsReadyCleanWhenBatchHasZeroDefectsAndHandlesNulls() {
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(null).isClean());
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(List.of()).isClean());

        List<DubbingSentenceRetentionAndPersonaOracle.DubLineRecord> lines = List.of(
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        1, "Check v4.0.3 report.pdf now. Ready!", "\u0627\u0641\u062D\u0635 \u0627\u0644\u062A\u0642\u0631\u064A\u0631 \u0627\u0644\u0622\u0646. \u062C\u0627\u0647\u0632!", "en", "ar", true, 4000L, 3200L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        2, "12345", "12345", "en", "ar", true, 1000L, 900L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        3, "Same lang", "Same lang", "en", "en", true, 1000L, 900L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        4, null, null, null, null, true, 0L, 500L, false));
        DubbingSentenceRetentionAndPersonaOracle.DubBatchVerdict verdict =
                DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(lines);
        Assert.assertTrue(verdict.isClean());
        Assert.assertEquals(verdict.status(), DubbingSentenceRetentionAndPersonaOracle.VERDICT_READY_CLEAN);

        DubbingSentenceRetentionAndPersonaOracle.LineDefect defect =
                new DubbingSentenceRetentionAndPersonaOracle.LineDefect(1, "CODE", null);
        Assert.assertEquals(defect.detail(), "");
        DubbingSentenceRetentionAndPersonaOracle.DubBatchVerdict nullDefects =
                new DubbingSentenceRetentionAndPersonaOracle.DubBatchVerdict("READY_CLEAN", 0, 0, 0, 0, 0, null);
        Assert.assertTrue(nullDefects.isClean());
    }

    @Test
    public void verifiesValidPersonaZipAndConsent() throws IOException {
        byte[] zip = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Apache-2.0\",\"preview_only\":false}"},
                {"consent.json", "{\"statement\":\"I own this voice.\",\"preview_only\":false,\"watermarked\":false}"},
                {"notes.json", "{\"ignored\":true}"},
                {"consent_audio.wav", "RIFFDATA123456"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict v =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(zip, true, 10_000L);
        Assert.assertTrue(v.valid());
        Assert.assertTrue(v.consentComplete());
        Assert.assertEquals(v.spdxLicense(), "Apache-2.0");

        byte[] previewWatermarked = buildZip(new String[][] {
                {"persona.json", "{\"spdx_license\":\"MIT\",\"preview_only\":true,\"watermarked\":true}"},
                {"consent.json", "{\"statement\":\"I consent\",\"watermarked\":true}"},
                {"consent_audio.wav", "RIFFDATA"}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(previewWatermarked, true, 100L).valid());
    }

    @Test
    public void blocksPathTraversalDecoyConsentPreviewWithoutWatermarkAndForbiddenLicenses() throws IOException {
        Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(null, true, 100L).valid());
        Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(new byte[0], true, 100L).valid());
        Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(new byte[] {1, 2, 3}, true, 100L).valid());

        byte[] badPath = buildZip(new String[][] {
                {"../evil.txt", "boom"},
                {"/abs.txt", "boom"},
                {"C:\\win.txt", "boom"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "data"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict pathVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(badPath, true, 100L);
        Assert.assertFalse(pathVerdict.valid());
        Assert.assertTrue(pathVerdict.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ZIP_PATH_TRAVERSAL)));

        byte[] decoyConsent = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Apache-2.0\"}"},
                {"consent.json", "{\"meta\":{\"statement\":\"nested\"},\"note\":\"\\\"statement\\\": \\\"fake\\\"\",\"preview_only\":false}"},
                {"consent_audio.wav", ""}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict consentVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(decoyConsent, true, 100L);
        Assert.assertFalse(consentVerdict.valid());
        Assert.assertFalse(consentVerdict.consentComplete());
        Assert.assertTrue(consentVerdict.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_CONSENT_INCOMPLETE)));

        byte[] previewNoWm = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Apache-2.0\",\"preview_only\":true,\"watermarked\":false}"},
                {"consent.json", "{\"statement\":\"ok\",\"preview_only\":true,\"watermarked\":false}"},
                {"consent_audio.wav", "data"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict wmVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(previewNoWm, true, 100L);
        Assert.assertFalse(wmVerdict.valid());
        Assert.assertTrue(wmVerdict.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_PREVIEW_WATERMARK_REQUIRED)));

        byte[] agplHidden = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Apache-2.0\"}"},
                {"consent.json", "{\"statement\":\"ok\",\"spdx_license\":\"AGPL-3.0-only\"}"},
                {"consent_audio.wav", "data"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict agplVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(agplHidden, true, 100L);
        Assert.assertFalse(agplVerdict.valid());
        Assert.assertEquals(agplVerdict.spdxLicense(), "AGPL-3.0-only");
        Assert.assertTrue(agplVerdict.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_LICENSE_BLOCKED)));

        byte[] ccByNc = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"CC-BY-NC-4.0\"}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "data"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(ccByNc, true, 100L).valid());
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(ccByNc, false, 100L).valid());

        byte[] higgsOverCap = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Higgs-Audio-2\"}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "data"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(higgsOverCap, true, 150_000L).valid());
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(higgsOverCap, true, 50_000L).valid());
    }

    @Test
    public void blocksZipEntryCountAndCompressionRatioBombs() throws IOException {
        String[][] tooMany = new String[DubbingSentenceRetentionAndPersonaOracle.MAX_PERSONA_ZIP_ENTRIES + 2][2];
        for (int i = 0; i < tooMany.length; i++) {
            tooMany[i][0] = "f" + i + ".txt";
            tooMany[i][1] = "x";
        }
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict countVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(buildZip(tooMany), true, 100L);
        Assert.assertFalse(countVerdict.valid());
        Assert.assertTrue(countVerdict.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ZIP_LIMIT_EXCEEDED)));

        byte[] bomb = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "A".repeat(40_000)}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict ratioVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(bomb, true, 100L);
        Assert.assertFalse(ratioVerdict.valid());
        Assert.assertTrue(ratioVerdict.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ZIP_LIMIT_EXCEEDED)));
    }

    @Test
    public void validatesKaraokeAssTagsAndDetectsStrayCjkThaiSpaces() {
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyKaraokeAssNoStrayCjkThaiSpaces(null).valid());
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyKaraokeAssNoStrayCjkThaiSpaces("  ").valid());

        String cleanAss = "Comment: 0,0:00:00.00,0:00:01.00,Default,,0,0,0,,ignored\n"
                + "Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,{\\kf40}\u4F60{\\kf50}\u597D Hello world";
        DubbingSentenceRetentionAndPersonaOracle.KaraokeAssVerdict ok =
                DubbingSentenceRetentionAndPersonaOracle.verifyKaraokeAssNoStrayCjkThaiSpaces(cleanAss);
        Assert.assertTrue(ok.valid());
        Assert.assertEquals(ok.dialogueLinesChecked(), 1);
        Assert.assertEquals(ok.kfTagCount(), 2);

        String dirtyAss = "Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,{\\kf0}\u4F60 {\\kf-5}\u597D\t"
                + "{\\kfx}{\\kf999999999999}{\\kf2147483647}{\\kf1}\u0E01 \u0E02 {unclosed\n"
                + "Dialogue: short";
        DubbingSentenceRetentionAndPersonaOracle.KaraokeAssVerdict bad =
                DubbingSentenceRetentionAndPersonaOracle.verifyKaraokeAssNoStrayCjkThaiSpaces(dirtyAss);
        Assert.assertFalse(bad.valid());
        Assert.assertEquals(bad.dialogueLinesChecked(), 2);
        Assert.assertEquals(bad.straySpaceCount(), 3);
        Assert.assertTrue(bad.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ASS_NON_MONOTONIC_KF)));
        Assert.assertTrue(bad.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ASS_STRAY_CJK_THAI_SPACE)));
    }

    private static byte[] buildZip(String[][] entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            for (String[] pair : entries) {
                ZipEntry e = new ZipEntry(pair[0]);
                zos.putNextEntry(e);
                zos.write(pair[1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }
}
