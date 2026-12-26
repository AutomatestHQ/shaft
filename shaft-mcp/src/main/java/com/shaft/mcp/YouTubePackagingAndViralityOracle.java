package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-JDK 17 read-only YouTube packaging, shelf truncation, BiDi balance,
 * 168x94 WCAG 2.2 squint contrast, and 8-gate virality / retention-cliff oracle (YTS-SHF-E1).
 *
 * Zero external Maven dependencies; SpotBugs EI_EXPOSE_REP and REDOS clean; zero U+2014 em-dashes.
 */
public final class YouTubePackagingAndViralityOracle {

    public static final int DESKTOP_HOME_MAX_CODEPOINTS = 55;
    public static final int MOBILE_HOME_MAX_CODEPOINTS = 48;
    public static final int SHORTS_OVERLAY_MAX_CODEPOINTS = 44;

    public static final int DESKTOP_HOME_MAX_PX = 520;
    public static final int MOBILE_HOME_MAX_PX = 360;
    public static final int SHORTS_OVERLAY_MAX_PX = 320;

    private static final Set<String> STOPWORDS = Set.of(
            "this", "that", "with", "from", "your", "into", "over", "under",
            "what", "when", "where", "which", "while", "about", "after", "before"
    );

    private YouTubePackagingAndViralityOracle() {
        // utility oracle
    }

    public record ShelfTruncationResult(
            String visibleText,
            int visibleCodepoints,
            int estimatedPixelWidth,
            boolean bidiBalanced,
            boolean fitsDesktopHome,
            boolean fitsMobileHome,
            boolean fitsShortsShelf,
            List<String> defects
    ) {
        public ShelfTruncationResult {
            Objects.requireNonNull(visibleText, "visibleText");
            defects = List.copyOf(Objects.requireNonNull(defects, "defects"));
        }
    }

    public record SquintContrastResult(
            double contrastRatio,
            boolean passesAaNormal,
            boolean passesAaaBadge,
            boolean badgeWordsWithinCap,
            List<String> defects
    ) {
        public SquintContrastResult {
            defects = List.copyOf(Objects.requireNonNull(defects, "defects"));
        }
    }

    public record ViralityOracleReport(
            String verdict,
            String analyticsLagStatus,
            int detectedCliffCount,
            List<Integer> cliffBins,
            List<String> findings
    ) {
        public ViralityOracleReport {
            Objects.requireNonNull(verdict, "verdict");
            Objects.requireNonNull(analyticsLagStatus, "analyticsLagStatus");
            cliffBins = List.copyOf(Objects.requireNonNull(cliffBins, "cliffBins"));
            findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        }
    }

    /**
     * Linear O(N) shelf truncation and Arabic/English BiDi balance simulator.
     */
    public static ShelfTruncationResult simulateShelfTruncation(@Nullable String rawTitle) {
        String input = rawTitle == null ? "" : rawTitle.trim();
        List<String> defects = new ArrayList<>();

        Deque<Character> bidiStack = new ArrayDeque<>();
        boolean hasForbiddenOverride = false;
        boolean noMoreGt = false;
        StringBuilder visible = new StringBuilder(input.length());

        int i = 0;
        int n = input.length();
        while (i < n) {
            if (!noMoreGt && input.charAt(i) == '<') {
                boolean isOpenBdi = isBdiTagPrefix(input, i, "<bdi");
                boolean isCloseBdi = !isOpenBdi && isBdiTagPrefix(input, i, "</bdi");
                if (isOpenBdi || isCloseBdi) {
                    int close = input.indexOf('>', i);
                    if (close < 0) {
                        noMoreGt = true;
                    } else {
                        if (isOpenBdi) {
                            bidiStack.push('b');
                        } else if (!bidiStack.isEmpty() && bidiStack.peek() == 'b') {
                            bidiStack.pop();
                        } else {
                            addUnique(defects, "UNBALANCED_BDI_CLOSING_TAG");
                        }
                        i = close + 1;
                        continue;
                    }
                }
            }
            int cp = input.codePointAt(i);
            i += Character.charCount(cp);

            if (cp >= 0x202A && cp <= 0x202E) {
                hasForbiddenOverride = true;
                continue;
            }
            if (cp >= 0x2066 && cp <= 0x2068) {
                bidiStack.push('u');
                continue;
            }
            if (cp == 0x2069) {
                if (!bidiStack.isEmpty() && bidiStack.peek() == 'u') {
                    bidiStack.pop();
                } else {
                    addUnique(defects, "UNBALANCED_UNICODE_BIDI_ISOLATE");
                }
                continue;
            }
            if (cp == 0x2014) {
                addUnique(defects, "HB5_EM_DASH_FORBIDDEN");
            }
            visible.appendCodePoint(cp);
        }

        if (hasForbiddenOverride) {
            defects.add("RAW_BIDI_DIRECTIONAL_OVERRIDE_FORBIDDEN");
        }
        if (bidiStack.contains('b')) {
            defects.add("UNCLOSED_BDI_TAG");
        }
        if (bidiStack.contains('u')) {
            defects.add("UNCLOSED_UNICODE_BIDI_ISOLATE");
        }

        String vis = visible.toString().trim();
        int cpCount = vis.codePointCount(0, vis.length());
        int px = estimateShelfPixels(vis);

        boolean bidiOk = !hasForbiddenOverride
                && bidiStack.isEmpty()
                && !defects.contains("UNBALANCED_BDI_CLOSING_TAG")
                && !defects.contains("UNBALANCED_UNICODE_BIDI_ISOLATE");

        boolean desktopOk = cpCount > 0 && cpCount <= DESKTOP_HOME_MAX_CODEPOINTS && px <= DESKTOP_HOME_MAX_PX;
        boolean mobileOk = cpCount > 0 && cpCount <= MOBILE_HOME_MAX_CODEPOINTS && px <= MOBILE_HOME_MAX_PX;
        boolean shortsOk = cpCount > 0 && cpCount <= SHORTS_OVERLAY_MAX_CODEPOINTS && px <= SHORTS_OVERLAY_MAX_PX;

        if (cpCount == 0) {
            defects.add("EMPTY_VISIBLE_TITLE");
        }

        return new ShelfTruncationResult(vis, cpCount, px, bidiOk, desktopOk, mobileOk, shortsOk, defects);
    }

    private static boolean isBdiTagPrefix(String input, int offset, String prefix) {
        int plen = prefix.length();
        if (!input.regionMatches(true, offset, prefix, 0, plen)) {
            return false;
        }
        int after = offset + plen;
        if (after >= input.length()) {
            return false;
        }
        char ch = input.charAt(after);
        return ch == '>' || Character.isWhitespace(ch);
    }

    private static void addUnique(List<String> target, String code) {
        if (!target.contains(code)) {
            target.add(code);
        }
    }

    private static int estimateShelfPixels(String visible) {
        int px = 0;
        int idx = 0;
        while (idx < visible.length()) {
            int cp = visible.codePointAt(idx);
            idx += Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                px += 4;
            } else if (cp >= 0x1F300 || (cp >= 0x4E00 && cp <= 0x9FFF)) {
                px += 14;
            } else if (cp >= 'A' && cp <= 'Z') {
                px += 9;
            } else {
                px += 7;
            }
        }
        return px;
    }

    /**
     * Computes WCAG 2.2 relative luminance contrast at 168x94 mobile thumbnail squint scale.
     */
    public static SquintContrastResult computeWcagSquintContrast(int fgRgb24, int bgRgb24, int badgeWordCount) {
        double l1 = relativeLuminance(fgRgb24);
        double l2 = relativeLuminance(bgRgb24);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        double rawRatio = (lighter + 0.05) / (darker + 0.05);
        double ratio = Math.round(rawRatio * 100.0) / 100.0;

        List<String> defects = new ArrayList<>();
        boolean aa = rawRatio >= 4.5;
        boolean aaa = rawRatio >= 7.0;
        boolean wordsOk = badgeWordCount >= 1 && badgeWordCount <= 5;
        if (!aa) {
            defects.add("SQUINT_CONTRAST_BELOW_4_5");
        }
        if (!wordsOk) {
            defects.add("THUMBNAIL_BADGE_WORD_COUNT_OUT_OF_1_TO_5");
        }
        return new SquintContrastResult(ratio, aa, aaa, wordsOk, defects);
    }

    private static double relativeLuminance(int rgb24) {
        double r = linearizeChannel((rgb24 >> 16) & 0xFF);
        double g = linearizeChannel((rgb24 >> 8) & 0xFF);
        double b = linearizeChannel(rgb24 & 0xFF);
        return (0.2126 * r) + (0.7152 * g) + (0.0722 * b);
    }

    private static double linearizeChannel(int channel8) {
        double s = channel8 / 255.0;
        return s <= 0.04045 ? (s / 12.92) : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    /**
     * Linear O(N) lexical duplication check blocking thumbnail copy that repeats > 1 title content word.
     */
    public static List<String> detectTitleThumbnailDuplication(@Nullable String title, @Nullable String thumbnailText) {
        List<String> defects = new ArrayList<>();
        String t = title == null ? "" : title;
        String th = thumbnailText == null ? "" : thumbnailText;
        if (t.indexOf('\u2014') >= 0 || th.indexOf('\u2014') >= 0) {
            defects.add("HB5_EM_DASH_FORBIDDEN");
        }
        Set<String> titleWords = extractContentWords(t);
        Set<String> thumbWords = extractContentWords(th);
        int overlap = 0;
        for (String w : thumbWords) {
            if (titleWords.contains(w)) {
                overlap++;
            }
        }
        if (overlap > 1) {
            defects.add("THUMBNAIL_REPEATS_TITLE_WORDS");
        }
        return List.copyOf(defects);
    }

    private static Set<String> extractContentWords(String text) {
        Set<String> out = new HashSet<>();
        StringBuilder tok = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) {
                tok.appendCodePoint(Character.toLowerCase(cp));
            } else {
                flushWord(tok, out);
            }
        }
        flushWord(tok, out);
        return out;
    }

    private static void flushWord(StringBuilder tok, Set<String> out) {
        if (tok.length() >= 4) {
            String w = tok.toString();
            if (!STOPWORDS.contains(w)) {
                out.add(w);
            }
        }
        tok.setLength(0);
    }

    /**
     * Evaluates the 8-gate virality contract and scans 101-point retention curves (<48h lag-safe).
     */
    public static ViralityOracleReport validateViralityAndRetentionGate(
            int packagingPairCount,
            boolean demandProved,
            boolean deliverPromiseIntact,
            int isolatedVariablesCount,
            double squintContrastRatio,
            double maxStaticSpanSeconds,
            boolean shortsFormat,
            double vocalLufs,
            double masterLufs,
            double truePeakDbtp,
            boolean draftOnlyVisibility,
            @Nullable List<Double> retentionCurve101,
            boolean under48HoursOld
    ) {
        List<String> findings = new ArrayList<>();
        boolean kill = false;

        if (!demandProved) {
            findings.add("G1_MISSING_OUTLIER_OR_COMMENT_DEMAND");
            kill = true;
        }
        if (packagingPairCount < 5) {
            findings.add("G2_FEWER_THAN_5_PACKAGING_PAIRS");
        }
        if (!deliverPromiseIntact) {
            findings.add("G3_DELIVER_PROMISE_BROKEN");
            kill = true;
        }
        if (isolatedVariablesCount != 1) {
            findings.add("G4_SINGLE_VARIABLE_ISOLATION_REQUIRED");
        }
        if (!Double.isFinite(squintContrastRatio) || squintContrastRatio < 4.5) {
            findings.add("G5_SQUINT_CONTRAST_BELOW_4_5");
        }
        double staticLimit = shortsFormat ? 3.0 : 8.0;
        if (!Double.isFinite(maxStaticSpanSeconds) || maxStaticSpanSeconds < 0.0 || maxStaticSpanSeconds > staticLimit) {
            findings.add("G6_STATIC_SPAN_EXCEEDS_LIMIT");
        }
        if (!Double.isFinite(vocalLufs) || !Double.isFinite(masterLufs) || !Double.isFinite(truePeakDbtp)
                || vocalLufs < -17.0 || vocalLufs > -15.0 || masterLufs < -15.0 || masterLufs > -13.0 || truePeakDbtp > -1.5) {
            findings.add("G7_BROADCAST_AUDIO_OUT_OF_RANGE");
        }
        if (!draftOnlyVisibility) {
            findings.add("G8_ADR008_DRAFT_ONLY_CEILING_BREACH");
            kill = true;
        }

        String lagStatus;
        List<Integer> cliffs = new ArrayList<>();
        if (under48HoursOld && (retentionCurve101 == null || retentionCurve101.isEmpty())) {
            lagStatus = "NOT_RETURNED_48H_LAG";
        } else if (retentionCurve101 != null && retentionCurve101.size() == 101) {
            boolean allFinite = true;
            for (Double point : retentionCurve101) {
                if (point == null || !Double.isFinite(point)) {
                    allFinite = false;
                    break;
                }
            }
            if (!allFinite) {
                lagStatus = "INVALID_RETENTION_DATA";
            } else {
                lagStatus = "READY_101_BINS";
                for (int bin = 1; bin < 101; bin++) {
                    double prev = retentionCurve101.get(bin - 1);
                    double curr = retentionCurve101.get(bin);
                    if ((prev - curr) >= 5.0) {
                        cliffs.add(bin);
                    }
                }
            }
        } else {
            lagStatus = "UNAVAILABLE";
        }

        String verdict = kill ? "KILL" : (findings.isEmpty() ? "SHIP" : "FIX");
        return new ViralityOracleReport(verdict, lagStatus, cliffs.size(), cliffs, findings);
    }
}
