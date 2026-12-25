package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Computes percentile capture timings ({@code median_ms}, {@code p95_ms}) and writes structured
 * proof receipts under {@code target/native-desktop-proof/timing.json}.
 */
public final class NativeDesktopTimingReport {
    /** System property overriding the native-desktop-proof output directory. */
    public static final String OUTPUT_DIR_PROPERTY = "shaft.nativeProof.outputDir";
    /** Environment variable overriding the native-desktop-proof output directory. */
    public static final String OUTPUT_DIR_ENV = "SHAFT_NATIVE_PROOF_DIR";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final double NANOS_PER_MILLI = 1_000_000.0;

    /**
     * Structured capture timing summary.
     *
     * @param os operating system label
     * @param backend capture backend identifier
     * @param width frame width in pixels
     * @param height frame height in pixels
     * @param sampleCount number of steady-state timing samples
     * @param medianMs median latency in milliseconds
     * @param p95Ms 95th-percentile latency in milliseconds
     * @param minMs minimum latency in milliseconds
     * @param maxMs maximum latency in milliseconds
     * @param sub10ms whether {@code medianMs < 10.0}
     * @param extras optional additional proof fields
     */
    public record TimingSummary(
            String os,
            String backend,
            int width,
            int height,
            int sampleCount,
            double medianMs,
            double p95Ms,
            double minMs,
            double maxMs,
            boolean sub10ms,
            Map<String, Object> extras) {
        /** Defensively copies optional extra metadata. */
        public TimingSummary {
            Objects.requireNonNull(os, "os");
            Objects.requireNonNull(backend, "backend");
            extras = extras == null ? Map.of() : Map.copyOf(extras);
        }

        /**
         * Converts this summary to a stable JSON-ready map with snake_case keys.
         *
         * @return map containing {@code median_ms}, {@code p95_ms}, {@code backend}, and metadata
         */
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("os", os);
            map.put("backend", backend);
            map.put("width", width);
            map.put("height", height);
            map.put("sample_count", sampleCount);
            map.put("median_ms", medianMs);
            map.put("p95_ms", p95Ms);
            map.put("min_ms", minMs);
            map.put("max_ms", maxMs);
            map.put("sub_10ms", sub10ms);
            if (!extras.isEmpty()) {
                map.put("details", extras);
            }
            return map;
        }
    }

    private NativeDesktopTimingReport() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Summarizes raw nanosecond capture samples into millisecond percentiles.
     *
     * @param os operating system label
     * @param backend active backend name
     * @param width captured frame width
     * @param height captured frame height
     * @param sampleNanos non-empty array of capture durations in nanoseconds
     * @param extras optional extra metadata
     * @return computed timing summary
     */
    public static TimingSummary summarize(
            String os,
            String backend,
            int width,
            int height,
            long[] sampleNanos,
            @Nullable Map<String, Object> extras) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Frame dimensions must be positive.");
        }
        if (sampleNanos == null || sampleNanos.length == 0) {
            throw new IllegalArgumentException("At least one timing sample is required.");
        }
        long[] sorted = Arrays.copyOf(sampleNanos, sampleNanos.length);
        Arrays.sort(sorted);
        double minMs = round3(Math.max(0L, sorted[0]) / NANOS_PER_MILLI);
        double maxMs = round3(Math.max(0L, sorted[sorted.length - 1]) / NANOS_PER_MILLI);
        int mid = sorted.length / 2;
        double medianNanos = (sorted.length % 2 == 1)
                ? Math.max(0L, sorted[mid])
                : (Math.max(0L, sorted[mid - 1]) + Math.max(0L, sorted[mid])) / 2.0;
        double medianMs = round3(medianNanos / NANOS_PER_MILLI);
        int p95Index = Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil(0.95 * sorted.length) - 1));
        double p95Ms = round3(Math.max(0L, sorted[p95Index]) / NANOS_PER_MILLI);
        return new TimingSummary(
                os, backend, width, height, sorted.length, medianMs, p95Ms, minMs, maxMs, medianMs < 10.0,
                extras == null ? Map.of() : extras);
    }

    /**
     * Resolves the output directory for native desktop proof receipts.
     *
     * @return proof artifact directory
     */
    public static Path resolveOutputDirectory() {
        return resolveOutputDirectory(System.getProperty(OUTPUT_DIR_PROPERTY), System.getenv(OUTPUT_DIR_ENV));
    }

    static Path resolveOutputDirectory(@Nullable String propertyValue, @Nullable String envValue) {
        if (propertyValue != null && !propertyValue.isBlank()) {
            return Path.of(propertyValue.trim());
        }
        if (envValue != null && !envValue.isBlank()) {
            return Path.of(envValue.trim());
        }
        return Path.of("target", "native-desktop-proof");
    }

    /**
     * Writes {@code timing.json} inside the resolved proof output directory.
     *
     * @param summary timing summary
     * @return written file path
     * @throws IOException when writing fails
     */
    public static Path writeTimingReport(TimingSummary summary) throws IOException {
        return writeTimingReport(resolveOutputDirectory(), summary);
    }

    /**
     * Writes {@code timing.json} inside {@code outputDirectory}.
     *
     * @param outputDirectory target directory
     * @param summary timing summary
     * @return written file path
     * @throws IOException when writing fails
     */
    public static Path writeTimingReport(Path outputDirectory, TimingSummary summary) throws IOException {
        Objects.requireNonNull(summary, "summary");
        return writeJson(outputDirectory.resolve("timing.json"), summary.toMap());
    }

    /**
     * Writes an arbitrary JSON payload with pretty formatting.
     *
     * @param file destination file
     * @param payload JSON-serializable map or object
     * @return destination file
     * @throws IOException when writing fails
     */
    public static Path writeJson(Path file, Object payload) throws IOException {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(payload, "payload");
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(payload) + "\n";
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return file;
    }

    private static double round3(double value) {
        return Math.round(value * 1_000.0) / 1_000.0;
    }
}
