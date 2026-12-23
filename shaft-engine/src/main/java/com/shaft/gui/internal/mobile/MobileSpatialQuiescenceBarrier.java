package com.shaft.gui.internal.mobile;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Sub-500ms mobile UI quiescence barrier (two consecutive identical layout digests)
 * and spatial relative selector helpers ({@code above}, {@code below}, {@code leftOf},
 * {@code rightOf}, {@code near}).
 */
public final class MobileSpatialQuiescenceBarrier {
    /** Default steady-state settle budget in milliseconds. */
    public static final long DEFAULT_BUDGET_MS = 500L;

    private MobileSpatialQuiescenceBarrier() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Bounding box of a mobile accessibility node in logical pixels.
     *
     * @param id node identifier
     * @param x left coordinate
     * @param y top coordinate
     * @param width box width
     * @param height box height
     */
    public record Bounds(String id, int x, int y, int width, int height) {
        /** Horizontal center. */
        public double centerX() {
            return x + width / 2.0;
        }

        /** Vertical center. */
        public double centerY() {
            return y + height / 2.0;
        }

        /** Right edge. */
        public int right() {
            return x + width;
        }

        /** Bottom edge. */
        public int bottom() {
            return y + height;
        }
    }

    /**
     * Outcome of a quiescence wait.
     *
     * @param settled {@code true} when two consecutive layout hashes matched before timeout
     * @param polls number of polls executed
     * @param elapsedMs elapsed wall time in milliseconds
     * @param layoutDigest final SHA-256 layout digest
     */
    public record SettleResult(boolean settled, int polls, long elapsedMs, String layoutDigest) {
    }

    /**
     * Polls until two consecutive layout snapshots share the same digest or budget expires.
     *
     * @param snapshotSupplier supplies current normalized accessibility layout XML/JSON
     * @param budgetMs maximum wait budget in milliseconds
     * @param pollIntervalMs sleep interval between polls in milliseconds
     * @return settle result
     */
    public static SettleResult awaitQuiescence(
            Supplier<String> snapshotSupplier, long budgetMs, long pollIntervalMs) {
        long startNs = System.nanoTime();
        long deadlineNs = startNs + Math.max(1L, budgetMs) * 1_000_000L;
        String previous = null;
        String current = "";
        int polls = 0;
        while (true) {
            current = digest(snapshotSupplier.get());
            polls++;
            if (current.equals(previous)) {
                return new SettleResult(true, polls, elapsedMs(startNs), current);
            }
            previous = current;
            if (System.nanoTime() >= deadlineNs) {
                return new SettleResult(false, polls, elapsedMs(startNs), current);
            }
            if (pollIntervalMs > 0) {
                try {
                    Thread.sleep(pollIntervalMs);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return new SettleResult(false, polls, elapsedMs(startNs), current);
                }
            }
        }
    }

    /** Finds the nearest candidate strictly above {@code anchor}. */
    public static Optional<Bounds> above(Bounds anchor, List<Bounds> candidates) {
        return candidates.stream()
                .filter(c -> !c.id().equals(anchor.id()) && c.bottom() <= anchor.y())
                .min(Comparator.comparingDouble(c -> distance(anchor, c)));
    }

    /** Finds the nearest candidate strictly below {@code anchor}. */
    public static Optional<Bounds> below(Bounds anchor, List<Bounds> candidates) {
        return candidates.stream()
                .filter(c -> !c.id().equals(anchor.id()) && c.y() >= anchor.bottom())
                .min(Comparator.comparingDouble(c -> distance(anchor, c)));
    }

    /** Finds the nearest candidate strictly left of {@code anchor}. */
    public static Optional<Bounds> leftOf(Bounds anchor, List<Bounds> candidates) {
        return candidates.stream()
                .filter(c -> !c.id().equals(anchor.id()) && c.right() <= anchor.x())
                .min(Comparator.comparingDouble(c -> distance(anchor, c)));
    }

    /** Finds the nearest candidate strictly right of {@code anchor}. */
    public static Optional<Bounds> rightOf(Bounds anchor, List<Bounds> candidates) {
        return candidates.stream()
                .filter(c -> !c.id().equals(anchor.id()) && c.x() >= anchor.right())
                .min(Comparator.comparingDouble(c -> distance(anchor, c)));
    }

    /** Finds the nearest candidate within {@code maxDistancePx} of {@code anchor}. */
    public static Optional<Bounds> near(Bounds anchor, List<Bounds> candidates, double maxDistancePx) {
        return candidates.stream()
                .filter(c -> !c.id().equals(anchor.id()) && distance(anchor, c) <= maxDistancePx)
                .min(Comparator.comparingDouble(c -> distance(anchor, c)));
    }

    private static double distance(Bounds a, Bounds b) {
        return Math.hypot(a.centerX() - b.centerX(), a.centerY() - b.centerY());
    }

    private static long elapsedMs(long startNs) {
        return Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
    }

    private static String digest(String layout) {
        String safe = layout == null ? "" : layout;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(safe.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
