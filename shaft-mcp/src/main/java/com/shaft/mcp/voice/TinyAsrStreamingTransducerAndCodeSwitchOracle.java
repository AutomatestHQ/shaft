package com.shaft.mcp.voice;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 oracle verifying streaming TinyASR transducer invariants
 * and bilingual Arabic-English code-switch preservation guarantees.
 */
public final class TinyAsrStreamingTransducerAndCodeSwitchOracle {

    /** Maximum allowed median partial/commit update latency in milliseconds. */
    public static final double MAX_MEDIAN_UPDATE_LATENCY_MS = 110.0;

    /** Minimum required trailing silence flush padding in milliseconds (12,800 samples at 16 kHz). */
    public static final long MIN_TRAILING_SILENCE_MS = 800L;

    /** Minimum allowed beam width for streaming transducer decoding. */
    public static final int MIN_BEAM_SIZE = 1;

    /** Maximum allowed beam width before tail-latency and WER degradation. */
    public static final int MAX_BEAM_SIZE = 8;

    /** Exclusive lower bound for context-bias score clamping. */
    public static final double MIN_CONTEXT_BIAS_EXCLUSIVE = 0.0;

    /** Inclusive upper bound for context-bias score clamping. */
    public static final double MAX_CONTEXT_BIAS_INCLUSIVE = 3.5;

    /** Violation prefix emitted when word timestamps regress or have invalid bounds. */
    public static final String VIOLATION_NON_MONOTONIC_TIMESTAMP = "NON_MONOTONIC_WORD_TIMESTAMP";

    /** Violation prefix emitted when median streaming latency exceeds {@link #MAX_MEDIAN_UPDATE_LATENCY_MS}. */
    public static final String VIOLATION_STREAMING_LATENCY_EXCEEDED = "STREAMING_LATENCY_BUDGET_EXCEEDED";

    /** Violation prefix emitted when trailing silence is below {@link #MIN_TRAILING_SILENCE_MS}. */
    public static final String VIOLATION_TRAILING_SILENCE_UNDERRUN = "FINAL_WORD_FLUSH_SILENCE_UNDERRUN";

    /** Violation code emitted when a bounded-clip commit leaks a synthetic trailing ellipsis. */
    public static final String VIOLATION_OPEN_TURN_ELLIPSIS_LEAK = "SYNTHETIC_OPEN_TURN_ELLIPSIS_LEAK";

    /** Violation prefix emitted when beam width lies outside {@code [1, 8]}. */
    public static final String VIOLATION_BEAM_OVEREXPANSION = "BEAM_OVEREXPANSION_DEGRADATION";

    /** Violation prefix emitted when context-bias score lies outside {@code (0.0, 3.5]}. */
    public static final String VIOLATION_CONTEXT_BIAS_RISK = "CONTEXT_BIAS_HALLUCINATION_RISK";

    /** Violation prefix emitted when a required Latin technical anchor is missing or corrupted. */
    public static final String VIOLATION_CODE_SWITCH_CORRUPTED = "CODE_SWITCH_ANCHOR_CORRUPTED";

    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^[^\\p{L}\\p{N}_]+|[^\\p{L}\\p{N}_]+$");

    /**
     * Decoded word span emitted by the 40 ms streaming encoder frame clock.
     *
     * @param token recognized surface token
     * @param startMs inclusive start timestamp in milliseconds
     * @param endMs inclusive end timestamp in milliseconds
     * @param isLatinTechnical whether the span represents a Latin technical anchor
     */
    public record WordSpan(String token, long startMs, long endMs, boolean isLatinTechnical) {

        /**
         * Validates that {@code token} is non-null.
         */
        public WordSpan {
            Objects.requireNonNull(token, "token must not be null");
        }
    }

    /**
     * Single partial or commit update emitted by a streaming TinyASR session.
     *
     * @param eventType stream event type ({@code partial} or {@code commit})
     * @param emittedAtMs emission timestamp in milliseconds
     * @param latencyMs end-to-end update latency in milliseconds
     * @param eouProbability end-of-utterance probability in {@code [0.0, 1.0]}
     * @param text transcript payload for the update
     */
    public record StreamUpdateSample(
            String eventType,
            long emittedAtMs,
            long latencyMs,
            double eouProbability,
            String text
    ) {

        /**
         * Validates that {@code eventType} and {@code text} are non-null.
         */
        public StreamUpdateSample {
            Objects.requireNonNull(eventType, "eventType must not be null");
            Objects.requireNonNull(text, "text must not be null");
        }
    }

    /**
     * Deterministic evaluation summary returned by {@link #evaluate}.
     *
     * @param passed {@code true} when zero violations were recorded
     * @param medianUpdateLatencyMs computed median streaming latency in milliseconds
     * @param trailingSilenceFlushValid whether trailing silence satisfies {@link #MIN_TRAILING_SILENCE_MS}
     * @param biasScoreClamped whether context-bias score satisfies {@code (0.0, 3.5]}
     * @param preservedTechnicalAnchors count of preserved required Latin technical anchors
     * @param expectedTechnicalAnchors total count of normalized required Latin technical anchors
     * @param violations unmodifiable list of recorded violation codes
     */
    public record OracleEvaluation(
            boolean passed,
            double medianUpdateLatencyMs,
            boolean trailingSilenceFlushValid,
            boolean biasScoreClamped,
            int preservedTechnicalAnchors,
            int expectedTechnicalAnchors,
            List<String> violations
    ) {

        /**
         * Defensively copies {@code violations} into an unmodifiable list.
         */
        public OracleEvaluation {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations must not be null"));
        }
    }

    private TinyAsrStreamingTransducerAndCodeSwitchOracle() {
    }

    /**
     * Evaluates a TinyASR streaming transcription run against monotonic timestamp, latency SLA,
     * trailing-silence flush, bounded-clip ellipsis stripping, beam width, context-bias clamping,
     * and bilingual Latin technical code-switch preservation invariants.
     *
     * @param words decoded word spans
     * @param updates streaming partial/commit update samples
     * @param trailingSilenceMs trailing silence duration in milliseconds
     * @param beamSize decoder beam width
     * @param contextBiasScore context-bias boost score
     * @param requiredTechnicalAnchors Latin technical anchors expected to survive verbatim
     * @param boundedClip whether the audio clip is bounded (requiring synthetic ellipsis stripping)
     * @return immutable {@link OracleEvaluation} verdict
     */
    public static OracleEvaluation evaluate(
            @Nullable List<WordSpan> words,
            @Nullable List<StreamUpdateSample> updates,
            long trailingSilenceMs,
            int beamSize,
            double contextBiasScore,
            @Nullable List<String> requiredTechnicalAnchors,
            boolean boundedClip
    ) {
        List<WordSpan> safeWords = nonNullList(words);
        List<StreamUpdateSample> safeUpdates = nonNullList(updates);
        List<String> safeAnchors = nonNullList(requiredTechnicalAnchors);
        List<String> violations = new ArrayList<>();

        validateWordTimestamps(safeWords, violations);
        double medianLatencyMs = validateStreamingLatency(safeUpdates, violations);
        boolean trailingSilenceFlushValid = validateTrailingSilence(trailingSilenceMs, violations);
        validateOpenTurnEllipsis(safeUpdates, boundedClip, violations);
        validateBeamSize(beamSize, violations);
        boolean biasScoreClamped = validateContextBias(contextBiasScore, violations);
        AnchorMatchSummary anchorSummary = validateTechnicalAnchors(safeWords, safeAnchors, violations);

        return new OracleEvaluation(
                violations.isEmpty(),
                medianLatencyMs,
                trailingSilenceFlushValid,
                biasScoreClamped,
                anchorSummary.preserved(),
                anchorSummary.expected(),
                violations
        );
    }

    private record AnchorMatchSummary(int preserved, int expected) {
    }

    private static <T> List<T> nonNullList(@Nullable List<T> items) {
        return items == null ? Collections.emptyList() : items;
    }

    private static void validateWordTimestamps(List<WordSpan> words, List<String> violations) {
        long prevStartMs = -1L;
        for (int i = 0; i < words.size(); i++) {
            WordSpan span = words.get(i);
            if (isInvalidWordSpan(span, prevStartMs)) {
                violations.add(VIOLATION_NON_MONOTONIC_TIMESTAMP + ":index=" + i);
                return;
            }
            prevStartMs = span.startMs();
        }
    }

    private static boolean isInvalidWordSpan(@Nullable WordSpan span, long prevStartMs) {
        return span == null
                || span.startMs() < 0L
                || span.endMs() < span.startMs()
                || span.startMs() < prevStartMs;
    }

    private static double validateStreamingLatency(List<StreamUpdateSample> updates, List<String> violations) {
        for (StreamUpdateSample sample : updates) {
            if (sample != null && sample.latencyMs() < 0L) {
                violations.add(VIOLATION_STREAMING_LATENCY_EXCEEDED + ":negativeLatency=" + sample.latencyMs());
                break;
            }
        }
        double medianLatencyMs = computeMedianLatency(updates);
        if (medianLatencyMs > MAX_MEDIAN_UPDATE_LATENCY_MS) {
            violations.add(VIOLATION_STREAMING_LATENCY_EXCEEDED + ":median=" + medianLatencyMs);
        }
        return medianLatencyMs;
    }

    private static boolean validateTrailingSilence(long trailingSilenceMs, List<String> violations) {
        boolean valid = trailingSilenceMs >= MIN_TRAILING_SILENCE_MS;
        if (!valid) {
            violations.add(VIOLATION_TRAILING_SILENCE_UNDERRUN + ":trailingSilenceMs=" + trailingSilenceMs);
        }
        return valid;
    }

    private static void validateOpenTurnEllipsis(
            List<StreamUpdateSample> updates,
            boolean boundedClip,
            List<String> violations
    ) {
        if (!boundedClip) {
            return;
        }
        for (StreamUpdateSample sample : updates) {
            if (isOpenTurnEllipsisLeak(sample)) {
                violations.add(VIOLATION_OPEN_TURN_ELLIPSIS_LEAK);
                return;
            }
        }
    }

    private static boolean isOpenTurnEllipsisLeak(@Nullable StreamUpdateSample sample) {
        return sample != null
                && "commit".equalsIgnoreCase(sample.eventType())
                && (!Double.isFinite(sample.eouProbability()) || sample.eouProbability() <= 0.5)
                && sample.text().stripTrailing().endsWith("...");
    }

    private static void validateBeamSize(int beamSize, List<String> violations) {
        if (beamSize < MIN_BEAM_SIZE || beamSize > MAX_BEAM_SIZE) {
            violations.add(VIOLATION_BEAM_OVEREXPANSION + ":beamSize=" + beamSize);
        }
    }

    private static boolean validateContextBias(double contextBiasScore, List<String> violations) {
        boolean clamped = Double.isFinite(contextBiasScore)
                && contextBiasScore > MIN_CONTEXT_BIAS_EXCLUSIVE
                && contextBiasScore <= MAX_CONTEXT_BIAS_INCLUSIVE;
        if (!clamped) {
            violations.add(VIOLATION_CONTEXT_BIAS_RISK + ":contextBiasScore=" + contextBiasScore);
        }
        return clamped;
    }

    private static AnchorMatchSummary validateTechnicalAnchors(
            List<WordSpan> words,
            List<String> requiredAnchors,
            List<String> violations
    ) {
        Set<String> latinTokensLower = collectAsciiLatinTokens(words);
        int expectedAnchors = 0;
        int preservedAnchors = 0;
        for (String anchor : requiredAnchors) {
            String normalized = normalizeAnchor(anchor);
            if (normalized.isEmpty()) {
                continue;
            }
            expectedAnchors++;
            if (latinTokensLower.contains(normalized)) {
                preservedAnchors++;
            } else {
                violations.add(VIOLATION_CODE_SWITCH_CORRUPTED + ":anchor=" + anchor);
            }
        }
        return new AnchorMatchSummary(preservedAnchors, expectedAnchors);
    }

    private static Set<String> collectAsciiLatinTokens(List<WordSpan> words) {
        Set<String> latinTokensLower = new HashSet<>();
        for (WordSpan span : words) {
            if (span == null) {
                continue;
            }
            String cleaned = stripEdgePunctuation(span.token());
            if (!cleaned.isEmpty() && isPureAsciiLatinToken(cleaned)) {
                latinTokensLower.add(cleaned.toLowerCase(Locale.ROOT));
            }
        }
        return latinTokensLower;
    }

    private static String normalizeAnchor(@Nullable String anchor) {
        if (anchor == null) {
            return "";
        }
        return stripEdgePunctuation(anchor.strip()).toLowerCase(Locale.ROOT);
    }

    private static double computeMedianLatency(List<StreamUpdateSample> updates) {
        long[] latencies = new long[updates.size()];
        int count = 0;
        for (StreamUpdateSample sample : updates) {
            if (sample != null) {
                latencies[count++] = sample.latencyMs();
            }
        }
        if (count == 0) {
            return 0.0;
        }
        Arrays.sort(latencies, 0, count);
        int mid = count / 2;
        if (count % 2 == 1) {
            return latencies[mid];
        }
        return ((double) latencies[mid - 1] + (double) latencies[mid]) / 2.0;
    }

    private static String stripEdgePunctuation(String raw) {
        return EDGE_PUNCTUATION.matcher(raw).replaceAll("");
    }

    private static boolean isPureAsciiLatinToken(String token) {
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            boolean valid = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '_'
                    || c == '-'
                    || c == '.';
            if (!valid) {
                return false;
            }
        }
        return true;
    }
}
