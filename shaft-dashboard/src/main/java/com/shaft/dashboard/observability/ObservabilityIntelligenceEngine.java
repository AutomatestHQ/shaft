package com.shaft.dashboard.observability;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * O(L) stack-frame normalizer, 16-hex SHA-256 error fingerprint &amp; Pareto clusterer,
 * Dual-Signal Flake Scorer (SAME_COMMIT_CONFLICT, Outage-Burst Discount, EWMA, Beta(1,19)),
 * Smart Tags, and deterministic PB/AB/SI/ND/TI Defect Auto-Rule Matcher.
 */
public final class ObservabilityIntelligenceEngine {
    /** EWMA transition smoothing factor. */
    public static final double EWMA_ALPHA = 0.25;
    /** Beta(1, 19) prior alpha parameter. */
    public static final double BETA_PRIOR_ALPHA = 1.0;
    /** Beta(1, 19) prior beta parameter. */
    public static final double BETA_PRIOR_BETA = 19.0;
    /** Minimum tests in a run before outage-burst discount activates. */
    public static final int OUTAGE_MIN_TOTAL = 10;
    /** Failure ratio threshold triggering outage-burst discount ({@code w_k = 0}). */
    public static final double OUTAGE_FAIL_RATIO = 0.40;

    private static final Pattern UUID_RE = Pattern.compile(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    private static final Pattern ISO_TS_RE = Pattern.compile(
            "\\b\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:?\\d{2})?\\b");
    private static final Pattern HEX_ADDR_RE = Pattern.compile("\\b0x[0-9a-fA-F]+\\b");
    private static final Pattern PORT_RE = Pattern.compile(":\\d{2,5}\\b");
    private static final Pattern MULTI_DIGIT_RE = Pattern.compile("\\b\\d{3,}\\b");
    private static final Pattern WORKSPACE_RE = Pattern.compile(
            "(?:/home/[^/\\s]+|/Users/[^/\\s]+|/working_dir/[^/\\s]+|[A-Za-z]:\\\\[^\\\\\\s]+)");
    private static final int MAX_DEFECT_PATTERN_LENGTH = 512;
    private static final int MAX_REGEX_CHAR_OPS = 50_000;

    /** Individual test failure input for normalization and Pareto clustering. */
    public record FailureRecord(String testId, @Nullable String message, @Nullable String stackTrace) {
    }

    /** Pareto cluster aggregating failures sharing an identical 16-hex {@code errorFp}. */
    public record ParetoCluster(
            String errorFp,
            String normalizedSignature,
            int count,
            double pctOfFailures,
            List<String> impactedTests,
            String headlineInsight
    ) {
    }

    /** Single historical execution outcome for dual-signal flake scoring. */
    public record RunOutcome(String treeSha, String runId, boolean failed, int runTotalTests, int runFailedTests) {
    }

    /** Dual-signal flake assessment combining commit conflict, outage discount, EWMA, and Beta(1,19) posterior. */
    public record FlakeScore(
            boolean sameCommitConflict,
            boolean infraBurstSuspected,
            double ewmaFlake,
            double betaPosteriorFailProb,
            int effectiveRuns,
            int effectiveFailures
    ) {
    }

    /** Standard defect classification taxonomy (Product Bug, Automation Bug, System Issue, No Defect, To Investigate). */
    public enum DefectCategory {
        PB, AB, SI, ND, TI
    }

    /** Defect rule matching strategy ({@code LITERAL_CONTAINS} always takes precedence over {@code REGEX}). */
    public enum MatchMode {
        LITERAL_CONTAINS, REGEX
    }

    /** Defect auto-triage rule definition. */
    public record DefectRule(
            String ruleId,
            DefectCategory category,
            MatchMode mode,
            String pattern,
            boolean closed
    ) {
    }

    /** Winning defect classification match. */
    public record DefectMatch(String ruleId, DefectCategory category, MatchMode mode) {
    }

    private ObservabilityIntelligenceEngine() {
    }

    /** Normalizes error messages and top 5 non-noise stack frames in O(L) linear passes. */
    public static String normalizeErrorText(@Nullable String message, @Nullable String stackTrace) {
        StringBuilder sb = new StringBuilder();
        if (message != null && !message.isBlank()) {
            sb.append(scrubLine(message));
        }
        if (stackTrace != null && !stackTrace.isBlank()) {
            String[] lines = stackTrace.split("\\R", -1);
            int kept = 0;
            for (String line : lines) {
                String t = line.trim();
                if (t.isEmpty() || isNoiseFrame(t)) {
                    continue;
                }
                if (!sb.isEmpty()) {
                    sb.append(" | ");
                }
                sb.append(scrubLine(t));
                kept++;
                if (kept >= 5) {
                    break;
                }
            }
        }
        return sb.toString().trim();
    }

    private static boolean isNoiseFrame(String line) {
        return line.startsWith("at java.base/")
                || line.startsWith("at jdk.internal.")
                || line.startsWith("at org.testng.internal.")
                || line.startsWith("at org.junit.platform.")
                || line.startsWith("at java.lang.reflect.");
    }

    private static String scrubLine(String line) {
        String s = line;
        s = WORKSPACE_RE.matcher(s).replaceAll("<ws>");
        s = UUID_RE.matcher(s).replaceAll("<uuid>");
        s = ISO_TS_RE.matcher(s).replaceAll("<ts>");
        s = HEX_ADDR_RE.matcher(s).replaceAll("<hex>");
        s = PORT_RE.matcher(s).replaceAll(":<port>");
        s = MULTI_DIGIT_RE.matcher(s).replaceAll("<id>");
        return s.replaceAll("\\s+", " ").trim();
    }

    /** Computes deterministic 16-hex SHA-256 fingerprint over normalized error text. */
    public static String errorFingerprint(@Nullable String message, @Nullable String stackTrace) {
        String normalized = normalizeErrorText(message, stackTrace);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(normalized.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /** Groups failures into descending Pareto clusters by {@code errorFp}. */
    public static List<ParetoCluster> clusterFailures(@Nullable List<FailureRecord> failures) {
        if (failures == null || failures.isEmpty()) {
            return List.of();
        }
        Map<String, List<FailureRecord>> groups = new LinkedHashMap<>();
        Map<String, String> signatures = new HashMap<>();
        for (FailureRecord f : failures) {
            String sig = normalizeErrorText(f.message(), f.stackTrace());
            String fp = errorFingerprint(f.message(), f.stackTrace());
            groups.computeIfAbsent(fp, k -> new ArrayList<>()).add(f);
            signatures.putIfAbsent(fp, sig);
        }
        int total = failures.size();
        List<ParetoCluster> out = new ArrayList<>(groups.size());
        for (Map.Entry<String, List<FailureRecord>> e : groups.entrySet()) {
            int count = e.getValue().size();
            double pct = (count * 100.0) / total;
            Set<String> tests = new TreeSet<>();
            for (FailureRecord r : e.getValue()) {
                tests.add(r.testId());
            }
            String insight = String.format(Locale.ROOT, "fp=%s accounts for %.1f%% (%d/%d) across %d test(s)",
                    e.getKey(), pct, count, total, tests.size());
            String signature = signatures.getOrDefault(e.getKey(), "");
            out.add(new ParetoCluster(
                    e.getKey(), signature, count, pct, List.copyOf(tests), insight));
        }
        out.sort(Comparator.comparingInt(ParetoCluster::count).reversed()
                .thenComparing(ParetoCluster::errorFp));
        return out;
    }

    /** Computes outage-discounted dual-signal flake score with EWMA and Beta(1,19) posterior. */
    public static FlakeScore scoreFlake(@Nullable List<RunOutcome> history) {
        if (history == null || history.isEmpty()) {
            return new FlakeScore(false, false, 0.0,
                    BETA_PRIOR_ALPHA / (BETA_PRIOR_ALPHA + BETA_PRIOR_BETA), 0, 0);
        }
        Map<String, Integer> commitPass = new HashMap<>();
        Map<String, Integer> commitFail = new HashMap<>();
        boolean infraBurst = false;
        int effRuns = 0;
        int effFails = 0;
        double ewma = 0.0;
        Boolean prevFailed = null;

        for (RunOutcome r : history) {
            if (isOutageBurst(r)) {
                infraBurst = true;
                continue;
            }
            effRuns++;
            if (r.failed()) {
                effFails++;
            }
            recordCommitOutcome(r, commitPass, commitFail);
            ewma = nextEwma(prevFailed, r.failed(), ewma);
            prevFailed = r.failed();
        }

        boolean sameCommitConflict = hasSameCommitConflict(commitPass, commitFail);
        double posterior = (BETA_PRIOR_ALPHA + effFails) / (BETA_PRIOR_ALPHA + BETA_PRIOR_BETA + effRuns);
        return new FlakeScore(sameCommitConflict, infraBurst, ewma, posterior, effRuns, effFails);
    }

    private static boolean isOutageBurst(RunOutcome r) {
        if (r.runTotalTests() < OUTAGE_MIN_TOTAL) {
            return false;
        }
        return ((double) r.runFailedTests() / r.runTotalTests()) >= OUTAGE_FAIL_RATIO;
    }

    private static void recordCommitOutcome(
            RunOutcome r, Map<String, Integer> commitPass, Map<String, Integer> commitFail) {
        String sha = r.treeSha();
        if (sha == null || sha.isBlank()) {
            return;
        }
        (r.failed() ? commitFail : commitPass).merge(sha, 1, Integer::sum);
    }

    private static double nextEwma(@Nullable Boolean prevFailed, boolean currentFailed, double ewma) {
        if (prevFailed == null) {
            return ewma;
        }
        double transition = (prevFailed != currentFailed) ? 1.0 : 0.0;
        return EWMA_ALPHA * transition + (1.0 - EWMA_ALPHA) * ewma;
    }

    private static boolean hasSameCommitConflict(
            Map<String, Integer> commitPass, Map<String, Integer> commitFail) {
        for (String sha : commitPass.keySet()) {
            if (commitFail.containsKey(sha)) {
                return true;
            }
        }
        return false;
    }

    /** Computes deterministic smart tags from flake score, latest outcome, and p95 latency baseline. */
    public static Set<String> computeSmartTags(
            FlakeScore flake,
            boolean failedLatest,
            boolean previouslyPassed,
            double durationMs,
            double p95BaselineMs
    ) {
        Set<String> tags = new TreeSet<>();
        addFailureStateTags(tags, flake, failedLatest, previouslyPassed);
        addRecoveryAndPerfTags(tags, flake, failedLatest, durationMs, p95BaselineMs);
        return tags;
    }

    private static void addFailureStateTags(
            Set<String> tags, FlakeScore flake, boolean failedLatest, boolean previouslyPassed) {
        if (flake.sameCommitConflict() || flake.ewmaFlake() >= 0.20) {
            tags.add("is_flaky");
        }
        if (failedLatest && previouslyPassed && flake.effectiveFailures() <= 2) {
            tags.add("is_new_failure");
        }
        if (flake.effectiveRuns() >= 3 && flake.effectiveFailures() == flake.effectiveRuns()) {
            tags.add("is_always_failing");
        }
    }

    private static void addRecoveryAndPerfTags(
            Set<String> tags, FlakeScore flake, boolean failedLatest, double durationMs, double p95BaselineMs) {
        if (!failedLatest && flake.effectiveFailures() > 0) {
            tags.add("is_recovered");
        }
        if (p95BaselineMs > 0.0 && durationMs > p95BaselineMs * 1.25) {
            tags.add("is_perf_anomaly");
        }
    }

    /**
     * Evaluates {@code LITERAL_CONTAINS} rules before {@code REGEX} rules; first-match-wins; skips {@code closed} rules.
     */
    public static DefectMatch matchDefectRule(@Nullable String text, @Nullable List<DefectRule> rules) {
        if (text == null || rules == null || rules.isEmpty()) {
            return new DefectMatch("DEFAULT-TI", DefectCategory.TI, MatchMode.LITERAL_CONTAINS);
        }
        DefectMatch literal = matchLiteralRule(text.toLowerCase(Locale.ROOT), rules);
        if (literal != null) {
            return literal;
        }
        DefectMatch regex = matchRegexRule(text, rules);
        if (regex != null) {
            return regex;
        }
        return new DefectMatch("DEFAULT-TI", DefectCategory.TI, MatchMode.LITERAL_CONTAINS);
    }

    private static @Nullable DefectMatch matchLiteralRule(String lowerText, List<DefectRule> rules) {
        for (DefectRule r : rules) {
            if (isActiveRule(r, MatchMode.LITERAL_CONTAINS)
                    && lowerText.contains(r.pattern().toLowerCase(Locale.ROOT))) {
                return new DefectMatch(r.ruleId(), r.category(), r.mode());
            }
        }
        return null;
    }

    private static @Nullable DefectMatch matchRegexRule(String text, List<DefectRule> rules) {
        for (DefectRule r : rules) {
            if (isActiveRule(r, MatchMode.REGEX)
                    && r.pattern().length() <= MAX_DEFECT_PATTERN_LENGTH
                    && matchesBoundedRegex(r.pattern(), text)) {
                return new DefectMatch(r.ruleId(), r.category(), r.mode());
            }
        }
        return null;
    }

    private static boolean isActiveRule(DefectRule r, MatchMode expectedMode) {
        return !r.closed() && r.mode() == expectedMode && r.pattern() != null && !r.pattern().isBlank();
    }

    private static boolean matchesBoundedRegex(String pattern, String text) {
        try {
            Pattern compiled = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE);
            return compiled.matcher(new StepBoundedCharSequence(text, MAX_REGEX_CHAR_OPS)).find();
        } catch (PatternSyntaxException | RegexStepLimitExceededException ignored) {
            return false;
        }
    }

    private static final class RegexStepLimitExceededException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final class StepBoundedCharSequence implements CharSequence {
        private final CharSequence delegate;
        private final int maxOps;
        private final int[] ops;

        StepBoundedCharSequence(CharSequence delegate, int maxOps) {
            this(delegate, maxOps, new int[1]);
        }

        private StepBoundedCharSequence(CharSequence delegate, int maxOps, int[] ops) {
            this.delegate = delegate;
            this.maxOps = maxOps;
            this.ops = ops;
        }

        @Override
        public int length() {
            return delegate.length();
        }

        @Override
        public char charAt(int index) {
            if (++ops[0] > maxOps) {
                throw new RegexStepLimitExceededException();
            }
            return delegate.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new StepBoundedCharSequence(delegate.subSequence(start, end), maxOps, ops);
        }
    }
}
