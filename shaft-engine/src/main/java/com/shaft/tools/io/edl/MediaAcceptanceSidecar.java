package com.shaft.tools.io.edl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Writes EDL/OTIO sidecars beside a finished recording and checks a PTS sidecar when present.
 */
public final class MediaAcceptanceSidecar {
    private MediaAcceptanceSidecar() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Writes {@code edl.json} and {@code timeline.otio} next to the recording.
     *
     * @param recording finished recording path
     * @param markers action markers, or empty for one span covering the file
     * @return {@code true} when both sidecars were written
     */
    public static boolean write(Path recording, List<ActionEdlAndOtioExporter.ActionMarker> markers) {
        if (recording == null) {
            return false;
        }
        Path parent = recording.getParent();
        Path fileName = recording.getFileName();
        if (parent == null || fileName == null || !Files.isRegularFile(recording)) {
            return false;
        }
        List<ActionEdlAndOtioExporter.ActionMarker> recorded = ActionMarkerRecorder.snapshotMarkers();
        List<ActionEdlAndOtioExporter.ActionMarker> safe;
        if (Objects.nonNull(markers) && !markers.isEmpty()) {
            safe = markers;
        } else if (!recorded.isEmpty()) {
            safe = recorded;
        } else {
            safe = List.of(new ActionEdlAndOtioExporter.ActionMarker(
                    0, 1, "assert", fileName.toString(), 0, 0, 0, 0, "full"));
        }
        try {
            Files.createDirectories(parent);
            Files.writeString(recording.resolveSibling("edl.json"), ActionEdlAndOtioExporter.toEdlJson(safe), StandardCharsets.UTF_8);
            Files.writeString(recording.resolveSibling("timeline.otio"), ActionEdlAndOtioExporter.toOtioJson(safe, 30.0), StandardCharsets.UTF_8);
            if (Objects.isNull(markers) || markers.isEmpty()) {
                ActionMarkerRecorder.clearMarkers();
            }
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    /**
     * Runs the PTS monotonicity gate when a {@code .pts} sidecar lists one timestamp per line.
     *
     * @param recording finished recording path
     * @param fps declared frame rate
     * @return {@code true} when the sidecar is absent or the timestamps are monotonic
     */
    public static boolean ptsAccepted(Path recording, double fps) {
        if (recording == null) {
            return false;
        }
        Path fileName = recording.getFileName();
        if (fileName == null) {
            return false;
        }
        Path pts = recording.resolveSibling(fileName.toString() + ".pts");
        if (!Files.isRegularFile(pts)) {
            return true;
        }
        try {
            List<Double> values = new ArrayList<>();
            for (String line : Files.readAllLines(pts, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    values.add(Double.parseDouble(line.trim()));
                }
            }
            double[] ptsSeconds = values.stream().mapToDouble(Double::doubleValue).toArray();
            return ptsMonotonic(ptsSeconds, fps);
        } catch (IOException | NumberFormatException exception) {
            return false;
        }
    }

    private static boolean ptsMonotonic(double[] ptsSeconds, double fps) {
        if (ptsSeconds.length < 2 || fps <= 0) {
            return false;
        }
        double expected = 1.0 / fps;
        for (int i = 1; i < ptsSeconds.length; i++) {
            double delta = ptsSeconds[i] - ptsSeconds[i - 1];
            if (delta <= 0 || Math.abs(delta - expected) > 0.002) {
                return false;
            }
        }
        return true;
    }
}
