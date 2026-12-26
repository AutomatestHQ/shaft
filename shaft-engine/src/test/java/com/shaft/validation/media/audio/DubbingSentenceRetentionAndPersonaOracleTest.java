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

        Assert.assertEquals(
                DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe("Open https://example.org/search?q=1&p=2 now. Done!"),
                2);
        Assert.assertEquals(
                DubbingSentenceRetentionAndPersonaOracle.countSentencesTokenSafe("See https://example.com/a.b.\" Next!"),
                2);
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
                        5, "Truncated line", "Translated truncated", "en", "de", true, 1500L, 1400L, true),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        6, "Single sentence.", "", "en", "fr", true, 1000L, -10L, false));
        DubbingSentenceRetentionAndPersonaOracle.DubBatchVerdict verdict =
                DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(lines);
        Assert.assertEquals(verdict.status(), DubbingSentenceRetentionAndPersonaOracle.VERDICT_NEEDS_ATTENTION);
        Assert.assertFalse(verdict.isClean());
        Assert.assertEquals(verdict.totalLines(), 6);
        Assert.assertEquals(verdict.droppedSentenceLines(), 2);
        Assert.assertEquals(verdict.untranslatedLines(), 1);
        Assert.assertEquals(verdict.unspokenLines(), 1);
        Assert.assertEquals(verdict.overrunCutoffLines(), 3);
    }

    @Test
    @SuppressWarnings("NullAway")
    public void returnsReadyCleanWhenBatchHasZeroDefectsAndHandlesNulls() {
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(null).isClean());
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(List.of()).isClean());

        List<DubbingSentenceRetentionAndPersonaOracle.DubLineRecord> lines = List.of(
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        1, "Check v4.0.3 report.pdf now. Ready!", "\u0627\u0641\u062D\u0635 \u0627\u0644\u062A\u0642\u0631\u064A\u0631 \u0627\u0644\u0622\u0646. \u062C\u0627\u0647\u0632!", "en-US", "ar-EG", true, 4000L, 3200L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        2, "12345", "12345", "en", "ar", true, 1000L, 900L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        3, "Same lang", "Same lang", "en-US", "en-GB", true, 1000L, 900L, false),
                new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(
                        4, null, null, null, null, true, 0L, 500L, false));
        DubbingSentenceRetentionAndPersonaOracle.DubBatchVerdict verdict =
                DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(lines);
        Assert.assertTrue(verdict.isClean());
        Assert.assertEquals(verdict.status(), DubbingSentenceRetentionAndPersonaOracle.VERDICT_READY_CLEAN);

        DubbingSentenceRetentionAndPersonaOracle.DubBatchVerdict withNullElem =
                DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(java.util.Arrays.asList((DubbingSentenceRetentionAndPersonaOracle.DubLineRecord) null));
        Assert.assertFalse(withNullElem.isClean());
        Assert.assertEquals(withNullElem.unspokenLines(), 1);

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
                {"consent_audio.wav", "RIFF1234WAVE56"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict v =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(zip, true, 10_000L);
        Assert.assertTrue(v.valid());
        Assert.assertTrue(v.consentComplete());
        Assert.assertEquals(v.spdxLicense(), "Apache-2.0");

        byte[] previewWatermarked = buildZip(new String[][] {
                {"persona.json", "{\"spdx_license\":\"MIT\",\"preview_only\":true,\"watermarked\":true}"},
                {"consent.json", "{\"statement\":\"I consent\",\"watermarked\":true}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(previewWatermarked, true, 100L).valid());
    }

    @Test
    public void blocksTraversalDuplicatesJsonTricksCrossFileWatermarkAndForbiddenLicenses() throws IOException {
        Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(null, true, 100L).valid());
        Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(new byte[0], true, 100L).valid());
        Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(new byte[] {1, 2, 3}, true, 100L).valid());

        byte[] badPath = buildZip(new String[][] {
                {"../evil.txt", "boom"},
                {"/abs.txt", "boom"},
                {"./dot.txt", "boom"},
                {"file.txt:ads", "boom"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict pathVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(badPath, true, 100L);
        Assert.assertFalse(pathVerdict.valid());
        long pathHits = pathVerdict.violations().stream()
                .filter(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ZIP_PATH_TRAVERSAL))
                .count();
        Assert.assertEquals(pathHits, 4L);

        // Duplicate normalized ZIP entry collision
        byte[] dupZip = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"AGPL-3.0-only\",\"preview_only\":true,\"watermarked\":false}"},
                {"Manifest.json", "{\"license\":\"MIT\",\"preview_only\":false}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict dupVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(dupZip, true, 100L);
        Assert.assertFalse(dupVerdict.valid());
        Assert.assertTrue(dupVerdict.violations().stream()
                .anyMatch(s -> s.contains("duplicate entry")));

        // Decoy JSON with nested/escaped "statement" paired with valid RIFF consent audio
        byte[] decoyConsent = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Apache-2.0\"}"},
                {"consent.json", "{\"meta\":{\"statement\":\"nested\"},\"note\":\"\\\"statement\\\": \\\"fake\\\"\",\"preview_only\":false}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict consentVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(decoyConsent, true, 100L);
        Assert.assertFalse(consentVerdict.valid());
        Assert.assertFalse(consentVerdict.consentComplete());
        Assert.assertTrue(consentVerdict.violations().stream()
                .anyMatch(s -> s.contains("statement=false")));

        // Loose suffix/substring decoy filenames rejected
        byte[] looseNames = buildZip(new String[][] {
                {"fake_manifest.json", "{\"license\":\"MIT\"}"},
                {"evil_not_consent.json", "{\"statement\":\"ok\"}"},
                {"notes_consent_audio.txt", "x"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(looseNames, true, 100L).consentComplete());

        // Duplicate JSON keys & Unicode escape obfuscation
        byte[] dupKeysAndUnicode = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Apache-2.0\",\"\\u006cicense\":\"A\\u0047PL-3.0-only\"}"},
                {"consent.json", "{\"statement\":\"\\u0020\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict uniVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(dupKeysAndUnicode, true, 100L);
        Assert.assertFalse(uniVerdict.valid());
        Assert.assertFalse(uniVerdict.consentComplete());
        Assert.assertTrue(uniVerdict.violations().stream()
                .anyMatch(s -> s.contains("metadata_json_duplicate_key")));

        byte[] unicodeLicense = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"A\\u0047PL-3.0-only\"}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(unicodeLicense, true, 100L)
                        .violations().stream().anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_LICENSE_BLOCKED)));

        // Cross-file watermark spoofing blocked
        byte[] crossFileWm = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Apache-2.0\",\"preview_only\":true,\"watermarked\":false}"},
                {"consent.json", "{\"statement\":\"ok\",\"watermarked\":true}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict wmVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(crossFileWm, true, 100L);
        Assert.assertFalse(wmVerdict.valid());
        Assert.assertTrue(wmVerdict.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_PREVIEW_WATERMARK_REQUIRED)));

        // Dual license fields report offending license; non-string license & space/word variants blocked
        byte[] dualLic = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Apache-2.0\",\"spdx_license\":\"MIT OR AGPL\"}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict dualVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(dualLic, true, 100L);
        Assert.assertFalse(dualVerdict.valid());
        Assert.assertEquals(dualVerdict.spdxLicense(), "MIT OR AGPL");

        byte[] nonStringLic = buildZip(new String[][] {
                {"manifest.json", "{\"license\":[\"AGPL-3.0-only\"]}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(nonStringLic, true, 100L)
                        .violations().stream().anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_LICENSE_BLOCKED)));

        byte[] ccByNc = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"CC-BY-NC-4.0\"}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(ccByNc, true, 100L).valid());
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(ccByNc, false, 100L).valid());

        byte[] higgsSpace = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"Higgs Audio 2\"}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(higgsSpace, true, 150_000L).valid());
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(higgsSpace, true, 50_000L).valid());
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(higgsSpace, true, -1L).valid());

        // Backslash metadata path still inspected
        byte[] backslashMeta = buildZip(new String[][] {
                {"sub\\manifest.json", "{\"license\":\"AGPL3\",\"preview_only\":true,\"watermarked\":false}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict bsVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(backslashMeta, true, 100L);
        Assert.assertFalse(bsVerdict.valid());
        Assert.assertTrue(bsVerdict.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_LICENSE_BLOCKED)));

        // Unterminated JSON, trailing JSON object, raw control char, and NUL consent statement rejected
        byte[] unterminatedJson = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\""},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(unterminatedJson, true, 100L).valid());

        byte[] trailingJson = buildZip(new String[][] {
                {"manifest.json", "{\"license\":\"MIT\"}{\"license\":\"AGPL-3.0-only\"}"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(trailingJson, true, 100L)
                        .violations().stream().anyMatch(s -> s.contains("trailing data")));

        byte[] nulStatement = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"\\u0000\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(nulStatement, true, 100L).consentComplete());

        byte[] rawCtrlJson = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\nline\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(rawCtrlJson, true, 100L).valid());

        // Zero-width / multi-space / tab license obfuscations blocked
        for (String lic : new String[] {"AGPL3", "CC  BY  NC", "A\\u200BGPL-3.0-only", "Higgs\\tAudio\\t2"}) {
            byte[] obf = buildZip(new String[][] {
                    {"manifest.json", "{\"license\":\"" + lic + "\"}"},
                    {"consent.json", "{\"statement\":\"ok\"}"},
                    {"consent_audio.wav", "RIFF1234WAVE"}
            });
            Assert.assertTrue(
                    DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(obf, true, 150_000L)
                            .violations().stream().anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_LICENSE_BLOCKED)),
                    lic);
        }

        // Fake WAV (RIFF+WEBP) and fake MP3 rejected; valid container headers accepted
        byte[] fakeWav = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WEBP"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(fakeWav, true, 100L).consentComplete());
        byte[] fakeMp3 = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.mp3", "FAKE"}
        });
        Assert.assertFalse(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(fakeMp3, true, 100L).consentComplete());
        byte[] validMp3 = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.mp3", "ID3\u0003\u0000\u0000"}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(validMp3, true, 100L).consentComplete());
        byte[] validFlac = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.flac", "fLaC1234"}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(validFlac, true, 100L).consentComplete());
        byte[] validM4a = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.m4a", "\u0000\u0000\u0000\u0018ftypM4A "}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(validM4a, true, 100L).consentComplete());

        // Central Directory vs Local File Header differential blocked
        byte[] cdSpoof = buildZip(new String[][] {
                {"ok1234.txt", "benign"},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        byte[] needle = "ok1234.txt".getBytes(StandardCharsets.UTF_8);
        byte[] spoof = "../a/b.txt".getBytes(StandardCharsets.UTF_8);
        int lastIdx = -1;
        for (int idx = 0; idx + needle.length <= cdSpoof.length; idx++) {
            boolean match = true;
            for (int k = 0; k < needle.length; k++) {
                if (cdSpoof[idx + k] != needle[k]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                lastIdx = idx;
            }
        }
        Assert.assertTrue(lastIdx > 0);
        System.arraycopy(spoof, 0, cdSpoof, lastIdx, spoof.length);
        DubbingSentenceRetentionAndPersonaOracle.PersonaZipVerdict cdVerdict =
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(cdSpoof, true, 100L);
        Assert.assertFalse(cdVerdict.valid());
        Assert.assertTrue(cdVerdict.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ZIP_PATH_TRAVERSAL)));
    }

    @Test
    public void blocksZipBombsTrailingPolyglotAndOversizedMetadataJson() throws IOException {
        String[][] tooMany = new String[DubbingSentenceRetentionAndPersonaOracle.MAX_PERSONA_ZIP_ENTRIES + 2][2];
        for (int i = 0; i < tooMany.length; i++) {
            tooMany[i][0] = "f" + i + ".txt";
            tooMany[i][1] = "x";
        }
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(buildZip(tooMany), true, 100L)
                        .violations().stream().anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ZIP_LIMIT_EXCEEDED)));

        byte[] bomb = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE" + "A".repeat(40_000)}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(bomb, true, 100L)
                        .violations().stream().anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ZIP_LIMIT_EXCEEDED)));

        byte[] valid = buildZip(new String[][] {
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        byte[] polyglot = new byte[valid.length + 4];
        System.arraycopy(valid, 0, polyglot, 0, valid.length);
        System.arraycopy(new byte[] {'J', 'U', 'N', 'K'}, 0, polyglot, valid.length, 4);
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(polyglot, true, 100L)
                        .violations().stream().anyMatch(s -> s.contains("trailing bytes")));

        StringBuilder pad = new StringBuilder(270_000);
        pad.append("{\"pad\":\"");
        for (int i = 0; i < 265_000; i++) {
            pad.append((char) ('a' + (i % 26)));
        }
        pad.append("\",\"license\":\"AGPL-3.0-only\"}");
        byte[] bigMeta = buildZip(new String[][] {
                {"manifest.json", pad.toString()},
                {"consent.json", "{\"statement\":\"ok\"}"},
                {"consent_audio.wav", "RIFF1234WAVE"}
        });
        Assert.assertTrue(
                DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(bigMeta, true, 100L)
                        .violations().stream().anyMatch(s -> s.contains("metadata exceeds")));
    }

    @Test
    public void validatesKaraokeAssTagsAndDetectsStrayCjkThaiSpaces() {
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyKaraokeAssNoStrayCjkThaiSpaces(null).valid());
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyKaraokeAssNoStrayCjkThaiSpaces("  ").valid());

        String cleanAss = "Comment: 0,0:00:00.00,0:00:01.00,Default,,0,0,0,,ignored\n"
                + "Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,{\\kf40}\u4F60{\\KF50}\u597D Hello world";
        DubbingSentenceRetentionAndPersonaOracle.KaraokeAssVerdict ok =
                DubbingSentenceRetentionAndPersonaOracle.verifyKaraokeAssNoStrayCjkThaiSpaces(cleanAss);
        Assert.assertTrue(ok.valid());
        Assert.assertEquals(ok.dialogueLinesChecked(), 1);
        Assert.assertEquals(ok.kfTagCount(), 2);

        String dirtyAss = "Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,{\\KF0}\u4F60  {\\kf-5}\u597D \\h "
                + "{\\kfx}{\\kf999999999999}{\\kf2147483647}{\\kf1}{\\K2}\u0E01\t\u0E02 {unclosed\n"
                + "Dialogue: 0,0:00:02.00,0:00:03.00,Default,,0,0,0,,{\\k0}\u3400\u3000\u3401\n"
                + "Dialogue: short";
        DubbingSentenceRetentionAndPersonaOracle.KaraokeAssVerdict bad =
                DubbingSentenceRetentionAndPersonaOracle.verifyKaraokeAssNoStrayCjkThaiSpaces(dirtyAss);
        Assert.assertFalse(bad.valid());
        Assert.assertEquals(bad.dialogueLinesChecked(), 3);
        Assert.assertEquals(bad.straySpaceCount(), 4);
        Assert.assertTrue(bad.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ASS_NON_MONOTONIC_KF)));
        Assert.assertTrue(bad.violations().stream()
                .anyMatch(s -> s.contains(DubbingSentenceRetentionAndPersonaOracle.CODE_ASS_STRAY_CJK_THAI_SPACE)));
    }

    @Test
    public void coversAudioFormatsCentralDirectoryAndJsonEdgeCases() throws IOException {
        byte[] consent = "{\"statement\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
        byte[] wav = "RIFF1234WAVE".getBytes(StandardCharsets.UTF_8);
        byte[][] validAudios = {
            "OggS1234".getBytes(StandardCharsets.UTF_8),
            "OggS1234".getBytes(StandardCharsets.UTF_8),
            "ADIF1234".getBytes(StandardCharsets.UTF_8),
            new byte[] {(byte) 0xFF, (byte) 0xF1, 0x00, 0x00},
            new byte[] {(byte) 0xFF, (byte) 0xFB, 0x00, 0x00},
            new byte[] {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 0x00},
        };
        String[] validNames = {
            "consent_audio.ogg", "consent_audio.opus", "consent_audio.aac",
            "consent_audio.aac", "consent_audio.mp3", "consent_audio.webm"
        };
        for (int i = 0; i < validNames.length; i++) {
            byte[] z = buildZipBytes(new String[] {"consent.json", validNames[i]}, new byte[][] {consent, validAudios[i]});
            Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(z, true, 100L).consentComplete(), validNames[i]);
        }
        String[] badAudioNames = {"consent_audio.ogg", "consent_audio.flac", "consent_audio.m4a", "consent_audio.aac", "consent_audio.webm", "consent_audio.wav", "consent_audio.m4a", "consent_audio.txt"};
        byte[][] badAudios = {
            "NOPE".getBytes(StandardCharsets.UTF_8),
            "NOPE".getBytes(StandardCharsets.UTF_8),
            "1234NOPE".getBytes(StandardCharsets.UTF_8),
            "NOPE".getBytes(StandardCharsets.UTF_8),
            "NOPE".getBytes(StandardCharsets.UTF_8),
            "RIFF".getBytes(StandardCharsets.UTF_8),
            "1234".getBytes(StandardCharsets.UTF_8),
            wav,
        };
        for (int i = 0; i < badAudioNames.length; i++) {
            byte[] z = buildZipBytes(new String[] {"consent.json", badAudioNames[i]}, new byte[][] {consent, badAudios[i]});
            Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(z, true, 100L).consentComplete(), badAudioNames[i]);
        }

        // Empty EOCD, missing EOCD, corrupt CD, and Unix symlink bit
        byte[] emptyEocd = new byte[22];
        emptyEocd[0] = 'P';
        emptyEocd[1] = 'K';
        emptyEocd[2] = 0x05;
        emptyEocd[3] = 0x06;
        Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(emptyEocd, true, 100L).valid());

        byte[] baseZip = buildZipBytes(new String[] {"consent.json", "consent_audio.wav"}, new byte[][] {consent, wav});
        byte[] noEocd = java.util.Arrays.copyOf(baseZip, baseZip.length - 10);
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(noEocd, true, 100L)
                .violations().stream().anyMatch(s -> s.contains("missing EOCD")));

        int cdPos = -1;
        for (int i = 0; i + 4 <= baseZip.length; i++) {
            if (baseZip[i] == 'P' && baseZip[i + 1] == 'K' && baseZip[i + 2] == 0x01 && baseZip[i + 3] == 0x02) {
                cdPos = i;
                break;
            }
        }
        Assert.assertTrue(cdPos >= 0);
        byte[] symlinkZip = baseZip.clone();
        symlinkZip[cdPos + 5] = 3;
        symlinkZip[cdPos + 40] = (byte) 0xFF;
        symlinkZip[cdPos + 41] = (byte) 0xA1;
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(symlinkZip, true, 100L)
                .violations().stream().anyMatch(s -> s.contains("symlink entry")));

        byte[] corruptCd = baseZip.clone();
        corruptCd[cdPos] = 0;
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(corruptCd, true, 100L)
                .violations().stream().anyMatch(s -> s.contains("corrupt central directory")));

        // JSON parser edge cases + license variants + control-char zip paths
        String[] badJsonPayloads = {
            "[]", "{} x", "{bad:1}", "{\"a\" 1}", "{\"a\":}", "{\"a\":1 \"b\":2}",
            "{\"a\":\"\\x\"}", "{\"a\":\"\\u12\"}", "{\"a\":\"\\u12zz\"}",
            "{\"a\":\"unterminated", "{\"a\":[\"unclosed", "{\"preview_only\":\"yes\",\"watermarked\":1}"
        };
        for (String payload : badJsonPayloads) {
            byte[] z = buildZip(new String[][] {{"manifest.json", payload}, {"consent.json", "{\"statement\":\"ok\"}"}, {"consent_audio.wav", "RIFF1234WAVE"}});
            Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(z, true, 100L).valid(), payload);
        }
        String okComplexJson = "{\"a\":\"\\b\\f\\n\\r\\t\\\\\\/\\\"\",\"b\":[{\"k\":\"}\"}],\"license\":\"\",\"preview_only\":false}";
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(
                buildZip(new String[][] {{"manifest.json", okComplexJson}, {"consent.json", "{\"statement\":\"ok\"}"}, {"consent_audio.wav", "RIFF1234WAVE"}}),
                true, 100L).valid());
        Assert.assertTrue(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(
                buildZip(new String[][] {{"manifest.json", "{}"}, {"consent.json", "{\"statement\":\"ok\"}"}, {"consent_audio.wav", "RIFF1234WAVE"}}),
                true, 100L).valid());
        for (String lic : new String[] {"Llama 3", "CC_BY_NC", "AGPLv3"}) {
            byte[] z = buildZip(new String[][] {{"manifest.json", "{\"license\":\"" + lic + "\"}"}, {"consent.json", "{\"statement\":\"ok\"}"}, {"consent_audio.wav", "RIFF1234WAVE"}});
            Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(z, true, 150_000L).valid(), lic);
        }
        byte[] ctrlPath = buildZip(new String[][] {{"a\u007fb", "x"}, {"consent.json", "{\"statement\":\"ok\"}"}, {"consent_audio.wav", "RIFF1234WAVE"}});
        Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(ctrlPath, true, 100L).valid());
        byte[] dirConsent = buildZip(new String[][] {{"consent.json/", ""}, {"consent_audio.wav", "RIFF1234WAVE"}});
        Assert.assertFalse(DubbingSentenceRetentionAndPersonaOracle.verifyOvsvoicePersonaZip(dirConsent, true, 100L).consentComplete());

        // Extended script copy check & Ext-B karaoke surrogate space
        DubbingSentenceRetentionAndPersonaOracle.DubBatchVerdict scriptVerdict =
                DubbingSentenceRetentionAndPersonaOracle.auditDubBatchCompleteness(List.of(
                        new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(1, "\u1780\u1000", "\u1780\u1000", "km", "en", true, 1000L, 500L, false),
                        new DubbingSentenceRetentionAndPersonaOracle.DubLineRecord(2, "\uAC00\u3042", "\uAC00\u3042", "ko", "ja", true, 1000L, 500L, false)));
        Assert.assertEquals(scriptVerdict.untranslatedLines(), 2);
        DubbingSentenceRetentionAndPersonaOracle.KaraokeAssVerdict extB =
                DubbingSentenceRetentionAndPersonaOracle.verifyKaraokeAssNoStrayCjkThaiSpaces(
                        "Dialogue: 0,0:00:00.00,0:00:01.00,Default,,0,0,0,,{\\kts10}{\\k}\uD840\uDC00 \uD840\uDC01");
        Assert.assertFalse(extB.valid());
        Assert.assertEquals(extB.straySpaceCount(), 1);
    }

    private static byte[] buildZip(String[][] entries) throws IOException {
        String[] names = new String[entries.length];
        byte[][] payloads = new byte[entries.length][];
        for (int i = 0; i < entries.length; i++) {
            names[i] = entries[i][0];
            payloads[i] = entries[i][1].getBytes(StandardCharsets.UTF_8);
        }
        return buildZipBytes(names, payloads);
    }

    private static byte[] buildZipBytes(String[] names, byte[][] payloads) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            for (int i = 0; i < names.length; i++) {
                ZipEntry e = new ZipEntry(names[i]);
                zos.putNextEntry(e);
                zos.write(payloads[i]);
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }
}
