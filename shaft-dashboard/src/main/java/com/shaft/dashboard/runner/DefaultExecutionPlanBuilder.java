package com.shaft.dashboard.runner;

import com.shaft.dashboard.catalog.TransientSuiteXmlBuilder;
import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardRunValidator;
import com.shaft.dashboard.internal.HostEnvSupport;
import com.shaft.dashboard.results.ResultInspector;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Default {@link ExecutionPlanBuilder} supporting Maven and Gradle, context-aware headed/headless
 * defaults, Cucumber features/{@code @tags}, custom YAML taxonomies, target overrides,
 * multi-select groups via {@link TransientSuiteXmlBuilder}, and {@code shaft-dashboard.yaml} parameters.
 */
final class DefaultExecutionPlanBuilder implements ExecutionPlanBuilder {

    static final String PREVIEW_TRANSIENT_SUITE_PATH = "target/shaft-dashboard/suites/preview-transient.xml";

    private final ResultInspector resultInspector;
    private final Map<String, String> envOverride;
    private final @Nullable String osFamilyOverride;

    DefaultExecutionPlanBuilder(ResultInspector resultInspector) {
        this(resultInspector, System.getenv(), null);
    }

    DefaultExecutionPlanBuilder(
            ResultInspector resultInspector,
            Map<String, String> envOverride,
            @Nullable String osFamilyOverride) {
        this.resultInspector = resultInspector;
        this.envOverride = envOverride;
        this.osFamilyOverride = osFamilyOverride;
    }

    @Override
    public Map<String, Object> buildPlan(
            Path repoRoot, @Nullable Map<String, Object> params, TargetProvider targetProvider) {
        Map<String, Object> cfg = params != null ? params : Map.of();
        String osFamily = osFamilyOverride != null ? osFamilyOverride : HostEnvSupport.detectOsFamily();
        String buildTool = DashboardRunValidator.detectBuildTool(repoRoot);
        String scope = DashboardRunValidator.normalizeScope(DashboardJson.str(cfg, "testScope", "all"));
        String scopeId = DashboardJson.str(cfg, "scopeId", "").trim();
        ShaftDashboardConfig dashConfig = YamlConfigLoader.loadOrDefault(repoRoot);
        String rawPlatform = DashboardJson.str(cfg, "targetPlatform", "").trim();
        String platform = DashboardRunValidator.normalizePlatform(
                rawPlatform.isEmpty() ? defaultDeclaredPlatform(dashConfig) : rawPlatform);
        String target = DashboardRunValidator.normalizeTarget(DashboardJson.str(cfg, "target", "local"));
        String browser = DashboardRunValidator.normalizeBrowser(DashboardJson.str(cfg, "browser", ""));
        String profile = DashboardJson.str(cfg, "profile", "").trim();
        String runType = DashboardRunValidator.normalizeRunType(DashboardJson.str(cfg, "runType", "immediate"));
        validateOptionalOverrideFields(cfg);
        boolean headless = resolveDefaultHeadless(cfg, runType, envOverride, osFamily);
        boolean autoAllure = DashboardJson.bool(cfg, "autoAllure",
                "nightly".equals(runType) || "scheduled".equals(runType));

        Map<String, Object> targetInfo = targetProvider.resolveTarget(repoRoot, platform, target);
        List<String> warnings = collectInitialWarnings(repoRoot, buildTool, targetInfo);

        ResolvedScope resolvedScope = resolveTaxonomyScope(scope, scopeId, dashConfig, warnings);
        List<String> selectedGroups = DashboardJson.asStringList(cfg.get("groups"));
        TransientSuiteResult transientSuite = maybeBuildTransientSuite(
                repoRoot, buildTool, resolvedScope.effectiveScope(), resolvedScope.effectiveScopeId(),
                selectedGroups, cfg, dashConfig, warnings);

        BuildCommandSpec cmdSpec = new BuildCommandSpec(
                repoRoot,
                osFamily,
                buildTool,
                new ScopeSpec(
                        resolvedScope.effectiveScope(),
                        resolvedScope.effectiveScopeId(),
                        transientSuite.suitePath(),
                        selectedGroups),
                new RuntimeSpec(cfg, browser, headless, profile, platform, target, targetProvider),
                dashConfig);
        List<String> cmdArgs = buildBuildCommand(cmdSpec, warnings);
        boolean safe = DashboardRunValidator.areCliArgsSafe(cmdArgs);
        if (!safe) {
            warnings.add("Unsafe characters detected in execution parameters.");
        }
        boolean suiteValid = !"none".equals(buildTool)
                && resolvedScope.valid()
                && validateScopeSelection(
                        repoRoot, buildTool, resolvedScope.effectiveScope(), resolvedScope.effectiveScopeId(),
                        selectedGroups, cfg, warnings);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("buildTool", buildTool);
        out.put("testScope", scope);
        out.put("scopeId", resolvedScope.effectiveScopeId());
        out.put("groups", selectedGroups);
        out.put("targetPlatform", platform);
        out.put("target", target);
        out.put("targetInfo", targetInfo);
        out.put("browser", browser);
        out.put("headless", headless);
        out.put("profile", profile);
        out.put("runType", runType);
        out.put("autoAllure", autoAllure);
        out.put("cmdArgs", cmdArgs);
        out.put("commandPreview", DashboardRunValidator.formatCommand(cmdArgs));
        out.put("suiteValid", suiteValid);
        out.put("canExecuteLocally", safe && suiteValid);
        out.put("warnings", warnings);
        putOptionalPlanFields(out, transientSuite, cfg, cmdArgs);
        return out;
    }

    private static String defaultDeclaredPlatform(ShaftDashboardConfig dashConfig) {
        for (String p : dashConfig.platforms()) {
            if (p != null && !p.isBlank()) {
                try {
                    return DashboardRunValidator.normalizePlatform(p);
                } catch (IllegalArgumentException ignored) {
                    // Skip unrecognized custom platform tags and continue.
                }
            }
        }
        return "web";
    }

    private static void validateOptionalOverrideFields(Map<String, Object> cfg) {
        String branch = DashboardJson.str(cfg, "branch", "").trim();
        if (!branch.isEmpty() && (branch.contains("..") || branch.startsWith("-")
                || !DashboardRunValidator.SAFE_BRANCH.matcher(branch).matches())) {
            throw new IllegalArgumentException("Invalid branch: contains disallowed characters");
        }
        String avd = DashboardJson.str(cfg, "emulatorAvd", "").trim();
        if (!avd.isEmpty() && (avd.startsWith("-")
                || !DashboardRunValidator.SAFE_DEVICE_NAME.matcher(avd).matches())) {
            throw new IllegalArgumentException("Invalid emulatorAvd: contains disallowed characters");
        }
        String cloudAppUrl = DashboardJson.str(cfg, "cloudAppUrl", "").trim();
        if (!cloudAppUrl.isEmpty() && (cloudAppUrl.contains("..")
                || !DashboardRunValidator.SAFE_CLI_ARG.matcher(cloudAppUrl).matches())) {
            throw new IllegalArgumentException("Invalid cloudAppUrl: contains disallowed characters");
        }
        String simDevice = DashboardJson.str(cfg, "simDevice", "").trim();
        if (!simDevice.isEmpty() && (simDevice.startsWith("-") || simDevice.contains("..")
                || !DashboardRunValidator.SAFE_DEVICE_NAME.matcher(simDevice).matches())) {
            throw new IllegalArgumentException("Invalid simDevice: contains disallowed characters");
        }
        String simOs = DashboardJson.str(cfg, "simOs", "").trim();
        if (!simOs.isEmpty() && !DashboardRunValidator.SAFE_TOKEN.matcher(simOs).matches()) {
            throw new IllegalArgumentException("Invalid simOs: contains disallowed characters");
        }
        String cloudDevice = DashboardJson.str(cfg, "cloudDevice", "").trim();
        if (!cloudDevice.isEmpty() && !DashboardRunValidator.SAFE_CLI_ARG.matcher(cloudDevice).matches()) {
            throw new IllegalArgumentException("Invalid cloudDevice: contains disallowed characters");
        }
        String cloudOsVersion = DashboardJson.str(cfg, "cloudOsVersion", "").trim();
        if (!cloudOsVersion.isEmpty() && !DashboardRunValidator.SAFE_CLI_ARG.matcher(cloudOsVersion).matches()) {
            throw new IllegalArgumentException("Invalid cloudOsVersion: contains disallowed characters");
        }
        String mobileUdid = DashboardJson.str(cfg, "mobileUdid", "").trim();
        if (!mobileUdid.isEmpty() && (mobileUdid.startsWith("-")
                || !DashboardRunValidator.SAFE_CLI_ARG.matcher(mobileUdid).matches())) {
            throw new IllegalArgumentException("Invalid mobileUdid: contains disallowed characters");
        }
        String siblingRepo = DashboardJson.str(cfg, "siblingRepo", "").trim();
        if (!siblingRepo.isEmpty() && (siblingRepo.indexOf('\0') >= 0
                || !DashboardRunValidator.SAFE_CLI_ARG.matcher(siblingRepo).matches())) {
            throw new IllegalArgumentException("Invalid siblingRepo: contains disallowed characters");
        }
    }

    private static List<String> collectInitialWarnings(
            Path repoRoot, String buildTool, Map<String, Object> targetInfo) {
        List<String> warnings = new ArrayList<>();
        if ("none".equals(buildTool)) {
            warnings.add("No pom.xml or Gradle build script found under " + repoRoot);
        }
        if (!Boolean.TRUE.equals(targetInfo.get("ready"))) {
            warnings.addAll(DashboardJson.asStringList(targetInfo.get("warnings")));
        }
        return warnings;
    }

    private static void putOptionalPlanFields(
            Map<String, Object> out,
            TransientSuiteResult transientSuite,
            Map<String, Object> cfg,
            List<String> cmdArgs) {
        if (transientSuite.suitePath() != null) {
            out.put("transientSuitePath", transientSuite.suitePath());
        }
        if (transientSuite.generatedXml() != null) {
            out.put("generatedXml", transientSuite.generatedXml());
        }
        String autoResolvedApp = extractAutoResolvedApp(cfg, cmdArgs);
        if (autoResolvedApp != null) {
            out.put("autoResolvedApp", autoResolvedApp);
        }
    }

    private record ResolvedScope(String effectiveScope, String effectiveScopeId, boolean valid) {}

    private record TransientSuiteResult(@Nullable String suitePath, @Nullable String generatedXml) {
        static final TransientSuiteResult NONE = new TransientSuiteResult(null, null);
    }

    private static ResolvedScope resolveTaxonomyScope(
            String scope, String scopeId, ShaftDashboardConfig dashConfig, List<String> warnings) {
        if (!scope.startsWith("tax:")) {
            return new ResolvedScope(scope, scopeId, true);
        }
        String taxId = scope.substring(4);
        ShaftDashboardConfig.TaxonomyEntry match = null;
        for (ShaftDashboardConfig.TaxonomyEntry entry : dashConfig.taxonomy()) {
            if (taxId.equals(entry.id())) {
                match = entry;
                break;
            }
        }
        if (match == null) {
            warnings.add("Unknown custom taxonomy scope: " + scope);
            return new ResolvedScope("suite", scopeId, false);
        }
        return switch (match.source()) {
            case "suite-file" -> new ResolvedScope("suite", match.path(), true);
            case "suite-dir" -> {
                if (!scopeId.isEmpty() && !scopeId.startsWith(match.path())) {
                    warnings.add("Selected suite '" + scopeId + "' is outside taxonomy path: " + match.path());
                    yield new ResolvedScope("suite", scopeId, false);
                }
                yield new ResolvedScope("suite", scopeId, true);
            }
            case "feature-dir" -> {
                if (!scopeId.isEmpty() && !scopeId.startsWith("@") && !scopeId.startsWith(match.path())) {
                    warnings.add("Selected feature '" + scopeId + "' is outside taxonomy path: " + match.path());
                    yield new ResolvedScope("feature", scopeId, false);
                }
                yield new ResolvedScope("feature", scopeId, true);
            }
            case "tag-prefix" -> new ResolvedScope("group", scopeId, true);
            default -> {
                warnings.add("Unsupported taxonomy source '" + match.source() + "' for scope: " + scope);
                yield new ResolvedScope("suite", scopeId, false);
            }
        };
    }

    private static @Nullable String extractAutoResolvedApp(Map<String, Object> cfg, List<String> cmdArgs) {
        if (!DashboardJson.str(cfg, "cloudAppUrl", "").isBlank()) {
            return null;
        }
        String prefix = "-DbrowserStack.appUrl=";
        for (String arg : cmdArgs) {
            if (arg.startsWith(prefix) && arg.length() > prefix.length()) {
                return arg.substring(prefix.length());
            }
        }
        return null;
    }

    /**
     * Resolves context-aware headed/headless default:
     * explicit {@code headless} boolean wins; otherwise {@code nightly}/{@code scheduled},
     * {@code CI=true}, or Linux without {@code DISPLAY}/{@code WAYLAND_DISPLAY} default {@code true};
     * interactive desktop runs default {@code false} (headed).
     */
    static boolean resolveDefaultHeadless(
            Map<String, Object> cfg, String runType, Map<String, String> env, String osFamily) {
        if (cfg.containsKey("headless") && cfg.get("headless") != null) {
            return DashboardJson.bool(cfg, "headless", false);
        }
        if ("nightly".equals(runType) || "scheduled".equals(runType)) {
            return true;
        }
        String ci = env.get("CI");
        if ("true".equalsIgnoreCase(ci) || "1".equals(ci)) {
            return true;
        }
        if ("linux".equals(osFamily)) {
            String display = env.get("DISPLAY");
            String wayland = env.get("WAYLAND_DISPLAY");
            return (display == null || display.isBlank()) && (wayland == null || wayland.isBlank());
        }
        return false;
    }

    private TransientSuiteResult maybeBuildTransientSuite(
            Path repoRoot,
            String buildTool,
            String scope,
            String scopeId,
            List<String> selectedGroups,
            Map<String, Object> cfg,
            ShaftDashboardConfig dashConfig,
            List<String> warnings) {
        if ("gradle".equals(buildTool)) {
            return TransientSuiteResult.NONE;
        }
        boolean materialize = DashboardJson.bool(cfg, "_materializeTransientSuite", false);
        try {
            Map<String, Object> suppliedParams = DashboardJson.asObjectMap(cfg.get("parameters"));
            Map<String, String> suiteParams = dashConfig.resolveSuiteParameters(suppliedParams);
            Map<String, String> testParams = dashConfig.resolveTestParameters(suppliedParams);
            Map<String, String> testFilters = dashConfig.resolveTestFilters(suppliedParams);
            List<String> includeGroups = mergeUniqueStrings(selectedGroups, dashConfig.resolveIncludeGroups(suppliedParams));
            List<String> excludeGroups = mergeUniqueStrings(
                    DashboardJson.asStringList(cfg.get("excludeGroups")),
                    dashConfig.resolveExcludeGroups(suppliedParams));

            boolean hasTransform = hasSuiteTransform(
                    suiteParams, testParams, testFilters, includeGroups, excludeGroups);
            if ("suite".equals(scope) && !scopeId.isEmpty() && hasTransform
                    && resolveSafeRepoPath(repoRoot, scopeId) != null) {
                String xml = TransientSuiteXmlBuilder.renderTransformedSuite(
                        repoRoot, scopeId, suiteParams, testParams, testFilters, includeGroups, excludeGroups);
                return stageRenderedSuite(repoRoot, xml, materialize);
            }
            if (!DashboardJson.bool(cfg, "generateTransientSuite", false)) {
                return TransientSuiteResult.NONE;
            }
            return buildCustomTransientSuite(
                    repoRoot, scope, cfg, includeGroups, excludeGroups, suiteParams, testParams, materialize);
        } catch (IOException | RuntimeException e) {
            warnings.add("Could not stage transient suite XML: " + e.getMessage());
            return TransientSuiteResult.NONE;
        }
    }

    private static boolean hasSuiteTransform(
            Map<String, String> suiteParams,
            Map<String, String> testParams,
            Map<String, String> testFilters,
            List<String> includeGroups,
            List<String> excludeGroups) {
        return !suiteParams.isEmpty()
                || !testParams.isEmpty()
                || !testFilters.isEmpty()
                || !includeGroups.isEmpty()
                || !excludeGroups.isEmpty();
    }

    private static TransientSuiteResult buildCustomTransientSuite(
            Path repoRoot,
            String scope,
            Map<String, Object> cfg,
            List<String> includeGroups,
            List<String> excludeGroups,
            Map<String, String> suiteParams,
            Map<String, String> testParams,
            boolean materialize) throws IOException {
        List<String> classes = new ArrayList<>();
        List<String> methods = new ArrayList<>();
        String customClass = DashboardJson.str(cfg, "customClass", "").trim();
        String customMethod = DashboardJson.str(cfg, "customMethod", "").trim();
        if ("class".equals(scope) && !customClass.isEmpty()) {
            classes.add(customClass);
            if (!customMethod.isEmpty()) {
                methods.add(customMethod);
            }
        }
        String xml = TransientSuiteXmlBuilder.renderXml(
                "DashboardRun", includeGroups, excludeGroups, classes, methods, suiteParams, testParams);
        return stageRenderedSuite(repoRoot, xml, materialize);
    }

    private static TransientSuiteResult stageRenderedSuite(
            Path repoRoot, String xml, boolean materialize) throws IOException {
        String path = materialize
                ? TransientSuiteXmlBuilder.writeRenderedSuite(repoRoot, xml)
                : PREVIEW_TRANSIENT_SUITE_PATH;
        return new TransientSuiteResult(path, xml);
    }

    private static List<String> mergeUniqueStrings(List<String> first, List<String> second) {
        if (first.isEmpty() && second.isEmpty()) {
            return List.of();
        }
        Set<String> merged = new LinkedHashSet<>(first);
        merged.addAll(second);
        return new ArrayList<>(merged);
    }

    private boolean validateScopeSelection(
            Path repoRoot,
            String buildTool,
            String scope,
            String scopeId,
            List<String> groups,
            Map<String, Object> cfg,
            List<String> warnings) {
        if ("gradle".equals(buildTool) && ("suite".equals(scope) || "failed".equals(scope))) {
            warnings.add("Gradle execution supports all, class, group, or feature test scopes.");
            return false;
        }
        return switch (scope) {
            case "suite" -> validateRepoFile(repoRoot, scopeId, "TestNG suite XML", warnings);
            case "class" -> validateClassSelection(cfg, warnings);
            case "group" -> validateGroupSelection(scopeId, groups, warnings);
            case "feature" -> validateFeatureSelection(repoRoot, scopeId, warnings);
            case "failed" -> validateFailedSelection(warnings);
            default -> true;
        };
    }

    private static boolean validateRepoFile(
            Path repoRoot, String relPath, String label, List<String> warnings) {
        Path p = resolveSafeRepoPath(repoRoot, relPath);
        if (p == null || !Files.isRegularFile(p)) {
            warnings.add("Selected " + label + " does not exist: " + relPath);
            return false;
        }
        return true;
    }

    private static boolean validateFeatureSelection(Path repoRoot, String scopeId, List<String> warnings) {
        if (scopeId.isEmpty()) {
            warnings.add("Select a Cucumber .feature file or @tag expression.");
            return false;
        }
        if (scopeId.startsWith("@")) {
            if (!DashboardRunValidator.SAFE_CLI_ARG.matcher(scopeId).matches()) {
                warnings.add("Invalid Cucumber @tag expression.");
                return false;
            }
            return true;
        }
        return validateRepoFile(repoRoot, scopeId, "Cucumber feature file", warnings);
    }

    private static boolean validateClassSelection(Map<String, Object> cfg, List<String> warnings) {
        String cls = DashboardJson.str(cfg, "customClass", "").trim();
        String method = DashboardJson.str(cfg, "customMethod", "").trim();
        if (cls.isEmpty() || !DashboardRunValidator.SAFE_CLASS.matcher(cls).matches()) {
            warnings.add("Select a valid Java test class.");
            return false;
        }
        if (!DashboardRunValidator.SAFE_METHOD.matcher(method).matches()) {
            warnings.add("Invalid Java test method name.");
            return false;
        }
        return true;
    }

    private static boolean validateGroupSelection(
            String scopeId, List<String> groups, List<String> warnings) {
        List<String> effective = groups.isEmpty() && !scopeId.isEmpty() ? List.of(scopeId) : groups;
        if (effective.isEmpty()) {
            warnings.add("Select at least one TestNG group or JUnit @Tag.");
            return false;
        }
        for (String g : effective) {
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(g).matches()) {
                warnings.add("Invalid TestNG group or JUnit @Tag: " + g);
                return false;
            }
        }
        return true;
    }

    private boolean validateFailedSelection(List<String> warnings) {
        if (!resultInspector.hasFailedSuite()) {
            warnings.add("No failed suite found at target/surefire-reports/testng-failed.xml.");
            return false;
        }
        return true;
    }

    private record ScopeSpec(
            String scope, String scopeId, @Nullable String transientSuiteRel, List<String> groups) {}

    private record RuntimeSpec(
            Map<String, Object> cfg,
            String browser,
            boolean headless,
            String profile,
            String platform,
            String target,
            TargetProvider targetProvider) {}

    private record BuildCommandSpec(
            Path repoRoot,
            String osFamily,
            String buildTool,
            ScopeSpec scope,
            RuntimeSpec runtime,
            ShaftDashboardConfig dashConfig) {}

    private List<String> buildBuildCommand(BuildCommandSpec spec, List<String> warnings) {
        List<String> args = new ArrayList<>();
        ScopeSpec sc = spec.scope();
        RuntimeSpec rt = spec.runtime();
        if ("gradle".equals(spec.buildTool())) {
            args.add(DashboardRunValidator.resolveGradleExecutable(spec.repoRoot(), spec.osFamily()));
            args.add("test");
            args.add("--no-daemon");
            appendGradleScopeArgs(args, sc.scope(), sc.scopeId(), sc.groups(), rt.cfg());
        } else {
            args.add(DashboardRunValidator.resolveMavenExecutable(spec.repoRoot(), spec.osFamily()));
            args.add("-B");
            args.add("-ntp");
            args.add("test");
            appendMavenScopeArgs(args, sc.scope(), sc.scopeId(), sc.transientSuiteRel(), sc.groups(), rt.cfg());
            String runType = DashboardRunValidator.normalizeRunType(DashboardJson.str(rt.cfg(), "runType", "immediate"));
            if ("regression".equals(runType) || "nightly".equals(runType)) {
                args.add("-Dsurefire.rerunFailingTestsCount=1");
            }
        }
        args.add("-DheadlessExecution=" + rt.headless());
        args.add("-Dallure.automaticallyOpen=false");
        args.add("-Dshaft.executionOrigin=dashboard");
        if (!rt.browser().isEmpty()) {
            args.add("-DtargetBrowserName=" + rt.browser());
        }
        appendProfileArg(spec.repoRoot(), rt.profile(), args, warnings);
        appendYamlParameterArgs(spec.dashConfig(), rt.cfg(), args, warnings);
        appendTargetOverrides(spec.buildTool(), spec.dashConfig(), rt.platform(), rt.target(), rt.cfg(), args, warnings);
        args.addAll(rt.targetProvider().targetSystemProperties(spec.repoRoot(), rt.platform(), rt.target(), rt.cfg()));
        return args;
    }

    private static void appendTargetOverrides(
            String buildTool,
            ShaftDashboardConfig dashConfig,
            String platform,
            String target,
            Map<String, Object> cfg,
            List<String> args,
            List<String> warnings) {
        Map<String, ShaftDashboardConfig.TargetOverrideConfig> targets = dashConfig.targets();
        Set<String> mavenProfiles = new LinkedHashSet<>();
        Map<String, String> targetSysProps = new LinkedHashMap<>();

        for (String key : buildTargetLookupKeys(platform, target)) {
            ShaftDashboardConfig.TargetOverrideConfig override = targets.get(key);
            if (override != null) {
                collectTargetOverride(override, mavenProfiles, targetSysProps, warnings);
            }
        }
        addValidatedMavenProfile(
                DashboardJson.str(cfg, "mavenProfile", ""), "mavenProfile", mavenProfiles, warnings);
        appendUniqueTargetFlags(buildTool, mavenProfiles, targetSysProps, args);
    }

    private static List<String> buildTargetLookupKeys(String platform, String target) {
        List<String> lookupKeys = new ArrayList<>(3);
        lookupKeys.add(platform);
        if (!target.equals(platform)) {
            lookupKeys.add(target);
        }
        String combined = platform + "-" + target;
        if (!lookupKeys.contains(combined)) {
            lookupKeys.add(combined);
        }
        return lookupKeys;
    }

    private static void collectTargetOverride(
            ShaftDashboardConfig.TargetOverrideConfig override,
            Set<String> mavenProfiles,
            Map<String, String> targetSysProps,
            List<String> warnings) {
        addValidatedMavenProfile(override.mavenProfile(), "target mavenProfile", mavenProfiles, warnings);
        for (Map.Entry<String, String> entry : override.systemProperties().entrySet()) {
            addValidatedSystemProperty(entry.getKey(), entry.getValue(), targetSysProps, warnings);
        }
    }

    private static void addValidatedMavenProfile(
            @Nullable String rawProfile,
            String label,
            Set<String> mavenProfiles,
            List<String> warnings) {
        if (rawProfile == null || rawProfile.isBlank()) {
            return;
        }
        String mp = rawProfile.trim();
        if (DashboardRunValidator.SAFE_TOKEN.matcher(mp).matches()) {
            mavenProfiles.add(mp);
        } else {
            warnings.add("Ignored invalid " + label + ": " + mp);
        }
    }

    private static void addValidatedSystemProperty(
            @Nullable String rawKey,
            @Nullable String rawValue,
            Map<String, String> targetSysProps,
            List<String> warnings) {
        String k = rawKey == null ? "" : rawKey.trim();
        String v = rawValue == null ? "" : rawValue.trim();
        if (!k.isEmpty() && DashboardRunValidator.SAFE_TOKEN.matcher(k).matches()
                && DashboardRunValidator.SAFE_CLI_ARG.matcher(v).matches()) {
            targetSysProps.put(k, v);
        } else {
            warnings.add("Ignored unsafe target systemProperty: " + k);
        }
    }

    private static void appendUniqueTargetFlags(
            String buildTool,
            Set<String> mavenProfiles,
            Map<String, String> targetSysProps,
            List<String> args) {
        if (!"gradle".equals(buildTool)) {
            for (String mp : mavenProfiles) {
                addIfAbsent(args, "-P" + mp);
            }
        }
        targetSysProps.forEach((k, v) -> addIfAbsent(args, "-D" + k + "=" + v));
    }

    private static void addIfAbsent(List<String> args, String flag) {
        if (!args.contains(flag)) {
            args.add(flag);
        }
    }

    private static void appendProfileArg(
            Path repoRoot, String profile, List<String> args, List<String> warnings) {
        if (profile.isEmpty()) {
            return;
        }
        if (DashboardRunValidator.SAFE_TOKEN.matcher(profile).matches()) {
            Path testProps = repoRoot.resolve("src/test/resources/properties").resolve(profile);
            Path mainProps = repoRoot.resolve("src/main/resources/properties").resolve(profile);
            String folder = (!Files.isDirectory(testProps) && Files.isDirectory(mainProps))
                    ? "src/main/resources/properties/" + profile
                    : "src/test/resources/properties/" + profile;
            args.add("-DpropertiesFolderPath=" + folder);
        } else {
            warnings.add("Ignored invalid properties profile name: " + profile);
        }
    }

    private static void appendYamlParameterArgs(
            ShaftDashboardConfig dashConfig, Map<String, Object> cfg, List<String> args, List<String> warnings) {
        try {
            Map<String, String> sysProps = dashConfig.resolveParameterSystemProperties(
                    DashboardJson.asObjectMap(cfg.get("parameters")));
            sysProps.forEach((k, v) -> args.add("-D" + k + "=" + v));
        } catch (IllegalArgumentException e) {
            warnings.add(e.getMessage() != null ? e.getMessage() : "Invalid parameter value");
        }
    }

    private static void appendMavenScopeArgs(
            List<String> args,
            String scope,
            String scopeId,
            @Nullable String transientSuiteRel,
            List<String> groups,
            Map<String, Object> cfg) {
        if (transientSuiteRel != null) {
            args.add("-Dsurefire.suiteXmlFiles=" + transientSuiteRel);
            return;
        }
        switch (scope) {
            case "suite" -> args.add("-Dsurefire.suiteXmlFiles=" + scopeId);
            case "failed" -> args.add("-Dsurefire.suiteXmlFiles=target/surefire-reports/testng-failed.xml");
            case "group" -> {
                String joined = groups.isEmpty() ? scopeId : String.join(",", groups);
                args.add("-Dgroups=" + joined);
            }
            case "feature" -> {
                if (scopeId.startsWith("@")) {
                    args.add("-Dcucumber.filter.tags=" + scopeId);
                } else {
                    args.add("-Dcucumber.features=" + scopeId);
                }
            }
            case "class" -> {
                String cls = DashboardJson.str(cfg, "customClass", "").trim();
                String method = DashboardJson.str(cfg, "customMethod", "").trim();
                args.add("-Dtest=" + (method.isEmpty() ? cls : cls + "#" + method));
            }
            default -> { }
        }
    }

    private static void appendGradleScopeArgs(
            List<String> args, String scope, String scopeId, List<String> groups, Map<String, Object> cfg) {
        if ("class".equals(scope)) {
            String cls = DashboardJson.str(cfg, "customClass", "").trim();
            String method = DashboardJson.str(cfg, "customMethod", "").trim();
            args.add("--tests");
            args.add(method.isEmpty() ? cls : cls + "." + method);
        } else if ("group".equals(scope)) {
            String joined = groups.isEmpty() ? scopeId : String.join(",", groups);
            args.add("-Dgroups=" + joined);
        } else if ("feature".equals(scope)) {
            if (scopeId.startsWith("@")) {
                args.add("-Dcucumber.filter.tags=" + scopeId);
            } else {
                args.add("-Dcucumber.features=" + scopeId);
            }
        }
    }

    private static @Nullable Path resolveSafeRepoPath(Path repoRoot, String relPath) {
        if (relPath.isBlank() || relPath.contains("..") || relPath.contains("\\") || relPath.indexOf('\0') >= 0) {
            return null;
        }
        Path candidate = repoRoot.resolve(relPath).normalize();
        return candidate.startsWith(repoRoot) ? candidate : null;
    }
}
