package com.shaft.gui.internal.visual.motion;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Motion-faithful CSS/WAAPI interaction-to-visual-response activity-curve timing oracle (#8598).
 *
 * <p>Asserts feedback onset latency ({@code <= 80 ms} default), duration/stagger drift
 * ({@code <= 80 ms}), zero mid-curve stall ({@code > 50 ms}), and travel distance accuracy
 * ({@code <= 10%}).</p>
 */
public final class ActivityCurveTimingOracle {
    /** Default maximum allowed onset/duration/stagger drift in milliseconds. */
    public static final double DEFAULT_MAX_TIMING_DRIFT_MS = 80.0d;
    /** Default maximum allowed mid-curve stall gap in milliseconds. */
    public static final double DEFAULT_MAX_STALL_MS = 50.0d;
    /** Default maximum allowed travel-distance relative error (10%). */
    public static final double DEFAULT_MAX_TRAVEL_ERROR_RATIO = 0.10d;

    /**
     * One timestamped animation frame sample along a motion curve.
     *
     * @param timeMs elapsed milliseconds since user interaction
     * @param positionPx element travel position in CSS pixels
     */
    public record CurveSample(double timeMs, double positionPx) {
    }

    /**
     * Expected motion envelope.
     *
     * @param expectedOnsetMs expected start latency
     * @param expectedDurationMs expected active transition duration
     * @param expectedTravelPx expected total travel distance in pixels
     * @param maxTimingDriftMs tolerance for onset and duration drift
     * @param maxStallMs maximum allowable frozen interval mid-curve
     * @param maxTravelErrorRatio maximum relative travel distance error
     */
    public record MotionExpectation(
            double expectedOnsetMs,
            double expectedDurationMs,
            double expectedTravelPx,
            double maxTimingDriftMs,
            double maxStallMs,
            double maxTravelErrorRatio) {
    }

    /**
     * Timing oracle verdict.
     *
     * @param passed {@code true} when all timing and travel bounds pass
     * @param observedOnsetMs detected motion onset time
     * @param observedDurationMs detected active motion duration
     * @param observedTravelPx observed net travel distance
     * @param maxStallMs longest mid-curve stall observed
     * @param violations ordered diagnostic messages
     */
    public record TimingVerdict(
            boolean passed,
            double observedOnsetMs,
            double observedDurationMs,
            double observedTravelPx,
            double maxStallMs,
            List<String> violations) {
        /** Seals violations immutably. */
        public TimingVerdict {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    private ActivityCurveTimingOracle() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Evaluates an ordered sequence of motion curve samples against {@code expectation}.
     * Fails closed on {@code null} samples or non-finite numeric fields.
     *
     * @param samples monotonic time/position samples
     * @param expectation target timing and travel bounds
     * @return structured {@link TimingVerdict}
     */
    public static TimingVerdict evaluate(@Nullable List<CurveSample> samples, @Nullable MotionExpectation expectation) {
        if (samples == null || samples.size() < 2 || expectation == null) {
            return new TimingVerdict(false, 0.0d, 0.0d, 0.0d, 0.0d, List.of("Insufficient curve samples or expectation"));
        }
        String inputError = validateFiniteInputs(samples, expectation);
        if (inputError != null) {
            return new TimingVerdict(false, 0.0d, 0.0d, 0.0d, 0.0d, List.of(inputError));
        }
        double startPos = samples.get(0).positionPx();
        double endPos = samples.get(samples.size() - 1).positionPx();
        double travel = Math.abs(endPos - startPos);
        int firstMoveIdx = findFirstMoveIndex(samples, startPos);
        int lastMoveIdx = findLastMoveIndex(samples, endPos);

        if (firstMoveIdx < 0 || lastMoveIdx < firstMoveIdx) {
            return new TimingVerdict(false, 0.0d, 0.0d, travel, 0.0d, List.of("No motion detected along activity curve"));
        }
        double onsetMs = samples.get(firstMoveIdx).timeMs();
        double durationMs = Math.max(0.0d, samples.get(lastMoveIdx).timeMs() - onsetMs);
        double maxStall = computeMaxMidCurveStall(samples, firstMoveIdx, lastMoveIdx);
        List<String> violations = checkBounds(expectation, onsetMs, durationMs, maxStall, travel);
        return new TimingVerdict(violations.isEmpty(), onsetMs, durationMs, travel, maxStall, List.copyOf(violations));
    }

    private static @Nullable String validateFiniteInputs(List<CurveSample> samples, MotionExpectation exp) {
        if (!Double.isFinite(exp.expectedOnsetMs()) || !Double.isFinite(exp.expectedDurationMs())
                || !Double.isFinite(exp.expectedTravelPx()) || !Double.isFinite(exp.maxTimingDriftMs())
                || !Double.isFinite(exp.maxStallMs()) || !Double.isFinite(exp.maxTravelErrorRatio())) {
            return "Non-finite value in MotionExpectation";
        }
        for (int i = 0; i < samples.size(); i++) {
            CurveSample s = samples.get(i);
            if (s == null || !Double.isFinite(s.timeMs()) || !Double.isFinite(s.positionPx())) {
                return "Null or non-finite curve sample at index " + i;
            }
        }
        return null;
    }

    private static List<String> checkBounds(
            MotionExpectation expectation, double onsetMs, double durationMs, double maxStall, double travel) {
        List<String> violations = new ArrayList<>();
        if (Math.abs(onsetMs - expectation.expectedOnsetMs()) > expectation.maxTimingDriftMs()) {
            violations.add("Motion onset drift: observed=" + onsetMs + "ms, expected=" + expectation.expectedOnsetMs() + "ms");
        }
        if (Math.abs(durationMs - expectation.expectedDurationMs()) > expectation.maxTimingDriftMs()) {
            violations.add("Motion duration drift: observed=" + durationMs + "ms, expected=" + expectation.expectedDurationMs() + "ms");
        }
        if (maxStall > expectation.maxStallMs()) {
            violations.add("Mid-curve stall detected: " + maxStall + "ms > " + expectation.maxStallMs() + "ms");
        }
        if (expectation.expectedTravelPx() > 0.0d) {
            double relErr = Math.abs(travel - expectation.expectedTravelPx()) / expectation.expectedTravelPx();
            if (relErr > expectation.maxTravelErrorRatio()) {
                violations.add("Travel distance error " + relErr + " > " + expectation.maxTravelErrorRatio());
            }
        }
        return violations;
    }

    private static int findFirstMoveIndex(List<CurveSample> samples, double startPos) {
        for (int i = 1; i < samples.size(); i++) {
            if (Math.abs(samples.get(i).positionPx() - startPos) > 1e-3d) {
                return i;
            }
        }
        return -1;
    }

    private static int findLastMoveIndex(List<CurveSample> samples, double endPos) {
        for (int i = samples.size() - 1; i >= 1; i--) {
            if (Math.abs(samples.get(i - 1).positionPx() - endPos) > 1e-3d) {
                return i;
            }
        }
        return -1;
    }

    private static double computeMaxMidCurveStall(List<CurveSample> samples, int startIdx, int endIdx) {
        double maxStall = 0.0d;
        double stallStart = -1.0d;
        for (int i = startIdx + 1; i <= endIdx; i++) {
            boolean moved = Math.abs(samples.get(i).positionPx() - samples.get(i - 1).positionPx()) > 1e-3d;
            if (!moved) {
                if (stallStart < 0.0d) {
                    stallStart = samples.get(i - 1).timeMs();
                }
                maxStall = Math.max(maxStall, samples.get(i).timeMs() - stallStart);
            } else {
                stallStart = -1.0d;
            }
        }
        return maxStall;
    }
}
