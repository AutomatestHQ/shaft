package com.shaft.mcp.vr;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Clean-room Wave CVX SHAFT Engine Mobile &amp; VR Automated Test Oracles.
 *
 * <p>Provenance: clean-room implementation (0 copied lines, +0 Maven dependencies),
 * modeled on ISO/IEC/IEEE 29119 state-transition testing, Khronos OpenXR-CTS 1.1.65.0
 * (Apache-2.0) stereo/sRGB layer checks, and W3C WCAG 2.3.1 / ITU-R BT.1702 flash safety.
 */
public final class VrNavigationStereoAndCrashOracle {

    /** Schema identifier for this oracle suite. */
    public static final String ORACLE_SCHEMA = "shaft-vr-nav-stereo-crash-oracle/v1";
    /** Maximum permitted horizontal binocular disparity in degrees. */
    public static final double MAX_STEREO_DISPARITY_DEG = 1.5d;
    /** Maximum permitted WCAG 2.3.1 flash rate in flashes per second. */
    public static final double MAX_FLASHES_PER_SECOND = 3.0d;
    /** Minimum ITU-R BT.1702 luminance delta threshold in cd/m^2. */
    public static final double ITU_FLASH_DELTA_NITS = 20.0d;
    /** ITU-R BT.1702 darker-state luminance ceiling in cd/m^2. */
    public static final double ITU_DARK_CEILING_NITS = 160.0d;
    /** Back-gesture deduplication window in milliseconds. */
    public static final long BACK_DEDUP_MS = 180L;
    /** Double-swipe exit confirmation toast window in milliseconds. */
    public static final long EXIT_TOAST_WINDOW_MS = 2_200L;

    /**
     * Stereo HUD/toast rendering observation evaluated across both eye viewports.
     *
     * @param renderedInLeftEye {@code true} when rendered in the left-eye viewport
     * @param renderedInRightEye {@code true} when rendered in the right-eye viewport
     * @param monoSeptumCrossingViewPresent {@code true} when a mono OS toast crosses the septum
     * @param horizontalDisparityDeg observed horizontal disparity in degrees
     * @param srgbFramebufferEnabled {@code true} when {@code GL_FRAMEBUFFER_SRGB} is enabled
     * @param hitTargetDp interactive hit-target edge size in dp
     */
    public record StereoToastObservation(
            boolean renderedInLeftEye,
            boolean renderedInRightEye,
            boolean monoSeptumCrossingViewPresent,
            double horizontalDisparityDeg,
            boolean srgbFramebufferEnabled,
            double hitTargetDp
    ) {
    }

    /**
     * Single transition step in a predictive-back navigation journey.
     *
     * @param beforeScreen screen identifier prior to back gesture
     * @param afterScreen screen identifier following back gesture
     * @param floatingToastVisible {@code true} when the floating exit toast is displayed
     * @param activityFinished {@code true} when the host activity exited
     * @param elapsedDeltaMs elapsed time in milliseconds since the preceding gesture
     */
    public record BackJourneyStep(
            String beforeScreen,
            String afterScreen,
            boolean floatingToastVisible,
            boolean activityFinished,
            long elapsedDeltaMs
    ) {
    }

    /**
     * Immutable oracle verdict carrying machine-readable failure codes.
     *
     * @param passed {@code true} when zero failures were detected
     * @param oracleName identifier of the oracle producing this verdict
     * @param failures immutable list of failure codes
     */
    public record OracleVerdict(
            boolean passed,
            String oracleName,
            List<String> failures
    ) {
        /**
         * Creates an immutable oracle verdict defending against external list mutation.
         *
         * @param passed {@code true} when zero failures were detected
         * @param oracleName identifier of the oracle producing this verdict
         * @param failures list of failure codes (defensively copied)
         */
        public OracleVerdict {
            Objects.requireNonNull(oracleName, "oracleName");
            failures = List.copyOf(failures);
        }
    }

    private VrNavigationStereoAndCrashOracle() {
    }

    /**
     * Asserts that VR floating toasts/HUDs render symmetrically across L/R eye viewports without
     * crossing the stereo septum, double-gamma distortion, or excessive binocular disparity.
     *
     * @param obs stereo HUD/toast observation
     * @return immutable oracle verdict
     */
    public static OracleVerdict evaluateStereoToastAndSrgb(StereoToastObservation obs) {
        Objects.requireNonNull(obs, "obs");
        List<String> failures = new ArrayList<>();
        if (obs.monoSeptumCrossingViewPresent()) {
            failures.add("mono_os_toast_crosses_stereo_septum");
        }
        if (!obs.renderedInLeftEye() || !obs.renderedInRightEye()) {
            failures.add("asymmetric_left_right_eye_hud_quad");
        }
        if (!Double.isFinite(obs.horizontalDisparityDeg())
                || Math.abs(obs.horizontalDisparityDeg()) > MAX_STEREO_DISPARITY_DEG) {
            failures.add("stereo_disparity_exceeds_1_5_deg");
        }
        if (!obs.srgbFramebufferEnabled()) {
            failures.add("gl_framebuffer_srgb_disabled_linear_gamma_mismatch");
        }
        if (!Double.isFinite(obs.hitTargetDp()) || obs.hitTargetDp() < 48.0d) {
            failures.add("fitts_hit_target_below_48dp");
        }
        return new OracleVerdict(failures.isEmpty(), "StereoToastAndSrgbOracle", failures);
    }

    /**
     * Verifies the full multi-step side-swipe back journey:
     * Playing -&gt; Parent Picker/Main Menu -&gt; 1st Root Swipe (Floating Toast, !finished) -&gt; 2nd Swipe (finished).
     *
     * @param steps ordered back-navigation journey steps
     * @return immutable oracle verdict
     */
    public static OracleVerdict evaluatePredictiveBackJourney(List<BackJourneyStep> steps) {
        Objects.requireNonNull(steps, "steps");
        List<String> failures = new ArrayList<>();
        if (steps.isEmpty()) {
            failures.add("empty_back_journey");
            return new OracleVerdict(false, "PredictiveBackStackOracle", failures);
        }
        boolean rootToastShown = false;
        for (int i = 0; i < steps.size(); i++) {
            BackJourneyStep s = steps.get(i);
            if (s == null) {
                failures.add("null_back_journey_step_at_index_" + i);
                rootToastShown = false;
                continue;
            }
            if (s.elapsedDeltaMs() < 0L) {
                failures.add("negative_elapsed_delta_ms_at_step_" + i);
            }
            boolean isRoot = "MAIN_MENU".equals(s.beforeScreen());
            if (!isRoot) {
                rootToastShown = false;
                if (s.activityFinished()) {
                    failures.add("premature_activity_exit_from_non_root:" + s.beforeScreen());
                }
            } else {
                rootToastShown = checkRootBackStep(s, i, rootToastShown, failures);
            }
        }
        return new OracleVerdict(failures.isEmpty(), "PredictiveBackStackOracle", failures);
    }

    private static boolean checkRootBackStep(
            BackJourneyStep step, int index, boolean rootToastShown, List<String> failures) {
        if (!step.activityFinished()) {
            if (!step.floatingToastVisible()) {
                failures.add("root_first_swipe_missing_floating_exit_toast_at_step_" + index);
                return rootToastShown;
            }
            return true;
        }
        if (!rootToastShown) {
            failures.add("root_exit_without_prior_floating_toast");
        }
        if (step.elapsedDeltaMs() > EXIT_TOAST_WINDOW_MS) {
            failures.add("root_exit_triggered_after_2200ms_expiry");
        }
        return false;
    }

    /**
     * Evaluates ITU-R BT.1702 / WCAG 2.3.1 opposing luminance transitions across a 1.0-second window.
     * Two opposing transitions (&gt;= 20 cd/m^2 with darker state &lt; 160 cd/m^2) constitute 1 flash.
     *
     * @param frameLuminanceNits per-frame luminance samples in cd/m^2
     * @return immutable oracle verdict
     */
    public static OracleVerdict evaluateWcag231LuminanceWindow(double[] frameLuminanceNits) {
        Objects.requireNonNull(frameLuminanceNits, "frameLuminanceNits");
        List<String> failures = new ArrayList<>();
        if (!validateLuminanceSamples(frameLuminanceNits, failures)) {
            return new OracleVerdict(false, "Wcag231FlashSafetyOracle", failures);
        }
        int opposingTransitions = countOpposingTransitions(frameLuminanceNits);
        double flashes = opposingTransitions == 0 ? 0.0d : (opposingTransitions + 1) / 2.0d;
        if (flashes > MAX_FLASHES_PER_SECOND) {
            failures.add("wcag_231_exceeded_3_flashes_per_second:" + flashes);
        }
        return new OracleVerdict(failures.isEmpty(), "Wcag231FlashSafetyOracle", failures);
    }

    private static boolean validateLuminanceSamples(double[] samples, List<String> failures) {
        for (double sample : samples) {
            if (!Double.isFinite(sample)) {
                failures.add("nan_or_inf_luminance_sample");
                return false;
            }
            if (sample < 0.0d) {
                failures.add("negative_luminance_sample");
                return false;
            }
        }
        return true;
    }

    private static int countOpposingTransitions(double[] samples) {
        int opposingTransitions = 0;
        int lastDirection = 0;
        for (int i = 1; i < samples.length; i++) {
            double prev = samples[i - 1];
            double curr = samples[i];
            double delta = curr - prev;
            double darker = Math.min(prev, curr);
            if (Math.abs(delta) >= ITU_FLASH_DELTA_NITS && darker < ITU_DARK_CEILING_NITS) {
                int dir = delta > 0.0d ? 1 : -1;
                if (lastDirection != 0 && dir != lastDirection) {
                    opposingTransitions++;
                }
                lastDirection = dir;
            }
        }
        return opposingTransitions;
    }
}
