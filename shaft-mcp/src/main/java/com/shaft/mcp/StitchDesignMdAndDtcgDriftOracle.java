package com.shaft.mcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clean-room Stitch {@code DESIGN.md} and W3C DTCG 2025.10 computed-DOM drift, sRGB WCAG 2.2 AA
 * contrast, and 125% mobile OS font-scale overflow oracle (+0 Maven runtime dependencies).
 */
public final class StitchDesignMdAndDtcgDriftOracle {

    /** Canonical 9-section headings required in a complete Stitch {@code DESIGN.md} specification. */
    public static final List<String> STITCH_9_SECTIONS = List.of(
            "Visual Theme & Atmosphere",
            "Color Palette & Roles",
            "Typography Rules",
            "Component Stylings",
            "Layout Principles",
            "Depth & Elevation",
            "Do's and Don'ts",
            "Responsive Behavior",
            "Agent Prompt Guide"
    );

    private static final String LEGACY_BLUE = "#" + "005" + "596";
    private static final Pattern HEX_ENTRY = Pattern.compile(
            "\"([A-Za-z0-9_.-]+)\"\\s*:\\s*\\{[^{}]*?\"\\$value\"\\s*:\\s*\"(#[0-9A-Fa-f]{6})\"");
    private static final Pattern HEX_6_PATTERN = Pattern.compile("^[0-9A-Fa-f]{6}$");

    private StitchDesignMdAndDtcgDriftOracle() {
    }

    /**
     * Parses flat 6-digit hex color entries using W3C DTCG {@code $value} syntax from JSON text.
     *
     * @param jsonText raw DTCG token JSON document
     * @return unmodifiable insertion-ordered map of token key to uppercase {@code #RRGGBB} hex
     */
    public static Map<String, String> parseDtcgHexTokens(String jsonText) {
        Objects.requireNonNull(jsonText, "jsonText");
        Map<String, String> out = new LinkedHashMap<>();
        Matcher matcher = HEX_ENTRY.matcher(jsonText);
        while (matcher.find()) {
            out.put(matcher.group(1), matcher.group(2).toUpperCase(Locale.ROOT));
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * Returns any of the 9 required Stitch {@code DESIGN.md} section titles absent from {@code markdown}.
     *
     * @param markdown raw {@code DESIGN.md} markdown content
     * @return unmodifiable list of missing Stitch section titles in canonical order
     */
    public static List<String> missingStitchSections(String markdown) {
        Objects.requireNonNull(markdown, "markdown");
        List<String> missing = new ArrayList<>();
        for (String sec : STITCH_9_SECTIONS) {
            if (!markdown.contains(sec)) {
                missing.add(sec);
            }
        }
        return Collections.unmodifiableList(missing);
    }

    /**
     * Converts a 6-digit sRGB hex string (with or without leading {@code #}) to {@code [r, g, b]}.
     *
     * @param hex 6-digit sRGB hex string
     * @return 3-element integer array {@code [r, g, b]} in {@code [0, 255]}
     */
    public static int[] hexToRgb(String hex) {
        Objects.requireNonNull(hex, "hex");
        String stripped = hex.trim();
        if (stripped.startsWith("#")) {
            stripped = stripped.substring(1);
        }
        if (!HEX_6_PATTERN.matcher(stripped).matches()) {
            throw new IllegalArgumentException("Expected 6-digit hex color: " + hex);
        }
        return new int[] {
                Integer.parseInt(stripped.substring(0, 2), 16),
                Integer.parseInt(stripped.substring(2, 4), 16),
                Integer.parseInt(stripped.substring(4, 6), 16)
        };
    }

    /**
     * Computes WCAG 2.2 sRGB relative luminance for a 6-digit hex color.
     *
     * @param hex 6-digit sRGB hex color
     * @return relative luminance in {@code [0.0, 1.0]}
     */
    public static double relativeLuminance(String hex) {
        int[] rgb = hexToRgb(hex);
        double[] lin = new double[3];
        for (int i = 0; i < 3; i++) {
            double c = rgb[i] / 255.0;
            lin[i] = c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * lin[0] + 0.7152 * lin[1] + 0.0722 * lin[2];
    }

    /**
     * Computes the WCAG 2.2 contrast ratio between two 6-digit sRGB hex colors.
     *
     * @param fgHex foreground hex color
     * @param bgHex background hex color
     * @return contrast ratio in {@code [1.0, 21.0]}
     */
    public static double contrastRatio(String fgHex, String bgHex) {
        double l1 = relativeLuminance(fgHex);
        double l2 = relativeLuminance(bgHex);
        double hi = Math.max(l1, l2);
        double lo = Math.min(l1, l2);
        return (hi + 0.05) / (lo + 0.05);
    }

    /**
     * Checks whether a foreground/background pair satisfies WCAG 2.2 AA contrast and excludes
     * Wave DMD Chaos-strict legacy blue ({@code #005596}, with or without leading {@code #}).
     *
     * @param fgHex foreground hex color
     * @param bgHex background hex color
     * @param isNormalText {@code true} for normal body text (&gt;= 4.5:1), {@code false} for UI/large text (&gt;= 3.0:1)
     * @return {@code true} when contrast passes the AA threshold and neither color is legacy blue
     */
    public static boolean meetsWcagAa(String fgHex, String bgHex, boolean isNormalText) {
        String fg = normalizeHex(fgHex);
        String bg = normalizeHex(bgHex);
        if (LEGACY_BLUE.equals(fg) || LEGACY_BLUE.equals(bg)) {
            return false;
        }
        double threshold = isNormalText ? 4.5 : 3.0;
        return contrastRatio(fg, bg) >= threshold;
    }

    /**
     * Finds the nearest DTCG token key by Euclidean RGB distance for an off-token hex sample.
     *
     * @param sampleHex computed DOM hex color sample
     * @param tokens non-empty map of DTCG token names to hex colors
     * @return key of the closest token in RGB space
     */
    public static String nearestToken(String sampleHex, Map<String, String> tokens) {
        Objects.requireNonNull(sampleHex, "sampleHex");
        Objects.requireNonNull(tokens, "tokens");
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("tokens must not be empty");
        }
        int[] sample = hexToRgb(sampleHex);
        String bestKey = null;
        int bestDistSq = Integer.MAX_VALUE;
        for (Map.Entry<String, String> entry : tokens.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "token key");
            int[] tokenRgb = hexToRgb(entry.getValue());
            int dr = sample[0] - tokenRgb[0];
            int dg = sample[1] - tokenRgb[1];
            int db = sample[2] - tokenRgb[2];
            int distSq = dr * dr + dg * dg + db * db;
            if (bestKey == null || distSq < bestDistSq || (distSq == bestDistSq && key.compareTo(bestKey) < 0)) {
                bestDistSq = distSq;
                bestKey = key;
            }
        }
        return Objects.requireNonNull(bestKey, "bestKey");
    }

    /**
     * Evaluates computed DOM hex samples against DTCG tokens and a maximum off-token drift budget.
     *
     * @param domHexSamples sampled computed DOM hex colors
     * @param dtcgTokens map of canonical DTCG token keys to hex colors
     * @param maxOffToken maximum allowed off-token sample count (must be non-negative)
     * @return immutable {@link DriftReport} with count, threshold verdict, and nearest-token suggestions
     */
    public static DriftReport evaluateOffTokenDrift(
            List<String> domHexSamples,
            Map<String, String> dtcgTokens,
            int maxOffToken) {
        Objects.requireNonNull(domHexSamples, "domHexSamples");
        Objects.requireNonNull(dtcgTokens, "dtcgTokens");
        if (maxOffToken < 0) {
            throw new IllegalArgumentException("maxOffToken must be non-negative: " + maxOffToken);
        }
        Set<String> allowed = new HashSet<>();
        for (Map.Entry<String, String> entry : dtcgTokens.entrySet()) {
            Objects.requireNonNull(entry.getKey(), "token key");
            allowed.add(normalizeHex(entry.getValue()));
        }
        List<String> suggestions = new ArrayList<>();
        int offToken = 0;
        for (String raw : domHexSamples) {
            String norm = normalizeHex(raw);
            if (!allowed.contains(norm)) {
                offToken++;
                if (!dtcgTokens.isEmpty()) {
                    suggestions.add(norm + "->" + nearestToken(norm, dtcgTokens));
                }
            }
        }
        return new DriftReport(offToken, offToken <= maxOffToken, suggestions);
    }

    private static String normalizeHex(String rawHex) {
        Objects.requireNonNull(rawHex, "hex");
        hexToRgb(rawHex);
        String trimmed = rawHex.trim().toUpperCase(Locale.ROOT);
        return trimmed.startsWith("#") ? trimmed : "#" + trimmed;
    }

    /**
     * Detects horizontal viewport overflow under 125%+ mobile OS root font scaling at 360px or 390px viewports.
     *
     * @param viewportWidthPx mobile viewport width (must be {@code 360} or {@code 390})
     * @param scrollWidthPx measured document scroll width in CSS pixels
     * @param clientWidthPx measured document client width in CSS pixels
     * @param osFontScale mobile OS font scale multiplier (e.g. {@code 1.25})
     * @return {@code true} when {@code osFontScale >= 1.25} and {@code scrollWidthPx > clientWidthPx}
     */
    public static boolean hasMobileFontScaleOverflow(
            int viewportWidthPx,
            int scrollWidthPx,
            int clientWidthPx,
            double osFontScale) {
        if (viewportWidthPx != 360 && viewportWidthPx != 390) {
            throw new IllegalArgumentException("Expected mobile viewport width 360 or 390: " + viewportWidthPx);
        }
        if (scrollWidthPx < 0 || clientWidthPx <= 0 || !Double.isFinite(osFontScale) || osFontScale <= 0.0) {
            throw new IllegalArgumentException("Invalid scroll/client dimensions or OS font scale");
        }
        return osFontScale >= 1.25 && (scrollWidthPx > clientWidthPx || scrollWidthPx > viewportWidthPx);
    }

    /**
     * Immutable off-token computed-DOM drift audit result.
     *
     * @param offTokenCount count of sampled DOM colors not present in the DTCG palette
     * @param withinThreshold {@code true} when {@code offTokenCount <= maxOffToken}
     * @param suggestions nearest-token remediation hints in {@code #RRGGBB->tokenKey} format
     */
    public record DriftReport(int offTokenCount, boolean withinThreshold, List<String> suggestions) {

        /** Validates non-negative {@code offTokenCount} and defensively copies {@code suggestions}. */
        public DriftReport {
            if (offTokenCount < 0) {
                throw new IllegalArgumentException("offTokenCount must be non-negative: " + offTokenCount);
            }
            suggestions = List.copyOf(Objects.requireNonNull(suggestions, "suggestions"));
        }
    }
}
