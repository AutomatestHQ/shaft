package com.shaft.mcp;

import com.shaft.validation.accessibility.AccessibilityPersonaPack;
import com.shaft.validation.accessibility.FocusOcclusionOracle;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Read-only MCP facade for deterministic WCAG 2.2 AA contrast, sticky-header focus-occlusion,
 * {@code ar-EG} RTL/bidi oracles, and the bundled 8-persona / {@code D1}-{@code D6} drift pack.
 */
final class McpAccessibilityOracleHelper {
    private static final Pattern HEX_RGB = Pattern.compile("[0-9A-Fa-f]{6}");

    private McpAccessibilityOracleHelper() {
        throw new IllegalStateException("Utility class");
    }

    static Map<String, Object> evaluate(
            @Nullable String foregroundHex,
            @Nullable String backgroundHex,
            @Nullable Boolean largeText,
            @Nullable Double focusY,
            @Nullable Double focusHeight,
            @Nullable Double headerBottomY,
            @Nullable String localeTag,
            @Nullable String direction,
            @Nullable Boolean inlineLtrWrapped,
            @Nullable Double firstLogicalX,
            @Nullable Double lastLogicalX,
            @Nullable Boolean includePersonas,
            @Nullable Boolean includeDriftTasks) {
        String resolvedLocale = resolveLocale(localeTag);
        String resolvedDir = resolveDirection(direction, resolvedLocale);
        double resolvedFirstX = requireFinite(firstLogicalX, 900.0d, "firstLogicalX");
        double resolvedLastX = requireFinite(lastLogicalX, 100.0d, "lastLogicalX");
        AccessibilityPersonaPack.OracleReport report = AccessibilityPersonaPack.evaluateOracles(
                parseRgb(foregroundHex, 0x111111),
                parseRgb(backgroundHex, 0xFFFFFF),
                Boolean.TRUE.equals(largeText),
                buildFocusBox(focusY, focusHeight),
                buildHeaderBox(headerBottomY),
                resolvedLocale,
                resolvedDir,
                inlineLtrWrapped == null || inlineLtrWrapped,
                resolvedFirstX,
                resolvedLastX);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("passed", report.passed());
        payload.put("contrastRatio", report.contrastRatio());
        payload.put("contrastMeetsAa", report.contrastMeetsAa());
        payload.put("focusOccluded", report.focusOccluded());
        payload.put("rtlValid", report.rtlValid());
        payload.put("rtlLogicalOrderValid", report.rtlLogicalOrderValid());
        payload.put("locale", resolvedLocale);
        payload.put("direction", resolvedDir);
        payload.put("violations", report.violations());
        appendOptionalCatalogs(payload, includePersonas, includeDriftTasks);
        return payload;
    }

    private static FocusOcclusionOracle.@Nullable Box buildFocusBox(
            @Nullable Double focusY, @Nullable Double focusHeight) {
        if (focusY == null || focusHeight == null) {
            return null;
        }
        double y = requireFinite(focusY, 0.0d, "focusY");
        double height = requireFinite(focusHeight, 1.0d, "focusHeight");
        return new FocusOcclusionOracle.Box(0.0d, y, 120.0d, Math.max(1.0d, height));
    }

    private static FocusOcclusionOracle.@Nullable Box buildHeaderBox(@Nullable Double headerBottomY) {
        if (headerBottomY == null) {
            return null;
        }
        double bottom = requireFinite(headerBottomY, 0.0d, "headerBottomY");
        return new FocusOcclusionOracle.Box(0.0d, 0.0d, 1_440.0d, Math.max(0.0d, bottom));
    }

    private static double requireFinite(@Nullable Double value, double fallback, String fieldName) {
        if (value == null) {
            return fallback;
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(fieldName + " must be finite, got: " + value);
        }
        return value;
    }

    private static String resolveLocale(@Nullable String localeTag) {
        return (localeTag == null || localeTag.isBlank()) ? "en-US" : localeTag.trim();
    }

    private static String resolveDirection(@Nullable String direction, String resolvedLocale) {
        if (direction != null && !direction.isBlank()) {
            return direction.trim();
        }
        return resolvedLocale.toLowerCase(Locale.ROOT).startsWith("ar") ? "rtl" : "ltr";
    }

    private static void appendOptionalCatalogs(
            Map<String, Object> payload,
            @Nullable Boolean includePersonas,
            @Nullable Boolean includeDriftTasks) {
        if (Boolean.TRUE.equals(includePersonas)) {
            List<Map<String, Object>> personas = AccessibilityPersonaPack.loadPersonas().stream()
                    .map(persona -> Map.<String, Object>of(
                            "id", persona.id(),
                            "name", persona.name(),
                            "locale", persona.locale(),
                            "focusChecks", persona.focusChecks()))
                    .toList();
            payload.put("personas", personas);
        }
        if (Boolean.TRUE.equals(includeDriftTasks)) {
            List<Map<String, Object>> tasks = AccessibilityPersonaPack.loadDriftTasks().stream()
                    .map(task -> Map.<String, Object>of(
                            "id", task.id(),
                            "kind", task.kind(),
                            "negativeOracle", task.negativeOracle()))
                    .toList();
            payload.put("driftTasks", tasks);
        }
    }

    static int parseRgb(@Nullable String hex, int fallback) {
        if (hex == null || hex.isBlank()) {
            return fallback;
        }
        String trimmed = stripHexPrefix(hex.trim());
        if (trimmed.length() == 3) {
            trimmed = expandShortHex(trimmed);
        }
        if (!HEX_RGB.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Expected 6-digit hex RGB color, got: " + hex);
        }
        return Integer.parseInt(trimmed, 16);
    }

    private static String stripHexPrefix(String text) {
        if (text.startsWith("#")) {
            return text.substring(1);
        }
        if (text.startsWith("0x") || text.startsWith("0X")) {
            return text.substring(2);
        }
        return text;
    }

    private static String expandShortHex(String shortHex) {
        StringBuilder expanded = new StringBuilder(6);
        for (int i = 0; i < 3; i++) {
            char ch = shortHex.charAt(i);
            expanded.append(ch).append(ch);
        }
        return expanded.toString();
    }
}
