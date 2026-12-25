package com.shaft.doctor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Desktop benchmark collector emitting p50/p95 latencies.
 */
public final class DesktopBenchReport {
    /** Canonical 5 benchmark surfaces aligned with {@code chaos-control bench --json}. */
    public static final List<String> DEFAULT_SURFACES = List.of(
            "capture", "a11ySnapshot", "oculix", "tess4j", "osPredicate");

    private DesktopBenchReport() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Collects a deterministic 5-surface synthetic micro-benchmark report emitting p50/p95 latencies
     * across {@code capture}, {@code a11ySnapshot}, {@code oculix}, {@code tess4j}, and
     * {@code osPredicate}, explicitly labeled {@code "mode": "synthetic"}.
     *
     * @return JSON-ready benchmark report
     */
    public static Map<String, Object> collectDefaultBench() {
        Map<String, Runnable> probes = new LinkedHashMap<>();
        probes.put("capture", () -> syntheticWork(64));
        probes.put("a11ySnapshot", () -> syntheticWork(96));
        probes.put("oculix", () -> syntheticWork(128));
        probes.put("tess4j", () -> syntheticWork(128));
        probes.put("osPredicate", () -> syntheticWork(16));
        Map<String, Object> report = new LinkedHashMap<>(collectBench(probes, 5));
        report.put("mode", "synthetic");
        return report;
    }

    /**
     * Runs each named probe {@code samples} times with per-surface exception/null isolation and
     * summarizes p50/p95 latencies in nanoseconds and milliseconds.
     *
     * @param probes named surface probes
     * @param samples positive sample count per surface
     * @return JSON-ready benchmark report
     */
    public static Map<String, Object> collectBench(Map<String, Runnable> probes, int samples) {
        int runs = Math.max(1, samples);
        Map<String, List<Long>> measured = new LinkedHashMap<>();
        Map<String, String> errors = new LinkedHashMap<>();
        if (probes != null) {
            for (Map.Entry<String, Runnable> entry : probes.entrySet()) {
                measureSurface(entry.getKey(), entry.getValue(), runs, measured, errors);
            }
        }
        Map<String, Object> report = summarize(measured);
        if (!errors.isEmpty()) {
            report.put("errors", errors);
        }
        return report;
    }

    private static void measureSurface(
            String name,
            Runnable probe,
            int runs,
            Map<String, List<Long>> measured,
            Map<String, String> errors) {
        if (probe == null) {
            measured.put(name, List.of());
            errors.put(name, "Probe runnable was null");
            return;
        }
        List<Long> timings = new ArrayList<>(runs);
        for (int i = 0; i < runs; i++) {
            long t0 = System.nanoTime();
            try {
                probe.run();
                timings.add(Math.max(1L, System.nanoTime() - t0));
            } catch (RuntimeException ex) {
                errors.put(name, ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                break;
            }
        }
        measured.put(name, timings);
    }

    /**
     * @param samplesNanos named sample lists
     * @return JSON-ready report
     */
    public static Map<String, Object> summarize(Map<String, List<Long>> samplesNanos) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", "shaft.desktop-bench/v1");
        Map<String, Object> surfaces = new LinkedHashMap<>();
        for (Map.Entry<String, List<Long>> entry : samplesNanos.entrySet()) {
            surfaces.put(entry.getKey(), percentiles(entry.getValue()));
        }
        report.put("surfaces", surfaces);
        return report;
    }

    static Map<String, Object> percentiles(List<Long> samples) {
        List<Long> copy = new ArrayList<>(samples == null ? List.of() : samples);
        Collections.sort(copy);
        long p50 = percentile(copy, 0.50);
        long p95 = percentile(copy, 0.95);
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("p50", p50);
        stats.put("p95", p95);
        stats.put("p50Ms", Math.round((p50 / 1_000_000.0) * 1000.0) / 1000.0);
        stats.put("p95Ms", Math.round((p95 / 1_000_000.0) * 1000.0) / 1000.0);
        stats.put("n", (long) copy.size());
        return stats;
    }

    private static long syntheticWork(int iterations) {
        long acc = 0L;
        for (int i = 0; i < iterations; i++) {
            acc = (acc * 31L) ^ i;
        }
        return acc;
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0L;
        }
        int index = Math.min(sorted.size() - 1, Math.max(0, (int) Math.round((sorted.size() - 1) * p)));
        return sorted.get(index);
    }
}
