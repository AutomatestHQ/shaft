package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * ADR-VSC-SHF-004: Pure-JDK 17 oracle for PageCam 2.5D HiDPI real-DOM layout
 * bounds, CSS perspective foreshortening glyph legibility, WCAG 2.2 AA contrast,
 * and mixed Arabic/Latin BDI cursive integrity. Zero external dependencies.
 */
public final class PageCam25dCaptureAndForeshorteningOracle {

    /** Minimum required HiDPI device scale factor. */
    public static final double MIN_DEVICE_SCALE_FACTOR = 2.0;

    /** Minimum interactive target width and height in CSS pixels. */
    public static final double MIN_INTERACTIVE_TARGET_PX = 24.0;

    /** Minimum CSS perspective distance in pixels. */
    public static final double MIN_PERSPECTIVE_PX = 800.0;

    /** Maximum absolute camera X-axis rotation in degrees. */
    public static final double MAX_ROTATE_X_DEG = 18.0;

    /** Maximum absolute camera Y-axis rotation in degrees. */
    public static final double MAX_ROTATE_Y_DEG = 22.0;

    /** Minimum foreshortened effective glyph height in pixels. */
    public static final double MIN_EFFECTIVE_GLYPH_HEIGHT_PX = 18.0;

    /** Maximum allowed rest-frame jitter in pixels. */
    public static final double MAX_REST_JITTER_PX = 0.05;

    /** Minimum WCAG 2.2 AA contrast ratio for normal text. */
    public static final double MIN_WCAG_AA_CONTRAST = 4.5;

    private PageCam25dCaptureAndForeshorteningOracle() {
    }

    /**
     * Real-DOM bounding rectangle audited for finiteness, visibility, and touch-target size.
     *
     * @param id stable DOM element identifier used in violation codes
     * @param x horizontal origin in CSS pixels
     * @param y vertical origin in CSS pixels
     * @param width bounding width in CSS pixels
     * @param height bounding height in CSS pixels
     * @param interactive {@code true} when the element is an interactive target
     */
    public record DomRect(String id, double x, double y, double width, double height, boolean interactive) {
    }

    /**
     * CSS 3D perspective camera pose evaluated for foreshortening and tilt limits.
     *
     * @param perspectivePx CSS perspective distance in pixels
     * @param rotateXDeg camera pitch rotation around the X axis in degrees
     * @param rotateYDeg camera yaw rotation around the Y axis in degrees
     * @param zPx camera Z-axis depth offset in pixels
     */
    public record CameraPose(double perspectivePx, double rotateXDeg, double rotateYDeg, double zPx) {
    }

    /**
     * Immutable audit result returned by {@link #audit}.
     *
     * @param pass {@code true} when no violations were recorded
     * @param foreshorteningFactor computed perspective foreshortening factor
     * @param effectiveGlyphPx computed effective glyph height in pixels
     * @param violations unmodifiable list of violation codes
     */
    public record AuditResult(
            boolean pass,
            double foreshorteningFactor,
            double effectiveGlyphPx,
            List<String> violations) {

        /**
         * Creates an immutable result with a defensive copy of {@code violations}.
         *
         * @param pass {@code true} when no violations were recorded
         * @param foreshorteningFactor computed perspective foreshortening factor
         * @param effectiveGlyphPx computed effective glyph height in pixels
         * @param violations non-null list of violation codes
         */
        public AuditResult {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        }
    }

    /**
     * Computes the perspective foreshortening factor for a camera pose.
     *
     * <p>Returns {@code 0.0} when any pose field is non-finite, {@code perspectivePx <= 0.0},
     * or {@code perspectivePx + zPx <= 0.0}.
     *
     * @param pose non-null camera pose
     * @return non-negative finite foreshortening factor, or {@code 0.0} on invalid poses
     * @throws NullPointerException if {@code pose} is {@code null}
     */
    public static double computeForeshorteningFactor(CameraPose pose) {
        Objects.requireNonNull(pose, "pose");
        if (!Double.isFinite(pose.perspectivePx())
                || !Double.isFinite(pose.rotateXDeg())
                || !Double.isFinite(pose.rotateYDeg())
                || !Double.isFinite(pose.zPx())
                || pose.perspectivePx() <= 0.0) {
            return 0.0;
        }
        double denom = pose.perspectivePx() + pose.zPx();
        if (!Double.isFinite(denom) || denom <= 0.0) {
            return 0.0;
        }
        double rx = Math.toRadians(Math.abs(pose.rotateXDeg()));
        double ry = Math.toRadians(Math.abs(pose.rotateYDeg()));
        double factor = Math.cos(rx) * Math.cos(ry) * (pose.perspectivePx() / denom);
        return Double.isFinite(factor) && factor >= 0.0 ? factor : 0.0;
    }

    /**
     * Checks whether the supplied text contains any character in the Arabic block ({@code U+0600..U+06FF}).
     *
     * @param text candidate string, may be {@code null}
     * @return {@code true} if at least one Arabic character is present
     */
    public static boolean containsArabic(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u0600' && c <= '\u06FF') {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks whether markup contains at least one properly ordered
     * {@code <bdi dir="ltr">...</bdi>} isolation tag and no unwrapped ASCII alphanumeric tokens
     * outside those spans.
     *
     * @param htmlOrMarkup candidate HTML or markup string, may be {@code null}
     * @return {@code true} when at least one valid BDI LTR span is present and all ASCII
     *     alphanumeric tokens sit inside BDI LTR spans
     */
    public static boolean isBdiIsolated(@Nullable String htmlOrMarkup) {
        if (htmlOrMarkup == null) {
            return false;
        }
        String openTag = "<bdi dir=\"ltr\">";
        String closeTag = "</bdi>";
        int cursor = 0;
        boolean foundSpan = false;
        while (cursor < htmlOrMarkup.length()) {
            int openIdx = htmlOrMarkup.indexOf(openTag, cursor);
            if (openIdx < 0) {
                return foundSpan && !containsAsciiAlphanumeric(htmlOrMarkup.substring(cursor));
            }
            if (containsAsciiAlphanumeric(htmlOrMarkup.substring(cursor, openIdx))) {
                return false;
            }
            int contentStart = openIdx + openTag.length();
            int closeIdx = htmlOrMarkup.indexOf(closeTag, contentStart);
            if (closeIdx < 0) {
                return false;
            }
            foundSpan = true;
            cursor = closeIdx + closeTag.length();
        }
        return foundSpan;
    }

    /**
     * Audits a PageCam 2.5D capture snapshot for HiDPI scale, DOM bounds, perspective
     * legibility, WCAG contrast, rest-frame jitter, and mixed Arabic/Latin BDI integrity.
     *
     * <p>All floating-point checks fail closed on {@code NaN} and non-finite values.
     *
     * @param deviceScaleFactor capture device scale factor (must be finite and &gt;= 2.0)
     * @param rects optional list of DOM bounding rectangles, may be {@code null} or contain {@code null} elements
     * @param pose non-null camera pose
     * @param baseGlyphPx unscaled glyph height in pixels (must be finite and &gt; 0.0)
     * @param restJitterPx measured rest-frame jitter in pixels (0.0..0.05)
     * @param wcagContrast measured WCAG contrast ratio (must be finite and &gt;= 4.5)
     * @param captionMarkup optional caption markup inspected for Arabic/BDI rules, may be {@code null}
     * @param letterSpacingPx CSS letter-spacing value in pixels (must be finite; &lt;= 0.0 for Arabic)
     * @return immutable {@link AuditResult} with pass flag, factors, and violation codes
     * @throws NullPointerException if {@code pose} is {@code null}
     */
    public static AuditResult audit(
            double deviceScaleFactor,
            @Nullable List<DomRect> rects,
            CameraPose pose,
            double baseGlyphPx,
            double restJitterPx,
            double wcagContrast,
            @Nullable String captionMarkup,
            double letterSpacingPx) {
        Objects.requireNonNull(pose, "pose");
        List<String> violations = new ArrayList<>();

        auditDisplayAndRects(deviceScaleFactor, rects, violations);
        auditPose(pose, violations);

        double factor = computeForeshorteningFactor(pose);
        double effGlyph = computeEffectiveGlyphPx(baseGlyphPx, factor);
        auditLegibility(baseGlyphPx, effGlyph, restJitterPx, wcagContrast, violations);
        auditCaption(captionMarkup, letterSpacingPx, violations);

        return new AuditResult(violations.isEmpty(), factor, effGlyph, violations);
    }

    private static void auditDisplayAndRects(
            double deviceScaleFactor, @Nullable List<DomRect> rects, List<String> violations) {
        if (!Double.isFinite(deviceScaleFactor) || deviceScaleFactor < MIN_DEVICE_SCALE_FACTOR) {
            violations.add("hidpi_dsf_below_2x");
        }
        if (rects == null) {
            return;
        }
        for (DomRect r : rects) {
            auditSingleRect(r, violations);
        }
    }

    private static void auditSingleRect(@Nullable DomRect r, List<String> violations) {
        if (r == null) {
            violations.add("null_rect");
            return;
        }
        if (!Double.isFinite(r.x()) || !Double.isFinite(r.y())
                || !Double.isFinite(r.width()) || !Double.isFinite(r.height())) {
            violations.add("non_finite_rect:" + r.id());
            return;
        }
        if (r.width() <= 0.0 || r.height() <= 0.0) {
            violations.add("detached_zero_rect:" + r.id());
        } else if (r.interactive()
                && (r.width() < MIN_INTERACTIVE_TARGET_PX || r.height() < MIN_INTERACTIVE_TARGET_PX)) {
            violations.add("interactive_target_below_24px:" + r.id());
        }
    }

    private static void auditPose(CameraPose pose, List<String> violations) {
        if (!Double.isFinite(pose.perspectivePx()) || pose.perspectivePx() < MIN_PERSPECTIVE_PX) {
            violations.add("perspective_below_800px");
        }
        if (!Double.isFinite(pose.rotateXDeg()) || Math.abs(pose.rotateXDeg()) > MAX_ROTATE_X_DEG) {
            violations.add("rotate_x_exceeds_18deg");
        }
        if (!Double.isFinite(pose.rotateYDeg()) || Math.abs(pose.rotateYDeg()) > MAX_ROTATE_Y_DEG) {
            violations.add("rotate_y_exceeds_22deg");
        }
    }

    private static double computeEffectiveGlyphPx(double baseGlyphPx, double factor) {
        if (!Double.isFinite(baseGlyphPx) || baseGlyphPx <= 0.0) {
            return 0.0;
        }
        double effGlyph = baseGlyphPx * factor;
        return Double.isFinite(effGlyph) ? effGlyph : 0.0;
    }

    private static void auditLegibility(
            double baseGlyphPx,
            double effGlyph,
            double restJitterPx,
            double wcagContrast,
            List<String> violations) {
        if (!Double.isFinite(baseGlyphPx) || baseGlyphPx <= 0.0 || effGlyph < MIN_EFFECTIVE_GLYPH_HEIGHT_PX) {
            violations.add("effective_glyph_below_18px");
        }
        if (!Double.isFinite(restJitterPx) || restJitterPx < 0.0 || restJitterPx > MAX_REST_JITTER_PX) {
            violations.add("rest_frame_jitter_exceeds_0.05px");
        }
        if (!Double.isFinite(wcagContrast) || wcagContrast < MIN_WCAG_AA_CONTRAST) {
            violations.add("wcag_contrast_below_4.5");
        }
    }

    private static void auditCaption(
            @Nullable String captionMarkup, double letterSpacingPx, List<String> violations) {
        if (captionMarkup == null || !containsArabic(captionMarkup)) {
            if (!Double.isFinite(letterSpacingPx)) {
                violations.add("non_finite_letter_spacing");
            }
            return;
        }
        if (!Double.isFinite(letterSpacingPx) || letterSpacingPx > 0.0) {
            violations.add("arabic_positive_letter_spacing_breaks_cursive");
        }
        if (containsAsciiAlphanumeric(captionMarkup) && !isBdiIsolated(captionMarkup)) {
            violations.add("mixed_arabic_latin_missing_bdi_ltr");
        }
    }

    private static boolean containsAsciiAlphanumeric(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                return true;
            }
        }
        return false;
    }
}
