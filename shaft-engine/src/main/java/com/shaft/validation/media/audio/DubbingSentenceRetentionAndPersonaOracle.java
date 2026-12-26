package com.shaft.validation.media.audio;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pure-JDK 17 media QA oracle for multilingual dubbing sentence retention,
 * own-voice persona archive (.ovsvoice) safety &amp; SPDX license gating,
 * and karaoke ASS caption hygiene. Zero external dependencies, linear O(N)
 * scanning (no backtracking regexes), defensive record copies (SpotBugs clean).
 *
 * <p>Clean-room implementation authored for Automatest SHAFT Engine (#8673).</p>
 */
public final class DubbingSentenceRetentionAndPersonaOracle {

    /** Verdict status when all checks pass with zero defects. */
    public static final String VERDICT_READY_CLEAN = "READY_CLEAN";
    /** Verdict status when one or more defects or violations are reported. */
    public static final String VERDICT_NEEDS_ATTENTION = "NEEDS_ATTENTION";

    /** Defect code when translated line drops one or more source sentences. */
    public static final String CODE_SENTENCE_DROPPED = "SENTENCE_DROPPED_5019_5020";
    /** Defect code when cross-language line copies translatable source text verbatim. */
    public static final String CODE_UNTRANSLATED_COPY = "UNTRANSLATED_COPY_5017";
    /** Defect code when a dubbing line has no rendered audio. */
    public static final String CODE_UNSPOKEN_LINE = "UNSPOKEN_LINE_5009";
    /** Defect code when rendered speech overruns or truncates to its slot duration. */
    public static final String CODE_SPEECH_OVERRUN_CUTOFF = "SPEECH_OVERRUN_CUTOFF_5014";
    /** Violation code when a preview-only persona archive lacks a watermark. */
    public static final String CODE_PREVIEW_WATERMARK_REQUIRED = "PREVIEW_WATERMARK_REQUIRED_409";
    /** Violation code when a persona archive exceeds entry, size, or compression ratio limits. */
    public static final String CODE_ZIP_LIMIT_EXCEEDED = "ZIP_LIMIT_EXCEEDED";
    /** Violation code when a persona archive entry uses an unsafe or traversal path. */
    public static final String CODE_ZIP_PATH_TRAVERSAL = "ZIP_PATH_TRAVERSAL";
    /** Violation code when 3-part own-voice consent artifacts are incomplete. */
    public static final String CODE_CONSENT_INCOMPLETE = "CONSENT_INCOMPLETE";
    /** Violation code when an archive declares a firewalled license for the target distribution. */
    public static final String CODE_LICENSE_BLOCKED = "LICENSE_BLOCKED";
    /** Violation code when a karaoke ASS {@code \kf} tag is non-positive, invalid, or overflows. */
    public static final String CODE_ASS_NON_MONOTONIC_KF = "ASS_NON_MONOTONIC_KF";
    /** Violation code when a stray space or tab separates adjacent CJK or Thai characters. */
    public static final String CODE_ASS_STRAY_CJK_THAI_SPACE = "ASS_STRAY_CJK_THAI_SPACE_5007";

    /** Maximum allowed entries inside an {@code .ovsvoice} persona zip archive. */
    public static final int MAX_PERSONA_ZIP_ENTRIES = 32;
    /** Maximum allowed total uncompressed bytes (50 MiB) inside a persona zip archive. */
    public static final long MAX_PERSONA_UNCOMPRESSED_BYTES = 50L * 1024L * 1024L;
    /** Maximum allowed compression ratio per entry or overall archive. */
    public static final double MAX_PERSONA_COMPRESSION_RATIO = 12.0d;
    /** Annual active user cap for Higgs Audio 2 / Llama 3 Community License. */
    public static final long HIGGS_AUDIO_2_MAU_CAP = 100_000L;

    private static final int READ_BUF_BYTES = 8192;
    private static final int MAX_ENTRY_PREVIEW_BYTES = 256 * 1024;
    private static final int ASS_DIALOGUE_TEXT_COMMA_INDEX = 9;

    private DubbingSentenceRetentionAndPersonaOracle() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Input record describing one source/translated dubbing line and its audio slot timing.
     *
     * @param lineIndex zero- or one-based line index reported in defects
     * @param sourceText source utterance text
     * @param translatedText translated utterance text
     * @param sourceLang BCP-47/ISO source language code
     * @param targetLang BCP-47/ISO target language code
     * @param audioRendered whether audio synthesis produced output for this line
     * @param slotDurationMs target slot duration in milliseconds
     * @param speechDurationMs synthesized speech duration in milliseconds
     * @param truncatedToSlot whether synthesized speech was clipped to fit the slot
     */
    public record DubLineRecord(
            int lineIndex,
            String sourceText,
            String translatedText,
            String sourceLang,
            String targetLang,
            boolean audioRendered,
            long slotDurationMs,
            long speechDurationMs,
            boolean truncatedToSlot) {
        /** Normalizes nullable text and language fields to empty strings. */
        public DubLineRecord {
            sourceText = sourceText == null ? "" : sourceText;
            translatedText = translatedText == null ? "" : translatedText;
            sourceLang = sourceLang == null ? "" : sourceLang;
            targetLang = targetLang == null ? "" : targetLang;
        }
    }

    /**
     * Single defect raised during a dubbing batch completeness audit.
     *
     * @param lineIndex affected line index
     * @param code stable defect code constant
     * @param detail diagnostic detail string
     */
    public record LineDefect(int lineIndex, String code, String detail) {
        /** Validates code and normalizes nullable detail to empty string. */
        public LineDefect {
            Objects.requireNonNull(code, "code");
            detail = detail == null ? "" : detail;
        }
    }

    /**
     * Aggregate verdict returned by {@link #auditDubBatchCompleteness(List)}.
     *
     * @param status {@link #VERDICT_READY_CLEAN} or {@link #VERDICT_NEEDS_ATTENTION}
     * @param totalLines number of lines audited
     * @param droppedSentenceLines lines flagged with {@link #CODE_SENTENCE_DROPPED}
     * @param untranslatedLines lines flagged with {@link #CODE_UNTRANSLATED_COPY}
     * @param unspokenLines lines flagged with {@link #CODE_UNSPOKEN_LINE}
     * @param overrunCutoffLines lines flagged with {@link #CODE_SPEECH_OVERRUN_CUTOFF}
     * @param defects immutable list of all raised defects
     */
    public record DubBatchVerdict(
            String status,
            int totalLines,
            int droppedSentenceLines,
            int untranslatedLines,
            int unspokenLines,
            int overrunCutoffLines,
            List<LineDefect> defects) {
        /** Seals defects immutably. */
        public DubBatchVerdict {
            Objects.requireNonNull(status, "status");
            defects = defects == null ? List.of() : List.copyOf(defects);
        }

        /**
         * Returns {@code true} only when status is {@link #VERDICT_READY_CLEAN} and no defects exist.
         *
         * @return whether the batch is completely clean
         */
        public boolean isClean() {
            return VERDICT_READY_CLEAN.equals(status) && defects.isEmpty();
        }
    }

    /**
     * Aggregate verdict returned by {@link #verifyOvsvoicePersonaZip(byte[], boolean, long)}.
     *
     * @param valid {@code true} when zero violations occurred
     * @param status {@link #VERDICT_READY_CLEAN} or {@link #VERDICT_NEEDS_ATTENTION}
     * @param entryCount number of zip entries scanned
     * @param totalUncompressedBytes total uncompressed bytes read before stopping
     * @param maxObservedRatio highest compression ratio observed across entries or overall archive
     * @param consentComplete whether 3-part own-voice consent artifacts were complete
     * @param spdxLicense primary (or offending) SPDX license identifier found in metadata
     * @param violations immutable list of violation descriptions
     */
    public record PersonaZipVerdict(
            boolean valid,
            String status,
            int entryCount,
            long totalUncompressedBytes,
            double maxObservedRatio,
            boolean consentComplete,
            String spdxLicense,
            List<String> violations) {
        /** Normalizes license text and seals violations immutably. */
        public PersonaZipVerdict {
            Objects.requireNonNull(status, "status");
            spdxLicense = spdxLicense == null ? "" : spdxLicense;
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    /**
     * Aggregate verdict returned by {@link #verifyKaraokeAssNoStrayCjkThaiSpaces(String)}.
     *
     * @param valid {@code true} when zero violations occurred
     * @param dialogueLinesChecked number of {@code Dialogue:} lines inspected
     * @param kfTagCount total {@code \kf} tags parsed
     * @param straySpaceCount total stray spaces or tabs found between adjacent CJK or Thai characters
     * @param violations immutable list of violation descriptions
     */
    public record KaraokeAssVerdict(
            boolean valid,
            int dialogueLinesChecked,
            int kfTagCount,
            int straySpaceCount,
            List<String> violations) {
        /** Seals violations immutably. */
        public KaraokeAssVerdict {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    private static final class ZipScanState {
        final List<String> violations = new ArrayList<>();
        final Map<String, String> textEntries = new LinkedHashMap<>();
        int entryCount;
        long totalUncompressed;
        double maxRatio;
        boolean hasConsentJson;
        boolean hasConsentAudio;
    }

    /**
     * Linear O(N) multilingual sentence counter supporting Latin (. ! ?),
     * Arabic (U+061F, U+06D4), and CJK (U+3002, U+FF01, U+FF1F) sentence endings
     * without splitting inside filenames (report.pdf), URLs (https://a.b/c),
     * semver versions (v4.0.3), or decimals (3.14), keeping trailing quotes/brackets attached.
     *
     * @param text input text, or {@code null}
     * @return number of detected sentences
     */
    public static int countSentencesTokenSafe(@Nullable String text) {
        if (text == null) {
            return 0;
        }
        String s = text.strip();
        if (s.isEmpty()) {
            return 0;
        }
        int n = s.length();
        int count = 0;
        boolean hasContent = false;
        int tokenEnd = 0;
        int urlCoreEnd = 0;
        boolean inUrlToken = false;
        int i = 0;
        while (i < n) {
            char ch = s.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (i >= tokenEnd) {
                tokenEnd = findTokenEnd(s, i);
                inUrlToken = isUrlToken(s, i, tokenEnd);
                urlCoreEnd = inUrlToken ? trimTrailingDots(s, tokenEnd) : tokenEnd;
            }
            if (isAlwaysSentenceEnd(ch)) {
                if (hasContent) {
                    count++;
                    hasContent = false;
                }
                i = skipTrailingPunctuation(s, i + 1, false);
                continue;
            }
            if (ch == '.') {
                if ((inUrlToken && i < urlCoreEnd) || isBetweenAlnum(s, i)) {
                    hasContent = true;
                    i++;
                    continue;
                }
                if (hasContent) {
                    count++;
                    hasContent = false;
                }
                i = skipTrailingPunctuation(s, i + 1, true);
                continue;
            }
            if (!isClosingWrapper(ch)) {
                hasContent = true;
            }
            i++;
        }
        return hasContent ? count + 1 : count;
    }

    /**
     * Audits a batch of dubbed lines for dropped sentences, copied-untranslated
     * text, unspoken lines, and slot-overrun speech cutoffs.
     *
     * @param lines batch of dubbed line records, or {@code null}
     * @return aggregate {@link DubBatchVerdict}
     */
    public static DubBatchVerdict auditDubBatchCompleteness(@Nullable List<DubLineRecord> lines) {
        if (lines == null || lines.isEmpty()) {
            return new DubBatchVerdict(VERDICT_READY_CLEAN, 0, 0, 0, 0, 0, List.of());
        }
        List<DubLineRecord> snapshot = List.copyOf(lines);
        List<LineDefect> defects = new ArrayList<>();
        int dropped = 0;
        int untranslated = 0;
        int unspoken = 0;
        int overrun = 0;
        for (DubLineRecord line : snapshot) {
            if (checkDroppedSentence(line, defects)) {
                dropped++;
            }
            if (checkUntranslatedCopy(line, defects)) {
                untranslated++;
            }
            if (!line.audioRendered()) {
                unspoken++;
                defects.add(new LineDefect(line.lineIndex(), CODE_UNSPOKEN_LINE, "audio not rendered for line"));
            }
            if (line.truncatedToSlot() || (line.slotDurationMs() > 0L && line.speechDurationMs() > line.slotDurationMs())) {
                overrun++;
                defects.add(new LineDefect(
                        line.lineIndex(),
                        CODE_SPEECH_OVERRUN_CUTOFF,
                        "speechMs=" + line.speechDurationMs() + " > slotMs=" + line.slotDurationMs()
                                + ", truncated=" + line.truncatedToSlot()));
            }
        }
        String status = defects.isEmpty() ? VERDICT_READY_CLEAN : VERDICT_NEEDS_ATTENTION;
        return new DubBatchVerdict(status, snapshot.size(), dropped, untranslated, unspoken, overrun, defects);
    }

    /**
     * Linear {@link ZipInputStream} validator for {@code .ovsvoice} persona archives enforcing
     * zip-bomb limits, path traversal protection, 3-part own-voice consent,
     * preview watermark rules, and triple-stack SPDX license gating.
     *
     * @param zipBytes raw zip archive bytes, or {@code null}
     * @param commercialTarget whether the target distribution is commercial
     * @param annualActiveUsers reported annual active users for MAU-capped licenses
     * @return aggregate {@link PersonaZipVerdict}
     */
    public static PersonaZipVerdict verifyOvsvoicePersonaZip(
            byte @Nullable [] zipBytes,
            boolean commercialTarget,
            long annualActiveUsers) {
        if (zipBytes == null || zipBytes.length == 0) {
            return new PersonaZipVerdict(
                    false, VERDICT_NEEDS_ATTENTION, 0, 0L, 0.0d, false, "", List.of("empty persona archive"));
        }
        ZipScanState state = scanPersonaZip(zipBytes);
        double overallRatio = (double) state.totalUncompressed / (double) zipBytes.length;
        if (overallRatio > state.maxRatio) {
            state.maxRatio = overallRatio;
        }
        if (overallRatio > MAX_PERSONA_COMPRESSION_RATIO) {
            state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": overallRatio="
                    + String.format(Locale.ROOT, "%.2f", overallRatio));
        }
        MetadataSummary meta = evaluateMetadataAndLicenses(state, commercialTarget, annualActiveUsers);
        boolean valid = state.violations.isEmpty();
        return new PersonaZipVerdict(
                valid,
                valid ? VERDICT_READY_CLEAN : VERDICT_NEEDS_ATTENTION,
                state.entryCount,
                state.totalUncompressed,
                state.maxRatio,
                meta.consentComplete(),
                meta.spdxLicense(),
                state.violations);
    }

    /**
     * Verifies karaoke ASS {@code \kf} centisecond tags are positive/monotonic on each
     * Dialogue line and detects stray spaces injected between adjacent CJK or Thai characters (#5007).
     *
     * @param assContent ASS subtitle document text, or {@code null}
     * @return aggregate {@link KaraokeAssVerdict}
     */
    public static KaraokeAssVerdict verifyKaraokeAssNoStrayCjkThaiSpaces(@Nullable String assContent) {
        if (assContent == null || assContent.isBlank()) {
            return new KaraokeAssVerdict(true, 0, 0, 0, List.of());
        }
        List<String> violations = new ArrayList<>();
        int dialogueLines = 0;
        int kfTagCount = 0;
        int straySpaceCount = 0;
        List<String> lines = assContent.lines().toList();
        for (int lineNum = 0; lineNum < lines.size(); lineNum++) {
            String line = lines.get(lineNum);
            if (!line.startsWith("Dialogue:")) {
                continue;
            }
            dialogueLines++;
            int[] counts = inspectDialogueLine(extractAssDialogueText(line), lineNum + 1, violations);
            kfTagCount += counts[0];
            straySpaceCount += counts[1];
        }
        return new KaraokeAssVerdict(violations.isEmpty(), dialogueLines, kfTagCount, straySpaceCount, violations);
    }

    private record MetadataSummary(boolean consentComplete, String spdxLicense) {
    }

    private static ZipScanState scanPersonaZip(byte[] zipBytes) {
        ZipScanState state = new ZipScanState();
        byte[] buf = new byte[READ_BUF_BYTES];
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                state.entryCount++;
                if (state.entryCount > MAX_PERSONA_ZIP_ENTRIES) {
                    state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": entryCount>" + MAX_PERSONA_ZIP_ENTRIES);
                    break;
                }
                if (!readPersonaEntry(zis, entry, buf, state)) {
                    break;
                }
                zis.closeEntry();
            }
        } catch (IOException ex) {
            state.violations.add("zip_io_error: " + ex.getMessage());
        }
        return state;
    }

    private static boolean readPersonaEntry(
            ZipInputStream zis, ZipEntry entry, byte[] buf, ZipScanState state) throws IOException {
        String name = entry.getName();
        if (isUnsafeZipPath(name)) {
            state.violations.add(CODE_ZIP_PATH_TRAVERSAL + ": " + name);
        }
        String lower = name.toLowerCase(Locale.ROOT);
        ByteArrayOutputStream captured = lower.endsWith(".json") ? new ByteArrayOutputStream() : null;
        long entryBytes = 0L;
        int read;
        while ((read = zis.read(buf)) != -1) {
            entryBytes += read;
            state.totalUncompressed += read;
            if (state.totalUncompressed > MAX_PERSONA_UNCOMPRESSED_BYTES) {
                state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": uncompressed>" + MAX_PERSONA_UNCOMPRESSED_BYTES);
                return false;
            }
            if (captured != null && captured.size() < MAX_ENTRY_PREVIEW_BYTES) {
                int keep = Math.min(read, MAX_ENTRY_PREVIEW_BYTES - captured.size());
                captured.write(buf, 0, keep);
            }
        }
        recordEntryRatio(entry, entryBytes, state);
        if (lower.endsWith("consent.json")) {
            state.hasConsentJson = true;
        } else if (lower.contains("consent_audio") && !entry.isDirectory() && entryBytes > 0L) {
            state.hasConsentAudio = true;
        }
        if (captured != null) {
            state.textEntries.put(lower, captured.toString(StandardCharsets.UTF_8));
        }
        return true;
    }

    private static void recordEntryRatio(ZipEntry entry, long entryBytes, ZipScanState state) {
        long compressedSize = entry.getCompressedSize();
        if (compressedSize <= 0L) {
            return;
        }
        double ratio = (double) entryBytes / (double) compressedSize;
        if (ratio > state.maxRatio) {
            state.maxRatio = ratio;
        }
        if (ratio > MAX_PERSONA_COMPRESSION_RATIO) {
            state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": ratio=" + String.format(Locale.ROOT, "%.2f", ratio));
        }
    }

    private static MetadataSummary evaluateMetadataAndLicenses(
            ZipScanState state, boolean commercialTarget, long annualActiveUsers) {
        boolean hasStatement = false;
        boolean previewOnly = false;
        boolean watermarkApplied = false;
        String spdxLicense = "";
        String blockedLicense = "";
        for (Map.Entry<String, String> e : state.textEntries.entrySet()) {
            String key = e.getKey();
            String body = e.getValue();
            if (!isMetadataJson(key)) {
                continue;
            }
            if (key.endsWith("consent.json")) {
                String stmt = extractJsonStringValue(body, "statement");
                if (stmt != null && !stmt.isBlank()) {
                    hasStatement = true;
                }
            }
            if (extractJsonBooleanValue(body, "preview_only")) {
                previewOnly = true;
            }
            if (extractJsonBooleanValue(body, "watermarked")) {
                watermarkApplied = true;
            }
            String found = inspectLicenseFields(body, commercialTarget, annualActiveUsers, state.violations);
            if (!found.isEmpty() && spdxLicense.isEmpty()) {
                spdxLicense = found;
            }
            if (commercialTarget && isBlockedCommercialLicense(found, annualActiveUsers) && blockedLicense.isEmpty()) {
                blockedLicense = found;
            }
        }
        boolean consentComplete = state.hasConsentJson && hasStatement && state.hasConsentAudio;
        if (!consentComplete) {
            state.violations.add(CODE_CONSENT_INCOMPLETE
                    + ": consentJson=" + state.hasConsentJson
                    + ", statement=" + hasStatement
                    + ", consentAudio=" + state.hasConsentAudio);
        }
        if (previewOnly && !watermarkApplied) {
            state.violations.add(CODE_PREVIEW_WATERMARK_REQUIRED + ": preview_only persona missing watermark");
        }
        return new MetadataSummary(consentComplete, blockedLicense.isEmpty() ? spdxLicense : blockedLicense);
    }

    private static boolean isMetadataJson(String lowerPath) {
        return lowerPath.endsWith("manifest.json")
                || lowerPath.endsWith("persona.json")
                || lowerPath.endsWith("consent.json");
    }

    private static String inspectLicenseFields(
            String body, boolean commercialTarget, long annualActiveUsers, List<String> violations) {
        String first = "";
        for (String key : new String[] {"license", "spdx_license"}) {
            String lic = extractJsonStringValue(body, key);
            if (lic == null || lic.isBlank()) {
                continue;
            }
            String trimmed = lic.strip();
            if (first.isEmpty()) {
                first = trimmed;
            }
            if (commercialTarget) {
                addLicenseViolationIfBlocked(trimmed, annualActiveUsers, violations);
            }
        }
        return first;
    }

    private static boolean isBlockedCommercialLicense(String spdxLicense, long annualActiveUsers) {
        if (spdxLicense.isEmpty()) {
            return false;
        }
        String upper = spdxLicense.toUpperCase(Locale.ROOT);
        return upper.startsWith("AGPL")
                || upper.contains("AGPL-3.0")
                || upper.contains("CC-BY-NC")
                || ((upper.contains("HIGGS-AUDIO-2") || upper.contains("LLAMA-3"))
                        && annualActiveUsers > HIGGS_AUDIO_2_MAU_CAP);
    }

    private static void addLicenseViolationIfBlocked(
            String spdxLicense, long annualActiveUsers, List<String> violations) {
        String upper = spdxLicense.toUpperCase(Locale.ROOT);
        if (upper.startsWith("AGPL") || upper.contains("AGPL-3.0")) {
            violations.add(CODE_LICENSE_BLOCKED + ": AGPL firewalled for commercial target (" + spdxLicense + ")");
        } else if (upper.contains("CC-BY-NC")) {
            violations.add(CODE_LICENSE_BLOCKED + ": CC-BY-NC firewalled for commercial target (" + spdxLicense + ")");
        } else if ((upper.contains("HIGGS-AUDIO-2") || upper.contains("LLAMA-3"))
                && annualActiveUsers > HIGGS_AUDIO_2_MAU_CAP) {
            violations.add(CODE_LICENSE_BLOCKED + ": Higgs-Audio-2/Llama-3 MAU cap exceeded ("
                    + annualActiveUsers + " > " + HIGGS_AUDIO_2_MAU_CAP + ")");
        }
    }

    private static boolean checkDroppedSentence(DubLineRecord line, List<LineDefect> defects) {
        int srcSentences = countSentencesTokenSafe(line.sourceText());
        int dstSentences = countSentencesTokenSafe(line.translatedText());
        if (srcSentences >= 2 && dstSentences < srcSentences) {
            defects.add(new LineDefect(
                    line.lineIndex(),
                    CODE_SENTENCE_DROPPED,
                    "sourceSentences=" + srcSentences + ", translatedSentences=" + dstSentences));
            return true;
        }
        return false;
    }

    private static boolean checkUntranslatedCopy(DubLineRecord line, List<LineDefect> defects) {
        String srcLang = line.sourceLang().strip().toLowerCase(Locale.ROOT);
        String dstLang = line.targetLang().strip().toLowerCase(Locale.ROOT);
        boolean crossLanguage = !srcLang.isEmpty() && !dstLang.isEmpty() && !srcLang.equals(dstLang);
        if (!crossLanguage) {
            return false;
        }
        String srcNorm = normalizeForCopyCheck(line.sourceText());
        String dstNorm = normalizeForCopyCheck(line.translatedText());
        if (!srcNorm.isEmpty() && srcNorm.equals(dstNorm) && hasTranslatableScript(srcNorm)) {
            defects.add(new LineDefect(
                    line.lineIndex(),
                    CODE_UNTRANSLATED_COPY,
                    "identical normalized text for " + srcLang + "->" + dstLang));
            return true;
        }
        return false;
    }

    private static int[] inspectDialogueLine(String textPayload, int lineNumber, List<String> violations) {
        int len = textPayload.length();
        int prevCumulative = 0;
        int kfTags = 0;
        StringBuilder stripped = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            char c = textPayload.charAt(i);
            if (c == '{') {
                int close = textPayload.indexOf('}', i + 1);
                if (close > i) {
                    List<Integer> kfValues = parseKfCentiseconds(textPayload.substring(i + 1, close));
                    kfTags += kfValues.size();
                    prevCumulative = validateKfValues(kfValues, prevCumulative, lineNumber, violations);
                    i = close + 1;
                    continue;
                }
            }
            stripped.append(c);
            i++;
        }
        int straySpaces = checkStrayCjkThaiSpaces(stripped.toString(), lineNumber, violations);
        return new int[] {kfTags, straySpaces};
    }

    private static int validateKfValues(
            List<Integer> kfValues, int prevCumulative, int lineNumber, List<String> violations) {
        int cumulative = prevCumulative;
        for (int val : kfValues) {
            if (val <= 0) {
                violations.add(CODE_ASS_NON_MONOTONIC_KF + ": line " + lineNumber + " non-positive \\kf=" + val);
                continue;
            }
            int nextCum = cumulative + val;
            if (nextCum <= cumulative) {
                violations.add(CODE_ASS_NON_MONOTONIC_KF
                        + ": line " + lineNumber + " overflow/non-monotonic \\kf=" + val);
            }
            cumulative = nextCum;
        }
        return cumulative;
    }

    private static int checkStrayCjkThaiSpaces(String plain, int lineNumber, List<String> violations) {
        int stray = 0;
        for (int k = 1; k + 1 < plain.length(); k++) {
            char ch = plain.charAt(k);
            if (ch == ' ' || ch == '\t') {
                char left = plain.charAt(k - 1);
                char right = plain.charAt(k + 1);
                if (isCjkOrThai(left) && isCjkOrThai(right)) {
                    stray++;
                    violations.add(CODE_ASS_STRAY_CJK_THAI_SPACE
                            + ": line " + lineNumber + " stray space between '" + left + "' and '" + right + "'");
                }
            }
        }
        return stray;
    }

    private static int findTokenEnd(String s, int start) {
        int end = start;
        while (end < s.length() && !Character.isWhitespace(s.charAt(end))) {
            end++;
        }
        return end;
    }

    private static int trimTrailingDots(String s, int end) {
        int k = end;
        while (k > 0 && s.charAt(k - 1) == '.') {
            k--;
        }
        return k;
    }

    private static boolean isUrlToken(String s, int start, int end) {
        String token = s.substring(start, end).toLowerCase(Locale.ROOT);
        return token.contains("://") || token.startsWith("www.");
    }

    private static boolean isBetweenAlnum(String s, int index) {
        return index > 0
                && index + 1 < s.length()
                && Character.isLetterOrDigit(s.charAt(index - 1))
                && Character.isLetterOrDigit(s.charAt(index + 1));
    }

    private static int skipTrailingPunctuation(String s, int start, boolean dotOnly) {
        int i = start;
        while (i < s.length()) {
            char next = s.charAt(i);
            boolean repeat = dotOnly ? next == '.' : isAlwaysSentenceEnd(next);
            if (!repeat && !isClosingWrapper(next)) {
                break;
            }
            i++;
        }
        return i;
    }

    private static boolean isAlwaysSentenceEnd(char ch) {
        return ch == '!' || ch == '?' || ch == '\u061F' || ch == '\u06D4'
                || ch == '\u3002' || ch == '\uFF01' || ch == '\uFF1F';
    }

    private static boolean isClosingWrapper(char ch) {
        return ch == '"' || ch == '\'' || ch == ')' || ch == ']' || ch == '}'
                || ch == '\u00BB' || ch == '\u201D' || ch == '\u2019'
                || ch == '\u300D' || ch == '\u300F' || ch == '\uFF09';
    }

    private static String normalizeForCopyCheck(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean lastWasSpace = true;
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toLowerCase(text.charAt(i));
            if (Character.isWhitespace(c)) {
                if (!lastWasSpace) {
                    out.append(' ');
                    lastWasSpace = true;
                }
            } else {
                out.append(c);
                lastWasSpace = false;
            }
        }
        return out.toString().strip();
    }

    private static boolean hasTranslatableScript(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c) || isCjkOrThai(c) || isKhmerOrBurmese(c) || isArabic(c)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isArabic(char c) {
        return (c >= '\u0600' && c <= '\u06FF') || (c >= '\u0750' && c <= '\u077F');
    }

    private static boolean isCjkOrThai(char c) {
        return (c >= '\u4E00' && c <= '\u9FFF')
                || (c >= '\u3040' && c <= '\u30FF')
                || (c >= '\uAC00' && c <= '\uD7AF')
                || (c >= '\u0E00' && c <= '\u0E7F');
    }

    private static boolean isKhmerOrBurmese(char c) {
        return (c >= '\u1780' && c <= '\u17FF') || (c >= '\u1000' && c <= '\u109F');
    }

    private static boolean isUnsafeZipPath(@Nullable String name) {
        if (name == null || name.isEmpty() || name.indexOf('\0') >= 0) {
            return true;
        }
        if (name.startsWith("/") || name.startsWith("\\")) {
            return true;
        }
        if (name.length() >= 2 && Character.isLetter(name.charAt(0)) && name.charAt(1) == ':') {
            return true;
        }
        for (String part : name.replace('\\', '/').split("/", -1)) {
            if ("..".equals(part)) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable String extractJsonStringValue(String json, String key) {
        int i = findTopLevelJsonValueStart(json, key);
        if (i < 0 || json.charAt(i) != '"') {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        i++;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                sb.append(json.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == '"') {
                return sb.toString();
            }
            sb.append(c);
            i++;
        }
        return null;
    }

    private static boolean extractJsonBooleanValue(String json, String key) {
        int i = findTopLevelJsonValueStart(json, key);
        if (i < 0 || !json.startsWith("true", i)) {
            return false;
        }
        int end = i + 4;
        if (end == json.length()) {
            return true;
        }
        char after = json.charAt(end);
        return Character.isWhitespace(after) || after == ',' || after == '}' || after == ']';
    }

    private static int findTopLevelJsonValueStart(String json, String targetKey) {
        int depth = 0;
        boolean expectKey = false;
        int n = json.length();
        int i = 0;
        while (i < n) {
            char c = json.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '{') {
                depth++;
                expectKey = depth == 1;
                i++;
                continue;
            }
            if (c == '}') {
                depth = Math.max(0, depth - 1);
                expectKey = false;
                i++;
                continue;
            }
            if (c == '[') {
                depth++;
                expectKey = false;
                i++;
                continue;
            }
            if (c == ']') {
                depth = Math.max(0, depth - 1);
                i++;
                continue;
            }
            if (c == ',' && depth == 1) {
                expectKey = true;
                i++;
                continue;
            }
            if (c == '"') {
                int endQuote = findJsonStringEnd(json, i);
                if (endQuote < 0) {
                    return -1;
                }
                if (depth == 1 && expectKey && json.substring(i + 1, endQuote).equals(targetKey)) {
                    return skipColonAndWhitespace(json, endQuote + 1);
                }
                expectKey = false;
                i = endQuote + 1;
                continue;
            }
            i++;
        }
        return -1;
    }

    private static int findJsonStringEnd(String json, int openQuote) {
        int i = openQuote + 1;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '"') {
                return i;
            }
            i++;
        }
        return -1;
    }

    private static int skipColonAndWhitespace(String json, int start) {
        int i = start;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
            i++;
        }
        if (i >= json.length() || json.charAt(i) != ':') {
            return -1;
        }
        i++;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
            i++;
        }
        return i < json.length() ? i : -1;
    }

    private static String extractAssDialogueText(String line) {
        int commas = 0;
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == ',') {
                commas++;
                if (commas == ASS_DIALOGUE_TEXT_COMMA_INDEX) {
                    return line.substring(i + 1);
                }
            }
        }
        return "";
    }

    private static List<Integer> parseKfCentiseconds(String tagBlock) {
        List<Integer> out = new ArrayList<>();
        int len = tagBlock.length();
        int i = 0;
        while (i < len) {
            int pos = tagBlock.indexOf("\\kf", i);
            if (pos < 0) {
                break;
            }
            int j = pos + 3;
            boolean negative = j < len && tagBlock.charAt(j) == '-';
            if (negative) {
                j++;
            }
            int startDigits = j;
            while (j < len && Character.isDigit(tagBlock.charAt(j))) {
                j++;
            }
            if (j > startDigits) {
                try {
                    int val = Integer.parseInt(tagBlock.substring(startDigits, j));
                    out.add(negative ? -val : val);
                } catch (NumberFormatException ex) {
                    out.add(-1);
                }
            } else {
                out.add(-1);
            }
            i = j;
        }
        return List.copyOf(out);
    }
}
