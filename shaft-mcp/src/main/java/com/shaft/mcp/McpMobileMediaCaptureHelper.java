package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure-JDK deterministic mobile screenshot, screen-recording, and animated-GIF capture helper
 * hooks supporting {@code adb exec-out screencap -p}, {@code adb shell screenrecord}, and
 * {@code xcrun simctl io booted screenshot|recordVideo} with zero extra Maven dependencies.
 */
final class McpMobileMediaCaptureHelper {
    static final int DEFAULT_RECORD_DURATION_SECONDS = 15;
    static final int MIN_RECORD_DURATION_SECONDS = 1;
    static final int MAX_RECORD_DURATION_SECONDS = 180;
    static final int MIN_GIF_FRAMES = 1;
    static final int MAX_GIF_FRAMES = 30;
    static final int MIN_GIF_DELAY_MS = 50;
    static final int MAX_GIF_DELAY_MS = 5000;
    private static final Duration CAPTURE_TIMEOUT = Duration.ofSeconds(15);
    private static final int MAX_STDOUT_BYTES = 32 * 1024 * 1024;
    private static final int MAX_STDERR_BYTES = 64 * 1024;
    private static final byte[] PNG_HEADER_BYTES = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private McpMobileMediaCaptureHelper() {
        throw new IllegalStateException("Utility class");
    }

    /** Binary-safe process execution result for stdout image streams (e.g. {@code adb exec-out screencap -p}). */
    static final class BinaryProcessResult {
        private final int exitCode;
        private final byte[] stdout;
        private final String stderr;
        private final boolean timedOut;

        BinaryProcessResult(int exitCode, byte @Nullable [] stdout, @Nullable String stderr, boolean timedOut) {
            this.exitCode = exitCode;
            this.stdout = stdout == null ? new byte[0] : stdout.clone();
            this.stderr = stderr == null ? "" : stderr;
            this.timedOut = timedOut;
        }

        int exitCode() {
            return exitCode;
        }

        byte[] stdout() {
            return stdout.clone();
        }

        String stderr() {
            return stderr;
        }

        boolean timedOut() {
            return timedOut;
        }
    }

    /** Testable binary capture runner seam delegating process spawn to {@link McpProcessRunner}. */
    @FunctionalInterface
    interface BinaryCaptureRunner {
        BinaryProcessResult runBinary(
                List<String> command, Path workingDirectory, Map<String, String> environment, Duration timeout);

        static BinaryCaptureRunner via(McpProcessRunner processRunner) {
            return (command, workingDirectory, environment, timeout) ->
                    runBinaryViaProcessRunner(processRunner, command, workingDirectory, environment, timeout);
        }
    }

    static List<String> screenshotCommand(
            @Nullable String platform,
            @Nullable String target,
            @Nullable Path outputPath,
            @Nullable String osName,
            @Nullable Map<String, String> env,
            @Nullable Path userHome) {
        String resolvedPlatform = normalizePlatform(platform);
        String safeTarget = sanitizeOptionalTarget(target);
        if ("Android".equals(resolvedPlatform)) {
            return targetedAdb(safeTarget, osName, env, userHome, "exec-out", "screencap", "-p");
        }
        String destination = outputPath == null
                ? "screenshot.png"
                : requireSafePositional(outputPath.toString(), "outputPath");
        return List.of("xcrun", "simctl", "io", textOrDefault(safeTarget, "booted"), "screenshot", destination);
    }

    static List<String> recordVideoCommand(
            String platform,
            @Nullable String target,
            String outputTarget,
            int durationSeconds,
            @Nullable String osName,
            @Nullable Map<String, String> env,
            @Nullable Path userHome) {
        String resolvedPlatform = normalizePlatform(platform);
        String safeTarget = sanitizeOptionalTarget(target);
        String dest = requireSafePositional(outputTarget, "outputTarget");
        int bounded = clamp(durationSeconds <= 0 ? DEFAULT_RECORD_DURATION_SECONDS : durationSeconds,
                MIN_RECORD_DURATION_SECONDS, MAX_RECORD_DURATION_SECONDS);
        if ("Android".equals(resolvedPlatform)) {
            return targetedAdb(safeTarget, osName, env, userHome,
                    "shell", "screenrecord", "--time-limit", Integer.toString(bounded), dest);
        }
        return List.of("xcrun", "simctl", "io", textOrDefault(safeTarget, "booted"),
                "recordVideo", "--codec=h264", "--force", dest);
    }

    static Map<String, Object> captureScreenshot(
            String platform,
            @Nullable String target,
            @Nullable Path outputPath,
            McpProcessRunner processRunner,
            BinaryCaptureRunner binaryRunner,
            Path workingDirectory,
            @Nullable String osName,
            @Nullable Map<String, String> env,
            @Nullable Path userHome) {
        if (outputPath == null) {
            throw new IllegalArgumentException("outputPath must not be null.");
        }
        String resolvedPlatform = normalizePlatform(platform);
        List<String> cmd = screenshotCommand(resolvedPlatform, target, outputPath, osName, env, userHome);
        if ("Android".equals(resolvedPlatform)) {
            return captureAndroidScreenshot(cmd, outputPath, binaryRunner, workingDirectory);
        }
        return captureIosScreenshot(cmd, outputPath, processRunner, workingDirectory);
    }

    private static Map<String, Object> captureAndroidScreenshot(
            List<String> cmd, Path outputPath, BinaryCaptureRunner binaryRunner, Path workingDirectory) {
        BinaryProcessResult res;
        try {
            res = binaryRunner.runBinary(cmd, workingDirectory, Map.of(), CAPTURE_TIMEOUT);
        } catch (RuntimeException ex) {
            return failureMap("Android", "screenshot", cmd, outputPath,
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
        byte[] png = res.stdout();
        if (res.exitCode() != 0 || res.timedOut() || !hasPngSignature(png)) {
            String reason = res.stderr().isBlank()
                    ? "adb exec-out screencap did not return valid PNG bytes"
                    : res.stderr();
            return failureMap("Android", "screenshot", cmd, outputPath, reason);
        }
        try {
            writeBytes(outputPath, png);
        } catch (IOException ex) {
            return failureMap("Android", "screenshot", cmd, outputPath, ex.getMessage());
        }
        return mediaResult("Android", "screenshot", true, res.exitCode(), cmd, outputPath, png.length, "");
    }

    private static Map<String, Object> captureIosScreenshot(
            List<String> cmd, Path outputPath, McpProcessRunner processRunner, Path workingDirectory) {
        try {
            Path parent = outputPath.toAbsolutePath().normalize().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            McpProcessRunner.ProcessResult res = processRunner.run(cmd, workingDirectory, Map.of(), CAPTURE_TIMEOUT);
            boolean fileOk = res.exitCode() == 0 && !res.timedOut() && Files.isRegularFile(outputPath);
            long size = fileOk ? Files.size(outputPath) : 0L;
            boolean ok = fileOk && size >= PNG_HEADER_BYTES.length && hasPngFileHeader(outputPath);
            String stderr = ok ? res.stderr() : (res.stderr().isBlank()
                    ? "xcrun simctl screenshot did not produce a valid PNG file"
                    : res.stderr());
            return mediaResult("iOS", "screenshot", ok, res.exitCode(), cmd, outputPath, ok ? size : 0L, stderr);
        } catch (IOException | RuntimeException ex) {
            return failureMap("iOS", "screenshot", cmd, outputPath,
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
    }

    private static boolean hasPngFileHeader(Path file) throws IOException {
        byte[] header = new byte[PNG_HEADER_BYTES.length];
        try (InputStream in = Files.newInputStream(file)) {
            int offset = 0;
            while (offset < header.length) {
                int read = in.read(header, offset, header.length - offset);
                if (read < 0) {
                    return false;
                }
                offset += read;
            }
        }
        return hasPngSignature(header);
    }

    static Map<String, Object> recordVideo(
            String platform,
            @Nullable String target,
            String outputTarget,
            int durationSeconds,
            McpProcessRunner processRunner,
            Path workingDirectory,
            @Nullable String osName,
            @Nullable Map<String, String> env,
            @Nullable Path userHome) {
        String resolvedPlatform = normalizePlatform(platform);
        int bounded = clamp(durationSeconds <= 0 ? DEFAULT_RECORD_DURATION_SECONDS : durationSeconds,
                MIN_RECORD_DURATION_SECONDS, MAX_RECORD_DURATION_SECONDS);
        List<String> cmd = recordVideoCommand(resolvedPlatform, target, outputTarget, bounded, osName, env, userHome);
        if ("iOS".equals(resolvedPlatform)) {
            return recordIosSimulatorVideo(cmd, outputTarget.trim(), bounded, processRunner, workingDirectory);
        }
        McpProcessRunner.ProcessResult res;
        try {
            res = processRunner.run(cmd, workingDirectory, Map.of(), Duration.ofSeconds(bounded + 15L));
        } catch (RuntimeException ex) {
            res = new McpProcessRunner.ProcessResult(
                    -1, "", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(), false);
        }
        return videoResult(resolvedPlatform, res.exitCode() == 0 && !res.timedOut(),
                res.exitCode(), bounded, outputTarget.trim(), cmd, res.stdout(), res.stderr());
    }

    /**
     * Records an iOS Simulator video for {@code durationSeconds}, then sends graceful {@code SIGINT}
     * so {@code xcrun simctl io ... recordVideo} finalizes the MP4 {@code moov} atom cleanly.
     */
    private static Map<String, Object> recordIosSimulatorVideo(
            List<String> cmd,
            String outputTarget,
            int boundedSeconds,
            McpProcessRunner processRunner,
            Path workingDirectory) {
        Process process;
        try {
            process = processRunner.start(cmd, workingDirectory, Map.of());
        } catch (RuntimeException ex) {
            return videoResult("iOS", false, -1, boundedSeconds, outputTarget, cmd, "",
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
        closeQuietly(process.getOutputStream());
        AtomicReference<DrainOutcome> stdoutRef = new AtomicReference<>(DrainOutcome.EMPTY);
        AtomicReference<DrainOutcome> stderrRef = new AtomicReference<>(DrainOutcome.EMPTY);
        Thread stdoutDrainer = startBoundedDrainer(process.getInputStream(), MAX_STDERR_BYTES, stdoutRef, "shaft-simrec-stdout");
        Thread stderrDrainer = startBoundedDrainer(process.getErrorStream(), MAX_STDERR_BYTES, stderrRef, "shaft-simrec-stderr");
        try {
            boolean exitedEarly = process.waitFor(boundedSeconds, TimeUnit.SECONDS);
            boolean gracefullyStopped = exitedEarly || stopSimulatorRecordingWithSigint(process, processRunner, workingDirectory);
            if (!gracefullyStopped) {
                terminateAndJoin(process, stdoutDrainer, stderrDrainer);
                return videoResult("iOS", false, -1, boundedSeconds, outputTarget, cmd,
                        drainOutcome(stdoutRef).asUtf8(), "xcrun simctl recordVideo did not exit cleanly after SIGINT");
            }
            joinQuietly(stdoutDrainer, 1000L);
            joinQuietly(stderrDrainer, 1000L);
            int code = process.exitValue();
            boolean ok = code == 0 || (!exitedEarly && code == 130);
            return videoResult("iOS", ok, code, boundedSeconds, outputTarget, cmd,
                    drainOutcome(stdoutRef).asUtf8(), drainOutcome(stderrRef).asUtf8());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            terminateAndJoin(process, stdoutDrainer, stderrDrainer);
            return videoResult("iOS", false, -1, boundedSeconds, outputTarget, cmd, "", "interrupted");
        }
    }

    private static boolean stopSimulatorRecordingWithSigint(
            Process process, McpProcessRunner processRunner, Path workingDirectory) throws InterruptedException {
        try {
            long pid = process.pid();
            if (pid > 0) {
                processRunner.run(List.of("kill", "-INT", Long.toString(pid)),
                        workingDirectory, Map.of(), Duration.ofSeconds(5));
            } else {
                process.destroy();
            }
        } catch (RuntimeException ignored) {
            process.destroy();
        }
        return process.waitFor(5L, TimeUnit.SECONDS);
    }

    private static Map<String, Object> videoResult(
            String platform, boolean ok, int exitCode, int durationSeconds,
            String outputTarget, List<String> cmd, String stdout, String stderr) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("platform", platform);
        out.put("action", "recordVideo");
        out.put("successful", ok);
        out.put("exitCode", exitCode);
        out.put("durationSeconds", durationSeconds);
        out.put("outputTarget", outputTarget);
        out.put("command", cmd);
        out.put("stdout", stdout);
        out.put("stderr", stderr);
        return out;
    }

    /**
     * Captures a bounded sequence of PNG frames and encodes them into a deterministic pure-JDK
     * looping animated GIF.
     */
    static Map<String, Object> captureAnimatedGif(
            String platform,
            @Nullable String target,
            @Nullable Path outputPath,
            int frameCount,
            int frameDelayMs,
            McpProcessRunner processRunner,
            BinaryCaptureRunner binaryRunner,
            Path workingDirectory,
            @Nullable String osName,
            @Nullable Map<String, String> env,
            @Nullable Path userHome) {
        if (outputPath == null) {
            throw new IllegalArgumentException("outputPath must not be null.");
        }
        String resolvedPlatform = normalizePlatform(platform);
        int framesRequested = clamp(frameCount, MIN_GIF_FRAMES, MAX_GIF_FRAMES);
        int delayMs = clamp(frameDelayMs, MIN_GIF_DELAY_MS, MAX_GIF_DELAY_MS);
        List<BufferedImage> images = new ArrayList<>();
        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory("shaft-mobile-gif-");
            for (int i = 0; i < framesRequested; i++) {
                Path frameFile = tempDir.resolve("frame-" + i + ".png");
                Map<String, Object> shot = captureScreenshot(resolvedPlatform, target, frameFile,
                        processRunner, binaryRunner, workingDirectory, osName, env, userHome);
                if (!Boolean.TRUE.equals(shot.get("successful"))) {
                    String errMsg = shot.get("stderr") == null ? "" : shot.get("stderr").toString();
                    return gifFailure(resolvedPlatform, outputPath, delayMs,
                            errMsg.isBlank() ? "frame capture failed" : errMsg);
                }
                BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(Files.readAllBytes(frameFile)));
                if (decoded == null) {
                    return gifFailure(resolvedPlatform, outputPath, delayMs, "captured frame could not be decoded as PNG");
                }
                images.add(decoded);
            }
            long bytes = writeAnimatedGif(images, delayMs, outputPath);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("platform", resolvedPlatform);
            out.put("action", "animatedGif");
            out.put("successful", true);
            out.put("frameCount", images.size());
            out.put("frameDelayMs", delayMs);
            out.put("outputPath", outputPath.toString());
            out.put("bytes", bytes);
            out.put("stderr", "");
            return out;
        } catch (IOException | RuntimeException ex) {
            return gifFailure(resolvedPlatform, outputPath, delayMs,
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        } finally {
            cleanupTempDir(tempDir);
        }
    }

    /**
     * Pure-JDK deterministic animated GIF encoder using {@link ImageIO}.
     *
     * @param frames       non-empty ordered frames
     * @param frameDelayMs inter-frame delay in milliseconds (rounded to centiseconds, minimum 10ms)
     * @param outputPath   destination {@code .gif} file
     * @return written file size in bytes
     * @throws IOException if writing fails or no GIF ImageWriter is available
     */
    static long writeAnimatedGif(
            @Nullable List<BufferedImage> frames, int frameDelayMs, @Nullable Path outputPath) throws IOException {
        if (frames == null || frames.isEmpty()) {
            throw new IllegalArgumentException("frames must not be empty.");
        }
        if (outputPath == null) {
            throw new IllegalArgumentException("outputPath must not be null.");
        }
        Path parent = outputPath.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("gif");
        if (!writers.hasNext()) {
            throw new IOException("No JDK GIF ImageWriter available.");
        }
        ImageWriter writer = writers.next();
        int delayCentiseconds = Math.max(1, (Math.max(10, frameDelayMs) + 5) / 10);
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(outputPath.toFile())) {
            if (ios == null) {
                throw new IOException("Could not open GIF ImageOutputStream for " + outputPath);
            }
            writer.setOutput(ios);
            writer.prepareWriteSequence(null);
            ImageWriteParam param = writer.getDefaultWriteParam();
            for (int i = 0; i < frames.size(); i++) {
                BufferedImage frame = frames.get(i);
                IIOMetadata metadata = createGifFrameMetadata(writer, param, frame, delayCentiseconds, i == 0);
                writer.writeToSequence(new IIOImage(frame, null, metadata), param);
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
        return Files.size(outputPath);
    }

    private static IIOMetadata createGifFrameMetadata(
            ImageWriter writer, ImageWriteParam param, BufferedImage frame, int delayCentiseconds, boolean firstFrame)
            throws IOException {
        ImageTypeSpecifier type = ImageTypeSpecifier.createFromRenderedImage(frame);
        IIOMetadata metadata = writer.getDefaultImageMetadata(type, param);
        String formatName = metadata.getNativeMetadataFormatName();
        IIOMetadataNode root = (IIOMetadataNode) metadata.getAsTree(formatName);
        IIOMetadataNode gce = findOrCreateNode(root, "GraphicControlExtension");
        gce.setAttribute("disposalMethod", "none");
        gce.setAttribute("userInputFlag", "FALSE");
        gce.setAttribute("transparentColorFlag", "FALSE");
        gce.setAttribute("delayTime", Integer.toString(delayCentiseconds));
        gce.setAttribute("transparentColorIndex", "0");
        if (firstFrame) {
            IIOMetadataNode appExtensions = findOrCreateNode(root, "ApplicationExtensions");
            IIOMetadataNode loopNode = new IIOMetadataNode("ApplicationExtension");
            loopNode.setAttribute("applicationID", "NETSCAPE");
            loopNode.setAttribute("authenticationCode", "2.0");
            loopNode.setUserObject(new byte[]{0x1, 0x0, 0x0});
            appExtensions.appendChild(loopNode);
        }
        metadata.setFromTree(formatName, root);
        return metadata;
    }

    private static IIOMetadataNode findOrCreateNode(IIOMetadataNode root, String nodeName) {
        for (int i = 0; i < root.getLength(); i++) {
            if (nodeName.equalsIgnoreCase(root.item(i).getNodeName())) {
                return (IIOMetadataNode) root.item(i);
            }
        }
        IIOMetadataNode node = new IIOMetadataNode(nodeName);
        root.appendChild(node);
        return node;
    }

    static final class DrainOutcome {
        private static final DrainOutcome EMPTY = new DrainOutcome(new byte[0], false);
        private final byte[] bytes;
        private final boolean truncated;

        private DrainOutcome(byte[] bytes, boolean truncated) {
            this.bytes = bytes;
            this.truncated = truncated;
        }

        boolean truncated() {
            return truncated;
        }

        byte[] bytes() {
            return bytes.clone();
        }

        private String asUtf8() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static DrainOutcome drainOutcome(AtomicReference<DrainOutcome> ref) {
        DrainOutcome value = ref.get();
        return value == null ? DrainOutcome.EMPTY : value;
    }

    static BinaryProcessResult runBinaryViaProcessRunner(
            McpProcessRunner processRunner,
            List<String> command,
            Path workingDirectory,
            Map<String, String> environment,
            Duration timeout) {
        Process process;
        try {
            process = processRunner.start(command, workingDirectory, environment);
        } catch (RuntimeException ex) {
            return new BinaryProcessResult(-1, new byte[0],
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(), false);
        }
        closeQuietly(process.getOutputStream());
        AtomicReference<DrainOutcome> stdoutRef = new AtomicReference<>(DrainOutcome.EMPTY);
        AtomicReference<DrainOutcome> stderrRef = new AtomicReference<>(DrainOutcome.EMPTY);
        Thread stdoutDrainer = startBoundedDrainer(process.getInputStream(), MAX_STDOUT_BYTES, stdoutRef, "shaft-binary-stdout");
        Thread stderrDrainer = startBoundedDrainer(process.getErrorStream(), MAX_STDERR_BYTES, stderrRef, "shaft-binary-stderr");
        try {
            boolean finished = process.waitFor(Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS);
            if (!finished) {
                terminateAndJoin(process, stdoutDrainer, stderrDrainer);
                return new BinaryProcessResult(-1, new byte[0], "process timed out", true);
            }
            joinQuietly(stdoutDrainer, 2000L);
            joinQuietly(stderrDrainer, 1000L);
            if (stdoutDrainer.isAlive() || stderrDrainer.isAlive()) {
                terminateAndJoin(process, stdoutDrainer, stderrDrainer);
            }
            DrainOutcome out = drainOutcome(stdoutRef);
            if (out.truncated) {
                return new BinaryProcessResult(-1, new byte[0],
                        "binary stdout exceeded " + MAX_STDOUT_BYTES + " byte safety cap", false);
            }
            return new BinaryProcessResult(process.exitValue(), out.bytes, drainOutcome(stderrRef).asUtf8(), false);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            terminateAndJoin(process, stdoutDrainer, stderrDrainer);
            return new BinaryProcessResult(-1, new byte[0], "interrupted", true);
        }
    }

    private static void terminateAndJoin(Process process, Thread stdoutDrainer, Thread stderrDrainer) {
        ProcessTreeReaper.reap(process);
        closeQuietly(process.getInputStream());
        closeQuietly(process.getErrorStream());
        stdoutDrainer.interrupt();
        stderrDrainer.interrupt();
        joinQuietly(stdoutDrainer, 500L);
        joinQuietly(stderrDrainer, 500L);
    }

    private static void joinQuietly(Thread thread, long millis) {
        try {
            thread.join(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(@Nullable InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (IOException ignored) {
            // Stream already closed.
        }
    }

    private static void closeQuietly(@Nullable OutputStream out) {
        if (out == null) {
            return;
        }
        try {
            out.close();
        } catch (IOException ignored) {
            // Stream already closed.
        }
    }

    private static Thread startBoundedDrainer(
            @Nullable InputStream stream, int maxBytes, AtomicReference<DrainOutcome> outRef, String threadName) {
        Thread thread = new Thread(() -> outRef.set(drainBounded(stream, maxBytes)), threadName);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    static DrainOutcome drainBounded(@Nullable InputStream in, int maxBytes) {
        if (in == null) {
            return DrainOutcome.EMPTY;
        }
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        boolean truncated = false;
        try (InputStream closeable = in) {
            int read;
            while ((read = closeable.read(buf)) != -1) {
                int remaining = maxBytes - total;
                if (remaining > 0) {
                    int keep = Math.min(read, remaining);
                    target.write(buf, 0, keep);
                    total += keep;
                    if (read > remaining) {
                        truncated = true;
                    }
                } else {
                    truncated = true;
                }
            }
        } catch (IOException ignored) {
            // Stream closed on process exit/destroy.
        }
        return new DrainOutcome(target.toByteArray(), truncated);
    }

    static boolean hasPngSignature(byte @Nullable [] bytes) {
        if (bytes == null || bytes.length < PNG_HEADER_BYTES.length) {
            return false;
        }
        for (int i = 0; i < PNG_HEADER_BYTES.length; i++) {
            if (bytes[i] != PNG_HEADER_BYTES[i]) {
                return false;
            }
        }
        return true;
    }

    private static void writeBytes(Path outputPath, byte[] bytes) throws IOException {
        Path parent = outputPath.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(outputPath, bytes);
    }

    private static void cleanupTempDir(@Nullable Path tempDir) {
        if (tempDir == null || !Files.isDirectory(tempDir)) {
            return;
        }
        try (var stream = Files.list(tempDir)) {
            for (Path child : stream.toList()) {
                Files.deleteIfExists(child);
            }
            Files.deleteIfExists(tempDir);
        } catch (IOException ignored) {
            // Best-effort temporary frame cleanup.
        }
    }

    private static List<String> targetedAdb(
            @Nullable String target,
            @Nullable String osName,
            @Nullable Map<String, String> env,
            @Nullable Path userHome,
            String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(McpMobileLifecycleHelper.resolveAndroidBinary("adb", osName, env, userHome));
        if (target != null && !target.isBlank()) {
            cmd.add("-s");
            cmd.add(target.trim());
        }
        cmd.addAll(List.of(args));
        return List.copyOf(cmd);
    }

    private static Map<String, Object> mediaResult(
            String platform, String action, boolean ok, int exitCode,
            List<String> cmd, Path outputPath, long bytes, String stderr) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("platform", platform);
        out.put("action", action);
        out.put("successful", ok);
        out.put("exitCode", exitCode);
        out.put("command", cmd);
        out.put("outputPath", outputPath.toString());
        out.put("bytes", bytes);
        out.put("stderr", stderr == null ? "" : stderr);
        return out;
    }

    private static Map<String, Object> failureMap(
            String platform, String action, List<String> cmd, Path outputPath, @Nullable String stderr) {
        return mediaResult(platform, action, false, -1, cmd, outputPath, 0L, stderr == null ? "" : stderr);
    }

    private static Map<String, Object> gifFailure(
            String platform, Path outputPath, int delayMs, @Nullable String stderr) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("platform", platform);
        out.put("action", "animatedGif");
        out.put("successful", false);
        out.put("frameCount", 0);
        out.put("frameDelayMs", delayMs);
        out.put("outputPath", outputPath.toString());
        out.put("bytes", 0L);
        out.put("stderr", stderr == null ? "" : stderr);
        return out;
    }

    private static String normalizePlatform(@Nullable String platform) {
        String normalized = platform == null ? "android" : platform.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "android", "" -> "Android";
            case "ios" -> "iOS";
            default -> throw new IllegalArgumentException("platform must be Android or iOS, got: " + platform);
        };
    }

    private static @Nullable String sanitizeOptionalTarget(@Nullable String target) {
        if (target == null || target.isBlank()) {
            return null;
        }
        String trimmed = target.trim();
        if (trimmed.startsWith("-")) {
            throw new IllegalArgumentException("target must not start with '-': " + trimmed);
        }
        return trimmed;
    }

    private static String requireSafePositional(@Nullable String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank.");
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("-")) {
            throw new IllegalArgumentException(field + " must not start with '-': " + trimmed);
        }
        return trimmed;
    }

    private static String textOrDefault(@Nullable String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, max));
    }
}
