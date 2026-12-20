package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Three-tier desktop grounding cascade combining accessibility ({@code @eN}) nodes,
 * visual/OCR ({@code OculiX}/Tesseract) detections deduplicated by IoU, and optional
 * window-crop Set-of-Mark (SOM) coordinate fallback targets.
 */
public final class HybridDesktopGrounder {
    public static final double DEFAULT_IOU_THRESHOLD = 0.10;
    public static final String TIER_A11Y = "a11y";
    public static final String TIER_VISUAL = "visual";
    public static final String TIER_SOM_FALLBACK = "som_fallback";
    public static final String REDACTED_LABEL = "[REDACTED]";

    private static final List<String> SENSITIVE_ROLE_KEYWORDS = List.of(
            "password", "passwd", "secure", "secret", "passcode", "credential",
            "token", "api_key", "apikey", "api key", "api-key", "access-key", "accesskey",
            "private_key", "private key", "authorization", "cookie", "set-cookie",
            "ssn", "cvv", "credit_card", "credit card", "card_number", "card number");
    private static final List<String> SENSITIVE_LABEL_KEYWORDS = List.of(
            "password", "passwd", "secret", "passcode", "credential", "api_key",
            "apikey", "api key", "api-key", "access-key", "accesskey",
            "private_key", "private key", "authorization", "bearer ", "cookie", "set-cookie",
            "token", "cvv", "ssn", "credit_card", "credit card", "card_number", "card number");

    private HybridDesktopGrounder() {
    }

    /** Axis-aligned screen bounding box in pixels. */
    public record BoundingBox(int x, int y, int width, int height) {
        /** Returns {@code true} when both dimensions are strictly positive. */
        public boolean isValid() {
            return width > 0 && height > 0;
        }

        /** Horizontal center pixel coordinate. */
        public int centerX() {
            return x + (width / 2);
        }

        /** Vertical center pixel coordinate. */
        public int centerY() {
            return y + (height / 2);
        }
    }

    /** One grounded UI candidate produced by Tier 1, Tier 2, or Tier 3. */
    public record GroundedTarget(
            String tier,
            String label,
            String role,
            @Nullable BoundingBox bounds,
            double confidence,
            boolean sensitiveRedacted) {
    }

    /** Computes Intersection-over-Union in {@code [0.0, 1.0]}; returns {@code 0.0} for null, disjoint, or degenerate boxes. */
    public static double computeIoU(@Nullable BoundingBox a, @Nullable BoundingBox b) {
        if (a == null || b == null || !a.isValid() || !b.isValid()) {
            return 0.0;
        }
        long interX1 = Math.max((long) a.x(), (long) b.x());
        long interY1 = Math.max((long) a.y(), (long) b.y());
        long interX2 = Math.min((long) a.x() + a.width(), (long) b.x() + b.width());
        long interY2 = Math.min((long) a.y() + a.height(), (long) b.y() + b.height());
        long interW = Math.max(0L, interX2 - interX1);
        long interH = Math.max(0L, interY2 - interY1);
        long interArea = interW * interH;
        if (interArea == 0L) {
            return 0.0;
        }
        long areaA = (long) a.width() * a.height();
        long areaB = (long) b.width() * b.height();
        long union = areaA + areaB - interArea;
        return union <= 0L ? 0.0 : (double) interArea / (double) union;
    }

    /**
     * Retains every accessibility target and drops any visual target whose IoU with any
     * accessibility target is strictly greater than {@code threshold}.
     */
    public static List<GroundedTarget> deduplicateByIoU(
            @Nullable List<GroundedTarget> a11yTargets,
            @Nullable List<GroundedTarget> visualTargets,
            double threshold) {
        if (!Double.isFinite(threshold) || threshold < 0.0 || threshold > 1.0) {
            throw new IllegalArgumentException("IoU threshold must be finite and in [0.0, 1.0].");
        }
        List<GroundedTarget> kept = new ArrayList<>(nonNullTargets(a11yTargets));
        for (GroundedTarget candidate : nonNullTargets(visualTargets)) {
            if (!overlapsAny(candidate, kept, threshold)) {
                kept.add(candidate);
            }
        }
        return List.copyOf(kept);
    }

    /** Masks {@code label} to {@value #REDACTED_LABEL} when role or label indicates sensitive data. */
    public static GroundedTarget redactIfSensitive(GroundedTarget target) {
        Objects.requireNonNull(target, "target");
        if (target.sensitiveRedacted() || isSensitive(target.role(), target.label())) {
            return new GroundedTarget(
                    target.tier(), REDACTED_LABEL, target.role(), target.bounds(), target.confidence(), true);
        }
        return target;
    }

    /**
     * Executes the 3-tier grounding cascade:
     * Tier 1 ({@code @eN} A11y) -&gt; Tier 2 (visual/OCR deduped {@code > 10%} IoU) -&gt;
     * Tier 3 (SOM/coordinate fallback when Tiers 1 &amp; 2 are empty or non-overlapping supplementary).
     */
    public static List<GroundedTarget> ground(
            @Nullable List<GroundedTarget> a11y,
            @Nullable List<GroundedTarget> visual,
            @Nullable List<GroundedTarget> somFallback) {
        List<GroundedTarget> merged = deduplicateByIoU(a11y, visual, DEFAULT_IOU_THRESHOLD);
        List<GroundedTarget> result = new ArrayList<>(merged.size());
        for (GroundedTarget target : merged) {
            result.add(redactIfSensitive(target));
        }
        List<GroundedTarget> fallback = nonNullTargets(somFallback);
        if (fallback.isEmpty()) {
            return List.copyOf(result);
        }
        for (GroundedTarget candidate : fallback) {
            if (result.isEmpty() || !overlapsAny(candidate, merged, DEFAULT_IOU_THRESHOLD)) {
                result.add(redactIfSensitive(candidate));
            }
        }
        return List.copyOf(result);
    }

    private static List<GroundedTarget> nonNullTargets(@Nullable List<GroundedTarget> targets) {
        if (targets == null || targets.isEmpty()) {
            return List.of();
        }
        List<GroundedTarget> filtered = new ArrayList<>(targets.size());
        for (GroundedTarget target : targets) {
            if (target != null) {
                filtered.add(target);
            }
        }
        return filtered;
    }

    private static boolean overlapsAny(GroundedTarget candidate, List<GroundedTarget> higherPriority, double threshold) {
        for (GroundedTarget existing : higherPriority) {
            if (computeIoU(existing.bounds(), candidate.bounds()) > threshold) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSensitive(@Nullable String role, @Nullable String label) {
        if (containsAnyKeyword(role, SENSITIVE_ROLE_KEYWORDS)) {
            return true;
        }
        return containsAnyKeyword(label, SENSITIVE_LABEL_KEYWORDS);
    }

    private static boolean containsAnyKeyword(@Nullable String value, List<String> keywords) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        for (String keyword : keywords) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
