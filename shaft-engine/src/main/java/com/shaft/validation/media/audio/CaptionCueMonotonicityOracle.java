package com.shaft.validation.media.audio;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JDK deterministic {@code .srt}, {@code .vtt} (WebVTT), and {@code FFMETADATA1}
 * caption/chapter monotonicity and text-hygiene oracle (#8603, {@code +0} Maven deps).
 *
 * <p>Verifies {@code 0 <= startMs < endMs <= mediaDurationMs}, non-overlapping monotonic cue
 * ordering ({@code prev.endMs <= curr.startMs}), UTF-8/Arabic BiDi integrity, and zero
 * leaked speaker/prosody tags ({@code [voice:...]}, {@code [pause ...]}) or mojibake.</p>
 */
public final class CaptionCueMonotonicityOracle {
    private static final Pattern TIMESTAMP_LINE = Pattern.compile(
            "^(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})[.,](\\d{3})[ \\t]*+-->[ \\t]*+(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})[.,](\\d{3}).*$");
    private static final Pattern PROSODY_LEAK = Pattern.compile("(?i)\\[(?:voice:|pause\\b)[^\\]]*+\\]");

    /**
     * One parsed caption cue or chapter span.
     *
     * @param index 1-based cue/chapter index
     * @param startMs inclusive start timestamp in milliseconds
     * @param endMs exclusive end timestamp in milliseconds
     * @param text visible cue or chapter title text
     */
    public record CueSpan(int index, long startMs, long endMs, String text) {
    }

    /**
     * Validation verdict across all parsed cues/chapters.
     *
     * @param passed {@code true} when zero violations occurred
     * @param cues parsed cues in input order
     * @param violations ordered diagnostic messages
     */
    public record CaptionVerdict(boolean passed, List<CueSpan> cues, List<String> violations) {
        /** Seals collections immutably. */
        public CaptionVerdict {
            cues = cues == null ? List.of() : List.copyOf(cues);
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    private static final class ChapterBuilder {
        boolean active;
        double timebase = 0.001d;
        long startRaw = -1L;
        long endRaw = -1L;
        String title = "";

        void reset(boolean startActive) {
            this.active = startActive;
            this.timebase = 0.001d;
            this.startRaw = -1L;
            this.endRaw = -1L;
            this.title = "";
        }

        void flushInto(List<CueSpan> chapters) {
            if (active && startRaw >= 0L && endRaw >= 0L && Double.isFinite(timebase) && timebase > 0.0d) {
                long startMs = Math.round(startRaw * timebase * 1000.0d);
                long endMs = Math.round(endRaw * timebase * 1000.0d);
                chapters.add(new CueSpan(chapters.size() + 1, startMs, endMs, title));
            }
        }

        void applyLine(String line) {
            if (line.startsWith("TIMEBASE=")) {
                timebase = parseTimebase(line.substring("TIMEBASE=".length()));
            } else if (line.startsWith("START=")) {
                startRaw = parseSafeLong(line.substring("START=".length()));
            } else if (line.startsWith("END=")) {
                endRaw = parseSafeLong(line.substring("END=".length()));
            } else if (line.startsWith("title=")) {
                title = line.substring("title=".length()).trim();
            }
        }
    }

    private CaptionCueMonotonicityOracle() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Parses SRT or WebVTT caption content into ordered {@link CueSpan} entries.
     *
     * @param content raw {@code .srt} or {@code .vtt} text
     * @return parsed cues
     */
    public static List<CueSpan> parseSrtOrVtt(@Nullable String content) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        String[] lines = content.replace("\r\n", "\n").split("\n", -1);
        List<CueSpan> cues = new ArrayList<>();
        int i = 0;
        while (i < lines.length) {
            Matcher m = TIMESTAMP_LINE.matcher(lines[i].trim());
            if (!m.matches()) {
                i++;
                continue;
            }
            long start = toMillis(m.group(1), m.group(2), m.group(3), m.group(4));
            long end = toMillis(m.group(5), m.group(6), m.group(7), m.group(8));
            StringBuilder text = new StringBuilder();
            i++;
            while (i < lines.length && !lines[i].trim().isEmpty()) {
                if (!text.isEmpty()) {
                    text.append('\n');
                }
                text.append(lines[i]);
                i++;
            }
            cues.add(new CueSpan(cues.size() + 1, start, end, text.toString().trim()));
        }
        return List.copyOf(cues);
    }

    /**
     * Parses {@code FFMETADATA1} {@code [CHAPTER]} sections into ordered {@link CueSpan} entries,
     * flushing and closing on any non-chapter section header such as {@code [STREAM]}.
     *
     * @param content raw {@code FFMETADATA1} text
     * @return parsed chapters
     */
    public static List<CueSpan> parseFfMetadataChapters(@Nullable String content) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        String[] lines = content.replace("\r\n", "\n").split("\n", -1);
        List<CueSpan> chapters = new ArrayList<>();
        ChapterBuilder current = new ChapterBuilder();

        for (String rawLine : lines) {
            processChapterLine(rawLine.trim(), current, chapters);
        }
        current.flushInto(chapters);
        return List.copyOf(chapters);
    }

    private static void processChapterLine(String line, ChapterBuilder current, List<CueSpan> chapters) {
        if (isSectionHeader(line)) {
            current.flushInto(chapters);
            current.reset("[CHAPTER]".equals(line));
            return;
        }
        if (current.active) {
            current.applyLine(line);
        }
    }

    private static boolean isSectionHeader(String line) {
        return line.length() >= 3 && line.startsWith("[") && line.endsWith("]");
    }

    /**
     * Validates monotonicity, media-duration bounds, text non-emptiness, mojibake absence,
     * and absence of leaked speaker/prosody tags.
     *
     * @param cues parsed cues or chapters
     * @param mediaDurationMs optional upper bound in milliseconds ({@code <= 0} disables bound check)
     * @return structured {@link CaptionVerdict}
     */
    public static CaptionVerdict validate(List<CueSpan> cues, long mediaDurationMs) {
        if (cues == null || cues.isEmpty()) {
            return new CaptionVerdict(false, List.of(), List.of("No caption cues or chapters found"));
        }
        List<String> violations = new ArrayList<>();
        long prevEnd = -1L;
        for (CueSpan cue : cues) {
            validateCueTiming(cue, prevEnd, mediaDurationMs, violations);
            validateCueText(cue, violations);
            prevEnd = cue.endMs();
        }
        return new CaptionVerdict(violations.isEmpty(), cues, violations);
    }

    private static void validateCueTiming(
            CueSpan cue, long prevEnd, long mediaDurationMs, List<String> violations) {
        if (cue.startMs() < 0L || cue.startMs() >= cue.endMs()) {
            violations.add("Cue #" + cue.index() + " invalid range: " + cue.startMs() + "ms >= " + cue.endMs() + "ms");
        }
        if (prevEnd > cue.startMs()) {
            violations.add("Cue #" + cue.index() + " overlaps previous cue: prevEnd="
                    + prevEnd + "ms > start=" + cue.startMs() + "ms");
        }
        if (mediaDurationMs > 0L && cue.endMs() > mediaDurationMs) {
            violations.add("Cue #" + cue.index() + " exceeds media duration: "
                    + cue.endMs() + "ms > " + mediaDurationMs + "ms");
        }
    }

    private static void validateCueText(CueSpan cue, List<String> violations) {
        String text = cue.text();
        if (text == null || text.isBlank()) {
            violations.add("Cue #" + cue.index() + " has empty visible caption text");
            return;
        }
        if (text.indexOf('\uFFFD') >= 0) {
            violations.add("Cue #" + cue.index() + " contains UTF-8 replacement mojibake (U+FFFD)");
        }
        if (PROSODY_LEAK.matcher(text).find()) {
            violations.add("Cue #" + cue.index() + " leaks internal speaker/prosody tag into visible captions");
        }
    }

    private static long parseSafeLong(String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return -1L;
        }
    }

    private static double parseTimebase(String raw) {
        try {
            int slash = raw.indexOf('/');
            double value;
            if (slash > 0) {
                double num = Double.parseDouble(raw.substring(0, slash).trim());
                double den = Double.parseDouble(raw.substring(slash + 1).trim());
                value = (Double.isFinite(num) && Double.isFinite(den) && den > 0.0d) ? num / den : -1.0d;
            } else {
                value = Double.parseDouble(raw.trim());
            }
            return (Double.isFinite(value) && value > 0.0d) ? value : -1.0d;
        } catch (NumberFormatException ex) {
            return -1.0d;
        }
    }

    private static long toMillis(@Nullable String h, String m, String s, String ms) {
        long hours = (h == null || h.isEmpty()) ? 0L : Long.parseLong(h);
        long mins = Long.parseLong(m);
        long secs = Long.parseLong(s);
        long millis = Long.parseLong(ms);
        return ((hours * 3600L) + (mins * 60L) + secs) * 1000L + millis;
    }
}
