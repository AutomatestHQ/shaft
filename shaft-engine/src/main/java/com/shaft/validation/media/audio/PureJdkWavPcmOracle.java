package com.shaft.validation.media.audio;

import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-JDK {@link ByteBuffer} RIFF/WAV PCM audio integrity oracle supporting 16-bit PCM,
 * 24-bit PCM, and 32-bit IEEE float WAV streams (#8603, {@code +0} Maven deps).
 *
 * <p>Asserts exact sample rate (for example {@code 48,000 Hz} catching silent downsampling),
 * channel count, bit depth, duration bounds, peak clipping ({@code |sample| >= 0.999} /
 * {@code < -0.1 dBFS}), and interior or full-clip digital silence holes ({@code RMS < -65 dBFS}).</p>
 */
public final class PureJdkWavPcmOracle {
    /** Canonical broadcast/studio sample rate (48 kHz). */
    public static final int SAMPLE_RATE_48KHZ = 48_000;
    /** Clipping amplitude threshold ({@code ~ -0.0087 dBFS}). */
    public static final double CLIP_THRESHOLD = 0.999d;
    /** Digital silence RMS threshold ({@code -65 dBFS}). */
    public static final double SILENCE_DBFS_THRESHOLD = -65.0d;
    private static final double MIN_PEAK_HEADROOM_DBFS = -0.1d;
    private static final int MAX_PCM_FRAMES = 48_000 * 600;

    /**
     * Parsed WAV header and signal statistics.
     *
     * @param audioFormat WAV format tag ({@code 1} PCM, {@code 3} IEEE float)
     * @param channels channel count
     * @param sampleRateHz sample rate in Hz
     * @param bitsPerSample bits per sample (16, 24, or 32)
     * @param durationMs total audio duration in milliseconds
     * @param peakAmplitude peak absolute normalized amplitude in {@code [0.0, 1.0+]}
     * @param peakDbfs peak level in dBFS
     * @param maxClippedRun longest consecutive run of samples with {@code |sample| >= 0.999}
     * @param maxInteriorSilenceHoleMs longest interior (or full-clip) silence hole ({@code RMS < -65 dBFS}) in ms
     */
    public record WavMetrics(
            int audioFormat,
            int channels,
            int sampleRateHz,
            int bitsPerSample,
            double durationMs,
            double peakAmplitude,
            double peakDbfs,
            int maxClippedRun,
            double maxInteriorSilenceHoleMs) {
    }

    /**
     * Validation verdict with concrete violations.
     *
     * @param passed {@code true} when all audio assertions passed
     * @param metrics parsed metrics, or {@code null} on malformed container
     * @param violations ordered violation messages
     */
    public record WavVerdict(boolean passed, @Nullable WavMetrics metrics, List<String> violations) {
        /** Seals violations immutably. */
        public WavVerdict {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    private record ParsedHeader(
            int fmtTag, int channels, int sampleRate, int bitsPerSample, int dataOffset, int dataSize) {
    }

    private PureJdkWavPcmOracle() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Parses a RIFF/WAV byte array and computes sample rate, peak clipping, and silence metrics.
     *
     * @param wavBytes raw RIFF/WAV bytes
     * @return parsed {@link WavMetrics}
     * @throws IllegalArgumentException if the WAV container is truncated, malformed, or unsupported
     */
    public static WavMetrics inspect(byte[] wavBytes) {
        ParsedHeader header = parseHeader(wavBytes);
        double[] mono = decodeToMonoNormalized(
                wavBytes, header.dataOffset(), header.dataSize(),
                header.fmtTag(), header.channels(), header.bitsPerSample());
        return computeMetrics(
                header.fmtTag(), header.channels(), header.sampleRate(), header.bitsPerSample(), mono);
    }

    private static ParsedHeader parseHeader(byte[] wavBytes) {
        if (wavBytes == null || wavBytes.length < 44) {
            throw new IllegalArgumentException("WAV payload truncated (< 44 bytes)");
        }
        ByteBuffer buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN);
        if (!"RIFF".equals(readTag(buf, 0)) || !"WAVE".equals(readTag(buf, 8))) {
            throw new IllegalArgumentException("Invalid RIFF/WAVE header");
        }
        int fmtTag = -1;
        int channels = 0;
        int sampleRate = 0;
        int bitsPerSample = 0;
        int dataOffset = -1;
        int dataSize = 0;

        long pos = 12L;
        while (pos + 8L <= wavBytes.length) {
            int p = (int) pos;
            String chunkId = readTag(buf, p);
            int chunkSize = buf.getInt(p + 4);
            long bodyStart = pos + 8L;
            long remaining = wavBytes.length - bodyStart;
            if (chunkSize < 0 || chunkSize > remaining) {
                throw new IllegalArgumentException("Truncated or overflowing WAV chunk: " + chunkId);
            }
            if ("fmt ".equals(chunkId) && chunkSize >= 16) {
                int body = (int) bodyStart;
                fmtTag = Short.toUnsignedInt(buf.getShort(body));
                channels = Short.toUnsignedInt(buf.getShort(body + 2));
                sampleRate = buf.getInt(body + 4);
                bitsPerSample = Short.toUnsignedInt(buf.getShort(body + 14));
            } else if ("data".equals(chunkId)) {
                dataOffset = (int) bodyStart;
                dataSize = chunkSize;
            }
            pos = bodyStart + (long) chunkSize + (chunkSize & 1L);
        }
        validateFormat(fmtTag, channels, sampleRate, bitsPerSample, dataOffset);
        return new ParsedHeader(fmtTag, channels, sampleRate, bitsPerSample, dataOffset, dataSize);
    }

    /**
     * Inspects WAV bytes and evaluates against expected sample rate, channels, duration, clipping,
     * and interior silence hole budgets.
     *
     * @param wavBytes raw WAV bytes
     * @param expectedSampleRateHz required exact sample rate (for example {@code 48_000})
     * @param expectedChannels required channel count ({@code > 0})
     * @param minDurationMs minimum duration in ms
     * @param maxClippedSamples maximum allowed consecutive clipped samples
     * @param maxInteriorSilenceMs maximum allowed interior silence hole in ms
     * @return structured {@link WavVerdict}
     */
    public static WavVerdict evaluate(
            byte[] wavBytes,
            int expectedSampleRateHz,
            int expectedChannels,
            double minDurationMs,
            int maxClippedSamples,
            double maxInteriorSilenceMs) {
        WavMetrics m;
        try {
            m = inspect(wavBytes);
        } catch (IllegalArgumentException ex) {
            return new WavVerdict(false, null, List.of("Malformed WAV: " + ex.getMessage()));
        }
        List<String> violations = new ArrayList<>();
        if (m.sampleRateHz() != expectedSampleRateHz) {
            violations.add("Sample rate mismatch: " + m.sampleRateHz() + " Hz != " + expectedSampleRateHz + " Hz");
        }
        if (m.channels() != expectedChannels) {
            violations.add("Channel count mismatch: " + m.channels() + " != " + expectedChannels);
        }
        if (m.durationMs() < minDurationMs) {
            violations.add("Duration too short: " + m.durationMs() + "ms < " + minDurationMs + "ms");
        }
        if (m.maxClippedRun() > maxClippedSamples || m.peakDbfs() >= MIN_PEAK_HEADROOM_DBFS) {
            violations.add("Digital clipping detected: peak=" + m.peakDbfs() + " dBFS, run=" + m.maxClippedRun());
        }
        if (m.maxInteriorSilenceHoleMs() > maxInteriorSilenceMs) {
            violations.add("Interior silence hole " + m.maxInteriorSilenceHoleMs()
                    + "ms > " + maxInteriorSilenceMs + "ms");
        }
        return new WavVerdict(violations.isEmpty(), m, violations);
    }

    private static void validateFormat(int fmtTag, int channels, int sampleRate, int bits, int dataOffset) {
        if ((fmtTag != 1 && fmtTag != 3) || channels <= 0 || sampleRate <= 0 || dataOffset < 0) {
            throw new IllegalArgumentException("Unsupported or incomplete WAV format/data chunks");
        }
        if (fmtTag == 1 && bits != 16 && bits != 24) {
            throw new IllegalArgumentException("Unsupported PCM bit depth: " + bits);
        }
        if (fmtTag == 3 && bits != 32) {
            throw new IllegalArgumentException("Unsupported IEEE float bit depth: " + bits);
        }
    }

    private static double[] decodeToMonoNormalized(
            byte[] data, int offset, int size, int fmtTag, int channels, int bits) {
        int bytesPerSample = bits / 8;
        long frameBytes = (long) bytesPerSample * channels;
        if (frameBytes <= 0L || frameBytes > size) {
            return new double[0];
        }
        long frameCount = size / frameBytes;
        if (frameCount > MAX_PCM_FRAMES) {
            throw new IllegalArgumentException("WAV frame count exceeds safe cap: " + frameCount);
        }
        int frames = (int) frameCount;
        double[] mono = new double[frames];
        ByteBuffer buf = ByteBuffer.wrap(data, offset, (int) (frames * frameBytes)).order(ByteOrder.LITTLE_ENDIAN);
        for (int f = 0; f < frames; f++) {
            double peakFrame = 0.0d;
            for (int c = 0; c < channels; c++) {
                double s = readSample(buf, fmtTag, bits);
                if (!Double.isFinite(s)) {
                    throw new IllegalArgumentException("Non-finite float32 PCM sample at frame " + f);
                }
                if (Math.abs(s) > Math.abs(peakFrame)) {
                    peakFrame = s;
                }
            }
            mono[f] = peakFrame;
        }
        return mono;
    }

    private static double readSample(ByteBuffer buf, int fmtTag, int bits) {
        if (fmtTag == 3) {
            return buf.getFloat();
        }
        if (bits == 16) {
            return buf.getShort() / 32768.0d;
        }
        int b0 = Byte.toUnsignedInt(buf.get());
        int b1 = Byte.toUnsignedInt(buf.get());
        int b2 = buf.get();
        int val = (b2 << 16) | (b1 << 8) | b0;
        return val / 8388608.0d;
    }

    private static WavMetrics computeMetrics(
            int fmtTag, int channels, int sampleRate, int bits, double[] mono) {
        double durationMs = (mono.length * 1000.0d) / sampleRate;
        double peak = 0.0d;
        int maxClipRun = 0;
        int currentClipRun = 0;
        for (double s : mono) {
            double abs = Math.abs(s);
            peak = Math.max(peak, abs);
            if (abs >= CLIP_THRESHOLD) {
                currentClipRun++;
                maxClipRun = Math.max(maxClipRun, currentClipRun);
            } else {
                currentClipRun = 0;
            }
        }
        double peakDbfs = peak <= 1e-12d ? -120.0d : 20.0d * Math.log10(peak);
        double maxHoleMs = peakDbfs < SILENCE_DBFS_THRESHOLD
                ? durationMs : computeMaxInteriorSilenceHoleMs(mono, sampleRate, durationMs);
        return new WavMetrics(fmtTag, channels, sampleRate, bits, durationMs, peak, peakDbfs, maxClipRun, maxHoleMs);
    }

    private static double computeMaxInteriorSilenceHoleMs(double[] mono, int sampleRate, double durationMs) {
        int winSamples = Math.max(1, sampleRate / 100);
        int windows = mono.length / winSamples;
        if (windows < 3) {
            return 0.0d;
        }
        boolean[] silent = markSilentWindows(mono, winSamples, windows);
        int maxRun = longestInteriorSilentRun(silent);
        if (maxRun < 0) {
            return durationMs;
        }
        return (maxRun * (double) winSamples * 1000.0d) / sampleRate;
    }

    private static boolean[] markSilentWindows(double[] mono, int winSamples, int windows) {
        boolean[] silent = new boolean[windows];
        for (int w = 0; w < windows; w++) {
            double sumSq = 0.0d;
            int base = w * winSamples;
            for (int i = 0; i < winSamples; i++) {
                double v = mono[base + i];
                sumSq += v * v;
            }
            double rms = Math.sqrt(sumSq / winSamples);
            double dbfs = rms <= 1e-12d ? -120.0d : 20.0d * Math.log10(rms);
            silent[w] = dbfs < SILENCE_DBFS_THRESHOLD;
        }
        return silent;
    }

    private static int longestInteriorSilentRun(boolean[] silent) {
        int firstActive = -1;
        int lastActive = -1;
        for (int w = 0; w < silent.length; w++) {
            if (!silent[w]) {
                if (firstActive < 0) {
                    firstActive = w;
                }
                lastActive = w;
            }
        }
        if (firstActive < 0) {
            return -1;
        }
        if (lastActive <= firstActive) {
            return 0;
        }
        int run = 0;
        int maxRun = 0;
        for (int w = firstActive + 1; w < lastActive; w++) {
            run = silent[w] ? run + 1 : 0;
            maxRun = Math.max(maxRun, run);
        }
        return maxRun;
    }

    private static String readTag(ByteBuffer buf, int offset) {
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            bytes[i] = buf.get(offset + i);
        }
        return new String(bytes, StandardCharsets.US_ASCII);
    }
}
