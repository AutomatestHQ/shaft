package com.shaft.gui.internal.video;

import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure-JDK verifier for {@code ce-sfx-manifest/v1} cues supporting PCM 16/24-bit and IEEE float32 WAV
 * with zero additional Maven dependencies.
 */
public final class AudioSyncPointVerifier {
    /** Maximum allowable absolute sample peak in dBFS ({@code -3.0 dBFS}). */
    public static final double MAX_SAMPLE_PEAK_DBFS = -3.0;
    /** Minimum allowable stereo Pearson correlation ({@code 0.0}) to prevent mono fold-down cancellation. */
    public static final double MIN_STEREO_CORRELATION = 0.0;
    /** Lower bound of recommended 150 ms short-term RMS window in dBFS. */
    public static final double MIN_SHORT_150MS_DBFS = -32.0;
    /** Upper bound of recommended 150 ms short-term RMS window in dBFS. */
    public static final double MAX_SHORT_150MS_DBFS = -17.0;

    private static final int MIN_WAV_BYTES = 44;
    private static final int MAX_CHANNELS = 64;
    private static final double AUDIBLE_DB = -60.0;
    private static final double ONSET_REL_DB = -24.0;
    private static final double BODY_REL_DB = -20.0;
    private static final double EPS = 1e-12;

    private AudioSyncPointVerifier() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Structured outcome for a single audio verification assertion.
     *
     * @param passed {@code true} when the verification check succeeded
     * @param code machine-readable status code
     * @param message human-readable diagnostic summary
     * @param measuredValue numeric measurement backing the verdict
     */
    public record VerificationResult(boolean passed, String code, String message, double measuredValue) {
    }

    /**
     * Decoded normalized PCM sample buffer in {@code [-1.0, 1.0]} per channel.
     *
     * @param sampleRate sample rate in Hz
     * @param channels channel count
     * @param bitsPerSample source bit depth ({@code 16}, {@code 24}, or {@code 32})
     * @param samples channel-major normalized samples {@code samples[channel][frame]}
     */
    public record DecodedPcm(int sampleRate, int channels, int bitsPerSample, double[][] samples) {
        /** Validates dimensions and finite sample values, and defensively copies the sample matrix. */
        public DecodedPcm {
            if (sampleRate <= 0) {
                throw new IllegalArgumentException("sampleRate must be > 0");
            }
            if (channels < 0) {
                throw new IllegalArgumentException("channels must be >= 0");
            }
            Objects.requireNonNull(samples, "samples");
            if (samples.length != channels) {
                throw new IllegalArgumentException("channels must equal samples.length");
            }
            samples = copyAndValidateMatrix(samples);
        }

        /**
         * Returns a defensive copy of the decoded channel-major sample matrix.
         *
         * @return copied sample matrix
         */
        @Override
        public double[][] samples() {
            return copyMatrix(samples);
        }

        /**
         * Returns the number of audio frames per channel.
         *
         * @return frame count, or {@code 0} when empty
         */
        public int frameCount() {
            return channels == 0 || samples.length == 0 ? 0 : samples[0].length;
        }

        private static double[][] copyAndValidateMatrix(double[][] src) {
            double[][] copy = new double[src.length][];
            int expectedLen = -1;
            for (int i = 0; i < src.length; i++) {
                double[] row = Objects.requireNonNull(src[i], "samples[" + i + "]");
                if (expectedLen < 0) {
                    expectedLen = row.length;
                } else if (row.length != expectedLen) {
                    throw new IllegalArgumentException("Non-uniform channel lengths in samples");
                }
                copy[i] = validateFiniteClone(row);
            }
            return copy;
        }

        private static double[] validateFiniteClone(double[] row) {
            double[] cloned = row.clone();
            for (double v : cloned) {
                if (!Double.isFinite(v)) {
                    throw new IllegalArgumentException("Non-finite PCM sample");
                }
            }
            return cloned;
        }

        private static double[][] copyMatrix(double[][] src) {
            double[][] copy = new double[src.length][];
            for (int i = 0; i < src.length; i++) {
                copy[i] = src[i].clone();
            }
            return copy;
        }
    }

    private record WavHeader(
            int format, int channels, int sampleRate, int blockAlign, int bitsPerSample, int dataOffset, int dataSize) {
    }

    /**
     * Computes lowercase hexadecimal SHA-256 digest for raw WAV bytes.
     *
     * @param wavBytes non-null WAV byte array
     * @return 64-character lowercase SHA-256 hex string
     */
    public static String sha256Hex(byte[] wavBytes) {
        Objects.requireNonNull(wavBytes, "wavBytes");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(wavBytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Verifies WAV asset integrity against an expected SHA-256 hex digest using constant-time equality.
     *
     * @param wavBytes non-null WAV bytes
     * @param expectedHex expected 64-char hex digest (case-insensitive)
     * @return verification result with code {@code SHA256_OK} or {@code SHA256_MISMATCH}
     */
    public static VerificationResult verifySha256(byte[] wavBytes, @Nullable String expectedHex) {
        String actual = sha256Hex(wavBytes);
        boolean ok = expectedHex != null && MessageDigest.isEqual(
                actual.getBytes(StandardCharsets.US_ASCII),
                expectedHex.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
        return new VerificationResult(
                ok,
                ok ? "SHA256_OK" : "SHA256_MISMATCH",
                ok ? "SHA-256 verified" : "Expected " + expectedHex + " got " + actual,
                ok ? 1.0 : 0.0);
    }

    /**
     * Parses a RIFF/WAVE byte buffer supporting little-endian 16-bit PCM, 24-bit PCM, and 32-bit IEEE float.
     *
     * @param wavBytes raw RIFF/WAVE file bytes
     * @return decoded normalized PCM samples
     */
    public static DecodedPcm parseWav(byte @Nullable [] wavBytes) {
        if (wavBytes == null || wavBytes.length < MIN_WAV_BYTES) {
            throw new IllegalArgumentException("WAV too short");
        }
        WavHeader header = parseWavHeader(wavBytes);
        int bytesPerSample = header.bitsPerSample() / 8;
        long bytesPerFrame = (long) header.channels() * bytesPerSample;
        int frames = (int) (header.dataSize() / bytesPerFrame);
        double[][] samples = decodeFrames(wavBytes, header, bytesPerSample, frames);
        return new DecodedPcm(header.sampleRate(), header.channels(), header.bitsPerSample(), samples);
    }

    /**
     * Analyzes a decoded PCM signal into a 5-point {@link AcousticEnvelope} with mono-safety metrics.
     *
     * @param pcm decoded PCM buffer containing at least one frame
     * @return computed 5-point envelope and safety metrics
     */
    public static AcousticEnvelope analyzeEnvelope(DecodedPcm pcm) {
        Objects.requireNonNull(pcm, "pcm");
        int n = pcm.frameCount();
        int ch = pcm.channels();
        if (n == 0 || ch <= 0) {
            throw new IllegalArgumentException("Zero frames");
        }
        double[][] samples = pcm.samples();
        double sr = pcm.sampleRate();
        double[] mono = new double[n];
        double[] stats = foldMonoAndFindPeak(samples, ch, n, mono);
        double peak = stats[0];
        int peakIdx = (int) stats[1];
        double monoDeltaDb = stats[2];

        int[] markers = findEnvelopeMarkers(mono, sr, peak, peakIdx);
        double short150RmsDbfs = computeMaxWindowRmsDbfs(mono, sr);
        double corr = ch >= 2 ? pearson(samples[0], samples[1]) : 1.0;

        return new AcousticEnvelope(
                markers[0] / sr,
                markers[1] / sr,
                peakIdx / sr,
                markers[2] / sr,
                markers[3] / sr,
                short150RmsDbfs,
                toDbfs(peak),
                corr,
                monoDeltaDb);
    }

    /**
     * Computes rate-compensated expected cue start time in seconds for a target visual event timestamp.
     *
     * @param visualEventSec visual event timestamp in seconds
     * @param spec immutable cue specification
     * @return expected cue start timestamp in seconds
     */
    public static double computeExpectedStartSec(double visualEventSec, SfxCueSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (!Double.isFinite(visualEventSec)) {
            throw new IllegalArgumentException("visualEventSec must be finite");
        }
        return visualEventSec - (spec.syncAtSec() / spec.playbackRate()) + spec.firstTransientOffsetSec();
    }

    /**
     * Verifies that an actual cue placement stays within {@code spec.maxDriftMs()} of the expected start time.
     *
     * @param visualEventSec visual event timestamp in seconds
     * @param actualStartSec actual placed cue start timestamp in seconds
     * @param spec immutable cue specification
     * @return verification result with code {@code SYNC_ALIGNMENT_OK} or {@code SYNC_DRIFT_EXCEEDED}
     */
    public static VerificationResult verifyCueAlignment(
            double visualEventSec, double actualStartSec, SfxCueSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (!Double.isFinite(visualEventSec) || !Double.isFinite(actualStartSec)) {
            return new VerificationResult(false, "SYNC_DRIFT_EXCEEDED", "Non-finite timestamp", Double.NaN);
        }
        double driftMs = Math.abs(actualStartSec - computeExpectedStartSec(visualEventSec, spec)) * 1000.0;
        boolean ok = Double.isFinite(driftMs) && driftMs <= spec.maxDriftMs();
        return new VerificationResult(
                ok,
                ok ? "SYNC_ALIGNMENT_OK" : "SYNC_DRIFT_EXCEEDED",
                String.format(Locale.ROOT, "Drift %.2f ms (limit %.2f ms)", driftMs, spec.maxDriftMs()),
                driftMs);
    }

    /**
     * Verifies 5-point envelope ordering, peak ceiling ({@code <= -3.0 dBFS}), and stereo mono-compatibility
     * ({@code r >= 0.0}). Rejects non-finite metrics fail-closed.
     *
     * @param env analyzed acoustic envelope
     * @return verification result
     */
    public static VerificationResult verifyEnvelopeAndSafety(AcousticEnvelope env) {
        Objects.requireNonNull(env, "env");
        if (!env.hasValidOrdering()) {
            return new VerificationResult(false, "ENVELOPE_ORDER_INVALID", "Invalid 5-point ordering", Double.NaN);
        }
        if (!Double.isFinite(env.samplePeakDbfs()) || env.samplePeakDbfs() > MAX_SAMPLE_PEAK_DBFS) {
            return new VerificationResult(
                    false,
                    "PEAK_CEILING_EXCEEDED",
                    String.format(Locale.ROOT, "Peak %.2f > %.2f dBFS", env.samplePeakDbfs(), MAX_SAMPLE_PEAK_DBFS),
                    env.samplePeakDbfs());
        }
        if (!Double.isFinite(env.stereoCorrelation()) || env.stereoCorrelation() < MIN_STEREO_CORRELATION) {
            return new VerificationResult(
                    false,
                    "ANTIPHASE_STEREO_FAIL",
                    String.format(Locale.ROOT, "Stereo r=%.3f < %.1f", env.stereoCorrelation(), MIN_STEREO_CORRELATION),
                    env.stereoCorrelation());
        }
        return new VerificationResult(true, "ENVELOPE_SAFETY_OK", "Envelope & mono-safety OK", env.samplePeakDbfs());
    }

    /**
     * Verifies that any cue whose {@code [onsetSec, bodyEndSec]} overlaps narration receives at least
     * {@code spec.underVoiceoverDb()} attenuation.
     *
     * @param cueStartSec placed cue start time in seconds
     * @param env analyzed cue envelope
     * @param speechStartSec narration interval start in seconds
     * @param speechEndSec narration interval end in seconds
     * @param appliedDuckDb applied ducking gain in dB (negative means attenuation)
     * @param spec immutable cue specification
     * @return verification result
     */
    public static VerificationResult verifySpeechOverlapDucking(
            double cueStartSec,
            AcousticEnvelope env,
            double speechStartSec,
            double speechEndSec,
            double appliedDuckDb,
            SfxCueSpec spec) {
        Objects.requireNonNull(env, "env");
        Objects.requireNonNull(spec, "spec");
        if (!env.hasValidOrdering()) {
            return new VerificationResult(false, "ENVELOPE_ORDER_INVALID", "Invalid 5-point ordering", Double.NaN);
        }
        if (!Double.isFinite(cueStartSec) || !Double.isFinite(speechStartSec)
                || !Double.isFinite(speechEndSec) || !Double.isFinite(appliedDuckDb)
                || speechEndSec < speechStartSec) {
            return new VerificationResult(false, "SPEECH_DUCK_INSUFFICIENT", "Invalid ducking interval", Double.NaN);
        }
        boolean overlaps = (cueStartSec + env.onsetSec()) < speechEndSec
                && (cueStartSec + env.bodyEndSec()) > speechStartSec;
        if (!overlaps) {
            return new VerificationResult(true, "NO_SPEECH_OVERLAP", "No [onset, body_end] overlap", 0.0);
        }
        boolean ok = appliedDuckDb <= spec.underVoiceoverDb();
        return new VerificationResult(
                ok,
                ok ? "SPEECH_DUCK_OK" : "SPEECH_DUCK_INSUFFICIENT",
                String.format(Locale.ROOT, "Duck %.2f dB vs target <= %.2f dB", appliedDuckDb, spec.underVoiceoverDb()),
                appliedDuckDb);
    }

    private static WavHeader parseWavHeader(byte[] b) {
        ByteBuffer buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        if (!"RIFF".equals(ascii(b, 0, 4)) || !"WAVE".equals(ascii(b, 8, 4))) {
            throw new IllegalArgumentException("Invalid RIFF/WAVE header");
        }
        int fmt = -1;
        int ch = -1;
        int sr = -1;
        int blockAlign = -1;
        int bits = -1;
        int dataOff = -1;
        int dataSz = -1;
        long pos = 12L;
        while (pos + 8L <= b.length) {
            int p = (int) pos;
            String id = ascii(b, p, 4);
            int sz = buf.getInt(p + 4);
            long chunkEnd = pos + 8L + sz;
            if (sz < 0 || chunkEnd > b.length) {
                throw new IllegalArgumentException("Truncated chunk: " + id);
            }
            if ("fmt ".equals(id)) {
                if (sz < 16) {
                    throw new IllegalArgumentException("Invalid fmt size: " + sz);
                }
                fmt = Short.toUnsignedInt(buf.getShort(p + 8));
                ch = Short.toUnsignedInt(buf.getShort(p + 10));
                sr = buf.getInt(p + 12);
                blockAlign = Short.toUnsignedInt(buf.getShort(p + 20));
                bits = Short.toUnsignedInt(buf.getShort(p + 22));
            } else if ("data".equals(id)) {
                dataOff = p + 8;
                dataSz = sz;
            }
            pos = chunkEnd + (sz & 1L);
        }
        validateWavFormat(fmt, ch, sr, blockAlign, bits, dataOff);
        return new WavHeader(fmt, ch, sr, blockAlign, bits, dataOff, dataSz);
    }

    private static void validateWavFormat(int fmt, int ch, int sr, int blockAlign, int bits, int dataOff) {
        if (fmt < 0 || dataOff < 0 || ch < 1 || ch > MAX_CHANNELS || sr <= 0) {
            throw new IllegalArgumentException("Invalid WAV chunks");
        }
        boolean supportedPcm = fmt == 1 && (bits == 16 || bits == 24);
        boolean supportedFloat = fmt == 3 && bits == 32;
        if (!supportedPcm && !supportedFloat) {
            throw new IllegalArgumentException("Unsupported encoding: fmt=" + fmt + " bits=" + bits);
        }
        int expectedBlockAlign = ch * (bits / 8);
        if (blockAlign != expectedBlockAlign) {
            throw new IllegalArgumentException(
                    "Invalid WAV blockAlign: " + blockAlign + " (expected " + expectedBlockAlign + ")");
        }
    }

    private static double[][] decodeFrames(byte[] b, WavHeader header, int bps, int frames) {
        ByteBuffer buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        int ch = header.channels();
        int bits = header.bitsPerSample();
        double[][] samples = new double[ch][frames];
        int off = header.dataOffset();
        for (int f = 0; f < frames; f++) {
            for (int c = 0; c < ch; c++, off += bps) {
                samples[c][f] = readNormalizedSample(b, buf, off, bits);
            }
        }
        return samples;
    }

    private static double readNormalizedSample(byte[] b, ByteBuffer buf, int off, int bits) {
        if (bits == 16) {
            return buf.getShort(off) / 32_768.0;
        }
        if (bits == 24) {
            int raw24 = (b[off + 2] << 16) | ((b[off + 1] & 0xFF) << 8) | (b[off] & 0xFF);
            return raw24 / 8_388_608.0;
        }
        float val = buf.getFloat(off);
        if (!Float.isFinite(val)) {
            throw new IllegalArgumentException("Non-finite float32 WAV sample");
        }
        return val;
    }

    private static double[] foldMonoAndFindPeak(double[][] samples, int ch, int n, double[] mono) {
        double peak = 0.0;
        double chEnergy = 0.0;
        double monoEnergy = 0.0;
        int peakIdx = 0;
        for (int i = 0; i < n; i++) {
            double sum = 0.0;
            double frameMax = 0.0;
            for (int c = 0; c < ch; c++) {
                double v = samples[c][i];
                sum += v;
                chEnergy += v * v;
                frameMax = Math.max(frameMax, Math.abs(v));
            }
            mono[i] = sum / ch;
            monoEnergy += mono[i] * mono[i];
            if (frameMax > peak) {
                peak = frameMax;
                peakIdx = i;
            }
        }
        double monoDeltaDb = toDbfs(Math.sqrt(monoEnergy / n)) - toDbfs(Math.sqrt(chEnergy / ((double) n * ch)));
        return new double[] {peak, peakIdx, monoDeltaDb};
    }

    private static int[] findEnvelopeMarkers(double[] mono, double sr, double peak, int peakIdx) {
        int n = mono.length;
        int w5 = Math.max(1, (int) Math.round(sr * 0.005));
        double audTh = Math.pow(10.0, AUDIBLE_DB / 20.0);
        double onTh = Math.max(audTh, peak * Math.pow(10.0, ONSET_REL_DB / 20.0));
        double boTh = Math.max(audTh, peak * Math.pow(10.0, BODY_REL_DB / 20.0));
        double[] env = computeSlidingRms(mono, w5);

        int audS = 0;
        int audE = n - 1;
        int onI = peakIdx;
        boolean foundAud = false;
        boolean foundOn = false;
        for (int i = 0; i < n; i++) {
            if (env[i] >= audTh) {
                if (!foundAud) {
                    audS = i;
                    foundAud = true;
                }
                audE = i;
            }
            if (!foundOn && i <= peakIdx && env[i] >= onTh) {
                onI = i;
                foundOn = true;
            }
        }
        int boI = findLastIndexAtOrAbove(env, peakIdx, boTh);
        audS = Math.min(audS, onI);
        audE = Math.max(audE, boI);
        return new int[] {audS, onI, boI, audE};
    }

    private static double[] computeSlidingRms(double[] mono, int window) {
        int n = mono.length;
        double[] env = new double[n];
        double running = 0.0;
        for (int i = 0; i < n; i++) {
            running += mono[i] * mono[i];
            if (i >= window) {
                running -= mono[i - window] * mono[i - window];
            }
            env[i] = Math.sqrt(Math.max(0.0, running / Math.min(i + 1, window)));
        }
        return env;
    }

    private static int findLastIndexAtOrAbove(double[] env, int minIndex, double threshold) {
        for (int i = env.length - 1; i >= minIndex; i--) {
            if (env[i] >= threshold) {
                return i;
            }
        }
        return minIndex;
    }

    private static double computeMaxWindowRmsDbfs(double[] mono, double sr) {
        int n = mono.length;
        int w150 = Math.min(n, Math.max(1, (int) Math.round(sr * 0.150)));
        double maxEnergy = 0.0;
        double current = 0.0;
        for (int i = 0; i < n; i++) {
            current += mono[i] * mono[i];
            if (i >= w150) {
                current -= mono[i - w150] * mono[i - w150];
            }
            if (i >= w150 - 1 && current > maxEnergy) {
                maxEnergy = current;
            }
        }
        return toDbfs(Math.sqrt(Math.max(0.0, maxEnergy / w150)));
    }

    private static double pearson(double[] left, double[] right) {
        double num = 0.0;
        double dl = 0.0;
        double dr = 0.0;
        int len = Math.min(left.length, right.length);
        for (int i = 0; i < len; i++) {
            num += left[i] * right[i];
            dl += left[i] * left[i];
            dr += right[i] * right[i];
        }
        double denom = Math.sqrt(dl * dr);
        return denom < EPS ? 1.0 : Math.max(-1.0, Math.min(1.0, num / denom));
    }

    private static double toDbfs(double value) {
        return 20.0 * Math.log10(Math.max(value, EPS));
    }

    private static String ascii(byte[] bytes, int offset, int length) {
        return new String(bytes, offset, length, StandardCharsets.US_ASCII);
    }
}
