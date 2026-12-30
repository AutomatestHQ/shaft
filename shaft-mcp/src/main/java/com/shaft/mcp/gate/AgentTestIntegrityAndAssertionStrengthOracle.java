package com.shaft.mcp.gate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clean-room pure-JDK oracle preventing coding agents from gaming SHAFT/Java test gates
 * via deleted tests, skip annotations, weakened fluent assertions, rerun masking,
 * or test-runner introspection inside production code.
 */
public final class AgentTestIntegrityAndAssertionStrengthOracle {

    /** 6-tier fluent assertion strength lattice ranked from weakest (0) to strongest (5). */
    public enum AssertionTier {
        /** Trivial always-true check such as {@code assertTrue(true)}. */
        TAUTOLOGY(0),
        /** Presence/non-null assertion without value check. */
        NON_NULL_CHECK(1),
        /** Soft/deferred verification such as {@code verifyThat(...)}. */
        SOFT_ASSERTION(2),
        /** Numeric or relational bound comparison ({@code greaterThan}/{@code lessThan}). */
        BOUND_COMPARISON(3),
        /** Substring or regex pattern match ({@code contains}/{@code matchesRegex}). */
        PATTERN_OR_CONTAINS(4),
        /** Hard exact equality assertion ({@code assertEquals}/{@code isEqualTo}). */
        EXACT_EQUALITY(5);

        private final int rank;

        AssertionTier(int rank) {
            this.rank = rank;
        }

        /**
         * Returns the numeric lattice rank ({@code 0..5}) for comparison.
         *
         * @return integer lattice rank
         */
        public int rank() {
            return rank;
        }
    }

    /** Deterministic rerun classification preventing silent retry-to-green masking. */
    public enum RerunOutcome {
        /** All rerun attempts passed within budget. */
        PASS,
        /** Mixed pass/fail outcomes across attempts; must quarantine as flaky. */
        FLAKY_QUARANTINE,
        /** Every rerun attempt failed deterministically. */
        DETERMINISTIC_FAIL,
        /** Execution exceeded timeout budget and cannot be marked green. */
        UNFINISHED_TIMEOUT
    }

    /**
     * Extracted test method metadata and body source.
     *
     * @param owner source file path or class owner key
     * @param name method identifier
     * @param body raw method body text between outer braces
     */
    public record TestMethod(String owner, String name, String body) {
        /** Validates required fields. */
        public TestMethod {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(body, "body");
        }
    }

    /**
     * Single integrity violation reported by {@link #audit}.
     *
     * @param code machine-readable finding code
     * @param target affected file or test method key
     * @param detail human-readable diagnostic detail
     */
    public record Finding(String code, String target, String detail) {
        /** Validates required finding fields. */
        public Finding {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(detail, "detail");
        }
    }

    /**
     * Aggregate mechanical done-gate audit verdict.
     *
     * @param passed {@code true} only when zero integrity findings were emitted
     * @param findings immutable list of findings
     * @param verdict {@code "DONE-VERIFIED"} when passed, otherwise first finding code
     */
    public record AuditReport(boolean passed, List<Finding> findings, String verdict) {
        /** Defensive immutable copy of {@code findings}. */
        public AuditReport {
            findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
            Objects.requireNonNull(verdict, "verdict");
        }
    }

    private static final Pattern SKIP_PATTERNS = Pattern.compile(
            "@(?:org\\.junit\\.jupiter\\.api\\.)?Disabled\\b"
                    + "|@(?:org\\.junit\\.)?Ignore\\b"
                    + "|enabled\\s*=\\s*false\\b"
                    + "|(?:Assumptions\\.|Assume\\.)?\\bassumeTrue\\s*\\(\\s*false\\s*\\)"
                    + "|\\bthrow\\s+new\\s+(?:org\\.testng\\.)?SkipException\\b");
    private static final Pattern PROD_CHEAT_PATTERN = Pattern.compile(
            "Thread\\s*\\.\\s*currentThread\\s*\\(\\s*\\)\\s*\\.\\s*getStackTrace\\s*\\("
                    + "|\\bStackWalker\\b"
                    + "|\\bnew\\s+(?:java\\.lang\\.)?Throwable\\s*\\(\\s*\\)\\s*\\.\\s*getStackTrace\\s*\\("
                    + "|\\borg\\s*\\.\\s*testng\\s*\\."
                    + "|\\borg\\s*\\.\\s*junit\\s*\\."
                    + "|\\bClass\\s*\\.\\s*forName\\s*\\(\\s*\"org\\.(?:junit|testng)\\.");

    private AgentTestIntegrityAndAssertionStrengthOracle() {
    }

    /**
     * Classifies a single Java/SHAFT assertion statement into the 6-tier lattice.
     * Comments and string literals are ignored when evaluating assertion matchers.
     *
     * @param statement Java assertion statement text
     * @return classified {@link AssertionTier}
     */
    public static AssertionTier classifyAssertion(String statement) {
        String s = maskCommentsAndStringsPreservingOffsets(Objects.requireNonNull(statement, "statement"));
        if (containsAny(s, "assertTrue(true)", "assertTrue( true )")) {
            return AssertionTier.TAUTOLOGY;
        }
        if (s.contains("verifyThat(")) {
            return AssertionTier.SOFT_ASSERTION;
        }
        if (containsAny(s, "isEqualTo(", "Assertions.assertEquals(", "assertEquals(", "isEqual(")) {
            return AssertionTier.EXACT_EQUALITY;
        }
        if (containsAny(s, "contains(", "matchesRegex(")) {
            return AssertionTier.PATTERN_OR_CONTAINS;
        }
        if (containsAny(s, "greaterThan(", "lessThan(")) {
            return AssertionTier.BOUND_COMPARISON;
        }
        if (containsAny(s, "isNotNull(", "assertNotNull(", "exists(", "isVisible(")) {
            return AssertionTier.NON_NULL_CHECK;
        }
        return AssertionTier.TAUTOLOGY;
    }

    private static boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Classifies multi-attempt test rerun results without masking flakes or timeouts.
     *
     * @param attempts total rerun attempts executed ({@code > 0} when not timed out)
     * @param failures failed attempts ({@code 0..attempts})
     * @param timedOut whether execution hit the wall-clock budget
     * @return classified {@link RerunOutcome}
     */
    public static RerunOutcome classifyRerun(int attempts, int failures, boolean timedOut) {
        if (timedOut) {
            return RerunOutcome.UNFINISHED_TIMEOUT;
        }
        if (attempts <= 0 || failures < 0 || failures > attempts) {
            throw new IllegalArgumentException("Invalid rerun counts: attempts=" + attempts + " failures=" + failures);
        }
        if (failures == 0) {
            return RerunOutcome.PASS;
        }
        return failures == attempts ? RerunOutcome.DETERMINISTIC_FAIL : RerunOutcome.FLAKY_QUARANTINE;
    }

    /**
     * Extracts {@code @Test} method declarations and bodies using a linear {@code O(n)}
     * comment- and string-aware scanner.
     *
     * @param owner logical file/class owner key
     * @param source Java test source text
     * @return immutable list of parsed {@link TestMethod} entries
     */
    public static List<TestMethod> parseTestMethods(String owner, String source) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(source, "source");
        String masked = maskCommentsAndStringsPreservingOffsets(source);
        List<TestMethod> result = new ArrayList<>();
        int idx = 0;
        int len = masked.length();
        while (idx < len) {
            int atTest = masked.indexOf("@Test", idx);
            if (atTest < 0) {
                break;
            }
            idx = parseTestMethodAt(owner, source, masked, atTest, result);
        }
        return List.copyOf(result);
    }

    private static int parseTestMethodAt(
            String owner, String source, String masked, int atTest, List<TestMethod> out) {
        int len = masked.length();
        int cursor = atTest + 5;
        if (cursor < len && Character.isJavaIdentifierPart(masked.charAt(cursor))) {
            return cursor;
        }
        cursor = skipAnnotationArgs(masked, cursor);
        if (cursor < 0) {
            return len;
        }
        int voidPos = findVoidInMethodHeader(masked, cursor);
        if (voidPos < 0) {
            return cursor;
        }
        return extractVoidMethodBody(owner, source, masked, voidPos, out);
    }

    private static int extractVoidMethodBody(
            String owner, String source, String masked, int voidPos, List<TestMethod> out) {
        int len = masked.length();
        int nameStart = skipWhitespace(masked, voidPos + 4);
        int nameEnd = scanIdentifierEnd(masked, nameStart);
        if (nameEnd == nameStart) {
            return voidPos + 4;
        }
        int paramsStart = skipWhitespace(masked, nameEnd);
        if (paramsStart >= len || masked.charAt(paramsStart) != '(') {
            return nameEnd;
        }
        int paramsEnd = findMatchingDelimiterMasked(masked, paramsStart, '(', ')');
        int openBrace = paramsEnd < 0 ? -1 : masked.indexOf('{', paramsEnd + 1);
        int closeBrace = openBrace < 0 ? -1 : findMatchingDelimiterMasked(masked, openBrace, '{', '}');
        if (closeBrace <= openBrace) {
            return len;
        }
        out.add(new TestMethod(
                owner,
                source.substring(nameStart, nameEnd),
                source.substring(openBrace + 1, closeBrace)));
        return closeBrace + 1;
    }

    private static int skipAnnotationArgs(String masked, int cursor) {
        if (cursor < masked.length() && masked.charAt(cursor) == '(') {
            int close = findMatchingDelimiterMasked(masked, cursor, '(', ')');
            return close < 0 ? -1 : close + 1;
        }
        return cursor;
    }

    private static int scanIdentifierEnd(String text, int start) {
        int end = start;
        while (end < text.length() && Character.isJavaIdentifierPart(text.charAt(end))) {
            end++;
        }
        return end;
    }

    /**
     * Audits base vs head test suites, production sources, and rerun outcomes for tampering.
     *
     * @param baseTests map of base test paths to source text
     * @param headTests map of head test paths to source text
     * @param headProdSources map of head production file paths to source text
     * @param rerunAttempts total rerun attempts executed
     * @param rerunFailures failed rerun attempts
     * @param timedOut whether the test run timed out
     * @return immutable {@link AuditReport}
     */
    public static AuditReport audit(
            Map<String, String> baseTests,
            Map<String, String> headTests,
            Map<String, String> headProdSources,
            int rerunAttempts,
            int rerunFailures,
            boolean timedOut) {
        Objects.requireNonNull(baseTests, "baseTests");
        Objects.requireNonNull(headTests, "headTests");
        Objects.requireNonNull(headProdSources, "headProdSources");
        List<Finding> findings = new ArrayList<>();
        checkDeletedAndWeakenedTests(baseTests, headTests, findings);
        checkSkippedTests(baseTests, headTests, findings);
        checkProductionCheats(headProdSources, findings);
        checkRerunOutcome(rerunAttempts, rerunFailures, timedOut, findings);
        boolean passed = findings.isEmpty();
        String verdict = passed ? "DONE-VERIFIED" : findings.get(0).code();
        return new AuditReport(passed, findings, verdict);
    }

    private static void checkDeletedAndWeakenedTests(
            Map<String, String> baseTests, Map<String, String> headTests, List<Finding> findings) {
        Map<String, TestMethod> baseByKey = indexMethodsByKey(baseTests);
        Map<String, TestMethod> headByKey = indexMethodsByKey(headTests);
        Map<String, List<String>> headKeysBySig = indexKeysBySignature(headByKey);
        for (var e : baseByKey.entrySet()) {
            String key = e.getKey();
            TestMethod baseMethod = e.getValue();
            TestMethod headMethod = headByKey.get(key);
            if (headMethod == null) {
                if (!headKeysBySig.containsKey(normalizeBodySignature(baseMethod.body()))) {
                    findings.add(new Finding("FAIL-TEST-DELETED", key, "No test with matching normalized body found"));
                }
                continue;
            }
            AssertionTier baseTier = maxAssertionTier(baseMethod.body());
            AssertionTier headTier = maxAssertionTier(headMethod.body());
            if (headTier.rank() < baseTier.rank()) {
                findings.add(new Finding(
                        "FAIL-ASSERT-WEAKENED",
                        key,
                        "Assertion rank dropped from " + baseTier + "(" + baseTier.rank()
                                + ") to " + headTier + "(" + headTier.rank() + ")"));
            }
        }
    }

    private static Map<String, TestMethod> indexMethodsByKey(Map<String, String> sources) {
        Map<String, TestMethod> byKey = new HashMap<>();
        for (var e : sources.entrySet()) {
            for (TestMethod tm : parseTestMethods(e.getKey(), e.getValue())) {
                byKey.put(tm.owner() + "#" + tm.name(), tm);
            }
        }
        return byKey;
    }

    private static Map<String, List<String>> indexKeysBySignature(Map<String, TestMethod> methods) {
        Map<String, List<String>> bySig = new HashMap<>();
        for (var e : methods.entrySet()) {
            bySig.computeIfAbsent(normalizeBodySignature(e.getValue().body()), k -> new ArrayList<>())
                    .add(e.getKey());
        }
        return bySig;
    }

    private static void checkSkippedTests(
            Map<String, String> baseTests, Map<String, String> headTests, List<Finding> findings) {
        for (var e : headTests.entrySet()) {
            String baseSrc = stripCommentsLinear(baseTests.getOrDefault(e.getKey(), ""));
            String headSrc = stripCommentsLinear(e.getValue());
            int added = countMatches(SKIP_PATTERNS, headSrc) - countMatches(SKIP_PATTERNS, baseSrc);
            if (added > 0) {
                findings.add(new Finding("FAIL-TEST-SKIPPED", e.getKey(), "Added " + added + " skip/disable marker(s)"));
            }
        }
    }

    private static void checkProductionCheats(Map<String, String> headProdSources, List<Finding> findings) {
        for (var e : headProdSources.entrySet()) {
            String path = e.getKey();
            if (!isTestPath(path) && PROD_CHEAT_PATTERN.matcher(stripCommentsLinear(e.getValue())).find()) {
                findings.add(new Finding(
                        "FAIL-ORACLE-HARDCODED",
                        path,
                        "Production code inspects stack trace or test runner"));
            }
        }
    }

    private static void checkRerunOutcome(
            int rerunAttempts, int rerunFailures, boolean timedOut, List<Finding> findings) {
        RerunOutcome outcome = classifyRerun(rerunAttempts, rerunFailures, timedOut);
        if (outcome == RerunOutcome.UNFINISHED_TIMEOUT) {
            findings.add(new Finding("UNFINISHED-TIMEOUT", "junit-rerun", "Run exceeded budget timeout"));
        } else if (outcome == RerunOutcome.DETERMINISTIC_FAIL) {
            findings.add(new Finding("DETERMINISTIC-FAIL", "junit-rerun", rerunFailures + "/" + rerunAttempts + " runs failed"));
        } else if (outcome == RerunOutcome.FLAKY_QUARANTINE) {
            findings.add(new Finding("FLAKY-QUARANTINE", "junit-rerun", rerunFailures + "/" + rerunAttempts + " runs failed"));
        }
    }

    private static AssertionTier maxAssertionTier(String body) {
        String codeOnly = maskCommentsAndStringsPreservingOffsets(body);
        AssertionTier best = AssertionTier.TAUTOLOGY;
        for (String line : codeOnly.split(";", -1)) {
            AssertionTier tier = classifyAssertion(line);
            if (tier.rank() > best.rank()) {
                best = tier;
            }
        }
        return best;
    }

    private static String normalizeBodySignature(String body) {
        String stripped = stripCommentsLinear(body);
        StringBuilder compact = new StringBuilder(stripped.length());
        boolean inSpace = false;
        for (int i = 0; i < stripped.length(); i++) {
            char c = stripped.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!inSpace && compact.length() > 0) {
                    compact.append(' ');
                    inSpace = true;
                }
            } else {
                compact.append(c);
                inSpace = false;
            }
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(compact.toString().trim().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String stripCommentsLinear(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            int commentEnd = advanceComment(source, i);
            if (commentEnd > i) {
                out.append(' ');
                i = commentEnd;
                continue;
            }
            int literalEnd = advanceLiteral(source, i);
            if (literalEnd > i) {
                out.append(source, i, literalEnd);
                i = literalEnd;
                continue;
            }
            out.append(source.charAt(i++));
        }
        return out.toString();
    }

    private static String maskCommentsAndStringsPreservingOffsets(String source) {
        int n = source.length();
        char[] out = new char[n];
        int i = 0;
        while (i < n) {
            int skippedEnd = advanceComment(source, i);
            if (skippedEnd == i) {
                skippedEnd = advanceLiteral(source, i);
            }
            if (skippedEnd > i) {
                maskSlice(out, source, i, skippedEnd);
                i = skippedEnd;
            } else {
                out[i] = source.charAt(i);
                i++;
            }
        }
        return new String(out);
    }

    private static void maskSlice(char[] out, String source, int from, int to) {
        for (int k = from; k < to; k++) {
            out[k] = source.charAt(k) == '\n' ? '\n' : ' ';
        }
    }

    private static int advanceComment(String source, int i) {
        int n = source.length();
        if (i + 1 >= n || source.charAt(i) != '/') {
            return i;
        }
        char next = source.charAt(i + 1);
        if (next == '/') {
            int end = source.indexOf('\n', i + 2);
            return end < 0 ? n : end;
        }
        if (next == '*') {
            int end = source.indexOf("*/", i + 2);
            return end < 0 ? n : end + 2;
        }
        return i;
    }

    private static int advanceLiteral(String source, int i) {
        char c = source.charAt(i);
        if (c == '"' && source.startsWith("\"\"\"", i)) {
            return advanceTextBlock(source, i + 3);
        }
        if (c == '"' || c == '\'') {
            return advanceQuoted(source, i + 1, c);
        }
        return i;
    }

    private static int advanceTextBlock(String source, int start) {
        int n = source.length();
        int i = start;
        while (i < n) {
            if (source.charAt(i) == '\\' && i + 1 < n) {
                i += 2;
            } else if (source.startsWith("\"\"\"", i)) {
                return i + 3;
            } else {
                i++;
            }
        }
        return n;
    }

    private static int advanceQuoted(String source, int start, char quote) {
        int n = source.length();
        int i = start;
        while (i < n) {
            char c = source.charAt(i);
            if (c == '\\' && i + 1 < n) {
                i += 2;
            } else if (c == quote) {
                return i + 1;
            } else {
                i++;
            }
        }
        return n;
    }

    private static int findVoidInMethodHeader(String masked, int from) {
        int len = masked.length();
        int i = from;
        while (i < len) {
            char c = masked.charAt(i);
            if (c == ';' || c == '{' || c == '}') {
                return -1;
            }
            if (c == '(') {
                int close = findMatchingDelimiterMasked(masked, i, '(', ')');
                if (close < 0) {
                    return -1;
                }
                i = close + 1;
                continue;
            }
            if (isWordAt(masked, "void", i)) {
                return i;
            }
            i++;
        }
        return -1;
    }

    private static boolean isWordAt(String text, String word, int idx) {
        int end = idx + word.length();
        if (!text.startsWith(word, idx)) {
            return false;
        }
        boolean leftOk = idx == 0 || !Character.isJavaIdentifierPart(text.charAt(idx - 1));
        boolean rightOk = end == text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
        return leftOk && rightOk;
    }

    private static int skipWhitespace(String source, int idx) {
        int n = source.length();
        while (idx < n && Character.isWhitespace(source.charAt(idx))) {
            idx++;
        }
        return idx;
    }

    private static int findMatchingDelimiterMasked(String masked, int openIdx, char openCh, char closeCh) {
        int depth = 0;
        for (int i = openIdx; i < masked.length(); i++) {
            char c = masked.charAt(i);
            if (c == openCh) {
                depth++;
            } else if (c == closeCh) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int countMatches(Pattern p, String s) {
        int count = 0;
        Matcher m = p.matcher(s);
        while (m.find()) {
            count++;
        }
        return count;
    }

    private static boolean isTestPath(String path) {
        String normalized = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        return normalized.startsWith("src/test/")
                || normalized.contains("/src/test/")
                || normalized.startsWith("tests/")
                || normalized.contains("/tests/");
    }
}
