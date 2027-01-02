package com.shaft.mcp.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.audio.FullDuplexVoiceAndVisualAsrContractOracle.DuplexTelemetry;
import com.shaft.mcp.audio.FullDuplexVoiceAndVisualAsrContractOracle.OracleVerdict;
import com.shaft.mcp.audio.FullDuplexVoiceAndVisualAsrContractOracle.SpeakerSpan;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link FullDuplexVoiceAndVisualAsrContractOracle}. */
class FullDuplexVoiceAndVisualAsrContractOracleTest {

    @Test
    void passesValidAsymmetricDuplexAndHotwordContract() {
        DuplexTelemetry valid = new DuplexTelemetry(
                16000, 640, 24000, 960, true, 18, 0.91, 0.84, 340.0, 0.13, true, false);
        List<SpeakerSpan> spans = List.of(
                new SpeakerSpan("spk_0", 0L, 1400L, "Launching SHAFT WebDriver BiDi"),
                new SpeakerSpan("spk_1", 1420L, 2800L, "Allure report verified"));

        OracleVerdict verdict = FullDuplexVoiceAndVisualAsrContractOracle.auditContract(
                valid, spans, List.of("SHAFT", "WebDriver BiDi", "Allure"), "<speak>你好<strong>OK</strong></speak>");

        assertTrue(verdict.ok(), () -> "Expected clean contract pass, got: " + verdict.violations());
        assertEquals(1.0, verdict.hotwordRecall());
        assertEquals(6, verdict.billableChars());
        assertTrue(verdict.violations().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> verdict.violations().add("extra"));
    }

    @Test
    void detectsAllTenContractViolationsOnBrokenTelemetry() {
        DuplexTelemetry broken = new DuplexTelemetry(
                24000, 960, 16000, 640, false, 65, 0.55, 0.50, 1400.0, 0.73, true, true);
        List<SpeakerSpan> badSpans = List.of(
                new SpeakerSpan("spk_0", 0L, 1000L, "hello"),
                new SpeakerSpan("spk_1", 800L, 1500L, "overlap"));

        OracleVerdict fail = FullDuplexVoiceAndVisualAsrContractOracle.auditContract(
                broken, badSpans, List.of("ThreadLocal", "JUnit"), "plain");

        assertFalse(fail.ok());
        assertEquals(0.0, fail.hotwordRecall());
        assertEquals(5, fail.billableChars());
        assertEquals(10, fail.violations().size());
        assertTrue(fail.violations().containsAll(List.of(
                "UPLINK_PCM16LE_16KHZ_MISMATCH",
                "DOWNLINK_PCM16LE_24KHZ_MISMATCH",
                "CLIENT_AEC_REQUIRED",
                "BARGE_IN_EXCEEDS_SINGLE_20MS_FRAME",
                "FDB_TURN_TAKING_TOR_BELOW_FLOOR",
                "FDB_TURN_LATENCY_OUT_OF_BUDGET",
                "BACKGROUND_SPEECH_FALSE_TRIGGER_ABOVE_15PCT",
                "STREAMING_DIARIZATION_DISFLUENCY_MUTUAL_EXCLUSION",
                "NON_MONOTONIC_DIARIZATION_SPAN",
                "VISUAL_HOTWORD_RECALL_BELOW_90PCT")));
    }

    @Test
    void failsClosedOnNonFiniteAndBoundaryTelemetryValues() {
        DuplexTelemetry nanPause = new DuplexTelemetry(
                16000, 640, 24000, 960, true, 0, Double.NaN, 0.80, 300.0, 0.0, false, true);
        assertEquals(
                List.of("FDB_TURN_TAKING_TOR_BELOW_FLOOR"),
                FullDuplexVoiceAndVisualAsrContractOracle.auditContract(nanPause, null, null, null).violations());

        DuplexTelemetry infBackchannel = new DuplexTelemetry(
                16000, 640, 24000, 960, true, 20, 0.85, Double.POSITIVE_INFINITY, 900.0, 0.15, false, false);
        assertEquals(
                List.of("FDB_TURN_TAKING_TOR_BELOW_FLOOR"),
                FullDuplexVoiceAndVisualAsrContractOracle.auditContract(infBackchannel, List.of(), List.of(), "").violations());

        DuplexTelemetry nanLatency = new DuplexTelemetry(
                16000, 640, 24000, 960, true, -1, 0.85, 0.80, Double.NaN, -0.01, false, false);
        OracleVerdict verdict = FullDuplexVoiceAndVisualAsrContractOracle.auditContract(nanLatency, null, List.of(), null);
        assertTrue(verdict.violations().contains("BARGE_IN_EXCEEDS_SINGLE_20MS_FRAME"));
        assertTrue(verdict.violations().contains("FDB_TURN_LATENCY_OUT_OF_BUDGET"));
        assertTrue(verdict.violations().contains("BACKGROUND_SPEECH_FALSE_TRIGGER_ABOVE_15PCT"));

        DuplexTelemetry zeroLatency = new DuplexTelemetry(
                16000, 640, 24000, 960, true, 10, 0.85, 0.80, 0.0, Double.NaN, false, false);
        OracleVerdict zeroVerdict = FullDuplexVoiceAndVisualAsrContractOracle.auditContract(zeroLatency, null, null, null);
        assertTrue(zeroVerdict.violations().contains("FDB_TURN_LATENCY_OUT_OF_BUDGET"));
        assertTrue(zeroVerdict.violations().contains("BACKGROUND_SPEECH_FALSE_TRIGGER_ABOVE_15PCT"));

        DuplexTelemetry badFrameBytes = new DuplexTelemetry(
                16000, 320, 24000, 480, true, 10, 0.85, 0.80, 200.0, 0.05, true, false);
        OracleVerdict frameVerdict = FullDuplexVoiceAndVisualAsrContractOracle.auditContract(badFrameBytes, null, null, null);
        assertEquals(
                List.of("UPLINK_PCM16LE_16KHZ_MISMATCH", "DOWNLINK_PCM16LE_24KHZ_MISMATCH"),
                frameVerdict.violations());
    }

    @Test
    void handlesDiarizationNullsReversedSpansAndHotwordBlanks() {
        DuplexTelemetry valid = new DuplexTelemetry(
                16000, 640, 24000, 960, true, 10, 0.90, 0.80, 250.0, 0.05, true, false);
        List<SpeakerSpan> spans = Arrays.asList(
                null,
                new SpeakerSpan("spk_0", 100L, 100L, null),
                new SpeakerSpan("spk_1", 100L, 500L, "shaft"));

        OracleVerdict verdict = FullDuplexVoiceAndVisualAsrContractOracle.auditContract(
                valid, spans, Arrays.asList("shaft", null, " "), "ok");

        assertFalse(verdict.ok());
        assertEquals(1.0 / 3.0, verdict.hotwordRecall(), 1e-9);
        assertTrue(verdict.violations().contains("NON_MONOTONIC_DIARIZATION_SPAN"));
        assertTrue(verdict.violations().contains("VISUAL_HOTWORD_RECALL_BELOW_90PCT"));
    }

    @Test
    void computesBillableTtsCharsAcrossCjkAndSsmlRanges() {
        assertEquals(0, FullDuplexVoiceAndVisualAsrContractOracle.computeBillableTtsChars(null));
        assertEquals(0, FullDuplexVoiceAndVisualAsrContractOracle.computeBillableTtsChars(""));
        assertEquals(0, FullDuplexVoiceAndVisualAsrContractOracle.computeBillableTtsChars("<break time=\"200ms\"/>"));
        assertEquals(9, FullDuplexVoiceAndVisualAsrContractOracle.computeBillableTtsChars("你\u3400あ한a"));
        assertEquals(4096, FullDuplexVoiceAndVisualAsrContractOracle.computeBillableTtsChars("<".repeat(4096)));
    }

    @Test
    void deduplicatesEventIdsAndPreservesOrder() {
        assertEquals(List.of(), FullDuplexVoiceAndVisualAsrContractOracle.deduplicateEventIds(null));
        assertEquals(List.of(), FullDuplexVoiceAndVisualAsrContractOracle.deduplicateEventIds(List.of()));
        List<String> deduped = FullDuplexVoiceAndVisualAsrContractOracle.deduplicateEventIds(
                Arrays.asList("evt-10", " evt-10 ", "evt-11", " ", null, "evt-11"));
        assertEquals(List.of("evt-10", "evt-11"), deduped);
        assertThrows(UnsupportedOperationException.class, () -> deduped.add("evt-12"));
    }

    @Test
    void exposesLegacyForbiddenHexConstant() {
        assertEquals(7, FullDuplexVoiceAndVisualAsrContractOracle.LEGACY_FORBIDDEN_HEX.length());
        assertTrue(FullDuplexVoiceAndVisualAsrContractOracle.LEGACY_FORBIDDEN_HEX.startsWith("#"));
    }
}
