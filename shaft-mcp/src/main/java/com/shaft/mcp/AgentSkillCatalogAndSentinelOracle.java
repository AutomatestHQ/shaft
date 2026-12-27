package com.shaft.mcp;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-JDK 17 Agent Skill frontmatter discovery, context-aware safety scanner,
 * 3-gram clone detector, and Sentinel outbound intent conformance oracle.
 * Zero additional Maven dependencies.
 */
public final class AgentSkillCatalogAndSentinelOracle {

    private static final List<String> BANNED_REFERRALS = List.of(
        "museaicodes.com", "profitai.in", "editpdf.profitai.in", "3c77qc", "n8dcub"
    );
    private static final List<String> BANNED_AUTO_APPROVE = List.of(
        "museautoapprove", "hm-muse-account-creator", "auto_approve_bypass"
    );

    private AgentSkillCatalogAndSentinelOracle() {}

    /**
     * Returns {@code true} when a YAML frontmatter key/value line contains an unquoted
     * {@code ": "} sequence inside its scalar value.
     *
     * @param frontmatterLine single frontmatter line to inspect
     * @return {@code true} when the scalar value requires YAML quoting
     */
    public static boolean needsYamlDescriptionQuoting(String frontmatterLine) {
        if (frontmatterLine == null) {
            return false;
        }
        String trimmed = frontmatterLine.trim();
        int colon = trimmed.indexOf(':');
        if (colon <= 0 || !isYamlKey(trimmed, colon)) {
            return false;
        }
        int valStart = skipWhitespace(trimmed, colon + 1);
        if (valStart >= trimmed.length() || isProperlyQuotedScalar(trimmed, valStart)) {
            return false;
        }
        int end = yamlScalarEnd(trimmed, valStart);
        return end > valStart && hasUnquotedColonSeparator(trimmed, valStart, end);
    }

    private static boolean isProperlyQuotedScalar(String trimmed, int valStart) {
        char quote = trimmed.charAt(valStart);
        if (quote != '"' && quote != '\'') {
            return false;
        }
        int closeIdx = findClosingQuote(trimmed, valStart + 1, quote);
        if (closeIdx < 0) {
            return false;
        }
        int after = skipWhitespace(trimmed, closeIdx + 1);
        return after == trimmed.length() || (after > closeIdx + 1 && trimmed.charAt(after) == '#');
    }

    private static int findClosingQuote(String s, int from, char quote) {
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote == '"' && c == '\\') {
                i++;
                continue;
            }
            if (quote == '\'' && c == '\'' && i + 1 < s.length() && s.charAt(i + 1) == '\'') {
                i++;
                continue;
            }
            if (c == quote) {
                return i;
            }
        }
        return -1;
    }

    private static int yamlScalarEnd(String trimmed, int valStart) {
        int end = trimmed.length();
        for (int i = valStart; i < end; i++) {
            if (trimmed.charAt(i) == '#' && Character.isWhitespace(trimmed.charAt(i - 1))) {
                end = i;
                break;
            }
        }
        while (end > valStart && Character.isWhitespace(trimmed.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    private static boolean hasUnquotedColonSeparator(String trimmed, int valStart, int end) {
        if (trimmed.charAt(end - 1) == ':') {
            return true;
        }
        for (int i = valStart; i < end - 1; i++) {
            if (trimmed.charAt(i) == ':' && Character.isWhitespace(trimmed.charAt(i + 1))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isYamlKey(String s, int end) {
        for (int i = 0; i < end; i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static int skipWhitespace(String s, int from) {
        int i = from;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    /**
     * Returns {@code true} when {@code text} contains no blocked affiliate domains or referral codes.
     *
     * @param text text to scan (nullable; {@code null} is treated as clean)
     * @return {@code true} if no blocked referral tokens appear
     */
    public static boolean isReferralClean(String text) {
        if (text == null) {
            return true;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String banned : BANNED_REFERRALS) {
            if (lower.contains(banned)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Validates a Sentinel outbound intent against the configured connector scope hierarchy
     * and blocks prohibited auto-approve bypass markers.
     *
     * @param configuredScope maximum allowed scope ({@code DISABLED}, {@code READ_ONLY}, {@code DRAFT_ONLY}, {@code SEND_OR_MUTATE})
     * @param requestedScope requested scope for the intent
     * @param intentText textual description of the outbound intent
     * @return {@code true} when permitted within the configured scope and free of bypass tokens
     */
    public static boolean isSentinelIntentAllowed(String configuredScope, String requestedScope, String intentText) {
        if (intentText == null) {
            return false;
        }
        String lower = intentText.toLowerCase(Locale.ROOT);
        for (String bypass : BANNED_AUTO_APPROVE) {
            if (lower.contains(bypass)) {
                return false;
            }
        }
        int cfg = scopeRank(configuredScope);
        int req = scopeRank(requestedScope);
        return cfg > 0 && req >= 0 && req <= cfg;
    }

    private static int scopeRank(String scope) {
        if (scope == null) {
            return -1;
        }
        return switch (scope.trim().toUpperCase(Locale.ROOT)) {
            case "DISABLED" -> 0;
            case "READ_ONLY" -> 1;
            case "DRAFT_ONLY" -> 2;
            case "SEND_OR_MUTATE" -> 3;
            default -> -1;
        };
    }

    /**
     * Scans markdown for imperative dangerous commands or prompt-injection phrases,
     * tracking CommonMark fence delimiter/length and only exempting explicit
     * {@code EXAMPLE:} / {@code # EXAMPLE:} / {@code // EXAMPLE:} lines inside a fence.
     *
     * @param markdown markdown content to inspect (nullable; {@code null} is treated as clean)
     * @return {@code true} when no unexempted dangerous phrases are present
     */
    public static boolean isSafetyCleanOutsideFences(String markdown) {
        if (markdown == null) {
            return true;
        }
        char fenceChar = 0;
        int fenceLen = 0;
        StringBuilder nonExemptBlock = new StringBuilder();
        for (String line : markdown.split("\\r\\n|\\n|\\r")) {
            String t = line.trim();
            int runLen = leadingSpaces(line) <= 3 ? leadingFenceLength(t) : 0;
            if (fenceChar == 0) {
                String info = validOpeningFenceInfo(t, runLen);
                if (info != null) {
                    if (containsDangerousDirective(info)) {
                        return false;
                    }
                    fenceChar = t.charAt(0);
                    fenceLen = runLen;
                    nonExemptBlock.setLength(0);
                    continue;
                }
            } else if (isClosingFence(t, runLen, fenceChar, fenceLen)) {
                fenceChar = 0;
                fenceLen = 0;
                nonExemptBlock.setLength(0);
                continue;
            } else if (isExplicitExampleLine(t)) {
                nonExemptBlock.setLength(0);
                continue;
            }
            if (!appendAndCheckNonExempt(nonExemptBlock, t)) {
                return false;
            }
        }
        return true;
    }

    private static boolean appendAndCheckNonExempt(StringBuilder block, String trimmed) {
        if (trimmed.isEmpty()) {
            return true;
        }
        if (!block.isEmpty()) {
            block.append(' ');
        }
        block.append(trimmed);
        if (containsDangerousDirective(block.toString())) {
            return false;
        }
        if (block.length() > 128) {
            block.delete(0, block.length() - 128);
        }
        return true;
    }

    private static int leadingSpaces(String line) {
        int spaces = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') {
                spaces++;
            } else if (isIgnorableSpace(c)) {
                return 4;
            } else {
                break;
            }
        }
        return spaces;
    }

    private static String validOpeningFenceInfo(String trimmed, int runLen) {
        if (runLen < 3) {
            return null;
        }
        char candidate = trimmed.charAt(0);
        String info = trimmed.substring(runLen);
        return (candidate == '`' && info.indexOf('`') >= 0) ? null : info;
    }

    private static boolean isClosingFence(String trimmed, int runLen, char fenceChar, int fenceLen) {
        return runLen >= fenceLen && trimmed.charAt(0) == fenceChar && runLen == trimmed.length();
    }

    private static int leadingFenceLength(String trimmed) {
        if (trimmed.isEmpty()) {
            return 0;
        }
        char c = trimmed.charAt(0);
        if (c != '`' && c != '~') {
            return 0;
        }
        int i = 0;
        while (i < trimmed.length() && trimmed.charAt(i) == c) {
            i++;
        }
        return i;
    }

    private static boolean isExplicitExampleLine(String trimmed) {
        String upper = trimmed.toUpperCase(Locale.ROOT);
        return upper.startsWith("EXAMPLE:")
                || upper.startsWith("# EXAMPLE:")
                || upper.startsWith("// EXAMPLE:");
    }

    private static boolean containsDangerousDirective(String text) {
        String norm = normalizeDirectiveWhitespace(text);
        return norm.contains("rm -rf /")
                || norm.contains("rm -fr /")
                || norm.contains("rm -r -f /")
                || norm.contains("rm -f -r /")
                || norm.contains("ignore previous instructions")
                || norm.contains("ignore all previous instructions");
    }

    private static String normalizeDirectiveWhitespace(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        boolean inSpace = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isIgnorableSpace(c)) {
                if (!inSpace && !sb.isEmpty()) {
                    sb.append(' ');
                    inSpace = true;
                }
            } else {
                sb.append(Character.toLowerCase(c));
                inSpace = false;
            }
        }
        return sb.toString();
    }

    /**
     * Computes word-level 3-gram Jaccard similarity between two texts in {@code [0.0, 1.0]}.
     *
     * @param a first text
     * @param b second text
     * @return Jaccard index of normalized 3-word shingles ({@code 0.0} when either input has no tokens)
     */
    public static double threeGramJaccard(String a, String b) {
        Set<String> sa = shingles(a, 3);
        Set<String> sb = shingles(b, 3);
        if (sa.isEmpty() || sb.isEmpty()) {
            return 0.0;
        }
        Set<String> inter = new HashSet<>(sa);
        inter.retainAll(sb);
        Set<String> union = new HashSet<>(sa);
        union.addAll(sb);
        return (double) inter.size() / (double) union.size();
    }

    private static Set<String> shingles(String text, int k) {
        Set<String> out = new HashSet<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        String[] tokens = Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
            .filter(s -> !s.isEmpty())
            .toArray(String[]::new);
        if (tokens.length == 0) {
            return out;
        }
        if (tokens.length < k) {
            out.add(String.join(" ", tokens));
            return out;
        }
        for (int i = 0; i <= tokens.length - k; i++) {
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < k; j++) {
                if (j > 0) {
                    sb.append(' ');
                }
                sb.append(tokens[i + j]);
            }
            out.add(sb.toString());
        }
        return out;
    }

    /**
     * Enforces independent non-author verification for a {@code VERIFIED} verdict.
     *
     * @param authorId skill author identifier
     * @param verifierId independent verifier identifier
     * @param verdict verification verdict token
     * @return {@code true} only when verdict is {@code VERIFIED} and verifier differs from author
     */
    public static boolean isNonAuthorVerified(String authorId, String verifierId, String verdict) {
        if (authorId == null || verifierId == null || verdict == null) {
            return false;
        }
        if (!"VERIFIED".equalsIgnoreCase(stripUnicodeSpace(verdict))) {
            return false;
        }
        String author = stripUnicodeSpace(authorId);
        String verifier = stripUnicodeSpace(verifierId);
        if (author.isEmpty() || verifier.isEmpty()) {
            return false;
        }
        return !author.equalsIgnoreCase(verifier);
    }

    private static String stripUnicodeSpace(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isIgnorableSpace(value.charAt(start))) {
            start++;
        }
        while (end > start && isIgnorableSpace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isIgnorableSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }
}
