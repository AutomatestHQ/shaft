package com.shaft.mcp.evidence;

import com.shaft.mcp.evidence.ByteCappedVideoEvidencePostProcessor.CompactionPlan;
import com.shaft.mcp.evidence.ByteCappedVideoEvidencePostProcessor.ContainerCheckResult;
import com.shaft.mcp.evidence.ByteCappedVideoEvidencePostProcessor.EvidenceProfile;
import com.shaft.mcp.evidence.ByteCappedVideoEvidencePostProcessor.HwAccel;
import com.shaft.mcp.evidence.VrCinemaIntentStereoAndSurroundOracle.ProbeInput;
import com.shaft.mcp.evidence.VrCinemaIntentStereoAndSurroundOracle.StereoPipelineMode;
import com.shaft.mcp.evidence.VrCinemaIntentStereoAndSurroundOracle.VerificationReport;
import com.shaft.mcp.vr.VrNavigationStereoAndCrashOracle;
import com.shaft.mcp.vr.VrNavigationStereoAndCrashOracle.BackJourneyStep;
import com.shaft.mcp.vr.VrNavigationStereoAndCrashOracle.OracleVerdict;
import com.shaft.mcp.vr.VrNavigationStereoAndCrashOracle.StereoToastObservation;
import com.shaft.mcp.vr.VrNavigationStereoAndCrashOracleTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 5 runner invoking the standalone pure-JDK 17 evidence and VR oracle suites
 * alongside targeted edge-case checks for Maven Surefire CI execution.
 */
final class WaveEvidenceAndVrOraclesJUnitTest {

    @Test
    void runsAllThreePureJdkSuites() {
        assertDoesNotThrow(() -> ByteCappedVideoEvidencePostProcessorTest.main(new String[0]));
        assertDoesNotThrow(VrCinemaIntentStereoAndSurroundOracleTest::runAllAssertions);
        assertDoesNotThrow(() -> VrNavigationStereoAndCrashOracleTest.main(new String[0]));
    }

    @Test
    void verifiesShouldPromoteSharperThresholds() {
        assertTrue(ByteCappedVideoEvidencePostProcessor.shouldPromoteSharper(0L, 1_000L));
        assertTrue(ByteCappedVideoEvidencePostProcessor.shouldPromoteSharper(649L, 1_000L));
        assertFalse(ByteCappedVideoEvidencePostProcessor.shouldPromoteSharper(650L, 1_000L));
        assertFalse(ByteCappedVideoEvidencePostProcessor.shouldPromoteSharper(900L, 1_000L));
        assertFalse(ByteCappedVideoEvidencePostProcessor.shouldPromoteSharper(100L, 0L));
        assertFalse(ByteCappedVideoEvidencePostProcessor.shouldPromoteSharper(100L, -10L));
        assertFalse(ByteCappedVideoEvidencePostProcessor.shouldPromoteSharper(-1L, 1_000L));
    }

    @Test
    void verifiesNvencVsCpuFfmpegArgvAndProtocolWhitelist() {
        CompactionPlan plan = ByteCappedVideoEvidencePostProcessor.planCompaction(
                EvidenceProfile.GITHUB_PR_SUMMARY, 60_000L, 30_000L, 4.0d, 64_000L);
        assertEquals(7_000L, plan.segments().get(1).srcDurationMs());
        assertEquals(7_000L, plan.segments().get(1).dstDurationMs());
        Path ffmpeg = Path.of("/usr/bin/ffmpeg");
        Path input = Path.of("/tmp/source.mp4");
        Path output = Path.of("/tmp/out.mp4");

        List<String> nvenc = ByteCappedVideoEvidencePostProcessor.buildFfmpegMp4Argv(
                ffmpeg, input, output, HwAccel.NVENC, plan);
        assertProtocolWhitelistBeforeInput(nvenc);
        assertTrue(nvenc.contains("h264_nvenc"));
        assertTrue(nvenc.stream().anyMatch(s -> s.startsWith("scale_cuda=w=1280:h=720:")));
        int spatialAqIdx = nvenc.indexOf("-spatial-aq");
        assertTrue(spatialAqIdx >= 0 && "0".equals(nvenc.get(spatialAqIdx + 1)));
        assertFalse(nvenc.contains("-pix_fmt"));

        List<String> cpu = ByteCappedVideoEvidencePostProcessor.buildFfmpegMp4Argv(
                ffmpeg, input, output, HwAccel.CPU_LIBX264, plan);
        assertProtocolWhitelistBeforeInput(cpu);
        assertTrue(cpu.contains("libx264"));
        assertFalse(cpu.stream().anyMatch(s -> s.contains("scale_cuda")));
        assertTrue(cpu.stream().anyMatch(
                s -> "scale=w=1280:h=720:force_original_aspect_ratio=decrease:flags=lanczos,setsar=1".equals(s)));
        assertFalse(cpu.contains("-spatial-aq"));
        int pixFmtIdx = cpu.indexOf("-pix_fmt");
        assertTrue(pixFmtIdx >= 0 && "yuv420p".equals(cpu.get(pixFmtIdx + 1)));

        List<String> vaapi = ByteCappedVideoEvidencePostProcessor.buildFfmpegMp4Argv(
                ffmpeg, input, output, HwAccel.VAAPI, plan);
        assertProtocolWhitelistBeforeInput(vaapi);
        assertTrue(vaapi.stream().anyMatch(
                s -> "scale_vaapi=w=1280:h=720:format=nv12,setsar=1".equals(s)));
        assertFalse(vaapi.contains("-pix_fmt"));

        List<String> qsv = ByteCappedVideoEvidencePostProcessor.buildFfmpegMp4Argv(
                ffmpeg, input, output, HwAccel.QSV, plan);
        assertProtocolWhitelistBeforeInput(qsv);
        assertTrue(qsv.stream().anyMatch(
                s -> "scale_qsv=w=1280:h=720:format=nv12,setsar=1".equals(s)));
        assertFalse(qsv.contains("-pix_fmt"));

        List<String> gif = ByteCappedVideoEvidencePostProcessor.buildFailureReplayGifArgv(
                ffmpeg, input, Path.of("/tmp/fail.gif"), 25_000L, 7_000L, 640, 12);
        assertProtocolWhitelistBeforeInput(gif);
    }

    @Test
    void verifiesMatroskaStereoModesMp4St3dAndVrProjections() {
        assertEquals(StereoPipelineMode.NATIVE_SBS_3D_VSR, classifyWithMeta("/v.mkv", 1, 0, false));
        assertEquals(StereoPipelineMode.NATIVE_OU_3D_VSR, classifyWithMeta("/v.mkv", 2, 0, false));
        assertEquals(StereoPipelineMode.NATIVE_OU_3D_VSR, classifyWithMeta("/v.mkv", 3, 0, false));
        assertEquals(StereoPipelineMode.NATIVE_SBS_3D_VSR, classifyWithMeta("/v.mkv", 11, 0, false));
        assertEquals(StereoPipelineMode.NATIVE_OU_3D_VSR, classifyWithMeta("/v.mp4", 0, 1, false));
        assertEquals(StereoPipelineMode.NATIVE_SBS_3D_VSR, classifyWithMeta("/v.mp4", 0, 2, false));
        assertEquals(StereoPipelineMode.NATIVE_SBS_3D_VSR, classifyWithMeta("/v.mp4", 0, 4, false));
        assertEquals(StereoPipelineMode.VR180_EQUIRECT_STEREO, classifyWithMeta("/clip_vr180.mp4", 0, 0, false));
        assertEquals(StereoPipelineMode.VR180_EQUIRECT_STEREO, classifyWithMeta("/clip.mp4", 0, 0, true));
        assertEquals(StereoPipelineMode.VR360_SPHERICAL, classifyWithMeta("/clip_360.mp4", 0, 0, true));
        assertEquals(StereoPipelineMode.VR360_SPHERICAL, classifyWithMeta("/clip_vr360.mp4", 0, 0, false));
        assertEquals(StereoPipelineMode.NATIVE_OU_3D_VSR, classifyWithMeta("/movie.hou.mkv", 0, 0, false));
        assertEquals(StereoPipelineMode.NATIVE_SBS_3D_VSR, classifyWithMeta("/movie.hsbs.mkv", 0, 0, false));
    }

    @Test
    void verifiesWcagFlashBoundariesAndSingleSampleValidation() {
        // 4 opposing transitions (6 samples) -> 2.5 flashes/s -> PASS.
        assertTrue(VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(
                new double[]{20.0, 120.0, 20.0, 120.0, 20.0, 120.0}).passed());
        // 6 opposing transitions (8 samples) -> 3.5 flashes/s -> FAIL.
        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(
                        new double[]{20.0, 120.0, 20.0, 120.0, 20.0, 120.0, 20.0, 120.0}),
                "wcag_231_exceeded_3_flashes_per_second:3.5");
        // 7 opposing transitions (9 samples) -> 4.0 flashes/s -> FAIL.
        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(
                        new double[]{20.0, 120.0, 20.0, 120.0, 20.0, 120.0, 20.0, 120.0, 20.0}),
                "wcag_231_exceeded_3_flashes_per_second:4.0");
        // Single-element NaN, Inf, and negative luminance samples must fail cleanly.
        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(new double[]{Double.NaN}),
                "nan_or_inf_luminance_sample");
        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(new double[]{Double.POSITIVE_INFINITY}),
                "nan_or_inf_luminance_sample");
        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(new double[]{-0.5}),
                "negative_luminance_sample");
    }

    @Test
    void verifiesNonFiniteAndNegativeTelemetryRejectedInBothOracles() {
        OracleVerdict nanStereo = VrNavigationStereoAndCrashOracle.evaluateStereoToastAndSrgb(
                new StereoToastObservation(true, true, false, Double.NaN, true, Double.POSITIVE_INFINITY));
        assertFailureContains(nanStereo, "stereo_disparity_exceeds_1_5_deg");
        assertFailureContains(nanStereo, "fitts_hit_target_below_48dp");

        OracleVerdict infStereo = VrNavigationStereoAndCrashOracle.evaluateStereoToastAndSrgb(
                new StereoToastObservation(true, true, false, Double.NEGATIVE_INFINITY, true, Double.NaN));
        assertFailureContains(infStereo, "stereo_disparity_exceeds_1_5_deg");
        assertFailureContains(infStereo, "fitts_hit_target_below_48dp");

        VerificationReport negCinema = VrCinemaIntentStereoAndSurroundOracle.verify(
                new ProbeInput("/ok.mp4", "video/mp4", 0, 0, false, 1920, 1080, 2, -0.1, -1.0, -5.0, -0.001, Double.NaN));
        assertFalse(negCinema.passed());
        assertTrue(negCinema.violations().contains("stereo_disparity_exceeds_1.5_deg"));
        assertTrue(negCinema.violations().contains("wcag_flash_rate_exceeds_3.0_hz"));
        assertTrue(negCinema.violations().contains("direct_to_cinema_launch_exceeds_400_ms"));
        assertTrue(negCinema.violations().contains("over_under_v05_seam_bleed_detected"));
        assertTrue(negCinema.violations().contains("audio_true_peak_exceeds_minus_1_dbtp"));

        VerificationReport nanCinema = VrCinemaIntentStereoAndSurroundOracle.verify(
                new ProbeInput("/ok.mp4", "video/mp4", 0, 0, false, 1920, 1080, 2,
                        Double.NaN, Double.POSITIVE_INFINITY, Double.NaN, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY));
        assertFalse(nanCinema.passed());
        assertEquals(5, nanCinema.violations().size());
    }

    @Test
    void verifiesMp4LargeSizeBoxParsingAndValidation() throws IOException {
        byte[] validLarge = buildLargeSizeMp4(true, 16);
        ContainerCheckResult ok = ByteCappedVideoEvidencePostProcessor.verifyMp4Bytes(validLarge, 1024);
        assertTrue(ok.valid() && ok.fastStartMoovFirst());

        byte[] truncatedLarge = buildTruncatedLargeSizeMp4();
        ContainerCheckResult trunc = ByteCappedVideoEvidencePostProcessor.verifyMp4Bytes(truncatedLarge, 1024);
        assertFalse(trunc.valid());
        assertEquals("invalid_box_size", trunc.reason());

        byte[] oversizedLarge = buildLargeSizeMp4(true, 999);
        ContainerCheckResult over = ByteCappedVideoEvidencePostProcessor.verifyMp4Bytes(oversizedLarge, 1024);
        assertFalse(over.valid());
        assertEquals("invalid_box_size", over.reason());
    }

    private static byte[] buildLargeSizeMp4(boolean moovFirst, long largePayloadLen) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(mp4Box("ftyp", 8));
        if (moovFirst) {
            out.write(mp4Box("moov", 8));
            out.write(mp4LargeBox("mdat", largePayloadLen, 16));
        }
        return out.toByteArray();
    }

    private static byte[] buildTruncatedLargeSizeMp4() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(mp4Box("ftyp", 8));
        ByteBuffer b = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN);
        b.putInt(1);
        b.put("mdat".getBytes(StandardCharsets.US_ASCII));
        b.putInt(0);
        out.write(b.array());
        return out.toByteArray();
    }

    private static byte[] mp4Box(String type, int payloadLen) {
        int total = 8 + payloadLen;
        ByteBuffer b = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN);
        b.putInt(total);
        b.put(type.getBytes(StandardCharsets.US_ASCII));
        return b.array();
    }

    private static byte[] mp4LargeBox(String type, long declaredPayloadLen, int actualPayloadLen) {
        ByteBuffer b = ByteBuffer.allocate(16 + actualPayloadLen).order(ByteOrder.BIG_ENDIAN);
        b.putInt(1);
        b.put(type.getBytes(StandardCharsets.US_ASCII));
        b.putLong(16L + declaredPayloadLen);
        return b.array();
    }

    @Test
    void verifiesWcagNanInfAndBackExitExpiryAndDefects() {
        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(new double[]{10.0, Double.NaN, 50.0}),
                "nan_or_inf_luminance_sample");
        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(new double[]{10.0, Double.POSITIVE_INFINITY}),
                "nan_or_inf_luminance_sample");
        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluateWcag231LuminanceWindow(new double[]{Double.NEGATIVE_INFINITY, 20.0}),
                "nan_or_inf_luminance_sample");

        assertTrue(VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(List.of(
                new BackJourneyStep("MAIN_MENU", "MAIN_MENU", true, false, 500L),
                new BackJourneyStep("MAIN_MENU", "LAUNCHER", false, true, 2_200L)
        )).passed());

        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(List.of(
                        new BackJourneyStep("MAIN_MENU", "MAIN_MENU", true, false, 500L),
                        new BackJourneyStep("MAIN_MENU", "LAUNCHER", false, true, 2_201L)
                )),
                "root_exit_triggered_after_2200ms_expiry");

        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(List.of()),
                "empty_back_journey");

        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(List.of(
                        new BackJourneyStep("MAIN_MENU", "MAIN_MENU", false, false, 500L)
                )),
                "root_first_swipe_missing_floating_exit_toast_at_step_0");

        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(List.of(
                        new BackJourneyStep("MAIN_MENU", "LAUNCHER", false, true, 500L)
                )),
                "root_exit_without_prior_floating_toast");

        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(List.of(
                        new BackJourneyStep("MAIN_MENU", "MAIN_MENU", true, false, 400L),
                        new BackJourneyStep("SETTINGS", "MAIN_MENU", false, false, 500L),
                        new BackJourneyStep("MAIN_MENU", "LAUNCHER", false, true, 600L)
                )),
                "root_exit_without_prior_floating_toast");

        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(List.of(
                        new BackJourneyStep("MAIN_MENU", "MAIN_MENU", true, false, -5L)
                )),
                "negative_elapsed_delta_ms_at_step_0");

        List<BackJourneyStep> withNull = new java.util.ArrayList<>();
        withNull.add(null);
        assertFailureContains(
                VrNavigationStereoAndCrashOracle.evaluatePredictiveBackJourney(withNull),
                "null_back_journey_step_at_index_0");
    }

    @Test
    void verifiesAtomicWriteRejectsLiveAndDanglingSymlinks(@TempDir Path tempDir) throws IOException {
        byte[] payload = "ok".getBytes(StandardCharsets.UTF_8);
        Path target = tempDir.resolve("regular.mp4");
        ByteCappedVideoEvidencePostProcessor.writeAtomicNoFollow(target, payload);
        assertEquals("ok", Files.readString(target, StandardCharsets.UTF_8));

        Path liveLink = tempDir.resolve("live-link.mp4");
        Files.createSymbolicLink(liveLink, target);
        assertThrows(IOException.class,
                () -> ByteCappedVideoEvidencePostProcessor.writeAtomicNoFollow(liveLink, payload));

        Path danglingLink = tempDir.resolve("dangling-link.mp4");
        Files.createSymbolicLink(danglingLink, tempDir.resolve("missing.mp4"));
        assertThrows(IOException.class,
                () -> ByteCappedVideoEvidencePostProcessor.writeAtomicNoFollow(danglingLink, payload));
    }

    @Test
    void verifiesNullSafetyAndDefensiveCopies() {
        assertThrows(NullPointerException.class,
                () -> VrCinemaIntentStereoAndSurroundOracle.matchesChooserIntent(null, "video/mp4"));
        assertThrows(NullPointerException.class,
                () -> VrCinemaIntentStereoAndSurroundOracle.matchesChooserIntent("/v.mp4", null));
        assertThrows(NullPointerException.class,
                () -> VrCinemaIntentStereoAndSurroundOracle.classifyStereoMode(null));
        assertThrows(NullPointerException.class,
                () -> VrCinemaIntentStereoAndSurroundOracle.verify(null));
        assertThrows(NullPointerException.class,
                () -> ByteCappedVideoEvidencePostProcessor.buildFailureReplayGifArgv(
                        null, Path.of("/a"), Path.of("/b"), 0L, 1_000L, 320, 10));

        VerificationReport report = VrCinemaIntentStereoAndSurroundOracle.verify(
                new ProbeInput("/readme.txt", "text/plain", 0, 0, false, 1920, 1080, 2, 1.0, 1.0, 100.0, 0.0, -2.0));
        assertThrows(UnsupportedOperationException.class, () -> report.violations().add("mutate"));
    }

    private static void assertProtocolWhitelistBeforeInput(List<String> argv) {
        int whitelistIdx = argv.indexOf("-protocol_whitelist");
        int inputIdx = argv.indexOf("-i");
        assertTrue(whitelistIdx >= 0, "missing -protocol_whitelist");
        assertEquals("file,pipe", argv.get(whitelistIdx + 1));
        assertTrue(inputIdx > whitelistIdx, "-protocol_whitelist must precede -i");
    }

    private static StereoPipelineMode classifyWithMeta(String path, int mkvStereo, int st3d, boolean spherical) {
        return VrCinemaIntentStereoAndSurroundOracle.classifyStereoMode(
                new ProbeInput(path, "video/mp4", mkvStereo, st3d, spherical, 1920, 1080, 2, 1.0, 1.0, 100.0, 0.0, -2.0));
    }

    private static void assertFailureContains(OracleVerdict verdict, String expectedCode) {
        assertFalse(verdict.passed(), "Expected verdict failure containing " + expectedCode);
        assertTrue(verdict.failures().contains(expectedCode),
                "Expected " + expectedCode + " in " + verdict.failures());
    }
}
