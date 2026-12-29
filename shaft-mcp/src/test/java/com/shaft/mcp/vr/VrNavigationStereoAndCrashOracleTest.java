package com.shaft.mcp.vr;

import com.shaft.mcp.vr.VrNavigationStereoAndCrashOracle.BackJourneyStep;
import com.shaft.mcp.vr.VrNavigationStereoAndCrashOracle.OracleVerdict;
import com.shaft.mcp.vr.VrNavigationStereoAndCrashOracle.StereoToastObservation;

import java.util.List;

/**
 * Self-contained JDK 17 unit test suite for {@link VrNavigationStereoAndCrashOracle}.
 */
public final class VrNavigationStereoAndCrashOracleTest {

    private VrNavigationStereoAndCrashOracleTest() {
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    /**
     * Runs the standalone pure-JDK 17 test assertions.
     *
     * @param args unused CLI arguments
     */
    public static void main(String[] args) {
        OracleVerdict stereoOk = VrNavigationStereoAndCrashOracle.evaluateStereoToastAndSrgb(
                new StereoToastObservation(true, true, false, 0.75d, true, 56.0d));
        assertTrue(stereoOk.passed(), "valid stereo HUD toast must pass");

        OracleVerdict stereoBad = VrNavigationStereoAndCrashOracle.evaluateStereoToastAndSrgb(
                new StereoToastObservation(true, false, true, 2.4d, false, 36.0d));
        assertTrue(!stereoBad.passed() && stereoBad.failures().size() == 5, "must catch all 5 stereo/sRGB/Fitts defects");

        List<BackJourneyStep> cleanJourney = List.of(
                new BackJourneyStep("PLAYING_CINEMA", "MAIN_MENU", false, false, 400L),
                new BackJourneyStep("MAIN_MENU", "MAIN_MENU", true, false, 900L),
                new BackJourneyStep("MAIN_MENU", "LAUNCHER", false, true, 1_100L)
        );
        assertTrue(VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(cleanJourney).passed(),
                "clean 3-step back journey must pass");

        List<BackJourneyStep> prematureExit = List.of(
                new BackJourneyStep("PLAYING_VR_WORLD", "LAUNCHER", false, true, 300L)
        );
        assertTrue(!VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(prematureExit).passed(),
                "premature exit from active VR playback must fail");

        double[] safeNits = {40.0, 80.0, 40.0, 80.0, 40.0};
        assertTrue(VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(safeNits).passed(),
                "2 flashes/s must pass WCAG 2.3.1");

        double[] strobeNits = {20.0, 120.0, 20.0, 120.0, 20.0, 120.0, 20.0, 120.0, 20.0};
        assertTrue(!VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(strobeNits).passed(),
                "4 flashes/s strobe must fail WCAG 2.3.1");

        System.out.println("PASS: VrNavigationStereoAndCrashOracleTest (6/6 assertions)");
    }
}
