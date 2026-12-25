package com.shaft.capture.generate;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Generates a single-file, zero-network offline HTML Interactive Evidence Review Page
 * ({@code evidence-review.html}) with strict CSP, {@code shaft-monochrome-v1} dark/light tokens,
 * VDC verification badges, direct local video &amp; 3x2 look-sheet viewer, and a {@code C1..Cn} /
 * {@code F1..Fn} multi-mark prompt composer ("Copy Agent Fix Instruction") (#8612 / #8613).
 */
public final class EvidenceReviewPageGenerator {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Strict offline Content-Security-Policy blocking all remote scripts, fonts, and uploads. */
    public static final String OFFLINE_CSP =
            "default-src 'none'; img-src data: blob: 'self'; media-src 'self'; "
                    + "style-src 'unsafe-inline'; script-src 'unsafe-inline'";

    private static final String HTML_HEAD_PREFIX = """
            <!doctype html>
            <html lang="en" data-theme="shaft-monochrome-v1">
            <head>
              <meta charset="utf-8">
              <meta http-equiv="Content-Security-Policy" content=\"""";
    private static final String HTML_TITLE_PREFIX = """
            ">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>SHAFT Evidence Review — """;
    private static final String HTML_STYLES_AND_HEADER = """
            </title>
              <style>
                :root { color-scheme: light dark; --bg:#f7f8fa; --surface:#ffffff; --ink:#111318; --muted:#5a6270; --border:#d8dde6; --accent:#111318; --pass:#0e7a4b; --fail:#b42318; --warn:#9a6700; }
                @media (prefers-color-scheme: dark) { :root { --bg:#0d1015; --surface:#151922; --ink:#f3f5f8; --muted:#9aa3b2; --border:#2a3140; --accent:#e8edf5; --pass:#34d399; --fail:#f87171; --warn:#fbbf24; } }
                * { box-sizing: border-box; }
                body { margin: 0; font-family: ui-sans-serif, system-ui, -apple-system, sans-serif; background: var(--bg); color: var(--ink); line-height: 1.45; }
                header { padding: 14px 20px; border-bottom: 1px solid var(--border); background: var(--surface); display: flex; justify-content: space-between; align-items: center; }
                .layout { display: grid; grid-template-columns: 320px 1fr; gap: 16px; padding: 16px; max-width: 1440px; margin: 0 auto; }
                @media (max-width: 900px) { .layout { grid-template-columns: 1fr; } }
                .panel { background: var(--surface); border: 1px solid var(--border); border-radius: 8px; padding: 14px; }
                .badge { display: inline-block; font-size: 11px; font-weight: 700; padding: 2px 8px; border-radius: 999px; border: 1px solid var(--border); margin: 3px 4px 3px 0; }
                .badge.measured { color: var(--pass); border-color: var(--pass); }
                .badge.not_measured { color: var(--fail); border-color: var(--fail); }
                .badge.unverified { color: var(--warn); border-color: var(--warn); }
                .mark-btn { display: block; width: 100%; text-align: left; padding: 8px 10px; margin: 6px 0; background: var(--bg); color: var(--ink); border: 1px solid var(--border); border-radius: 6px; cursor: pointer; font: inherit; }
                .mark-btn.fail { border-left: 3px solid var(--fail); }
                .viewport { position: relative; background: #000; border-radius: 6px; overflow: hidden; }
                video { width: 100%; display: block; max-height: 460px; }
                .safe-zone { position: absolute; inset: 8% 10%; border: 1px dashed rgba(255,255,255,.55); pointer-events: none; display: none; }
                .safe-zone.on { display: block; }
                .look-img { width: 100%; border-radius: 6px; border: 1px solid var(--border); margin-top: 10px; }
                textarea { width: 100%; min-height: 110px; padding: 10px; border-radius: 6px; border: 1px solid var(--border); background: var(--bg); color: var(--ink); font-family: ui-monospace, monospace; font-size: 12px; }
                .btn { padding: 8px 14px; border-radius: 6px; border: 1px solid var(--accent); background: var(--accent); color: var(--bg); font-weight: 700; cursor: pointer; }
                .toolbar { display: flex; gap: 8px; align-items: center; margin: 10px 0; flex-wrap: wrap; }
                input[type="text"] { flex: 1; min-width: 200px; padding: 7px 10px; border-radius: 6px; border: 1px solid var(--border); background: var(--bg); color: var(--ink); }
              </style>
            </head>
            <body>
              <header>
                <div><strong>SHAFT Offline Evidence Review</strong> · <span>""";
    private static final String HTML_AFTER_HEADER = """
            </span></div>
                <div><button type="button" class="btn" id="toggleSafeZone">Toggle Safe-Area Guide</button></div>
              </header>
              <div class="layout">
                <aside class="panel">
                  <h3>VDC Checks</h3>
                  <div>""";
    private static final String HTML_AFTER_BADGES = """
            </div>
                  <h3>Timeline Marks (C1..Cn / F1..Fn)</h3>
                  <div id="marksList">""";
    private static final String HTML_AFTER_MARKS = """
            </div>
                </aside>
                <main class="panel">
                  """;
    private static final String HTML_FOOTER = """
                  <h3>Multi-Mark Agent Fix Composer</h3>
                  <div class="toolbar">
                    <input id="markNote" type="text" placeholder="Optional note appended when clicking a mark...">
                    <button type="button" class="btn" id="copyBtn">Copy Agent Fix Instruction</button>
                  </div>
                  <textarea id="promptBox" readonly aria-label="Agent Fix Instruction"></textarea>
                </main>
              </div>
              <script>
                (function () {
                  const rows = [];
                  const box = document.getElementById('promptBox');
                  const note = document.getElementById('markNote');
                  const render = () => {
                    box.value = rows.length ? 'Fix the SHAFT failure using these reviewed evidence marks:\\n' + rows.join('\\n') : '';
                  };
                  document.querySelectorAll('.mark-btn').forEach(btn => {
                    btn.addEventListener('click', () => {
                      const id = btn.getAttribute('data-id') || 'C1';
                      const ts = btn.getAttribute('data-ts') || '00:00.000';
                      const sel = btn.getAttribute('data-sel') || 'unknown';
                      const extra = (note.value || btn.getAttribute('data-summary') || '').trim();
                      rows.push('[' + id + ' @ ' + ts + ' selector=' + sel + '] ' + extra);
                      note.value = '';
                      render();
                    });
                  });
                  const toggle = document.getElementById('toggleSafeZone');
                  const zone = document.getElementById('safeZone');
                  if (toggle && zone) toggle.addEventListener('click', () => zone.classList.toggle('on'));
                  const copyBtn = document.getElementById('copyBtn');
                  if (copyBtn) copyBtn.addEventListener('click', () => {
                    if (navigator.clipboard && box.value) navigator.clipboard.writeText(box.value);
                  });
                })();
              </script>
            </body>
            </html>
            """;

    private EvidenceReviewPageGenerator() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Immutable step/failure mark shown in the left rail and mark-and-copy composer.
     *
     * @param id        short mark id ({@code C1..Cn} or {@code F1..Fn})
     * @param timestamp formatted timestamp (e.g. {@code 00:04.200})
     * @param selector  element locator or context label
     * @param summary   step or failure summary
     * @param failed    true for failure assertions ({@code F*}), false for step clips ({@code C*})
     */
    public record EvidenceMark(
            String id,
            String timestamp,
            String selector,
            String summary,
            boolean failed) {
    }

    /**
     * Immutable VDC check badge rendered in the left rail.
     *
     * @param name   check identifier
     * @param state  {@code measured}, {@code not_measured}, or {@code unverified}
     * @param detail short explanation
     */
    public record VdcCheckBadge(String name, String state, String detail) {
    }

    /**
     * Generation result returned to CLI and MCP callers.
     *
     * @param outputFile  written HTML file path
     * @param runId       resolved run identifier
     * @param marksCount  number of {@code C*}/{@code F*} marks included
     * @param checksCount number of VDC check badges included
     * @param written     true if the file was created or overwritten
     */
    public record GenerationResult(
            Path outputFile,
            String runId,
            int marksCount,
            int checksCount,
            boolean written) {
    }

    /**
     * Scans {@code runDir} for execution summaries, VDC evidence receipts, failure clips, and
     * 3x2 look contact sheets, and writes standalone {@code <runId>-evidence-review.html}.
     *
     * @param runDir    directory containing run artifacts
     * @param overwrite whether an existing HTML review file may be replaced
     * @return structured generation result
     * @throws IOException when {@code runDir} is missing or cannot be read/written
     */
    public static GenerationResult generate(Path runDir, boolean overwrite) throws IOException {
        Path normalized = runDir.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(normalized) || !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Run directory does not exist: " + normalized);
        }
        Path dirName = normalized.getFileName();
        String runId = sanitizeRunId(dirName == null ? "run" : dirName.toString());
        Path outFile = normalized.resolve(runId + "-evidence-review.html");
        if (Files.isSymbolicLink(outFile)) {
            throw new IOException("Refusing to write symlinked review page: " + outFile);
        }
        List<EvidenceMark> marks = collectMarks(normalized);
        List<VdcCheckBadge> badges = collectVdcBadges(normalized);
        if (Files.exists(outFile, LinkOption.NOFOLLOW_LINKS) && !overwrite) {
            return new GenerationResult(outFile, runId, marks.size(), badges.size(), false);
        }
        String videoFile = findRelativeArtifact(normalized, ".mp4");
        String lookSheet = findRelativeArtifact(normalized, "-look-3x2.png");
        String html = renderHtml(runId, videoFile, lookSheet, marks, badges);
        Files.writeString(outFile, html, StandardCharsets.UTF_8);
        return new GenerationResult(outFile, runId, marks.size(), badges.size(), true);
    }

    /**
     * Renders the standalone offline HTML review page string in a single pass with zero chained
     * placeholder replacement (preventing template token injection) and strict local filename validation.
     *
     * @param runId     run identifier
     * @param videoFile optional safe local relative MP4 filename in the same folder
     * @param lookSheet optional safe local relative 3x2 PNG filename in the same folder
     * @param marks     step and failure marks ({@code C1..Cn}, {@code F1..Fn})
     * @param badges    VDC check badges
     * @return standalone single-file HTML document
     */
    public static String renderHtml(
            String runId,
            @Nullable String videoFile,
            @Nullable String lookSheet,
            List<EvidenceMark> marks,
            List<VdcCheckBadge> badges) {
        String safeRunId = escapeHtml(runId == null || runId.isBlank() ? "run" : runId);
        return String.join("", List.of(
                HTML_HEAD_PREFIX, OFFLINE_CSP,
                HTML_TITLE_PREFIX, safeRunId,
                HTML_STYLES_AND_HEADER, safeRunId,
                HTML_AFTER_HEADER, renderBadges(badges),
                HTML_AFTER_MARKS_BADGE_SEP, renderMarks(marks),
                HTML_AFTER_MARKS, renderVideoSection(validateLocalRelativeMedia(videoFile)),
                "\n", renderLookSheetSection(validateLocalRelativeMedia(lookSheet)),
                "\n", HTML_FOOTER));
    }

    private static final String HTML_AFTER_MARKS_BADGE_SEP = HTML_AFTER_BADGES;

    static @Nullable String validateLocalRelativeMedia(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (String segment : trimmed.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment) || !isSafeMediaSegment(segment)) {
                throw new IllegalArgumentException("Media reference must be a safe local relative path: " + trimmed);
            }
        }
        return trimmed;
    }

    private static boolean isSafeMediaSegment(String segment) {
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            boolean allowed = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            if (!allowed) {
                return false;
            }
        }
        return true;
    }

    private static List<EvidenceMark> collectMarks(Path runDir) {
        List<EvidenceMark> marks = new ArrayList<>();
        Path summary = runDir.resolve("execution-summary.json");
        if (Files.isRegularFile(summary, LinkOption.NOFOLLOW_LINKS)) {
            parseExecutionSummaryMarks(summary, marks);
        }
        if (marks.isEmpty()) {
            marks.add(new EvidenceMark("C1", "00:00.000", "run-start", "Session start checkpoint", false));
        }
        return marks;
    }

    private static void parseExecutionSummaryMarks(Path summaryFile, List<EvidenceMark> out) {
        try {
            JsonNode root = MAPPER.readTree(Files.readString(summaryFile, StandardCharsets.UTF_8));
            int stepIdx = 1;
            int failIdx = 1;
            for (JsonNode testCase : root.path("cases")) {
                String status = testCase.path("status").asText("");
                String name = testCase.path("methodName").asText(testCase.path("displayName").asText("case"));
                String selector = testCase.path("selector").asText(name);
                if ("FAILED".equalsIgnoreCase(status)) {
                    out.add(new EvidenceMark(
                            "F" + failIdx++,
                            testCase.path("timestamp").asText("00:00.000"),
                            selector,
                            testCase.path("failureHeadline").asText("Failure in " + name),
                            true));
                } else {
                    out.add(new EvidenceMark(
                            "C" + stepIdx++,
                            testCase.path("timestamp").asText("00:00.000"),
                            selector,
                            name,
                            false));
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall back to default marker when summary JSON is malformed.
        }
    }

    private static List<VdcCheckBadge> collectVdcBadges(Path runDir) {
        List<VdcCheckBadge> badges = new ArrayList<>();
        String receiptName = findRelativeArtifact(runDir, "-vdc-evidence.json");
        if (receiptName != null) {
            parseVdcReceipt(runDir.resolve(receiptName), badges);
        }
        if (badges.isEmpty()) {
            badges.add(new VdcCheckBadge("visual_layout_correctness", "unverified", "Inspect look sheet manually"));
        }
        return badges;
    }

    private static void parseVdcReceipt(Path receiptFile, List<VdcCheckBadge> out) {
        try {
            JsonNode root = MAPPER.readTree(Files.readString(receiptFile, StandardCharsets.UTF_8));
            for (JsonNode check : root.path("verification")) {
                out.add(new VdcCheckBadge(
                        check.path("name").asText("check"),
                        check.path("state").asText("not_measured"),
                        check.path("detail").asText("")));
            }
            for (JsonNode unverified : root.path("unverified")) {
                out.add(new VdcCheckBadge(unverified.asText("visual"), "unverified", "Inspect look sheet"));
            }
        } catch (IOException | RuntimeException ignored) {
            // Malformed receipt leaves unverified fallback badge.
        }
    }

    private static @Nullable String findRelativeArtifact(Path dir, String suffix) {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> !Files.isSymbolicLink(p) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .map(EvidenceReviewPageGenerator::fileNameOf)
                    .filter(name -> name.toLowerCase(Locale.ROOT).endsWith(suffix))
                    .sorted(Comparator.naturalOrder())
                    .findFirst()
                    .orElse(null);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static String fileNameOf(Path p) {
        Path fn = p.getFileName();
        return fn == null ? "" : fn.toString();
    }

    private static String renderBadges(List<VdcCheckBadge> badges) {
        List<String> parts = new ArrayList<>(badges.size());
        for (VdcCheckBadge b : badges) {
            String css = switch (b.state().toLowerCase(Locale.ROOT)) {
                case "measured" -> "measured";
                case "not_measured" -> "not_measured";
                default -> "unverified";
            };
            String label = switch (css) {
                case "measured" -> "MEASURED PASS";
                case "not_measured" -> "NOT_MEASURED FAIL";
                default -> "UNVERIFIED — INSPECT LOOK SHEET";
            };
            parts.add(String.join("", List.of(
                    "<span class=\"badge ", css, "\" title=\"", escapeHtml(b.detail()), "\">",
                    escapeHtml(b.name()), ": ", label, "</span>")));
        }
        return String.join("", parts);
    }

    private static String renderMarks(List<EvidenceMark> marks) {
        List<String> parts = new ArrayList<>(marks.size());
        for (EvidenceMark m : marks) {
            String cls = m.failed() ? "mark-btn fail" : "mark-btn";
            String id = escapeHtml(m.id());
            String ts = escapeHtml(m.timestamp());
            String sel = escapeHtml(m.selector());
            String sum = escapeHtml(m.summary());
            parts.add(String.join("", List.of(
                    "<button type=\"button\" class=\"", cls,
                    "\" data-id=\"", id,
                    "\" data-ts=\"", ts,
                    "\" data-sel=\"", sel,
                    "\" data-summary=\"", sum,
                    "\"><strong>", id, "</strong> @ ", ts, " · ", sum, "</button>")));
        }
        return String.join("", parts);
    }

    private static String renderVideoSection(@Nullable String videoFile) {
        if (videoFile == null) {
            return "<p>No local failure video clip attached in this run directory.</p>";
        }
        return String.join("", List.of(
                "<div class=\"viewport\"><video controls preload=\"metadata\" src=\"",
                escapeHtml(videoFile),
                "\"></video><div id=\"safeZone\" class=\"safe-zone\"></div></div>"));
    }

    private static String renderLookSheetSection(@Nullable String lookSheet) {
        if (lookSheet == null) {
            return "";
        }
        return String.join("", List.of(
                "<h3>3x2 Keyframe Look Sheet</h3><img class=\"look-img\" alt=\"3x2 failure look sheet\" src=\"",
                escapeHtml(lookSheet), "\">"));
    }

    private static String sanitizeRunId(String raw) {
        String safe = raw.replaceAll("[^A-Za-z0-9._-]", "_");
        return safe.isBlank() ? "run" : safe;
    }

    private static String escapeHtml(String raw) {
        return raw.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
