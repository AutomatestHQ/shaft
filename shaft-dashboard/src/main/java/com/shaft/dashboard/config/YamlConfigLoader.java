package com.shaft.dashboard.config;

import com.shaft.dashboard.config.ShaftDashboardConfig.ExtendedMeta;
import com.shaft.dashboard.config.ShaftDashboardConfig.HookConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.MobileConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.OverviewDocConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.ParameterDef;
import com.shaft.dashboard.config.ShaftDashboardConfig.PresetConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.RunnerConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.SecretKeyConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.SecretsConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.ServiceConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.SessionFileConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.TargetOverrideConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.TaxonomyEntry;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardRunValidator;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Safe loader for optional {@code shaft-dashboard.yaml} using SnakeYAML {@link SafeConstructor}.
 */
public final class YamlConfigLoader {

    /** Canonical filename at repository root. */
    public static final String CONFIG_FILENAME = "shaft-dashboard.yaml";

    private static final Set<String> VALID_TAXONOMY_SOURCES = Set.of(
            "suite-dir", "suite-file", "tag-prefix", "feature-dir");
    private static final Set<String> VALID_PARAM_TYPES = Set.of("select", "boolean", "text");
    private static final Set<String> VALID_INJECT_MODES = Set.of(
            "systemProperty", "suiteParameter", "testParameter", "testFilter", "includeGroups", "excludeGroups");
    private static final Set<String> VALID_OVERVIEW_DOC_TYPES = Set.of("markdown-table", "issues-digest");
    private static final Pattern SAFE_GRADLE_TASK = Pattern.compile("^[A-Za-z0-9_.:-]+$");
    private static final Pattern SAFE_IOS_SCHEME = Pattern.compile("^[A-Za-z0-9_. -]+$");
    private static final List<String> ALLOWED_HOOK_OPTION_KEYS = List.of(
            "method", "urlProperty", "urlTemplate", "targetJsonFile",
            "activeField", "tokenField", "writeTargetField", "extractPath",
            "headersFromSecrets", "headersFromProperties", "bodyTemplate");

    private YamlConfigLoader() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Loads {@code <repoRoot>/shaft-dashboard.yaml} if present, or returns zero-config defaults,
     * applying optional JVM system property brand overrides.
     *
     * @param repoRoot target repository root
     * @return loaded configuration
     */
    public static ShaftDashboardConfig loadOrDefault(Path repoRoot) {
        return loadOrDefault(repoRoot, null);
    }

    /**
     * Loads {@code <repoRoot>/shaft-dashboard.yaml} if present, overlays an optional external
     * theme JSON file ({@code --theme-config}), and applies JVM system property brand overrides.
     *
     * @param repoRoot        target repository root
     * @param themeConfigPath optional external theme JSON config path
     * @return loaded configuration
     */
    public static ShaftDashboardConfig loadOrDefault(Path repoRoot, @Nullable Path themeConfigPath) {
        Path normalized = repoRoot.toAbsolutePath().normalize();
        ShaftDashboardConfig base = loadYamlOnly(normalized);
        List<String> extraWarnings = new ArrayList<>();
        BrandPack brand = base.brand();
        if (themeConfigPath != null) {
            try {
                brand = BrandPack.fromJsonFileOverlay(normalized, themeConfigPath, brand);
            } catch (IOException | RuntimeException e) {
                extraWarnings.add("Ignored invalid theme config: " + e.getMessage());
            }
        }
        try {
            brand = BrandPack.applySystemPropertyOverrides(normalized, brand, false, extraWarnings);
        } catch (IOException | RuntimeException e) {
            extraWarnings.add("Ignored invalid brand system property override: " + e.getMessage());
        }
        for (BrandPackContrastValidator.ContrastFinding finding : brand.validateContrast()) {
            extraWarnings.add(finding.message());
        }
        return (brand.equals(base.brand()) && extraWarnings.isEmpty())
                ? base
                : base.withBrand(brand, extraWarnings);
    }

    private static ShaftDashboardConfig loadYamlOnly(Path normalized) {
        Path yamlFile = normalized.resolve(CONFIG_FILENAME);
        if (!Files.isRegularFile(yamlFile) || Files.isSymbolicLink(yamlFile)) {
            return ShaftDashboardConfig.defaults(normalized);
        }
        try {
            String raw = Files.readString(yamlFile, StandardCharsets.UTF_8);
            return parseYaml(normalized, raw, false);
        } catch (IOException | RuntimeException e) {
            ShaftDashboardConfig def = ShaftDashboardConfig.defaults(normalized);
            return new ShaftDashboardConfig(
                    new ShaftDashboardConfig.ProjectMeta(
                            def.version(), true, def.projectName(), def.buildTool(),
                            def.frameworks(), def.platforms()),
                    def.brand(),
                    new ShaftDashboardConfig.ClassificationMeta(
                            def.taxonomy(), def.parameters(), def.customTagPatterns(),
                            def.customTagPatternStrings()),
                    def.hooks(),
                    List.of("Ignored invalid shaft-dashboard.yaml: " + e.getMessage()));
        }
    }

    /**
     * Strictly parses and validates a {@code shaft-dashboard.yaml} string, throwing on any
     * security or schema violation.
     *
     * @param repoRoot repository root for canonical asset containment
     * @param yamlText YAML text
     * @return validated config
     * @throws IOException if asset canonicalization fails
     */
    public static ShaftDashboardConfig parseStrict(Path repoRoot, String yamlText) throws IOException {
        return parseYaml(repoRoot.toAbsolutePath().normalize(), yamlText, true);
    }

    private static ShaftDashboardConfig parseYaml(Path repoRoot, String raw, boolean strict) throws IOException {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(50);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        Object loaded = yaml.load(raw);
        if (loaded == null) {
            return ShaftDashboardConfig.defaults(repoRoot);
        }
        if (!(loaded instanceof Map<?, ?> rawRoot)) {
            throw new IllegalArgumentException("shaft-dashboard.yaml root must be a YAML mapping");
        }
        Map<String, Object> root = DashboardJson.asObjectMap(rawRoot);
        List<String> warnings = new ArrayList<>();

        int version = DashboardJson.intVal(root.get("version"), 1);
        Map<String, Object> proj = DashboardJson.asObjectMap(root.get("project"));
        Path fn = repoRoot.getFileName();
        String defaultName = fn != null ? fn.toString() : "SHAFT Project";
        String projectName = DashboardJson.str(proj, "name", defaultName).trim();
        if (projectName.isEmpty()) {
            projectName = defaultName;
        }
        String buildTool = normalizeBuildTool(proj.get("buildTool"));
        List<String> frameworks = parseAutoOrList(proj.get("frameworks"));
        List<String> platforms = parseAutoOrList(proj.get("platforms"));
        List<String> siblingRepos = parseSiblingRepos(proj.get("siblingRepos"), warnings);

        BrandPack brand = parseBrand(repoRoot, DashboardJson.asObjectMap(root.get("brand")), strict, warnings);
        List<TaxonomyEntry> taxonomy = parseTaxonomy(repoRoot, root.get("taxonomy"), strict, warnings);
        List<ParameterDef> parameters = parseParameters(root.get("parameters"), strict, warnings);
        List<String> patternStrings = new ArrayList<>();
        List<Pattern> patterns = parsePatterns(
                DashboardJson.asObjectMap(root.get("classification")).get("customTagPatterns"),
                patternStrings, strict, warnings);
        List<HookConfig> hooks = parseHooks(root.get("hooks"), strict, warnings);
        MobileConfig mobile = parseMobile(repoRoot, root.get("mobile"), strict, warnings);
        List<ServiceConfig> services = parseServices(root.get("services"), strict, warnings);
        List<PresetConfig> presets = parsePresets(root.get("presets"), strict, warnings);
        List<OverviewDocConfig> overviewDocs = parseOverviewDocs(repoRoot, root.get("overview"), strict, warnings);
        SecretsConfig secrets = parseSecretsConfig(repoRoot, root.get("secrets"), strict, warnings);
        RunnerConfig runner = parseRunnerConfig(repoRoot, root.get("runner"), strict, warnings);
        Map<String, TargetOverrideConfig> targets = parseTargets(root.get("targets"), strict, warnings);

        return new ShaftDashboardConfig(
                new ShaftDashboardConfig.ProjectMeta(
                        version, true, projectName, buildTool, frameworks, platforms, siblingRepos),
                brand,
                new ShaftDashboardConfig.ClassificationMeta(
                        taxonomy, parameters, patterns, patternStrings),
                hooks,
                warnings,
                new ExtendedMeta(mobile, services, presets, overviewDocs, secrets, runner, targets));
    }

    private static String normalizeBuildTool(@Nullable Object raw) {
        if (raw == null) {
            return "auto";
        }
        String s = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        return ("maven".equals(s) || "gradle".equals(s)) ? s : "auto";
    }

    private static List<String> parseAutoOrList(@Nullable Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (raw instanceof String s && "auto".equalsIgnoreCase(s.trim())) {
            return List.of();
        }
        return DashboardJson.asStringList(raw);
    }

    private static List<String> parseSiblingRepos(@Nullable Object raw, List<String> warnings) {
        List<String> out = new ArrayList<>();
        for (String s : DashboardJson.asStringList(raw)) {
            if (DashboardRunValidator.SAFE_CLI_ARG.matcher(s).matches() && s.indexOf('\0') < 0) {
                out.add(s);
            } else {
                warnings.add("Skipped unsafe siblingRepo entry: " + s);
            }
        }
        return out;
    }

    private static BrandPack parseBrand(
            Path repoRoot, Map<String, Object> map, boolean strict, List<String> warnings) throws IOException {
        return BrandPack.parseFromMap(repoRoot, map, BrandPack.defaults(), strict, warnings);
    }

    private static List<TaxonomyEntry> parseTaxonomy(
            Path repoRoot, @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<TaxonomyEntry> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                continue;
            }
            Map<String, Object> row = DashboardJson.asObjectMap(m);
            String id = DashboardJson.str(row, "id", "").trim();
            String label = DashboardJson.str(row, "label", id).trim();
            String source = DashboardJson.str(row, "source", "suite-dir").trim().toLowerCase(Locale.ROOT);
            String path = DashboardJson.str(row, "path", "").trim();
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(id).matches() || !VALID_TAXONOMY_SOURCES.contains(source)) {
                if (strict) {
                    throw new IllegalArgumentException("Invalid taxonomy entry: " + id);
                }
                warnings.add("Skipped invalid taxonomy entry: " + id);
                continue;
            }
            if (("suite-dir".equals(source) || "suite-file".equals(source) || "feature-dir".equals(source))
                    && !isSafeRelativePath(repoRoot, path)) {
                if (strict) {
                    throw new SecurityException("Taxonomy path escapes repoRoot: " + path);
                }
                warnings.add("Skipped unsafe taxonomy path: " + path);
                continue;
            }
            out.add(new TaxonomyEntry(id, label.isEmpty() ? id : label, source, path));
        }
        return out;
    }

    private static List<ParameterDef> parseParameters(
            @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<ParameterDef> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                continue;
            }
            Map<String, Object> row = DashboardJson.asObjectMap(m);
            String key = DashboardJson.str(row, "key", "").trim();
            String label = DashboardJson.str(row, "label", key).trim();
            String type = DashboardJson.str(row, "type", "text").trim().toLowerCase(Locale.ROOT);
            String defVal = DashboardJson.str(row, "default", "").trim();
            String injectAs = DashboardJson.str(row, "injectAs", "systemProperty").trim();
            String propName = DashboardJson.str(row, "propertyName", key).trim();
            List<String> opts = DashboardJson.asStringList(row.get("options"));
            if (!isValidParameter(key, type, injectAs, propName, defVal, opts)) {
                if (strict) {
                    throw new IllegalArgumentException("Invalid parameter schema entry: " + key);
                }
                warnings.add("Skipped invalid parameter entry: " + key);
                continue;
            }
            out.add(new ParameterDef(key, label.isEmpty() ? key : label, type, opts, defVal, injectAs, propName));
        }
        return out;
    }

    private static boolean isValidParameter(
            String key, String type, String injectAs, String propName, String defVal, List<String> opts) {
        if (!DashboardRunValidator.SAFE_TOKEN.matcher(key).matches()
                || !DashboardRunValidator.SAFE_TOKEN.matcher(propName).matches()
                || !VALID_PARAM_TYPES.contains(type)
                || !VALID_INJECT_MODES.contains(injectAs)) {
            return false;
        }
        if (!defVal.isEmpty() && !DashboardRunValidator.SAFE_CLI_ARG.matcher(defVal).matches()) {
            return false;
        }
        for (String opt : opts) {
            if (!DashboardRunValidator.SAFE_CLI_ARG.matcher(opt).matches()) {
                return false;
            }
        }
        return true;
    }

    private static List<Pattern> parsePatterns(
            @Nullable Object raw, List<String> patternStrings, boolean strict, List<String> warnings) {
        List<String> list = DashboardJson.asStringList(raw);
        List<Pattern> out = new ArrayList<>();
        for (String pat : list) {
            if (out.size() >= 20 || pat.length() > 160) {
                continue;
            }
            try {
                out.add(Pattern.compile(pat));
                patternStrings.add(pat);
            } catch (PatternSyntaxException e) {
                if (strict) {
                    throw new IllegalArgumentException("Invalid classification pattern: " + pat, e);
                }
                warnings.add("Skipped invalid classification pattern: " + pat);
            }
        }
        return out;
    }

    private static List<HookConfig> parseHooks(
            @Nullable Object raw, boolean strict, List<String> warnings) {
        Object items = raw instanceof Map<?, ?> map ? map.get("preflight") : raw;
        if (!(items instanceof List<?> list)) {
            return List.of();
        }
        List<HookConfig> out = new ArrayList<>();
        for (Object item : list) {
            HookConfig hook = parseHookEntry(item, strict, warnings);
            if (hook != null) {
                out.add(hook);
            }
        }
        return out;
    }

    private static @Nullable HookConfig parseHookEntry(
            @Nullable Object item, boolean strict, List<String> warnings) {
        if (!(item instanceof Map<?, ?> m)) {
            return null;
        }
        Map<String, Object> row = DashboardJson.asObjectMap(m);
        String id = DashboardJson.str(row, "id", "").trim();
        String type = DashboardJson.str(row, "type", "").trim().toLowerCase(Locale.ROOT);
        String url = readOptionalTrimmed(row, "url");
        List<String> cmd = readHookCommand(row);
        int timeout = Math.max(1, Math.min(60, DashboardJson.intVal(row.get("timeoutSeconds"), 5)));
        String severity = DashboardJson.str(row, "severity", "warn").trim().toLowerCase(Locale.ROOT);
        if (!isValidHookEntry(id, type, cmd, strict, warnings)) {
            return null;
        }
        Map<String, String> opts = new LinkedHashMap<>();
        for (String optKey : ALLOWED_HOOK_OPTION_KEYS) {
            String v = readOptionalTrimmed(row, optKey);
            if (v != null && !v.isEmpty()) {
                opts.put(optKey, v);
            }
        }
        return new HookConfig(id, type, url, cmd, timeout, severity, opts);
    }

    private static @Nullable String readOptionalTrimmed(Map<String, Object> row, String key) {
        Object val = row.get(key);
        return val == null ? null : String.valueOf(val).trim();
    }

    private static List<String> readHookCommand(Map<String, Object> row) {
        Object rawCmd = row.containsKey("command") ? row.get("command") : row.get("argv");
        return DashboardJson.asStringList(rawCmd);
    }

    private static boolean isValidHookEntry(
            String id, String type, List<String> cmd, boolean strict, List<String> warnings) {
        if (!DashboardRunValidator.SAFE_TOKEN.matcher(id).matches() || type.isEmpty()) {
            recordHookError(strict, warnings, "Invalid hook entry: " + id, "Skipped invalid hook entry: " + id);
            return false;
        }
        if ("command".equals(type) && (cmd.isEmpty() || !DashboardRunValidator.areCliArgsSafe(cmd))) {
            recordHookError(strict, warnings, "Unsafe command hook argv: " + id, "Skipped unsafe command hook: " + id);
            return false;
        }
        return true;
    }

    private static void recordHookError(
            boolean strict, List<String> warnings, String strictMessage, String warningMessage) {
        if (strict) {
            throw new IllegalArgumentException(strictMessage);
        }
        warnings.add(warningMessage);
    }

    private static MobileConfig parseMobile(
            Path repoRoot, @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof Map<?, ?> m)) {
            return MobileConfig.empty();
        }
        Map<String, Object> map = DashboardJson.asObjectMap(m);
        List<String> androidAppPaths = parseRepoOrSiblingPaths(
                repoRoot, map.get("androidAppPaths"), "mobile.androidAppPaths", strict, warnings);
        String androidPackageId = parseOptionalToken(
                map.get("androidPackageId"), "mobile.androidPackageId", strict, warnings);
        List<String> forbiddenPackageIds = parseTokenList(
                map.get("forbiddenPackageIds"), "mobile.forbiddenPackageIds", strict, warnings);
        List<String> iosSimAppPaths = parseRepoOrSiblingPaths(
                repoRoot, map.get("iosSimAppPaths"), "mobile.iosSimAppPaths", strict, warnings);
        String iosBundleId = parseOptionalToken(
                map.get("iosBundleId"), "mobile.iosBundleId", strict, warnings);
        String iosDerivedDataPrefix = parseOptionalDerivedDataPath(
                map.get("iosDerivedDataPrefix"), strict, warnings);
        String iosWdaDerivedDataPath = parseOptionalDerivedDataPath(
                map.get("iosWdaDerivedDataPath"), strict, warnings);
        String iosBuildWorkspace = parseOptionalRepoOrSiblingPath(
                repoRoot, map.get("iosBuildWorkspace"), "mobile.iosBuildWorkspace", strict, warnings);
        List<String> iosBuildSchemes = parseIosSchemes(
                map.get("iosBuildSchemes"), strict, warnings);
        String androidBuildDir = parseOptionalRepoOrSiblingPath(
                repoRoot, map.get("androidBuildDir"), "mobile.androidBuildDir", strict, warnings);
        String androidBuildTask = parseOptionalGradleTask(
                map.get("androidBuildTask"), strict, warnings);
        return new MobileConfig(
                androidAppPaths, androidPackageId, forbiddenPackageIds,
                iosSimAppPaths, iosBundleId, iosDerivedDataPrefix, iosWdaDerivedDataPath,
                iosBuildWorkspace, iosBuildSchemes, androidBuildDir, androidBuildTask);
    }

    private static List<ServiceConfig> parseServices(
            @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<ServiceConfig> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                continue;
            }
            Map<String, Object> row = DashboardJson.asObjectMap(m);
            String id = DashboardJson.str(row, "id", "").trim();
            String label = sanitizeOptionalLabel(DashboardJson.str(row, "label", id), id);
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(id).matches()) {
                failOrWarnArg(strict, warnings, "Invalid service id: " + id);
                continue;
            }
            int tcpPort = parseOptionalPort(row.get("tcpPort"), "services." + id + ".tcpPort", strict, warnings);
            if (tcpPort < 0) {
                continue;
            }
            List<String> startCmd = DashboardJson.asStringList(row.get("startCommand"));
            if (!startCmd.isEmpty() && !DashboardRunValidator.areCliArgsSafe(startCmd)) {
                failOrWarnArg(strict, warnings, "Unsafe startCommand for service: " + id);
                continue;
            }
            List<String> stopCmd = DashboardJson.asStringList(row.get("stopCommand"));
            if (!stopCmd.isEmpty() && !DashboardRunValidator.areCliArgsSafe(stopCmd)) {
                failOrWarnArg(strict, warnings, "Unsafe stopCommand for service: " + id);
                continue;
            }
            out.add(new ServiceConfig(id, label, tcpPort, startCmd, stopCmd));
        }
        return out;
    }

    private static int parseOptionalPort(
            @Nullable Object raw, String field, boolean strict, List<String> warnings) {
        if (raw == null) {
            return 0;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return 0;
        }
        try {
            int port = raw instanceof Number n ? n.intValue() : Integer.parseInt(text);
            if (port < 1 || port > 65535) {
                failOrWarnArg(strict, warnings, "Invalid TCP port in " + field + " (expected 1..65535): " + port);
                return -1;
            }
            return port;
        } catch (NumberFormatException e) {
            failOrWarnArg(strict, warnings, "Invalid TCP port in " + field + ": " + text);
            return -1;
        }
    }

    private static List<PresetConfig> parsePresets(
            @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<PresetConfig> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                continue;
            }
            Map<String, Object> row = DashboardJson.asObjectMap(m);
            String id = DashboardJson.str(row, "id", "").trim();
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(id).matches()) {
                failOrWarnArg(strict, warnings, "Invalid preset id: " + id);
                continue;
            }
            String label = sanitizeOptionalLabel(DashboardJson.str(row, "label", id), id);
            String scope;
            String runType;
            try {
                scope = DashboardRunValidator.normalizeScope(DashboardJson.str(row, "scope", "all"));
                runType = DashboardRunValidator.normalizeRunType(DashboardJson.str(row, "runType", "immediate"));
            } catch (IllegalArgumentException e) {
                failOrWarnArg(strict, warnings, "Invalid preset '" + id + "': " + e.getMessage());
                continue;
            }
            String scopeId = DashboardJson.str(row, "scopeId", "").trim();
            if (!scopeId.isEmpty()
                    && (scopeId.contains("..") || !DashboardRunValidator.SAFE_CLI_ARG.matcher(scopeId).matches())) {
                failOrWarnArg(strict, warnings, "Unsafe preset scopeId in '" + id + "': " + scopeId);
                continue;
            }
            List<String> groups = parseTokenList(row.get("groups"), "presets." + id + ".groups", strict, warnings);
            Map<String, String> params = parseSafeStringMap(
                    row.get("parameters"), "presets." + id + ".parameters", strict, warnings);
            out.add(new PresetConfig(id, label, scope, scopeId, groups, runType, params));
        }
        return out;
    }

    private static List<OverviewDocConfig> parseOverviewDocs(
            Path repoRoot, @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof Map<?, ?> m)) {
            return List.of();
        }
        Object rawDocs = DashboardJson.asObjectMap(m).get("docs");
        if (!(rawDocs instanceof List<?> list)) {
            return List.of();
        }
        List<OverviewDocConfig> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> docMap)) {
                continue;
            }
            Map<String, Object> row = DashboardJson.asObjectMap(docMap);
            String id = DashboardJson.str(row, "id", "").trim();
            String title = sanitizeOptionalLabel(DashboardJson.str(row, "title", id), id);
            String path = DashboardJson.str(row, "path", "").trim();
            String type = DashboardJson.str(row, "type", "markdown-table").trim().toLowerCase(Locale.ROOT);
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(id).matches() || !VALID_OVERVIEW_DOC_TYPES.contains(type)) {
                failOrWarnArg(strict, warnings, "Invalid overview.docs entry: " + id);
                continue;
            }
            if (!isSafeRelativePath(repoRoot, path)) {
                failOrWarnSecurity(strict, warnings, "Overview doc path escapes repoRoot: " + path);
                continue;
            }
            int maxRows = parsePositiveInt(
                    row.get("maxRows"), ShaftDashboardConfig.DEFAULT_OVERVIEW_MAX_ROWS,
                    "overview.docs." + id + ".maxRows", strict, warnings);
            long maxBytes = parsePositiveLong(
                    row.get("maxBytes"), ShaftDashboardConfig.DEFAULT_OVERVIEW_MAX_BYTES,
                    "overview.docs." + id + ".maxBytes", strict, warnings);
            out.add(new OverviewDocConfig(id, title, path, type, maxRows, maxBytes));
        }
        return out;
    }

    private static int parsePositiveInt(
            @Nullable Object raw, int defaultVal, String field, boolean strict, List<String> warnings) {
        if (raw == null) {
            return defaultVal;
        }
        int parsed = DashboardJson.intVal(raw, -1);
        if (parsed <= 0) {
            failOrWarnArg(strict, warnings, "Invalid positive integer for " + field + ": " + raw);
            return defaultVal;
        }
        return parsed;
    }

    private static long parsePositiveLong(
            @Nullable Object raw, long defaultVal, String field, boolean strict, List<String> warnings) {
        if (raw == null) {
            return defaultVal;
        }
        long parsed = -1L;
        if (raw instanceof Number n) {
            parsed = n.longValue();
        } else {
            try {
                parsed = Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                parsed = -1L;
            }
        }
        if (parsed <= 0L) {
            failOrWarnArg(strict, warnings, "Invalid positive byte limit for " + field + ": " + raw);
            return defaultVal;
        }
        return parsed;
    }

    private static SecretsConfig parseSecretsConfig(
            Path repoRoot, @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof Map<?, ?> m)) {
            return SecretsConfig.empty();
        }
        Map<String, Object> map = DashboardJson.asObjectMap(m);
        List<SessionFileConfig> sessionFiles = parseSessionFiles(repoRoot, map.get("sessionFiles"), strict, warnings);
        List<SecretKeyConfig> keys = parseSecretKeys(map.get("keys"), strict, warnings);
        return new SecretsConfig(sessionFiles, keys);
    }

    private static List<SessionFileConfig> parseSessionFiles(
            Path repoRoot, @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof List<?> sfList)) {
            return List.of();
        }
        List<SessionFileConfig> sessionFiles = new ArrayList<>();
        for (Object item : sfList) {
            SessionFileConfig entry = parseSessionFileEntry(repoRoot, item, strict, warnings);
            if (entry != null) {
                sessionFiles.add(entry);
            }
        }
        return sessionFiles;
    }

    private static @Nullable SessionFileConfig parseSessionFileEntry(
            Path repoRoot, @Nullable Object item, boolean strict, List<String> warnings) {
        if (!(item instanceof Map<?, ?> sfMap)) {
            return null;
        }
        Map<String, Object> row = DashboardJson.asObjectMap(sfMap);
        String path = DashboardJson.str(row, "path", "").trim();
        String field = DashboardJson.str(row, "field", "token").trim();
        if (!isSafeRelativePath(repoRoot, path)) {
            failOrWarnSecurity(strict, warnings, "secrets.sessionFiles path escapes repoRoot: " + path);
            return null;
        }
        if (!path.toLowerCase(Locale.ROOT).endsWith(".json")) {
            failOrWarnArg(strict, warnings, "secrets.sessionFiles path must end with .json: " + path);
            return null;
        }
        if (!DashboardRunValidator.SAFE_TOKEN.matcher(field).matches()) {
            failOrWarnArg(strict, warnings, "Invalid secrets.sessionFiles field: " + field);
            return null;
        }
        String label = sanitizeOptionalLabel(DashboardJson.str(row, "label", path), path);
        return new SessionFileConfig(path, label, field);
    }

    private static List<SecretKeyConfig> parseSecretKeys(
            @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof List<?> keyList)) {
            return List.of();
        }
        List<SecretKeyConfig> keys = new ArrayList<>();
        for (Object item : keyList) {
            if (!(item instanceof Map<?, ?> kMap)) {
                continue;
            }
            Map<String, Object> row = DashboardJson.asObjectMap(kMap);
            String key = DashboardJson.str(row, "key", "").trim();
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(key).matches()) {
                failOrWarnArg(strict, warnings, "Invalid secrets.keys entry: " + key);
                continue;
            }
            String category = sanitizeOptionalLabel(DashboardJson.str(row, "category", "general"), "general");
            String label = sanitizeOptionalLabel(DashboardJson.str(row, "label", key), key);
            keys.add(new SecretKeyConfig(key, category, label));
        }
        return keys;
    }

    private static RunnerConfig parseRunnerConfig(
            Path repoRoot, @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof Map<?, ?> m)) {
            return RunnerConfig.empty();
        }
        Map<String, Object> map = DashboardJson.asObjectMap(m);
        List<String> restorePaths = new ArrayList<>();
        for (String p : DashboardJson.asStringList(map.get("postRunRestorePaths"))) {
            String trimmed = p.trim();
            if (!isSafeRelativePath(repoRoot, trimmed)) {
                failOrWarnSecurity(strict, warnings, "runner.postRunRestorePaths escapes repoRoot: " + trimmed);
                continue;
            }
            restorePaths.add(trimmed);
        }
        return new RunnerConfig(restorePaths);
    }

    private static Map<String, TargetOverrideConfig> parseTargets(
            @Nullable Object raw, boolean strict, List<String> warnings) {
        if (!(raw instanceof Map<?, ?> m)) {
            return Map.of();
        }
        Map<String, Object> map = DashboardJson.asObjectMap(m);
        Map<String, TargetOverrideConfig> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String targetId = entry.getKey().trim();
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(targetId).matches()) {
                failOrWarnArg(strict, warnings, "Invalid target id: " + targetId);
                continue;
            }
            if (!(entry.getValue() instanceof Map<?, ?> valMap)) {
                continue;
            }
            Map<String, Object> row = DashboardJson.asObjectMap(valMap);
            String mavenProfile = parseOptionalToken(
                    row.get("mavenProfile"), "targets." + targetId + ".mavenProfile", strict, warnings);
            Map<String, String> sysProps = parseSafeStringMap(
                    row.get("systemProperties"), "targets." + targetId + ".systemProperties", strict, warnings);
            out.put(targetId, new TargetOverrideConfig(mavenProfile, sysProps));
        }
        return out;
    }

    private static List<String> parseRepoOrSiblingPaths(
            Path repoRoot, @Nullable Object raw, String field, boolean strict, List<String> warnings) {
        List<String> out = new ArrayList<>();
        for (String p : DashboardJson.asStringList(raw)) {
            String trimmed = p.trim();
            if (!isSafeRepoOrSiblingPath(repoRoot, trimmed)) {
                failOrWarnSecurity(strict, warnings, "Unsafe path in " + field + ": " + trimmed);
                continue;
            }
            out.add(trimmed);
        }
        return out;
    }

    private static String parseOptionalRepoOrSiblingPath(
            Path repoRoot, @Nullable Object raw, String field, boolean strict, List<String> warnings) {
        if (raw == null) {
            return "";
        }
        String trimmed = String.valueOf(raw).trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (!isSafeRepoOrSiblingPath(repoRoot, trimmed)) {
            failOrWarnSecurity(strict, warnings, "Unsafe path in " + field + ": " + trimmed);
            return "";
        }
        return trimmed;
    }

    private static String parseOptionalToken(
            @Nullable Object raw, String field, boolean strict, List<String> warnings) {
        if (raw == null) {
            return "";
        }
        String trimmed = String.valueOf(raw).trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (!DashboardRunValidator.SAFE_TOKEN.matcher(trimmed).matches()) {
            failOrWarnArg(strict, warnings, "Invalid token in " + field + ": " + trimmed);
            return "";
        }
        return trimmed;
    }

    private static List<String> parseTokenList(
            @Nullable Object raw, String field, boolean strict, List<String> warnings) {
        List<String> out = new ArrayList<>();
        for (String tok : DashboardJson.asStringList(raw)) {
            String trimmed = tok.trim();
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(trimmed).matches()) {
                failOrWarnArg(strict, warnings, "Invalid token in " + field + ": " + trimmed);
                continue;
            }
            out.add(trimmed);
        }
        return out;
    }

    private static List<String> parseIosSchemes(
            @Nullable Object raw, boolean strict, List<String> warnings) {
        List<String> out = new ArrayList<>();
        for (String scheme : DashboardJson.asStringList(raw)) {
            String trimmed = scheme.trim();
            if (trimmed.isEmpty() || trimmed.contains("..") || !SAFE_IOS_SCHEME.matcher(trimmed).matches()) {
                failOrWarnArg(strict, warnings, "Invalid mobile.iosBuildSchemes entry: " + trimmed);
                continue;
            }
            out.add(trimmed);
        }
        return out;
    }

    private static String parseOptionalGradleTask(
            @Nullable Object raw, boolean strict, List<String> warnings) {
        if (raw == null) {
            return "";
        }
        String trimmed = String.valueOf(raw).trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.contains("..") || !SAFE_GRADLE_TASK.matcher(trimmed).matches()) {
            failOrWarnArg(strict, warnings, "Invalid mobile.androidBuildTask: " + trimmed);
            return "";
        }
        return trimmed;
    }

    private static Map<String, String> parseSafeStringMap(
            @Nullable Object raw, String field, boolean strict, List<String> warnings) {
        if (!(raw instanceof Map<?, ?> m)) {
            return Map.of();
        }
        Map<String, Object> map = DashboardJson.asObjectMap(m);
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String key = entry.getKey().trim();
            String val = entry.getValue() == null ? "" : String.valueOf(entry.getValue()).trim();
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(key).matches()) {
                failOrWarnArg(strict, warnings, "Invalid key in " + field + ": " + key);
                continue;
            }
            if (!val.isEmpty() && !DashboardRunValidator.SAFE_CLI_ARG.matcher(val).matches()) {
                failOrWarnArg(strict, warnings, "Unsafe value in " + field + "." + key);
                continue;
            }
            out.put(key, val);
        }
        return out;
    }

    private static String sanitizeOptionalLabel(String raw, String fallback) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    private static void failOrWarnArg(boolean strict, List<String> warnings, String message) {
        if (strict) {
            throw new IllegalArgumentException(message);
        }
        warnings.add(message);
    }

    private static void failOrWarnSecurity(boolean strict, List<String> warnings, String message) {
        if (strict) {
            throw new SecurityException(message);
        }
        warnings.add(message);
    }

    private static boolean isSafeRelativePath(Path repoRoot, String relPath) {
        if (relPath.isBlank() || relPath.contains("..") || relPath.contains("\\") || relPath.indexOf('\0') >= 0) {
            return false;
        }
        for (int i = 0; i < relPath.length(); i++) {
            if (Character.isISOControl(relPath.charAt(i))) {
                return false;
            }
        }
        Path p = Path.of(relPath);
        if (p.isAbsolute()) {
            return false;
        }
        Path resolved = repoRoot.resolve(p).normalize();
        return resolved.startsWith(repoRoot);
    }

    private static String parseOptionalDerivedDataPath(
            @Nullable Object raw, boolean strict, List<String> warnings) {
        if (raw == null) {
            return "";
        }
        String val = String.valueOf(raw).trim();
        if (val.isEmpty()) {
            return "";
        }
        String withoutHome = val.startsWith("~/") ? val.substring(2) : val;
        if (val.contains("..") || val.contains("\\") || val.indexOf('\0') >= 0
                || !DashboardRunValidator.SAFE_CLI_ARG.matcher(withoutHome).matches()) {
            failOrWarnArg(strict, warnings, "Invalid mobile.iosDerivedDataPrefix: " + val);
            return "";
        }
        return val;
    }

    /**
     * Resolves an existing repo-contained or immediate-sibling path ({@code ../<sibling>/...}),
     * canonicalizing via {@code toRealPath()} to prevent symlink-ancestor escapes.
     */
    public static @Nullable Path resolveCanonicalRepoOrSiblingPath(Path repoRoot, @Nullable String rawPath) {
        if (rawPath == null || !isSafeRepoOrSiblingPath(repoRoot, rawPath.trim())) {
            return null;
        }
        String clean = rawPath.trim();
        try {
            Path realRoot = repoRoot.toAbsolutePath().normalize().toRealPath();
            Path boundary = clean.startsWith("../") ? realRoot.getParent() : realRoot;
            if (boundary == null) {
                return null;
            }
            Path candidate = realRoot.resolve(clean).normalize();
            if (!Files.exists(candidate) || Files.isSymbolicLink(candidate)) {
                return null;
            }
            Path realTarget = candidate.toRealPath();
            if (!realTarget.startsWith(boundary) || realTarget.equals(boundary)) {
                return null;
            }
            return realTarget;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Validates either a repo-contained relative path or an immediate sibling path ({@code ../<sibling>/...})
     * staying within {@code repoRoot.getParent()}, rejecting absolute paths, backslashes, NUL bytes,
     * multi-level parent traversal, and shell metacharacters.
     */
    public static boolean isSafeRepoOrSiblingPath(Path repoRoot, String rawPath) {
        if (rawPath == null || !hasValidPathSyntax(rawPath)) {
            return false;
        }
        Path p = Path.of(rawPath);
        if (p.isAbsolute()) {
            return false;
        }
        if (!rawPath.contains("..")) {
            return repoRoot.resolve(p).normalize().startsWith(repoRoot);
        }
        return isSafeImmediateSiblingPath(repoRoot, rawPath, p);
    }

    private static boolean hasValidPathSyntax(String rawPath) {
        return !rawPath.isBlank()
                && !rawPath.contains("\\")
                && rawPath.indexOf('\0') < 0
                && DashboardRunValidator.SAFE_CLI_ARG.matcher(rawPath).matches();
    }

    private static boolean isSafeImmediateSiblingPath(Path repoRoot, String rawPath, Path parsedPath) {
        if (!rawPath.startsWith("../")) {
            return false;
        }
        String remainder = rawPath.substring(3);
        if (remainder.isBlank() || remainder.contains("..") || remainder.startsWith("/")) {
            return false;
        }
        Path parent = repoRoot.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            return false;
        }
        Path resolved = repoRoot.resolve(parsedPath).normalize();
        return resolved.startsWith(parent) && !resolved.equals(parent);
    }
}
