package com.shaft.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Pure-JDK 17 queryable scene-frame defect oracle for shaft-mcp visual, Canvas, WebGL, and video E2E audits.
 * Zero external dependencies; zero copied lines from FSL-1.1-ALv2 sources.
 */
public final class QueryableSceneFrameAndDefectOracle {

    public static final String SCHEMA = "shaft-mcp/queryable-scene-frame-audit/v1";
    public static final double WCAG_NORMAL_TEXT_MIN = 4.5;
    public static final double WCAG_LARGE_TEXT_MIN = 3.0;
    public static final double WCAG_COLD_OPEN_WORDMARK_MIN = 8.0;
    public static final double SHORT_UTTERANCE_GRACE_SEC = 0.10;
    public static final double MIN_READING_CHARS_PER_SEC = 17.0;
    public static final int DEFAULT_STALL_THRESHOLD_FRAMES = 3;
    private static final Pattern HEX6 = Pattern.compile("[0-9A-Fa-f]{6}");

    private QueryableSceneFrameAndDefectOracle() {
    }

    public enum NodeRole {
        NORMAL_TEXT,
        LARGE_TEXT,
        COLD_OPEN_WORDMARK,
        CAPTION,
        STAGE_CARD
    }

    public enum Severity {
        P0,
        P1,
        P2,
        P3
    }

    public record SceneNodeSnapshot(
            String id,
            NodeRole role,
            double x1,
            double y1,
            double x2,
            double y2,
            double contentWidth,
            double contentHeight,
            String fgHex,
            String bgHex,
            String text,
            double captionDurationSec
    ) {
        public SceneNodeSnapshot {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(role, "role");
            requireFinite(x1, "x1");
            requireFinite(y1, "y1");
            requireFinite(x2, "x2");
            requireFinite(y2, "y2");
            if (x2 < x1 || y2 < y1) {
                throw new IllegalArgumentException("Inverted node box: [" + x1 + "," + y1 + "," + x2 + "," + y2 + "]");
            }
            requireNonNegativeFinite(contentWidth, "contentWidth");
            requireNonNegativeFinite(contentHeight, "contentHeight");
            requireNonNegativeFinite(captionDurationSec, "captionDurationSec");
        }
    }

    public record FrameSnapshot(
            int frameIndex,
            int viewportWidth,
            int viewportHeight,
            double safeInsetPx,
            String lumaHash,
            List<SceneNodeSnapshot> nodes
    ) {
        public FrameSnapshot {
            if (viewportWidth <= 0 || viewportHeight <= 0) {
                throw new IllegalArgumentException("Viewport dimensions must be positive");
            }
            requireNonNegativeFinite(safeInsetPx, "safeInsetPx");
            Objects.requireNonNull(lumaHash, "lumaHash");
            if (lumaHash.isBlank()) {
                throw new IllegalArgumentException("lumaHash must not be blank");
            }
            nodes = List.copyOf(Objects.requireNonNull(nodes, "nodes"));
        }
    }

    public record DefectFinding(
            Severity severity,
            String code,
            int frameIndex,
            String targetId,
            String measured,
            String threshold,
            String remediation
    ) {
        public DefectFinding {
            Objects.requireNonNull(severity, "severity");
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(targetId, "targetId");
            Objects.requireNonNull(measured, "measured");
            Objects.requireNonNull(threshold, "threshold");
            Objects.requireNonNull(remediation, "remediation");
        }
    }

    public record AuditReport(
            String schema,
            boolean passed,
            int framesAudited,
            List<DefectFinding> defects
    ) {
        public AuditReport {
            Objects.requireNonNull(schema, "schema");
            defects = List.copyOf(Objects.requireNonNull(defects, "defects"));
        }

        /** Serializes this audit report to RFC 8259 JSON. */
        public String toJson() {
            StringBuilder sb = new StringBuilder(256);
            sb.append("{\"schema\":\"").append(escape(schema))
              .append("\",\"passed\":").append(passed)
              .append(",\"framesAudited\":").append(framesAudited)
              .append(",\"defectCount\":").append(defects.size())
              .append(",\"defects\":[");
            for (int i = 0; i < defects.size(); i++) {
                DefectFinding d = defects.get(i);
                if (i > 0) {
                    sb.append(',');
                }
                sb.append("{\"severity\":\"").append(d.severity().name())
                  .append("\",\"code\":\"").append(escape(d.code()))
                  .append("\",\"frameIndex\":").append(d.frameIndex())
                  .append(",\"targetId\":\"").append(escape(d.targetId()))
                  .append("\",\"measured\":\"").append(escape(d.measured()))
                  .append("\",\"threshold\":\"").append(escape(d.threshold()))
                  .append("\",\"remediation\":\"").append(escape(d.remediation()))
                  .append("\"}");
            }
            sb.append("]}");
            return sb.toString();
        }
    }

    /** Computes the WCAG 2.2 relative-luminance contrast ratio for two 6-digit sRGB hex colors. */
    public static double computeWcagContrast(String fgHex, String bgHex) {
        double l1 = relativeLuminance(fgHex);
        double l2 = relativeLuminance(bgHex);
        double hi = Math.max(l1, l2);
        double lo = Math.min(l1, l2);
        return (hi + 0.05) / (lo + 0.05);
    }

    /** Audits frame snapshots for overflow, safe-zone breaches, low contrast, short captions, and stalls. */
    public static AuditReport auditFrames(List<FrameSnapshot> frames, int stallThresholdFrames) {
        Objects.requireNonNull(frames, "frames");
        if (stallThresholdFrames < 2) {
            throw new IllegalArgumentException("stallThresholdFrames must be >= 2, got: " + stallThresholdFrames);
        }
        List<DefectFinding> findings = new ArrayList<>();
        String prevHash = null;
        int identicalRun = 0;

        for (FrameSnapshot frame : frames) {
            Objects.requireNonNull(frame, "frame");
            if (prevHash != null
                    && MessageDigest.isEqual(
                            frame.lumaHash().getBytes(StandardCharsets.UTF_8),
                            prevHash.getBytes(StandardCharsets.UTF_8))) {
                identicalRun++;
                if (identicalRun >= stallThresholdFrames) {
                    findings.add(new DefectFinding(
                            Severity.P1,
                            "FROZEN_FRAME_STALL",
                            frame.frameIndex(),
                            "__frame__",
                            identicalRun + " identical frames",
                            "< " + stallThresholdFrames + " frames",
                            "Verify animation clock reads current frame rather than static state."
                    ));
                }
            } else {
                prevHash = frame.lumaHash();
                identicalRun = 1;
            }

            double inset = frame.safeInsetPx();
            for (SceneNodeSnapshot n : frame.nodes()) {
                auditNode(frame, inset, n, findings);
            }
        }

        boolean blocking = findings.stream().anyMatch(f -> f.severity() == Severity.P0 || f.severity() == Severity.P1);
        return new AuditReport(SCHEMA, !blocking, frames.size(), findings);
    }

    private static void auditNode(
            FrameSnapshot frame, double inset, SceneNodeSnapshot n, List<DefectFinding> findings) {
        checkOverflow(frame.frameIndex(), n, findings);
        checkSafeViewport(frame, inset, n, findings);
        checkContrast(frame.frameIndex(), n, findings);
        checkCaptionDuration(frame.frameIndex(), n, findings);
    }

    private static void checkOverflow(int frameIndex, SceneNodeSnapshot n, List<DefectFinding> findings) {
        double boxW = Math.max(0.0, n.x2() - n.x1());
        double boxH = Math.max(0.0, n.y2() - n.y1());
        if (n.contentWidth() > boxW + 0.5 || n.contentHeight() > boxH + 0.5) {
            findings.add(new DefectFinding(
                    Severity.P0,
                    "TEXT_BOX_OVERFLOW",
                    frameIndex,
                    n.id(),
                    String.format(Locale.ROOT, "%.1fx%.1f", n.contentWidth(), n.contentHeight()),
                    String.format(Locale.ROOT, "<= %.1fx%.1f", boxW, boxH),
                    "Clamp font size or widen container box to eliminate glyph clipping."
            ));
        }
    }

    private static void checkSafeViewport(
            FrameSnapshot frame, double inset, SceneNodeSnapshot n, List<DefectFinding> findings) {
        if (n.x1() < inset || n.y1() < inset
                || n.x2() > frame.viewportWidth() - inset
                || n.y2() > frame.viewportHeight() - inset) {
            findings.add(new DefectFinding(
                    Severity.P1,
                    "SAFE_VIEWPORT_BREACH",
                    frame.frameIndex(),
                    n.id(),
                    String.format(Locale.ROOT, "[%.1f,%.1f,%.1f,%.1f]", n.x1(), n.y1(), n.x2(), n.y2()),
                    "inset >= " + inset + "px",
                    "Move element inside platform UI safe margins."
            ));
        }
    }

    private static void checkContrast(int frameIndex, SceneNodeSnapshot n, List<DefectFinding> findings) {
        if (n.fgHex() == null || n.bgHex() == null || n.fgHex().isBlank() || n.bgHex().isBlank()) {
            return;
        }
        double cr = computeWcagContrast(n.fgHex(), n.bgHex());
        double minCr = switch (n.role()) {
            case COLD_OPEN_WORDMARK -> WCAG_COLD_OPEN_WORDMARK_MIN;
            case LARGE_TEXT -> WCAG_LARGE_TEXT_MIN;
            default -> WCAG_NORMAL_TEXT_MIN;
        };
        if (cr + 1e-6 < minCr) {
            findings.add(new DefectFinding(
                    Severity.P0,
                    "CONTRAST_BELOW_THRESHOLD",
                    frameIndex,
                    n.id(),
                    String.format(Locale.ROOT, "%.2f:1", cr),
                    String.format(Locale.ROOT, ">= %.1f:1 (%s)", minCr, n.role().name()),
                    "Adjust foreground or background sRGB hex to satisfy WCAG 2.2 AA."
            ));
        }
    }

    private static void checkCaptionDuration(int frameIndex, SceneNodeSnapshot n, List<DefectFinding> findings) {
        if (n.role() != NodeRole.CAPTION || n.text() == null || n.text().isBlank()) {
            return;
        }
        double reqSec = Math.max(0.0, (n.text().trim().length() / MIN_READING_CHARS_PER_SEC) - SHORT_UTTERANCE_GRACE_SEC);
        if (n.captionDurationSec() + 1e-6 < reqSec) {
            findings.add(new DefectFinding(
                    Severity.P1,
                    "CAPTION_DURATION_TOO_SHORT",
                    frameIndex,
                    n.id(),
                    String.format(Locale.ROOT, "%.2fs", n.captionDurationSec()),
                    String.format(Locale.ROOT, ">= %.2fs (with 0.10s grace)", reqSec),
                    "Extend caption hold or split clause into <= 8 words."
            ));
        }
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite, got: " + value);
        }
    }

    private static void requireNonNegativeFinite(double value, String name) {
        if (!Double.isFinite(value) || value < 0.0) {
            throw new IllegalArgumentException(name + " must be finite and >= 0, got: " + value);
        }
    }

    private static double relativeLuminance(String hex) {
        Objects.requireNonNull(hex, "hex");
        String clean = hex.startsWith("#") ? hex.substring(1) : hex;
        if (!HEX6.matcher(clean).matches()) {
            throw new IllegalArgumentException("Expected 6-digit sRGB hex, got: " + hex);
        }
        int r = Integer.parseInt(clean.substring(0, 2), 16);
        int g = Integer.parseInt(clean.substring(2, 4), 16);
        int b = Integer.parseInt(clean.substring(4, 6), 16);
        return 0.2126 * channelLin(r) + 0.7152 * channelLin(g) + 0.0722 * channelLin(b);
    }

    private static double channelLin(int c) {
        double v = c / 255.0;
        return v <= 0.04045 ? (v / 12.92) : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    private static String escape(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            appendEscaped(out, ch);
        }
        return out.toString();
    }

    private static void appendEscaped(StringBuilder out, char ch) {
        switch (ch) {
            case '\\' -> out.append("\\\\");
            case '"' -> out.append("\\\"");
            case '\b' -> out.append("\\b");
            case '\f' -> out.append("\\f");
            case '\n' -> out.append("\\n");
            case '\r' -> out.append("\\r");
            case '\t' -> out.append("\\t");
            default -> {
                if (ch < 0x20) {
                    out.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                } else {
                    out.append(ch);
                }
            }
        }
    }
}
