package com.shaft.mcp.evidence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Deterministic verification oracle for Chaos VR Android media-player intent matching,
 * Over-Under 3D stereo disparity/seam invariants, and True vs Simulated Cinema Surround DSP.
 */
public final class VrCinemaIntentStereoAndSurroundOracle {

    /** Maximum permitted horizontal binocular disparity in degrees. */
    public static final double MAX_STEREO_DISPARITY_DEG = 1.5;
    /** Maximum permitted WCAG 2.3.1 luminance flash frequency in Hz. */
    public static final double MAX_WCAG_FLASH_HZ = 3.0;
    /** Maximum permitted audio true-peak ceiling in dBTP. */
    public static final double MAX_TRUE_PEAK_DBTP = -1.0;
    /** Maximum permitted direct-to-cinema launch latency in milliseconds. */
    public static final double MAX_DIRECT_LAUNCH_MS = 400.0;

    private static final Set<String> VIDEO_SUFFIXES = Set.of(
            ".mkv", ".mp4", ".webm", ".avi", ".mov", ".m4v", ".ts"
    );

    private VrCinemaIntentStereoAndSurroundOracle() {
    }

    /** Normalized stereo rendering pipeline selected for a probed media asset. */
    public enum StereoPipelineMode {
        /** Real-time 2D-to-Over-Under-3D conversion with disocclusion fill and VSR. */
        REALTIME_2D_TO_OU3D_FRAMEFILL_VSR,
        /** Native Over-Under stereoscopic 3D with seam-safe VSR. */
        NATIVE_OU_3D_VSR,
        /** Native Side-by-Side stereoscopic 3D with VSR. */
        NATIVE_SBS_3D_VSR,
        /** VR180 equirectangular stereo projection. */
        VR180_EQUIRECT_STEREO,
        /** VR360 spherical projection. */
        VR360_SPHERICAL
    }

    /** Binaural surround processing mode selected from source channel layout. */
    public enum SurroundMode {
        /** True 5.1/7.1 head-tracked binaural HRTF rendering. */
        TRUE_MULTICHANNEL_HRTF_71,
        /** Simulated cinema auditorium 7.1 upmix for mono/stereo sources. */
        SIMULATED_CINEMA_AUDITORIUM_UPMIX_71
    }

    /**
     * Probed media metadata and runtime telemetry evaluated by the oracle.
     *
     * @param uriPath file or content URI path
     * @param mimeType reported MIME type
     * @param matroskaStereoMode Matroska EBML {@code StereoMode} ({@code 0x53B8}) value
     * @param mp4St3dMode MP4 Spatial Media v2 {@code st3d} box value
     * @param sphericalEquirect {@code true} when spherical equirectangular metadata is present
     * @param width decoded video frame width in pixels
     * @param height decoded video frame height in pixels
     * @param audioChannels source audio channel count
     * @param maxDisparityDeg observed maximum stereo disparity in degrees
     * @param maxFlashHz observed maximum flash rate in Hz
     * @param directLaunchMs measured direct-to-cinema launch latency in milliseconds
     * @param ouSeamLeakRatio measured Over-Under {@code v = 0.5} seam bleed ratio
     * @param truePeakDbtp measured audio true peak in dBTP
     */
    public record ProbeInput(
            String uriPath,
            String mimeType,
            int matroskaStereoMode,
            int mp4St3dMode,
            boolean sphericalEquirect,
            int width,
            int height,
            int audioChannels,
            double maxDisparityDeg,
            double maxFlashHz,
            double directLaunchMs,
            double ouSeamLeakRatio,
            double truePeakDbtp
    ) {
        /**
         * Validates non-null {@code uriPath} and {@code mimeType}.
         *
         * @param uriPath file or content URI path
         * @param mimeType reported MIME type
         * @param matroskaStereoMode Matroska EBML {@code StereoMode} ({@code 0x53B8}) value
         * @param mp4St3dMode MP4 Spatial Media v2 {@code st3d} box value
         * @param sphericalEquirect {@code true} when spherical equirectangular metadata is present
         * @param width decoded video frame width in pixels
         * @param height decoded video frame height in pixels
         * @param audioChannels source audio channel count
         * @param maxDisparityDeg observed maximum stereo disparity in degrees
         * @param maxFlashHz observed maximum flash rate in Hz
         * @param directLaunchMs measured direct-to-cinema launch latency in milliseconds
         * @param ouSeamLeakRatio measured Over-Under {@code v = 0.5} seam bleed ratio
         * @param truePeakDbtp measured audio true peak in dBTP
         */
        public ProbeInput {
            Objects.requireNonNull(uriPath, "uriPath");
            Objects.requireNonNull(mimeType, "mimeType");
        }
    }

    /**
     * Immutable verification report produced by {@link #verify(ProbeInput)}.
     *
     * @param passed {@code true} when zero violations occurred
     * @param chooserListed {@code true} when the Android media-chooser intent matches
     * @param stereoMode selected stereo rendering pipeline
     * @param surroundMode selected surround DSP mode
     * @param violations immutable list of violation codes
     */
    public record VerificationReport(
            boolean passed,
            boolean chooserListed,
            StereoPipelineMode stereoMode,
            SurroundMode surroundMode,
            List<String> violations
    ) {
        /**
         * Creates an immutable verification report defending against external list mutation.
         *
         * @param passed {@code true} when zero violations occurred
         * @param chooserListed {@code true} when the Android media-chooser intent matches
         * @param stereoMode selected stereo rendering pipeline
         * @param surroundMode selected surround DSP mode
         * @param violations list of violation codes (defensively copied)
         */
        public VerificationReport {
            Objects.requireNonNull(stereoMode, "stereoMode");
            Objects.requireNonNull(surroundMode, "surroundMode");
            violations = List.copyOf(violations);
        }
    }

    /**
     * Returns {@code true} when the supplied URI path and MIME type should list Chaos VR
     * in the Android {@code Open with} media chooser.
     *
     * @param uriPath file or content URI path
     * @param mimeType reported MIME type
     * @return {@code true} if the intent matches supported video formats
     */
    public static boolean matchesChooserIntent(String uriPath, String mimeType) {
        Objects.requireNonNull(uriPath, "uriPath");
        Objects.requireNonNull(mimeType, "mimeType");
        String lowerMime = mimeType.trim().toLowerCase(Locale.ROOT);
        String lowerPath = uriPath.trim().toLowerCase(Locale.ROOT);
        boolean suffixMatch = VIDEO_SUFFIXES.stream().anyMatch(lowerPath::endsWith);
        if (lowerMime.startsWith("video/") || "application/x-matroska".equals(lowerMime)) {
            return true;
        }
        return "application/octet-stream".equals(lowerMime) && suffixMatch;
    }

    /**
     * Classifies the target {@link StereoPipelineMode} from container metadata and filename tokens.
     *
     * @param input probed media metadata
     * @return normalized stereo rendering pipeline mode
     */
    public static StereoPipelineMode classifyStereoMode(ProbeInput input) {
        Objects.requireNonNull(input, "input");
        String lowerName = input.uriPath().toLowerCase(Locale.ROOT);
        if (input.sphericalEquirect() || lowerName.contains("vr180") || lowerName.contains("vr360")) {
            return lowerName.contains("360")
                    ? StereoPipelineMode.VR360_SPHERICAL
                    : StereoPipelineMode.VR180_EQUIRECT_STEREO;
        }
        return classifyContainerStereoMode(input.matroskaStereoMode(), input.mp4St3dMode())
                .orElseGet(() -> classifyFilenameStereoMode(lowerName));
    }

    // Normalize Matroska 0x53B8 (1=SBS_LR, 2=OU_RL, 3=OU_LR, 11=SBS_RL) and MP4 st3d (1=OU, 2=SBS_LR, 4=SBS_RL).
    private static Optional<StereoPipelineMode> classifyContainerStereoMode(int matroskaMode, int mp4St3dMode) {
        if (matroskaMode == 2 || matroskaMode == 3 || mp4St3dMode == 1) {
            return Optional.of(StereoPipelineMode.NATIVE_OU_3D_VSR);
        }
        if (matroskaMode == 1 || matroskaMode == 11 || mp4St3dMode == 2 || mp4St3dMode == 4) {
            return Optional.of(StereoPipelineMode.NATIVE_SBS_3D_VSR);
        }
        return Optional.empty();
    }

    private static StereoPipelineMode classifyFilenameStereoMode(String lowerName) {
        if (lowerName.contains(".hou.") || lowerName.contains("-ou.") || lowerName.contains("_tb.")) {
            return StereoPipelineMode.NATIVE_OU_3D_VSR;
        }
        if (lowerName.contains(".hsbs.") || lowerName.contains("-sbs.")) {
            return StereoPipelineMode.NATIVE_SBS_3D_VSR;
        }
        return StereoPipelineMode.REALTIME_2D_TO_OU3D_FRAMEFILL_VSR;
    }

    /**
     * Verifies intent matching, geometry, stereo disparity, seam bleed, launch latency,
     * and audio true-peak invariants for the probed media input.
     *
     * @param input probed media metadata and measurements
     * @return immutable verification report
     */
    public static VerificationReport verify(ProbeInput input) {
        Objects.requireNonNull(input, "input");
        List<String> violations = new ArrayList<>();
        boolean listed = matchesChooserIntent(input.uriPath(), input.mimeType());
        addViolationIf(!listed, violations, "intent_not_matched_for_open_with_chooser");
        checkVideoAndStereoInvariants(input, violations);
        checkLaunchAndAudioInvariants(input, violations);
        StereoPipelineMode stereoMode = classifyStereoMode(input);
        SurroundMode surroundMode = input.audioChannels() >= 6
                ? SurroundMode.TRUE_MULTICHANNEL_HRTF_71
                : SurroundMode.SIMULATED_CINEMA_AUDITORIUM_UPMIX_71;
        return new VerificationReport(
                violations.isEmpty(),
                listed,
                stereoMode,
                surroundMode,
                violations
        );
    }

    private static void checkVideoAndStereoInvariants(ProbeInput input, List<String> violations) {
        boolean invalidDims = input.width() <= 0 || input.height() <= 0
                || (input.width() % 2) != 0 || (input.height() % 2) != 0;
        addViolationIf(invalidDims, violations, "video_dimensions_must_be_positive_even");
        addViolationIf(exceedsNonNegativeLimit(input.maxDisparityDeg(), MAX_STEREO_DISPARITY_DEG),
                violations, "stereo_disparity_exceeds_1.5_deg");
        addViolationIf(exceedsNonNegativeLimit(input.maxFlashHz(), MAX_WCAG_FLASH_HZ),
                violations, "wcag_flash_rate_exceeds_3.0_hz");
        addViolationIf(exceedsNonNegativeLimit(input.ouSeamLeakRatio(), 0.002d),
                violations, "over_under_v05_seam_bleed_detected");
    }

    private static void checkLaunchAndAudioInvariants(ProbeInput input, List<String> violations) {
        addViolationIf(exceedsNonNegativeLimit(input.directLaunchMs(), MAX_DIRECT_LAUNCH_MS),
                violations, "direct_to_cinema_launch_exceeds_400_ms");
        addViolationIf(!Double.isFinite(input.truePeakDbtp()) || input.truePeakDbtp() > MAX_TRUE_PEAK_DBTP,
                violations, "audio_true_peak_exceeds_minus_1_dbtp");
        addViolationIf(input.audioChannels() <= 0, violations, "invalid_audio_channel_count");
    }

    private static boolean exceedsNonNegativeLimit(double value, double max) {
        return !Double.isFinite(value) || value < 0.0d || value > max;
    }

    private static void addViolationIf(boolean condition, List<String> violations, String code) {
        if (condition) {
            violations.add(code);
        }
    }
}
