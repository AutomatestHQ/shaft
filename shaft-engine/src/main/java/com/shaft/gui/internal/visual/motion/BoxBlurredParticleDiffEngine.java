package com.shaft.gui.internal.visual.motion;

import java.awt.image.BufferedImage;
import java.util.Objects;

/**
 * Separable {@code O(W*H)} summed-area integral-image box-blur luminance/chroma comparator
 * preventing stochastic WebGL/Canvas particle noise false positives while catching missing
 * layers or shaders (#8598).
 */
public final class BoxBlurredParticleDiffEngine {
    /** Default rest-frame pixel mismatch budget ({@code 0.5%}). */
    public static final double DEFAULT_REST_MISMATCH_RATIO = 0.005d;
    /** Default active-frame pixel mismatch budget ({@code 2.0%}). */
    public static final double DEFAULT_ACTIVE_MISMATCH_RATIO = 0.020d;

    /**
     * Comparison verdict over two-pass box-blurred frames.
     *
     * @param passed {@code true} when {@code mismatchRatio <= maxMismatchRatio}
     * @param mismatchRatio fraction of pixels exceeding {@code channelTolerance}
     * @param meanChannelDelta mean RGB channel delta in {@code [0, 255]}
     */
    public record ParticleDiffResult(boolean passed, double mismatchRatio, double meanChannelDelta) {
    }

    private BoxBlurredParticleDiffEngine() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Compares two same-dimension images after applying a two-pass {@code O(W*H)} integral-image
     * box blur of {@code radiusPx} pixels (clamped to {@code [1, 16]}).
     *
     * @param baseline expected frame
     * @param actual candidate frame
     * @param radiusPx blur radius in pixels (recommended {@code 4..12})
     * @param channelTolerance per-channel tolerance in {@code [0, 255]}
     * @param maxMismatchRatio maximum allowed mismatched pixel fraction in {@code [0.0, 1.0]}
     * @return deterministic {@link ParticleDiffResult}
     */
    public static ParticleDiffResult compare(
            BufferedImage baseline,
            BufferedImage actual,
            int radiusPx,
            int channelTolerance,
            double maxMismatchRatio) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(actual, "actual");
        int w = baseline.getWidth();
        int h = baseline.getHeight();
        if (w != actual.getWidth() || h != actual.getHeight() || w <= 0 || h <= 0) {
            return new ParticleDiffResult(false, 1.0d, 255.0d);
        }
        int r = Math.clamp(radiusPx, 1, 16);
        int tol = Math.clamp(channelTolerance, 0, 255);
        int[] baseBlur = twoPassBoxBlur(extractRgb(baseline), w, h, r);
        int[] actBlur = twoPassBoxBlur(extractRgb(actual), w, h, r);

        long totalPixels = (long) w * h;
        long mismatched = 0L;
        double deltaSum = 0.0d;
        for (int i = 0; i < baseBlur.length; i++) {
            int p1 = baseBlur[i];
            int p2 = actBlur[i];
            int dr = Math.abs(((p1 >> 16) & 0xFF) - ((p2 >> 16) & 0xFF));
            int dg = Math.abs(((p1 >> 8) & 0xFF) - ((p2 >> 8) & 0xFF));
            int db = Math.abs((p1 & 0xFF) - (p2 & 0xFF));
            deltaSum += (dr + dg + db) / 3.0d;
            if (dr > tol || dg > tol || db > tol) {
                mismatched++;
            }
        }
        double ratio = (double) mismatched / totalPixels;
        double meanDelta = deltaSum / totalPixels;
        boolean ok = Double.isFinite(maxMismatchRatio) && ratio <= maxMismatchRatio;
        return new ParticleDiffResult(ok, ratio, meanDelta);
    }

    private static int[] extractRgb(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        return img.getRGB(0, 0, w, h, null, 0, w);
    }

    private static int[] twoPassBoxBlur(int[] rgb, int w, int h, int radius) {
        int[] pass1 = boxBlurPass(rgb, w, h, radius);
        return boxBlurPass(pass1, w, h, radius);
    }

    private static int[] boxBlurPass(int[] rgb, int w, int h, int radius) {
        int stride = w + 1;
        long[] satR = new long[(h + 1) * stride];
        long[] satG = new long[(h + 1) * stride];
        long[] satB = new long[(h + 1) * stride];
        for (int y = 0; y < h; y++) {
            long rowR = 0L;
            long rowG = 0L;
            long rowB = 0L;
            int srcOff = y * w;
            int dstOff = (y + 1) * stride;
            int prevOff = y * stride;
            for (int x = 0; x < w; x++) {
                int p = rgb[srcOff + x];
                rowR += (p >> 16) & 0xFF;
                rowG += (p >> 8) & 0xFF;
                rowB += p & 0xFF;
                satR[dstOff + x + 1] = satR[prevOff + x + 1] + rowR;
                satG[dstOff + x + 1] = satG[prevOff + x + 1] + rowG;
                satB[dstOff + x + 1] = satB[prevOff + x + 1] + rowB;
            }
        }
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - radius);
            int y1 = Math.min(h - 1, y + radius) + 1;
            for (int x = 0; x < w; x++) {
                int x0 = Math.max(0, x - radius);
                int x1 = Math.min(w - 1, x + radius) + 1;
                long area = (long) (x1 - x0) * (y1 - y0);
                int rVal = (int) (rectSum(satR, stride, x0, y0, x1, y1) / area);
                int gVal = (int) (rectSum(satG, stride, x0, y0, x1, y1) / area);
                int bVal = (int) (rectSum(satB, stride, x0, y0, x1, y1) / area);
                out[y * w + x] = (rVal << 16) | (gVal << 8) | bVal;
            }
        }
        return out;
    }

    private static long rectSum(long[] sat, int stride, int x0, int y0, int x1, int y1) {
        return sat[y1 * stride + x1]
                - sat[y0 * stride + x1]
                - sat[y1 * stride + x0]
                + sat[y0 * stride + x0];
    }
}
