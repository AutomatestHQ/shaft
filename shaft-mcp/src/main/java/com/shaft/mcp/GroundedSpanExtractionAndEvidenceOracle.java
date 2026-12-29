/* SPDX-License-Identifier: Apache-2.0 */
package com.shaft.mcp;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clean-room pure-JDK 17 span-grounding oracle inspired by google/langextract (Apache-2.0).
 * Grounds AI-extracted assertions and failure fields to exact character intervals in DOM/log/PDF text.
 */
public final class GroundedSpanExtractionAndEvidenceOracle {
    private static final Pattern TOKEN_PATTERN =
            Pattern.compile("[\\p{L}\\p{N}_]+|[^\\p{L}\\p{N}_\\s]", Pattern.UNICODE_CHARACTER_CLASS);
    private static final int MAX_FUZZY_EXTRACTION_TOKENS = 256;
    private static final long MAX_FUZZY_DP_OPS = 25_000_000L;

    private GroundedSpanExtractionAndEvidenceOracle() {}

    public enum AlignmentStatus {
        MATCH_EXACT,
        MATCH_FUZZY,
        UNGROUNDED
    }

    public record CharInterval(int startPos, int endPos) {
        public CharInterval {
            if (startPos < 0 || endPos <= startPos) {
                throw new IllegalArgumentException("Invalid CharInterval [" + startPos + ", " + endPos + ")");
            }
        }
    }

    public record CandidateExtraction(String extractionClass, String extractionText, Map<String, String> attributes) {
        public CandidateExtraction {
            Objects.requireNonNull(extractionClass, "extractionClass");
            extractionText = extractionText == null ? "" : extractionText;
            attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        }
    }

    public record GroundedClaim(
            String extractionClass,
            String extractedText,
            String matchedSourceSpan,
            CharInterval charInterval,
            AlignmentStatus status,
            Map<String, String> attributes) {}

    public record AuditReport(
            boolean allGrounded,
            List<GroundedClaim> groundedClaims,
            List<CandidateExtraction> quarantinedClaims,
            String allureHtmlSnippet) {}

    private record IndexedToken(String foldedKey, int startPos, int endPos) {}

    public static String foldTokenKey(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        String nfd = Normalizer.normalize(nfkc, Normalizer.Form.NFD);
        StringBuilder sb = new StringBuilder(nfd.length());
        for (int i = 0; i < nfd.length(); i++) {
            char ch = nfd.charAt(i);
            if (isIgnorableMark(ch)) {
                continue;
            }
            sb.append(foldArabicChar(ch));
        }
        String out = sb.toString();
        return stripEnglishPluralS(out);
    }

    private static boolean isIgnorableMark(char ch) {
        return Character.getType(ch) == Character.NON_SPACING_MARK || ch == '\u0640';
    }

    private static char foldArabicChar(char ch) {
        return switch (ch) {
            case '\u0623', '\u0625', '\u0622' -> '\u0627';
            case '\u0649' -> '\u064A';
            case '\u0629' -> '\u0647';
            default -> ch;
        };
    }

    private static String stripEnglishPluralS(String out) {
        if (out.length() > 3 && out.endsWith("s") && !out.endsWith("ss") && isAsciiAlpha(out)) {
            return out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static boolean isAsciiAlpha(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 'a' || c > 'z') {
                return false;
            }
        }
        return true;
    }

    private static boolean isBlankOrControl(String s) {
        if (s == null || s.isEmpty()) {
            return true;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int t = Character.getType(c);
            if (!Character.isWhitespace(c) && t != Character.CONTROL && t != Character.FORMAT) {
                return false;
            }
        }
        return true;
    }

    private static List<IndexedToken> tokenize(String text) {
        List<IndexedToken> out = new ArrayList<>();
        Matcher m = TOKEN_PATTERN.matcher(text);
        while (m.find()) {
            String key = foldTokenKey(m.group());
            if (!key.isEmpty()) {
                out.add(new IndexedToken(key, m.start(), m.end()));
            }
        }
        return out;
    }

    private static int[] bestLcsSpan(
            List<IndexedToken> src, List<String> ext, double threshold, double minDensity) {
        int n = src.size();
        int m = ext.size();
        if (!withinFuzzyBudget(n, m)) {
            return null;
        }
        int[][] dp = newDpRow(m, 0);
        int[] bestStart = new int[m + 1];
        int[] bestEnd = new int[m + 1];
        for (int k = 0; k <= m; k++) {
            bestStart[k] = -1;
        }
        for (int i = 0; i < n; i++) {
            dp = stepLcsRow(dp, src.get(i).foldedKey(), ext, i + 1);
            updateBestSpans(dp[m], i + 1, m, bestStart, bestEnd);
        }
        return selectDenseSpan(bestStart, bestEnd, m, threshold, minDensity);
    }

    private static boolean withinFuzzyBudget(int n, int m) {
        return n > 0 && m > 0 && m <= MAX_FUZZY_EXTRACTION_TOKENS && (long) n * m * m <= MAX_FUZZY_DP_OPS;
    }

    private static int[][] newDpRow(int m, int startPos) {
        int[][] row = new int[m + 1][m + 1];
        for (int j = 0; j <= m; j++) {
            row[j][0] = startPos;
            for (int k = 1; k <= m; k++) {
                row[j][k] = -1;
            }
        }
        return row;
    }

    private static int[][] stepLcsRow(int[][] dp, String sk, List<String> ext, int nextStart) {
        int m = ext.size();
        int[][] next = newDpRow(m, nextStart);
        for (int j = 1; j <= m; j++) {
            boolean eq = sk.equals(ext.get(j - 1));
            for (int k = 1; k <= j; k++) {
                int cand = Math.max(dp[j][k], next[j - 1][k]);
                if (eq && dp[j - 1][k - 1] > cand) {
                    cand = dp[j - 1][k - 1];
                }
                next[j][k] = cand;
            }
        }
        return next;
    }

    private static void updateBestSpans(int[] rowM, int end, int m, int[] bestStart, int[] bestEnd) {
        for (int k = 1; k <= m; k++) {
            int s = rowM[k];
            if (s >= 0 && (bestStart[k] < 0 || (end - s) < (bestEnd[k] - bestStart[k]))) {
                bestStart[k] = s;
                bestEnd[k] = end;
            }
        }
    }

    private static int[] selectDenseSpan(
            int[] bestStart, int[] bestEnd, int m, double threshold, double minDensity) {
        int needed = Math.max(1, (int) Math.ceil(m * threshold));
        for (int k = m; k >= needed; k--) {
            if (bestStart[k] >= 0) {
                int spanLen = bestEnd[k] - bestStart[k];
                if (spanLen > 0 && ((double) k / spanLen) >= minDensity) {
                    return new int[] {bestStart[k], bestEnd[k]};
                }
            }
        }
        return null;
    }

    private static List<List<int[]>> collectAllOccurrences(
            List<IndexedToken> srcTokens, List<List<String>> extKeysList) {
        List<List<int[]>> occsPerItem = new ArrayList<>(extKeysList.size());
        for (List<String> ek : extKeysList) {
            occsPerItem.add(findExactOccurrences(srcTokens, ek));
        }
        return occsPerItem;
    }

    private static List<int[]> findExactOccurrences(List<IndexedToken> srcTokens, List<String> ek) {
        List<int[]> occs = new ArrayList<>();
        int m = ek.size();
        for (int i = 0; i <= srcTokens.size() - m; i++) {
            if (matchesAt(srcTokens, ek, i)) {
                occs.add(new int[] {i, i + m});
            }
        }
        return occs;
    }

    private static boolean matchesAt(List<IndexedToken> srcTokens, List<String> ek, int offset) {
        for (int j = 0; j < ek.size(); j++) {
            if (!srcTokens.get(offset + j).foldedKey().equals(ek.get(j))) {
                return false;
            }
        }
        return true;
    }

    public static AuditReport verifyAndGround(
            String evidenceSource, List<CandidateExtraction> candidates, double fuzzyThreshold, double minDensity) {
        Objects.requireNonNull(evidenceSource, "evidenceSource");
        Objects.requireNonNull(candidates, "candidates");
        List<IndexedToken> srcTokens = tokenize(evidenceSource);
        List<CandidateExtraction> nonBlank = new ArrayList<>();
        List<List<String>> extKeysList = new ArrayList<>();
        for (CandidateExtraction cand : candidates) {
            if (isBlankOrControl(cand.extractionText())) {
                continue;
            }
            List<String> keys = tokenize(cand.extractionText()).stream().map(IndexedToken::foldedKey).toList();
            if (!keys.isEmpty()) {
                nonBlank.add(cand);
                extKeysList.add(keys);
            }
        }

        Map<Integer, int[]> exactMatches = selectMonotonicExact(collectAllOccurrences(srcTokens, extKeysList));
        List<GroundedClaim> grounded = new ArrayList<>();
        List<CandidateExtraction> quarantined = new ArrayList<>();
        Set<String> seenQuarantined = new LinkedHashSet<>();
        for (int idx = 0; idx < nonBlank.size(); idx++) {
            recordCandidate(evidenceSource, srcTokens, nonBlank.get(idx), extKeysList.get(idx),
                    exactMatches.get(idx), fuzzyThreshold, minDensity, grounded, quarantined, seenQuarantined);
        }

        String snippet = renderAllureSnippet(evidenceSource, grounded);
        return new AuditReport(quarantined.isEmpty(), Collections.unmodifiableList(grounded),
                Collections.unmodifiableList(quarantined), snippet);
    }

    private static void recordCandidate(
            String evidenceSource,
            List<IndexedToken> srcTokens,
            CandidateExtraction cand,
            List<String> extKeys,
            int[] exactSpan,
            double fuzzyThreshold,
            double minDensity,
            List<GroundedClaim> grounded,
            List<CandidateExtraction> quarantined,
            Set<String> seenQuarantined) {
        int[] tokSpan = exactSpan;
        AlignmentStatus status = AlignmentStatus.MATCH_EXACT;
        if (tokSpan == null) {
            tokSpan = bestLcsSpan(srcTokens, extKeys, fuzzyThreshold, minDensity);
            status = AlignmentStatus.MATCH_FUZZY;
        }
        if (tokSpan != null) {
            int cStart = srcTokens.get(tokSpan[0]).startPos();
            int cEnd = srcTokens.get(tokSpan[1] - 1).endPos();
            grounded.add(new GroundedClaim(
                    cand.extractionClass(),
                    cand.extractionText(),
                    evidenceSource.substring(cStart, cEnd),
                    new CharInterval(cStart, cEnd),
                    status,
                    cand.attributes()));
            return;
        }
        String dedupKey = cand.extractionClass() + "::" + String.join(" ", extKeys);
        if (seenQuarantined.add(dedupKey)) {
            quarantined.add(cand);
        }
    }

    private static Map<Integer, int[]> selectMonotonicExact(List<List<int[]>> occsPerItem) {
        record Chain(int itemIdx, int start, int end, int weight, Chain prev) {}
        List<Chain> frontier = new ArrayList<>();
        frontier.add(new Chain(-1, 0, 0, 0, null));
        for (int idx = 0; idx < occsPerItem.size(); idx++) {
            List<Chain> additions = new ArrayList<>();
            for (int[] occ : occsPerItem.get(idx)) {
                Chain bestPrev = frontier.get(0);
                for (Chain f : frontier) {
                    if (f.end() <= occ[0] && f.weight() >= bestPrev.weight()) {
                        bestPrev = f;
                    }
                }
                additions.add(new Chain(idx, occ[0], occ[1], bestPrev.weight() + (occ[1] - occ[0]), bestPrev));
            }
            frontier.addAll(additions);
        }
        Chain best = frontier.get(0);
        for (Chain f : frontier) {
            if (f.weight() > best.weight() || (f.weight() == best.weight() && f.end() < best.end())) {
                best = f;
            }
        }
        Map<Integer, int[]> out = new HashMap<>();
        for (Chain cur = best; cur != null && cur.itemIdx() >= 0; cur = cur.prev()) {
            out.put(cur.itemIdx(), new int[] {cur.start(), cur.end()});
        }
        return out;
    }

    private static String escapeHtml(String raw) {
        return raw.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String renderAllureSnippet(String source, List<GroundedClaim> claims) {
        List<GroundedClaim> ordered = new ArrayList<>(claims);
        ordered.sort((a, b) -> Integer.compare(a.charInterval().startPos(), b.charInterval().startPos()));
        StringBuilder sb = new StringBuilder("<div class=\"shaft-grounded-evidence\" dir=\"auto\">");
        int cursor = 0;
        for (GroundedClaim claim : ordered) {
            int s = claim.charInterval().startPos();
            int e = claim.charInterval().endPos();
            if (s < cursor || e > source.length()) {
                continue;
            }
            if (s > cursor) {
                sb.append(escapeHtml(source.substring(cursor, s)));
            }
            sb.append("<mark data-class=\"")
                    .append(escapeHtml(claim.extractionClass()))
                    .append("\" data-status=\"")
                    .append(claim.status().name())
                    .append("\">")
                    .append(escapeHtml(source.substring(s, e)))
                    .append("</mark>");
            cursor = e;
        }
        if (cursor < source.length()) {
            sb.append(escapeHtml(source.substring(cursor)));
        }
        sb.append("</div>");
        return sb.toString();
    }
}
