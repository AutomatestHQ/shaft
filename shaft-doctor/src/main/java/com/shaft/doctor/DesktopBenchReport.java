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
    private DesktopBenchReport() {
        throw new IllegalStateException("Utility class");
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

    static Map<String, Long> percentiles(List<Long> samples) {
        List<Long> copy = new ArrayList<>(samples == null ? List.of() : samples);
        Collections.sort(copy);
        Map<String, Long> stats = new LinkedHashMap<>();
        stats.put("p50", percentile(copy, 0.50));
        stats.put("p95", percentile(copy, 0.95));
        stats.put("n", (long) copy.size());
        return stats;
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0L;
        }
        int index = Math.min(sorted.size() - 1, Math.max(0, (int) Math.round((sorted.size() - 1) * p)));
        return sorted.get(index);
    }
}
