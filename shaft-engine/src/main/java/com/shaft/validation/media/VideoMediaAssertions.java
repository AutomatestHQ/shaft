package com.shaft.validation.media;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;

/**
 * Deterministic media stutter, PTS monotonicity, and shuffled-seek assertions with no extra Maven deps.
 */
public final class VideoMediaAssertions {
    private VideoMediaAssertions() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Checks that presentation timestamps increase at the declared frame cadence.
     *
     * @param ptsSeconds presentation timestamps in seconds
     * @param fps declared frames per second
     * @return {@code true} when PTS is strictly increasing and within 2 ms of {@code 1/fps}
     */
    public static boolean ptsMonotonic(double[] ptsSeconds, double fps) {
        Objects.requireNonNull(ptsSeconds, "ptsSeconds");
        if (ptsSeconds.length < 2 || fps <= 0) {
            return false;
        }
        double expected = 1.0 / fps;
        for (int i = 1; i < ptsSeconds.length; i++) {
            double delta = ptsSeconds[i] - ptsSeconds[i - 1];
            if (delta <= 0) {
                return false;
            }
            if (Math.abs(delta - expected) > 0.002) {
                return false;
            }
        }
        return true;
    }

    /**
     * Detects 1-3 held duplicate frames followed by a snap-back jump larger than 2.5x the median delta.
     *
     * @param frames decoded frames
     * @return {@code true} when a stutter spike is present
     */
    public static boolean hasStutterSpike(List<BufferedImage> frames) {
        Objects.requireNonNull(frames, "frames");
        if (frames.size() < 4) {
            return false;
        }
        double[] deltas = new double[frames.size() - 1];
        for (int i = 1; i < frames.size(); i++) {
            deltas[i - 1] = lumaMae(downsample(frames.get(i - 1)), downsample(frames.get(i)));
        }
        double median = median(deltas);
        int held = 0;
        for (double delta : deltas) {
            if (delta <= Math.max(0.25, median * 0.15)) {
                held++;
                continue;
            }
            if (held >= 1 && held <= 3 && delta > Math.max(1.0, median * 2.5)) {
                return true;
            }
            held = 0;
        }
        return false;
    }

    /**
     * Seeks one decoded frame by timestamp index.
     */
    @FunctionalInterface
    public interface FrameSeek {
        /**
         * Decodes the frame at a timestamp index.
         *
         * @param index timestamp index
         * @return decoded frame
         */
        BufferedImage frameAt(int index);
    }

    /**
     * Compares forward and seeded shuffled seeks for pixel identity.
     *
     * @param framesByTimestamp frames keyed by seek order timestamps
     * @param seed shuffle seed
     * @return {@code true} when every shuffled seek matches the forward frame
     */
    public static boolean shuffledSeekDeterministic(List<BufferedImage> framesByTimestamp, long seed) {
        Objects.requireNonNull(framesByTimestamp, "framesByTimestamp");
        return shuffledSeekDeterministic(framesByTimestamp.size(), framesByTimestamp::get, seed);
    }

    /**
     * Two-pass seek: decode in timestamp order, then re-seek in shuffled order and compare pixels.
     *
     * @param frameCount number of timestamps
     * @param seeker frame decoder
     * @param seed shuffle seed
     * @return {@code true} when every shuffled seek matches the forward frame
     */
    public static boolean shuffledSeekDeterministic(int frameCount, FrameSeek seeker, long seed) {
        Objects.requireNonNull(seeker, "seeker");
        if (frameCount <= 0) {
            return false;
        }
        BufferedImage[] forward = new BufferedImage[frameCount];
        for (int i = 0; i < frameCount; i++) {
            forward[i] = seeker.frameAt(i);
        }
        int[] order = shuffled(frameCount, seed);
        for (int shuffledIndex : order) {
            if (!samePixels(forward[shuffledIndex], seeker.frameAt(shuffledIndex))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Builds a compact failure card no wider than 1568 px.
     *
     * @param frames source frames
     * @param failIndex failing index
     * @return contact-strip image
     */
    public static BufferedImage timelineView(List<BufferedImage> frames, int failIndex) {
        int width = Math.min(1568, Math.max(320, frames.size() * 64));
        BufferedImage card = new BufferedImage(width, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = card.createGraphics();
        g.setColor(java.awt.Color.DARK_GRAY);
        g.fillRect(0, 0, width, 120);
        int slots = Math.min(5, frames.size());
        int start = Math.max(0, Math.min(failIndex - 2, frames.size() - slots));
        int slotW = width / Math.max(1, slots);
        for (int i = 0; i < slots; i++) {
            BufferedImage src = frames.get(start + i);
            g.drawImage(src, i * slotW, 8, slotW - 4, 72, null);
        }
        g.setColor(java.awt.Color.WHITE);
        g.drawString("t_fail=" + failIndex, 8, 108);
        g.dispose();
        return card;
    }

    static BufferedImage downsample(BufferedImage source) {
        BufferedImage out = new BufferedImage(160, 90, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = out.createGraphics();
        g.drawImage(source, 0, 0, 160, 90, null);
        g.dispose();
        return out;
    }

    static double lumaMae(BufferedImage a, BufferedImage b) {
        long sum = 0;
        int w = Math.min(a.getWidth(), b.getWidth());
        int h = Math.min(a.getHeight(), b.getHeight());
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int pa = a.getRGB(x, y) & 0xFF;
                int pb = b.getRGB(x, y) & 0xFF;
                sum += Math.abs(pa - pb);
            }
        }
        return sum / (double) (w * h);
    }

    private static boolean samePixels(BufferedImage a, BufferedImage b) {
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
            return false;
        }
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static double median(double[] values) {
        double[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        int mid = copy.length / 2;
        return copy.length % 2 == 0 ? (copy[mid - 1] + copy[mid]) / 2.0 : copy[mid];
    }

    private static int[] shuffled(int n, long seed) {
        int[] order = new int[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        RandomGenerator rng = RandomGeneratorFactory.of("L64X128MixRandom").create(seed);
        for (int i = n - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int tmp = order[i];
            order[i] = order[j];
            order[j] = tmp;
        }
        return order;
    }

    static List<BufferedImage> solidSequence(int[] lumas) {
        List<BufferedImage> frames = new ArrayList<>();
        for (int luma : lumas) {
            BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
            int rgb = (luma << 16) | (luma << 8) | luma;
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    image.setRGB(x, y, rgb);
                }
            }
            frames.add(image);
        }
        return frames;
    }
}
