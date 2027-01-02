package com.shaft.dashboard.config;

import com.shaft.dashboard.internal.DashboardJson;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validated branding and theming configuration from {@code shaft-dashboard.yaml},
 * optional external theme JSON ({@code --theme-config}), and JVM system properties.
 */
public record BrandPack(
        String accentColor,
        @Nullable Path logoPath,
        @Nullable String logoMimeType,
        @Nullable Path allureCssPath,
        @Nullable String accentHoverColor,
        @Nullable String accentDarkColor,
        @Nullable String headerStartColor,
        @Nullable String headerEndColor,
        @Nullable String highlightColor,
        @Nullable Path darkLogoPath,
        @Nullable String darkLogoMimeType,
        @Nullable Path faviconPath,
        @Nullable String faviconMimeType,
        @Nullable String title,
        @Nullable String subtitle,
        @Nullable String direction,
        @Nullable String defaultTheme,
        @Nullable String darkHeaderStartColor,
        @Nullable String darkHeaderEndColor,
        @Nullable String heroEyebrow,
        @Nullable String heroTitle,
        @Nullable String heroSubtitle,
        @Nullable String allureLogoFilePattern,
        boolean lockTheme,
        List<String> allowedThemes) {

    /** Default SHAFT Krypton Sapphire accent color (Caliber v2.1). */
    public static final String DEFAULT_ACCENT_COLOR = "#005596";

    /** JVM system property for an external theme JSON config file. */
    public static final String PROP_THEME_CONFIG = "shaft.dashboard.themeConfig";

    /** JVM system property for custom dashboard header title override. */
    public static final String PROP_BRAND_TITLE = "shaft.dashboard.brandTitle";

    /** JVM system property for custom repo-contained logo override. */
    public static final String PROP_BRAND_LOGO = "shaft.dashboard.brandLogo";

    /** JVM system property for custom hex accent color override. */
    public static final String PROP_BRAND_ACCENT = "shaft.dashboard.brandAccent";

    /** Strict hex color pattern ({@code #RRGGBB}). */
    public static final Pattern HEX_COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    private static final long MAX_THEME_JSON_BYTES = 256L * 1024L;
    private static final int MAX_TITLE_LEN = 120;
    private static final int MAX_SUBTITLE_LEN = 200;
    private static final int MAX_PATTERN_LEN = 160;
    private static final Set<String> ALLOWED_LOGO_EXTS = Set.of(".png", ".jpg", ".jpeg", ".webp", ".svg");
    private static final Set<String> ALLOWED_FAVICON_EXTS = Set.of(".ico", ".png", ".jpg", ".jpeg", ".webp", ".svg");
    private static final Set<String> ALLOWED_DIRECTIONS = Set.of("ltr", "rtl", "auto");
    private static final Set<String> ALLOWED_THEMES = Set.of("system", "light", "dark");

    /** Backward-compatible 4-arg constructor preserving legacy callers. */
    public BrandPack(
            String accentColor,
            @Nullable Path logoPath,
            @Nullable String logoMimeType,
            @Nullable Path allureCssPath) {
        this(accentColor, logoPath, logoMimeType, allureCssPath,
                null, null, null, null, null,
                null, null, null, null,
                null, null, null, null,
                null, null, null, null, null, null,
                false, List.of());
    }

    /** Backward-compatible 17-arg constructor forwarding to the canonical constructor. */
    public BrandPack(
            String accentColor,
            @Nullable Path logoPath,
            @Nullable String logoMimeType,
            @Nullable Path allureCssPath,
            @Nullable String accentHoverColor,
            @Nullable String accentDarkColor,
            @Nullable String headerStartColor,
            @Nullable String headerEndColor,
            @Nullable String highlightColor,
            @Nullable Path darkLogoPath,
            @Nullable String darkLogoMimeType,
            @Nullable Path faviconPath,
            @Nullable String faviconMimeType,
            @Nullable String title,
            @Nullable String subtitle,
            @Nullable String direction,
            @Nullable String defaultTheme) {
        this(accentColor, logoPath, logoMimeType, allureCssPath,
                accentHoverColor, accentDarkColor, headerStartColor, headerEndColor, highlightColor,
                darkLogoPath, darkLogoMimeType, faviconPath, faviconMimeType,
                title, subtitle, direction, defaultTheme,
                null, null, null, null, null, null,
                false, List.of());
    }

    /** Backward-compatible 23-arg constructor forwarding to the 25-arg canonical constructor. */
    public BrandPack(
            String accentColor,
            @Nullable Path logoPath,
            @Nullable String logoMimeType,
            @Nullable Path allureCssPath,
            @Nullable String accentHoverColor,
            @Nullable String accentDarkColor,
            @Nullable String headerStartColor,
            @Nullable String headerEndColor,
            @Nullable String highlightColor,
            @Nullable Path darkLogoPath,
            @Nullable String darkLogoMimeType,
            @Nullable Path faviconPath,
            @Nullable String faviconMimeType,
            @Nullable String title,
            @Nullable String subtitle,
            @Nullable String direction,
            @Nullable String defaultTheme,
            @Nullable String darkHeaderStartColor,
            @Nullable String darkHeaderEndColor,
            @Nullable String heroEyebrow,
            @Nullable String heroTitle,
            @Nullable String heroSubtitle,
            @Nullable String allureLogoFilePattern) {
        this(accentColor, logoPath, logoMimeType, allureCssPath,
                accentHoverColor, accentDarkColor, headerStartColor, headerEndColor, highlightColor,
                darkLogoPath, darkLogoMimeType, faviconPath, faviconMimeType,
                title, subtitle, direction, defaultTheme,
                darkHeaderStartColor, darkHeaderEndColor, heroEyebrow, heroTitle, heroSubtitle,
                allureLogoFilePattern, false, List.of());
    }

    /** Validates colors, direction, theme mode, theme lock policy, and text fields in the canonical constructor. */
    public BrandPack {
        if (accentColor == null || !HEX_COLOR.matcher(accentColor.trim()).matches()) {
            throw new IllegalArgumentException(
                    "Invalid brand.accentColor (expected #RRGGBB): " + accentColor);
        }
        accentColor = accentColor.trim();
        accentHoverColor = validateOptionalHexColor(accentHoverColor, "brand.accentHoverColor");
        accentDarkColor = validateOptionalHexColor(accentDarkColor, "brand.accentDarkColor");
        headerStartColor = validateOptionalHexColor(headerStartColor, "brand.headerStartColor");
        headerEndColor = validateOptionalHexColor(headerEndColor, "brand.headerEndColor");
        highlightColor = validateOptionalHexColor(highlightColor, "brand.highlightColor");
        title = sanitizeText(title, "brand.title", MAX_TITLE_LEN);
        subtitle = sanitizeText(subtitle, "brand.subtitle", MAX_SUBTITLE_LEN);
        direction = validateDirection(direction);
        defaultTheme = validateDefaultTheme(defaultTheme);
        darkHeaderStartColor = validateOptionalHexColor(darkHeaderStartColor, "brand.darkHeaderStartColor");
        darkHeaderEndColor = validateOptionalHexColor(darkHeaderEndColor, "brand.darkHeaderEndColor");
        heroEyebrow = sanitizeText(heroEyebrow, "brand.heroEyebrow", MAX_TITLE_LEN);
        heroTitle = sanitizeText(heroTitle, "brand.heroTitle", MAX_TITLE_LEN);
        heroSubtitle = sanitizeText(heroSubtitle, "brand.heroSubtitle", MAX_SUBTITLE_LEN);
        allureLogoFilePattern = sanitizeText(allureLogoFilePattern, "brand.allureLogoFilePattern", MAX_PATTERN_LEN);
        allowedThemes = validateAllowedThemes(allowedThemes);
        if (!allowedThemes.isEmpty() && defaultTheme != null && !allowedThemes.contains(defaultTheme)) {
            throw new IllegalArgumentException(
                    "brand.defaultTheme '" + defaultTheme + "' is not in brand.allowedThemes " + allowedThemes);
        }
    }

    /** Returns the default zero-config brand pack. */
    public static BrandPack defaults() {
        return new BrandPack(DEFAULT_ACCENT_COLOR, null, null, null);
    }

    /** Validates configured color tokens against WCAG 2.2 AA and SC 1.4.11 contrast rules (#8872). */
    public List<BrandPackContrastValidator.ContrastFinding> validateContrast() {
        return BrandPackContrastValidator.validatePalette(
                accentColor,
                accentHoverColor,
                accentDarkColor,
                headerStartColor,
                headerEndColor,
                darkHeaderStartColor,
                darkHeaderEndColor,
                highlightColor);
    }

    /** Validates {@code #RRGGBB} hex color or throws {@link IllegalArgumentException}. */
    public static String validateAccentColor(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_ACCENT_COLOR;
        }
        String trimmed = raw.trim();
        if (!HEX_COLOR.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid brand.accentColor (expected #RRGGBB): " + raw);
        }
        return trimmed;
    }

    /** Validates an optional {@code #RRGGBB} hex color or returns {@code null} when blank. */
    public static @Nullable String validateOptionalHexColor(@Nullable String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (!HEX_COLOR.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid " + fieldName + " (expected #RRGGBB): " + raw);
        }
        return trimmed;
    }

    /** Validates optional text direction ({@code ltr}, {@code rtl}, or {@code auto}). */
    public static @Nullable String validateDirection(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_DIRECTIONS.contains(norm)) {
            throw new IllegalArgumentException(
                    "Invalid brand.direction (expected ltr|rtl|auto): " + raw);
        }
        return norm;
    }

    /** Validates optional default color theme ({@code system}, {@code light}, or {@code dark}). */
    public static @Nullable String validateDefaultTheme(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_THEMES.contains(norm)) {
            throw new IllegalArgumentException(
                    "Invalid brand.defaultTheme (expected system|light|dark): " + raw);
        }
        return norm;
    }

    /** Validates and normalizes optional {@code allowedThemes} entries ({@code system}, {@code light}, {@code dark}). */
    public static List<String> validateAllowedThemes(@Nullable List<String> rawThemes) {
        if (rawThemes == null || rawThemes.isEmpty()) {
            return List.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String raw : rawThemes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            if (!ALLOWED_THEMES.contains(norm)) {
                throw new IllegalArgumentException(
                        "Invalid brand.allowedThemes entry (expected system|light|dark): " + raw);
            }
            normalized.add(norm);
        }
        return List.copyOf(normalized);
    }

    /** Returns the effective selectable theme modes based on {@code allowedThemes}, {@code lockTheme}, and {@code defaultTheme}. */
    public List<String> effectiveAllowedThemes() {
        if (!allowedThemes.isEmpty()) {
            return allowedThemes;
        }
        if (lockTheme) {
            return List.of(defaultTheme != null ? defaultTheme : "system");
        }
        return List.of("system", "light", "dark");
    }

    /** Returns the effective default color theme mode for clients. */
    public String effectiveDefaultTheme() {
        if (defaultTheme != null) {
            return defaultTheme;
        }
        if (!allowedThemes.isEmpty()) {
            return allowedThemes.getFirst();
        }
        return "system";
    }

    /** Loads and strictly validates a custom theme JSON file, resolving contained assets relative to {@code repoRoot}. */
    public static BrandPack fromJsonFile(Path repoRoot, Path themeJsonPath) throws IOException {
        return fromJsonFileOverlay(repoRoot, themeJsonPath, defaults());
    }

    static BrandPack fromJsonFileOverlay(Path repoRoot, Path themeJsonPath, BrandPack base) throws IOException {
        if (themeJsonPath == null) {
            return base;
        }
        String rawStr = themeJsonPath.toString();
        if (rawStr.isBlank() || rawStr.indexOf('\0') >= 0) {
            throw new SecurityException("Rejected invalid theme config path");
        }
        Path realRoot = repoRoot.toAbsolutePath().normalize().toRealPath();
        Path resolved = resolveValidatedThemeJson(realRoot, themeJsonPath);
        if (Files.size(resolved) > MAX_THEME_JSON_BYTES) {
            throw new IllegalArgumentException("Theme config JSON exceeds 256 KB limit");
        }
        Map<String, Object> root = DashboardJson.parseObject(Files.readString(resolved, StandardCharsets.UTF_8));
        Map<String, Object> brandMap = root.get("brand") instanceof Map<?, ?> nested
                ? DashboardJson.asObjectMap(nested)
                : root;
        return parseFromMap(realRoot, brandMap, base, true, new ArrayList<>());
    }

    private static Path resolveValidatedThemeJson(Path realRoot, Path themeJsonPath) throws IOException {
        Path candidate;
        boolean mustStayInRepo;
        if (!themeJsonPath.isAbsolute()) {
            candidate = realRoot.resolve(themeJsonPath).normalize();
            if (!candidate.startsWith(realRoot)) {
                throw new SecurityException("Theme config escapes repository root: " + themeJsonPath);
            }
            mustStayInRepo = true;
        } else {
            candidate = themeJsonPath.toAbsolutePath().normalize();
            mustStayInRepo = candidate.startsWith(realRoot);
        }
        if (!Files.exists(candidate)) {
            throw new NoSuchFileException("Theme config file not found: " + themeJsonPath);
        }
        if (Files.isSymbolicLink(candidate)) {
            throw new SecurityException("Symlinked theme config file rejected: " + themeJsonPath);
        }
        Path realFile = candidate.toRealPath();
        if (mustStayInRepo && !realFile.startsWith(realRoot)) {
            throw new SecurityException("Theme config escapes repository root via symlink: " + themeJsonPath);
        }
        if (!Files.isRegularFile(realFile)) {
            throw new IllegalArgumentException("Theme config path is not a regular file: " + themeJsonPath);
        }
        return realFile;
    }

    /**
     * Applies JVM system property overrides ({@code shaft.dashboard.themeConfig},
     * {@code shaft.dashboard.brandTitle}, {@code shaft.dashboard.brandLogo},
     * {@code shaft.dashboard.brandAccent}) strictly onto {@code base}.
     */
    public static BrandPack applySystemPropertyOverrides(Path repoRoot, BrandPack base) throws IOException {
        return applySystemPropertyOverrides(repoRoot, base, true, new ArrayList<>());
    }

    static BrandPack applySystemPropertyOverrides(
            Path repoRoot, BrandPack base, boolean strict, List<String> warnings) throws IOException {
        BrandPack current = applySystemThemeConfigProperty(repoRoot, base, strict, warnings);
        Map<String, Object> propOverrides = collectBrandSystemProperties();
        if (propOverrides.isEmpty()) {
            return current;
        }
        return parseFromMap(repoRoot, propOverrides, current, strict, warnings);
    }

    private static BrandPack applySystemThemeConfigProperty(
            Path repoRoot, BrandPack base, boolean strict, List<String> warnings) throws IOException {
        String themeCfg = System.getProperty(PROP_THEME_CONFIG);
        if (themeCfg == null || themeCfg.isBlank()) {
            return base;
        }
        try {
            return fromJsonFileOverlay(repoRoot, Path.of(themeCfg.trim()), base);
        } catch (IOException | RuntimeException e) {
            if (strict) {
                throw e;
            }
            warnings.add("Ignored invalid " + PROP_THEME_CONFIG + ": " + e.getMessage());
            return base;
        }
    }

    private static Map<String, Object> collectBrandSystemProperties() {
        Map<String, Object> propOverrides = new LinkedHashMap<>();
        putIfPresent(propOverrides, "accentColor", System.getProperty(PROP_BRAND_ACCENT));
        putIfPresent(propOverrides, "logo", System.getProperty(PROP_BRAND_LOGO));
        putIfPresent(propOverrides, "title", System.getProperty(PROP_BRAND_TITLE));
        return propOverrides;
    }

    private static void putIfPresent(Map<String, Object> target, String key, @Nullable String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value);
        }
    }

    static BrandPack parseFromMap(
            Path repoRoot, Map<String, Object> map, BrandPack base, boolean strict, List<String> warnings)
            throws IOException {
        if (map.isEmpty()) {
            return base;
        }
        String accent = parseAccentField(map, base.accentColor(), strict, warnings);
        String accentHover = parseOptionalHexField(map, "accentHoverColor", "accentHover", base.accentHoverColor(), strict, warnings);
        String accentDark = parseOptionalHexField(map, "accentDarkColor", "accentDark", base.accentDarkColor(), strict, warnings);
        String headerStart = parseOptionalHexField(map, "headerStartColor", "headerStart", base.headerStartColor(), strict, warnings);
        String headerEnd = parseOptionalHexField(map, "headerEndColor", "headerEnd", base.headerEndColor(), strict, warnings);
        String highlight = parseOptionalHexField(map, "highlightColor", "highlight", base.highlightColor(), strict, warnings);

        Path logo = resolveOptionalAssetField(repoRoot, map, "logo", "logoPath", base.logoPath(), ALLOWED_LOGO_EXTS, strict, warnings);
        Path darkLogo = resolveOptionalAssetField(repoRoot, map, "darkLogo", "darkLogoPath", base.darkLogoPath(), ALLOWED_LOGO_EXTS, strict, warnings);
        Path favicon = resolveOptionalAssetField(repoRoot, map, "favicon", "faviconPath", base.faviconPath(), ALLOWED_FAVICON_EXTS, strict, warnings);
        Path allureCss = resolveOptionalAssetField(repoRoot, map, "allureCss", "allureCssPath", base.allureCssPath(), null, strict, warnings);

        String title = parseTextField(map, "title", base.title(), MAX_TITLE_LEN, strict, warnings);
        String subtitle = parseTextField(map, "subtitle", base.subtitle(), MAX_SUBTITLE_LEN, strict, warnings);
        String direction = parseEnumField(map, "direction", base.direction(), BrandPack::validateDirection, strict, warnings);
        String defaultTheme = parseEnumField(map, "defaultTheme", base.defaultTheme(), BrandPack::validateDefaultTheme, strict, warnings);
        String darkHeaderStart = parseOptionalHexField(
                map, "darkHeaderStartColor", "darkHeaderStart", base.darkHeaderStartColor(), strict, warnings);
        String darkHeaderEnd = parseOptionalHexField(
                map, "darkHeaderEndColor", "darkHeaderEnd", base.darkHeaderEndColor(), strict, warnings);
        String heroEyebrow = parseTextField(map, "heroEyebrow", base.heroEyebrow(), MAX_TITLE_LEN, strict, warnings);
        String heroTitle = parseTextField(map, "heroTitle", base.heroTitle(), MAX_TITLE_LEN, strict, warnings);
        String heroSubtitle = parseTextField(map, "heroSubtitle", base.heroSubtitle(), MAX_SUBTITLE_LEN, strict, warnings);
        String allureLogoFilePattern = parseTextField(
                map, "allureLogoFilePattern", base.allureLogoFilePattern(), MAX_PATTERN_LEN, strict, warnings);
        boolean lockTheme = parseLockThemeField(map, base.lockTheme(), strict, warnings);
        List<String> allowedThemes = parseAllowedThemesField(map, base.allowedThemes(), strict, warnings);
        if (!allowedThemes.isEmpty() && defaultTheme != null && !allowedThemes.contains(defaultTheme)) {
            String msg = "brand.defaultTheme '" + defaultTheme + "' is not in brand.allowedThemes " + allowedThemes;
            if (strict) {
                throw new IllegalArgumentException(msg);
            }
            warnings.add(msg);
            defaultTheme = allowedThemes.getFirst();
        }

        return new BrandPack(
                accent,
                logo,
                detectLogoMimeType(logo),
                allureCss,
                accentHover,
                accentDark,
                headerStart,
                headerEnd,
                highlight,
                darkLogo,
                detectLogoMimeType(darkLogo),
                favicon,
                detectLogoMimeType(favicon),
                title,
                subtitle,
                direction,
                defaultTheme,
                darkHeaderStart,
                darkHeaderEnd,
                heroEyebrow,
                heroTitle,
                heroSubtitle,
                allureLogoFilePattern,
                lockTheme,
                allowedThemes);
    }

    private static boolean parseLockThemeField(
            Map<String, Object> map, boolean fallback, boolean strict, List<String> warnings) {
        if (!map.containsKey("lockTheme") || map.get("lockTheme") == null) {
            return fallback;
        }
        Object raw = map.get("lockTheme");
        if (raw instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(s)) {
            return true;
        }
        if ("false".equals(s)) {
            return false;
        }
        String msg = "Invalid brand.lockTheme (expected boolean): " + raw;
        if (strict) {
            throw new IllegalArgumentException(msg);
        }
        warnings.add(msg);
        return fallback;
    }

    private static List<String> parseAllowedThemesField(
            Map<String, Object> map, List<String> fallback, boolean strict, List<String> warnings) {
        if (!map.containsKey("allowedThemes") || map.get("allowedThemes") == null) {
            return fallback;
        }
        try {
            return validateAllowedThemes(DashboardJson.asStringList(map.get("allowedThemes")));
        } catch (IllegalArgumentException e) {
            if (strict) {
                throw e;
            }
            warnings.add(e.getMessage());
            return fallback;
        }
    }

    private static String parseAccentField(
            Map<String, Object> map, String fallback, boolean strict, List<String> warnings) {
        Object raw = firstPresent(map, "accentColor", "accent");
        if (raw == null) {
            return fallback;
        }
        try {
            return validateAccentColor(String.valueOf(raw));
        } catch (IllegalArgumentException e) {
            if (strict) {
                throw e;
            }
            warnings.add(e.getMessage());
            return fallback;
        }
    }

    private static @Nullable String parseOptionalHexField(
            Map<String, Object> map,
            String key,
            String alias,
            @Nullable String fallback,
            boolean strict,
            List<String> warnings) {
        Object raw = firstPresent(map, key, alias);
        if (raw == null) {
            return fallback;
        }
        try {
            return validateOptionalHexColor(String.valueOf(raw), "brand." + key);
        } catch (IllegalArgumentException e) {
            if (strict) {
                throw e;
            }
            warnings.add(e.getMessage());
            return fallback;
        }
    }

    private static @Nullable Path resolveOptionalAssetField(
            Path repoRoot,
            Map<String, Object> map,
            String key,
            String alias,
            @Nullable Path fallback,
            @Nullable Set<String> allowedExts,
            boolean strict,
            List<String> warnings) throws IOException {
        Object raw = firstPresent(map, key, alias);
        if (raw == null) {
            return fallback;
        }
        try {
            return resolveContainedAsset(repoRoot, String.valueOf(raw), allowedExts);
        } catch (RuntimeException e) {
            if (strict) {
                throw e;
            }
            warnings.add(e.getMessage() != null ? e.getMessage() : "Invalid brand asset path");
            return fallback;
        }
    }

    private static @Nullable String parseTextField(
            Map<String, Object> map,
            String key,
            @Nullable String fallback,
            int maxLen,
            boolean strict,
            List<String> warnings) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return fallback;
        }
        try {
            return sanitizeText(String.valueOf(map.get(key)), "brand." + key, maxLen);
        } catch (IllegalArgumentException e) {
            if (strict) {
                throw e;
            }
            warnings.add(e.getMessage());
            return fallback;
        }
    }

    private static @Nullable String parseEnumField(
            Map<String, Object> map,
            String key,
            @Nullable String fallback,
            java.util.function.UnaryOperator<@Nullable String> validator,
            boolean strict,
            List<String> warnings) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return fallback;
        }
        try {
            return validator.apply(String.valueOf(map.get(key)));
        } catch (IllegalArgumentException e) {
            if (strict) {
                throw e;
            }
            warnings.add(e.getMessage());
            return fallback;
        }
    }

    private static @Nullable Object firstPresent(Map<String, Object> map, String primary, String alias) {
        if (map.containsKey(primary) && map.get(primary) != null) {
            return map.get(primary);
        }
        if (map.containsKey(alias) && map.get(alias) != null) {
            return map.get(alias);
        }
        return null;
    }

    /** Resolves and validates a relative asset path inside {@code repoRoot} via {@code toRealPath()}. */
    public static @Nullable Path resolveContainedAsset(
            Path repoRoot, @Nullable String rawPath, boolean requireLogoExt) throws IOException {
        return resolveContainedAsset(repoRoot, rawPath, requireLogoExt ? ALLOWED_LOGO_EXTS : null);
    }

    /** Resolves and validates a relative favicon asset path inside {@code repoRoot}. */
    public static @Nullable Path resolveContainedFavicon(Path repoRoot, @Nullable String rawPath) throws IOException {
        return resolveContainedAsset(repoRoot, rawPath, ALLOWED_FAVICON_EXTS);
    }

    private static @Nullable Path resolveContainedAsset(
            Path repoRoot, @Nullable String rawPath, @Nullable Set<String> allowedExts) throws IOException {
        String clean = sanitizeRelativeAssetPath(rawPath);
        if (clean == null) {
            return null;
        }
        Path realRoot = repoRoot.toAbsolutePath().normalize().toRealPath();
        Path candidate = realRoot.resolve(clean).normalize();
        if (!candidate.startsWith(realRoot)) {
            throw new SecurityException("Brand asset escapes repository root: " + clean);
        }
        if (!Files.exists(candidate)) {
            return null;
        }
        return verifyRealAssetFile(realRoot, candidate, clean, allowedExts);
    }

    private static @Nullable String sanitizeRelativeAssetPath(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return null;
        }
        String clean = rawPath.trim();
        if (clean.indexOf('\0') >= 0 || clean.contains("\\") || Path.of(clean).isAbsolute()) {
            throw new SecurityException("Rejected non-relative brand asset path: " + clean);
        }
        return clean;
    }

    private static Path verifyRealAssetFile(
            Path realRoot, Path candidate, String clean, @Nullable Set<String> allowedExts) throws IOException {
        Path realFile = candidate.toRealPath();
        if (!realFile.startsWith(realRoot) || !Files.isRegularFile(realFile)) {
            throw new SecurityException("Brand asset escapes repository root via symlink: " + clean);
        }
        if (allowedExts != null) {
            String ext = extensionOf(realFile);
            if (!allowedExts.contains(ext)) {
                throw new IllegalArgumentException("Unsupported brand asset extension: " + ext);
            }
        }
        return realFile;
    }

    /** Determines safe MIME type for a validated logo or favicon path. */
    public static @Nullable String detectLogoMimeType(@Nullable Path logo) {
        if (logo == null) {
            return null;
        }
        return switch (extensionOf(logo)) {
            case ".ico" -> "image/x-icon";
            case ".png" -> "image/png";
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".webp" -> "image/webp";
            case ".svg" -> "image/svg+xml";
            default -> "application/octet-stream";
        };
    }

    /** Serializes non-sensitive brand metadata for {@code /api/config}. */
    public Map<String, Object> toPublicMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("accentColor", accentColor);
        m.put("accentHoverColor", accentHoverColor);
        m.put("accentDarkColor", accentDarkColor);
        m.put("headerStartColor", headerStartColor);
        m.put("headerEndColor", headerEndColor);
        m.put("highlightColor", highlightColor);
        boolean hasLogo = logoPath != null && Files.isRegularFile(logoPath);
        boolean hasDarkLogo = darkLogoPath != null && Files.isRegularFile(darkLogoPath);
        boolean hasFavicon = faviconPath != null && Files.isRegularFile(faviconPath);
        m.put("hasLogo", hasLogo);
        m.put("logoUrl", hasLogo ? "/api/brand/logo" : null);
        m.put("hasDarkLogo", hasDarkLogo);
        m.put("darkLogoUrl", hasDarkLogo ? "/api/brand/logo?mode=dark" : null);
        m.put("hasFavicon", hasFavicon);
        m.put("faviconUrl", (hasFavicon || hasLogo) ? "/api/brand/favicon" : null);
        m.put("hasAllureCss", allureCssPath != null && Files.isRegularFile(allureCssPath));
        m.put("title", title);
        m.put("subtitle", subtitle);
        m.put("direction", direction != null ? direction : "ltr");
        m.put("defaultTheme", effectiveDefaultTheme());
        m.put("lockTheme", lockTheme);
        m.put("allowedThemes", effectiveAllowedThemes());
        m.put("darkHeaderStartColor", darkHeaderStartColor);
        m.put("darkHeaderEndColor", darkHeaderEndColor);
        m.put("heroEyebrow", heroEyebrow);
        m.put("heroTitle", heroTitle);
        m.put("heroSubtitle", heroSubtitle);
        m.put("allureLogoFilePattern", allureLogoFilePattern);
        List<Map<String, Object>> contrastWarnings = validateContrast().stream()
                .map(BrandPackContrastValidator.ContrastFinding::toMap)
                .toList();
        m.put("contrastWarnings", contrastWarnings);
        return m;
    }

    private static @Nullable String sanitizeText(@Nullable String raw, String fieldName, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0' || Character.isISOControl(c)) {
                throw new IllegalArgumentException("Control characters are not allowed in " + fieldName);
            }
        }
        if (trimmed.length() > maxLen) {
            throw new IllegalArgumentException(fieldName + " exceeds maximum length of " + maxLen);
        }
        return trimmed;
    }

    private static String extensionOf(Path p) {
        Path fn = p.getFileName();
        String name = fn == null ? "" : fn.toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot) : "";
    }
}
