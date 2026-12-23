package com.shaft.mcp;

import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Aligns live desktop click coordinates through {@link MultiMonitorCoordinateMapper}.
 */
public final class DesktopLiveCoordinateMapper {
    private static final Pattern XRANDR_LIST_MONITOR = Pattern.compile(
            "^\\s*\\d+:\\s+[+*]*(\\S+)\\s+(\\d+)(?:/\\d+)?x(\\d+)(?:/\\d+)?([+-]\\d+)([+-]\\d+).*$");
    private static final Pattern XRANDR_QUERY_MONITOR = Pattern.compile(
            "^(\\S+)\\s+connected(?:\\s+primary)?\\s+(\\d+)x(\\d+)([+-]\\d+)([+-]\\d+).*$");
    private DesktopLiveCoordinateMapper() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Round-trips an in-bounds pixel through the live monitor layout.
     * Points outside the virtual desktop stay unchanged so callers are not clamped.
     *
     * @param x physical x
     * @param y physical y
     * @return aligned point
     */
    public static int[] alignClick(int x, int y) {
        if (GraphicsEnvironment.isHeadless()) {
            return new int[] {x, y};
        }
        List<MultiMonitorCoordinateMapper.Monitor> monitors = liveMonitors();
        if (monitors.isEmpty()) {
            return new int[] {x, y};
        }
        return alignAgainst(x, y, monitors);
    }

    /**
     * Round-trips a point against an explicit monitor layout.
     *
     * @param x physical x
     * @param y physical y
     * @param monitors monitor layout
     * @return aligned point, or the original point when it lies outside the layout
     */
    public static int[] alignAgainst(int x, int y, List<MultiMonitorCoordinateMapper.Monitor> monitors) {
        MultiMonitorCoordinateMapper mapper = new MultiMonitorCoordinateMapper(monitors);
        double[] normalized = mapper.toNormalized(x, y);
        if (normalized[0] < 0.0 || normalized[0] > 1.0 || normalized[1] < 0.0 || normalized[1] > 1.0) {
            return new int[] {x, y};
        }
        int[] physical = mapper.toPhysical(normalized[0], normalized[1]);
        if (Math.abs(physical[0] - x) <= 1 && Math.abs(physical[1] - y) <= 1) {
            return physical;
        }
        return new int[] {x, y};
    }

    /**
     * Returns the live monitor geometry digest, or an empty string when no display is present.
     *
     * @return geometry digest
     */
    public static String liveGeometryDigest() {
        if (GraphicsEnvironment.isHeadless()) {
            return "";
        }
        List<MultiMonitorCoordinateMapper.Monitor> monitors = liveMonitors();
        if (monitors.isEmpty()) {
            return "";
        }
        return new MultiMonitorCoordinateMapper(monitors).geometryDigest();
    }

    /**
     * Parses monitor geometry from {@code xrandr --listmonitors} or {@code xrandr --query} output.
     *
     * @param xrandrOutput raw {@code xrandr} stdout
     * @return parsed monitors in output order (scale defaults to {@code 1.0})
     */
    public static List<MultiMonitorCoordinateMapper.Monitor> parseXrandrMonitors(String xrandrOutput) {
        List<MultiMonitorCoordinateMapper.Monitor> monitors = new ArrayList<>();
        if (xrandrOutput == null || xrandrOutput.isBlank()) {
            return monitors;
        }
        for (String line : xrandrOutput.split("\\R", -1)) {
            Matcher listMatcher = XRANDR_LIST_MONITOR.matcher(line);
            Matcher matcher = listMatcher.matches() ? listMatcher : XRANDR_QUERY_MONITOR.matcher(line);
            if (!matcher.matches()) {
                continue;
            }
            try {
                int width = Integer.parseInt(matcher.group(2));
                int height = Integer.parseInt(matcher.group(3));
                if (width <= 0 || height <= 0) {
                    continue;
                }
                int originX = Integer.parseInt(matcher.group(4));
                int originY = Integer.parseInt(matcher.group(5));
                monitors.add(new MultiMonitorCoordinateMapper.Monitor(
                        matcher.group(1), originX, originY, width, height, 1.0));
            } catch (NumberFormatException ignored) {
                // Skip malformed monitor line.
            }
        }
        return monitors;
    }

    static List<MultiMonitorCoordinateMapper.Monitor> liveMonitors() {
        if (GraphicsEnvironment.isHeadless()) {
            return List.of();
        }
        return monitorsFromDevices(GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices());
    }

    static List<MultiMonitorCoordinateMapper.Monitor> monitorsFromDevices(GraphicsDevice[] devices) {
        List<MultiMonitorCoordinateMapper.Monitor> monitors = new ArrayList<>();
        if (devices == null) {
            return monitors;
        }
        for (int i = 0; i < devices.length; i++) {
            if (devices[i] == null) {
                continue;
            }
            GraphicsConfiguration configuration = devices[i].getDefaultConfiguration();
            Rectangle bounds = configuration.getBounds();
            AffineTransform transform = configuration.getDefaultTransform();
            double scale = transform.getScaleX() <= 0 ? 1.0 : transform.getScaleX();
            monitors.add(new MultiMonitorCoordinateMapper.Monitor(
                    "display-" + i, bounds.x, bounds.y, bounds.width, bounds.height, scale));
        }
        return monitors;
    }
}
