package com.shaft.mcp.evidence;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Clean-room Wave VSK SHAFT test evidence video/GIF post-processor and oracle.
 *
 * <p>Provenance: clean-room design (0 copied lines, +0 third-party dependencies).
 * Inspired by Video Shrink v1.1 (MIT, KingMrock/video-shrink,
 * commit bcdc27b291690ace5270cbf6fd3e10a4c6a51823) and ByteCapBench; AGPL-3.0 compressO
 * (commit 541e4ae02284de37f1cd74308040e4e3dadcb294) is hard-firewalled.
 */
public final class ByteCappedVideoEvidencePostProcessor {

    /** Schema identifier emitted by {@link #renderTimeMapJson(CompactionPlan)}. */
    public static final String TIME_MAP_SCHEMA = "evidence-time-map/v1";
    /** Pre-failure real-time ROI window in milliseconds. */
    public static final long FAILURE_PRE_WINDOW_MS = 5_000L;
    /** Post-failure real-time ROI window in milliseconds. */
    public static final long FAILURE_POST_WINDOW_MS = 2_000L;
    /** Minimum bits-per-pixel-per-frame target inside the failure window. */
    public static final double MIN_FAILURE_WINDOW_BPPF = 0.055d;
    /** Byte-cap fill ratio threshold below which sharper encoding is promoted. */
    public static final double UNDERFILL_RATIO = 0.65d;
    // Bidirectional compatibility: AutomatestHQ/shaft#8722 [IMG-COMP-SHF-E1] & #8723 [MEDIA-GUARD-SHF-E2].

    /** Byte-cap and geometry presets for SHAFT evidence video delivery channels. */
    public enum EvidenceProfile {
        /** Allure HTML report archive preset (15 MiB, 1280x720 @ 30 fps). */
        ALLURE_ARCHIVE("allure-html-archive", 15L * 1024L * 1024L, 1280, 720, 30),
        /** GitHub PR summary attachment preset (~9.5 MiB, 1280x720 @ 24 fps). */
        GITHUB_PR_SUMMARY("github-pr-summary", 9_961_472L, 1280, 720, 24),
        /** Webhook triage preset (7.5 MiB, 960x540 @ 24 fps). */
        WEBHOOK_TRIAGE("webhook-triage", 7_864_320L, 960, 540, 24),
        /** Drive queue relay preset (4.5 MiB, 854x480 @ 20 fps). */
        DRIVE_QUEUE_RELAY("drive-queue-relay", 4_718_592L, 854, 480, 20);

        /** Stable profile identifier string. */
        public final String id;
        /** Hard byte-size ceiling for the encoded artifact. */
        public final long maxBytes;
        /** Maximum output width in pixels. */
        public final int maxWidth;
        /** Maximum output height in pixels. */
        public final int maxHeight;
        /** Target constant frame rate in frames per second. */
        public final int targetFps;

        EvidenceProfile(String id, long maxBytes, int maxWidth, int maxHeight, int targetFps) {
            this.id = id;
            this.maxBytes = maxBytes;
            this.maxWidth = maxWidth;
            this.maxHeight = maxHeight;
            this.targetFps = targetFps;
        }
    }

    /** Hardware acceleration backends and their corresponding FFmpeg encoder flags. */
    @SuppressWarnings("ImmutableEnumChecker")
    public enum HwAccel {
        /** NVIDIA NVENC H.264 encoder with CUDA frame residency. */
        NVENC("h264_nvenc", List.of("-hwaccel", "cuda", "-hwaccel_output_format", "cuda")),
        /** Linux VA-API H.264 encoder. */
        VAAPI("h264_vaapi", List.of("-hwaccel", "vaapi", "-hwaccel_output_format", "vaapi")),
        /** Intel Quick Sync Video H.264 encoder. */
        QSV("h264_qsv", List.of("-hwaccel", "qsv", "-hwaccel_output_format", "qsv")),
        /** Apple VideoToolbox H.264 encoder. */
        VIDEOTOOLBOX("h264_videotoolbox", List.of("-hwaccel", "videotoolbox")),
        /** Software libx264 CPU fallback encoder. */
        CPU_LIBX264("libx264", List.of());

        /** FFmpeg video encoder name. */
        public final String encoder;
        /** Pre-input FFmpeg flags required for this hardware backend. */
        public final List<String> preInputFlags;

        HwAccel(String encoder, List<String> preInputFlags) {
            this.encoder = encoder;
            this.preInputFlags = List.copyOf(preInputFlags);
        }
    }

    /**
     * Single source-to-destination segment mapping inside a compaction plan.
     *
     * @param role segment role label (for example {@code setup_idle} or {@code failure_window})
     * @param srcStartMs source start timestamp in milliseconds
     * @param srcEndMs source end timestamp in milliseconds
     * @param dstStartMs destination start timestamp in milliseconds
     * @param dstEndMs destination end timestamp in milliseconds
     * @param speedFactor playback speedup multiplier applied to this segment
     * @param targetBppf target bits-per-pixel-per-frame allocation for this segment
     */
    public record TimeSegment(
            String role,
            long srcStartMs,
            long srcEndMs,
            long dstStartMs,
            long dstEndMs,
            double speedFactor,
            double targetBppf
    ) {
        /**
         * Returns the source duration of this segment in milliseconds.
         *
         * @return source duration in ms
         */
        public long srcDurationMs() {
            return srcEndMs - srcStartMs;
        }

        /**
         * Returns the destination duration of this segment in milliseconds.
         *
         * @return destination duration in ms
         */
        public long dstDurationMs() {
            return dstEndMs - dstStartMs;
        }
    }

    /**
     * Compaction plan describing bitrate budget and timeline segments for an evidence video.
     *
     * @param profile target delivery profile
     * @param totalSrcDurationMs total source duration in milliseconds
     * @param failureTimestampMs source failure timestamp in milliseconds
     * @param audioBitrateBps reserved audio bitrate budget in bits per second
     * @param estimatedVideoBitrateBps computed video bitrate budget in bits per second
     * @param segments immutable ordered list of timeline segments
     */
    public record CompactionPlan(
            EvidenceProfile profile,
            long totalSrcDurationMs,
            long failureTimestampMs,
            long audioBitrateBps,
            long estimatedVideoBitrateBps,
            List<TimeSegment> segments
    ) {
        /**
         * Creates an immutable compaction plan validating non-null fields.
         *
         * @param profile target delivery profile
         * @param totalSrcDurationMs total source duration in milliseconds
         * @param failureTimestampMs source failure timestamp in milliseconds
         * @param audioBitrateBps reserved audio bitrate budget in bits per second
         * @param estimatedVideoBitrateBps computed video bitrate budget in bits per second
         * @param segments timeline segments (defensively copied)
         */
        public CompactionPlan {
            Objects.requireNonNull(profile, "profile");
            segments = List.copyOf(segments);
        }

        /**
         * Returns the total compacted destination duration in milliseconds.
         *
         * @return destination duration in ms, or {@code 0} when there are no segments
         */
        public long totalDstDurationMs() {
            if (segments.isEmpty()) {
                return 0L;
            }
            return segments.get(segments.size() - 1).dstEndMs();
        }
    }

    /**
     * Outcome of validating an MP4 or GIF89a evidence artifact.
     *
     * @param valid {@code true} when all structural and byte-cap checks passed
     * @param format container format identifier ({@code mp4} or {@code gif89a})
     * @param sizeBytes observed payload size in bytes
     * @param fastStartMoovFirst {@code true} when ISO-BMFF {@code moov} precedes {@code mdat}
     * @param gifWidth parsed GIF width in pixels, or {@code 0} when not applicable
     * @param gifHeight parsed GIF height in pixels, or {@code 0} when not applicable
     * @param reason machine-readable status code ({@code ok} or failure token)
     */
    public record ContainerCheckResult(
            boolean valid,
            String format,
            long sizeBytes,
            boolean fastStartMoovFirst,
            int gifWidth,
            int gifHeight,
            String reason
    ) {
    }

    private ByteCappedVideoEvidencePostProcessor() {
    }

    /**
     * Returns {@code true} when an encoded UI/code/slide capture underfills {@code capBytes}
     * ({@code < 65%}), signaling promotion one rung up the resolution/FPS ladder.
     *
     * @param encodedBytes actual encoded size in bytes
     * @param capBytes target byte cap in bytes
     * @return {@code true} if the artifact underfills the cap and warrants sharper re-encoding
     */
    public static boolean shouldPromoteSharper(long encodedBytes, long capBytes) {
        if (capBytes <= 0L || encodedBytes < 0L) {
            return false;
        }
        return ((double) encodedBytes / (double) capBytes) < UNDERFILL_RATIO;
    }

    /**
     * Builds a failure-window ROI compaction plan preserving 1x CFR clarity across
     * {@code [failureTimestampMs - 5000ms, failureTimestampMs + 2000ms]} while
     * accelerating green setup/idle waits.
     *
     * @param profile target delivery profile
     * @param totalSrcDurationMs total source capture duration in milliseconds
     * @param failureTimestampMs failure timestamp in milliseconds within the source capture
     * @param idleSpeedFactor speedup multiplier applied outside the failure window ({@code [1.0, 16.0]})
     * @param audioBitrateBps reserved audio bitrate in bits per second
     * @return immutable compaction plan
     */
    public static CompactionPlan planCompaction(
            EvidenceProfile profile,
            long totalSrcDurationMs,
            long failureTimestampMs,
            double idleSpeedFactor,
            long audioBitrateBps
    ) {
        Objects.requireNonNull(profile, "profile");
        if (totalSrcDurationMs <= 0L) {
            throw new IllegalArgumentException("totalSrcDurationMs must be > 0");
        }
        if (failureTimestampMs < 0L || failureTimestampMs > totalSrcDurationMs) {
            throw new IllegalArgumentException("failureTimestampMs out of bounds");
        }
        if (!Double.isFinite(idleSpeedFactor) || idleSpeedFactor < 1.0d || idleSpeedFactor > 16.0d) {
            throw new IllegalArgumentException("idleSpeedFactor must be in [1.0, 16.0]");
        }
        if (audioBitrateBps < 0L) {
            throw new IllegalArgumentException("audioBitrateBps must be >= 0");
        }

        long roiStart = Math.max(0L, failureTimestampMs - FAILURE_PRE_WINDOW_MS);
        long roiEnd = Math.min(totalSrcDurationMs, failureTimestampMs + FAILURE_POST_WINDOW_MS);

        List<TimeSegment> segs = new ArrayList<>();
        long cursorDst = 0L;

        if (roiStart > 0L) {
            long dstLen = Math.max(1L, Math.round(roiStart / idleSpeedFactor));
            segs.add(new TimeSegment("setup_idle", 0L, roiStart, cursorDst, cursorDst + dstLen, idleSpeedFactor, 0.032d));
            cursorDst += dstLen;
        }

        long roiLen = roiEnd - roiStart;
        segs.add(new TimeSegment("failure_window", roiStart, roiEnd, cursorDst, cursorDst + roiLen, 1.0d, MIN_FAILURE_WINDOW_BPPF));
        cursorDst += roiLen;

        if (roiEnd < totalSrcDurationMs) {
            long tailSrc = totalSrcDurationMs - roiEnd;
            long dstLen = Math.max(1L, Math.round(tailSrc / idleSpeedFactor));
            segs.add(new TimeSegment("post_failure_tail", roiEnd, totalSrcDurationMs, cursorDst, cursorDst + dstLen, idleSpeedFactor, 0.035d));
            cursorDst += dstLen;
        }

        // Budget video bitrate at 92% of byte cap to leave mux/container headroom.
        long usableBits = (long) Math.floor(profile.maxBytes * 0.92d * 8.0d);
        double dstSeconds = Math.max(0.5d, cursorDst / 1000.0d);
        long totalBps = (long) Math.floor(usableBits / dstSeconds);
        long videoBps = Math.max(120_000L, totalBps - audioBitrateBps);

        return new CompactionPlan(profile, totalSrcDurationMs, failureTimestampMs, audioBitrateBps, videoBps, List.copyOf(segs));
    }

    /**
     * Remaps a source Allure step timestamp (ms) into the compacted video timeline (ms).
     *
     * @param plan compaction plan defining the source-to-destination mapping
     * @param srcTimestampMs source timestamp in milliseconds
     * @return remapped destination timestamp in milliseconds
     */
    public static long remapSourceTimestampMs(CompactionPlan plan, long srcTimestampMs) {
        Objects.requireNonNull(plan, "plan");
        if (srcTimestampMs <= 0L) {
            return 0L;
        }
        if (srcTimestampMs >= plan.totalSrcDurationMs()) {
            return plan.totalDstDurationMs();
        }
        for (TimeSegment seg : plan.segments()) {
            if (srcTimestampMs >= seg.srcStartMs() && srcTimestampMs <= seg.srcEndMs()) {
                double ratio = seg.srcDurationMs() == 0L
                        ? 0.0d
                        : (double) (srcTimestampMs - seg.srcStartMs()) / (double) seg.srcDurationMs();
                return seg.dstStartMs() + Math.round(ratio * seg.dstDurationMs());
            }
        }
        return plan.totalDstDurationMs();
    }

    /**
     * Emits a deterministic {@code evidence-time-map/v1} JSON manifest.
     *
     * @param plan compaction plan to serialize
     * @return deterministic JSON string
     */
    public static String renderTimeMapJson(CompactionPlan plan) {
        Objects.requireNonNull(plan, "plan");
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        sb.append("\"schema\":\"").append(TIME_MAP_SCHEMA).append("\",");
        sb.append("\"profile\":\"").append(plan.profile().id).append("\",");
        sb.append("\"capBytes\":").append(plan.profile().maxBytes).append(',');
        sb.append("\"totalSrcDurationMs\":").append(plan.totalSrcDurationMs()).append(',');
        sb.append("\"totalDstDurationMs\":").append(plan.totalDstDurationMs()).append(',');
        sb.append("\"failureTimestampMs\":").append(plan.failureTimestampMs()).append(',');
        sb.append("\"estimatedVideoBitrateBps\":").append(plan.estimatedVideoBitrateBps()).append(',');
        sb.append("\"segments\":[");
        for (int i = 0; i < plan.segments().size(); i++) {
            TimeSegment s = plan.segments().get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append('{')
                    .append("\"role\":\"").append(s.role()).append("\",")
                    .append("\"srcStartMs\":").append(s.srcStartMs()).append(',')
                    .append("\"srcEndMs\":").append(s.srcEndMs()).append(',')
                    .append("\"dstStartMs\":").append(s.dstStartMs()).append(',')
                    .append("\"dstEndMs\":").append(s.dstEndMs()).append(',')
                    .append(String.format(Locale.ROOT, "\"speedFactor\":%.2f,", s.speedFactor()))
                    .append(String.format(Locale.ROOT, "\"targetBppf\":%.3f", s.targetBppf()))
                    .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    /**
     * Builds a fixed-argv, zero-shell FFmpeg command for {@link ProcessBuilder}.
     * Normalizes VFR WebDriver/Appium streams to CFR and puts {@code moov} at head via
     * {@code -movflags +faststart}.
     *
     * @param ffmpegBin path to the FFmpeg executable
     * @param inputPath input media file path
     * @param outputPath output MP4 file path
     * @param accel hardware acceleration backend
     * @param plan compaction plan specifying geometry, FPS, and bitrate budget
     * @return immutable argv list for {@link ProcessBuilder}
     */
    public static List<String> buildFfmpegMp4Argv(
            Path ffmpegBin,
            Path inputPath,
            Path outputPath,
            HwAccel accel,
            CompactionPlan plan
    ) {
        Objects.requireNonNull(ffmpegBin, "ffmpegBin");
        Objects.requireNonNull(inputPath, "inputPath");
        Objects.requireNonNull(outputPath, "outputPath");
        Objects.requireNonNull(accel, "accel");
        Objects.requireNonNull(plan, "plan");

        List<String> argv = new ArrayList<>();
        argv.add(ffmpegBin.toString());
        argv.add("-nostdin");
        argv.add("-hide_banner");
        argv.add("-loglevel");
        argv.add("error");
        argv.add("-protocol_whitelist");
        argv.add("file,pipe");
        argv.addAll(accel.preInputFlags);
        argv.add("-i");
        argv.add(inputPath.toString());
        argv.add("-vf");
        argv.add(buildScaleFilter(accel, plan.profile()));
        argv.add("-fps_mode");
        argv.add("cfr");
        argv.add("-r");
        argv.add(Integer.toString(plan.profile().targetFps));
        argv.add("-c:v");
        argv.add(accel.encoder);
        if (accel == HwAccel.NVENC) {
            argv.addAll(List.of(
                    "-preset", "p5",
                    "-tune", "hq",
                    "-rc", "vbr",
                    "-multipass", "fullres",
                    "-rc-lookahead", "32",
                    "-bf", "3",
                    "-b_ref_mode", "middle",
                    "-spatial-aq", "0"
            ));
        }
        String videoBps = Long.toString(plan.estimatedVideoBitrateBps());
        argv.add("-b:v");
        argv.add(videoBps);
        argv.add("-maxrate");
        argv.add(videoBps);
        argv.add("-bufsize");
        argv.add(Long.toString(plan.estimatedVideoBitrateBps() * 2L));
        if (!usesHardwareSurfaceOutput(accel)) {
            argv.add("-pix_fmt");
            argv.add("yuv420p");
        }
        argv.addAll(List.of(
                "-colorspace", "bt709",
                "-color_primaries", "bt709",
                "-color_trc", "bt709",
                "-color_range", "tv"
        ));
        argv.add("-c:a");
        argv.add("copy");
        argv.add("-movflags");
        argv.add("+faststart");
        argv.add("-y");
        argv.add(outputPath.toString());
        return List.copyOf(argv);
    }

    private static String buildScaleFilter(HwAccel accel, EvidenceProfile profile) {
        return switch (accel) {
            case NVENC -> String.format(
                    Locale.ROOT,
                    "scale_cuda=w=%d:h=%d:interp_algo=lanczos:format=nv12:passthrough=0,setsar=1",
                    profile.maxWidth,
                    profile.maxHeight);
            case VAAPI -> String.format(
                    Locale.ROOT,
                    "scale_vaapi=w=%d:h=%d:format=nv12,setsar=1",
                    profile.maxWidth,
                    profile.maxHeight);
            case QSV -> String.format(
                    Locale.ROOT,
                    "scale_qsv=w=%d:h=%d:format=nv12,setsar=1",
                    profile.maxWidth,
                    profile.maxHeight);
            case VIDEOTOOLBOX, CPU_LIBX264 -> String.format(
                    Locale.ROOT,
                    "scale=w=%d:h=%d:force_original_aspect_ratio=decrease:flags=lanczos,setsar=1",
                    profile.maxWidth,
                    profile.maxHeight);
        };
    }

    private static boolean usesHardwareSurfaceOutput(HwAccel accel) {
        return accel == HwAccel.NVENC || accel == HwAccel.VAAPI || accel == HwAccel.QSV;
    }

    /**
     * Builds a fixed-argv, zero-shell FFmpeg command for a failure-replay GIF89a.
     *
     * @param ffmpegBin path to the FFmpeg executable
     * @param inputPath input media file path
     * @param outputGifPath output GIF89a file path
     * @param startMs clip start offset in milliseconds
     * @param durationMs clip duration in milliseconds ({@code (0, 15000]})
     * @param maxWidth maximum output GIF width in pixels ({@code [160, 1280]})
     * @param fps target GIF frame rate ({@code [5, 20]})
     * @return immutable argv list for {@link ProcessBuilder}
     */
    public static List<String> buildFailureReplayGifArgv(
            Path ffmpegBin,
            Path inputPath,
            Path outputGifPath,
            long startMs,
            long durationMs,
            int maxWidth,
            int fps
    ) {
        Objects.requireNonNull(ffmpegBin, "ffmpegBin");
        Objects.requireNonNull(inputPath, "inputPath");
        Objects.requireNonNull(outputGifPath, "outputGifPath");
        if (startMs < 0L || durationMs <= 0L || durationMs > 15_000L) {
            throw new IllegalArgumentException("Invalid GIF replay window");
        }
        if (maxWidth < 160 || maxWidth > 1280 || fps < 5 || fps > 20) {
            throw new IllegalArgumentException("Invalid GIF dimensions or fps");
        }
        String startSec = String.format(Locale.ROOT, "%.3f", startMs / 1000.0d);
        String durSec = String.format(Locale.ROOT, "%.3f", durationMs / 1000.0d);
        String filter = String.format(
                Locale.ROOT,
                "fps=%d,scale=%d:-1:flags=lanczos,split[s0][s1];[s0]palettegen=max_colors=128[p];[s1][p]paletteuse=dither=bayer",
                fps,
                maxWidth
        );
        return List.of(
                ffmpegBin.toString(),
                "-nostdin",
                "-hide_banner",
                "-loglevel", "error",
                "-protocol_whitelist", "file,pipe",
                "-ss", startSec,
                "-t", durSec,
                "-i", inputPath.toString(),
                "-vf", filter,
                "-loop", "0",
                "-y",
                outputGifPath.toString()
        );
    }

    /**
     * Pure-JDK verifier for ISO-BMFF MP4 ({@code ftyp} + {@code moov} before {@code mdat}).
     *
     * @param bytes raw MP4 payload bytes
     * @param capBytes maximum permitted artifact size in bytes
     * @return verification result detailing validity and fast-start status
     */
    public static ContainerCheckResult verifyMp4Bytes(byte[] bytes, long capBytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length > capBytes) {
            return mp4Check(false, bytes.length, false, "exceeds_byte_cap");
        }
        if (bytes.length < 16) {
            return mp4Check(false, bytes.length, false, "truncated_header");
        }
        Mp4BoxScan scan = scanMp4Boxes(bytes);
        if (scan.invalidBoxSize()) {
            return mp4Check(false, bytes.length, false, "invalid_box_size");
        }
        if (!scan.hasFtyp()) {
            return mp4Check(false, bytes.length, false, "missing_ftyp");
        }
        if (scan.moovOffset() < 0) {
            return mp4Check(false, bytes.length, false, "missing_moov");
        }
        boolean fastStart = scan.mdatOffset() < 0 || scan.moovOffset() < scan.mdatOffset();
        return mp4Check(fastStart, bytes.length, fastStart, fastStart ? "ok" : "moov_after_mdat");
    }

    private record Mp4BoxScan(boolean hasFtyp, int moovOffset, int mdatOffset, boolean invalidBoxSize) {
    }

    private static long readBoxSize(ByteBuffer buf, int pos, int len) {
        long size = Integer.toUnsignedLong(buf.getInt(pos));
        if (size == 0L) {
            return 0L;
        }
        if (size == 1L) {
            if (len - pos < 16) {
                return -1L;
            }
            long largeSize = buf.getLong(pos + 8);
            return (largeSize >= 16L && largeSize <= (long) (len - pos)) ? largeSize : -1L;
        }
        return (size >= 8L && size <= (long) (len - pos)) ? size : -1L;
    }

    private static Mp4BoxScan scanMp4Boxes(byte[] bytes) {
        boolean hasFtyp = false;
        int moovOffset = -1;
        int mdatOffset = -1;
        int pos = 0;
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        while (bytes.length - pos >= 8) {
            long size = readBoxSize(buf, pos, bytes.length);
            if (size < 0L) {
                return new Mp4BoxScan(hasFtyp, moovOffset, mdatOffset, true);
            }
            String type = new String(bytes, pos + 4, 4, StandardCharsets.US_ASCII);
            hasFtyp |= pos == 0 && "ftyp".equals(type);
            if (moovOffset < 0 && "moov".equals(type)) {
                moovOffset = pos;
            }
            if (mdatOffset < 0 && "mdat".equals(type)) {
                mdatOffset = pos;
            }
            if (size == 0L) {
                break;
            }
            pos += (int) size;
        }
        return new Mp4BoxScan(hasFtyp, moovOffset, mdatOffset, false);
    }

    private static ContainerCheckResult mp4Check(boolean valid, int sizeBytes, boolean fastStart, String reason) {
        return new ContainerCheckResult(valid, "mp4", sizeBytes, fastStart, 0, 0, reason);
    }

    /**
     * Pure-JDK verifier for {@code GIF89a} header, dimensions, and byte cap.
     *
     * @param bytes raw GIF payload bytes
     * @param capBytes maximum permitted artifact size in bytes
     * @param maxWidth maximum permitted GIF width in pixels
     * @return verification result detailing validity and parsed dimensions
     */
    public static ContainerCheckResult verifyGif89aBytes(byte[] bytes, long capBytes, int maxWidth) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length > capBytes) {
            return new ContainerCheckResult(false, "gif89a", bytes.length, false, 0, 0, "exceeds_byte_cap");
        }
        if (bytes.length < 13) {
            return new ContainerCheckResult(false, "gif89a", bytes.length, false, 0, 0, "truncated_header");
        }
        byte[] sig = Arrays.copyOfRange(bytes, 0, 6);
        if (!"GIF89a".equals(new String(sig, StandardCharsets.US_ASCII))) {
            return new ContainerCheckResult(false, "gif89a", bytes.length, false, 0, 0, "invalid_gif_signature");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int width = Short.toUnsignedInt(buf.getShort(6));
        int height = Short.toUnsignedInt(buf.getShort(8));
        if (width <= 0 || height <= 0 || width > maxWidth) {
            return new ContainerCheckResult(false, "gif89a", bytes.length, false, width, height, "invalid_gif_dimensions");
        }
        return new ContainerCheckResult(true, "gif89a", bytes.length, false, width, height, "ok");
    }

    /**
     * Writes bytes atomically to a non-symlink regular file without clobbering existing symlinks.
     *
     * @param destination target regular file path
     * @param payload bytes to write atomically
     * @return {@code destination} after atomic rename
     * @throws IOException if the target is a symlink, has no parent, or file I/O fails
     */
    public static Path writeAtomicNoFollow(Path destination, byte[] payload) throws IOException {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(payload, "payload");
        if (Files.isSymbolicLink(destination)) {
            throw new IOException("Refusing to write through symlink: " + destination);
        }
        Path parent = destination.toAbsolutePath().getParent();
        if (parent == null) {
            throw new IOException("Destination has no parent directory");
        }
        Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent, ".vsk-evidence-", ".tmp");
        boolean moved = false;
        try {
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystem
            }
            Files.write(tmp, payload);
            Files.move(tmp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            moved = true;
            return destination;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }
}
