package com.shaft.sikulix;

import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.HeadlessException;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Headless-safe DPI scaling and coordinate conversion utilities for multi-monitor desktop automation.
 */
public final class DisplayScaleNormalizer {
    private static final double[] STANDARD_TEMPLATE_SCALES = {0.5, 0.67, 1.0, 1.25, 1.5, 2.0};
    private static final double SCALE_DEDUPE_EPSILON = 1e-6;

    private DisplayScaleNormalizer() {
    }

    /**
     * Monitor geometry and DPI scale factors linking logical desktop coordinates to physical pixels.
     *
     * @param monitorId      zero-based monitor identifier
     * @param originLogicalX logical X origin of the monitor (may be negative on secondary displays)
     * @param originLogicalY logical Y origin of the monitor (may be negative on secondary displays)
     * @param widthLogical   logical monitor width in points (must be positive)
     * @param heightLogical  logical monitor height in points (must be positive)
     * @param scaleX         horizontal physical-to-logical scale factor (finite and positive)
     * @param scaleY         vertical physical-to-logical scale factor (finite and positive)
     * @param originPhysX    physical X origin in the virtual framebuffer
     * @param originPhysY    physical Y origin in the virtual framebuffer
     */
    public record MonitorScale(
            int monitorId,
            int originLogicalX,
            int originLogicalY,
            int widthLogical,
            int heightLogical,
            double scaleX,
            double scaleY,
            int originPhysX,
            int originPhysY
    ) {
        /**
         * Validates monitor dimensions and DPI scale factors.
         */
        public MonitorScale {
            if (widthLogical <= 0 || heightLogical <= 0) {
                throw new IllegalArgumentException("Monitor logical dimensions must be greater than zero.");
            }
            validateScale(scaleX, "scaleX");
            validateScale(scaleY, "scaleY");
        }

        /**
         * Creates a monitor descriptor whose physical origin is derived from {@code originLogical * scale}.
         *
         * @param monitorId      zero-based monitor identifier
         * @param originLogicalX logical X origin of the monitor
         * @param originLogicalY logical Y origin of the monitor
         * @param widthLogical   logical monitor width in points
         * @param heightLogical  logical monitor height in points
         * @param scaleX         horizontal physical-to-logical scale factor
         * @param scaleY         vertical physical-to-logical scale factor
         */
        public MonitorScale(
                int monitorId,
                int originLogicalX,
                int originLogicalY,
                int widthLogical,
                int heightLogical,
                double scaleX,
                double scaleY
        ) {
            this(
                    monitorId,
                    originLogicalX,
                    originLogicalY,
                    widthLogical,
                    heightLogical,
                    validateScale(scaleX, "scaleX"),
                    validateScale(scaleY, "scaleY"),
                    roundedInt(originLogicalX * scaleX),
                    roundedInt(originLogicalY * scaleY)
            );
        }
    }

    /**
     * Integer 2D coordinate point in either logical or physical display space.
     *
     * @param x horizontal coordinate
     * @param y vertical coordinate
     */
    public record Point(int x, int y) {
    }

    /**
     * Integer axis-aligned rectangle in either logical or physical display space.
     *
     * @param x      origin X coordinate (may be negative on secondary displays)
     * @param y      origin Y coordinate (may be negative on secondary displays)
     * @param width  rectangle width (must be positive)
     * @param height rectangle height (must be positive)
     */
    public record Rect(int x, int y, int width, int height) {
        /**
         * Validates that rectangle dimensions are strictly positive.
         */
        public Rect {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Rectangle width and height must be greater than zero.");
            }
        }
    }

    /**
     * Converts a physical-pixel coordinate on the given monitor to a logical desktop point.
     *
     * @param physX   physical X coordinate
     * @param physY   physical Y coordinate
     * @param monitor target monitor scale descriptor
     * @return corresponding logical point
     */
    public static Point physicalToLogical(int physX, int physY, MonitorScale monitor) {
        Objects.requireNonNull(monitor, "monitor");
        int logicalX = Math.addExact(
                monitor.originLogicalX(),
                roundedInt((physX - (double) monitor.originPhysX()) / monitor.scaleX())
        );
        int logicalY = Math.addExact(
                monitor.originLogicalY(),
                roundedInt((physY - (double) monitor.originPhysY()) / monitor.scaleY())
        );
        return new Point(logicalX, logicalY);
    }

    /**
     * Converts a logical desktop coordinate on the given monitor to a physical-pixel point.
     *
     * @param logicalX logical X coordinate
     * @param logicalY logical Y coordinate
     * @param monitor  target monitor scale descriptor
     * @return corresponding physical-pixel point
     */
    public static Point logicalToPhysical(int logicalX, int logicalY, MonitorScale monitor) {
        Objects.requireNonNull(monitor, "monitor");
        int physX = Math.addExact(
                monitor.originPhysX(),
                roundedInt((logicalX - (double) monitor.originLogicalX()) * monitor.scaleX())
        );
        int physY = Math.addExact(
                monitor.originPhysY(),
                roundedInt((logicalY - (double) monitor.originLogicalY()) * monitor.scaleY())
        );
        return new Point(physX, physY);
    }

    /**
     * Converts a physical-pixel rectangle on the given monitor to logical desktop coordinates.
     *
     * @param physRect physical-pixel rectangle
     * @param monitor  target monitor scale descriptor
     * @return corresponding logical rectangle with width and height clamped to at least 1
     */
    public static Rect physicalToLogical(Rect physRect, MonitorScale monitor) {
        Objects.requireNonNull(physRect, "physRect");
        Point origin = physicalToLogical(physRect.x(), physRect.y(), monitor);
        int width = Math.max(1, roundedInt(physRect.width() / monitor.scaleX()));
        int height = Math.max(1, roundedInt(physRect.height() / monitor.scaleY()));
        return new Rect(origin.x(), origin.y(), width, height);
    }

    /**
     * Converts a logical desktop rectangle on the given monitor to physical-pixel coordinates.
     *
     * @param logicalRect logical desktop rectangle
     * @param monitor     target monitor scale descriptor
     * @return corresponding physical-pixel rectangle with width and height clamped to at least 1
     */
    public static Rect logicalToPhysical(Rect logicalRect, MonitorScale monitor) {
        Objects.requireNonNull(logicalRect, "logicalRect");
        Point origin = logicalToPhysical(logicalRect.x(), logicalRect.y(), monitor);
        int width = Math.max(1, roundedInt(logicalRect.width() * monitor.scaleX()));
        int height = Math.max(1, roundedInt(logicalRect.height() * monitor.scaleY()));
        return new Rect(origin.x(), origin.y(), width, height);
    }

    /**
     * Returns candidate image-matching pyramid scales ordered by proximity to {@code activeScale}.
     * Includes {@code activeScale} deduplicated against {@code {0.5, 0.67, 1.0, 1.25, 1.5, 2.0}}.
     *
     * @param activeScale active display scale factor (finite and positive)
     * @return ordered array of unique candidate scales
     */
    public static double[] candidateTemplateScales(double activeScale) {
        validateScale(activeScale, "activeScale");
        List<Double> scales = new ArrayList<>(STANDARD_TEMPLATE_SCALES.length + 1);
        boolean activePresent = false;
        for (double candidate : STANDARD_TEMPLATE_SCALES) {
            if (Math.abs(candidate - activeScale) <= SCALE_DEDUPE_EPSILON) {
                activePresent = true;
            }
            scales.add(candidate);
        }
        if (!activePresent) {
            scales.add(activeScale);
        }
        scales.sort(Comparator
                .comparingDouble((Double s) -> Math.abs(s - activeScale))
                .thenComparingDouble(Double::doubleValue));
        double[] ordered = new double[scales.size()];
        for (int i = 0; i < scales.size(); i++) {
            ordered[i] = scales.get(i);
        }
        return ordered;
    }

    /**
     * Detects connected monitors via AWT {@link GraphicsEnvironment}.
     * Returns an empty list in headless environments without throwing {@link HeadlessException}.
     *
     * <p><b>Mixed-DPI multi-monitor caveat:</b> Physical origins are derived from each monitor's
     * own {@code originLogical * scale} independently rather than by accumulating neighbor monitor
     * dimensions across the virtual desktop. On mixed-DPI multi-monitor setups, verify or construct
     * {@link MonitorScale} with the exact platform framebuffer origin when cross-monitor accuracy
     * is required.</p>
     *
     * @return immutable list of detected monitors, or an empty list when headless
     */
    public static List<MonitorScale> detectMonitors() {
        if (GraphicsEnvironment.isHeadless()) {
            return List.of();
        }
        try {
            GraphicsDevice[] devices = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
            List<MonitorScale> monitors = new ArrayList<>(devices.length);
            for (int i = 0; i < devices.length; i++) {
                GraphicsConfiguration config = devices[i].getDefaultConfiguration();
                Rectangle bounds = config.getBounds();
                if (bounds.width <= 0 || bounds.height <= 0) {
                    continue;
                }
                AffineTransform transform = config.getDefaultTransform();
                double scaleX = safePositiveScale(transform.getScaleX());
                double scaleY = safePositiveScale(transform.getScaleY());
                monitors.add(new MonitorScale(i, bounds.x, bounds.y, bounds.width, bounds.height, scaleX, scaleY));
            }
            return List.copyOf(monitors);
        } catch (HeadlessException ignored) {
            return List.of();
        }
    }

    private static double validateScale(double scale, String name) {
        if (!Double.isFinite(scale) || scale <= 0.0) {
            throw new IllegalArgumentException("Monitor " + name + " must be finite and greater than zero.");
        }
        return scale;
    }

    private static double safePositiveScale(double scale) {
        return Double.isFinite(scale) && scale > 0.0 ? scale : 1.0;
    }

    private static int roundedInt(double value) {
        long rounded = Math.round(value);
        return Math.toIntExact(rounded);
    }
}
