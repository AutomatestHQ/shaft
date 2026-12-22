package com.shaft.validation.media;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Decodes video, GIF, image, or frame-directory inputs with ImageIO and optional system ffmpeg.
 */
public final class VideoFrameDecoder {
    private VideoFrameDecoder() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Decodes frames from a directory, image, GIF, or video file.
     *
     * @param source media path
     * @return decoded frames, or an empty list when decoding is unavailable
     */
    public static List<BufferedImage> decodeFrames(Path source) {
        if (Objects.isNull(source) || !Files.exists(source)) {
            return List.of();
        }
        try {
            if (Files.isDirectory(source)) {
                return decodeDirectory(source);
            }
            String name = fileName(source).toLowerCase(Locale.ROOT);
            if (name.isEmpty()) {
                return List.of();
            }
            if (name.endsWith(".gif")) {
                return decodeGif(source);
            }
            if (name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg")) {
                BufferedImage image = ImageIO.read(source.toFile());
                return Objects.isNull(image) ? List.of() : List.of(image);
            }
            return decodeWithFfmpeg(source);
        } catch (IOException exception) {
            return List.of();
        }
    }

    /**
     * Reads presentation timestamps from a {@code .pts} sidecar or optional ffprobe.
     *
     * @param source media path
     * @return timestamps in seconds, or an empty array when none are available
     */
    public static double[] readPtsSeconds(Path source) {
        if (Objects.isNull(source)) {
            return new double[0];
        }
        String recordedName = fileName(source);
        if (recordedName.isEmpty()) {
            return new double[0];
        }
        Path sidecar = source.resolveSibling(recordedName + ".pts");
        if (Files.isRegularFile(sidecar)) {
            try {
                List<Double> values = new ArrayList<>();
                for (String line : Files.readAllLines(sidecar, StandardCharsets.UTF_8)) {
                    if (!line.isBlank()) {
                        values.add(Double.parseDouble(line.trim()));
                    }
                }
                return values.stream().mapToDouble(Double::doubleValue).toArray();
            } catch (IOException | NumberFormatException exception) {
                return new double[0];
            }
        }
        return probePts(source);
    }

    private static List<BufferedImage> decodeDirectory(Path directory) throws IOException {
        List<Path> frames;
        try (Stream<Path> stream = Files.list(directory)) {
            frames = stream
                    .filter(Files::isRegularFile)
                    .filter(VideoFrameDecoder::isImageName)
                    .sorted(Comparator.comparing(VideoFrameDecoder::fileName))
                    .toList();
        }
        List<BufferedImage> decoded = new ArrayList<>();
        for (Path frame : frames) {
            BufferedImage image = ImageIO.read(frame.toFile());
            if (Objects.nonNull(image)) {
                decoded.add(image);
            }
        }
        return decoded;
    }

    private static boolean isImageName(Path path) {
        String name = fileName(path).toLowerCase(Locale.ROOT);
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg");
    }

    private static String fileName(Path path) {
        Path name = path.getFileName();
        return name == null ? "" : name.toString();
    }

    private static List<BufferedImage> decodeGif(Path source) throws IOException {
        List<BufferedImage> frames = new ArrayList<>();
        try (ImageInputStream input = ImageIO.createImageInputStream(source.toFile())) {
            if (Objects.isNull(input)) {
                return List.of();
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return List.of();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input);
                int count = reader.getNumImages(true);
                for (int i = 0; i < count; i++) {
                    frames.add(reader.read(i));
                }
            } finally {
                reader.dispose();
            }
        }
        return frames;
    }

    private static List<BufferedImage> decodeWithFfmpeg(Path source) {
        Path directory = null;
        try {
            directory = Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir", "/tmp")), "shaft-frames-");
            Path pattern = directory.resolve("frame-%04d.png");
            // Direct argv launch. ProcessBuilder is not a shell; SpotBugs still reports COMMAND_INJECTION.
            Process process = new ProcessBuilder(
                    mediaBinary("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y",
                    "-i", source.toString(), "-vsync", "0", pattern.toString())
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(Duration.ofSeconds(30).toMillis(), TimeUnit.MILLISECONDS) || process.exitValue() != 0) {
                process.destroyForcibly();
                return List.of();
            }
            return decodeDirectory(directory);
        } catch (IOException | InterruptedException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return List.of();
        } finally {
            deleteTree(directory);
        }
    }

    private static double[] probePts(Path source) {
        if (!Files.isRegularFile(source)) {
            return new double[0];
        }
        try {
            // Direct argv launch. ProcessBuilder is not a shell; SpotBugs still reports COMMAND_INJECTION.
            Process process = new ProcessBuilder(
                    mediaBinary("ffprobe"), "-v", "error", "-select_streams", "v:0",
                    "-show_entries", "frame=pts_time", "-of", "csv=p=0", source.toString())
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(Duration.ofSeconds(20).toMillis(), TimeUnit.MILLISECONDS) || process.exitValue() != 0) {
                process.destroyForcibly();
                return new double[0];
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            List<Double> values = new ArrayList<>();
            for (String line : output.split("\\R", -1)) {
                String token = ptsToken(line);
                if (!token.isBlank() && !"N/A".equals(token)) {
                    values.add(Double.parseDouble(token));
                }
            }
            return values.stream().mapToDouble(Double::doubleValue).toArray();
        } catch (IOException | InterruptedException | NumberFormatException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new double[0];
        }
    }

    private static String mediaBinary(String name) {
        String configured = System.getProperty("shaft.media." + name, "").trim();
        if (configured.isEmpty() || !configured.matches("[A-Za-z0-9._/\\\\:-]+")) {
            return name;
        }
        return configured;
    }

    private static String ptsToken(String line) {
        String token = line.trim();
        int comma = token.indexOf(',');
        if (comma >= 0) {
            token = token.substring(0, comma).trim();
        }
        return token;
    }

    private static void deleteTree(Path directory) {
        if (Objects.isNull(directory) || !Files.isDirectory(directory)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(directory)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }
}
