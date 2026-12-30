package com.shaft.mcp.evidence;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Clean-room zero-dependency OTel agent trajectory matcher (ATQL),
 * linear-time {@code O(n)} default-on credential/bearer/key redactor,
 * honest {@code costKind="unknown"} validator, and 10x perturbation release-proof oracle.
 */
public final class AgentTrajectoryOtelAndEvalOracle {

    @Retention(RetentionPolicy.CLASS)
    @Target({ElementType.TYPE_USE, ElementType.PARAMETER, ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.METHOD})
    private @interface Nullable {
    }

    /** Default privacy setting hiding raw prompt/tool inputs when inline PII redaction is disabled. */
    public static final boolean DEFAULT_HIDE_INPUTS = true;
    /** Default privacy setting enabling linear-time inline credential and PII redaction. */
    public static final boolean DEFAULT_PII_REDACTION = true;

    /**
     * Immutable OpenTelemetry-style agent trajectory span.
     *
     * @param spanId unique span identifier
     * @param actor logical actor name (e.g. {@code AGENT}, {@code TOOL}, {@code LLM})
     * @param status execution status (e.g. {@code OK}, {@code ERROR})
     * @param costUsd known USD cost or {@code null} when pricing is unavailable
     * @param costKind {@code "known"} or {@code "unknown"} (defaults to {@code "unknown"} when null)
     */
    public record Span(
            String spanId,
            String actor,
            String status,
            @Nullable Double costUsd,
            @Nullable String costKind
    ) {
        /** Enforces non-null identifiers and honest default {@code "unknown"} cost kind. */
        public Span {
            Objects.requireNonNull(spanId, "spanId");
            Objects.requireNonNull(actor, "actor");
            Objects.requireNonNull(status, "status");
            costKind = (costKind == null || costKind.isBlank()) ? "unknown" : costKind;
        }
    }

    /**
     * Parsed ATQL trajectory clause.
     *
     * @param actor normalized uppercase actor name
     * @param status optional normalized uppercase status filter
     * @param minRepeat minimum consecutive matching spans ({@code >= 1})
     * @param edgeBefore edge operator preceding this clause ({@code "->"}, {@code ">>"}, or {@code null})
     */
    public record AtqlClause(
            String actor,
            @Nullable String status,
            int minRepeat,
            @Nullable String edgeBefore) {
        /** Validates required actor name, positive repeat count, and legal edge operator. */
        public AtqlClause {
            Objects.requireNonNull(actor, "actor");
            if (actor.isBlank()) {
                throw new IllegalArgumentException("ATQL actor must not be blank");
            }
            if (minRepeat < 1) {
                throw new IllegalArgumentException("ATQL minRepeat must be >= 1");
            }
            if (edgeBefore != null && !"->".equals(edgeBefore) && !">>".equals(edgeBefore)) {
                throw new IllegalArgumentException("Invalid ATQL edge: " + edgeBefore);
            }
        }
    }

    /**
     * Deterministic release-proof verdict over perturbation trials and trajectory spans.
     *
     * @param approved whether trial count and pass-rate gates succeeded
     * @param trials total perturbation trials evaluated
     * @param passRate observed pass rate in {@code [0.0, 1.0]}
     * @param costKind {@code "known"} if every span has verified non-negative pricing, otherwise {@code "unknown"}
     * @param totalCostUsd summed cost when {@code costKind} is {@code "known"}, otherwise {@code null}
     * @param reasons immutable list of blocking failure reasons (empty when approved)
     */
    public record ReleaseProofVerdict(
            boolean approved,
            int trials,
            double passRate,
            String costKind,
            @Nullable Double totalCostUsd,
            List<String> reasons
    ) {
        /** Enforces non-null costKind and defensive immutable copy of {@code reasons}. */
        public ReleaseProofVerdict {
            Objects.requireNonNull(costKind, "costKind");
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
        }
    }

    private record CostSummary(String costKind, @Nullable Double totalCostUsd) {
    }

    private static final String[] TOKEN_PREFIXES = {
            "ghp" + "_",
            "github_pat" + "_",
            "sk" + "-",
            "AI" + "za"
    };
    private static final String BEARER_PREFIX = "Bearer ";

    private AgentTrajectoryOtelAndEvalOracle() {
    }

    /**
     * Parses an ATQL trajectory expression supporting direct ({@code ->}), eventual ({@code >>}),
     * status predicates ({@code TOOL(ERROR)}), and repeat bounds ({@code {>=N}}).
     *
     * @param query non-blank ATQL expression
     * @return immutable list of parsed {@link AtqlClause} entries
     */
    public static List<AtqlClause> parseAtql(@Nullable String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("ATQL query must not be empty");
        }
        String[] tokens = query.trim().split("\\s+", -1);
        List<AtqlClause> clauses = new ArrayList<>();
        String pendingEdge = null;
        for (int i = 0; i < tokens.length; i++) {
            String raw = tokens[i];
            if (isEdgeToken(raw)) {
                if (i == 0 || pendingEdge != null) {
                    throw new IllegalArgumentException("Unexpected edge: " + raw);
                }
                pendingEdge = raw;
                continue;
            }
            clauses.add(parseClauseToken(raw, pendingEdge));
            pendingEdge = null;
        }
        if (pendingEdge != null) {
            throw new IllegalArgumentException("ATQL query cannot end with an edge");
        }
        return List.copyOf(clauses);
    }

    private static boolean isEdgeToken(String tok) {
        return "->".equals(tok) || ">>".equals(tok);
    }

    private static AtqlClause parseClauseToken(String raw, @Nullable String edgeBefore) {
        int minRep = 1;
        String base = raw;
        int brace = base.indexOf('{');
        if (brace >= 0) {
            minRep = parseRepeatBound(base, brace, raw);
            base = base.substring(0, brace);
        } else if (base.indexOf('}') >= 0) {
            throw new IllegalArgumentException("Unexpected '}' in ATQL clause: " + raw);
        }
        return parseActorAndStatus(base, raw, minRep, edgeBefore);
    }

    private static int parseRepeatBound(String tok, int brace, String raw) {
        if (!tok.startsWith("{>=", brace) || !tok.endsWith("}")) {
            throw new IllegalArgumentException("Malformed ATQL repeat clause: " + raw);
        }
        int minRep = Integer.parseInt(tok.substring(brace + 3, tok.length() - 1));
        if (minRep < 1) {
            throw new IllegalArgumentException("Invalid ATQL repeat count: " + raw);
        }
        return minRep;
    }

    private static AtqlClause parseActorAndStatus(
            String base, String raw, int minRep, @Nullable String edgeBefore) {
        int lp = base.indexOf('(');
        String actor;
        String status = null;
        if (lp >= 0) {
            if (!base.endsWith(")")) {
                throw new IllegalArgumentException("Unclosed '(' in ATQL clause: " + raw);
            }
            actor = base.substring(0, lp);
            status = base.substring(lp + 1, base.length() - 1);
            if (status.isBlank()) {
                throw new IllegalArgumentException("Empty ATQL status predicate: " + raw);
            }
        } else {
            if (base.indexOf(')') >= 0) {
                throw new IllegalArgumentException("Unexpected ')' in ATQL clause: " + raw);
            }
            actor = base;
        }
        if (actor.isEmpty()) {
            throw new IllegalArgumentException("Invalid ATQL clause: " + raw);
        }
        return new AtqlClause(
                actor.toUpperCase(Locale.ROOT),
                status == null ? null : status.toUpperCase(Locale.ROOT),
                minRep,
                edgeBefore);
    }

    /**
     * Evaluates whether the ordered trajectory spans satisfy the given ATQL query
     * using memoized polynomial-time search (immune to exponential backtracking).
     *
     * @param spans ordered trajectory spans
     * @param query ATQL trajectory query
     * @return {@code true} if a valid span sequence satisfies all clauses
     */
    public static boolean matchAtql(List<Span> spans, String query) {
        Objects.requireNonNull(spans, "spans");
        List<AtqlClause> clauses = parseAtql(query);
        boolean[][] failedMemo = new boolean[spans.size() + 1][clauses.size() + 1];
        return dfs(spans, clauses, 0, 0, failedMemo);
    }

    private static boolean dfs(
            List<Span> spans,
            List<AtqlClause> clauses,
            int sIdx,
            int cIdx,
            boolean[][] failedMemo) {
        if (cIdx == clauses.size()) {
            return true;
        }
        if (failedMemo[sIdx][cIdx]) {
            return false;
        }
        AtqlClause c = clauses.get(cIdx);
        int limit = (cIdx == 0 || ">>".equals(c.edgeBefore())) ? spans.size() : Math.min(sIdx + 1, spans.size());
        for (int pos = sIdx; pos < limit; pos++) {
            int end = pos;
            int count = 0;
            while (end < spans.size() && spanMatches(spans.get(end), c)) {
                end++;
                count++;
                if (count >= c.minRepeat() && dfs(spans, clauses, end, cIdx + 1, failedMemo)) {
                    return true;
                }
            }
        }
        failedMemo[sIdx][cIdx] = true;
        return false;
    }

    private static boolean spanMatches(Span s, AtqlClause c) {
        if (!s.actor().equalsIgnoreCase(c.actor())) {
            return false;
        }
        String expectedStatus = c.status();
        return expectedStatus == null || s.status().equalsIgnoreCase(expectedStatus);
    }

    /**
     * Linear-time {@code O(n)} single-pass scanner redacting common credential, bearer,
     * and API key prefixes without regex backtracking.
     *
     * <p>When {@code hideInputs} is {@code true} and {@code piiRedaction} is {@code false},
     * the entire payload is replaced with {@code "[REDACTED:INPUT]"}. When {@code piiRedaction}
     * is {@code true}, inline token redaction runs on left-word-bounded secret prefixes
     * (case-insensitive {@code Bearer } plus known API/PAT prefixes) while keeping surrounding
     * non-secret text intact.
     *
     * @param input raw text to redact (returns empty string when {@code null} or empty)
     * @param hideInputs whether opaque whole-input hiding applies when inline redaction is off
     * @param piiRedaction whether token-preserving inline secret redaction is active
     * @return redacted output string
     */
    public static String redactSecretsLinear(@Nullable String input, boolean hideInputs, boolean piiRedaction) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        if (hideInputs && !piiRedaction) {
            return "[REDACTED:INPUT]";
        }
        StringBuilder out = new StringBuilder(input.length());
        int i = 0;
        int n = input.length();
        while (i < n) {
            int matchedLen = matchSecretPrefixAt(input, i);
            if (matchedLen > 0) {
                out.append(input, i, i + matchedLen).append("[REDACTED]");
                i += matchedLen;
                while (i < n && isSecretChar(input.charAt(i))) {
                    i++;
                }
            } else {
                out.append(input.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    private static int matchSecretPrefixAt(String input, int i) {
        if (i > 0 && isWordChar(input.charAt(i - 1))) {
            return 0;
        }
        if (input.regionMatches(true, i, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return BEARER_PREFIX.length();
        }
        for (String prefix : TOKEN_PREFIXES) {
            if (input.startsWith(prefix, i)) {
                return prefix.length();
            }
        }
        return 0;
    }

    private static boolean isWordChar(char ch) {
        return (ch >= 'a' && ch <= 'z')
                || (ch >= 'A' && ch <= 'Z')
                || (ch >= '0' && ch <= '9')
                || ch == '_';
    }

    private static boolean isSecretChar(char ch) {
        return isWordChar(ch)
                || ch == '-' || ch == '.' || ch == '+' || ch == '/' || ch == '=' || ch == ':' || ch == '%';
    }

    /**
     * Evaluates a 10x perturbation release-proof run with fail-closed {@code costKind="unknown"} propagation.
     *
     * @param trials non-null boolean pass/fail outcomes per trial (no null entries)
     * @param spans captured trajectory spans for cost aggregation
     * @param minPassRate required minimum pass rate in {@code [0.0, 1.0]}
     * @return immutable {@link ReleaseProofVerdict}
     */
    public static ReleaseProofVerdict evaluateReleaseProof(
            List<Boolean> trials, List<Span> spans, double minPassRate) {
        Objects.requireNonNull(trials, "trials");
        Objects.requireNonNull(spans, "spans");
        if (!Double.isFinite(minPassRate) || minPassRate < 0.0 || minPassRate > 1.0) {
            throw new IllegalArgumentException("minPassRate must be finite and within [0.0, 1.0]");
        }
        int total = trials.size();
        int passed = countPassedTrials(trials);
        double rate = total == 0 ? 0.0 : ((double) passed) / total;
        CostSummary cost = summarizeCosts(spans);
        List<String> reasons = new ArrayList<>();
        if (total < 10) {
            reasons.add("insufficient_trials:" + total);
        }
        if (rate < minPassRate) {
            reasons.add("pass_rate_below_gate:" + rate);
        }
        return new ReleaseProofVerdict(
                reasons.isEmpty(),
                total,
                rate,
                cost.costKind(),
                cost.totalCostUsd(),
                reasons
        );
    }

    private static int countPassedTrials(List<Boolean> trials) {
        int passed = 0;
        for (Boolean ok : trials) {
            if (Objects.requireNonNull(ok, "trial")) {
                passed++;
            }
        }
        return passed;
    }

    private static CostSummary summarizeCosts(List<Span> spans) {
        if (spans.isEmpty()) {
            return new CostSummary("unknown", null);
        }
        double sum = 0.0;
        for (Span span : spans) {
            Double costUsd = Objects.requireNonNull(span, "span").costUsd();
            if (costUsd == null || !isValidKnownCost(span, costUsd)) {
                return new CostSummary("unknown", null);
            }
            sum += costUsd;
            if (!Double.isFinite(sum)) {
                return new CostSummary("unknown", null);
            }
        }
        return new CostSummary("known", sum);
    }

    private static boolean isValidKnownCost(Span span, double costUsd) {
        return Double.isFinite(costUsd)
                && costUsd >= 0.0
                && "known".equalsIgnoreCase(span.costKind());
    }
}
