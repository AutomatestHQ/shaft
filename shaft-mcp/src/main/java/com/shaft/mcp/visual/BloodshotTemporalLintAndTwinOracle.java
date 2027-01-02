package com.shaft.mcp.visual;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java clean-room SHAFT MCP oracle auditing 4-frame temporal motion/layout lint,
 * WCAG 2.2 AA contrast, bilingual EN/AR bilabial closure, and semantic API-diff compatibility.
 */
public final class BloodshotTemporalLintAndTwinOracle {

    /** Euclidean per-frame jump threshold in points classified as {@code TELEPORT}. */
    public static final double TELEPORT_THRESHOLD_PT = 300.0;

    /** Instantaneous velocity threshold in points/second classified as {@code SNAP}. */
    public static final double SNAP_SPEED_PT_PER_SEC = 2800.0;

    private static final double SAFE_MIN_X = 72.0;
    private static final double SAFE_MAX_X = 1008.0;
    private static final double SAFE_MIN_Y = 180.0;
    private static final double SAFE_MAX_Y = 1500.0;
    private static final double LARGE_FONT_PT = 24.0;
    private static final double LARGE_TEXT_MIN_CONTRAST = 3.0;
    private static final double NORMAL_TEXT_MIN_CONTRAST = 4.5;

    private BloodshotTemporalLintAndTwinOracle() {
    }

    /**
     * Bounding-box and typography sample observed for a single element in one frame.
     *
     * @param id element identifier (non-null)
     * @param x left edge coordinate in points
     * @param y top edge coordinate in points
     * @param w element width in points (must be finite and positive)
     * @param h element height in points (must be finite and positive)
     * @param contrastRatio measured WCAG 2.2 contrast ratio
     * @param fontPt rendered font size in points
     */
    public record RectSample(
            String id,
            double x,
            double y,
            double w,
            double h,
            double contrastRatio,
            double fontPt) {

        /** Validates that {@code id} is non-null. */
        public RectSample {
            Objects.requireNonNull(id, "id");
        }
    }

    /**
     * Evaluates a consecutive pair of frames for invalid geometry, safe-zone clipping,
     * WCAG 2.2 AA contrast violations, pairwise overlaps, and teleport/snap motion jumps.
     *
     * @param prevFrame samples from the previous frame (non-null)
     * @param currFrame samples from the current frame (non-null)
     * @param fps frame rate in frames per second (must be finite and positive)
     * @return sorted immutable list of finding tokens
     */
    public static List<String> evaluateFramePair(
            List<RectSample> prevFrame,
            List<RectSample> currFrame,
            double fps) {
        Objects.requireNonNull(prevFrame, "prevFrame");
        Objects.requireNonNull(currFrame, "currFrame");
        if (!Double.isFinite(fps) || fps <= 0.0) {
            throw new IllegalArgumentException("fps must be positive finite");
        }
        List<String> findings = new ArrayList<>();
        for (int i = 0; i < currFrame.size(); i++) {
            evaluateSingleRect(i, prevFrame, currFrame, fps, findings);
        }
        Collections.sort(findings);
        return List.copyOf(findings);
    }

    private static void evaluateSingleRect(
            int index,
            List<RectSample> prevFrame,
            List<RectSample> currFrame,
            double fps,
            List<String> findings) {
        RectSample current = currFrame.get(index);
        if (hasInvalidGeometry(current)) {
            findings.add("INVALID_GEOMETRY:" + current.id());
            return;
        }
        if (violatesSafeZone(current)) {
            findings.add("SAFE_ZONE_CUT:" + current.id());
        }
        double minContrast = current.fontPt() >= LARGE_FONT_PT
                ? LARGE_TEXT_MIN_CONTRAST
                : NORMAL_TEXT_MIN_CONTRAST;
        if (!Double.isFinite(current.contrastRatio()) || current.contrastRatio() < minContrast) {
            findings.add("CONTRAST_LOW:" + current.id());
        }
        checkOverlaps(index, current, currFrame, findings);
        checkMotion(current, prevFrame, fps, findings);
    }

    private static boolean hasInvalidGeometry(RectSample sample) {
        return !Double.isFinite(sample.x())
                || !Double.isFinite(sample.y())
                || !Double.isFinite(sample.w())
                || !Double.isFinite(sample.h())
                || sample.w() <= 0.0
                || sample.h() <= 0.0;
    }

    private static boolean violatesSafeZone(RectSample sample) {
        return sample.x() < SAFE_MIN_X
                || (sample.x() + sample.w()) > SAFE_MAX_X
                || sample.y() < SAFE_MIN_Y
                || (sample.y() + sample.h()) > SAFE_MAX_Y;
    }

    private static void checkOverlaps(
            int index,
            RectSample current,
            List<RectSample> currFrame,
            List<String> findings) {
        for (int j = index + 1; j < currFrame.size(); j++) {
            RectSample other = currFrame.get(j);
            if (!hasInvalidGeometry(other) && !isSeparated(current, other)) {
                findings.add("OVERLAP:" + current.id() + "+" + other.id());
            }
        }
    }

    private static boolean isSeparated(RectSample a, RectSample b) {
        return (a.x() + a.w() <= b.x())
                || (b.x() + b.w() <= a.x())
                || (a.y() + a.h() <= b.y())
                || (b.y() + b.h() <= a.y());
    }

    private static void checkMotion(
            RectSample current,
            List<RectSample> prevFrame,
            double fps,
            List<String> findings) {
        for (RectSample previous : prevFrame) {
            if (previous.id().equals(current.id())) {
                double dist = Math.hypot(current.x() - previous.x(), current.y() - previous.y());
                if (dist >= TELEPORT_THRESHOLD_PT) {
                    findings.add("TELEPORT:" + current.id());
                } else if ((dist * fps) >= SNAP_SPEED_PT_PER_SEC) {
                    findings.add("SNAP:" + current.id());
                }
            }
        }
    }

    /**
     * Verifies that observed bilabial lip closures cover all English and Arabic/Persian
     * bilabial consonants ({@code m}, {@code b}, {@code p}, {@code م}, {@code ب}, {@code پ}) in the transcript.
     *
     * @param transcript spoken transcript text (non-null)
     * @param observedMmClosures count of observed bilabial closure events
     * @return {@code true} when observed closures meet or exceed required count
     */
    public static boolean verifyBilingualBilabialClosure(String transcript, int observedMmClosures) {
        Objects.requireNonNull(transcript, "transcript");
        int required = 0;
        String lower = transcript.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            if (isBilabial(lower.charAt(i))) {
                required++;
            }
        }
        return observedMmClosures >= required;
    }

    private static boolean isBilabial(char ch) {
        return ch == 'm'
                || ch == 'b'
                || ch == 'p'
                || ch == '\u0645'
                || ch == '\u0628'
                || ch == '\u067e';
    }

    /**
     * Checks backward semantic compatibility between baseline and candidate API signature maps.
     * Every symbol in {@code baseline} must exist in {@code candidate} with an identical signature.
     *
     * @param baseline reference API symbol-to-signature map (non-null)
     * @param candidate candidate API symbol-to-signature map (non-null)
     * @return {@code true} when all baseline entries match verbatim in {@code candidate}
     */
    public static boolean isSemanticApiCompatible(Map<String, String> baseline, Map<String, String> candidate) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        for (Map.Entry<String, String> entry : baseline.entrySet()) {
            if (!Objects.equals(entry.getValue(), candidate.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }
}
