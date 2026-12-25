package com.shaft.validation.media.audio;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class WavTtsCaptionOracleUnitTest {

    @Test
    public void inspects48KhzWavAndDetectsDownsamplingClippingAndSilenceHoles() {
        byte[] clean48k = synthPcm16Wav(48_000, 1, 200, 0.5d, -1, -1);
        PureJdkWavPcmOracle.WavVerdict pass = PureJdkWavPcmOracle.evaluate(clean48k, 48_000, 1, 150.0d, 2, 30.0d);
        Assert.assertTrue(pass.passed());
        Assert.assertEquals(pass.metrics().sampleRateHz(), 48_000);

        byte[] downsampled24k = synthPcm16Wav(24_000, 1, 200, 0.5d, -1, -1);
        PureJdkWavPcmOracle.WavVerdict rateFail = PureJdkWavPcmOracle.evaluate(downsampled24k, 48_000, 1, 150.0d, 2, 30.0d);
        Assert.assertFalse(rateFail.passed());
        Assert.assertTrue(rateFail.violations().stream().anyMatch(v -> v.contains("Sample rate")));

        byte[] clipped = synthPcm16Wav(48_000, 1, 100, 1.0d, -1, -1);
        PureJdkWavPcmOracle.WavVerdict clipFail = PureJdkWavPcmOracle.evaluate(clipped, 48_000, 1, 50.0d, 1, 30.0d);
        Assert.assertFalse(clipFail.passed());
        Assert.assertTrue(clipFail.violations().stream().anyMatch(v -> v.contains("clipping")));

        byte[] holey = synthPcm16Wav(48_000, 1, 250, 0.5d, 60, 160);
        PureJdkWavPcmOracle.WavVerdict holeFail = PureJdkWavPcmOracle.evaluate(holey, 48_000, 1, 150.0d, 2, 40.0d);
        Assert.assertFalse(holeFail.passed());
        Assert.assertTrue(holeFail.violations().stream().anyMatch(v -> v.contains("silence hole")));

        byte[] float32 = synthFloat32Wav(48_000, 1, 100, 0.4f);
        Assert.assertTrue(PureJdkWavPcmOracle.evaluate(float32, 48_000, 1, 80.0d, 0, 20.0d).passed());

        byte[] pcm24 = synthPcm24Wav(48_000, 1, 100, 0.4d);
        Assert.assertTrue(PureJdkWavPcmOracle.evaluate(pcm24, 48_000, 1, 80.0d, 0, 20.0d).passed());

        byte[] allSilence = synthPcm16Wav(48_000, 1, 120, 0.0d, -1, -1);
        PureJdkWavPcmOracle.WavVerdict silentFail = PureJdkWavPcmOracle.evaluate(allSilence, 48_000, 1, 50.0d, 0, 20.0d);
        Assert.assertFalse(silentFail.passed());
        Assert.assertTrue(silentFail.violations().stream().anyMatch(v -> v.contains("silence hole")));

        byte[] nanFloat = synthFloat32Wav(48_000, 1, 50, Float.NaN);
        PureJdkWavPcmOracle.WavVerdict nanFail = PureJdkWavPcmOracle.evaluate(nanFloat, 48_000, 1, 10.0d, 0, 20.0d);
        Assert.assertFalse(nanFail.passed());
        Assert.assertTrue(nanFail.violations().stream().anyMatch(v -> v.contains("Non-finite")));

        byte[] overflowChunk = clean48k.clone();
        ByteBuffer.wrap(overflowChunk).order(ByteOrder.LITTLE_ENDIAN).putInt(40, Integer.MAX_VALUE);
        PureJdkWavPcmOracle.WavVerdict overflowFail = PureJdkWavPcmOracle.evaluate(overflowChunk, 48_000, 1, 10.0d, 0, 20.0d);
        Assert.assertFalse(overflowFail.passed());
        Assert.assertTrue(overflowFail.violations().stream().anyMatch(v -> v.contains("Malformed WAV")));

        Assert.assertFalse(PureJdkWavPcmOracle.evaluate(new byte[10], 48_000, 1, 10.0d, 0, 10.0d).passed());
    }

    @Test
    public void validatesStreamingTtsSlaAndDetectsUnderrunsOrMissingTail() {
        List<StreamingTtsSlaValidator.AudioChunkMetric> okChunks = List.of(
                new StreamingTtsSlaValidator.AudioChunkMetric(0, 120.0d, 4096, 300.0d),
                new StreamingTtsSlaValidator.AudioChunkMetric(1, 260.0d, 4096, 300.0d),
                new StreamingTtsSlaValidator.AudioChunkMetric(2, 400.0d, 4096, 300.0d));
        StreamingTtsSlaValidator.TtsSlaVerdict ok = StreamingTtsSlaValidator.evaluate(okChunks, 250.0d, 0.85d);
        Assert.assertTrue(ok.passed());
        Assert.assertTrue(ok.realTimeFactor() < 0.85d);

        List<StreamingTtsSlaValidator.AudioChunkMetric> badChunks = List.of(
                new StreamingTtsSlaValidator.AudioChunkMetric(0, 400.0d, 4096, 200.0d),
                new StreamingTtsSlaValidator.AudioChunkMetric(2, 900.0d, 0, 0.0d));
        StreamingTtsSlaValidator.TtsSlaVerdict fail = StreamingTtsSlaValidator.evaluate(badChunks, 250.0d, 0.85d);
        Assert.assertFalse(fail.passed());
        Assert.assertTrue(fail.violations().size() >= 3);
        Assert.assertFalse(StreamingTtsSlaValidator.evaluate(List.of(), 250.0d, 0.85d).passed());
        Assert.assertFalse(StreamingTtsSlaValidator.evaluate(
                List.of(
                        new StreamingTtsSlaValidator.AudioChunkMetric(0, 50.0d, 0, 200.0d),
                        new StreamingTtsSlaValidator.AudioChunkMetric(1, 100.0d, 4096, 300.0d)),
                250.0d, 0.85d).passed());
        Assert.assertFalse(StreamingTtsSlaValidator.evaluate(
                java.util.Arrays.asList(new StreamingTtsSlaValidator.AudioChunkMetric(0, 50.0d, 4096, 200.0d), null),
                250.0d, 0.85d).passed());
        Assert.assertFalse(StreamingTtsSlaValidator.evaluate(okChunks, Double.NaN, 0.85d).passed());
    }

    @Test
    public void validatesSrtVttAndFfMetadataMonotonicityAndHygiene() {
        String vtt = """
                WEBVTT

                00:00:00.000 --> 00:00:01.500
                مرحبا بكم في SHAFT

                00:00:01.500 --> 00:00:03.000
                Clean deterministic audio.
                """;
        List<CaptionCueMonotonicityOracle.CueSpan> cues = CaptionCueMonotonicityOracle.parseSrtOrVtt(vtt);
        Assert.assertEquals(cues.size(), 2);
        Assert.assertTrue(CaptionCueMonotonicityOracle.validate(cues, 4000L).passed());

        String badSrt = """
                1
                00:00:00,000 --> 00:00:02,000
                [voice:narrator] Hello

                2
                00:00:01,500 --> 00:00:05,000
                Broken \uFFFD text
                """;
        CaptionCueMonotonicityOracle.CaptionVerdict bad = CaptionCueMonotonicityOracle.validate(
                CaptionCueMonotonicityOracle.parseSrtOrVtt(badSrt), 4000L);
        Assert.assertFalse(bad.passed());
        Assert.assertTrue(bad.violations().stream().anyMatch(v -> v.contains("prosody")));
        Assert.assertTrue(bad.violations().stream().anyMatch(v -> v.contains("overlaps")));
        Assert.assertTrue(bad.violations().stream().anyMatch(v -> v.contains("mojibake")));
        Assert.assertTrue(bad.violations().stream().anyMatch(v -> v.contains("media duration")));

        String ffmeta = """
                ;FFMETADATA1
                [CHAPTER]
                TIMEBASE=1/1000
                START=0
                END=10000
                title=Intro
                [STREAM]
                title=MustNotOverwriteChapter
                [CHAPTER]
                TIMEBASE=1/1000
                START=10000
                END=25000
                title=Main Demo
                [CHAPTER]
                TIMEBASE=bad/zero
                START=notanumber
                END=30000
                title=SkippedMalformed
                """;
        List<CaptionCueMonotonicityOracle.CueSpan> chapters =
                CaptionCueMonotonicityOracle.parseFfMetadataChapters(ffmeta);
        Assert.assertEquals(chapters.size(), 2);
        Assert.assertEquals(chapters.get(0).text(), "Intro");
        Assert.assertTrue(CaptionCueMonotonicityOracle.validate(chapters, 30_000L).passed());
        Assert.assertFalse(CaptionCueMonotonicityOracle.validate(List.of(), 1000L).passed());
    }

    private static byte[] synthPcm16Wav(
            int sampleRate, int channels, int durationMs, double amp, int silenceStartMs, int silenceEndMs) {
        int frames = (sampleRate * durationMs) / 1000;
        int dataBytes = frames * channels * 2;
        ByteBuffer buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        writeWavHeader(buf, 1, channels, sampleRate, 16, dataBytes);
        for (int i = 0; i < frames; i++) {
            double ms = (i * 1000.0d) / sampleRate;
            boolean silent = silenceStartMs >= 0 && ms >= silenceStartMs && ms <= silenceEndMs;
            double v = silent ? 0.0d : amp * Math.sin(2.0d * Math.PI * 440.0d * i / sampleRate);
            short sample = (short) Math.round(Math.clamp(v, -1.0d, 1.0d) * 32767.0d);
            for (int c = 0; c < channels; c++) {
                buf.putShort(sample);
            }
        }
        return buf.array();
    }

    private static byte[] synthPcm24Wav(int sampleRate, int channels, int durationMs, double amp) {
        int frames = (sampleRate * durationMs) / 1000;
        int dataBytes = frames * channels * 3;
        ByteBuffer buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        writeWavHeader(buf, 1, channels, sampleRate, 24, dataBytes);
        for (int i = 0; i < frames; i++) {
            double v = amp * Math.sin(2.0d * Math.PI * 440.0d * i / sampleRate);
            int sample = (int) Math.round(v * 8388607.0d);
            for (int c = 0; c < channels; c++) {
                buf.put((byte) (sample & 0xFF));
                buf.put((byte) ((sample >> 8) & 0xFF));
                buf.put((byte) ((sample >> 16) & 0xFF));
            }
        }
        return buf.array();
    }

    private static byte[] synthFloat32Wav(int sampleRate, int channels, int durationMs, float amp) {
        int frames = (sampleRate * durationMs) / 1000;
        int dataBytes = frames * channels * 4;
        ByteBuffer buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        writeWavHeader(buf, 3, channels, sampleRate, 32, dataBytes);
        for (int i = 0; i < frames; i++) {
            float v = (float) (amp * Math.sin(2.0d * Math.PI * 440.0d * i / sampleRate));
            for (int c = 0; c < channels; c++) {
                buf.putFloat(v);
            }
        }
        return buf.array();
    }

    private static void writeWavHeader(
            ByteBuffer buf, int formatTag, int channels, int sampleRate, int bitsPerSample, int dataBytes) {
        buf.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(36 + dataBytes);
        buf.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        buf.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(16);
        buf.putShort((short) formatTag);
        buf.putShort((short) channels);
        buf.putInt(sampleRate);
        int blockAlign = channels * (bitsPerSample / 8);
        buf.putInt(sampleRate * blockAlign);
        buf.putShort((short) blockAlign);
        buf.putShort((short) bitsPerSample);
        buf.put("data".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(dataBytes);
    }
}
