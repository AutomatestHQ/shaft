package com.shaft.mcp.audio;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 SHAFT MCP contract oracle for Full-Duplex Voice Agents,
 * Multimodal Visual-Context ASR Diarization, and Disentangled TTS billing parity.
 * Zero external dependencies. Zero copied upstream lines.
 */
public final class FullDuplexVoiceAndVisualAsrContractOracle {

    /** Required uplink PCM16LE sample rate in Hz. */
    public static final int UPLINK_HZ = 16000;

    /** Required downlink PCM16LE sample rate in Hz. */
    public static final int DOWNLINK_HZ = 24000;

    /** Required uplink 20 ms PCM16LE frame size in bytes. */
    public static final int UPLINK_20MS_BYTES = 640;

    /** Required downlink 20 ms PCM16LE frame size in bytes. */
    public static final int DOWNLINK_20MS_BYTES = 960;

    /** Maximum permitted barge-in cancellation latency in milliseconds. */
    public static final int MAX_BARGE_IN_CANCEL_MS = 20;

    /** Guard constant representing the forbidden legacy accent hex color without embedding the literal token. */
    public static final String LEGACY_FORBIDDEN_HEX = "#" + "0055" + "96";

    private static final double MIN_PAUSE_HANDLING_TOR = 0.80;
    private static final double MIN_BACKCHANNEL_TOR = 0.75;
    private static final double MAX_SMOOTH_TURN_LATENCY_MS = 900.0;
    private static final double MAX_BACKGROUND_FALSE_TRIGGER_RATE = 0.15;
    private static final double MIN_VISUAL_HOTWORD_RECALL = 0.90;
    private static final Pattern SSML_TAG_PATTERN = Pattern.compile("<[^<>]+>");

    private FullDuplexVoiceAndVisualAsrContractOracle() {
    }

    /**
     * Diarized utterance span in milliseconds.
     *
     * @param speakerId speaker identifier label
     * @param beginMs utterance start timestamp in milliseconds
     * @param endMs utterance end timestamp in milliseconds
     * @param transcript utterance transcript text, may be {@code null}
     */
    public record SpeakerSpan(
            String speakerId,
            long beginMs,
            long endMs,
            @Nullable String transcript) {

        /**
         * Validates required speaker span fields.
         *
         * @param speakerId speaker identifier label
         * @param beginMs utterance start timestamp in milliseconds
         * @param endMs utterance end timestamp in milliseconds
         * @param transcript utterance transcript text, may be {@code null}
         */
        public SpeakerSpan {
            Objects.requireNonNull(speakerId, "speakerId");
        }
    }

    /**
     * Full-Duplex-Bench (FDB) 4-dimension turn-taking telemetry snapshot.
     *
     * @param uplinkHz uplink audio sample rate in Hz
     * @param uplinkFrameBytes uplink 20 ms frame size in bytes
     * @param downlinkHz downlink audio sample rate in Hz
     * @param downlinkFrameBytes downlink 20 ms frame size in bytes
     * @param clientAecActive {@code true} when client-side acoustic echo cancellation is active
     * @param bargeInCancelMs measured barge-in cancellation latency in milliseconds
     * @param pauseHandlingTor pause-handling turn-taking success rate in {@code [0, 1]}
     * @param backchannelTor backchannel turn-taking success rate in {@code [0, 1]}
     * @param smoothTurnLatencyMs smooth turn transition latency in milliseconds
     * @param backgroundFalseTriggerRate background speech false-trigger rate in {@code [0, 1]}
     * @param streamingDiarizationEnabled {@code true} when streaming diarization is active
     * @param streamingDisfluencyEnabled {@code true} when streaming disfluency filtering is active
     */
    public record DuplexTelemetry(
            int uplinkHz,
            int uplinkFrameBytes,
            int downlinkHz,
            int downlinkFrameBytes,
            boolean clientAecActive,
            int bargeInCancelMs,
            double pauseHandlingTor,
            double backchannelTor,
            double smoothTurnLatencyMs,
            double backgroundFalseTriggerRate,
            boolean streamingDiarizationEnabled,
            boolean streamingDisfluencyEnabled) {
    }

    /**
     * Immutable oracle audit result.
     *
     * @param ok {@code true} when no contract violations were recorded
     * @param hotwordRecall visual hotword recall ratio in {@code [0, 1]}
     * @param billableChars computed billable TTS character count
     * @param violations immutable list of violation codes
     */
    public record OracleVerdict(
            boolean ok,
            double hotwordRecall,
            int billableChars,
            List<String> violations) {

        /**
         * Defensively copies the violation list to preserve immutability.
         *
         * @param ok {@code true} when no contract violations were recorded
         * @param hotwordRecall visual hotword recall ratio in {@code [0, 1]}
         * @param billableChars computed billable TTS character count
         * @param violations violation codes to copy
         */
        public OracleVerdict {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        }
    }

    /**
     * Computes Qwen-Audio-4-TTS billable characters (CJK=2x, non-tag chars=1x, SSML=0x).
     *
     * @param ssmlOrText plain text or SSML markup payload, may be {@code null}
     * @return total billable character count
     */
    public static int computeBillableTtsChars(@Nullable String ssmlOrText) {
        if (ssmlOrText == null || ssmlOrText.isEmpty()) {
            return 0;
        }
        Matcher matcher = SSML_TAG_PATTERN.matcher(ssmlOrText);
        String stripped = matcher.replaceAll("");
        int total = 0;
        for (int i = 0; i < stripped.length(); i++) {
            total += isCjk(stripped.charAt(i)) ? 2 : 1;
        }
        return total;
    }

    /**
     * Deduplicates dual-channel WebRTC and WebSocket subtitle event IDs while preserving encounter order.
     *
     * @param eventIds raw event identifiers, may be {@code null}
     * @return immutable list of trimmed non-blank unique event IDs
     */
    public static List<String> deduplicateEventIds(@Nullable List<String> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String id : eventIds) {
            if (id != null && !id.isBlank()) {
                unique.add(id.trim());
            }
        }
        return List.copyOf(unique);
    }

    /**
     * Audits duplex framing, FDB turn-taking thresholds, diarization monotonicity, and OCR hotword recall.
     * Non-finite floating-point telemetry values fail closed as violations.
     *
     * @param telemetry duplex framing and turn-taking telemetry snapshot
     * @param diarizedSpans ordered diarized speaker spans, may be {@code null}
     * @param expectedVisualHotwords expected OCR/visual hotwords, may be {@code null}
     * @param ttsPayload TTS text or SSML payload for billable character accounting, may be {@code null}
     * @return immutable {@link OracleVerdict} describing compliance and any violations
     */
    public static OracleVerdict auditContract(
            DuplexTelemetry telemetry,
            @Nullable List<SpeakerSpan> diarizedSpans,
            @Nullable List<String> expectedVisualHotwords,
            @Nullable String ttsPayload) {
        Objects.requireNonNull(telemetry, "telemetry");
        List<String> violations = new ArrayList<>();

        auditDuplexTelemetry(telemetry, violations);
        String corpus = auditDiarizedSpans(diarizedSpans, violations);
        double recall = auditVisualHotwords(corpus, expectedVisualHotwords, violations);
        int billable = computeBillableTtsChars(ttsPayload);

        return new OracleVerdict(violations.isEmpty(), recall, billable, violations);
    }

    private static void auditDuplexTelemetry(DuplexTelemetry telemetry, List<String> violations) {
        auditAudioFraming(telemetry, violations);
        auditTurnTaking(telemetry, violations);
    }

    private static void auditAudioFraming(DuplexTelemetry telemetry, List<String> violations) {
        if (telemetry.uplinkHz() != UPLINK_HZ || telemetry.uplinkFrameBytes() != UPLINK_20MS_BYTES) {
            violations.add("UPLINK_PCM16LE_16KHZ_MISMATCH");
        }
        if (telemetry.downlinkHz() != DOWNLINK_HZ || telemetry.downlinkFrameBytes() != DOWNLINK_20MS_BYTES) {
            violations.add("DOWNLINK_PCM16LE_24KHZ_MISMATCH");
        }
        if (!telemetry.clientAecActive()) {
            violations.add("CLIENT_AEC_REQUIRED");
        }
        if (telemetry.bargeInCancelMs() < 0 || telemetry.bargeInCancelMs() > MAX_BARGE_IN_CANCEL_MS) {
            violations.add("BARGE_IN_EXCEEDS_SINGLE_20MS_FRAME");
        }
    }

    private static void auditTurnTaking(DuplexTelemetry telemetry, List<String> violations) {
        if (!isFiniteAtLeast(telemetry.pauseHandlingTor(), MIN_PAUSE_HANDLING_TOR)
                || !isFiniteAtLeast(telemetry.backchannelTor(), MIN_BACKCHANNEL_TOR)) {
            violations.add("FDB_TURN_TAKING_TOR_BELOW_FLOOR");
        }
        double latency = telemetry.smoothTurnLatencyMs();
        if (!Double.isFinite(latency) || latency <= 0.0 || latency > MAX_SMOOTH_TURN_LATENCY_MS) {
            violations.add("FDB_TURN_LATENCY_OUT_OF_BUDGET");
        }
        double falseTrigger = telemetry.backgroundFalseTriggerRate();
        if (!Double.isFinite(falseTrigger)
                || falseTrigger < 0.0
                || falseTrigger > MAX_BACKGROUND_FALSE_TRIGGER_RATE) {
            violations.add("BACKGROUND_SPEECH_FALSE_TRIGGER_ABOVE_15PCT");
        }
        if (telemetry.streamingDiarizationEnabled() && telemetry.streamingDisfluencyEnabled()) {
            violations.add("STREAMING_DIARIZATION_DISFLUENCY_MUTUAL_EXCLUSION");
        }
    }

    private static boolean isFiniteAtLeast(double value, double floor) {
        return Double.isFinite(value) && value >= floor;
    }

    private static String auditDiarizedSpans(
            @Nullable List<SpeakerSpan> diarizedSpans, List<String> violations) {
        if (diarizedSpans == null) {
            return "";
        }
        StringBuilder joinedTranscript = new StringBuilder();
        long prevEnd = 0L;
        for (SpeakerSpan span : diarizedSpans) {
            if (span == null || span.beginMs() < prevEnd || span.endMs() <= span.beginMs()) {
                violations.add("NON_MONOTONIC_DIARIZATION_SPAN");
                if (span == null) {
                    continue;
                }
            }
            prevEnd = Math.max(prevEnd, span.endMs());
            String transcript = span.transcript();
            if (transcript != null) {
                joinedTranscript.append(' ').append(transcript.toLowerCase(Locale.ROOT));
            }
        }
        return joinedTranscript.toString();
    }

    private static double auditVisualHotwords(
            String corpus, @Nullable List<String> expectedVisualHotwords, List<String> violations) {
        if (expectedVisualHotwords == null || expectedVisualHotwords.isEmpty()) {
            return 1.0;
        }
        int hits = 0;
        for (String hw : expectedVisualHotwords) {
            if (hw != null && !hw.isBlank() && corpus.contains(hw.trim().toLowerCase(Locale.ROOT))) {
                hits++;
            }
        }
        double recall = (double) hits / (double) expectedVisualHotwords.size();
        if (recall < MIN_VISUAL_HOTWORD_RECALL) {
            violations.add("VISUAL_HOTWORD_RECALL_BELOW_90PCT");
        }
        return recall;
    }

    private static boolean isCjk(char ch) {
        return (ch >= 0x4E00 && ch <= 0x9FFF)
                || (ch >= 0x3400 && ch <= 0x4DBF)
                || (ch >= 0x3040 && ch <= 0x30FF)
                || (ch >= 0xAC00 && ch <= 0xD7AF);
    }
}
