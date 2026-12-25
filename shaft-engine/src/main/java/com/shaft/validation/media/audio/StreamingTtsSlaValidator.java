package com.shaft.validation.media.audio;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Streaming HTTP/WebSocket TTS &amp; dubbing SLA oracle asserting time-to-first-audio-chunk
 * ({@code TTFA <= budgetMs}), underrun-free real-time factor ({@code RTF < 0.85}), gapless
 * non-empty chunk framing, and non-empty terminal audio payload (#8603).
 */
public final class StreamingTtsSlaValidator {
    /** Default real-time factor ceiling ensuring underrun-free playback. */
    public static final double DEFAULT_MAX_RTF = 0.85d;

    /**
     * One streamed audio chunk observation.
     *
     * @param sequenceIndex zero-based chunk sequence index
     * @param arrivalMs elapsed wall time since request dispatch in milliseconds
     * @param payloadBytes non-negative audio payload bytes in this chunk
     * @param audioDurationMs synthesized audio duration carried by this chunk in milliseconds
     */
    public record AudioChunkMetric(
            int sequenceIndex, double arrivalMs, int payloadBytes, double audioDurationMs) {
    }

    /**
     * SLA validation verdict.
     *
     * @param passed {@code true} when TTFA, RTF, framing, and completeness all pass
     * @param ttfaMs observed time-to-first-audio-chunk in milliseconds
     * @param realTimeFactor observed {@code totalSynthesisMs / totalAudioDurationMs}
     * @param violations ordered diagnostic violations
     */
    public record TtsSlaVerdict(
            boolean passed, double ttfaMs, double realTimeFactor, List<String> violations) {
        /** Seals violations immutably. */
        public TtsSlaVerdict {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    private StreamingTtsSlaValidator() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Validates a sequence of streamed TTS audio chunks against TTFA and RTF SLAs.
     * Fails closed on {@code null} chunks, non-finite numeric fields, or empty chunk payloads.
     *
     * @param chunks ordered chunk metrics
     * @param ttfaBudgetMs maximum allowed time-to-first-audio-chunk in ms
     * @param maxRtf maximum allowed real-time factor (for example {@code 0.85})
     * @return structured {@link TtsSlaVerdict}
     */
    public static TtsSlaVerdict evaluate(
            @Nullable List<AudioChunkMetric> chunks, double ttfaBudgetMs, double maxRtf) {
        if (chunks == null || chunks.isEmpty()) {
            return new TtsSlaVerdict(false, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                    List.of("No streamed audio chunks received"));
        }
        String inputError = validateNonNullAndFinite(chunks, ttfaBudgetMs);
        if (inputError != null) {
            return new TtsSlaVerdict(false, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, List.of(inputError));
        }
        List<String> violations = new ArrayList<>();
        double ttfa = chunks.get(0).arrivalMs();
        validateBoundaryChunks(chunks.get(0), chunks.get(chunks.size() - 1), ttfaBudgetMs, violations);
        double totalAudioMs = validateSequenceAndDuration(chunks, violations);
        double totalElapsedMs = Math.max(0.0d, chunks.get(chunks.size() - 1).arrivalMs());
        double rtf = validateRtf(totalElapsedMs, totalAudioMs, maxRtf, violations);
        return new TtsSlaVerdict(violations.isEmpty(), ttfa, rtf, violations);
    }

    private static @Nullable String validateNonNullAndFinite(List<AudioChunkMetric> chunks, double ttfaBudgetMs) {
        if (!Double.isFinite(ttfaBudgetMs) || ttfaBudgetMs < 0.0d) {
            return "Invalid non-finite or negative ttfaBudgetMs: " + ttfaBudgetMs;
        }
        for (int i = 0; i < chunks.size(); i++) {
            AudioChunkMetric c = chunks.get(i);
            if (c == null || !Double.isFinite(c.arrivalMs()) || !Double.isFinite(c.audioDurationMs())) {
                return "Null or non-finite audio chunk at index " + i;
            }
        }
        return null;
    }

    private static void validateBoundaryChunks(
            AudioChunkMetric first, AudioChunkMetric last, double ttfaBudgetMs, List<String> violations) {
        double ttfa = first.arrivalMs();
        if (ttfa < 0.0d || ttfa > ttfaBudgetMs) {
            violations.add("TTFA " + ttfa + "ms exceeded budget " + ttfaBudgetMs + "ms");
        }
        if (last.payloadBytes() <= 0 || last.audioDurationMs() <= 0.0d) {
            violations.add("Empty terminal audio chunk payload (possible missing speech tail)");
        }
    }

    private static double validateSequenceAndDuration(List<AudioChunkMetric> chunks, List<String> violations) {
        double totalAudioMs = 0.0d;
        double prevArrival = -1.0d;
        for (int i = 0; i < chunks.size(); i++) {
            AudioChunkMetric c = chunks.get(i);
            validateSingleChunk(c, i, prevArrival, violations);
            prevArrival = c.arrivalMs();
            totalAudioMs += Math.max(0.0d, c.audioDurationMs());
        }
        return totalAudioMs;
    }

    private static void validateSingleChunk(
            AudioChunkMetric c, int expectedIdx, double prevArrival, List<String> violations) {
        if (c.sequenceIndex() != expectedIdx) {
            violations.add("Non-contiguous chunk sequence index: expected " + expectedIdx + ", got " + c.sequenceIndex());
        }
        if (c.arrivalMs() < prevArrival) {
            violations.add("Non-monotonic chunk arrival at index " + expectedIdx);
        }
        if (c.payloadBytes() <= 0 || c.audioDurationMs() <= 0.0d) {
            violations.add("Empty audio chunk payload at index " + expectedIdx);
        }
    }

    private static double validateRtf(
            double totalElapsedMs, double totalAudioMs, double maxRtf, List<String> violations) {
        double rtf = totalAudioMs > 0.0d ? totalElapsedMs / totalAudioMs : Double.POSITIVE_INFINITY;
        double rtfCap = (Double.isFinite(maxRtf) && maxRtf > 0.0d) ? maxRtf : DEFAULT_MAX_RTF;
        if (!Double.isFinite(rtf) || rtf >= rtfCap) {
            violations.add("Real-time factor " + rtf + " >= " + rtfCap + " (underrun risk)");
        }
        return rtf;
    }
}
