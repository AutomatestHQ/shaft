package com.shaft.dashboard.config;

import com.shaft.dashboard.internal.DashboardRunValidator;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable configuration loaded from optional {@code shaft-dashboard.yaml} or zero-config defaults.
 */
public final class ShaftDashboardConfig {

    /** Custom taxonomy scope definition. */
    public record TaxonomyEntry(String id, String label, String source, String path) {}

    /** Parameterized execution input schema entry. */
    public record ParameterDef(
            String key,
            String label,
            String type,
            List<String> options,
            String defaultValue,
            String injectAs,
            String propertyName) {

        /** Copies {@code options} defensively. */
        public ParameterDef {
            options = options == null ? List.of() : List.copyOf(options);
        }
    }

    /** Configured preflight hook definition from YAML. */
    public record HookConfig(
            String id,
            String type,
            @Nullable String url,
            List<String> command,
            int timeoutSeconds,
            String severity,
            Map<String, String> options) {

        /** Backward-compatible 6-arg constructor for programmatic callers. */
        public HookConfig(
                String id,
                String type,
                @Nullable String url,
                List<String> command,
                int timeoutSeconds,
                String severity) {
            this(id, type, url, command, timeoutSeconds, severity, Map.of());
        }

        /** Copies {@code command} and {@code options} defensively. */
        public HookConfig {
            command = command == null ? List.of() : List.copyOf(command);
            options = options == null ? Map.of() : Map.copyOf(options);
        }
    }

    /** Declarative mobile app discovery and local build configuration. */
    public record MobileConfig(
            List<String> androidAppPaths,
            String androidPackageId,
            List<String> forbiddenPackageIds,
            List<String> iosSimAppPaths,
            String iosBundleId,
            String iosDerivedDataPrefix,
            String iosWdaDerivedDataPath,
            String iosBuildWorkspace,
            List<String> iosBuildSchemes,
            String androidBuildDir,
            String androidBuildTask) {

        /** Backward-compatible 10-arg constructor leaving {@code iosWdaDerivedDataPath} empty. */
        public MobileConfig(
                List<String> androidAppPaths,
                String androidPackageId,
                List<String> forbiddenPackageIds,
                List<String> iosSimAppPaths,
                String iosBundleId,
                String iosDerivedDataPrefix,
                String iosBuildWorkspace,
                List<String> iosBuildSchemes,
                String androidBuildDir,
                String androidBuildTask) {
            this(androidAppPaths, androidPackageId, forbiddenPackageIds,
                    iosSimAppPaths, iosBundleId, iosDerivedDataPrefix, "",
                    iosBuildWorkspace, iosBuildSchemes, androidBuildDir, androidBuildTask);
        }

        /** Defensively copies lists and normalizes nullable strings. */
        public MobileConfig {
            androidAppPaths = androidAppPaths == null ? List.of() : List.copyOf(androidAppPaths);
            androidPackageId = androidPackageId == null ? "" : androidPackageId;
            forbiddenPackageIds = forbiddenPackageIds == null ? List.of() : List.copyOf(forbiddenPackageIds);
            iosSimAppPaths = iosSimAppPaths == null ? List.of() : List.copyOf(iosSimAppPaths);
            iosBundleId = iosBundleId == null ? "" : iosBundleId;
            iosDerivedDataPrefix = iosDerivedDataPrefix == null ? "" : iosDerivedDataPrefix;
            iosWdaDerivedDataPath = iosWdaDerivedDataPath == null ? "" : iosWdaDerivedDataPath;
            iosBuildWorkspace = iosBuildWorkspace == null ? "" : iosBuildWorkspace;
            iosBuildSchemes = iosBuildSchemes == null ? List.of() : List.copyOf(iosBuildSchemes);
            androidBuildDir = androidBuildDir == null ? "" : androidBuildDir;
            androidBuildTask = androidBuildTask == null ? "" : androidBuildTask;
        }

        /** Returns an empty zero-config {@link MobileConfig}. */
        public static MobileConfig empty() {
            return new MobileConfig(List.of(), "", List.of(), List.of(), "", "", "", "", List.of(), "", "");
        }
    }

    /** Declarative local service entry monitored on loopback TCP and controlled via allowlisted commands. */
    public record ServiceConfig(
            String id,
            String label,
            int tcpPort,
            List<String> startCommand,
            List<String> stopCommand) {

        /** Defensively copies command lists and normalizes nullable strings. */
        public ServiceConfig {
            id = id == null ? "" : id;
            label = label == null ? "" : label;
            startCommand = startCommand == null ? List.of() : List.copyOf(startCommand);
            stopCommand = stopCommand == null ? List.of() : List.copyOf(stopCommand);
        }
    }

    /** Declarative one-click run preset definition. */
    public record PresetConfig(
            String id,
            String label,
            String scope,
            String scopeId,
            List<String> groups,
            String runType,
            Map<String, String> parameters) {

        /** Defensively copies {@code groups} and {@code parameters}. */
        public PresetConfig {
            id = id == null ? "" : id;
            label = label == null ? "" : label;
            scope = scope == null ? "" : scope;
            scopeId = scopeId == null ? "" : scopeId;
            groups = groups == null ? List.of() : List.copyOf(groups);
            runType = runType == null ? "" : runType;
            parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        }
    }

    /** Default maximum parsed rows/items streamed per overview documentation panel. */
    public static final int DEFAULT_OVERVIEW_MAX_ROWS = 500;
    /** Default maximum UTF-8 bytes streamed per overview documentation panel (1 MiB). */
    public static final long DEFAULT_OVERVIEW_MAX_BYTES = 1024L * 1024L;

    /** Declarative overview documentation card sourced from a repo-contained markdown file. */
    public record OverviewDocConfig(
            String id, String title, String path, String type, int maxRows, long maxBytes) {

        /** Backward-compatible 4-arg constructor using default row and byte budgets. */
        public OverviewDocConfig(String id, String title, String path, String type) {
            this(id, title, path, type, DEFAULT_OVERVIEW_MAX_ROWS, DEFAULT_OVERVIEW_MAX_BYTES);
        }

        /** Normalizes nullable strings and non-positive row/byte budgets. */
        public OverviewDocConfig {
            id = id == null ? "" : id;
            title = title == null ? "" : title;
            path = path == null ? "" : path;
            type = type == null ? "markdown-table" : type;
            maxRows = maxRows <= 0 ? DEFAULT_OVERVIEW_MAX_ROWS : maxRows;
            maxBytes = maxBytes <= 0L ? DEFAULT_OVERVIEW_MAX_BYTES : maxBytes;
        }
    }

    /** Declarative session JSON file entry tracked by {@code SecretsStore}. */
    public record SessionFileConfig(String path, String label, String field) {

        /** Normalizes nullable strings. */
        public SessionFileConfig {
            path = path == null ? "" : path;
            label = label == null ? "" : label;
            field = field == null || field.isBlank() ? "token" : field;
        }
    }

    /** Declarative secret key metadata entry (never stores values). */
    public record SecretKeyConfig(String key, String category, String label) {

        /** Normalizes nullable strings. */
        public SecretKeyConfig {
            key = key == null ? "" : key;
            category = category == null ? "" : category;
            label = label == null ? "" : label;
        }
    }

    /** Declarative secrets schema overlay combining session files and key metadata. */
    public record SecretsConfig(List<SessionFileConfig> sessionFiles, List<SecretKeyConfig> keys) {

        /** Defensively copies {@code sessionFiles} and {@code keys}. */
        public SecretsConfig {
            sessionFiles = sessionFiles == null ? List.of() : List.copyOf(sessionFiles);
            keys = keys == null ? List.of() : List.copyOf(keys);
        }

        /** Returns an empty {@link SecretsConfig}. */
        public static SecretsConfig empty() {
            return new SecretsConfig(List.of(), List.of());
        }
    }

    /** Declarative test runner behavior options. */
    public record RunnerConfig(List<String> postRunRestorePaths) {

        /** Defensively copies {@code postRunRestorePaths}. */
        public RunnerConfig {
            postRunRestorePaths = postRunRestorePaths == null ? List.of() : List.copyOf(postRunRestorePaths);
        }

        /** Returns an empty {@link RunnerConfig}. */
        public static RunnerConfig empty() {
            return new RunnerConfig(List.of());
        }
    }

    /** Declarative target override defining optional Maven profile and system properties. */
    public record TargetOverrideConfig(String mavenProfile, Map<String, String> systemProperties) {

        /** Defensively copies {@code systemProperties}. */
        public TargetOverrideConfig {
            mavenProfile = mavenProfile == null ? "" : mavenProfile;
            systemProperties = systemProperties == null ? Map.of() : Map.copyOf(systemProperties);
        }
    }

    record ExtendedMeta(
            MobileConfig mobile,
            List<ServiceConfig> services,
            List<PresetConfig> presets,
            List<OverviewDocConfig> overviewDocs,
            SecretsConfig secrets,
            RunnerConfig runner,
            Map<String, TargetOverrideConfig> targets) {

        static ExtendedMeta empty() {
            return new ExtendedMeta(
                    MobileConfig.empty(),
                    List.of(),
                    List.of(),
                    List.of(),
                    SecretsConfig.empty(),
                    RunnerConfig.empty(),
                    Map.of());
        }
    }

    record ProjectMeta(
            int version,
            boolean presentOnDisk,
            String projectName,
            String buildTool,
            List<String> frameworks,
            List<String> platforms,
            List<String> siblingRepos) {

        ProjectMeta(
                int version,
                boolean presentOnDisk,
                String projectName,
                String buildTool,
                List<String> frameworks,
                List<String> platforms) {
            this(version, presentOnDisk, projectName, buildTool, frameworks, platforms, List.of());
        }
    }

    record ClassificationMeta(
            List<TaxonomyEntry> taxonomy,
            List<ParameterDef> parameters,
            List<Pattern> customTagPatterns,
            List<String> customTagPatternStrings) {}

    private final int version;
    private final boolean presentOnDisk;
    private final String projectName;
    private final String buildTool;
    private final List<String> frameworks;
    private final List<String> platforms;
    private final List<String> siblingRepos;
    private final BrandPack brand;
    private final List<TaxonomyEntry> taxonomy;
    private final List<ParameterDef> parameters;
    private final List<Pattern> customTagPatterns;
    private final List<String> customTagPatternStrings;
    private final List<HookConfig> hooks;
    private final List<String> configWarnings;
    private final MobileConfig mobile;
    private final List<ServiceConfig> services;
    private final List<PresetConfig> presets;
    private final List<OverviewDocConfig> overviewDocs;
    private final SecretsConfig secrets;
    private final RunnerConfig runner;
    private final Map<String, TargetOverrideConfig> targets;

    ShaftDashboardConfig(
            ProjectMeta project,
            BrandPack brand,
            ClassificationMeta classification,
            List<HookConfig> hooks,
            List<String> configWarnings) {
        this(project, brand, classification, hooks, configWarnings, ExtendedMeta.empty());
    }

    ShaftDashboardConfig(
            ProjectMeta project,
            BrandPack brand,
            ClassificationMeta classification,
            List<HookConfig> hooks,
            List<String> configWarnings,
            ExtendedMeta extended) {
        this.version = project.version();
        this.presentOnDisk = project.presentOnDisk();
        this.projectName = project.projectName();
        this.buildTool = project.buildTool();
        this.frameworks = List.copyOf(project.frameworks());
        this.platforms = List.copyOf(project.platforms());
        this.siblingRepos = List.copyOf(project.siblingRepos());
        this.brand = brand;
        this.taxonomy = List.copyOf(classification.taxonomy());
        this.parameters = List.copyOf(classification.parameters());
        this.customTagPatterns = List.copyOf(classification.customTagPatterns());
        this.customTagPatternStrings = List.copyOf(classification.customTagPatternStrings());
        this.hooks = List.copyOf(hooks);
        this.configWarnings = List.copyOf(configWarnings);
        ExtendedMeta ext = orDefault(extended, ExtendedMeta.empty());
        this.mobile = orDefault(ext.mobile(), MobileConfig.empty());
        this.services = copyOrEmpty(ext.services());
        this.presets = copyOrEmpty(ext.presets());
        this.overviewDocs = copyOrEmpty(ext.overviewDocs());
        this.secrets = orDefault(ext.secrets(), SecretsConfig.empty());
        this.runner = orDefault(ext.runner(), RunnerConfig.empty());
        this.targets = copyOrEmpty(ext.targets());
    }

    private static <T> T orDefault(@Nullable T value, T fallback) {
        return value != null ? value : fallback;
    }

    private static <T> List<T> copyOrEmpty(@Nullable List<T> list) {
        return list == null ? List.of() : List.copyOf(list);
    }

    private static <K, V> Map<K, V> copyOrEmpty(@Nullable Map<K, V> map) {
        return map == null ? Map.of() : Map.copyOf(map);
    }

    /** Creates zero-config defaults rooted at {@code repoRoot}. */
    public static ShaftDashboardConfig defaults(Path repoRoot) {
        Path fn = repoRoot.toAbsolutePath().normalize().getFileName();
        String fallbackName = fn != null ? fn.toString() : "SHAFT Project";
        return new ShaftDashboardConfig(
                new ProjectMeta(1, false, fallbackName, "auto", List.of(), List.of()),
                BrandPack.defaults(),
                new ClassificationMeta(List.of(), List.of(), List.of(), List.of()),
                List.of(),
                List.of());
    }

    /** Returns the configuration schema version. */
    public int version() {
        return version;
    }

    /** Returns {@code true} when {@code shaft-dashboard.yaml} was found on disk. */
    public boolean presentOnDisk() {
        return presentOnDisk;
    }

    /** Returns the configured or inferred project display name. */
    public String projectName() {
        return projectName;
    }

    /** Returns the configured build tool ({@code auto}, {@code maven}, or {@code gradle}). */
    public String buildTool() {
        return buildTool;
    }

    /** Returns the configured test frameworks, or empty for auto-detection. */
    public List<String> frameworks() {
        return frameworks;
    }

    /** Returns the configured target platforms, or empty for auto-detection. */
    public List<String> platforms() {
        return platforms;
    }

    /** Returns optional repo-relative or sibling repo paths for branch discovery. */
    public List<String> siblingRepos() {
        return siblingRepos;
    }

    /** Returns the sanitized {@link BrandPack} styling configuration. */
    public BrandPack brand() {
        return brand;
    }

    /** Returns a copy of this configuration with an updated {@link BrandPack} and optional extra warnings. */
    public ShaftDashboardConfig withBrand(BrandPack updatedBrand, List<String> extraWarnings) {
        ArrayList<String> mergedWarnings = new ArrayList<>(this.configWarnings);
        if (extraWarnings != null && !extraWarnings.isEmpty()) {
            mergedWarnings.addAll(extraWarnings);
        }
        return new ShaftDashboardConfig(
                new ProjectMeta(version, presentOnDisk, projectName, buildTool, frameworks, platforms, siblingRepos),
                updatedBrand,
                new ClassificationMeta(taxonomy, parameters, customTagPatterns, customTagPatternStrings),
                hooks,
                mergedWarnings,
                new ExtendedMeta(mobile, services, presets, overviewDocs, secrets, runner, targets));
    }

    /** Returns declared custom taxonomy scope entries. */
    public List<TaxonomyEntry> taxonomy() {
        return taxonomy;
    }

    /** Returns declared parameterized execution input definitions. */
    public List<ParameterDef> parameters() {
        return parameters;
    }

    /** Returns compiled custom classification tag patterns. */
    public List<Pattern> customTagPatterns() {
        return customTagPatterns;
    }

    /** Returns raw custom classification tag pattern strings. */
    public List<String> customTagPatternStrings() {
        return customTagPatternStrings;
    }

    /** Returns configured YAML preflight hook definitions. */
    public List<HookConfig> hooks() {
        return hooks;
    }

    /** Returns non-fatal warnings collected while loading configuration. */
    public List<String> configWarnings() {
        return configWarnings;
    }

    /** Returns declarative mobile discovery and build configuration. */
    public MobileConfig mobile() {
        return mobile;
    }

    /** Returns declared local managed services. */
    public List<ServiceConfig> services() {
        return services;
    }

    /** Returns declared one-click run presets. */
    public List<PresetConfig> presets() {
        return presets;
    }

    /** Returns declared overview markdown documentation entries. */
    public List<OverviewDocConfig> overviewDocs() {
        return overviewDocs;
    }

    /** Returns declared secrets schema overlay (session files and secret key metadata). */
    public SecretsConfig secrets() {
        return secrets;
    }

    /** Returns declared runner options. */
    public RunnerConfig runner() {
        return runner;
    }

    /** Returns declared target execution overrides keyed by target ID. */
    public Map<String, TargetOverrideConfig> targets() {
        return targets;
    }

    /** Validates and builds CLI {@code -Dprop=val} arguments from declared {@code parameters}. */
    public Map<String, String> resolveParameterSystemProperties(@Nullable Map<String, Object> suppliedValues) {
        return resolveMappedParameters("systemProperty", suppliedValues);
    }

    /** Validates and builds TestNG suite parameter map from declared {@code parameters}. */
    public Map<String, String> resolveSuiteParameters(@Nullable Map<String, Object> suppliedValues) {
        return resolveMappedParameters("suiteParameter", suppliedValues);
    }

    /** Validates and builds test parameter map from declared {@code parameters} ({@code injectAs: testParameter}). */
    public Map<String, String> resolveTestParameters(@Nullable Map<String, Object> suppliedValues) {
        return resolveMappedParameters("testParameter", suppliedValues);
    }

    /** Validates and builds test filter map from declared {@code parameters} ({@code injectAs: testFilter}). */
    public Map<String, String> resolveTestFilters(@Nullable Map<String, Object> suppliedValues) {
        return resolveMappedParameters("testFilter", suppliedValues);
    }

    /** Validates and builds included group tokens from declared {@code parameters} ({@code injectAs: includeGroups}). */
    public List<String> resolveIncludeGroups(@Nullable Map<String, Object> suppliedValues) {
        return resolveGroupTokens("includeGroups", suppliedValues);
    }

    /** Validates and builds excluded group tokens from declared {@code parameters} ({@code injectAs: excludeGroups}). */
    public List<String> resolveExcludeGroups(@Nullable Map<String, Object> suppliedValues) {
        return resolveGroupTokens("excludeGroups", suppliedValues);
    }

    private Map<String, String> resolveMappedParameters(
            String injectMode, @Nullable Map<String, Object> suppliedValues) {
        Map<String, Object> supplied = suppliedValues != null ? suppliedValues : Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        for (ParameterDef def : parameters) {
            if (!injectMode.equals(def.injectAs())) {
                continue;
            }
            String val = resolveParamValue(def, supplied);
            if (!val.isEmpty()) {
                out.put(def.propertyName(), val);
            }
        }
        return out;
    }

    private List<String> resolveGroupTokens(String injectMode, @Nullable Map<String, Object> suppliedValues) {
        Map<String, Object> supplied = suppliedValues != null ? suppliedValues : Map.of();
        Set<String> tokens = new LinkedHashSet<>();
        for (ParameterDef def : parameters) {
            if (!injectMode.equals(def.injectAs())) {
                continue;
            }
            String val = resolveParamValue(def, supplied);
            if (val.isEmpty()) {
                continue;
            }
            for (String part : val.split(",", -1)) {
                String tok = part.trim();
                if (tok.isEmpty()) {
                    continue;
                }
                if (!DashboardRunValidator.SAFE_TOKEN.matcher(tok).matches()) {
                    throw new IllegalArgumentException(
                            "Rejected unsafe group token for '" + def.key() + "': " + tok);
                }
                tokens.add(tok);
            }
        }
        return List.copyOf(tokens);
    }

    private static String resolveParamValue(ParameterDef def, Map<String, Object> supplied) {
        Object raw = supplied.get(def.key());
        String val = raw == null ? def.defaultValue() : String.valueOf(raw).trim();
        if (val.isEmpty()) {
            return "";
        }
        if ("select".equals(def.type()) && !def.options().isEmpty() && !def.options().contains(val)) {
            throw new IllegalArgumentException(
                    "Invalid value for parameter '" + def.key() + "': " + val);
        }
        if (!DashboardRunValidator.SAFE_CLI_ARG.matcher(val).matches()) {
            throw new IllegalArgumentException(
                    "Rejected unsafe parameter value for '" + def.key() + "'");
        }
        return val;
    }

    /** Returns sanitized non-secret metadata for {@code GET /api/config}. */
    public Map<String, Object> toPublicConfigMap() {
        Map<String, Object> project = new LinkedHashMap<>();
        project.put("name", projectName);
        project.put("buildTool", buildTool);
        project.put("frameworks", frameworks);
        project.put("platforms", platforms);
        project.put("siblingRepos", siblingRepos);

        List<Map<String, Object>> taxList = taxonomy.stream().map(t -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", t.id());
            row.put("label", t.label());
            row.put("source", t.source());
            row.put("path", t.path());
            return row;
        }).toList();

        List<Map<String, Object>> paramList = parameters.stream().map(p -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", p.key());
            row.put("label", p.label());
            row.put("type", p.type());
            row.put("options", p.options());
            row.put("default", p.defaultValue());
            row.put("injectAs", p.injectAs());
            row.put("propertyName", p.propertyName());
            return row;
        }).toList();

        List<Map<String, Object>> serviceList = services.stream().map(s -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", s.id());
            row.put("label", s.label());
            row.put("tcpPort", s.tcpPort());
            row.put("hasStartCommand", !s.startCommand().isEmpty());
            row.put("hasStopCommand", !s.stopCommand().isEmpty());
            return row;
        }).toList();

        List<Map<String, Object>> presetList = presets.stream().map(p -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", p.id());
            row.put("label", p.label());
            row.put("scope", p.scope());
            row.put("scopeId", p.scopeId());
            row.put("groups", p.groups());
            row.put("runType", p.runType());
            row.put("parameters", p.parameters());
            return row;
        }).toList();

        List<Map<String, Object>> hookList = hooks.stream().map(h -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", h.id());
            row.put("type", h.type());
            row.put("severity", h.severity());
            return row;
        }).toList();

        Map<String, Object> mobileMeta = new LinkedHashMap<>();
        mobileMeta.put("hasAndroidAppPaths", !mobile.androidAppPaths().isEmpty());
        mobileMeta.put("androidPackageId", mobile.androidPackageId());
        mobileMeta.put("hasIosSimAppPaths", !mobile.iosSimAppPaths().isEmpty());
        mobileMeta.put("iosBundleId", mobile.iosBundleId());
        mobileMeta.put("iosBuildSchemes", mobile.iosBuildSchemes());
        mobileMeta.put("canBuildAndroid",
                !mobile.androidBuildDir().isBlank() && !mobile.androidBuildTask().isBlank());
        mobileMeta.put("canBuildIos",
                !mobile.iosBuildWorkspace().isBlank() && !mobile.iosBuildSchemes().isEmpty());

        Map<String, Object> targetMap = new LinkedHashMap<>();
        for (Map.Entry<String, TargetOverrideConfig> e : targets.entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("mavenProfile", e.getValue().mavenProfile());
            row.put("systemProperties", e.getValue().systemProperties());
            targetMap.put(e.getKey(), row);
        }

        List<Map<String, Object>> docList = overviewDocs.stream().map(d -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", d.id());
            row.put("title", d.title());
            row.put("type", d.type());
            return row;
        }).toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("configPresent", presentOnDisk);
        out.put("project", project);
        out.put("brand", brand.toPublicMap());
        out.put("taxonomy", taxList);
        out.put("parameters", paramList);
        out.put("classification", Map.of("customTagPatterns", customTagPatternStrings));
        out.put("services", serviceList);
        out.put("presets", presetList);
        out.put("hooks", hookList);
        out.put("mobile", mobileMeta);
        out.put("targets", targetMap);
        out.put("overviewDocs", docList);
        out.put("warnings", configWarnings);
        return out;
    }
}
