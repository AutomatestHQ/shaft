package com.shaft.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Bijective mixed-DPI coordinate mapper across a virtual desktop, including negative origins.
 */
public final class MultiMonitorCoordinateMapper {
    /**
     * One monitor in physical pixels.
     *
     * @param id monitor id
     * @param originX physical origin x, may be negative
     * @param originY physical origin y, may be negative
     * @param width physical width
     * @param height physical height
     * @param scale DPI / backing scale
     */
    public record Monitor(String id, int originX, int originY, int width, int height, double scale) {
    }

    private final List<Monitor> monitors;
    private final int minX;
    private final int minY;
    private final int maxX;
    private final int maxY;

    /**
     * @param monitors monitor layout
     */
    public MultiMonitorCoordinateMapper(List<Monitor> monitors) {
        this.monitors = List.copyOf(Objects.requireNonNull(monitors, "monitors"));
        if (this.monitors.isEmpty()) {
            throw new IllegalArgumentException("At least one monitor is required.");
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (Monitor monitor : this.monitors) {
            minX = Math.min(minX, monitor.originX());
            minY = Math.min(minY, monitor.originY());
            maxX = Math.max(maxX, monitor.originX() + monitor.width());
            maxY = Math.max(maxY, monitor.originY() + monitor.height());
        }
        this.minX = minX;
        this.minY = minY;
        this.maxX = maxX;
        this.maxY = maxY;
    }

    /**
     * Maps normalized virtual-desktop coordinates to physical pixels.
     *
     * @param nx 0..1
     * @param ny 0..1
     * @return physical point
     */
    public int[] toPhysical(double nx, double ny) {
        int x = minX + (int) Math.round(clamp(nx) * (maxX - minX));
        int y = minY + (int) Math.round(clamp(ny) * (maxY - minY));
        return new int[] {x, y};
    }

    /**
     * Maps physical pixels back to normalized coordinates.
     *
     * @param x physical x
     * @param y physical y
     * @return normalized point
     */
    public double[] toNormalized(int x, int y) {
        double nx = (maxX == minX) ? 0.0 : (x - minX) / (double) (maxX - minX);
        double ny = (maxY == minY) ? 0.0 : (y - minY) / (double) (maxY - minY);
        return new double[] {nx, ny};
    }

    /**
     * Returns a stable digest of the current monitor geometry.
     *
     * @return stable geometry digest for scene_revision fencing
     */
    public String geometryDigest() {
        StringBuilder raw = new StringBuilder();
        List<Monitor> ordered = new ArrayList<>(monitors);
        ordered.sort((a, b) -> a.id().compareTo(b.id()));
        for (Monitor monitor : ordered) {
            raw.append(monitor.id()).append(':').append(monitor.originX()).append(',')
                    .append(monitor.originY()).append(',').append(monitor.width()).append('x')
                    .append(monitor.height()).append('@').append(monitor.scale()).append(';');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static double clamp(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }
}
