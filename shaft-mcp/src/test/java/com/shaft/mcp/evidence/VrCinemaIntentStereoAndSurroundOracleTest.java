package com.shaft.mcp.evidence;

/**
 * Pure-JDK deterministic test runner for {@link VrCinemaIntentStereoAndSurroundOracle}.
 */
public final class VrCinemaIntentStereoAndSurroundOracleTest {

    private VrCinemaIntentStereoAndSurroundOracleTest() {
    }

    /**
     * Executes all deterministic oracle assertions.
     */
    public static void runAllAssertions() {
        // 1. Multi-dot 9.21 GB 2D MKV with AAC 5.1 launched from Android Open-With sheet
        VrCinemaIntentStereoAndSurroundOracle.ProbeInput bvs2d51 =
                new VrCinemaIntentStereoAndSurroundOracle.ProbeInput(
                        "/storage/emulated/0/Download/Batman V Superman Dawn/Batman.V.Superman.D.2016.1080p.BluRay.x264.AAC5.1-[YTS.MX].mkv",
                        "application/octet-stream",
                        0,
                        0,
                        false,
                        1920,
                        1080,
                        6,
                        1.28,
                        2.1,
                        265.0,
                        0.0004,
                        -1.25
                );
        VrCinemaIntentStereoAndSurroundOracle.VerificationReport r1 =
                VrCinemaIntentStereoAndSurroundOracle.verify(bvs2d51);
        assertTrue(r1.passed(), "Expected 2D 5.1 MKV verification to pass: " + r1.violations());
        assertTrue(r1.chooserListed(), "Expected multi-dot octet-stream MKV to list Chaos VR");
        assertEquals(
                VrCinemaIntentStereoAndSurroundOracle.StereoPipelineMode.REALTIME_2D_TO_OU3D_FRAMEFILL_VSR,
                r1.stereoMode(),
                "2D MKV must route to real-time 2D->OU3D + FrameFill + VSR"
        );
        assertEquals(
                VrCinemaIntentStereoAndSurroundOracle.SurroundMode.TRUE_MULTICHANNEL_HRTF_71,
                r1.surroundMode(),
                "6-ch AAC 5.1 must engage True Multichannel HRTF"
        );

        // 2. Stereo 2.0 MP4 with st3d=1 (native Over-Under) must bypass 2D->3D and engage Simulated Cinema 7.1 Upmix
        VrCinemaIntentStereoAndSurroundOracle.ProbeInput nativeOuStereoAudio =
                new VrCinemaIntentStereoAndSurroundOracle.ProbeInput(
                        "/Download/Trailer_OU.mp4",
                        "video/mp4",
                        0,
                        1,
                        false,
                        1920,
                        2160,
                        2,
                        1.10,
                        1.5,
                        190.0,
                        0.0,
                        -1.40
                );
        VrCinemaIntentStereoAndSurroundOracle.VerificationReport r2 =
                VrCinemaIntentStereoAndSurroundOracle.verify(nativeOuStereoAudio);
        assertTrue(r2.passed(), "Expected native OU 2.0ch MP4 to pass");
        assertEquals(
                VrCinemaIntentStereoAndSurroundOracle.StereoPipelineMode.NATIVE_OU_3D_VSR,
                r2.stereoMode(),
                "MP4 st3d=1 must normalize to NATIVE_OU_3D_VSR"
        );
        assertEquals(
                VrCinemaIntentStereoAndSurroundOracle.SurroundMode.SIMULATED_CINEMA_AUDITORIUM_UPMIX_71,
                r2.surroundMode(),
                "2-ch audio must engage Simulated Cinema Auditorium 7.1 Upmix"
        );

        // 3. Disparity & OU seam bleed violation check
        VrCinemaIntentStereoAndSurroundOracle.ProbeInput bad =
                new VrCinemaIntentStereoAndSurroundOracle.ProbeInput(
                        "/Download/readme.pdf",
                        "application/octet-stream",
                        0,
                        0,
                        false,
                        1920,
                        1080,
                        2,
                        2.2,
                        4.5,
                        510.0,
                        0.02,
                        -0.3
                );
        VrCinemaIntentStereoAndSurroundOracle.VerificationReport r3 =
                VrCinemaIntentStereoAndSurroundOracle.verify(bad);
        assertTrue(!r3.passed(), "Expected violations on invalid PDF + unsafe stereo/audio thresholds");
        assertTrue(r3.violations().size() >= 5, "Expected >= 5 violations, got " + r3.violations());
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (!expected.equals(actual)) {
            throw new AssertionError(msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    /**
     * Runs the standalone pure-JDK 17 test suite.
     *
     * @param args unused CLI arguments
     */
    public static void main(String[] args) {
        runAllAssertions();
        System.out.println("VrCinemaIntentStereoAndSurroundOracleTest: 3/3 scenarios PASSED");
    }
}
