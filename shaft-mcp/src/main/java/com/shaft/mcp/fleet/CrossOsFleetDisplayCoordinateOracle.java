package com.shaft.mcp.fleet;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure-JDK 17 (+0 Maven deps) Cross-OS Fleet Display, Mixed-DPI Coordinate &amp; HUD-Exclusion Oracle
 * for shaft-mcp, coordinating SHAFT live-attach drivers with Chaos Control v5.0 N-Device Fleet
 * interactive remote viewing and agent takeover epochs.
 */
public final class CrossOsFleetDisplayCoordinateOracle {

    private CrossOsFleetDisplayCoordinateOracle() {
    }

    public record DisplayGeometry(
            String displayId,
            int originX,
            int originY,
            int logicalWidth,
            int logicalHeight,
            double scaleFactor,
            boolean hudExcludedFromCapture) {
        public DisplayGeometry {
            Objects.requireNonNull(displayId, "displayId");
            if (displayId.isBlank()) {
                throw new IllegalArgumentException("displayId must not be blank");
            }
            if (logicalWidth <= 0 || logicalHeight <= 0 || !Double.isFinite(scaleFactor) || scaleFactor <= 0.0) {
                throw new IllegalArgumentException("Display dimensions and finite scaleFactor must be positive");
            }
            long maxDesktopX = (long) originX + logicalWidth - 1L;
            long maxDesktopY = (long) originY + logicalHeight - 1L;
            if (maxDesktopX > Integer.MAX_VALUE || maxDesktopY > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Display desktop coordinate range overflows int");
            }
            long pw = Math.round(logicalWidth * scaleFactor);
            long ph = Math.round(logicalHeight * scaleFactor);
            if (pw <= 0 || pw > Integer.MAX_VALUE || ph <= 0 || ph > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Scaled physical display dimensions out of int bounds");
            }
        }

        /** Returns the rounded physical pixel width for this display. */
        public int physicalWidth() {
            return (int) Math.round(logicalWidth * scaleFactor);
        }

        /** Returns the rounded physical pixel height for this display. */
        public int physicalHeight() {
            return (int) Math.round(logicalHeight * scaleFactor);
        }
    }

    public record MappedPoint(int desktopX, int desktopY, int streamPixelX, int streamPixelY) {
    }

    /** Maps normalized {@code [0.0, 1.0]} coordinates onto logical desktop and physical stream pixels. */
    public static MappedPoint mapNormalizedToMixedDpi(DisplayGeometry display, double normX, double normY) {
        Objects.requireNonNull(display, "display");
        if (!Double.isFinite(normX) || !Double.isFinite(normY)
                || normX < 0.0 || normX > 1.0 || normY < 0.0 || normY > 1.0) {
            throw new IllegalArgumentException("Normalized coordinates must be finite within [0.0, 1.0]");
        }
        int lx = display.originX() + (int) Math.round(normX * Math.max(0, display.logicalWidth() - 1));
        int ly = display.originY() + (int) Math.round(normY * Math.max(0, display.logicalHeight() - 1));
        int px = (int) Math.round(normX * Math.max(0, display.physicalWidth() - 1));
        int py = (int) Math.round(normY * Math.max(0, display.physicalHeight() - 1));
        return new MappedPoint(lx, ly, px, py);
    }

    /** Audits HUD exclusion, capture latency budget, zero B-frames, and FLAG_SECURE banner parity. */
    public static List<String> auditCaptureParityAndLatency(
            DisplayGeometry display,
            double captureP50Millis,
            int bFrameCount,
            boolean flagSecureSurface,
            boolean surfacedProtectedBanner) {
        Objects.requireNonNull(display, "display");
        List<String> errs = new ArrayList<>();
        if (!display.hudExcludedFromCapture()) {
            errs.add("GUIDE_HUD_LEAKED_INTO_STREAM:" + display.displayId());
        }
        if (!Double.isFinite(captureP50Millis) || captureP50Millis < 0.0) {
            errs.add("INVALID_CAPTURE_P50_MILLIS:" + captureP50Millis);
        } else if (captureP50Millis >= 6.0) {
            errs.add("CAPTURE_P50_EXCEEDS_6MS_BUDGET:" + captureP50Millis);
        }
        if (bFrameCount != 0) {
            errs.add("NON_ZERO_BFRAMES_IN_INTERACTIVE_STREAM:" + bFrameCount);
        }
        if (flagSecureSurface && !surfacedProtectedBanner) {
            errs.add("SILENT_BLACK_FRAME_WITHOUT_SECURE_SURFACE_BANNER");
        }
        return List.copyOf(errs);
    }
}
