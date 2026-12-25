package com.shaft.gui.internal.video;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class AudioSyncPointVerifierTest {
    private static final int SR = 48_000;

    @Test
    public void instantClickPassesEnvelopeShaAndAlignment() {
        double[] s = new double[SR / 5];
        for (int i = 0; i < s.length; i++) {
            double t = i / (double) SR;
            s[i] = (t >= 0.020 && t <= 0.060)
                    ? 0.45 * Math.sin(2 * Math.PI * 1000 * t) * Math.exp(-(t - 0.020) * 60)
                    : 0.0;
        }
        byte[] wav = wav24(s, s);
        String sha = AudioSyncPointVerifier.sha256Hex(wav);
        assertTrue(AudioSyncPointVerifier.verifySha256(wav, sha).passed());
        assertTrue(AudioSyncPointVerifier.verifySha256(wav, sha.toUpperCase()).passed());
        assertFalse(AudioSyncPointVerifier.verifySha256(wav, "0".repeat(64)).passed());
        assertFalse(AudioSyncPointVerifier.verifySha256(wav, null).passed());

        AudioSyncPointVerifier.DecodedPcm pcm = AudioSyncPointVerifier.parseWav(wav);
        assertEquals(s.length, pcm.frameCount());
        // Verify defensive copy on samples()
        double[][] mutated = pcm.samples();
        mutated[0][0] = 999.0;
        assertEquals(0.0, pcm.samples()[0][0], 1e-6);

        AcousticEnvelope env = AudioSyncPointVerifier.analyzeEnvelope(pcm);
        assertTrue(env.hasValidOrdering());
        assertTrue(AudioSyncPointVerifier.verifyEnvelopeAndSafety(env).passed());

        SfxCueSpec spec = new SfxCueSpec(
                "ui-click", sha, "CC0-1.0", 0.020, "instant", 1.0, 0.0, -3.0, SfxCueSpec.DEFAULT_MAX_DRIFT_MS);
        assertEquals(2.480, AudioSyncPointVerifier.computeExpectedStartSec(2.500, spec), 1e-6);
        assertTrue(AudioSyncPointVerifier.verifyCueAlignment(2.500, 2.495, spec).passed());
        assertFalse(AudioSyncPointVerifier.verifyCueAlignment(2.500, 2.530, spec).passed());
        assertFalse(AudioSyncPointVerifier.verifyCueAlignment(Double.NaN, 2.500, spec).passed());
    }

    @Test
    public void whooshNonPeakSyncAtAlignsAndChecksSpeechDucking() {
        double[] m = new double[SR / 2];
        for (int i = 0; i < m.length; i++) {
            double t = i / (double) SR;
            m[i] = 0.40 * Math.exp(-Math.pow((t - 0.360) / 0.090, 2)) * Math.sin(2 * Math.PI * 440 * t);
        }
        AcousticEnvelope env = AudioSyncPointVerifier.analyzeEnvelope(AudioSyncPointVerifier.parseWav(wav24(m, m)));
        assertTrue(env.peakSec() > 0.340 && env.peakSec() < 0.380);

        SfxCueSpec s1 = new SfxCueSpec("whoosh", "a".repeat(64), "CC0-1.0", 0.250, "move-peak", 1.0, 0.005, -4.0, 33.4);
        assertEquals(0.755, AudioSyncPointVerifier.computeExpectedStartSec(1.0, s1), 1e-6);

        SfxCueSpec s125 = new SfxCueSpec("whoosh", "a".repeat(64), "CC0-1.0", 0.250, "move-peak", 1.25, 0.0, -4.0, 33.4);
        assertEquals(0.800, AudioSyncPointVerifier.computeExpectedStartSec(1.0, s125), 1e-6);

        assertFalse(AudioSyncPointVerifier.verifySpeechOverlapDucking(1.0, env, 1.2, 1.6, 0.0, s1).passed());
        assertTrue(AudioSyncPointVerifier.verifySpeechOverlapDucking(1.0, env, 1.2, 1.6, -4.5, s1).passed());
        assertEquals("NO_SPEECH_OVERLAP",
                AudioSyncPointVerifier.verifySpeechOverlapDucking(1.0, env, 5.0, 6.0, 0.0, s1).code());
        assertFalse(AudioSyncPointVerifier.verifySpeechOverlapDucking(1.0, env, 1.2, 1.6, Double.NaN, s1).passed());
        assertEquals("SPEECH_DUCK_INSUFFICIENT",
                AudioSyncPointVerifier.verifySpeechOverlapDucking(1.0, env, 1.6, 1.2, -5.0, s1).code());
        AcousticEnvelope invalidEnv = new AcousticEnvelope(0.5, 0.1, 0.2, 0.3, 0.4, -20.0, -6.0, 1.0, 0.0);
        assertEquals("ENVELOPE_ORDER_INVALID",
                AudioSyncPointVerifier.verifySpeechOverlapDucking(1.0, invalidEnv, 1.2, 1.6, -5.0, s1).code());
    }

    @Test
    public void antiPhaseClippedPeakAndMalformedEnvelopesFailClosed() {
        int n = SR / 10;
        double[] l = new double[n];
        double[] r = new double[n];
        double[] clip = new double[n];
        for (int i = 0; i < n; i++) {
            double t = i / (double) SR;
            l[i] = 0.40 * Math.sin(2 * Math.PI * 300 * t);
            r[i] = -l[i];
            clip[i] = 0.90 * Math.sin(2 * Math.PI * 500 * t);
        }
        assertEquals("ANTIPHASE_STEREO_FAIL", AudioSyncPointVerifier.verifyEnvelopeAndSafety(
                AudioSyncPointVerifier.analyzeEnvelope(AudioSyncPointVerifier.parseWav(wav24(l, r)))).code());
        assertEquals("PEAK_CEILING_EXCEEDED", AudioSyncPointVerifier.verifyEnvelopeAndSafety(
                AudioSyncPointVerifier.analyzeEnvelope(AudioSyncPointVerifier.parseWav(wav24(clip, clip)))).code());

        AcousticEnvelope badOrder = new AcousticEnvelope(0.2, 0.1, 0.3, 0.4, 0.5, -20.0, -6.0, 1.0, 0.0);
        assertFalse(badOrder.hasValidOrdering());
        assertEquals("ENVELOPE_ORDER_INVALID", AudioSyncPointVerifier.verifyEnvelopeAndSafety(badOrder).code());

        AcousticEnvelope nanOrder = new AcousticEnvelope(Double.NaN, 0.1, 0.3, 0.4, 0.5, -20.0, -6.0, 1.0, 0.0);
        assertFalse(nanOrder.hasValidOrdering());

        AcousticEnvelope nanPeak = new AcousticEnvelope(0.0, 0.1, 0.2, 0.3, 0.4, -20.0, Double.NaN, 1.0, 0.0);
        assertEquals("PEAK_CEILING_EXCEEDED", AudioSyncPointVerifier.verifyEnvelopeAndSafety(nanPeak).code());

        AcousticEnvelope nanCorr = new AcousticEnvelope(0.0, 0.1, 0.2, 0.3, 0.4, -20.0, -6.0, Double.NaN, 0.0);
        assertEquals("ANTIPHASE_STEREO_FAIL", AudioSyncPointVerifier.verifyEnvelopeAndSafety(nanCorr).code());
    }

    @Test
    public void supportsPcm16Float32MonoSilenceAndRejectsMalformedWavsAndInvalidSpecs() {
        double[] tone = new double[480];
        for (int i = 0; i < tone.length; i++) {
            tone[i] = 0.3 * Math.sin(2 * Math.PI * 800 * i / (double) SR);
        }
        AudioSyncPointVerifier.DecodedPcm pcm16 = AudioSyncPointVerifier.parseWav(wav16MonoWithJunkChunk(tone));
        assertEquals(16, pcm16.bitsPerSample());
        assertEquals(1, pcm16.channels());
        AcousticEnvelope env16 = AudioSyncPointVerifier.analyzeEnvelope(pcm16);
        assertEquals(1.0, env16.stereoCorrelation(), 1e-9);
        assertTrue(AudioSyncPointVerifier.verifyEnvelopeAndSafety(env16).passed());

        AudioSyncPointVerifier.DecodedPcm pcmF32 = AudioSyncPointVerifier.parseWav(wavFloat32Mono(tone));
        assertEquals(32, pcmF32.bitsPerSample());
        assertTrue(AudioSyncPointVerifier.verifyEnvelopeAndSafety(AudioSyncPointVerifier.analyzeEnvelope(pcmF32)).passed());

        // Silent stereo WAV exercises pearson zero-denominator branch
        double[] silence = new double[240];
        AcousticEnvelope silentEnv = AudioSyncPointVerifier.analyzeEnvelope(
                AudioSyncPointVerifier.parseWav(wav24(silence, silence)));
        assertEquals(1.0, silentEnv.stereoCorrelation(), 1e-9);

        // Malformed WAV checks
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.parseWav(null));
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.parseWav(new byte[10]));
        byte[] badHeader = new byte[44];
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.parseWav(badHeader));
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.parseWav(wavFloat32Mono(new double[] {Double.NaN})));
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.parseWav(wavBadEncoding()));
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.parseWav(wavTruncatedChunk()));
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.parseWav(wavShortFmt()));
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.parseWav(wavMissingData()));
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.parseWav(wavBadBlockAlign()));

        // DecodedPcm structural & finiteness validation
        AudioSyncPointVerifier.DecodedPcm empty = new AudioSyncPointVerifier.DecodedPcm(SR, 0, 16, new double[0][0]);
        assertEquals(0, empty.frameCount());
        assertThrows(IllegalArgumentException.class, () -> AudioSyncPointVerifier.analyzeEnvelope(empty));
        assertThrows(IllegalArgumentException.class,
                () -> new AudioSyncPointVerifier.DecodedPcm(0, 1, 16, new double[][] {{0.1}}));
        assertThrows(IllegalArgumentException.class,
                () -> new AudioSyncPointVerifier.DecodedPcm(SR, -1, 16, new double[0][0]));
        assertThrows(IllegalArgumentException.class,
                () -> new AudioSyncPointVerifier.DecodedPcm(SR, 2, 16, new double[][] {{0.1}}));
        assertThrows(IllegalArgumentException.class,
                () -> new AudioSyncPointVerifier.DecodedPcm(SR, 2, 16, new double[][] {{0.1, 0.2}, {0.1}}));
        assertThrows(IllegalArgumentException.class,
                () -> new AudioSyncPointVerifier.DecodedPcm(SR, 1, 16, new double[][] {{Double.NaN}}));

        // SfxCueSpec validation boundaries
        assertThrows(IllegalArgumentException.class,
                () -> new SfxCueSpec(" ", "a".repeat(64), "CC0-1.0", 0.0, "instant", 1.0, 0.0, -3.0, 33.4));
        assertThrows(IllegalArgumentException.class,
                () -> new SfxCueSpec("id", "a".repeat(64), "CC0-1.0", 0.0, "bad-meets", 1.0, 0.0, -3.0, 33.4));
        assertThrows(IllegalArgumentException.class,
                () -> new SfxCueSpec("id", "a".repeat(64), "CC0-1.0", -0.1, "instant", 1.0, 0.0, -3.0, 33.4));
        assertThrows(IllegalArgumentException.class,
                () -> new SfxCueSpec("id", "a".repeat(64), "CC0-1.0", 0.0, "instant", 0.0, 0.0, -3.0, 33.4));
        assertThrows(IllegalArgumentException.class,
                () -> new SfxCueSpec("id", "a".repeat(64), "CC0-1.0", 0.0, "instant", 1.0, Double.NaN, -3.0, 33.4));
        assertThrows(IllegalArgumentException.class,
                () -> new SfxCueSpec("id", "a".repeat(64), "CC0-1.0", 0.0, "instant", 1.0, 0.0, 0.0, 33.4));
        assertThrows(IllegalArgumentException.class,
                () -> new SfxCueSpec("id", "a".repeat(64), "CC0-1.0", 0.0, "instant", 1.0, 0.0, -10.0, 33.4));
        assertThrows(IllegalArgumentException.class,
                () -> new SfxCueSpec("id", "a".repeat(64), "CC0-1.0", 0.0, "instant", 1.0, 0.0, -3.0, 0.0));
        SfxCueSpec validSpec = new SfxCueSpec("id", "a".repeat(64), "CC0-1.0", 0.0, "arrival", 1.0, 0.0, -3.0, 33.4);
        assertThrows(IllegalArgumentException.class,
                () -> AudioSyncPointVerifier.computeExpectedStartSec(Double.POSITIVE_INFINITY, validSpec));
    }

    private static byte[] wav24(double[] l, double[] r) {
        int ds = l.length * 6;
        ByteBuffer b = ByteBuffer.allocate(44 + ds).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + ds).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
                .putInt(16).putShort((short) 1).putShort((short) 2).putInt(SR).putInt(SR * 6)
                .putShort((short) 6).putShort((short) 24)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(ds);
        for (int i = 0; i < l.length; i++) {
            s24(b, l[i]);
            s24(b, r[i]);
        }
        return b.array();
    }

    private static byte[] wav16MonoWithJunkChunk(double[] m) {
        int ds = m.length * 2;
        // Include an odd-sized JUNK chunk (3 bytes + 1 pad byte) to test odd chunk alignment
        ByteBuffer b = ByteBuffer.allocate(44 + 12 + ds).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + 12 + ds).put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("JUNK".getBytes(StandardCharsets.US_ASCII)).putInt(3).put((byte) 1).put((byte) 2).put((byte) 3).put((byte) 0)
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(SR).putInt(SR * 2).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(ds);
        for (double v : m) {
            b.putShort((short) Math.round(v * 32_767.0));
        }
        return b.array();
    }

    private static byte[] wavFloat32Mono(double[] m) {
        int ds = m.length * 4;
        ByteBuffer b = ByteBuffer.allocate(44 + ds).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + ds).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
                .putInt(16).putShort((short) 3).putShort((short) 1).putInt(SR).putInt(SR * 4)
                .putShort((short) 4).putShort((short) 32)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(ds);
        for (double v : m) {
            b.putFloat((float) v);
        }
        return b.array();
    }

    private static byte[] wavBadEncoding() {
        ByteBuffer b = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(40).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
                .putInt(16).putShort((short) 7).putShort((short) 1).putInt(SR).putInt(SR)
                .putShort((short) 1).putShort((short) 8)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(4).putInt(0);
        return b.array();
    }

    private static byte[] wavTruncatedChunk() {
        ByteBuffer b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
                .putInt(999);
        return b.array();
    }

    private static byte[] wavShortFmt() {
        ByteBuffer b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
                .putInt(8);
        return b.array();
    }

    private static byte[] wavMissingData() {
        ByteBuffer b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
                .putInt(16).putShort((short) 1).putShort((short) 1).putInt(SR).putInt(SR * 2)
                .putShort((short) 2).putShort((short) 16);
        return b.array();
    }

    private static byte[] wavBadBlockAlign() {
        ByteBuffer b = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(40).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
                .putInt(16).putShort((short) 1).putShort((short) 2).putInt(SR).putInt(SR * 4)
                .putShort((short) 99).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(4).putInt(0);
        return b.array();
    }

    private static void s24(ByteBuffer b, double v) {
        int x = (int) Math.round(Math.max(-1.0, Math.min(0.999999, v)) * 8_388_607.0);
        b.put((byte) x).put((byte) (x >> 8)).put((byte) (x >> 16));
    }
}
