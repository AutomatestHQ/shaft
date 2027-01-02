package com.shaft.dashboard.runner;

import com.shaft.dashboard.cloud.CloudProvider;
import com.shaft.dashboard.cloud.CloudTargetResolver;
import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardRunValidator;
import com.shaft.dashboard.internal.HostEnvSupport;
import com.shaft.dashboard.secrets.SecretsStore;
import com.shaft.dashboard.setup.AndroidAvdResolver;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Default {@link TargetProvider} delegating cloud targets to {@link CloudTargetResolver}
 * and resolving local mobile/desktop properties using {@code repoRoot}.
 */
final class DefaultTargetProvider implements TargetProvider {

    private final CloudTargetResolver resolver;
    private final SecretsStore secrets;

    DefaultTargetProvider(CloudTargetResolver resolver, SecretsStore secrets) {
        this.resolver = resolver;
        this.secrets = secrets;
    }

    @Override
    public Map<String, Object> resolveTarget(Path repoRoot, String platform, String target) {
        Map<String, Object> base = new LinkedHashMap<>(resolver.resolveTarget(platform, target));
        String normPlatform = DashboardRunValidator.normalizePlatform(platform);
        String normTarget = DashboardRunValidator.normalizeTarget(target);
        if ("local".equals(normTarget) && ("android".equals(normPlatform) || "ios".equals(normPlatform))) {
            base.put("stagedArtifact", findLocalMobileArtifact(repoRoot, normPlatform));
        }
        return base;
    }

    @Override
    public List<String> targetSystemProperties(
            Path repoRoot, String platform, String target, Map<String, Object> params) {
        CloudProvider provider = resolver.getProvider(target);
        if (provider != null) {
            return provider.buildExecutionProperties(platform, params, secrets);
        }
        String normPlatform = DashboardRunValidator.normalizePlatform(platform);
        if (!"android".equals(normPlatform) && !"ios".equals(normPlatform)) {
            return List.of();
        }
        return buildLocalMobileProperties(repoRoot, normPlatform, params);
    }

    Map<String, Object> resolveRecommendedTarget(Path repoRoot, String rawPlatform) {
        String platform = DashboardRunValidator.normalizePlatform(rawPlatform);
        String osFamily = HostEnvSupport.detectOsFamily();
        String recommended = "local";
        String statusText;
        boolean needsAutoPrepare = false;

        if ("ios".equals(platform) && !"macos".equals(osFamily)) {
            recommended = "browserstack";
            statusText = "Cloud (BrowserStack) — local iOS Simulator requires macOS";
        } else if ("android".equals(platform)) {
            boolean hasSdk = HostEnvSupport.resolveAndroidSdk(osFamily) != null;
            needsAutoPrepare = hasSdk;
            statusText = hasSdk
                    ? "Local Android Emulator (API <= 36)"
                    : "Android SDK missing — use Auto-Prepare or BrowserStack";
        } else if ("ios".equals(platform)) {
            needsAutoPrepare = true;
            statusText = "Local iOS Simulator (macOS Xcode)";
        } else {
            statusText = "Local Workstation (" + platform.toUpperCase(Locale.ROOT) + ")";
        }

        Map<String, Object> out = new LinkedHashMap<>(resolveTarget(repoRoot, platform, recommended));
        out.put("targetPlatform", platform);
        out.put("recommendedTarget", recommended);
        out.put("needsAutoPrepare", needsAutoPrepare);
        out.put("statusText", statusText);
        return out;
    }

    static List<String> buildLocalMobileProperties(
            Path repoRoot, String platform, Map<String, Object> params) {
        return buildLocalMobileProperties(repoRoot, platform, params, DefaultTargetProvider::isIosBundleInstalledOnSimulator);
    }

    static List<String> buildLocalMobileProperties(
            Path repoRoot,
            String platform,
            Map<String, Object> params,
            BiPredicate<String, String> iosBundleInstalledChecker) {
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repoRoot);
        List<String> props = new ArrayList<>();
        props.add("-DexecutionAddress=127.0.0.1:4723");
        props.add("-DremoteServerConnectionAttemptTimeout=240");
        boolean skipAppInstall = false;
        if ("ios".equals(platform)) {
            appendLocalIosProperties(repoRoot, cfg.mobile(), params, props);
            skipAppInstall = shouldSkipIosAppInstall(cfg.mobile(), params, iosBundleInstalledChecker);
            if (skipAppInstall) {
                props.add("-Dmobile_noReset=true");
            }
        } else {
            appendLocalAndroidProperties(params, props);
        }
        if (!skipAppInstall) {
            String artifact = findLocalMobileArtifact(repoRoot, platform);
            if (!artifact.isEmpty() && DashboardRunValidator.SAFE_CLI_ARG.matcher(artifact).matches()) {
                props.add("-Dmobile_app=" + artifact);
            }
        }
        return props;
    }

    private static boolean shouldSkipIosAppInstall(
            ShaftDashboardConfig.MobileConfig mobileCfg,
            Map<String, Object> params,
            BiPredicate<String, String> iosBundleInstalledChecker) {
        boolean fastReuse = DashboardJson.bool(params, "fastReuse", false)
                || DashboardJson.bool(params, "skipInstallIfPresent", false);
        if (!fastReuse || hasExplicitCleanResetOverride(params)) {
            return false;
        }
        String bundleId = firstNonBlank(
                DashboardJson.str(params, "iosBundleId", ""),
                DashboardJson.str(params, "bundleId", ""),
                mobileCfg.iosBundleId());
        if (bundleId.isEmpty() || bundleId.startsWith("-")
                || !DashboardRunValidator.SAFE_CLI_ARG.matcher(bundleId).matches()) {
            return false;
        }
        String udid = DashboardJson.str(params, "mobileUdid", "").trim();
        String targetSim = (!udid.isEmpty() && !udid.startsWith("-")
                && DashboardRunValidator.SAFE_CLI_ARG.matcher(udid).matches())
                ? udid : "booted";
        return iosBundleInstalledChecker.test(targetSim, bundleId);
    }

    private static boolean hasExplicitCleanResetOverride(Map<String, Object> params) {
        if (DashboardJson.bool(params, "fullReset", false)
                || DashboardJson.bool(params, "mobile_fullReset", false)) {
            return true;
        }
        if (params.containsKey("noReset") && !DashboardJson.bool(params, "noReset", true)) {
            return true;
        }
        return params.containsKey("mobile_noReset") && !DashboardJson.bool(params, "mobile_noReset", true);
    }

    private static boolean isIosBundleInstalledOnSimulator(String simulatorTarget, String bundleId) {
        return isIosBundleInstalledOnSimulator(
                System.getProperty("os.name", ""),
                List.of("xcrun", "simctl", "get_app_container", simulatorTarget, bundleId));
    }

    static boolean isIosBundleInstalledOnSimulator(String osName, List<String> command) {
        if (!osName.toLowerCase(Locale.ROOT).contains("mac")) {
            return false;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process proc = pb.start();
            boolean done = proc.waitFor(5L, TimeUnit.SECONDS);
            if (!done) {
                proc.destroyForcibly();
                proc.waitFor(2L, TimeUnit.SECONDS);
                return false;
            }
            return proc.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void appendLocalIosProperties(
            Path repoRoot,
            ShaftDashboardConfig.MobileConfig mobileCfg,
            Map<String, Object> params,
            List<String> props) {
        props.add("-DtargetOperatingSystem=IOS");
        props.add("-Dmobile_automationName=XCUITest");

        appendValidatedProp(props, "mobile_deviceName",
                DashboardJson.str(params, "simDevice", "").trim(), DashboardRunValidator.SAFE_DEVICE_NAME);
        String simOs = DashboardJson.str(params, "simOs", "").trim();
        appendValidatedProp(props, "mobile_platformVersion", simOs, DashboardRunValidator.SAFE_CLI_ARG);
        appendValidatedProp(props, "mobile_udid",
                DashboardJson.str(params, "mobileUdid", "").trim(), DashboardRunValidator.SAFE_CLI_ARG);
        String bundleId = firstNonBlank(
                DashboardJson.str(params, "iosBundleId", ""),
                DashboardJson.str(params, "bundleId", ""),
                mobileCfg.iosBundleId());
        appendValidatedProp(props, "mobile_bundleId", bundleId, DashboardRunValidator.SAFE_CLI_ARG);
        props.add("-Dmobile_wdaLocalPort=" + resolveWdaLocalPort(params));

        appendIosDerivedDataProperties(repoRoot, mobileCfg, params, simOs, props);
        if (DashboardJson.bool(params, "verboseMobileLogs", false)) {
            props.add("-Dmobile_showXcodeLog=true");
            props.add("-Dmobile_showIOSLog=true");
        }
        props.add("-Dmobile_wdaLaunchTimeout=120000");
        props.add("-Dmobile_wdaStartupRetries=4");
        props.add("-Dmobile_wdaStartupRetryInterval=10000");
        props.add("-Dmobile_simulatorStartupTimeout=180000");
        props.add("-Dmobile_appPackage=");
        props.add("-Dmobile_appActivity=");
        props.add("-Dmobile_avd=");
    }

    private static void appendValidatedProp(
            List<String> props, String key, String value, Pattern pattern) {
        if (!value.isEmpty() && pattern.matcher(value).matches()) {
            props.add("-D" + key + "=" + value);
        }
    }

    private static int resolveWdaLocalPort(Map<String, Object> params) {
        int wdaPort = DashboardJson.intVal(params.get("wdaLocalPort"), 8100);
        return (wdaPort < 1024 || wdaPort > 65535) ? 8100 : wdaPort;
    }

    private static final String DEFAULT_WDA_DERIVED_DATA_PATH = "target/wda-derived";

    private static void appendIosDerivedDataProperties(
            Path repoRoot,
            ShaftDashboardConfig.MobileConfig mobileCfg,
            Map<String, Object> params,
            String simOs,
            List<String> props) {
        String derivedDataRaw = resolveWdaDerivedDataRaw(mobileCfg, params);
        String derivedData = expandHomePrefix(derivedDataRaw);
        if (!isSafeDerivedDataPath(derivedData)) {
            return;
        }
        props.add("-Dmobile_derivedDataPath=" + derivedData);
        Path ddPath = resolveDerivedDataPath(repoRoot, derivedData);
        if (LocalMobileLifecycle.hasPrebuiltWda(ddPath, simOs.isEmpty() ? null : simOs)) {
            props.add("-Dmobile_usePrebuiltWDA=true");
        }
    }

    static String resolveWdaDerivedDataRaw(
            ShaftDashboardConfig.MobileConfig mobileCfg, Map<String, Object> params) {
        String paramOverride = DashboardJson.str(params, "derivedDataPath", "").trim();
        if (!paramOverride.isEmpty()) {
            return paramOverride;
        }
        String explicitWda = mobileCfg.iosWdaDerivedDataPath().trim();
        if (!explicitWda.isEmpty()) {
            return explicitWda;
        }
        String legacyPrefix = mobileCfg.iosDerivedDataPrefix().trim();
        if (!legacyPrefix.isEmpty() && !looksLikeAppDerivedDataPrefix(legacyPrefix)) {
            return legacyPrefix;
        }
        return DEFAULT_WDA_DERIVED_DATA_PATH;
    }

    static boolean looksLikeAppDerivedDataPrefix(String rawPath) {
        String normalized = rawPath.replace('\\', '/').toLowerCase(Locale.ROOT);
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (!normalized.contains("/deriveddata/")) {
            return false;
        }
        int lastSlash = normalized.lastIndexOf('/');
        String base = lastSlash >= 0 ? normalized.substring(lastSlash + 1) : normalized;
        return !base.contains("wda") && !base.contains("webdriveragent");
    }

    private static boolean isSafeDerivedDataPath(String derivedData) {
        return !derivedData.isEmpty()
                && !derivedData.contains("..")
                && derivedData.indexOf('\0') < 0
                && DashboardRunValidator.SAFE_CLI_ARG.matcher(derivedData).matches();
    }

    private static void appendLocalAndroidProperties(Map<String, Object> params, List<String> props) {
        props.add("-DtargetOperatingSystem=ANDROID");
        props.add("-Dmobile_automationName=UiAutomator2");
        String udid = DashboardJson.str(params, "mobileUdid", "").trim();
        if (!udid.isEmpty() && DashboardRunValidator.SAFE_CLI_ARG.matcher(udid).matches()) {
            props.add("-Dmobile_udid=" + udid);
        }
        String avd = DashboardJson.str(params, "emulatorAvd", "").trim();
        if (avd.isEmpty()) {
            Path avdHome = AndroidAvdResolver.resolveAvdHome(
                    System.getenv(), System.getProperty("user.home", ""));
            AndroidAvdResolver.AvdCandidate best = AndroidAvdResolver.selectBestCompatibleAvd(avdHome, null);
            if (best != null) {
                avd = best.name();
            }
        }
        if (!avd.isEmpty() && DashboardRunValidator.SAFE_DEVICE_NAME.matcher(avd).matches()) {
            props.add("-Dmobile_deviceName=" + avd);
        }
        props.add("-Dmobile_bundleId=");
    }

    private static String expandHomePrefix(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.startsWith("~/")) {
            String home = System.getProperty("user.home", "");
            if (!home.isBlank()) {
                return home + trimmed.substring(1);
            }
        }
        return trimmed;
    }

    private static Path resolveDerivedDataPath(Path repoRoot, String derivedData) {
        Path p = Paths.get(derivedData);
        return p.isAbsolute() ? p.normalize() : repoRoot.resolve(p).normalize();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    static String findLocalMobileArtifact(Path repoRoot, String platform) {
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repoRoot);
        List<String> candidates = new ArrayList<>();
        if ("ios".equals(platform)) {
            candidates.addAll(cfg.mobile().iosSimAppPaths());
            candidates.add("target/ios/app.app");
            candidates.add("target/shaft-dashboard/app.app");
        } else {
            candidates.addAll(cfg.mobile().androidAppPaths());
            candidates.add("target/apk/app-under-test.apk");
            candidates.add("target/shaft-dashboard/app-under-test.apk");
        }
        for (String rel : candidates) {
            Path resolved = YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repoRoot, rel);
            if (resolved != null && Files.exists(resolved)) {
                return rel.trim();
            }
        }
        if ("ios".equals(platform)) {
            return scanDerivedDataForSimulatorApp(cfg.mobile().iosDerivedDataPrefix());
        }
        return "";
    }

    static String scanDerivedDataForSimulatorApp(String rawPrefix) {
        Path prefixPath = resolveSafePrefixPath(rawPrefix);
        if (prefixPath == null) {
            return "";
        }
        Path parent = prefixPath.getParent();
        Path fileName = prefixPath.getFileName();
        if (parent == null || fileName == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            return "";
        }
        return findNewestAppAcrossDerivedDirs(parent, fileName.toString());
    }

    private static @org.jspecify.annotations.Nullable Path resolveSafePrefixPath(@org.jspecify.annotations.Nullable String rawPrefix) {
        if (rawPrefix == null || rawPrefix.isBlank()) {
            return null;
        }
        String expanded = expandHomePrefix(rawPrefix);
        return isSafeDerivedDataPath(expanded) ? Paths.get(expanded).normalize() : null;
    }

    private static String findNewestAppAcrossDerivedDirs(Path parent, String prefixName) {
        Path newestApp = null;
        FileTime newestTime = null;
        try (Stream<Path> dirs = Files.list(parent)) {
            for (Path candidateDir : dirs.toList()) {
                if (!isMatchingDerivedDataDir(candidateDir, prefixName)) {
                    continue;
                }
                Path found = findNewestSimulatorAppInProducts(candidateDir.resolve("Build").resolve("Products"));
                if (found != null && isNewerThan(found, newestApp, newestTime)) {
                    newestApp = found;
                    newestTime = safeLastModified(found);
                }
            }
        } catch (IOException ignored) {
            return "";
        }
        return newestApp != null ? newestApp.toAbsolutePath().normalize().toString() : "";
    }

    private static boolean isNewerThan(
            @org.jspecify.annotations.Nullable Path candidate,
            @org.jspecify.annotations.Nullable Path currentBest,
            @org.jspecify.annotations.Nullable FileTime currentTime) {
        if (candidate == null) {
            return false;
        }
        if (currentBest == null) {
            return true;
        }
        FileTime mtime = safeLastModified(candidate);
        return mtime != null && (currentTime == null || mtime.compareTo(currentTime) > 0);
    }

    private static boolean isMatchingDerivedDataDir(Path candidateDir, String prefixName) {
        if (!Files.isDirectory(candidateDir, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        String name = DashboardJson.fileNameOf(candidateDir);
        return name.equals(prefixName) || name.startsWith(prefixName + "-");
    }

    private static @org.jspecify.annotations.Nullable Path findNewestSimulatorAppInProducts(Path productsDir) {
        if (!Files.isDirectory(productsDir, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        Path newestApp = null;
        FileTime newestTime = null;
        try (Stream<Path> configs = Files.list(productsDir)) {
            for (Path cfgDir : configs.toList()) {
                Path candidate = findNewestAppInConfigDir(cfgDir);
                if (candidate != null && isNewerThan(candidate, newestApp, newestTime)) {
                    newestApp = candidate;
                    newestTime = safeLastModified(candidate);
                }
            }
        } catch (IOException ignored) {
            return null;
        }
        return newestApp;
    }

    private static @org.jspecify.annotations.Nullable Path findNewestAppInConfigDir(Path cfgDir) throws IOException {
        String cfgName = DashboardJson.fileNameOf(cfgDir).toLowerCase(Locale.ROOT);
        if (!cfgName.contains("iphonesimulator") || !Files.isDirectory(cfgDir, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        Path newestApp = null;
        FileTime newestTime = null;
        try (Stream<Path> items = Files.list(cfgDir)) {
            for (Path app : items.toList()) {
                if (DashboardJson.fileNameOf(app).endsWith(".app")
                        && Files.isDirectory(app, LinkOption.NOFOLLOW_LINKS)
                        && isNewerThan(app, newestApp, newestTime)) {
                    newestApp = app;
                    newestTime = safeLastModified(app);
                }
            }
        }
        return newestApp;
    }

    private static @org.jspecify.annotations.Nullable FileTime safeLastModified(Path p) {
        try {
            return Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException ignored) {
            return null;
        }
    }
}
