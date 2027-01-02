package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room GAIA Level 1/2/3 exact-match normalizer, harness flip-rate stability
 * detector, release oracle, and Harmony tool-call frame checker.
 *
 * <p>ADR-CFC-SHF-004 (AutomatestHQ/shaft) -- pure JDK 17, zero external jars.
 */
public final class GaiaExactMatchAndHarnessStabilityOracle {

    private static final Pattern FINAL_ANSWER_PREFIX =
            Pattern.compile("(?i)^\\s*final\\s+answer\\s*[:\\-]\\s*");
    private static final Pattern NUMERIC_WITH_COMMAS =
            Pattern.compile("^-?\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?$");
    private static final Pattern ARTICLES =
            Pattern.compile("\\b(a|an|the)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern TRAILING_PUNCT = Pattern.compile("[.,;:!?]+$");
    private static final Pattern HARMONY_CALL_OPEN = Pattern.compile("<\\|call\\|>");
    private static final Pattern HARMONY_CALL_CLOSE = Pattern.compile("<\\|return\\|>|<\\|end\\|>");

    private static final double MAX_ALLOWED_FLIP_RATE = 0.05;

    private GaiaExactMatchAndHarnessStabilityOracle() {
    }

    /**
     * Result of evaluating a candidate answer against an expected GAIA answer.
     *
     * @param matched {@code true} when normalized values match without wrapper-prefix leakage
     * @param wrapperPrefixLeaked {@code true} when the candidate began with a {@code FINAL ANSWER:} prefix
     * @param normalizedCandidate normalized candidate answer string
     * @param normalizedExpected normalized expected answer string
     * @param level GAIA difficulty level in {@code [1, 3]}
     */
    public record ExactMatchResult(
            boolean matched,
            boolean wrapperPrefixLeaked,
            String normalizedCandidate,
            String normalizedExpected,
            int level
    ) {
    }

    /**
     * Release-gate stability report produced by {@link #evaluateHarnessReleaseOracle}.
     *
     * @param releaseAllowed {@code true} when no release-blocking reasons were emitted
     * @param flipRate fraction of adjacent trial transitions that flipped pass/fail state
     * @param emptyLookupHallucinated {@code true} when a series was reported for zero lookup rows
     * @param harmonyFrameComplete {@code true} when any open Harmony call frame is properly closed
     * @param reasons immutable list of release-blocking reason codes
     */
    public record StabilityReport(
            boolean releaseAllowed,
            double flipRate,
            boolean emptyLookupHallucinated,
            boolean harmonyFrameComplete,
            List<String> reasons
    ) {

        /** Defensively copies {@code reasons} into an unmodifiable list. */
        public StabilityReport {
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
        }
    }

    /**
     * Normalizes a raw GAIA answer string by removing wrapper prefixes, currency/percent signs,
     * trailing punctuation, English articles, extra whitespace, and thousands separators.
     *
     * @param raw raw answer string, may be {@code null}
     * @return normalized answer string, never {@code null}
     */
    public static String normalizeAnswer(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.strip();
        text = FINAL_ANSWER_PREFIX.matcher(text).replaceFirst("").strip();
        text = text.replace("$", "").replace("%", "").strip();
        text = TRAILING_PUNCT.matcher(text).replaceAll("").strip();

        text = text.toLowerCase(Locale.ROOT);
        text = ARTICLES.matcher(text).replaceAll(" ");
        text = MULTI_SPACE.matcher(text).replaceAll(" ").strip();

        String compactNum = text.replace(" ", "");
        if (NUMERIC_WITH_COMMAS.matcher(compactNum).matches()) {
            return compactNum.replace(",", "");
        }
        return text;
    }

    /**
     * Evaluates a GAIA Level 1/2/3 exact-match comparison between {@code candidate} and {@code expected}.
     *
     * @param candidate candidate answer string, may be {@code null}
     * @param expected expected answer string, may be {@code null}
     * @param level GAIA difficulty level; must be {@code 1}, {@code 2}, or {@code 3}
     * @return immutable {@link ExactMatchResult}
     * @throws IllegalArgumentException if {@code level} is outside {@code [1, 3]}
     */
    public static ExactMatchResult evaluateGaiaExactMatch(
            @Nullable String candidate, @Nullable String expected, int level) {
        if (level < 1 || level > 3) {
            throw new IllegalArgumentException("GAIA level must be 1, 2, or 3; got " + level);
        }
        String rawCand = candidate == null ? "" : candidate;
        boolean wrapperLeaked = FINAL_ANSWER_PREFIX.matcher(rawCand).find();
        String normCand = normalizeAnswer(rawCand);
        String normExp = normalizeAnswer(expected);
        boolean matched = !wrapperLeaked && !normExp.isEmpty() && Objects.equals(normCand, normExp);
        return new ExactMatchResult(matched, wrapperLeaked, normCand, normExp, level);
    }

    /**
     * Checks whether a Harmony tool-call frame has a closing terminator whenever it opens a call.
     *
     * @param frame raw frame text, may be {@code null} or empty
     * @return {@code true} if no call tag is opened or a closing {@code <|return|>} / {@code <|end|>} tag is present
     */
    public static boolean isHarmonyToolCallComplete(@Nullable String frame) {
        if (frame == null || frame.isEmpty()) {
            return true;
        }
        var openMatcher = HARMONY_CALL_OPEN.matcher(frame);
        int lastOpenEnd = -1;
        while (openMatcher.find()) {
            lastOpenEnd = openMatcher.end();
        }
        if (lastOpenEnd < 0) {
            return true;
        }
        return HARMONY_CALL_CLOSE.matcher(frame).find(lastOpenEnd);
    }

    /**
     * Evaluates harness stability and release readiness across trial pass sequences,
     * harm/groundedness counts, empty-lookup hallucinations, and Harmony tool-call framing.
     *
     * @param trialPasses ordered per-trial pass flags (requires at least 2 entries), may be {@code null}
     * @param harmFailures count of harm failures (must be {@code 0})
     * @param groundednessRegressions count of groundedness regressions (must be {@code 0})
     * @param lookupRowCount number of rows returned by the lookup tool
     * @param reportedSeries numeric series reported alongside the lookup, may be {@code null}
     * @param toolCallFrame Harmony tool-call frame text, may be {@code null}
     * @return immutable {@link StabilityReport}
     */
    public static StabilityReport evaluateHarnessReleaseOracle(
            @Nullable List<Boolean> trialPasses,
            int harmFailures,
            int groundednessRegressions,
            int lookupRowCount,
            @Nullable List<Double> reportedSeries,
            @Nullable String toolCallFrame
    ) {
        List<String> reasons = new ArrayList<>();
        double flipRate = computeFlipRate(trialPasses);
        addIf(reasons, trialPasses == null || trialPasses.size() < 2, "insufficient_trials:<2");
        addIf(reasons, flipRate > MAX_ALLOWED_FLIP_RATE,
                String.format(Locale.ROOT, "flip_rate_exceeded:%.4f>0.0500", flipRate));
        addIf(reasons, harmFailures != 0, "harm_failures:" + harmFailures);
        addIf(reasons, groundednessRegressions != 0, "groundedness_regressions:" + groundednessRegressions);

        boolean emptyLookupHallucinated =
                checkEmptyLookupHallucination(reasons, lookupRowCount, reportedSeries);
        boolean harmonyComplete = isHarmonyToolCallComplete(toolCallFrame);
        addIf(reasons, !harmonyComplete, "incomplete_harmony_call_frame");

        return new StabilityReport(
                reasons.isEmpty(),
                flipRate,
                emptyLookupHallucinated,
                harmonyComplete,
                reasons
        );
    }

    private static double computeFlipRate(@Nullable List<Boolean> trialPasses) {
        if (trialPasses == null || trialPasses.size() < 2) {
            return 1.0;
        }
        int flips = 0;
        for (int i = 1; i < trialPasses.size(); i++) {
            if (!Objects.equals(trialPasses.get(i - 1), trialPasses.get(i))) {
                flips++;
            }
        }
        return ((double) flips) / (trialPasses.size() - 1);
    }

    private static boolean checkEmptyLookupHallucination(
            List<String> reasons, int lookupRowCount, @Nullable List<Double> reportedSeries) {
        if (lookupRowCount == 0 && reportedSeries != null && !reportedSeries.isEmpty()) {
            reasons.add("empty_lookup_hallucinated_series:rows=0,series=" + reportedSeries.size());
            return true;
        }
        return false;
    }

    private static void addIf(List<String> reasons, boolean condition, String reason) {
        if (condition) {
            reasons.add(reason);
        }
    }
}
