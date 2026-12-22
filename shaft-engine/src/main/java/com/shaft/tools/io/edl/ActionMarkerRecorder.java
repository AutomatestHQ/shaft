package com.shaft.tools.io.edl;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Records semantic action markers for EDL/OTIO sidecars during a test thread.
 */
public final class ActionMarkerRecorder {
    private static final ThreadLocal<List<ActionEdlAndOtioExporter.ActionMarker>> MARKERS =
            ThreadLocal.withInitial(ArrayList::new);
    private static final ThreadLocal<Long> STARTED_AT = new ThreadLocal<>();

    private ActionMarkerRecorder() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Starts the relative timeline when it is not already running.
     */
    public static void beginTimeline() {
        if (Objects.isNull(STARTED_AT.get())) {
            STARTED_AT.set(System.currentTimeMillis());
        }
    }

    /**
     * Records one semantic action using the current relative clock.
     *
     * @param action click, type, navigate, or assert
     * @param label target locator label
     */
    public static void recordAction(String action, String label) {
        recordAction(action, label, 0, 0, 0, 0);
    }

    /**
     * Records one semantic action with a bounding-box focus rectangle.
     *
     * @param action click, type, navigate, or assert
     * @param label target locator label
     * @param focusX focus x
     * @param focusY focus y
     * @param focusW focus width
     * @param focusH focus height
     */
    public static void recordAction(String action, String label, int focusX, int focusY, int focusW, int focusH) {
        beginTimeline();
        long started = STARTED_AT.get();
        long now = Math.max(0L, System.currentTimeMillis() - started);
        String kind = Objects.isNull(action) ? "assert" : action.toLowerCase(Locale.ROOT);
        String layout = focusW > 0 && focusH > 0 ? "split" : "full";
        MARKERS.get().add(new ActionEdlAndOtioExporter.ActionMarker(
                now, now + 1, kind, Objects.requireNonNullElse(label, ""),
                focusX, focusY, focusW, focusH, layout));
    }

    /**
     * Returns a copy of the markers recorded on this thread.
     *
     * @return recorded markers
     */
    public static List<ActionEdlAndOtioExporter.ActionMarker> snapshotMarkers() {
        return List.copyOf(MARKERS.get());
    }

    /**
     * Clears markers and the relative clock for this thread.
     */
    public static void clearMarkers() {
        MARKERS.remove();
        STARTED_AT.remove();
    }
}
