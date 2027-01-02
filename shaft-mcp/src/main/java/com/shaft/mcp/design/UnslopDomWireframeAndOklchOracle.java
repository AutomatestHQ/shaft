package com.shaft.mcp.design;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Clean-room linear-time CSS/DOM/copy anti-slop, wireframe, Jakob, and OKLCH oracle. */
public final class UnslopDomWireframeAndOklchOracle {

    /**
     * Report returned by {@link #scanLinear(String, String, String)}.
     *
     * @param ok {@code true} when no anti-slop findings were triggered
     * @param profile validated design profile identifier
     * @param findings immutable list of anti-slop finding codes
     */
    public record SlopReport(boolean ok, String profile, List<String> findings) {

        /** Validates {@code profile} and defensively copies {@code findings}. */
        public SlopReport {
            Objects.requireNonNull(profile, "profile");
            findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        }
    }

    /**
     * Report returned by {@link #verifyGreyscaleStage(double, double[], double, int, double)}.
     *
     * @param ok {@code true} when all greyscale wireframe constraints pass
     * @param minDeltaL minimum adjacent luminance delta across sorted tiers ({@code 0.0} when fewer than 3 or invalid)
     * @param reasons immutable list of failed wireframe check names
     */
    public record WireframeReport(boolean ok, double minDeltaL, List<String> reasons) {

        /** Defensively copies {@code reasons}. */
        public WireframeReport {
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
        }
    }

    /**
     * Report returned by {@link #auditOklchAndContrast(double, double, double, String)}.
     *
     * @param inGamut {@code true} when the OKLCH color fits inside linear sRGB gamut
     * @param wcagContrast computed WCAG contrast ratio against the background hex
     * @param aaPass {@code true} when {@code wcagContrast >= 4.5}
     * @param polarityDelta foreground luminance minus background luminance
     */
    public record OklchReport(boolean inGamut, double wcagContrast, boolean aaPass, double polarityDelta) {
    }

    private static final Set<String> PROFILES = Set.of("enterprise_saas", "arcade_gaming_hud", "vr_spatial");
    private static final String[] HYPE = {"revolutionary", "game-changing", "10x your", "unlock the power"};
    private static final String LEGACY_BLUE_HEX = String.format(Locale.ROOT, "%02x%02x%02x", 0x00, 0x55, 0x96);
    private static final double MAX_GREYSCALE_CHROMA = 0.008;
    private static final double MIN_TIER_DELTA_L = 0.14;
    private static final double MIN_FOCAL_RATIO = 0.18;
    private static final double MAX_FOCAL_RATIO = 0.46;
    private static final double MIN_ALIGN_RATIO = 0.75;
    private static final double GAMUT_EPSILON = 1e-6;
    private static final double WCAG_AA_NORMAL = 4.5;

    private UnslopDomWireframeAndOklchOracle() {
    }

    /**
     * Strips CSS block comments in linear time without regex backtracking.
     *
     * @param css raw CSS source text (non-null)
     * @return CSS text with {@code /* ... *}{@code /} comments removed
     */
    public static String stripCssCommentsLinear(String css) {
        Objects.requireNonNull(css, "css");
        StringBuilder out = new StringBuilder(css.length());
        int n = css.length();
        for (int i = 0; i < n; ) {
            if (i + 1 < n && css.charAt(i) == '/' && css.charAt(i + 1) == '*') {
                int end = css.indexOf("*/", i + 2);
                i = (end < 0) ? n : end + 2;
            } else {
                out.append(css.charAt(i++));
            }
        }
        return out.toString();
    }

    /**
     * Scans stripped CSS and visible copy for anti-slop violations under the specified profile.
     *
     * @param css raw CSS source text (non-null)
     * @param copy visible UI copy text (non-null)
     * @param profile target profile name ({@code enterprise_saas}, {@code arcade_gaming_hud}, or {@code vr_spatial})
     * @return immutable anti-slop scan report
     * @throws IllegalArgumentException if {@code profile} is unknown
     */
    public static SlopReport scanLinear(String css, String copy, String profile) {
        Objects.requireNonNull(css, "css");
        Objects.requireNonNull(copy, "copy");
        Objects.requireNonNull(profile, "profile");
        if (!PROFILES.contains(profile)) {
            throw new IllegalArgumentException("Unknown profile: " + profile);
        }
        String c = stripCssCommentsLinear(css).toLowerCase(Locale.ROOT);
        String t = copy.toLowerCase(Locale.ROOT);
        List<String> findings = new ArrayList<>();
        collectCssFindings(c, profile, findings);
        if (hasHypeCopy(t)) {
            findings.add("hype_copy");
        }
        if (c.contains(LEGACY_BLUE_HEX) || t.contains(LEGACY_BLUE_HEX)) {
            findings.add("legacy_blue_hex");
        }
        return new SlopReport(findings.isEmpty(), profile, findings);
    }

    private static void collectCssFindings(String lowerCss, String profile, List<String> findings) {
        if (hasPurpleCyberpunkGradient(lowerCss, profile)) {
            findings.add("purple_cyberpunk_gradient");
        }
        if (lowerCss.contains("infinite") && lowerCss.contains("bounce")) {
            findings.add("infinite_bounce");
        }
        if (lowerCss.contains("eyebrow-pill") || lowerCss.contains("badge-above-title")) {
            findings.add("eyebrow_pill_clutter");
        }
    }

    private static boolean hasPurpleCyberpunkGradient(String lowerCss, String profile) {
        return !"arcade_gaming_hud".equals(profile)
                && lowerCss.contains("linear-gradient")
                && (lowerCss.contains("purple")
                        || lowerCss.contains("fuchsia")
                        || lowerCss.contains("#a855f7"));
    }

    private static boolean hasHypeCopy(String lowerCopy) {
        for (String phrase : HYPE) {
            if (lowerCopy.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Verifies greyscale wireframe discipline across chroma, luminance tiers, focal ratio, grid, and alignment.
     * Non-finite metric inputs fail closed.
     *
     * @param maxChroma maximum chroma observed in the greyscale stage
     * @param tiers luminance tier values (non-null; at least 3 finite values separated by at least {@code 0.14})
     * @param focalRatio focal area ratio within {@code [0.18, 0.46]}
     * @param gridPx base spacing grid in pixels (positive multiple of 4)
     * @param alignRatio alignment compliance ratio (must be at least {@code 0.75})
     * @return immutable wireframe verification report
     */
    public static WireframeReport verifyGreyscaleStage(
            double maxChroma,
            double[] tiers,
            double focalRatio,
            int gridPx,
            double alignRatio) {
        Objects.requireNonNull(tiers, "tiers");
        List<String> reasons = new ArrayList<>();
        if (!Double.isFinite(maxChroma) || maxChroma > MAX_GREYSCALE_CHROMA) {
            reasons.add("chroma");
        }
        double minDeltaL = evaluateTierDeltaL(tiers, reasons);
        if (!Double.isFinite(focalRatio) || focalRatio < MIN_FOCAL_RATIO || focalRatio > MAX_FOCAL_RATIO) {
            reasons.add("focal");
        }
        if (gridPx <= 0 || gridPx % 4 != 0) {
            reasons.add("grid");
        }
        if (!Double.isFinite(alignRatio) || alignRatio < MIN_ALIGN_RATIO) {
            reasons.add("align");
        }
        return new WireframeReport(reasons.isEmpty(), minDeltaL, reasons);
    }

    private static double evaluateTierDeltaL(double[] tiers, List<String> reasons) {
        if (tiers.length < 3 || !hasAllFiniteValues(tiers)) {
            reasons.add("tiers");
            return 0.0;
        }
        double[] sorted = tiers.clone();
        Arrays.sort(sorted);
        double minDeltaL = Double.POSITIVE_INFINITY;
        for (int i = 1; i < sorted.length; i++) {
            minDeltaL = Math.min(minDeltaL, sorted[i] - sorted[i - 1]);
        }
        if (minDeltaL < MIN_TIER_DELTA_L) {
            reasons.add("tiers");
        }
        return minDeltaL;
    }

    private static boolean hasAllFiniteValues(double[] values) {
        for (double value : values) {
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Computes Jakob's law landmark coverage ratio between expected and actual landmarks.
     *
     * @param expectedLandmarks expected landmark tokens (non-null)
     * @param actualLandmarks actual landmark tokens present (non-null)
     * @return fraction of expected landmarks found, or {@code 1.0} when {@code expectedLandmarks} is empty
     */
    public static double scoreJakobTopology(Set<String> expectedLandmarks, Set<String> actualLandmarks) {
        Objects.requireNonNull(expectedLandmarks, "expectedLandmarks");
        Objects.requireNonNull(actualLandmarks, "actualLandmarks");
        if (expectedLandmarks.isEmpty()) {
            return 1.0;
        }
        int hit = 0;
        for (String expected : expectedLandmarks) {
            if (actualLandmarks.contains(expected)) {
                hit++;
            }
        }
        return (double) hit / expectedLandmarks.size();
    }

    private static double[] oklchToLinearSrgb(double l, double c, double hDeg) {
        double hr = Math.toRadians(hDeg);
        double a = c * Math.cos(hr);
        double b = c * Math.sin(hr);
        double lp = l + 0.3963377774 * a + 0.2158037573 * b;
        double mp = l - 0.1055613458 * a - 0.0638541728 * b;
        double sp = l - 0.0894841775 * a - 1.2914855480 * b;
        double l3 = lp * lp * lp;
        double m3 = mp * mp * mp;
        double s3 = sp * sp * sp;
        return new double[]{
            4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3,
            -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3,
            -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3
        };
    }

    /**
     * Tests whether an OKLCH color converts inside the linear sRGB {@code [0, 1]} gamut.
     *
     * @param l lightness in {@code [0, 1]}
     * @param c non-negative chroma
     * @param hDeg hue angle in degrees
     * @return {@code true} when components are finite, bounded, and within linear sRGB gamut
     */
    public static boolean inSrgbGamutOklch(double l, double c, double hDeg) {
        if (!Double.isFinite(l) || !Double.isFinite(c) || !Double.isFinite(hDeg)) {
            return false;
        }
        if (l < 0.0 || l > 1.0 || c < 0.0) {
            return false;
        }
        double[] rgb = oklchToLinearSrgb(l, c, hDeg);
        return rgb[0] >= -GAMUT_EPSILON && rgb[0] <= 1.0 + GAMUT_EPSILON
                && rgb[1] >= -GAMUT_EPSILON && rgb[1] <= 1.0 + GAMUT_EPSILON
                && rgb[2] >= -GAMUT_EPSILON && rgb[2] <= 1.0 + GAMUT_EPSILON;
    }

    /**
     * Audits linear sRGB gamut membership, WCAG contrast ratio, AA pass status, and polarity delta
     * for an OKLCH foreground color against a 6-digit hex background color.
     *
     * @param l foreground OKLCH lightness (must be finite)
     * @param c foreground OKLCH chroma (must be finite)
     * @param hDeg foreground OKLCH hue in degrees (must be finite)
     * @param bgHex background color as {@code RRGGBB} or {@code #RRGGBB}; {@code null} throws {@link IllegalArgumentException}
     * @return OKLCH gamut and contrast audit report
     * @throws IllegalArgumentException if OKLCH components are non-finite or {@code bgHex} is not valid 6-digit hex
     */
    public static OklchReport auditOklchAndContrast(double l, double c, double hDeg, @Nullable String bgHex) {
        if (!Double.isFinite(l) || !Double.isFinite(c) || !Double.isFinite(hDeg)) {
            throw new IllegalArgumentException("OKLCH components must be finite");
        }
        double[] rgb = oklchToLinearSrgb(l, c, hDeg);
        double r = clampUnit(rgb[0]);
        double g = clampUnit(rgb[1]);
        double b = clampUnit(rgb[2]);
        double fg = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        double bl = parseBackgroundLuminance(bgHex);
        double hi = Math.max(fg, bl);
        double lo = Math.min(fg, bl);
        double ratio = (hi + 0.05) / (lo + 0.05);
        return new OklchReport(inSrgbGamutOklch(l, c, hDeg), ratio, ratio >= WCAG_AA_NORMAL, fg - bl);
    }

    private static double clampUnit(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static double parseBackgroundLuminance(@Nullable String bgHex) {
        if (bgHex == null) {
            throw new IllegalArgumentException("bgHex must not be null");
        }
        String hx = bgHex.startsWith("#") ? bgHex.substring(1) : bgHex;
        if (hx.length() != 6 || !isHexDigits(hx)) {
            throw new IllegalArgumentException("Invalid 6-digit hex color: " + bgHex);
        }
        double br = linSrgb(Integer.parseInt(hx.substring(0, 2), 16) / 255.0);
        double bg = linSrgb(Integer.parseInt(hx.substring(2, 4), 16) / 255.0);
        double bb = linSrgb(Integer.parseInt(hx.substring(4, 6), 16) / 255.0);
        return 0.2126 * br + 0.7152 * bg + 0.0722 * bb;
    }

    private static boolean isHexDigits(String hex) {
        for (int i = 0; i < hex.length(); i++) {
            if (Character.digit(hex.charAt(i), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    private static double linSrgb(double ch) {
        return ch <= 0.04045 ? ch / 12.92 : Math.pow((ch + 0.055) / 1.055, 2.4);
    }
}
