package com.shaft.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Pure-JDK 17 E2E-to-Remotion product-demo timeline exporter with minimum-jerk
 * quintic cursor interpolation, FPS normalization, peak-readability hold gate,
 * and URL secret redaction. Zero external dependencies.
 */
public final class RemotionProductDemoTimelineExporter {

    private static final int SOURCE_FPS = 30;
    private static final double MIN_HOLD_RATIO = 0.40;
    private static final Pattern USERINFO_PATTERN = Pattern.compile(
            "//[^/@?#\\s]++@"
    );
    private static final Pattern SECRET_PARAM_PATTERN = Pattern.compile(
            "(?i)([?&#;](?:token|access_token|id_token|refresh_token|api_key|apikey|key|secret|client_secret|password|sig|signature|code|x-api-key|session(?:id)?)=)[^&#;]+"
    );
    private static final Pattern BEARER_PATTERN = Pattern.compile(
            "(?i)\\bBearer(?:\\s|%20|\\+)++(?:[A-Za-z0-9\\-._~+/]|%2[BbFf]|%3[Dd])++=*"
    );
    private static final Pattern JWT_PATTERN = Pattern.compile(
            "eyJ[A-Za-z0-9_-]{8,}+\\.[A-Za-z0-9_-]{8,}+\\.[A-Za-z0-9_-]{8,}+"
    );

    public record DemoStepTrace(
            String stepId,
            String url,
            String action,
            double x,
            double y,
            double width,
            double height,
            int startFrame30,
            int durationFrames30
    ) {
        public DemoStepTrace {
            Objects.requireNonNull(stepId, "stepId");
            Objects.requireNonNull(url, "url");
            Objects.requireNonNull(action, "action");
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(width) || !Double.isFinite(height)) {
                throw new IllegalArgumentException("ROI coordinates and dimensions must be finite");
            }
            if (width < 0 || height < 0) {
                throw new IllegalArgumentException("ROI dimensions must be non-negative");
            }
            if (startFrame30 < 0 || durationFrames30 <= 0) {
                throw new IllegalArgumentException("Frame timings must be valid");
            }
        }

        /** Returns the horizontal center coordinate of this ROI box. */
        public double centerX() {
            return x + (width / 2.0);
        }

        /** Returns the vertical center coordinate of this ROI box. */
        public double centerY() {
            return y + (height / 2.0);
        }
    }

    public record CursorWaypoint(int frame, double x, double y, double ease) {
        public CursorWaypoint {
            if (frame < 0) {
                throw new IllegalArgumentException("frame must be >= 0");
            }
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(ease)) {
                throw new IllegalArgumentException("Waypoint values must be finite");
            }
        }
    }

    public record SequenceBeat(
            String stepId,
            String action,
            String sanitizedUrl,
            int fromFrame,
            int durationFrames,
            int holdFrames,
            List<CursorWaypoint> waypoints
    ) {
        public SequenceBeat {
            Objects.requireNonNull(stepId, "stepId");
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(sanitizedUrl, "sanitizedUrl");
            waypoints = List.copyOf(Objects.requireNonNull(waypoints, "waypoints"));
        }
    }

    public record TimelineExportResult(
            int compositionFps,
            int totalFrames,
            int minRequiredHoldFrames,
            List<SequenceBeat> beats
    ) {
        public TimelineExportResult {
            beats = List.copyOf(Objects.requireNonNull(beats, "beats"));
        }
    }

    /** Exports 30 fps E2E step traces into a normalized Remotion timeline with hold and cursor gates. */
    public TimelineExportResult export(List<DemoStepTrace> traces, int compositionFps) {
        Objects.requireNonNull(traces, "traces");
        if (compositionFps < 15 || compositionFps > 120) {
            throw new IllegalArgumentException("compositionFps must be in [15, 120]");
        }
        int minHoldFrames = (int) Math.round(MIN_HOLD_RATIO * compositionFps);
        List<SequenceBeat> beats = new ArrayList<>(traces.size());
        int maxEnd = 0;

        for (int i = 0; i < traces.size(); i++) {
            DemoStepTrace current = traces.get(i);
            int fromFrame = scaleFrame(current.startFrame30(), compositionFps);
            int scaledDuration = Math.max(1, scaleFrame(current.durationFrames30(), compositionFps));
            if (scaledDuration < minHoldFrames) {
                throw new IllegalArgumentException(
                        "Step " + current.stepId() + " duration " + scaledDuration
                                + " < min peak-readability hold " + minHoldFrames + " frames at " + compositionFps + " fps"
                );
            }
            int holdFrames = Math.max(minHoldFrames, scaledDuration / 2);
            int moveFrames = scaledDuration - holdFrames;

            double startX = i == 0 ? current.centerX() : traces.get(i - 1).centerX();
            double startY = i == 0 ? current.centerY() : traces.get(i - 1).centerY();
            List<CursorWaypoint> waypoints = interpolateQuintic(
                    fromFrame, moveFrames, startX, startY, current.centerX(), current.centerY()
            );

            beats.add(new SequenceBeat(
                    current.stepId(),
                    current.action(),
                    sanitizeUrl(current.url()),
                    fromFrame,
                    scaledDuration,
                    holdFrames,
                    waypoints
            ));
            maxEnd = Math.max(maxEnd, Math.addExact(fromFrame, scaledDuration));
        }

        return new TimelineExportResult(compositionFps, maxEnd, minHoldFrames, beats);
    }

    /** Evaluates the clamped minimum-jerk quintic ease curve on {@code [0, 1]}. */
    public static double quinticEase(double t) {
        if (!Double.isFinite(t)) {
            throw new IllegalArgumentException("t must be finite");
        }
        double c = Math.max(0.0, Math.min(1.0, t));
        double c3 = c * c * c;
        return c3 * (10.0 + c * (-15.0 + 6.0 * c));
    }

    /** Scales a 30 fps frame index to {@code compositionFps} with exact overflow checking. */
    public static int scaleFrame(int frameAt30Fps, int compositionFps) {
        return Math.toIntExact(Math.round(frameAt30Fps * ((double) compositionFps / SOURCE_FPS)));
    }

    /** Redacts URL userinfo, secret query/fragment parameters, Bearer tokens, and compact JWTs. */
    public static String sanitizeUrl(String rawUrl) {
        Objects.requireNonNull(rawUrl, "rawUrl");
        String s = USERINFO_PATTERN.matcher(rawUrl).replaceAll("//[REDACTED]@");
        s = SECRET_PARAM_PATTERN.matcher(s).replaceAll("$1[REDACTED]");
        s = BEARER_PATTERN.matcher(s).replaceAll("Bearer [REDACTED]");
        s = JWT_PATTERN.matcher(s).replaceAll("[REDACTED_JWT]");
        return s;
    }

    private static List<CursorWaypoint> interpolateQuintic(
            int startFrame,
            int moveFrames,
            double x0,
            double y0,
            double x1,
            double y1
    ) {
        if (moveFrames == 0) {
            return List.of(new CursorWaypoint(startFrame, x1, y1, 1.0));
        }
        List<CursorWaypoint> points = new ArrayList<>(moveFrames + 1);
        for (int step = 0; step <= moveFrames; step++) {
            double t = (double) step / moveFrames;
            double e = quinticEase(t);
            points.add(new CursorWaypoint(startFrame + step, x0 + (x1 - x0) * e, y0 + (y1 - y0) * e, e));
        }
        return points;
    }
}
