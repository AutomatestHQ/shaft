package com.shaft.mcp.visual;

import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 acceptance oracle for the 60.000 Hz 3DGS avatar (Wave FGS, ADR-FGS-001..006).
 *
 * <p>Enforces the five biomechanical acceptance invariants alongside the 23-target commercial SPDX
 * firewall gate:
 * <ol>
 *   <li>Zero looped video frames ({@code loopedVideoFrames == 0}).</li>
 *   <li>Rigid SO(3) skull width drift strictly below 0.25% at Z0 = 0.650 m (non-negative finite value).</li>
 *   <li>Zero {@code eyeWide} activation ({@code eyeWide == 0.0}), paired with MediaPipe {@code eyeSquint}
 *       blink masking and cornea specular suppression (65/15/140 ms).</li>
 *   <li>{@code -0.96x} VOR world gaze error strictly below 0.50 degrees (non-negative finite value).</li>
 *   <li>Integrated loudness within {@code -14.0 +/- 0.2 LUFS} and constant {@code 60/1} CFR frame-rate
 *       fraction (paired with 12-panel Pixar FACS Calisthenics).</li>
 * </ol>
 *
 * <p>All floating-point checks fail closed on {@code NaN}, infinities, and negative drift/error values.
 */
public final class FlameGsplatAvatarAcceptanceOracle {

    /** Exclusive upper bound on rigid SO(3) skull width drift percentage at Z0 = 0.650 m. */
    public static final double MAX_SKULL_WIDTH_DRIFT_PCT = 0.25;

    /** Exclusive upper bound on {@code -0.96x} VOR world gaze error in degrees. */
    public static final double MAX_VOR_GAZE_ERROR_DEG = 0.50;

    /** Target integrated loudness in LUFS for the rendered avatar stream. */
    public static final double TARGET_INTEGRATED_LUFS = -14.0;

    /** Inclusive tolerance around {@link #TARGET_INTEGRATED_LUFS} in LUFS. */
    public static final double LUFS_TOLERANCE = 0.2;

    /** Required constant frame-rate fraction string for 60.000 Hz CFR output. */
    public static final String REQUIRED_FRAME_RATE_FRACTION = "60/1";

    private FlameGsplatAvatarAcceptanceOracle() {
    }

    /**
     * Evaluates whether a rendered 3DGS avatar candidate satisfies all five biomechanical
     * invariants and the commercial SPDX firewall gate.
     *
     * @param loopedVideoFrames count of looped video frames; must be {@code 0}
     * @param skullWidthDriftPct rigid SO(3) skull width drift percentage; must be finite, {@code >= 0.0},
     *     and strictly below {@link #MAX_SKULL_WIDTH_DRIFT_PCT}
     * @param eyeWide {@code eyeWide} blendshape activation; must be finite and equal to {@code 0.0}
     * @param vorGazeErrorDeg {@code -0.96x} VOR world gaze error in degrees; must be finite, {@code >= 0.0},
     *     and strictly below {@link #MAX_VOR_GAZE_ERROR_DEG}
     * @param integratedLufs measured integrated loudness in LUFS; must be finite and within
     *     {@link #LUFS_TOLERANCE} of {@link #TARGET_INTEGRATED_LUFS}
     * @param frameRateFraction rational frame-rate string; must equal {@link #REQUIRED_FRAME_RATE_FRACTION},
     *     may be {@code null}
     * @param spdxFirewallPassed {@code true} when the 23-target commercial SPDX firewall passed
     * @return {@code true} if every invariant and the SPDX firewall gate pass; {@code false} otherwise
     */
    public static boolean accepts(
            int loopedVideoFrames,
            double skullWidthDriftPct,
            double eyeWide,
            double vorGazeErrorDeg,
            double integratedLufs,
            @Nullable String frameRateFraction,
            boolean spdxFirewallPassed) {
        return spdxFirewallPassed
                && loopedVideoFrames == 0
                && Double.isFinite(skullWidthDriftPct)
                && skullWidthDriftPct >= 0.0
                && skullWidthDriftPct < MAX_SKULL_WIDTH_DRIFT_PCT
                && Double.isFinite(eyeWide)
                && eyeWide == 0.0
                && Double.isFinite(vorGazeErrorDeg)
                && vorGazeErrorDeg >= 0.0
                && vorGazeErrorDeg < MAX_VOR_GAZE_ERROR_DEG
                && Double.isFinite(integratedLufs)
                && Math.abs(integratedLufs - TARGET_INTEGRATED_LUFS) <= LUFS_TOLERANCE
                && REQUIRED_FRAME_RATE_FRACTION.equals(frameRateFraction);
    }
}
