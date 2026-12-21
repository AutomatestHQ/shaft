package com.shaft.tools.io.edl;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Exports action-synchronized {@code edl.json} and minimal OpenTimelineIO {@code Timeline.1} JSON.
 */
public final class ActionEdlAndOtioExporter {
    private ActionEdlAndOtioExporter() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * One recorded action marker.
     *
     * @param t0Ms start
     * @param t1Ms end
     * @param action click/type/navigate/assert
     * @param label target locator label
     * @param focusX focus x
     * @param focusY focus y
     * @param focusW focus width
     * @param focusH focus height
     * @param layout full or split
     */
    public record ActionMarker(
            long t0Ms,
            long t1Ms,
            String action,
            String label,
            int focusX,
            int focusY,
            int focusW,
            int focusH,
            String layout) {
        /**
         * Normalizes marker fields.
         */
        public ActionMarker {
            action = action == null ? "assert" : action.toLowerCase(Locale.ROOT);
            label = label == null ? "" : label;
            layout = layout == null || layout.isBlank() ? "full" : layout;
        }
    }

    /**
     * Exports frame-aligned EDL JSON for the supplied action markers.
     *
     * @param markers action markers
     * @return frame-aligned edl.json
     */
    public static String toEdlJson(List<ActionMarker> markers) {
        List<ActionMarker> ordered = ordered(markers);
        StringBuilder json = new StringBuilder();
        json.append("{\"schema\":\"shaft.edl/v1\",\"markers\":[");
        for (int i = 0; i < ordered.size(); i++) {
            ActionMarker marker = ordered.get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"t0_ms\":").append(marker.t0Ms())
                    .append(",\"t1_ms\":").append(marker.t1Ms())
                    .append(",\"action\":\"").append(escape(marker.action()))
                    .append("\",\"label\":\"").append(escape(marker.label()))
                    .append("\",\"focus_rect\":[")
                    .append(marker.focusX()).append(',').append(marker.focusY()).append(',')
                    .append(marker.focusW()).append(',').append(marker.focusH())
                    .append("],\"zoom\":1.25,\"layout\":\"").append(escape(marker.layout()))
                    .append("\"}");
        }
        json.append("]}");
        return json.toString();
    }

    /**
     * Exports an OpenTimelineIO timeline for the supplied action markers.
     *
     * @param markers action markers
     * @param fps timeline frame rate
     * @return OpenTimelineIO Timeline.1 JSON
     */
    public static String toOtioJson(List<ActionMarker> markers, double fps) {
        List<ActionMarker> ordered = ordered(markers);
        double rate = fps <= 0 ? 30.0 : fps;
        StringBuilder json = new StringBuilder();
        json.append("{\"OTIO_SCHEMA\":\"Timeline.1\",\"name\":\"shaft-demo\",\"tracks\":{")
                .append("\"OTIO_SCHEMA\":\"Stack.1\",\"children\":[{")
                .append("\"OTIO_SCHEMA\":\"Track.1\",\"kind\":\"Video\",\"children\":[");
        for (int i = 0; i < ordered.size(); i++) {
            ActionMarker marker = ordered.get(i);
            if (i > 0) {
                json.append(',');
            }
            double start = marker.t0Ms() / 1000.0 * rate;
            double duration = Math.max(1.0, (marker.t1Ms() - marker.t0Ms()) / 1000.0 * rate);
            json.append("{\"OTIO_SCHEMA\":\"Clip.2\",\"name\":\"")
                    .append(escape(marker.action())).append(':').append(escape(marker.label()))
                    .append("\",\"source_range\":{\"OTIO_SCHEMA\":\"TimeRange.1\",")
                    .append("\"start_time\":{\"OTIO_SCHEMA\":\"RationalTime.1\",\"value\":")
                    .append(trim(start)).append(",\"rate\":").append(trim(rate)).append("},")
                    .append("\"duration\":{\"OTIO_SCHEMA\":\"RationalTime.1\",\"value\":")
                    .append(trim(duration)).append(",\"rate\":").append(trim(rate)).append("}}}");
        }
        json.append("]}]}}");
        return json.toString();
    }

    /**
     * Checks whether an OTIO document declares the Timeline.1 schema.
     *
     * @param otioJson candidate OTIO document
     * @return {@code true} when the Timeline.1 schema marker is present
     */
    public static boolean isTimeline1(String otioJson) {
        return otioJson != null && otioJson.contains("\"OTIO_SCHEMA\":\"Timeline.1\"");
    }

    private static List<ActionMarker> ordered(List<ActionMarker> markers) {
        List<ActionMarker> copy = new ArrayList<>(Objects.requireNonNullElse(markers, List.of()));
        copy.sort(Comparator.comparingLong(ActionMarker::t0Ms).thenComparing(ActionMarker::label));
        return copy;
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String trim(double value) {
        return String.format(java.util.Locale.ROOT, "%.3f", value);
    }

    static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
