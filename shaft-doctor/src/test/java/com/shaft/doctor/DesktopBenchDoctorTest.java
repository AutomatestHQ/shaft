package com.shaft.doctor;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopBenchDoctorTest {
    @Test
    void reportEmitsP50AndP95() {
        Map<String, Object> report = DesktopBenchReport.summarize(Map.of(
                "capture", List.of(10L, 20L, 30L, 40L, 100L),
                "osPredicate", List.of(1L, 1L, 2L)));
        assertEquals("shaft.desktop-bench/v1", report.get("schema"));
        @SuppressWarnings("unchecked")
        Map<String, Object> surfaces = (Map<String, Object>) report.get("surfaces");
        @SuppressWarnings("unchecked")
        Map<String, Long> capture = (Map<String, Long>) surfaces.get("capture");
        assertEquals(30L, capture.get("p50"));
        assertTrue(capture.get("p95") >= 40L);
    }
}
