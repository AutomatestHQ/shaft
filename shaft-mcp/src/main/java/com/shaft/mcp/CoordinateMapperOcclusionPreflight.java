package com.shaft.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cross-OS hit-test / z-order occlusion preflight. Native probes are injected.
 */
public final class CoordinateMapperOcclusionPreflight {
    /**
     * Window bounds in z-order, front-most first.
     *
     * @param id window id
     * @param x left
     * @param y top
     * @param width width
     * @param height height
     */
    public record Window(String id, int x, int y, int width, int height) {
        boolean contains(int px, int py) {
            return px >= x && py >= y && px < x + width && py < y + height;
        }
    }

    private CoordinateMapperOcclusionPreflight() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Hit-tests a click against the intended window before injection.
     *
     * @param x click x
     * @param y click y
     * @param targetId intended window
     * @param zOrder front-most first
     * @return typed diagnostics
     */
    public static Map<String, Object> preflight(int x, int y, String targetId, List<Window> zOrder) {
        String hit = "";
        for (Window window : zOrder) {
            if (window.contains(x, y)) {
                hit = window.id();
                break;
            }
        }
        boolean occluded = !hit.isBlank() && targetId != null && !targetId.equals(hit);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("hitWindowId", hit);
        result.put("targetWindowId", targetId == null ? "" : targetId);
        result.put("occluded", occluded);
        result.put("focusOk", !occluded && !hit.isBlank());
        return result;
    }
}
