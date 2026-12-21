package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoordinateMapperOcclusionPreflightTest {
    @Test
    void frontMostOccludingWindowIsReported() {
        Map<String, Object> result = CoordinateMapperOcclusionPreflight.preflight(15, 15, "app", List.of(
                new CoordinateMapperOcclusionPreflight.Window("popup", 0, 0, 40, 40),
                new CoordinateMapperOcclusionPreflight.Window("app", 0, 0, 200, 200)));
        assertTrue((Boolean) result.get("occluded"));
        assertEquals("popup", result.get("hitWindowId"));
    }
}
