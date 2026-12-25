package com.shaft.capture.generate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvidenceReviewPageGeneratorTest {

    @Test
    void generatesOfflineSingleFileHtmlWithStrictCspAndZeroExternalUrls(@TempDir Path temp) throws Exception {
        Path runDir = Files.createDirectories(temp.resolve("run-42"));
        Files.writeString(runDir.resolve("execution-summary.json"), """
                {
                  "cases": [
                    {"status": "PASSED", "methodName": "openCheckout", "selector": "#open", "timestamp": "00:01.000"},
                    {"status": "FAILED", "methodName": "submitOrder", "selector": "#checkout-btn", "timestamp": "00:04.200", "failureHeadline": "Button occluded"}
                  ]
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(runDir.resolve("case-vdc-evidence.json"), """
                {
                  "status": "ok",
                  "outputIdentity": "120:999",
                  "verification": [
                    {"name": "clip_stream_probe", "state": "measured", "passed": true, "detail": "1280x720"},
                    {"name": "audio_probe", "state": "not_measured", "passed": false, "detail": "no audio"}
                  ],
                  "unverified": ["visual_layout_correctness"]
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(runDir.resolve("case-failure-clip.mp4"), "stub-mp4", StandardCharsets.UTF_8);
        Files.writeString(runDir.resolve("case-look-3x2.png"), "stub-png", StandardCharsets.UTF_8);

        EvidenceReviewPageGenerator.GenerationResult first = EvidenceReviewPageGenerator.generate(runDir, false);
        assertTrue(first.written());
        assertEquals("run-42", first.runId());
        assertEquals(2, first.marksCount());
        assertEquals(3, first.checksCount());

        String html = Files.readString(first.outputFile(), StandardCharsets.UTF_8);
        assertTrue(html.contains(EvidenceReviewPageGenerator.OFFLINE_CSP));
        assertTrue(html.contains("shaft-monochrome-v1"));
        assertTrue(html.contains("Copy Agent Fix Instruction"));
        assertTrue(html.contains("MEASURED PASS"));
        assertTrue(html.contains("NOT_MEASURED FAIL"));
        assertTrue(html.contains("UNVERIFIED — INSPECT LOOK SHEET"));
        assertTrue(html.contains("data-id=\"C1\""));
        assertTrue(html.contains("data-id=\"F1\""));
        assertTrue(html.contains("case-failure-clip.mp4"));
        assertTrue(html.contains("case-look-3x2.png"));
        assertFalse(html.contains("http://"), "Offline review page must not reference external http URLs");
        assertFalse(html.contains("https://"), "Offline review page must not reference external https URLs");

        // Second call without overwrite does not rewrite
        EvidenceReviewPageGenerator.GenerationResult skipped = EvidenceReviewPageGenerator.generate(runDir, false);
        assertFalse(skipped.written());

        // Overwrite rewrites cleanly
        EvidenceReviewPageGenerator.GenerationResult overwritten = EvidenceReviewPageGenerator.generate(runDir, true);
        assertTrue(overwritten.written());

        assertThrows(IOException.class, () -> EvidenceReviewPageGenerator.generate(temp.resolve("missing-dir"), false));

        String direct = EvidenceReviewPageGenerator.renderHtml("demo", null, null,
                List.of(new EvidenceReviewPageGenerator.EvidenceMark("C1", "00:00.100", "#a", "step", false)),
                List.of(new EvidenceReviewPageGenerator.VdcCheckBadge("clip", "measured", "ok")));
        assertTrue(direct.contains("No local failure video clip"));

        // Empty run directory falls back to default C1 mark and unverified badge
        Path emptyRun = Files.createDirectories(temp.resolve("empty-run"));
        EvidenceReviewPageGenerator.GenerationResult emptyRes = EvidenceReviewPageGenerator.generate(emptyRun, false);
        assertTrue(emptyRes.written());
        assertEquals(1, emptyRes.marksCount());
        assertEquals(1, emptyRes.checksCount());

        // Malformed JSON files degrade gracefully to defaults
        Path badJsonRun = Files.createDirectories(temp.resolve("bad-json"));
        Files.writeString(badJsonRun.resolve("execution-summary.json"), "{broken", StandardCharsets.UTF_8);
        Files.writeString(badJsonRun.resolve("x-vdc-evidence.json"), "{broken", StandardCharsets.UTF_8);
        assertTrue(EvidenceReviewPageGenerator.generate(badJsonRun, false).written());

        // Single-pass rendering prevents template token injection (__VIDEO__ / __MARKS__)
        String injected = EvidenceReviewPageGenerator.renderHtml(
                "run-__VIDEO__", "clip.mp4", "look.png",
                List.of(new EvidenceReviewPageGenerator.EvidenceMark("C1", "00:00.100", "__LOOK__", "__VIDEO__", false)),
                List.of(new EvidenceReviewPageGenerator.VdcCheckBadge("__MARKS__", "measured", "ok")));
        assertTrue(injected.contains("run-__VIDEO__"));
        assertTrue(injected.contains("data-sel=\"__LOOK__\""));

        // Unsafe external/traversal media paths are rejected
        for (String badMedia : List.of("https://evil.example/a.mp4", "//evil.example/a.mp4", "/etc/passwd", "../a.mp4", "a\\b.mp4")) {
            assertThrows(IllegalArgumentException.class,
                    () -> EvidenceReviewPageGenerator.renderHtml("demo", badMedia, null, List.of(), List.of()));
        }
    }

    @Test
    void rejectsEncodedTraversalAndNonAllowlistedMediaPaths() {
        for (String bad : List.of(
                "%2e%2e/a.mp4", "a%2fb.mp4", "a b.mp4", "a.mp4?x=1",
                "a.mp4#x", "./a.mp4", "sub/../a.mp4", "sub/./a.mp4", "a\u007fb.mp4")) {
            assertThrows(IllegalArgumentException.class,
                    () -> EvidenceReviewPageGenerator.renderHtml("demo", bad, null, List.of(), List.of()),
                    "Expected rejection for " + bad);
        }
        String ok = EvidenceReviewPageGenerator.renderHtml(
                "demo", "sub/clip-1.mp4", "sub/look_3x2.png", List.of(), List.of());
        assertTrue(ok.contains("sub/clip-1.mp4"));
        assertTrue(ok.contains("sub/look_3x2.png"));

        String escaped = EvidenceReviewPageGenerator.renderHtml(
                "   ", "   ", "",
                List.of(new EvidenceReviewPageGenerator.EvidenceMark("F1", "00:02.000", "<#a&\"'>", "fail 'x'", true)),
                List.of(new EvidenceReviewPageGenerator.VdcCheckBadge("b1", "unverified", "pending")));
        assertTrue(escaped.contains("SHAFT Evidence Review"));
        assertTrue(escaped.contains(">run<") || escaped.contains("run</title>"));
        assertTrue(escaped.contains("&lt;#a&amp;&quot;&#39;&gt;"));
        assertTrue(escaped.contains("UNVERIFIED"));
    }
}
