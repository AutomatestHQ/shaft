package com.shaft.doctor;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopBenchDoctorTest {
    @Test
    void reportEmitsP50AndP95AcrossAllFiveSurfaces() {
        Map<String, Object> report = DesktopBenchReport.summarize(Map.of(
                "capture", List.of(10L, 20L, 30L, 40L, 100L),
                "osPredicate", List.of(1L, 1L, 2L),
                "empty", List.of()));
        assertEquals("shaft.desktop-bench/v1", report.get("schema"));
        @SuppressWarnings("unchecked")
        Map<String, Object> surfaces = (Map<String, Object>) report.get("surfaces");
        @SuppressWarnings("unchecked")
        Map<String, Object> capture = (Map<String, Object>) surfaces.get("capture");
        assertEquals(30L, capture.get("p50"));
        assertTrue(((Long) capture.get("p95")) >= 40L);
        assertTrue(capture.containsKey("p50Ms"));
        assertTrue(capture.containsKey("p95Ms"));
        @SuppressWarnings("unchecked")
        Map<String, Object> empty = (Map<String, Object>) surfaces.get("empty");
        assertEquals(0L, empty.get("p50"));
        assertEquals(0L, empty.get("n"));

        Map<String, Object> live = DesktopBenchReport.collectDefaultBench();
        assertEquals("shaft.desktop-bench/v1", live.get("schema"));
        @SuppressWarnings("unchecked")
        Map<String, Object> liveSurfaces = (Map<String, Object>) live.get("surfaces");
        for (String surface : DesktopBenchReport.DEFAULT_SURFACES) {
            assertTrue(liveSurfaces.containsKey(surface), "missing surface: " + surface);
            @SuppressWarnings("unchecked")
            Map<String, Object> stats = (Map<String, Object>) liveSurfaces.get(surface);
            assertEquals(5L, stats.get("n"));
            assertTrue(((Long) stats.get("p50")) >= 1L);
            assertTrue(((Long) stats.get("p95")) >= ((Long) stats.get("p50")));
        }
    }
}
