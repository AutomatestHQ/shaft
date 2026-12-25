package com.shaft.validation.internal.media;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java 25 validator for torn-paper collage explainer timelines and lip-sync QC.
 * Zero external dependencies. Clean-room implementation (0 upstream lines copied).
 */
public final class CollageExplainerQcValidator {
    /** Maximum allowed opening Beat-1 hook duration in seconds. */
    public static final double DEFAULT_MAX_HOOK_SECONDS = 3.0;
    /** Maximum allowed absolute lip-sync lag in milliseconds. */
    public static final double DEFAULT_MAX_LIP_SYNC_LAG_MS = 120.0;
    private static final double MAX_LAG_SEARCH_MS = 500.0;
    private static final double STD_EPSILON = 1e-12;

    private CollageExplainerQcValidator() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Single timeline beat within a collage explainer plan.
     *
     * @param id unique beat identifier
     * @param mode beat track mode ({@code "A"}, {@code "C"}, {@code "Host"}, etc.)
     * @param durationSeconds positive beat duration in seconds
     * @param cameraMove optional camera motion cue (adjacent repeats are flagged)
     * @param anchorFreeze whether C-roll anchor freeze is enabled for this beat
     */
    public record Beat(
            String id,
            String mode,
            double durationSeconds,
            @Nullable String cameraMove,
            boolean anchorFreeze) {
    }

    /**
     * Structured QC validation result for a collage explainer timeline.
     *
     * @param ok {@code true} when zero violations occurred
     * @param violations immutable list of deterministic violation codes
     * @param estimatedLagMs estimated mouth-vs-audio lip-sync lag in milliseconds
     */
    public record QcResult(boolean ok, List<String> violations, double estimatedLagMs) {
        /** Normalizes the violation list to an immutable copy. */
        public QcResult {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    /**
     * Validates beat hook timing, adjacent camera non-repetition, C-roll anchor-freeze,
     * A-roll beat preservation, frame-hold quantization, and optional lip-sync lag.
     *
     * @param beats ordered list of timeline beats
     * @param sourceARollIds source A-roll beat IDs that must all appear in {@code beats}
     * @param masterFps master timeline frame rate (positive)
     * @param posterizeFps posterized animation frame rate ({@code 1..masterFps})
     * @param mouthMotionSeries optional mouth-motion envelope time series
     * @param audioRmsSeries optional audio RMS envelope time series
     * @param sampleIntervalMs sampling interval in milliseconds for the time series
     * @return structured QC validation outcome
     */
    public static QcResult validate(
            List<Beat> beats,
            List<String> sourceARollIds,
            int masterFps,
            int posterizeFps,
            double @Nullable [] mouthMotionSeries,
            double @Nullable [] audioRmsSeries,
            double sampleIntervalMs) {
        Objects.requireNonNull(beats, "beats");
        Objects.requireNonNull(sourceARollIds, "sourceARollIds");

        List<String> violations = new ArrayList<>();
        if (beats.isEmpty()) {
            violations.add("empty_beats");
            return new QcResult(false, List.copyOf(violations), 0.0);
        }

        validateHookBeat(beats.getFirst(), violations);
        Set<String> seenARoll = validateBeatsAndCollectARoll(beats, violations);
        validateSourceARollPreserved(sourceARollIds, seenARoll, violations);
        validateFrameHoldQuantization(masterFps, posterizeFps, violations);
        double lagMs = validateLipSync(mouthMotionSeries, audioRmsSeries, sampleIntervalMs, violations);

        return new QcResult(violations.isEmpty(), List.copyOf(violations), lagMs);
    }

    /**
     * Estimates mouth-to-audio lag in milliseconds via zero-mean normalized cross-correlation.
     * Positive lag indicates mouth motion trails audio RMS.
     *
     * @param mouth mouth-motion envelope samples
     * @param audio audio RMS envelope samples
     * @param sampleIntervalMs positive sampling interval in milliseconds
     * @return estimated lag in milliseconds, or {@code 0.0} when series are invalid or constant
     */
    public static double estimateNormalizedLagMs(
            double @Nullable [] mouth, double @Nullable [] audio, double sampleIntervalMs) {
        if (mouth == null || audio == null || !isValidSeries(mouth, audio, sampleIntervalMs)) {
            return 0.0;
        }
        double[] m = zeroMeanNormalize(mouth);
        double[] a = zeroMeanNormalize(audio);
        if (m == null || a == null) {
            return 0.0;
        }
        int maxLagSamples = Math.min(mouth.length - 1, (int) Math.ceil(MAX_LAG_SEARCH_MS / sampleIntervalMs));
        return findBestLag(m, a, maxLagSamples) * sampleIntervalMs;
    }

    private static boolean isValidSeries(double[] mouth, double[] audio, double sampleIntervalMs) {
        return mouth.length == audio.length
                && mouth.length >= 3
                && Double.isFinite(sampleIntervalMs)
                && sampleIntervalMs > 0.0
                && allFinite(mouth)
                && allFinite(audio);
    }

    private static int findBestLag(double[] m, double[] a, int maxLagSamples) {
        int bestLag = 0;
        double bestCorr = Double.NEGATIVE_INFINITY;
        for (int lag = -maxLagSamples; lag <= maxLagSamples; lag++) {
            double corr = correlationAtLag(m, a, lag);
            if (corr > bestCorr || (corr == bestCorr && Math.abs(lag) < Math.abs(bestLag))) {
                bestCorr = corr;
                bestLag = lag;
            }
        }
        return bestLag;
    }

    private static void validateHookBeat(@Nullable Beat first, List<String> violations) {
        if (first == null) {
            violations.add("null_beat:0");
            return;
        }
        double dur = first.durationSeconds();
        if (!Double.isFinite(dur) || dur <= 0.0 || dur > DEFAULT_MAX_HOOK_SECONDS) {
            violations.add("beat1_hook_out_of_bounds:" + dur);
        }
    }

    private static Set<String> validateBeatsAndCollectARoll(List<Beat> beats, List<String> violations) {
        String previousCam = null;
        Set<String> seenARoll = new LinkedHashSet<>();
        for (int i = 0; i < beats.size(); i++) {
            Beat beat = beats.get(i);
            if (beat == null) {
                if (i > 0) {
                    violations.add("null_beat:" + i);
                }
                continue;
            }
            if (i > 0) {
                double dur = beat.durationSeconds();
                if (!Double.isFinite(dur) || dur <= 0.0) {
                    violations.add("invalid_beat_duration:" + i);
                }
            }
            previousCam = checkCameraMove(beat, i, previousCam, violations);
            if ("C".equals(beat.mode()) && !beat.anchorFreeze()) {
                violations.add("croll_missing_anchor_freeze:" + i);
            }
            if ("A".equals(beat.mode()) && beat.id() != null) {
                seenARoll.add(beat.id());
            }
        }
        return seenARoll;
    }

    private static @Nullable String checkCameraMove(
            Beat beat, int index, @Nullable String previousCam, List<String> violations) {
        String cam = beat.cameraMove();
        if (cam == null || cam.isBlank()) {
            return previousCam;
        }
        if (cam.equals(previousCam)) {
            violations.add("adjacent_camera_repeat:" + index + ":" + cam);
        }
        return cam;
    }

    private static void validateSourceARollPreserved(
            List<String> sourceARollIds, Set<String> seenARoll, List<String> violations) {
        for (String expected : sourceARollIds) {
            if (!seenARoll.contains(expected)) {
                violations.add("dropped_aroll_beat:" + expected);
            }
        }
    }

    private static void validateFrameHoldQuantization(int masterFps, int posterizeFps, List<String> violations) {
        if (masterFps <= 0 || posterizeFps <= 0 || posterizeFps > masterFps) {
            violations.add("invalid_posterize_fps:" + masterFps + "/" + posterizeFps);
        } else if (masterFps % posterizeFps != 0 && !(masterFps == 30 && posterizeFps == 12)) {
            violations.add("non_integer_frame_hold:" + masterFps + "/" + posterizeFps);
        }
    }

    private static double validateLipSync(
            double @Nullable [] mouth,
            double @Nullable [] audio,
            double sampleIntervalMs,
            List<String> violations) {
        if (mouth == null && audio == null) {
            return 0.0;
        }
        if (mouth == null || audio == null || !isValidSeries(mouth, audio, sampleIntervalMs)) {
            violations.add("invalid_lip_sync_series");
            return 0.0;
        }
        double lagMs = estimateNormalizedLagMs(mouth, audio, sampleIntervalMs);
        if (Math.abs(lagMs) > DEFAULT_MAX_LIP_SYNC_LAG_MS) {
            violations.add("lip_sync_lag_exceeded:" + lagMs);
        }
        return lagMs;
    }

    private static boolean allFinite(double[] values) {
        for (double v : values) {
            if (!Double.isFinite(v)) {
                return false;
            }
        }
        return true;
    }

    private static double correlationAtLag(double[] m, double[] a, int lag) {
        int start = Math.max(0, lag);
        int end = Math.min(m.length, a.length + lag);
        int count = end - start;
        if (count <= 0) {
            return Double.NEGATIVE_INFINITY;
        }
        double sum = 0.0;
        for (int i = start; i < end; i++) {
            sum += m[i] * a[i - lag];
        }
        return sum / count;
    }

    private static double @Nullable [] zeroMeanNormalize(double[] input) {
        double mean = 0.0;
        for (double v : input) {
            mean += v;
        }
        mean /= input.length;

        double variance = 0.0;
        double[] out = new double[input.length];
        for (int i = 0; i < input.length; i++) {
            double delta = input[i] - mean;
            out[i] = delta;
            variance += delta * delta;
        }
        double std = Math.sqrt(variance / input.length);
        if (std <= STD_EPSILON) {
            return null;
        }
        for (int i = 0; i < out.length; i++) {
            out[i] /= std;
        }
        return out;
    }
}
