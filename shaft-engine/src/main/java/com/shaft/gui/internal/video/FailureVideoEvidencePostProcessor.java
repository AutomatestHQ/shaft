package com.shaft.gui.internal.video;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-{@link ProcessBuilder} (zero-shell) post-failure video smart-cut, 3x2 {@code look} contact
 * sheet renderer, and 3-state VDC ({@code measured | not_measured | unverified}) receipt generator
 * (#8612 / #8613). Auto-skips cleanly when {@code ffmpeg}/{@code ffprobe} are absent from PATH.
 */
public final class FailureVideoEvidencePostProcessor {
    /** System property toggling optional post-failure video evidence processing. */
    public static final String ENABLED_PROPERTY = "shaft.video.evidencePostProcess.enabled";

    private static final double DEFAULT_PRE_ROLL_SEC = 8.0;
    private static final double DEFAULT_POST_ROLL_SEC = 2.0;
    private static final long DEFAULT_TIMEOUT_SEC = 30L;
    private static final int LOOK_SHEET_WIDTH = 1280;
    private static final int MAX_STREAM_BYTES = 2 * 1024 * 1024;
    private static final Pattern DURATION_RE = Pattern.compile("\"duration\"\\s*:\\s*\"?([0-9.]+)\"?");
    private static final Pattern CODEC_RE = Pattern.compile("\"codec_name\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern PIX_FMT_RE = Pattern.compile("\"pix_fmt\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern COLOR_TRANSFER_RE = Pattern.compile("\"color_transfer\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern WIDTH_RE = Pattern.compile("\"width\"\\s*:\\s*(\\d+)");
    private static final Pattern HEIGHT_RE = Pattern.compile("\"height\"\\s*:\\s*(\\d+)");
    private static final Pattern STREAM_TYPE_RE = Pattern.compile("\"codec_type\"\\s*:\\s*\"([^\"]+)\"");

    /** Abstraction over {@link ProcessBuilder} for deterministic unit testing without shelling out. */
    @FunctionalInterface
    public interface CommandExecutor {
        /**
         * Executes an argv command with a hard timeout.
         *
         * @param command    executable and arguments (never passed through a shell)
         * @param timeoutSec maximum seconds to wait
         * @return exit status, stdout/stderr text, and timeout flag
         */
        CommandOutput execute(List<String> command, long timeoutSec);
    }

    /** Process execution output returned by {@link CommandExecutor}. */
    public record CommandOutput(int exitCode, String stdout, String stderr, boolean timedOut) {
    }

    /** Probe metadata extracted from {@code ffprobe}. */
    public record ProbeMetadata(
            double durationSec,
            String codec,
            String pixelFormat,
            String colorTransfer,
            int width,
            int height,
            boolean hasAudio,
            int streamCount) {
        /** True when PQ (smpte2084) or HLG (arib-std-b67) HDR transfer is detected. */
        public boolean isHdr() {
            String lower = colorTransfer.toLowerCase(Locale.ROOT);
            return "smpte2084".equals(lower) || "arib-std-b67".equals(lower);
        }
    }

    /** Single VDC verification entry ({@code measured} or {@code not_measured}). */
    public record VerificationCheck(String name, String state, boolean passed, String detail) {
    }

    /** Structured outcome returned by {@link #processFailureVideo}. */
    public record PostProcessResult(
            String status,
            String errorKind,
            @Nullable Path clipPath,
            @Nullable Path lookSheetPath,
            @Nullable Path vdcReceiptPath,
            String outputIdentity,
            List<VerificationCheck> verification,
            List<String> unverified) {
        /** Defensive copy constructor. */
        public PostProcessResult {
            verification = verification == null ? List.of() : List.copyOf(verification);
            unverified = unverified == null ? List.of() : List.copyOf(unverified);
        }
    }

    private final String ffmpegBinary;
    private final String ffprobeBinary;
    private final CommandExecutor executor;
    private final long timeoutSec;

    /** Creates a post-processor backed by system {@code ffmpeg}/{@code ffprobe} via {@link ProcessBuilder}. */
    public FailureVideoEvidencePostProcessor() {
        this("ffmpeg", "ffprobe", FailureVideoEvidencePostProcessor::runProcess, DEFAULT_TIMEOUT_SEC);
    }

    /** Creates a post-processor with custom binaries, executor, and timeout for testing. */
    public FailureVideoEvidencePostProcessor(
            String ffmpegBinary,
            String ffprobeBinary,
            CommandExecutor executor,
            long timeoutSec) {
        this.ffmpegBinary = Objects.requireNonNull(ffmpegBinary, "ffmpegBinary");
        this.ffprobeBinary = Objects.requireNonNull(ffprobeBinary, "ffprobeBinary");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.timeoutSec = timeoutSec > 0 ? timeoutSec : DEFAULT_TIMEOUT_SEC;
    }

    /**
     * Reports 3-state ({@code available | missing | unknown}) capability status for {@code ffmpeg} / {@code ffprobe}.
     *
     * @return {@code "available"}, {@code "missing"}, or {@code "unknown"}
     */
    public String probeToolchainState() {
        CommandOutput ffOut = executor.execute(List.of(ffmpegBinary, "-version"), 5L);
        CommandOutput prOut = executor.execute(List.of(ffprobeBinary, "-version"), 5L);
        if (ffOut.timedOut() || prOut.timedOut()) {
            return "unknown";
        }
        if (ffOut.exitCode() == 0 && prOut.exitCode() == 0) {
            return "available";
        }
        return "missing";
    }

    /**
     * Processes a failure video into a trimmed clip, 3x2 {@code look} contact sheet PNG, and VDC JSON receipt.
     * Passing a negative {@code failureTimeSec} sentinel (e.g. {@code -1.0}) anchors the cut to the
     * tail of the recording ({@code sourceMeta.durationSec()}).
     *
     * @param inputVideo     source recording path
     * @param outputDir      destination directory for derived evidence artifacts
     * @param testId         sanitized test identifier
     * @param failureTimeSec finite failure timestamp in seconds (negative = tail sentinel)
     * @param expectedClipId optional expected {@code size:mtimeNs} identity check (nullable)
     * @return structured result with status, paths, identity, and 3-state VDC checks
     * @throws IOException when filesystem validation or receipt writing fails
     */
    public PostProcessResult processFailureVideo(
            Path inputVideo,
            Path outputDir,
            String testId,
            double failureTimeSec,
            @Nullable String expectedClipId) throws IOException {
        if (!Double.isFinite(failureTimeSec)) {
            throw new IllegalArgumentException("failureTimeSec must be finite, got: " + failureTimeSec);
        }
        Path realInput = validateRegularInput(inputVideo);
        String safeId = sanitizeId(testId);
        Path realOutDir = prepareOutputDir(outputDir);
        Path clipOut = realOutDir.resolve(safeId + "-failure-clip.mp4");
        Path lookOut = realOutDir.resolve(safeId + "-look-3x2.png");
        Path receiptOut = realOutDir.resolve(safeId + "-vdc-evidence.json");
        assertSafeOutputTarget(realInput, clipOut);
        assertSafeOutputTarget(realInput, lookOut);
        assertSafeOutputTarget(realInput, receiptOut);

        if (!"available".equals(probeToolchainState())) {
            return skippedUnavailable(clipOut, lookOut, receiptOut);
        }
        ProbeMetadata sourceMeta = probeVideo(realInput);
        if (sourceMeta == null) {
            return failedResult("not_measured", "probe_failed", clipOut, lookOut, receiptOut,
                    List.of(new VerificationCheck("source_probe", "not_measured", false, "ffprobe could not read source")));
        }
        double anchorSec = failureTimeSec < 0.0 ? Math.max(0.0, sourceMeta.durationSec()) : failureTimeSec;
        double startSec = Math.max(0.0, anchorSec - DEFAULT_PRE_ROLL_SEC);
        double endSec = sourceMeta.durationSec() > 0
                ? Math.min(sourceMeta.durationSec(), anchorSec + DEFAULT_POST_ROLL_SEC)
                : startSec + DEFAULT_PRE_ROLL_SEC + DEFAULT_POST_ROLL_SEC;
        PostProcessResult cutFailure = cutFailureWindow(realInput, clipOut, startSec, Math.max(0.5, endSec - startSec));
        if (cutFailure != null) {
            return cutFailure;
        }
        boolean hasDrawtext = supportsDrawtext();
        PostProcessResult lookFailure = renderLookSheet(clipOut, lookOut, sourceMeta.isHdr(), hasDrawtext);
        if (lookFailure != null) {
            return lookFailure;
        }
        return verifyAndWriteReceipt(clipOut, lookOut, receiptOut, expectedClipId);
    }

    /** Computes deterministic {@code {size}:{mtime_ns}} file identity. */
    public static String computeOutputIdentity(Path file) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        long ns = attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS);
        return attrs.size() + ":" + ns;
    }

    private @Nullable PostProcessResult cutFailureWindow(Path input, Path clipOut, double startSec, double spanSec)
            throws IOException {
        List<String> cmd = List.of(
                ffmpegBinary, "-nostdin", "-y",
                "-protocol_whitelist", "file",
                "-ss", formatSeconds(startSec),
                "-t", formatSeconds(spanSec),
                "-i", input.toString(),
                "-c", "copy",
                clipOut.toString());
        CommandOutput out = executor.execute(cmd, timeoutSec);
        if (out.timedOut()) {
            Files.deleteIfExists(clipOut);
            return failedResult("failed", "timeout", clipOut, null, null,
                    List.of(new VerificationCheck("smart_cut", "not_measured", false, "ffmpeg timed out")));
        }
        if (out.exitCode() != 0) {
            Files.deleteIfExists(clipOut);
            return failedResult("failed", "ffmpeg_error", clipOut, null, null,
                    List.of(new VerificationCheck("smart_cut", "not_measured", false, "ffmpeg exit " + out.exitCode())));
        }
        return null;
    }

    private @Nullable PostProcessResult renderLookSheet(Path clipPath, Path lookOut, boolean hdr, boolean drawtext)
            throws IOException {
        String filter = buildLookFilter(hdr, drawtext);
        List<String> cmd = List.of(
                ffmpegBinary, "-nostdin", "-y",
                "-protocol_whitelist", "file",
                "-i", clipPath.toString(),
                "-frames:v", "1",
                "-vf", filter,
                lookOut.toString());
        CommandOutput out = executor.execute(cmd, timeoutSec);
        if (out.timedOut()) {
            Files.deleteIfExists(lookOut);
            return failedResult("failed", "timeout", clipPath, lookOut, null,
                    List.of(new VerificationCheck("look_sheet", "not_measured", false, "look sheet timed out")));
        }
        if (out.exitCode() != 0) {
            Files.deleteIfExists(lookOut);
            return failedResult("failed", "ffmpeg_error", clipPath, lookOut, null,
                    List.of(new VerificationCheck("look_sheet", "not_measured", false, "look exit " + out.exitCode())));
        }
        return null;
    }

    static String buildLookFilter(boolean hdr, boolean hasDrawtext) {
        StringBuilder vf = new StringBuilder();
        if (hdr) {
            vf.append("zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=hable,zscale=t=bt709:m=bt709:r=tv,format=yuv420p,");
        }
        vf.append("scale=").append(LOOK_SHEET_WIDTH / 3).append(":-1");
        if (hasDrawtext) {
            vf.append(",drawtext=text='%{pts\\:hms}':x=8:y=8:fontsize=14:fontcolor=white:box=1:boxcolor=black@0.6");
        }
        vf.append(",tile=3x2");
        return vf.toString();
    }

    private PostProcessResult verifyAndWriteReceipt(
            Path clipOut, Path lookOut, Path receiptOut, @Nullable String expectedClipId) throws IOException {
        List<VerificationCheck> checks = new ArrayList<>();
        List<String> unverified = List.of("visual_layout_correctness", "element_occlusion_judgement");
        String identity = readIdentityIfPresent(clipOut);
        VerificationCheck clipCheck = buildClipCheck(probeVideo(clipOut));
        VerificationCheck lookCheck = buildLookCheck(probeVideo(lookOut));
        checks.add(clipCheck);
        checks.add(lookCheck);
        boolean identityOk = appendIdentityCheck(checks, expectedClipId, identity);
        boolean allPassed = clipCheck.passed() && lookCheck.passed() && identityOk;
        String status = resolveStatus(allPassed, identityOk);
        String errKind = allPassed ? "" : status;
        writeReceiptJson(receiptOut, status, identity, checks, unverified);
        return new PostProcessResult(status, errKind, clipOut, lookOut, receiptOut, identity, checks, unverified);
    }

    private static String readIdentityIfPresent(Path clipOut) throws IOException {
        return Files.isRegularFile(clipOut, LinkOption.NOFOLLOW_LINKS) ? computeOutputIdentity(clipOut) : "";
    }

    private static VerificationCheck buildClipCheck(@Nullable ProbeMetadata clipMeta) {
        boolean readable = clipMeta != null && clipMeta.streamCount() > 0;
        String detail = readable
                ? clipMeta.width() + "x" + clipMeta.height() + " streams=" + clipMeta.streamCount()
                : "ffprobe could not verify clip";
        return new VerificationCheck("clip_stream_probe", readable ? "measured" : "not_measured", readable, detail);
    }

    private static VerificationCheck buildLookCheck(@Nullable ProbeMetadata lookMeta) {
        boolean readable = lookMeta != null && lookMeta.width() > 0;
        String detail = readable ? lookMeta.width() + "x" + lookMeta.height() : "ffprobe could not verify look sheet";
        return new VerificationCheck("look_sheet_probe", readable ? "measured" : "not_measured", readable, detail);
    }

    private static boolean appendIdentityCheck(
            List<VerificationCheck> checks, @Nullable String expectedClipId, String identity) {
        if (expectedClipId == null || expectedClipId.isBlank()) {
            return true;
        }
        boolean matched = expectedClipId.equals(identity);
        String detail = matched ? identity : "expected=" + expectedClipId + " actual=" + identity;
        checks.add(new VerificationCheck("output_identity", matched ? "measured" : "not_measured", matched, detail));
        return matched;
    }

    private static String resolveStatus(boolean allPassed, boolean identityOk) {
        if (allPassed) {
            return "ok";
        }
        return identityOk ? "not_measured" : "identity_mismatch";
    }

    private @Nullable ProbeMetadata probeVideo(Path file) {
        List<String> cmd = List.of(
                ffprobeBinary,
                "-v", "error",
                "-protocol_whitelist", "file",
                "-show_format",
                "-show_streams",
                "-of", "json",
                file.toString());
        CommandOutput out = executor.execute(cmd, timeoutSec);
        if (out.timedOut() || out.exitCode() != 0 || out.stdout().isBlank()) {
            return null;
        }
        return parseProbeJson(out.stdout());
    }

    static @Nullable ProbeMetadata parseProbeJson(String json) {
        double duration = parseDouble(DURATION_RE, json);
        String codec = parseGroup(CODEC_RE, json, "");
        String pixFmt = parseGroup(PIX_FMT_RE, json, "");
        String transfer = parseGroup(COLOR_TRANSFER_RE, json, "");
        int width = parseInt(WIDTH_RE, json);
        int height = parseInt(HEIGHT_RE, json);
        boolean hasAudio = false;
        int streams = 0;
        Matcher m = STREAM_TYPE_RE.matcher(json);
        while (m.find()) {
            streams++;
            if ("audio".equalsIgnoreCase(m.group(1))) {
                hasAudio = true;
            }
        }
        if (streams == 0 && width <= 0 && duration <= 0.0) {
            return null;
        }
        return new ProbeMetadata(duration, codec, pixFmt, transfer, width, height, hasAudio, streams);
    }

    private boolean supportsDrawtext() {
        CommandOutput out = executor.execute(List.of(ffmpegBinary, "-nostdin", "-hide_banner", "-filters"), 5L);
        return !out.timedOut() && out.exitCode() == 0 && out.stdout().contains("drawtext");
    }

    private static Path validateRegularInput(Path inputVideo) throws IOException {
        Objects.requireNonNull(inputVideo, "inputVideo");
        String raw = inputVideo.toString();
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("://") || lower.endsWith(".m3u8") || lower.endsWith(".pls")) {
            throw new IllegalArgumentException("Refusing URL or playlist input: " + raw);
        }
        if (Files.isSymbolicLink(inputVideo)) {
            throw new IllegalArgumentException("Refusing symlink input video: " + raw);
        }
        Path real = inputVideo.toRealPath(LinkOption.NOFOLLOW_LINKS);
        BasicFileAttributes attrs = Files.readAttributes(real, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile()) {
            throw new IllegalArgumentException("Input video must be a regular file: " + real);
        }
        return real;
    }

    private static Path prepareOutputDir(Path outputDir) throws IOException {
        Path normalized = Objects.requireNonNull(outputDir, "outputDir").toAbsolutePath().normalize();
        if (Files.isSymbolicLink(normalized)) {
            throw new IllegalArgumentException("Refusing symlink output directory: " + normalized);
        }
        Files.createDirectories(normalized);
        return normalized.toRealPath(LinkOption.NOFOLLOW_LINKS);
    }

    private static void assertSafeOutputTarget(Path realInput, Path outputFile) throws IOException {
        if (Files.isSymbolicLink(outputFile)) {
            throw new IllegalArgumentException("Refusing symlink output target: " + outputFile);
        }
        if (realInput.equals(outputFile.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("output_is_input: output path equals input video");
        }
        if (Files.exists(outputFile, LinkOption.NOFOLLOW_LINKS) && Files.isSameFile(realInput, outputFile)) {
            throw new IllegalArgumentException("output_is_input: output path resolves to input video");
        }
    }

    private static PostProcessResult skippedUnavailable(Path clipOut, Path lookOut, Path receiptOut) {
        return new PostProcessResult(
                "skipped_ffmpeg_unavailable",
                "",
                clipOut,
                lookOut,
                receiptOut,
                "",
                List.of(new VerificationCheck("ffmpeg_toolchain", "not_measured", false, "ffmpeg/ffprobe unavailable")),
                List.of("visual_layout_correctness", "element_occlusion_judgement"));
    }

    private static PostProcessResult failedResult(
            String status, String errorKind, @Nullable Path clipOut, @Nullable Path lookOut, @Nullable Path receiptOut,
            List<VerificationCheck> checks) {
        return new PostProcessResult(
                status, errorKind, clipOut, lookOut, receiptOut, "",
                checks, List.of("visual_layout_correctness", "element_occlusion_judgement"));
    }

    private static void writeReceiptJson(
            Path receiptOut, String status, String identity,
            List<VerificationCheck> checks, List<String> unverified) throws IOException {
        if (Files.isSymbolicLink(receiptOut)) {
            throw new IOException("Refusing symlink receipt target: " + receiptOut);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"outputIdentity\": \"").append(escapeJson(identity)).append("\",\n");
        sb.append("  \"verification\": [");
        for (int i = 0; i < checks.size(); i++) {
            VerificationCheck c = checks.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("\n    {\"name\": \"").append(escapeJson(c.name()))
                    .append("\", \"state\": \"").append(escapeJson(c.state()))
                    .append("\", \"passed\": ").append(c.passed())
                    .append(", \"detail\": \"").append(escapeJson(c.detail())).append("\"}");
        }
        sb.append("\n  ],\n  \"unverified\": [");
        for (int i = 0; i < unverified.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('"').append(escapeJson(unverified.get(i))).append('"');
        }
        sb.append("]\n}\n");
        Files.writeString(receiptOut, sb.toString(), StandardCharsets.UTF_8);
    }

    private static CommandOutput runProcess(List<String> command, long timeoutSec) {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            process = pb.start();
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
                // Best-effort EOF on child stdin.
            }
            InputStream stdoutStream = process.getInputStream();
            InputStream stderrStream = process.getErrorStream();
            CompletableFuture<String> stdoutFuture = CompletableFuture.supplyAsync(() -> readBounded(stdoutStream));
            CompletableFuture<String> stderrFuture = CompletableFuture.supplyAsync(() -> readBounded(stderrStream));
            boolean done = process.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!done) {
                process.destroyForcibly();
                return new CommandOutput(-1, awaitFuture(stdoutFuture), awaitFuture(stderrFuture), true);
            }
            return new CommandOutput(process.exitValue(), awaitFuture(stdoutFuture), awaitFuture(stderrFuture), false);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new CommandOutput(-1, "", "interrupted", true);
        } catch (IOException ex) {
            return new CommandOutput(-1, "", ex.getMessage() == null ? "io_error" : ex.getMessage(), false);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static String readBounded(InputStream stream) {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (total < MAX_STREAM_BYTES) {
                    int toWrite = Math.min(n, MAX_STREAM_BYTES - total);
                    out.write(buf, 0, toWrite);
                    total += toWrite;
                }
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }

    private static String awaitFuture(CompletableFuture<String> future) {
        try {
            return future.get(2L, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String sanitizeId(String raw) {
        String safe = (raw == null ? "test" : raw).replaceAll("[^A-Za-z0-9._-]", "_");
        return safe.isBlank() ? "test" : safe;
    }

    private static String formatSeconds(double sec) {
        return String.format(Locale.ROOT, "%.3f", Math.max(0.0, sec));
    }

    private static String parseGroup(Pattern pattern, String input, String fallback) {
        Matcher m = pattern.matcher(input);
        return m.find() ? m.group(1) : fallback;
    }

    private static int parseInt(Pattern pattern, String input) {
        Matcher m = pattern.matcher(input);
        if (!m.find()) {
            return 0;
        }
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static double parseDouble(Pattern pattern, String input) {
        Matcher m = pattern.matcher(input);
        if (!m.find()) {
            return 0.0;
        }
        try {
            double val = Double.parseDouble(m.group(1));
            return Double.isFinite(val) ? val : 0.0;
        } catch (NumberFormatException ignored) {
            return 0.0;
        }
    }

    private static String escapeJson(String raw) {
        return raw.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }
}
