package com.shaft.mcp.aib;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Pure JDK 17 inspector for AI-UI beam stability, WCAG 1.4.11, FLIP, CLS/WebGL, and SPDX. */
public final class AiInterfaceBeamStabilityInspector {

    /** Maximum number of concurrent WebGL FX contexts permitted. */
    public static final int MAX_WEBGL_CONTEXTS = 2;

    /** Minimum required WCAG 1.4.11 non-text contrast ratio. */
    public static final double MIN_NON_TEXT_CONTRAST = 3.0;

    /** Maximum permitted FLIP corner radius compensation error in pixels. */
    public static final double MAX_FLIP_RADIUS_ERR_PX = 0.5;

    /** Maximum permitted accordion track sum drift. */
    public static final double MAX_TRACK_SUM_DRIFT = 0.0005;

    private static final Set<String> BANNED = Set.of(
            "libraries.dev-model-1.8", "bencho-pro", "commons-clause", "cc-by-nc");

    /** Finding codes emitted by {@link #inspect(Spec)}. */
    public enum FindingCode {
        /** Client hooks are used without a {@code 'use client'} directive. */
        MISSING_USE_CLIENT_BOUNDARY,
        /** SSR and client theme identifiers are blank or mismatched. */
        SSR_THEME_HYDRATION_MISMATCH,
        /** Unbounded animation lacks a settle cap. */
        UNBOUNDED_ANIMATION_MASKS_SETTLE,
        /** Reduced-motion mode lacks a static state indicator. */
        REDUCED_MOTION_MISSING_STATIC_INDICATOR,
        /** Non-text foreground/background contrast ratio falls below {@link #MIN_NON_TEXT_CONTRAST}. */
        LOW_NON_TEXT_CONTRAST,
        /** FLIP border-radius compensation error exceeds {@link #MAX_FLIP_RADIUS_ERR_PX} or scale is invalid. */
        FLIP_CORNER_DISTORTION,
        /** Accordion track sum drifts beyond {@link #MAX_TRACK_SUM_DRIFT} or CLS is positive. */
        ACCORDION_TRACK_SUM_DRIFT,
        /** Active WebGL FX context count exceeds {@link #MAX_WEBGL_CONTEXTS}. */
        WEBGL_FX_CONTEXT_CAP_EXCEEDED,
        /** SPDX license identifier is missing or matches a forbidden license token. */
        FORBIDDEN_LICENSE
    }

    /**
     * Input contract inspected by {@link #inspect(Spec)}.
     *
     * @param usesClientHooks {@code true} when the component uses client-side hooks
     * @param hasUseClient {@code true} when the module declares {@code 'use client'}
     * @param ssrTheme theme identifier rendered during SSR, may be {@code null}
     * @param clientTheme theme identifier hydrated on the client, may be {@code null}
     * @param unboundedAnim {@code true} when an animation loops without natural completion
     * @param hasSettleCap {@code true} when unbounded animations enforce a settle cap
     * @param reducedMotion {@code true} when reduced-motion mode is active
     * @param hasStaticCue {@code true} when a static indicator replaces motion
     * @param fgHex foreground hex color string, may be {@code null}
     * @param bgHex background hex color string, may be {@code null}
     * @param rActual actual compensated corner radius in pixels
     * @param rTarget target visual corner radius in pixels
     * @param scaleX horizontal FLIP scale factor
     * @param expTrack expected accordion track sum
     * @param actTrack actual accordion track sum
     * @param cls cumulative layout shift score
     * @param webglContexts number of active WebGL FX contexts
     * @param license SPDX license expression or name, may be {@code null}
     */
    public record Spec(
            boolean usesClientHooks,
            boolean hasUseClient,
            @Nullable String ssrTheme,
            @Nullable String clientTheme,
            boolean unboundedAnim,
            boolean hasSettleCap,
            boolean reducedMotion,
            boolean hasStaticCue,
            @Nullable String fgHex,
            @Nullable String bgHex,
            double rActual,
            double rTarget,
            double scaleX,
            double expTrack,
            double actTrack,
            double cls,
            int webglContexts,
            @Nullable String license) {
    }

    /**
     * Single stability or compliance finding produced by {@link #inspect(Spec)}.
     *
     * @param code finding classification code
     * @param detail diagnostic detail message
     */
    public record Finding(FindingCode code, String detail) {
    }

    /**
     * Immutable inspection report produced by {@link #inspect(Spec)}.
     *
     * @param passed {@code true} when no findings were recorded
     * @param contrast computed WCAG non-text contrast ratio
     * @param findings unmodifiable list of findings
     */
    public record Report(boolean passed, double contrast, List<Finding> findings) {

        /**
         * Creates a report with an unmodifiable defensive copy of {@code findings}.
         *
         * @param passed {@code true} when no findings were recorded
         * @param contrast computed WCAG non-text contrast ratio
         * @param findings non-null list of findings
         */
        public Report {
            findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        }

        /**
         * Returns {@code true} when this report contains a finding with the given code.
         *
         * @param code finding code to search for
         * @return {@code true} if present in {@link #findings()}
         */
        public boolean has(FindingCode code) {
            return findings.stream().anyMatch(f -> f.code() == code);
        }
    }

    private AiInterfaceBeamStabilityInspector() {
    }

    /**
     * Inspects an AI interface beam specification for hydration, motion, contrast, FLIP, CLS/WebGL, and license issues.
     *
     * @param s non-null specification to inspect
     * @return immutable {@link Report} containing pass status, contrast ratio, and findings
     */
    public static Report inspect(Spec s) {
        Objects.requireNonNull(s, "s");
        List<Finding> out = new ArrayList<>();
        checkHydrationAndMotion(s, out);
        double ratio = contrastRatio(s.fgHex(), s.bgHex());
        checkVisualGeometryAndCompliance(s, ratio, out);
        return new Report(out.isEmpty(), ratio, out);
    }

    private static void checkHydrationAndMotion(Spec s, List<Finding> out) {
        if (s.usesClientHooks() && !s.hasUseClient()) {
            out.add(new Finding(FindingCode.MISSING_USE_CLIENT_BOUNDARY, "missing 'use client'"));
        }
        String st = norm(s.ssrTheme());
        String ct = norm(s.clientTheme());
        if (st.isEmpty() || ct.isEmpty() || !st.equals(ct)) {
            out.add(new Finding(FindingCode.SSR_THEME_HYDRATION_MISMATCH, st + "!=" + ct));
        }
        if (s.unboundedAnim() && !s.hasSettleCap()) {
            out.add(new Finding(FindingCode.UNBOUNDED_ANIMATION_MASKS_SETTLE, "no settle cap"));
        }
        if (s.reducedMotion() && !s.hasStaticCue()) {
            out.add(new Finding(FindingCode.REDUCED_MOTION_MISSING_STATIC_INDICATOR, "no static cue"));
        }
    }

    private static void checkVisualGeometryAndCompliance(Spec s, double ratio, List<Finding> out) {
        if (ratio < MIN_NON_TEXT_CONTRAST) {
            out.add(new Finding(FindingCode.LOW_NON_TEXT_CONTRAST, String.format(Locale.ROOT, "%.2f", ratio)));
        }
        if (hasFlipCornerDistortion(s)) {
            out.add(new Finding(FindingCode.FLIP_CORNER_DISTORTION, "sx=" + s.scaleX()));
        }
        if (hasTrackDriftOrCls(s)) {
            out.add(new Finding(FindingCode.ACCORDION_TRACK_SUM_DRIFT, String.format(Locale.ROOT, "cls=%.3f", s.cls())));
        }
        if (s.webglContexts() > MAX_WEBGL_CONTEXTS) {
            out.add(new Finding(FindingCode.WEBGL_FX_CONTEXT_CAP_EXCEEDED, s.webglContexts() + ">2"));
        }
        if (isForbiddenLicense(s.license())) {
            out.add(new Finding(FindingCode.FORBIDDEN_LICENSE, String.valueOf(s.license())));
        }
    }

    private static boolean hasFlipCornerDistortion(Spec s) {
        if (!Double.isFinite(s.scaleX()) || s.scaleX() <= 0.0
                || !Double.isFinite(s.rActual()) || !Double.isFinite(s.rTarget())) {
            return true;
        }
        return Math.abs(s.rActual() - (s.rTarget() / s.scaleX())) > MAX_FLIP_RADIUS_ERR_PX;
    }

    private static boolean hasTrackDriftOrCls(Spec s) {
        if (!Double.isFinite(s.actTrack()) || !Double.isFinite(s.expTrack()) || !Double.isFinite(s.cls())) {
            return true;
        }
        return Math.abs(s.actTrack() - s.expTrack()) > MAX_TRACK_SUM_DRIFT || s.cls() > 0.0;
    }

    /**
     * Returns {@code true} when {@code lic} is null, blank, or contains a forbidden license token.
     *
     * @param lic SPDX license string, may be {@code null}
     * @return {@code true} when the license is blocked
     */
    public static boolean isForbiddenLicense(@Nullable String lic) {
        String n = norm(lic);
        return n.isEmpty() || BANNED.stream().anyMatch(n::contains);
    }

    /**
     * Computes the WCAG contrast ratio between two RGB hex colors.
     *
     * <p>Malformed, null, or non-hex color strings contribute luminance {@code 0.0}.
     *
     * @param fg foreground hex color string, may be {@code null}
     * @param bg background hex color string, may be {@code null}
     * @return contrast ratio in {@code [1.0, 21.0]}
     */
    public static double contrastRatio(@Nullable String fg, @Nullable String bg) {
        double l1 = lum(fg);
        double l2 = lum(bg);
        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    private static double lum(@Nullable String hex) {
        String c = norm(hex);
        if (c.startsWith("#")) {
            c = c.substring(1);
        }
        if (!isSixDigitHex(c)) {
            return 0.0;
        }
        return 0.2126 * lin(Integer.parseInt(c.substring(0, 2), 16) / 255.0)
                + 0.7152 * lin(Integer.parseInt(c.substring(2, 4), 16) / 255.0)
                + 0.0722 * lin(Integer.parseInt(c.substring(4, 6), 16) / 255.0);
    }

    private static boolean isSixDigitHex(String s) {
        if (s.length() != 6) {
            return false;
        }
        for (int i = 0; i < 6; i++) {
            char ch = s.charAt(i);
            boolean hex = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static double lin(double c) {
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static String norm(@Nullable String v) {
        return v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
    }
}
