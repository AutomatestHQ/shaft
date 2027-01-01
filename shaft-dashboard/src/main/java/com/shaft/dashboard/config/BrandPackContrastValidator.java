package com.shaft.dashboard.config;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * WCAG 2.2 AA ({@code >= 4.5:1} text) and SC 1.4.11 ({@code >= 3.0:1} non-text UI/focus borders)
 * relative-luminance contrast validator and nearest-shade advisor for dashboard themes (#8872).
 */
public final class BrandPackContrastValidator {

    /** Default SHAFT Krypton Sapphire accent hex. */
    public static final String DEFAULT_ACCENT = "#005596";
    /** Light mode canonical canvas hex. */
    public static final String LIGHT_CANVAS = "#FFFFFF";
    /** Dark mode canonical Caliber v2.1 Obsidian canvas hex. */
    public static final String DARK_CANVAS = "#0F172A";
    /** WCAG 2.2 AA normal-text minimum contrast ratio. */
    public static final double MIN_TEXT_CONTRAST = 4.5;
    /** WCAG 2.2 SC 1.4.11 non-text UI control / focus border minimum contrast ratio. */
    public static final double MIN_NON_TEXT_CONTRAST = 3.0;
    /** Banned legacy/non-Caliber hexes forbidden in SHAFT partition themes. */
    public static final Set<String> BANNED_HEXES = Set.of("#C4162A", "#526378");
    private static final Pattern HEX_PATTERN = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    /** One contrast or Caliber palette violation with nearest compliant shade hint. */
    public record ContrastFinding(
            String field,
            String colorHex,
            String backgroundHex,
            double actualRatio,
            double requiredRatio,
            String suggestedHex,
            String message) {

        /** Serializes this finding for JSON CLI and API responses. */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("field", field);
            m.put("color", colorHex);
            m.put("background", backgroundHex);
            m.put("actualRatio", Math.round(actualRatio * 100.0) / 100.0);
            m.put("requiredRatio", requiredRatio);
            m.put("suggestedHex", suggestedHex);
            m.put("message", message);
            return m;
        }
    }

    private BrandPackContrastValidator() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Evaluates a dashboard color palette against WCAG 2.2 AA, SC 1.4.11, and Caliber v2.1 banned-hex rules.
     */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public static List<ContrastFinding> validatePalette(
            @Nullable String accentColor,
            @Nullable String accentHoverColor,
            @Nullable String accentDarkColor,
            @Nullable String headerStartColor,
            @Nullable String headerEndColor,
            @Nullable String darkHeaderStartColor,
            @Nullable String darkHeaderEndColor,
            @Nullable String highlightColor) {
        List<ContrastFinding> findings = new ArrayList<>();
        checkBannedAndRatio(findings, "accentColor", accentColor, LIGHT_CANVAS, MIN_TEXT_CONTRAST);
        checkBannedAndRatio(findings, "accentHoverColor", accentHoverColor, LIGHT_CANVAS, MIN_TEXT_CONTRAST);
        checkBannedAndRatio(findings, "accentDarkColor", accentDarkColor, DARK_CANVAS, MIN_TEXT_CONTRAST);
        checkBannedAndRatio(findings, "headerStartColor", headerStartColor, LIGHT_CANVAS, MIN_TEXT_CONTRAST);
        checkBannedAndRatio(findings, "headerEndColor", headerEndColor, LIGHT_CANVAS, MIN_TEXT_CONTRAST);
        checkBannedAndRatio(
                findings, "darkHeaderStartColor", darkHeaderStartColor, LIGHT_CANVAS, MIN_TEXT_CONTRAST);
        checkBannedAndRatio(
                findings, "darkHeaderEndColor", darkHeaderEndColor, LIGHT_CANVAS, MIN_TEXT_CONTRAST);
        checkBannedAndDualNonText(findings, "highlightColor", highlightColor);
        return List.copyOf(findings);
    }

    private static void checkBannedAndRatio(
            List<ContrastFinding> findings,
            String field,
            @Nullable String hex,
            String background,
            double minRatio) {
        if (hex == null || hex.isBlank()) {
            return;
        }
        String norm = hex.trim().toUpperCase(Locale.ROOT);
        if (BANNED_HEXES.contains(norm)) {
            String replacement = DARK_CANVAS.equals(background) ? "#38BDF8" : DEFAULT_ACCENT;
            double ratio = contrastRatio(norm, background);
            findings.add(new ContrastFinding(
                    field, norm, background, ratio, minRatio, replacement,
                    String.format(Locale.ROOT,
                            "brand.%s (%s) uses a banned non-Caliber hex; replace with %s.",
                            field, norm, replacement)));
            return;
        }
        double ratio = contrastRatio(norm, background);
        if (ratio < minRatio) {
            String suggested = suggestNearestCompliantHex(norm, background, minRatio);
            findings.add(new ContrastFinding(
                    field, norm, background, ratio, minRatio, suggested,
                    String.format(Locale.ROOT,
                            "brand.%s (%s on %s) contrast %.2f:1 fails WCAG %.1f:1; nearest compliant shade: %s.",
                            field, norm, background, ratio, minRatio, suggested)));
        }
    }

    private static void checkBannedAndDualNonText(
            List<ContrastFinding> findings, String field, @Nullable String hex) {
        if (hex == null || hex.isBlank()) {
            return;
        }
        String norm = hex.trim().toUpperCase(Locale.ROOT);
        if (BANNED_HEXES.contains(norm)) {
            double ratio = contrastRatio(norm, DARK_CANVAS);
            findings.add(new ContrastFinding(
                    field, norm, DARK_CANVAS, ratio, MIN_NON_TEXT_CONTRAST, "#64748B",
                    String.format(Locale.ROOT,
                            "brand.%s (%s) uses a banned non-Caliber hex; replace with #64748B.",
                            field, norm)));
            return;
        }
        checkNonTextAgainst(findings, field, norm, LIGHT_CANVAS);
        checkNonTextAgainst(findings, field, norm, DARK_CANVAS);
    }

    private static void checkNonTextAgainst(
            List<ContrastFinding> findings, String field, String norm, String canvas) {
        double ratio = contrastRatio(norm, canvas);
        if (ratio < MIN_NON_TEXT_CONTRAST) {
            String suggested = suggestNearestCompliantHex(norm, canvas, MIN_NON_TEXT_CONTRAST);
            findings.add(new ContrastFinding(
                    field, norm, canvas, ratio, MIN_NON_TEXT_CONTRAST, suggested,
                    String.format(Locale.ROOT,
                            "brand.%s (%s on %s) contrast %.2f:1 fails WCAG SC 1.4.11 %.1f:1; nearest compliant shade: %s.",
                            field, norm, canvas, ratio, MIN_NON_TEXT_CONTRAST, suggested)));
        }
    }

    /** Computes WCAG 2.2 relative luminance {@code L in [0, 1]} for a {@code #RRGGBB} hex string. */
    public static double relativeLuminance(String hex) {
        int[] rgb = parseRgb(hex);
        return 0.2126 * linearize(rgb[0]) + 0.7152 * linearize(rgb[1]) + 0.0722 * linearize(rgb[2]);
    }

    /** Computes WCAG 2.2 contrast ratio {@code (L1 + 0.05) / (L2 + 0.05)} in {@code [1, 21]}. */
    public static double contrastRatio(String hexA, String hexB) {
        double l1 = relativeLuminance(hexA);
        double l2 = relativeLuminance(hexB);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    /**
     * Finds the nearest {@code #RRGGBB} shade toward black or white that satisfies {@code targetRatio}
     * against {@code backgroundHex}.
     */
    public static String suggestNearestCompliantHex(String hex, String backgroundHex, double targetRatio) {
        int[] src = parseRgb(hex);
        double bgLum = relativeLuminance(backgroundHex);
        String darker = searchBlend(src, 0, backgroundHex, targetRatio);
        String lighter = searchBlend(src, 255, backgroundHex, targetRatio);
        if (darker != null && lighter != null) {
            return rgbDistanceSq(src, parseRgb(darker)) <= rgbDistanceSq(src, parseRgb(lighter)) ? darker : lighter;
        }
        if (darker != null) {
            return darker;
        }
        if (lighter != null) {
            return lighter;
        }
        return bgLum > 0.5 ? "#000000" : "#FFFFFF";
    }

    /** Returns a WCAG 2.2 AA Caliber v2.1 compliant theme JSON template ready for customization. */
    public static String defaultThemeTemplateJson() {
        return """
                {
                  "title": "SHAFT Execution Dashboard",
                  "subtitle": "Caliber v2.1 WCAG 2.2 AA Theme",
                  "accentColor": "#005596",
                  "accentHoverColor": "#004278",
                  "accentDarkColor": "#38BDF8",
                  "headerStartColor": "#0F172A",
                  "headerEndColor": "#005596",
                  "darkHeaderStartColor": "#0F172A",
                  "darkHeaderEndColor": "#005596",
                  "highlightColor": "#64748B",
                  "direction": "ltr",
                  "defaultTheme": "system"
                }
                """;
    }

    private static @Nullable String searchBlend(int[] src, int targetChannel, String bgHex, double targetRatio) {
        int[] endRgb = {targetChannel, targetChannel, targetChannel};
        if (contrastRatio(toHex(endRgb), bgHex) < targetRatio) {
            return null;
        }
        double lo = 0.0;
        double hi = 1.0;
        String best = toHex(endRgb);
        for (int i = 0; i < 16; i++) {
            double mid = (lo + hi) * 0.5;
            int[] mixed = {
                    blendChannel(src[0], targetChannel, mid),
                    blendChannel(src[1], targetChannel, mid),
                    blendChannel(src[2], targetChannel, mid)
            };
            String candidate = toHex(mixed);
            if (contrastRatio(candidate, bgHex) >= targetRatio) {
                best = candidate;
                hi = mid;
            } else {
                lo = mid;
            }
        }
        return best;
    }

    private static int blendChannel(int src, int target, double t) {
        return Math.max(0, Math.min(255, (int) Math.round(src + (target - src) * t)));
    }

    private static double linearize(int channel) {
        double c = channel / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static int[] parseRgb(String hex) {
        String clean = hex == null ? "" : hex.trim();
        if (!HEX_PATTERN.matcher(clean).matches()) {
            throw new IllegalArgumentException("Expected #RRGGBB hex color: " + hex);
        }
        return new int[]{
                Integer.parseInt(clean.substring(1, 3), 16),
                Integer.parseInt(clean.substring(3, 5), 16),
                Integer.parseInt(clean.substring(5, 7), 16)
        };
    }

    private static int rgbDistanceSq(int[] a, int[] b) {
        int dr = a[0] - b[0];
        int dg = a[1] - b[1];
        int db = a[2] - b[2];
        return dr * dr + dg * dg + db * db;
    }

    private static String toHex(int[] rgb) {
        return String.format(Locale.ROOT, "#%02X%02X%02X", rgb[0], rgb[1], rgb[2]);
    }
}
