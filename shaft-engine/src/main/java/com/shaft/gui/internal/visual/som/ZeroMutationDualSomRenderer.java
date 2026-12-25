package com.shaft.gui.internal.visual.som;

import org.jspecify.annotations.Nullable;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Objects;

/**
 * Pure Java2D zero-DOM-mutation Dual Set-of-Marks (SoM) overlay and pre-VLM PII/password
 * bounding-box redactor operating strictly on already-captured screenshots (#8597).
 *
 * <p>Uses locked CALIBER v2.0 SHAFT tokens ({@code #005596}, {@code #00335C}, {@code #FFFFFF})
 * and adds an alphanumeric visual grid fallback when A11y element coverage is sparse.</p>
 */
public final class ZeroMutationDualSomRenderer {
    private static final Color MARK_BLUE = new Color(0x00, 0x55, 0x96);
    private static final Color MASK_NAVY = new Color(0x00, 0x33, 0x5C);
    private static final Color LABEL_WHITE = new Color(0xFF, 0xFF, 0xFF);
    private static final Color GRID_SUBTLE = new Color(0x00, 0x55, 0x96, 96);

    /**
     * One bounding box collected from {@code getBoundingClientRect()} without DOM mutation.
     *
     * @param index 1-based mark index
     * @param x left pixel offset
     * @param y top pixel offset
     * @param width box width in pixels
     * @param height box height in pixels
     * @param sensitive {@code true} for password, OTP, bearer, or PII inputs masked before VLM/Allure dispatch
     */
    public record BoundingMark(int index, int x, int y, int width, int height, boolean sensitive) {
    }

    /**
     * Rendered Dual-SoM output with summary counts.
     *
     * @param image new copy of the frame with overlays and redactions painted
     * @param paintedMarks count of non-sensitive SoM boxes drawn
     * @param redactedBoxes count of sensitive PII/password boxes masked solid
     * @param gridFallbackApplied {@code true} when sparse A11y coverage triggered the visual grid overlay
     */
    public record SomRenderResult(
            BufferedImage image, int paintedMarks, int redactedBoxes, boolean gridFallbackApplied) {
        /** Stores a defensive copy of the rendered image. */
        public SomRenderResult {
            image = copyImage(Objects.requireNonNull(image, "image"));
        }

        /** Returns a defensive copy of the rendered image. */
        @Override
        public BufferedImage image() {
            return copyImage(image);
        }
    }

    private static BufferedImage copyImage(BufferedImage src) {
        BufferedImage dst = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.drawImage(src, 0, 0, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    private ZeroMutationDualSomRenderer() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Paints indexed Set-of-Marks boxes and solid PII/password masks onto a defensive copy of
     * {@code source} without modifying the DOM. Applies an alphanumeric grid overlay when fewer
     * than {@code sparseGridThreshold} non-sensitive marks are available.
     *
     * @param source original screenshot image
     * @param marks bounding boxes from A11y/DOM rect readout
     * @param sparseGridThreshold minimum marks below which visual grid fallback is drawn
     * @return rendered {@link SomRenderResult}
     */
    public static SomRenderResult render(
            BufferedImage source, @Nullable List<BoundingMark> marks, int sparseGridThreshold) {
        Objects.requireNonNull(source, "source");
        BufferedImage copy = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = copy.createGraphics();
        try {
            g.drawImage(source, 0, 0, null);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));

            List<BoundingMark> safeMarks = marks == null ? List.of() : marks;
            int painted = 0;
            int redacted = 0;
            for (BoundingMark mark : safeMarks) {
                if (mark == null || mark.width() <= 0 || mark.height() <= 0) {
                    continue;
                }
                if (mark.sensitive()) {
                    paintRedaction(g, mark, copy.getWidth(), copy.getHeight());
                    redacted++;
                } else {
                    paintMark(g, mark, copy.getWidth(), copy.getHeight());
                    painted++;
                }
            }
            boolean gridApplied = painted < Math.max(1, sparseGridThreshold);
            if (gridApplied) {
                paintAlphanumericGrid(g, copy.getWidth(), copy.getHeight());
            }
            return new SomRenderResult(copy, painted, redacted, gridApplied);
        } finally {
            g.dispose();
        }
    }

    private static void paintRedaction(Graphics2D g, BoundingMark mark, int imgW, int imgH) {
        int x = Math.clamp(mark.x(), 0, Math.max(0, imgW - 1));
        int y = Math.clamp(mark.y(), 0, Math.max(0, imgH - 1));
        int w = Math.min(mark.width(), imgW - x);
        int h = Math.min(mark.height(), imgH - y);
        g.setColor(MASK_NAVY);
        g.fillRect(x, y, w, h);
    }

    private static void paintMark(Graphics2D g, BoundingMark mark, int imgW, int imgH) {
        int x = Math.clamp(mark.x(), 0, Math.max(0, imgW - 1));
        int y = Math.clamp(mark.y(), 0, Math.max(0, imgH - 1));
        int w = Math.min(mark.width(), imgW - x);
        int h = Math.min(mark.height(), imgH - y);
        g.setColor(MARK_BLUE);
        g.setStroke(new BasicStroke(2.0f));
        g.drawRect(x, y, w, h);
        String label = String.valueOf(mark.index());
        int badgeW = Math.max(18, label.length() * 8 + 6);
        int badgeH = 16;
        g.fillRect(x, y, Math.min(badgeW, imgW - x), Math.min(badgeH, imgH - y));
        g.setColor(LABEL_WHITE);
        g.drawString(label, x + 3, Math.min(y + 12, imgH - 2));
    }

    private static void paintAlphanumericGrid(Graphics2D g, int width, int height) {
        int cols = 4;
        int rows = 4;
        int cellW = Math.max(1, width / cols);
        int cellH = Math.max(1, height / rows);
        g.setColor(GRID_SUBTLE);
        g.setStroke(new BasicStroke(1.0f));
        for (int c = 1; c < cols; c++) {
            g.drawLine(c * cellW, 0, c * cellW, height);
        }
        for (int r = 1; r < rows; r++) {
            g.drawLine(0, r * cellH, width, r * cellH);
        }
        g.setColor(MASK_NAVY);
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                String code = "" + (char) ('A' + r) + (c + 1);
                g.drawString(code, c * cellW + 4, r * cellH + 14);
            }
        }
    }
}
