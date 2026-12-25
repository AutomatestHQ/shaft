package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bijective mixed-DPI multi-monitor coordinate mapper for live XRandR {@code --setmonitor}
 * and 2D/stacked virtual desktop layouts, including negative-origin logical coordinates.
 */
public final class DesktopMonitorCoordinateMapper {
    private static final Pattern LIST_MONITOR_LINE = Pattern.compile(
            "^\\s*\\d+:\\s+([+*]*)(\\S+)\\s+(\\d+)(?:/(\\d+))?x(\\d+)(?:/(\\d+))?([+-]\\d+)([+-]\\d+)(?:\\s+(.*))?$");
    private static final double BASELINE_DPI = 96.0;
    private static final double MM_PER_INCH = 25.4;
    private static final int MAX_XRANDR_BYTES = 1024 * 1024;

    /**
     * One physical monitor geometry with derived DPI scale and logical coordinates.
     *
     * @param id monitor name
     * @param physicalX physical framebuffer origin X
     * @param physicalY physical framebuffer origin Y
     * @param physicalWidth physical width in pixels
     * @param physicalHeight physical height in pixels
     * @param widthMm physical width in millimeters (0 if unknown)
     * @param heightMm physical height in millimeters (0 if unknown)
     * @param scale DPI scale factor (e.g. {@code 1.0}, {@code 1.5}, {@code 2.0})
     * @param primary whether this monitor is the logical origin {@code (0, 0)}
     * @param hasHardwareOutput whether XRandR lists an attached hardware output name
     */
    public record Monitor(
            String id,
            int physicalX,
            int physicalY,
            int physicalWidth,
            int physicalHeight,
            int widthMm,
            int heightMm,
            double scale,
            boolean primary,
            boolean hasHardwareOutput) {
        /** Validates positive dimensions and positive DPI scale. */
        public Monitor {
            Objects.requireNonNull(id, "id");
            if (physicalWidth <= 0 || physicalHeight <= 0) {
                throw new IllegalArgumentException("Monitor dimensions must be positive.");
            }
            if (scale <= 0.0 || !Double.isFinite(scale)) {
                throw new IllegalArgumentException("Monitor scale must be finite and positive.");
            }
        }

        /**
         * Returns logical width in scaled desktop units.
         *
         * @return logical width
         */
        public double logicalWidth() {
            return physicalWidth / scale;
        }

        /**
         * Returns logical height in scaled desktop units.
         *
         * @return logical height
         */
        public double logicalHeight() {
            return physicalHeight / scale;
        }
    }

    /**
     * Monitor anchored in logical desktop space (monitors left/above primary have negative origins).
     *
     * @param monitor backing physical monitor
     * @param logicalX logical origin X (may be negative)
     * @param logicalY logical origin Y (may be negative)
     * @param logicalWidth logical width
     * @param logicalHeight logical height
     */
    public record LogicalMonitor(
            Monitor monitor,
            double logicalX,
            double logicalY,
            double logicalWidth,
            double logicalHeight) {
        boolean containsLogical(double lx, double ly) {
            return lx >= logicalX && lx < logicalX + logicalWidth
                    && ly >= logicalY && ly < logicalY + logicalHeight;
        }

        boolean containsPhysical(int px, int py) {
            return px >= monitor.physicalX() && px < monitor.physicalX() + monitor.physicalWidth()
                    && py >= monitor.physicalY() && py < monitor.physicalY() + monitor.physicalHeight();
        }

        double distanceSquaredLogical(double lx, double ly) {
            double clampedX = Math.max(logicalX, Math.min(lx, logicalX + logicalWidth));
            double clampedY = Math.max(logicalY, Math.min(ly, logicalY + logicalHeight));
            double dx = lx - clampedX;
            double dy = ly - clampedY;
            return dx * dx + dy * dy;
        }

        double distanceSquaredPhysical(int px, int py) {
            int maxX = monitor.physicalX() + monitor.physicalWidth() - 1;
            int maxY = monitor.physicalY() + monitor.physicalHeight() - 1;
            int clampedX = Math.max(monitor.physicalX(), Math.min(px, maxX));
            int clampedY = Math.max(monitor.physicalY(), Math.min(py, maxY));
            double dx = (double) px - clampedX;
            double dy = (double) py - clampedY;
            return dx * dx + dy * dy;
        }
    }

    private final List<LogicalMonitor> layout;
    private final int minPhysX;
    private final int minPhysY;
    private final int maxPhysX;
    private final int maxPhysY;

    /**
     * Builds a mapper with the specified monitor designated as logical origin {@code (0, 0)}.
     * Monitors placed to the left or above {@code primaryId} receive negative logical origins.
     *
     * @param monitors non-empty monitor list
     * @param primaryId monitor id acting as logical origin, or {@code null} to use the first primary/rightmost monitor
     */
    public DesktopMonitorCoordinateMapper(List<Monitor> monitors, @Nullable String primaryId) {
        Objects.requireNonNull(monitors, "monitors");
        if (monitors.isEmpty()) {
            throw new IllegalArgumentException("At least one monitor is required.");
        }
        List<Monitor> ordered = new ArrayList<>(monitors);
        ordered.sort(Comparator.comparingInt(Monitor::physicalX).thenComparingInt(Monitor::physicalY));
        Monitor anchor = selectAnchor(ordered, primaryId);
        this.layout = buildLogicalLayout(ordered, anchor);
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (Monitor m : ordered) {
            minX = Math.min(minX, m.physicalX());
            minY = Math.min(minY, m.physicalY());
            maxX = Math.max(maxX, m.physicalX() + m.physicalWidth());
            maxY = Math.max(maxY, m.physicalY() + m.physicalHeight());
        }
        this.minPhysX = minX;
        this.minPhysY = minY;
        this.maxPhysX = maxX;
        this.maxPhysY = maxY;
    }

    /**
     * Returns the computed logical monitor layout.
     *
     * @return immutable list of logical monitors
     */
    public List<LogicalMonitor> logicalMonitors() {
        return List.copyOf(layout);
    }

    /**
     * Returns how many distinct DPI scale factors exist in this layout.
     *
     * @return count of unique DPI scales
     */
    public int distinctScaleCount() {
        Set<Long> scales = new LinkedHashSet<>();
        for (LogicalMonitor lm : layout) {
            scales.add(Math.round(lm.monitor().scale() * 100.0));
        }
        return scales.size();
    }

    /**
     * Returns {@code true} when at least one monitor has a negative logical origin.
     *
     * @return {@code true} if any monitor starts at negative logical X or Y
     */
    public boolean hasNegativeLogicalOrigin() {
        for (LogicalMonitor lm : layout) {
            if (lm.logicalX() < 0.0 || lm.logicalY() < 0.0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Maps normalized {@code [0, 1]} virtual desktop coordinates to valid in-bounds physical
     * framebuffer pixels {@code [minPhysX..maxPhysX-1, minPhysY..maxPhysY-1]}.
     *
     * @param nx normalized X in {@code [0, 1]} (must be finite)
     * @param ny normalized Y in {@code [0, 1]} (must be finite)
     * @return {@code [px, py]} physical pixel coordinates
     */
    public int[] normalizedToPhysical(double nx, double ny) {
        requireFinite(nx, ny);
        int spanX = Math.max(0, maxPhysX - minPhysX - 1);
        int spanY = Math.max(0, maxPhysY - minPhysY - 1);
        int px = minPhysX + (int) Math.round(clamp01(nx) * spanX);
        int py = minPhysY + (int) Math.round(clamp01(ny) * spanY);
        return new int[]{px, py};
    }

    /**
     * Maps physical framebuffer pixels back to normalized {@code [0, 1]} coordinates.
     *
     * @param px physical X
     * @param py physical Y
     * @return {@code [nx, ny]} normalized coordinates
     */
    public double[] physicalToNormalized(int px, int py) {
        int spanX = Math.max(0, maxPhysX - minPhysX - 1);
        int spanY = Math.max(0, maxPhysY - minPhysY - 1);
        double nx = spanX == 0 ? 0.0 : (px - minPhysX) / (double) spanX;
        double ny = spanY == 0 ? 0.0 : (py - minPhysY) / (double) spanY;
        return new double[]{nx, ny};
    }

    /**
     * Maps logical desktop coordinates (including negative coordinates on monitors left/above primary)
     * to physical framebuffer pixels using the target monitor's DPI scale factor.
     *
     * @param lx logical X (must be finite; may be negative)
     * @param ly logical Y (must be finite; may be negative)
     * @return {@code [px, py]} physical pixels
     */
    public int[] logicalToPhysical(double lx, double ly) {
        requireFinite(lx, ly);
        LogicalMonitor target = findByLogical(lx, ly);
        Monitor m = target.monitor();
        long rawPx = m.physicalX() + Math.round((lx - target.logicalX()) * m.scale());
        long rawPy = m.physicalY() + Math.round((ly - target.logicalY()) * m.scale());
        if (target.containsLogical(lx, ly)) {
            int maxPx = m.physicalX() + m.physicalWidth() - 1;
            int maxPy = m.physicalY() + m.physicalHeight() - 1;
            return new int[]{
                    (int) Math.max(m.physicalX(), Math.min(rawPx, maxPx)),
                    (int) Math.max(m.physicalY(), Math.min(rawPy, maxPy))};
        }
        int clampedX = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, rawPx));
        int clampedY = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, rawPy));
        return new int[]{clampedX, clampedY};
    }

    /**
     * Maps physical framebuffer pixels back to logical coordinates (preserving negative origins).
     *
     * @param px physical X
     * @param py physical Y
     * @return {@code [lx, ly]} logical coordinates
     */
    public double[] physicalToLogical(int px, int py) {
        LogicalMonitor target = findByPhysical(px, py);
        Monitor m = target.monitor();
        double lx = target.logicalX() + (px - m.physicalX()) / m.scale();
        double ly = target.logicalY() + (py - m.physicalY()) / m.scale();
        return new double[]{lx, ly};
    }

    /**
     * Parses {@code xrandr --listmonitors} output into {@link Monitor} records with derived DPI scales.
     *
     * @param xrandrOutput raw {@code xrandr --listmonitors} stdout
     * @return parsed monitor list
     */
    public static List<Monitor> parseXrandrListMonitors(@Nullable String xrandrOutput) {
        if (xrandrOutput == null || xrandrOutput.isBlank()) {
            return List.of();
        }
        List<Monitor> monitors = new ArrayList<>();
        for (String line : xrandrOutput.split("\\R", -1)) {
            Monitor parsed = parseMonitorLine(line);
            if (parsed != null) {
                monitors.add(parsed);
            }
        }
        return List.copyOf(monitors);
    }

    /**
     * Prefers user-created virtual {@code --setmonitor} viewports (no attached hardware output)
     * when at least two exist, so an enclosing single-screen root output does not mask them.
     *
     * @param allMonitors parsed monitor list
     * @return active viewport list
     */
    public static List<Monitor> selectActiveViewports(List<Monitor> allMonitors) {
        List<Monitor> virtual = new ArrayList<>();
        for (Monitor m : allMonitors) {
            if (!m.hasHardwareOutput()) {
                virtual.add(m);
            }
        }
        return virtual.size() >= 2 ? List.copyOf(virtual) : List.copyOf(allMonitors);
    }

    /**
     * Derives a DPI scale factor from pixel width and physical millimeter width.
     *
     * @param pixels pixel width
     * @param millimeters physical millimeter width
     * @return derived scale factor rounded to 2 decimal places, or {@code 1.0} if unknown
     */
    public static double deriveScaleFromMm(int pixels, int millimeters) {
        if (pixels <= 0 || millimeters <= 0) {
            return 1.0;
        }
        double dpi = pixels / (millimeters / MM_PER_INCH);
        double clamped = Math.max(0.5, Math.min(4.0, dpi / BASELINE_DPI));
        return Math.round(clamped * 100.0) / 100.0;
    }

    /**
     * Queries {@code xrandr --listmonitors} on the current X11 display using bounded async draining.
     *
     * @return parsed monitors, or empty list if unavailable
     */
    public static List<Monitor> queryLiveXrandrMonitors() {
        BoundedProcessRunner.Outcome out = BoundedProcessRunner.run(
                new ProcessBuilder("xrandr", "--listmonitors"), 3_000L, MAX_XRANDR_BYTES);
        return out.exitCode() == 0 ? parseXrandrListMonitors(out.stdout()) : List.of();
    }

    private static void requireFinite(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y)) {
            throw new IllegalArgumentException("Coordinates must be finite: (" + x + ", " + y + ")");
        }
    }

    private static @Nullable Monitor parseMonitorLine(String line) {
        Matcher m = LIST_MONITOR_LINE.matcher(line);
        if (!m.matches()) {
            return null;
        }
        try {
            String flags = m.group(1);
            String name = m.group(2);
            int width = Integer.parseInt(m.group(3));
            int widthMm = m.group(4) == null ? 0 : Integer.parseInt(m.group(4));
            int height = Integer.parseInt(m.group(5));
            int heightMm = m.group(6) == null ? 0 : Integer.parseInt(m.group(6));
            int ox = Integer.parseInt(m.group(7));
            int oy = Integer.parseInt(m.group(8));
            String outputs = m.group(9);
            if (width <= 0 || height <= 0) {
                return null;
            }
            double scale = deriveScaleFromMm(width, widthMm);
            boolean primary = flags != null && flags.contains("*");
            boolean hasOutput = outputs != null && !outputs.isBlank();
            return new Monitor(name, ox, oy, width, height, widthMm, heightMm, scale, primary, hasOutput);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Monitor selectAnchor(List<Monitor> ordered, @Nullable String primaryId) {
        if (primaryId != null && !primaryId.isBlank()) {
            for (Monitor m : ordered) {
                if (primaryId.equals(m.id())) {
                    return m;
                }
            }
        }
        for (Monitor m : ordered) {
            if (m.primary()) {
                return m;
            }
        }
        return ordered.get(ordered.size() - 1);
    }

    private static List<LogicalMonitor> buildLogicalLayout(List<Monitor> ordered, Monitor anchor) {
        int anchorIndex = ordered.indexOf(anchor);
        LogicalMonitor[] slots = new LogicalMonitor[ordered.size()];
        slots[anchorIndex] = new LogicalMonitor(anchor, 0.0, 0.0, anchor.logicalWidth(), anchor.logicalHeight());
        Deque<Integer> queue = new ArrayDeque<>();
        queue.add(anchorIndex);
        while (!queue.isEmpty()) {
            LogicalMonitor base = slots[queue.removeFirst()];
            for (int i = 0; i < ordered.size(); i++) {
                if (slots[i] == null) {
                    LogicalMonitor adjacent = placeIfAdjacent(base, ordered.get(i));
                    if (adjacent != null) {
                        slots[i] = adjacent;
                        queue.addLast(i);
                    }
                }
            }
        }
        for (int i = 0; i < ordered.size(); i++) {
            if (slots[i] == null) {
                Monitor m = ordered.get(i);
                double lx = (m.physicalX() - anchor.physicalX()) / m.scale();
                double ly = (m.physicalY() - anchor.physicalY()) / m.scale();
                slots[i] = new LogicalMonitor(m, lx, ly, m.logicalWidth(), m.logicalHeight());
            }
        }
        return List.of(slots);
    }

    private static @Nullable LogicalMonitor placeIfAdjacent(LogicalMonitor base, Monitor cand) {
        Monitor bm = base.monitor();
        boolean verticalSpanOverlaps = cand.physicalY() + cand.physicalHeight() > bm.physicalY()
                && cand.physicalY() < bm.physicalY() + bm.physicalHeight();
        boolean horizontalSpanOverlaps = cand.physicalX() + cand.physicalWidth() > bm.physicalX()
                && cand.physicalX() < bm.physicalX() + bm.physicalWidth();
        if (verticalSpanOverlaps && cand.physicalX() == bm.physicalX() + bm.physicalWidth()) {
            double ly = base.logicalY() + (cand.physicalY() - bm.physicalY()) / bm.scale();
            return new LogicalMonitor(cand, base.logicalX() + base.logicalWidth(), ly,
                    cand.logicalWidth(), cand.logicalHeight());
        }
        if (verticalSpanOverlaps && cand.physicalX() + cand.physicalWidth() == bm.physicalX()) {
            double ly = base.logicalY() + (cand.physicalY() - bm.physicalY()) / bm.scale();
            return new LogicalMonitor(cand, base.logicalX() - cand.logicalWidth(), ly,
                    cand.logicalWidth(), cand.logicalHeight());
        }
        if (horizontalSpanOverlaps && cand.physicalY() == bm.physicalY() + bm.physicalHeight()) {
            double lx = base.logicalX() + (cand.physicalX() - bm.physicalX()) / bm.scale();
            return new LogicalMonitor(cand, lx, base.logicalY() + base.logicalHeight(),
                    cand.logicalWidth(), cand.logicalHeight());
        }
        if (horizontalSpanOverlaps && cand.physicalY() + cand.physicalHeight() == bm.physicalY()) {
            double lx = base.logicalX() + (cand.physicalX() - bm.physicalX()) / bm.scale();
            return new LogicalMonitor(cand, lx, base.logicalY() - cand.logicalHeight(),
                    cand.logicalWidth(), cand.logicalHeight());
        }
        return null;
    }

    private LogicalMonitor findByLogical(double lx, double ly) {
        for (LogicalMonitor lm : layout) {
            if (lm.containsLogical(lx, ly)) {
                return lm;
            }
        }
        LogicalMonitor closest = layout.get(0);
        double bestDist = closest.distanceSquaredLogical(lx, ly);
        for (int i = 1; i < layout.size(); i++) {
            LogicalMonitor lm = layout.get(i);
            double d = lm.distanceSquaredLogical(lx, ly);
            if (d < bestDist) {
                bestDist = d;
                closest = lm;
            }
        }
        return closest;
    }

    private LogicalMonitor findByPhysical(int px, int py) {
        for (LogicalMonitor lm : layout) {
            if (lm.containsPhysical(px, py)) {
                return lm;
            }
        }
        LogicalMonitor closest = layout.get(0);
        double bestDist = closest.distanceSquaredPhysical(px, py);
        for (int i = 1; i < layout.size(); i++) {
            LogicalMonitor lm = layout.get(i);
            double d = lm.distanceSquaredPhysical(px, py);
            if (d < bestDist) {
                bestDist = d;
                closest = lm;
            }
        }
        return closest;
    }

    private static double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }
}
