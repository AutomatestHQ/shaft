package com.shaft.validation.media.audio;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
    /** Violation code when a persona archive exceeds entry, size, ratio, or integrity limits. */
    public static final String CODE_ZIP_LIMIT_EXCEEDED = "ZIP_LIMIT_EXCEEDED";
    /** Violation code when a persona archive entry uses an unsafe path, traversal, or symlink. */
    public static final String CODE_ZIP_PATH_TRAVERSAL = "ZIP_PATH_TRAVERSAL";
    /** Violation code when 3-part own-voice consent artifacts are incomplete. */
    public static final String CODE_CONSENT_INCOMPLETE = "CONSENT_INCOMPLETE";
    /** Violation code when an archive declares a firewalled or malformed license for the target. */
    public static final String CODE_LICENSE_BLOCKED = "LICENSE_BLOCKED";
    /** Violation code when a karaoke ASS {@code \kf}/{@code \k} tag is non-positive, invalid, or overflows. */
    public static final String CODE_ASS_NON_MONOTONIC_KF = "ASS_NON_MONOTONIC_KF";
    /** Violation code when stray whitespace separates adjacent CJK or Thai characters. */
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
    private static final int AUDIO_MAGIC_BYTES = 12;
    private static final int POSIX_FILE_TYPE_MASK = 0170000;
    private static final int POSIX_SYMLINK = 0120000;
    private static final int ZIP_HOST_UNIX = 3;
    private static final Set<String> AUDIO_EXTENSIONS =
            Set.of(".wav", ".ogg", ".opus", ".flac", ".mp3", ".m4a", ".aac", ".webm");
    private static final List<String> METADATA_KEYS_BOOL = List.of("preview_only", "watermarked");
    private static final List<String> METADATA_KEYS_LICENSE = List.of("license", "spdx_license");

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
     * @param kfTagCount total {@code \kf}/{@code \k} tags parsed
     * @param straySpaceCount total stray whitespace runs between adjacent CJK or Thai code points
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

    private enum JsonKind {
        STRING,
        BOOLEAN,
        OTHER
    }

    private record JsonVal(JsonKind kind, @Nullable String stringVal, boolean boolVal) {
    }

    private record LicenseOutcome(String firstLicense, String blockedLicense) {
    }

    private record MetadataSummary(boolean consentComplete, String spdxLicense) {
    }

    private static final class ZipScanState {
        final List<String> violations = new ArrayList<>();
        final Set<String> seenEntries = new HashSet<>();
        final Map<String, String> textEntries = new LinkedHashMap<>();
        int entryCount;
        long totalUncompressed;
        double maxRatio;
        boolean hasConsentJson;
        boolean hasConsentAudio;
    }

    private static final class JsonCursor {
        final String s;
        int i;

        JsonCursor(String s) {
            this.s = s;
        }

        void skipWs() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        boolean eof() {
            return i >= s.length();
        }

        char peek() {
            return s.charAt(i);
        }
    }

    private static final class SentenceCursor {
        int count;
        boolean hasContent;
        int tokenEnd;
        int urlCoreEnd;
        boolean inUrlToken;
        int index;

        void closeSentence() {
            if (hasContent) {
                count++;
                hasContent = false;
            }
        }
    }

    /**
     * Linear O(N) multilingual sentence counter supporting Latin (. ! ?),
     * Arabic (U+061F, U+06D4), and CJK (U+3002, U+FF01, U+FF1F) sentence endings
     * without splitting inside filenames (report.pdf), URLs (https://a.b/c?x=1),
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
        SentenceCursor cur = new SentenceCursor();
        while (cur.index < s.length()) {
            advanceSentenceCursor(s, cur);
        }
        cur.closeSentence();
        return cur.count;
    }

    private static void advanceSentenceCursor(String s, SentenceCursor cur) {
        char ch = s.charAt(cur.index);
        if (Character.isWhitespace(ch)) {
            cur.index++;
            return;
        }
        ensureTokenContext(s, cur);
        boolean protectedUrlChar = cur.inUrlToken && cur.index < cur.urlCoreEnd;
        if (consumeSentenceBoundary(s, cur, ch, protectedUrlChar)) {
            return;
        }
        if (ch == '.' || !isClosingWrapper(ch)) {
            cur.hasContent = true;
        }
        cur.index++;
    }

    private static void ensureTokenContext(String s, SentenceCursor cur) {
        if (cur.index >= cur.tokenEnd) {
            cur.tokenEnd = findTokenEnd(s, cur.index);
            cur.inUrlToken = isUrlToken(s, cur.index, cur.tokenEnd);
            cur.urlCoreEnd = cur.inUrlToken ? trimUrlTrailingPunctuation(s, cur.index, cur.tokenEnd) : cur.tokenEnd;
        }
    }

    private static boolean consumeSentenceBoundary(String s, SentenceCursor cur, char ch, boolean protectedUrlChar) {
        if (protectedUrlChar) {
            return false;
        }
        if (isAlwaysSentenceEnd(ch)) {
            cur.closeSentence();
            cur.index = skipTrailingPunctuation(s, cur.index + 1, false);
            return true;
        }
        if (ch == '.' && !isBetweenAlnum(s, cur.index)) {
            cur.closeSentence();
            cur.index = skipTrailingPunctuation(s, cur.index + 1, true);
            return true;
        }
        return false;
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
        List<LineDefect> defects = new ArrayList<>();
        int dropped = 0;
        int untranslated = 0;
        int unspoken = 0;
        int overrun = 0;
        for (int idx = 0; idx < lines.size(); idx++) {
            DubLineRecord line = lines.get(idx);
            if (line == null) {
                unspoken++;
                defects.add(new LineDefect(idx, CODE_UNSPOKEN_LINE, "null line record"));
                continue;
            }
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
            if (checkOverrunOrInvalidDuration(line, defects)) {
                overrun++;
            }
        }
        String status = defects.isEmpty() ? VERDICT_READY_CLEAN : VERDICT_NEEDS_ATTENTION;
        return new DubBatchVerdict(status, lines.size(), dropped, untranslated, unspoken, overrun, defects);
    }

    /**
     * Linear {@link ZipInputStream} validator for {@code .ovsvoice} persona archives enforcing
     * ZIP header/central-directory integrity, symlink &amp; traversal blocking, zip-bomb limits,
     * 3-part own-voice consent, per-file preview watermark rules, and triple-stack SPDX license gating.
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
        if (!hasValidZipMagic(zipBytes)) {
            return new PersonaZipVerdict(
                    false, VERDICT_NEEDS_ATTENTION, 0, 0L, 0.0d, false, "", List.of("zip_io_error: invalid ZIP signature"));
        }
        ZipScanState state = scanPersonaZip(zipBytes);
        if (annualActiveUsers < 0L) {
            state.violations.add(CODE_LICENSE_BLOCKED + ": negative annualActiveUsers=" + annualActiveUsers);
        }
        inspectCentralDirectory(zipBytes, state);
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
     * Verifies karaoke ASS {@code \kf}/{@code \k} centisecond tags are positive/monotonic on each
     * Dialogue line and detects stray whitespace runs between adjacent CJK or Thai code points (#5007).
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

    private static boolean hasValidZipMagic(byte[] bytes) {
        return bytes.length >= 4
                && bytes[0] == 'P'
                && bytes[1] == 'K'
                && ((bytes[2] == 0x03 && bytes[3] == 0x04) || (bytes[2] == 0x05 && bytes[3] == 0x06));
    }

    private static void inspectCentralDirectory(byte[] bytes, ZipScanState state) {
        int eocd = findEocdOffset(bytes);
        if (eocd < 0) {
            state.violations.add("zip_io_error: missing EOCD record");
            return;
        }
        int commentLen = readU16Le(bytes, eocd + 20);
        if (eocd + 22 + commentLen != bytes.length) {
            state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": trailing bytes after EOCD");
        }
        long cdSize = readU32Le(bytes, eocd + 12);
        long cdOffset = readU32Le(bytes, eocd + 16);
        if (cdOffset < 0L || cdSize < 0L || cdOffset + cdSize > eocd) {
            state.violations.add("zip_io_error: invalid central directory bounds");
            return;
        }
        scanCentralDirectoryEntries(bytes, (int) cdOffset, (int) (cdOffset + cdSize), state);
    }

    private static void scanCentralDirectoryEntries(byte[] bytes, int start, int end, ZipScanState state) {
        int pos = start;
        int cdEntries = 0;
        while (pos + 46 <= end) {
            int nextPos = validateCentralDirectoryEntry(bytes, pos, end, state);
            if (nextPos < 0) {
                return;
            }
            cdEntries++;
            pos = nextPos;
        }
        if (pos != end) {
            state.violations.add("zip_io_error: trailing bytes in central directory");
        }
        if (cdEntries != state.entryCount) {
            state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": central directory entry count mismatch");
        }
    }

    private static int validateCentralDirectoryEntry(byte[] bytes, int pos, int end, ZipScanState state) {
        if (readU32Le(bytes, pos) != 0x02014B50L) {
            state.violations.add("zip_io_error: corrupt central directory header");
            return -1;
        }
        int nameLen = readU16Le(bytes, pos + 28);
        int nextPos = pos + 46 + nameLen + readU16Le(bytes, pos + 30) + readU16Le(bytes, pos + 32);
        if (nextPos > end) {
            state.violations.add("zip_io_error: truncated central directory entry");
            return -1;
        }
        String entryName = new String(bytes, pos + 46, nameLen, StandardCharsets.UTF_8);
        checkCentralDirectoryEntrySafety(entryName, readU16Le(bytes, pos + 4), readU32Le(bytes, pos + 38), state);
        return nextPos;
    }

    private static void checkCentralDirectoryEntrySafety(
            String entryName, int versionMadeBy, long externalAttrs, ZipScanState state) {
        if (isUnsafeZipPath(entryName)) {
            addViolationOnce(state.violations, CODE_ZIP_PATH_TRAVERSAL + ": " + entryName);
        }
        if (!state.seenEntries.contains(entryName.toLowerCase(Locale.ROOT))) {
            state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": central directory mismatch " + entryName);
        }
        int hostOs = (versionMadeBy >>> 8) & 0xFF;
        int unixMode = (int) (externalAttrs >>> 16);
        if ((hostOs == ZIP_HOST_UNIX || hostOs == 19) && (unixMode & POSIX_FILE_TYPE_MASK) == POSIX_SYMLINK) {
            state.violations.add(CODE_ZIP_PATH_TRAVERSAL + ": symlink entry " + entryName);
        }
    }

    private static int findEocdOffset(byte[] bytes) {
        int minOffset = Math.max(0, bytes.length - 65_557);
        int fallback = -1;
        for (int i = bytes.length - 22; i >= minOffset; i--) {
            if (bytes[i] == 'P' && bytes[i + 1] == 'K' && bytes[i + 2] == 0x05 && bytes[i + 3] == 0x06) {
                if (fallback < 0) {
                    fallback = i;
                }
                int commentLen = readU16Le(bytes, i + 20);
                if (i + 22 + commentLen == bytes.length) {
                    return i;
                }
            }
        }
        return fallback;
    }

    private static int readU16Le(byte[] b, int offset) {
        return (b[offset] & 0xFF) | ((b[offset + 1] & 0xFF) << 8);
    }

    private static long readU32Le(byte[] b, int offset) {
        return (b[offset] & 0xFFL)
                | ((b[offset + 1] & 0xFFL) << 8)
                | ((b[offset + 2] & 0xFFL) << 16)
                | ((b[offset + 3] & 0xFFL) << 24);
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
        boolean duplicate = !state.seenEntries.add(lower);
        if (duplicate) {
            state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": duplicate entry " + name);
        }
        boolean metaJson = !entry.isDirectory() && isMetadataJson(lower);
        ByteArrayOutputStream captured = metaJson && !duplicate ? new ByteArrayOutputStream() : null;
        ByteArrayOutputStream audioHead = !entry.isDirectory() && isConsentAudioName(baseName(lower))
                ? new ByteArrayOutputStream()
                : null;
        long entryBytes = streamEntryBytes(zis, buf, state, name, captured, audioHead);
        if (entryBytes < 0L) {
            return false;
        }
        recordEntryRatio(entry, entryBytes, state);
        registerConsentEntry(entry, lower, entryBytes, audioHead, state);
        if (captured != null) {
            state.textEntries.put(lower, captured.toString(StandardCharsets.UTF_8));
        }
        return true;
    }

    private static long streamEntryBytes(
            ZipInputStream zis,
            byte[] buf,
            ZipScanState state,
            String name,
            @Nullable ByteArrayOutputStream captured,
            @Nullable ByteArrayOutputStream audioHead) throws IOException {
        long entryBytes = 0L;
        boolean metaOverflowed = false;
        int read;
        while ((read = zis.read(buf)) != -1) {
            entryBytes += read;
            state.totalUncompressed += read;
            if (state.totalUncompressed > MAX_PERSONA_UNCOMPRESSED_BYTES) {
                state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": uncompressed>" + MAX_PERSONA_UNCOMPRESSED_BYTES);
                return -1L;
            }
            if (captured != null && !metaOverflowed) {
                if (entryBytes > MAX_ENTRY_PREVIEW_BYTES) {
                    metaOverflowed = true;
                    state.violations.add(CODE_ZIP_LIMIT_EXCEEDED + ": metadata exceeds "
                            + MAX_ENTRY_PREVIEW_BYTES + " bytes: " + name);
                } else {
                    captured.write(buf, 0, read);
                }
            }
            if (audioHead != null && audioHead.size() < AUDIO_MAGIC_BYTES) {
                audioHead.write(buf, 0, Math.min(read, AUDIO_MAGIC_BYTES - audioHead.size()));
            }
        }
        return entryBytes;
    }

    private static void registerConsentEntry(
            ZipEntry entry,
            String lower,
            long entryBytes,
            @Nullable ByteArrayOutputStream audioHead,
            ZipScanState state) {
        if (entry.isDirectory()) {
            return;
        }
        String base = baseName(lower);
        if ("consent.json".equals(base)) {
            state.hasConsentJson = true;
        } else if (audioHead != null && entryBytes > 0L && hasValidAudioHeader(base, audioHead.toByteArray())) {
            state.hasConsentAudio = true;
        }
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

    private static final class MetadataAccumulator {
        boolean hasStatement;
        boolean anyPreviewOnly;
        boolean anyExplicitUnwatermarked;
        String spdxLicense = "";
        String blockedLicense = "";
    }

    private static MetadataSummary evaluateMetadataAndLicenses(
            ZipScanState state, boolean commercialTarget, long annualActiveUsers) {
        MetadataAccumulator acc = new MetadataAccumulator();
        for (Map.Entry<String, String> e : state.textEntries.entrySet()) {
            evaluateSingleMetadataEntry(e.getKey(), e.getValue(), commercialTarget, annualActiveUsers, state.violations, acc);
        }
        if (acc.anyPreviewOnly && acc.anyExplicitUnwatermarked) {
            addViolationOnce(state.violations, CODE_PREVIEW_WATERMARK_REQUIRED + ": preview_only persona missing watermark");
        }
        boolean consentComplete = state.hasConsentJson && acc.hasStatement && state.hasConsentAudio;
        if (!consentComplete) {
            state.violations.add(CODE_CONSENT_INCOMPLETE
                    + ": consentJson=" + state.hasConsentJson
                    + ", statement=" + acc.hasStatement
                    + ", consentAudio=" + state.hasConsentAudio);
        }
        return new MetadataSummary(consentComplete, acc.blockedLicense.isEmpty() ? acc.spdxLicense : acc.blockedLicense);
    }

    private static void evaluateSingleMetadataEntry(
            String key,
            String body,
            boolean commercialTarget,
            long annualActiveUsers,
            List<String> violations,
            MetadataAccumulator acc) {
        String base = baseName(key);
        Map<String, JsonVal> fields = parseTopLevelJsonObject(body, base, violations);
        if ("consent.json".equals(base) && isNonBlankStringField(fields, "statement")) {
            acc.hasStatement = true;
        }
        acc.anyPreviewOnly = acc.anyPreviewOnly || checkPreviewWatermarkForFile(base, fields, violations);
        acc.anyExplicitUnwatermarked = acc.anyExplicitUnwatermarked || hasExplicitFalseBool(fields, "watermarked");
        LicenseOutcome lic = inspectLicenseFields(fields, commercialTarget, annualActiveUsers, violations);
        if (acc.spdxLicense.isEmpty()) {
            acc.spdxLicense = lic.firstLicense();
        }
        if (acc.blockedLicense.isEmpty()) {
            acc.blockedLicense = lic.blockedLicense();
        }
    }

    private static boolean checkPreviewWatermarkForFile(
            String base, Map<String, JsonVal> fields, List<String> violations) {
        boolean previewOnly = false;
        for (String key : METADATA_KEYS_BOOL) {
            JsonVal val = fields.get(key);
            if (val != null && val.kind() != JsonKind.BOOLEAN) {
                violations.add("metadata_json_invalid: non-boolean " + key + " in " + base);
                if ("preview_only".equals(key)) {
                    previewOnly = true;
                }
            }
        }
        JsonVal pv = fields.get("preview_only");
        if (pv != null && pv.kind() == JsonKind.BOOLEAN && pv.boolVal()) {
            previewOnly = true;
        }
        JsonVal wm = fields.get("watermarked");
        boolean fileWatermarked = wm != null && wm.kind() == JsonKind.BOOLEAN && wm.boolVal();
        if (previewOnly && !fileWatermarked) {
            addViolationOnce(violations, CODE_PREVIEW_WATERMARK_REQUIRED + ": preview_only persona missing watermark");
        }
        return previewOnly;
    }

    private static boolean hasExplicitFalseBool(Map<String, JsonVal> fields, String key) {
        JsonVal val = fields.get(key);
        return val != null && val.kind() == JsonKind.BOOLEAN && !val.boolVal();
    }

    private static boolean isNonBlankStringField(Map<String, JsonVal> fields, String key) {
        JsonVal val = fields.get(key);
        if (val == null || val.kind() != JsonKind.STRING) {
            return false;
        }
        String text = val.stringVal();
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch > 0x20 && !Character.isISOControl(ch) && !Character.isWhitespace(ch)) {
                return true;
            }
        }
        return false;
    }

    private static void addViolationOnce(List<String> violations, String message) {
        if (!violations.contains(message)) {
            violations.add(message);
        }
    }

    private static LicenseOutcome inspectLicenseFields(
            Map<String, JsonVal> fields, boolean commercialTarget, long annualActiveUsers, List<String> violations) {
        String first = "";
        String blocked = "";
        for (String key : METADATA_KEYS_LICENSE) {
            JsonVal val = fields.get(key);
            if (val == null) {
                continue;
            }
            String raw = val.stringVal();
            if (val.kind() != JsonKind.STRING || raw == null) {
                violations.add(CODE_LICENSE_BLOCKED + ": non-string " + key);
                continue;
            }
            String trimmed = raw.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (first.isEmpty()) {
                first = trimmed;
            }
            if (commercialTarget && addLicenseViolationIfBlocked(trimmed, annualActiveUsers, violations)
                    && blocked.isEmpty()) {
                blocked = trimmed;
            }
        }
        return new LicenseOutcome(first, blocked);
    }

    private static boolean addLicenseViolationIfBlocked(
            String spdxLicense, long annualActiveUsers, List<String> violations) {
        String cleaned = stripControlAndFormatChars(spdxLicense).toUpperCase(Locale.ROOT);
        if (containsToken(cleaned, "AGPL")) {
            violations.add(CODE_LICENSE_BLOCKED + ": AGPL firewalled for commercial target (" + spdxLicense + ")");
            return true;
        }
        String normalized = collapseLicenseSeparators(cleaned);
        if (normalized.contains("CC-BY-NC")) {
            violations.add(CODE_LICENSE_BLOCKED + ": CC-BY-NC firewalled for commercial target (" + spdxLicense + ")");
            return true;
        }
        if ((normalized.contains("HIGGS-AUDIO-2") || normalized.contains("LLAMA-3"))
                && annualActiveUsers > HIGGS_AUDIO_2_MAU_CAP) {
            violations.add(CODE_LICENSE_BLOCKED + ": Higgs-Audio-2/Llama-3 MAU cap exceeded ("
                    + annualActiveUsers + " > " + HIGGS_AUDIO_2_MAU_CAP + ")");
            return true;
        }
        return false;
    }

    private static String stripControlAndFormatChars(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            int type = Character.getType(ch);
            if (Character.isWhitespace(ch) || (type != Character.CONTROL && type != Character.FORMAT)) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String collapseLicenseSeparators(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        boolean lastDash = false;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch == '_' || ch == '-' || Character.isWhitespace(ch)) {
                if (!lastDash) {
                    sb.append('-');
                    lastDash = true;
                }
            } else {
                sb.append(ch);
                lastDash = false;
            }
        }
        return sb.toString();
    }

    private static boolean containsToken(String upper, String token) {
        int pos = 0;
        while ((pos = upper.indexOf(token, pos)) >= 0) {
            boolean leftOk = pos == 0 || !Character.isLetterOrDigit(upper.charAt(pos - 1));
            int after = pos + token.length();
            boolean rightOk = after == upper.length()
                    || !Character.isLetter(upper.charAt(after))
                    || upper.charAt(after) == 'V';
            if (leftOk && rightOk) {
                return true;
            }
            pos = after;
        }
        return false;
    }

    private static String baseName(String lowerPath) {
        int sep = Math.max(lowerPath.lastIndexOf('/'), lowerPath.lastIndexOf('\\'));
        return sep >= 0 ? lowerPath.substring(sep + 1) : lowerPath;
    }

    private static boolean isMetadataJson(String lowerPath) {
        String base = baseName(lowerPath);
        return "manifest.json".equals(base) || "persona.json".equals(base) || "consent.json".equals(base);
    }

    private static boolean isConsentAudioName(String base) {
        int dot = base.lastIndexOf('.');
        if (dot <= 0) {
            return false;
        }
        String stem = base.substring(0, dot);
        String ext = base.substring(dot);
        return AUDIO_EXTENSIONS.contains(ext)
                && ("consent_audio".equals(stem) || stem.startsWith("consent_audio_"));
    }

    private static boolean hasValidAudioHeader(String base, byte[] head) {
        int dot = base.lastIndexOf('.');
        if (head.length < 4 || dot < 0) {
            return false;
        }
        return switch (base.substring(dot)) {
            case ".wav" -> head.length >= 12 && hasAsciiMagic(head, 0, "RIFF") && hasAsciiMagic(head, 8, "WAVE");
            case ".ogg", ".opus" -> hasAsciiMagic(head, 0, "OggS");
            case ".flac" -> hasAsciiMagic(head, 0, "fLaC");
            case ".mp3" -> hasAsciiMagic(head, 0, "ID3") || hasFrameSync(head, 0xE0);
            case ".m4a" -> head.length >= 8 && hasAsciiMagic(head, 4, "ftyp");
            case ".aac" -> hasAsciiMagic(head, 0, "ADIF") || hasFrameSync(head, 0xF0);
            case ".webm" -> hasWebmMagic(head);
            default -> false;
        };
    }

    private static boolean hasAsciiMagic(byte[] head, int offset, String magic) {
        for (int i = 0; i < magic.length(); i++) {
            if (head[offset + i] != (byte) magic.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasFrameSync(byte[] head, int secondMask) {
        return (head[0] & 0xFF) == 0xFF && (head[1] & secondMask) == secondMask;
    }

    private static boolean hasWebmMagic(byte[] head) {
        return (head[0] & 0xFF) == 0x1A
                && (head[1] & 0xFF) == 0x45
                && (head[2] & 0xFF) == 0xDF
                && (head[3] & 0xFF) == 0xA3;
    }

    private static boolean checkDroppedSentence(DubLineRecord line, List<LineDefect> defects) {
        int srcSentences = countSentencesTokenSafe(line.sourceText());
        int dstSentences = countSentencesTokenSafe(line.translatedText());
        boolean droppedMulti = srcSentences >= 2 && dstSentences < srcSentences;
        boolean droppedSingle = srcSentences >= 1 && dstSentences == 0;
        if (droppedMulti || droppedSingle) {
            defects.add(new LineDefect(
                    line.lineIndex(),
                    CODE_SENTENCE_DROPPED,
                    "sourceSentences=" + srcSentences + ", translatedSentences=" + dstSentences));
            return true;
        }
        return false;
    }

    private static boolean checkUntranslatedCopy(DubLineRecord line, List<LineDefect> defects) {
        String srcLang = primaryLangTag(line.sourceLang());
        String dstLang = primaryLangTag(line.targetLang());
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

    private static String primaryLangTag(String tag) {
        String stripped = tag.strip().toLowerCase(Locale.ROOT);
        int dash = stripped.indexOf('-');
        int under = stripped.indexOf('_');
        int sep = dash < 0 ? under : (under < 0 ? dash : Math.min(dash, under));
        return sep >= 0 ? stripped.substring(0, sep) : stripped;
    }

    private static boolean checkOverrunOrInvalidDuration(DubLineRecord line, List<LineDefect> defects) {
        boolean negative = line.slotDurationMs() < 0L || line.speechDurationMs() < 0L;
        boolean overrun = line.truncatedToSlot()
                || (line.slotDurationMs() > 0L && line.speechDurationMs() > line.slotDurationMs());
        if (negative || overrun) {
            defects.add(new LineDefect(
                    line.lineIndex(),
                    CODE_SPEECH_OVERRUN_CUTOFF,
                    "speechMs=" + line.speechDurationMs() + ", slotMs=" + line.slotDurationMs()
                            + ", truncated=" + line.truncatedToSlot()));
            return true;
        }
        return false;
    }

    private static int[] inspectDialogueLine(String textPayload, int lineNumber, List<String> violations) {
        int len = textPayload.length();
        int prevCumulative = 0;
        boolean overflowed = false;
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
                    int next = validateKfValues(kfValues, prevCumulative, overflowed, lineNumber, violations);
                    if (next < 0) {
                        overflowed = true;
                    } else {
                        prevCumulative = next;
                    }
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
            List<Integer> kfValues, int prevCumulative, boolean alreadyOverflowed, int lineNumber, List<String> violations) {
        int cumulative = prevCumulative;
        boolean overflowed = alreadyOverflowed;
        for (int val : kfValues) {
            if (val <= 0) {
                violations.add(CODE_ASS_NON_MONOTONIC_KF + ": line " + lineNumber + " non-positive \\kf=" + val);
                continue;
            }
            if (overflowed || val > Integer.MAX_VALUE - cumulative) {
                overflowed = true;
                violations.add(CODE_ASS_NON_MONOTONIC_KF
                        + ": line " + lineNumber + " overflow/non-monotonic \\kf=" + val);
                continue;
            }
            cumulative += val;
        }
        return overflowed ? -1 : cumulative;
    }

    private static int checkStrayCjkThaiSpaces(String plain, int lineNumber, List<String> violations) {
        int stray = 0;
        int n = plain.length();
        int i = 0;
        while (i < n) {
            int wsEnd = skipAssSpaceRun(plain, i);
            if (wsEnd > i) {
                if (i > 0 && wsEnd < n) {
                    int leftCp = plain.codePointBefore(i);
                    int rightCp = plain.codePointAt(wsEnd);
                    if (isCjkOrThai(leftCp) && isCjkOrThai(rightCp)) {
                        stray++;
                        violations.add(CODE_ASS_STRAY_CJK_THAI_SPACE + ": line " + lineNumber
                                + " stray whitespace between '" + new String(Character.toChars(leftCp))
                                + "' and '" + new String(Character.toChars(rightCp)) + "'");
                    }
                }
                i = wsEnd;
                continue;
            }
            i += Character.charCount(plain.codePointAt(i));
        }
        return stray;
    }

    private static int skipAssSpaceRun(String plain, int start) {
        int i = start;
        int n = plain.length();
        while (i < n) {
            char c = plain.charAt(i);
            if (c == ' ' || c == '\t' || c == '\u00A0' || c == '\u3000') {
                i++;
                continue;
            }
            if (c == '\\' && i + 1 < n && plain.charAt(i + 1) == 'h') {
                i += 2;
                continue;
            }
            break;
        }
        return i;
    }

    private static int findTokenEnd(String s, int start) {
        int end = start;
        while (end < s.length() && !Character.isWhitespace(s.charAt(end))) {
            end++;
        }
        return end;
    }

    private static int trimUrlTrailingPunctuation(String s, int start, int end) {
        int k = end;
        while (k > start && (isClosingWrapper(s.charAt(k - 1))
                || s.charAt(k - 1) == '.'
                || isAlwaysSentenceEnd(s.charAt(k - 1)))) {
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
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            if (Character.isLetter(cp) || isCjkOrThai(cp) || isKhmerOrBurmese(cp) || isArabic(cp)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static boolean isArabic(int c) {
        return (c >= 0x0600 && c <= 0x06FF) || (c >= 0x0750 && c <= 0x077F);
    }

    private static boolean isCjkOrThai(int c) {
        return (c >= 0x3400 && c <= 0x4DBF)
                || (c >= 0x4E00 && c <= 0x9FFF)
                || (c >= 0xF900 && c <= 0xFAFF)
                || (c >= 0x20000 && c <= 0x2CEAF)
                || (c >= 0x3040 && c <= 0x30FF)
                || (c >= 0xAC00 && c <= 0xD7AF)
                || (c >= 0x0E00 && c <= 0x0E7F);
    }

    private static boolean isKhmerOrBurmese(int c) {
        return (c >= 0x1780 && c <= 0x17FF) || (c >= 0x1000 && c <= 0x109F);
    }

    private static boolean isUnsafeZipPath(@Nullable String name) {
        if (name == null || name.isEmpty() || name.indexOf(':') >= 0) {
            return true;
        }
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch < 0x20 || ch == 0x7F) {
                return true;
            }
        }
        if (name.startsWith("/") || name.startsWith("\\")) {
            return true;
        }
        for (String part : name.replace('\\', '/').split("/", -1)) {
            if ("..".equals(part) || ".".equals(part)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, JsonVal> parseTopLevelJsonObject(String json, String entryName, List<String> violations) {
        Map<String, JsonVal> out = new LinkedHashMap<>();
        JsonCursor cur = new JsonCursor(json);
        cur.skipWs();
        if (cur.eof() || cur.peek() != '{') {
            violations.add("metadata_json_invalid: expected object in " + entryName);
            return out;
        }
        cur.i++;
        cur.skipWs();
        if (consumeClosingBrace(cur, entryName, violations)) {
            return out;
        }
        parseJsonMembers(cur, entryName, out, violations);
        return out;
    }

    private static void parseJsonMembers(
            JsonCursor cur, String entryName, Map<String, JsonVal> out, List<String> violations) {
        while (!cur.eof()) {
            if (!parseSingleJsonMember(cur, entryName, out, violations)) {
                return;
            }
            cur.skipWs();
            if (cur.eof()) {
                break;
            }
            if (consumeClosingBrace(cur, entryName, violations)) {
                return;
            }
            if (cur.peek() != ',') {
                violations.add("metadata_json_invalid: expected comma in " + entryName);
                return;
            }
            cur.i++;
            cur.skipWs();
        }
        violations.add("metadata_json_invalid: unterminated object in " + entryName);
    }

    private static boolean parseSingleJsonMember(
            JsonCursor cur, String entryName, Map<String, JsonVal> out, List<String> violations) {
        String key = parseJsonString(cur);
        if (key == null) {
            violations.add("metadata_json_invalid: malformed key in " + entryName);
            return false;
        }
        cur.skipWs();
        if (cur.eof() || cur.peek() != ':') {
            violations.add("metadata_json_invalid: missing colon in " + entryName);
            return false;
        }
        cur.i++;
        cur.skipWs();
        JsonVal val = parseJsonValue(cur);
        if (val == null) {
            violations.add("metadata_json_invalid: malformed value in " + entryName);
            return false;
        }
        if (out.putIfAbsent(key, val) != null) {
            violations.add("metadata_json_duplicate_key: " + key + " in " + entryName);
        }
        return true;
    }

    private static boolean consumeClosingBrace(JsonCursor cur, String entryName, List<String> violations) {
        if (cur.eof() || cur.peek() != '}') {
            return false;
        }
        cur.i++;
        cur.skipWs();
        if (!cur.eof()) {
            violations.add("metadata_json_invalid: trailing data after object in " + entryName);
        }
        return true;
    }

    private static @Nullable JsonVal parseJsonValue(JsonCursor cur) {
        if (cur.eof()) {
            return null;
        }
        char c = cur.peek();
        if (c == '"') {
            String s = parseJsonString(cur);
            return s == null ? null : new JsonVal(JsonKind.STRING, s, false);
        }
        JsonVal boolVal = tryParseJsonBoolean(cur);
        if (boolVal != null) {
            return boolVal;
        }
        if (c == '{' || c == '[') {
            return skipJsonContainer(cur) ? new JsonVal(JsonKind.OTHER, null, false) : null;
        }
        skipJsonBareToken(cur);
        return new JsonVal(JsonKind.OTHER, null, false);
    }

    private static @Nullable JsonVal tryParseJsonBoolean(JsonCursor cur) {
        if (cur.s.startsWith("true", cur.i) && isJsonDelimiterAfter(cur.s, cur.i + 4)) {
            cur.i += 4;
            return new JsonVal(JsonKind.BOOLEAN, null, true);
        }
        if (cur.s.startsWith("false", cur.i) && isJsonDelimiterAfter(cur.s, cur.i + 5)) {
            cur.i += 5;
            return new JsonVal(JsonKind.BOOLEAN, null, false);
        }
        return null;
    }

    private static void skipJsonBareToken(JsonCursor cur) {
        while (!cur.eof() && !isJsonDelimiterAfter(cur.s, cur.i)) {
            cur.i++;
        }
    }

    private static boolean skipJsonContainer(JsonCursor cur) {
        int depth = 0;
        while (!cur.eof()) {
            char c = cur.peek();
            if (c == '"') {
                if (parseJsonString(cur) == null) {
                    return false;
                }
                continue;
            }
            if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth == 0) {
                    cur.i++;
                    return true;
                }
            }
            cur.i++;
        }
        return false;
    }

    private static boolean isJsonDelimiterAfter(String s, int pos) {
        if (pos >= s.length()) {
            return true;
        }
        char c = s.charAt(pos);
        return Character.isWhitespace(c) || c == ',' || c == '}' || c == ']';
    }

    private static @Nullable String parseJsonString(JsonCursor cur) {
        if (cur.eof() || cur.peek() != '"') {
            return null;
        }
        cur.i++;
        StringBuilder sb = new StringBuilder();
        while (!cur.eof()) {
            char c = cur.s.charAt(cur.i++);
            if (c == '"') {
                return sb.toString();
            }
            if (c < 0x20) {
                return null;
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (!appendJsonEscape(cur, sb)) {
                return null;
            }
        }
        return null;
    }

    private static boolean appendJsonEscape(JsonCursor cur, StringBuilder sb) {
        if (cur.eof()) {
            return false;
        }
        char esc = cur.s.charAt(cur.i++);
        return switch (esc) {
            case '"', '\\', '/' -> {
                sb.append(esc);
                yield true;
            }
            case 'b' -> {
                sb.append('\b');
                yield true;
            }
            case 'f' -> {
                sb.append('\f');
                yield true;
            }
            case 'n' -> {
                sb.append('\n');
                yield true;
            }
            case 'r' -> {
                sb.append('\r');
                yield true;
            }
            case 't' -> {
                sb.append('\t');
                yield true;
            }
            case 'u' -> appendUnicodeEscape(cur, sb);
            default -> false;
        };
    }

    private static boolean appendUnicodeEscape(JsonCursor cur, StringBuilder sb) {
        if (cur.i + 4 > cur.s.length()) {
            return false;
        }
        int codeUnit = parseHex4(cur.s, cur.i);
        if (codeUnit < 0) {
            return false;
        }
        cur.i += 4;
        sb.append((char) codeUnit);
        return true;
    }

    private static int parseHex4(String s, int offset) {
        int val = 0;
        for (int k = 0; k < 4; k++) {
            int d = Character.digit(s.charAt(offset + k), 16);
            if (d < 0) {
                return -1;
            }
            val = (val << 4) | d;
        }
        return val;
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
        int i = 0;
        while (i + 1 < tagBlock.length()) {
            i = parseOneKaraokeTag(tagBlock, i, out);
        }
        return List.copyOf(out);
    }

    private static int parseOneKaraokeTag(String tagBlock, int pos, List<Integer> out) {
        int len = tagBlock.length();
        char c1 = tagBlock.charAt(pos + 1);
        if (tagBlock.charAt(pos) != '\\' || (c1 != 'k' && c1 != 'K')) {
            return pos + 1;
        }
        int j = pos + 2;
        if (j < len && isKaraokeVariantChar(tagBlock.charAt(j))) {
            j++;
        } else if (j < len && Character.isLetter(tagBlock.charAt(j))) {
            return j + 1;
        }
        return readKaraokeDuration(tagBlock, j, out);
    }

    private static int readKaraokeDuration(String tagBlock, int start, List<Integer> out) {
        int len = tagBlock.length();
        int j = start;
        boolean negative = j < len && tagBlock.charAt(j) == '-';
        if (negative) {
            j++;
        }
        int startDigits = j;
        while (j < len && Character.isDigit(tagBlock.charAt(j))) {
            j++;
        }
        out.add(parseSignedIntOrInvalid(tagBlock, startDigits, j, negative));
        return j;
    }

    private static int parseSignedIntOrInvalid(String s, int start, int end, boolean negative) {
        if (end <= start) {
            return -1;
        }
        try {
            int val = Integer.parseInt(s.substring(start, end));
            return negative ? -val : val;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static boolean isKaraokeVariantChar(char c) {
        return c == 'f' || c == 'F' || c == 'o' || c == 'O';
    }
}
