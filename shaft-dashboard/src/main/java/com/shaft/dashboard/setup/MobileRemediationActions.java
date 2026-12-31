package com.shaft.dashboard.setup;

import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.internal.HostEnvSupport;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Built-in cross-OS mobile remediation {@link SetupAction}s covering Appium installation,
 * Appium driver provisioning, {@code API <= 36} AVD creation &amp; {@code config.ini} tuning,
 * macOS Xcode first-launch / iOS runtime download, macOS host proxy reset, and ADB device reset.
 */
final class MobileRemediationActions {

    private static final String DEFAULT_AVD_NAME = "SHAFT_Pixel_API_36";
    private static final int MAX_COMPATIBLE_API = 36;
    private static final Pattern PIXEL_DEVICE = Pattern.compile("^pixel_(\\d+)(?:_([a-z0-9_]+))?$");
    private static final Pattern AAPT_PACKAGE_SINGLE = Pattern.compile("package:\\s+name='([^']+)'");
    private static final Pattern AAPT_PACKAGE_DOUBLE = Pattern.compile("package=\"([^\"]+)\"");

    private MobileRemediationActions() {
        throw new IllegalStateException("Utility class");
    }

    static List<SetupAction> createAll() {
        return List.of(
                action("install-appium", MobileRemediationActions::installAppium),
                action("install-appium-drivers", MobileRemediationActions::installAppiumDrivers),
                action("create-default-avd", MobileRemediationActions::createDefaultAvd),
                action("xcode-first-launch", MobileRemediationActions::xcodeFirstLaunch),
                action("download-ios-runtime", MobileRemediationActions::downloadIosRuntime),
                action("reset-host-proxy", MobileRemediationActions::resetHostProxy),
                action("device-reset", MobileRemediationActions::deviceReset));
    }

    private static SetupAction action(String id, SetupBody body) {
        return new SetupAction() {
            @Override
            public String actionId() {
                return id;
            }

            @Override
            public int execute(Path repoRoot, Map<String, Object> request, Consumer<String> log) throws Exception {
                return body.run(repoRoot, request, log);
            }
        };
    }

    @FunctionalInterface
    private interface SetupBody {
        int run(Path repoRoot, Map<String, Object> request, Consumer<String> log) throws Exception;
    }

    private static int installAppium(Path repoRoot, Map<String, Object> req, Consumer<String> log) {
        String os = HostEnvSupport.detectOsFamily();
        return installAppiumWith(repoRoot, os, HostEnvSupport.resolveExecutable(os, "npm"), log);
    }

    static int installAppiumWith(
            Path repoRoot, String os, @Nullable String npm, Consumer<String> log) {
        if (npm == null) {
            log.accept("npm executable not found on PATH. Install Node.js 20+ LTS first.");
            return 1;
        }
        List<String> cmd = "windows".equals(os)
                ? List.of("cmd", "/c", npm, "install", "-g", "appium")
                : List.of(npm, "install", "-g", "appium");
        log.accept("Installing Appium CLI globally...");
        DashboardProcessStreamer.CommandResult res = DashboardProcessStreamer.execCapture(repoRoot, cmd, 180);
        log.accept(res.output());
        return res.exitCode() == 0 ? 0 : 1;
    }

    private static int installAppiumDrivers(Path repoRoot, Map<String, Object> req, Consumer<String> log) {
        String os = HostEnvSupport.detectOsFamily();
        return installAppiumDriversWith(repoRoot, os, HostEnvSupport.resolveExecutable(os, "appium"), log);
    }

    static int installAppiumDriversWith(
            Path repoRoot, String os, @Nullable String appium, Consumer<String> log) {
        if (appium == null) {
            log.accept("Appium executable not found. Run install-appium first.");
            return 1;
        }
        int rc1 = installSingleDriver(repoRoot, os, appium, "uiautomator2", log);
        int rc2 = "macos".equals(os) ? installSingleDriver(repoRoot, os, appium, "xcuitest", log) : 0;
        return (rc1 == 0 && rc2 == 0) ? 0 : 1;
    }

    private static int installSingleDriver(
            Path repoRoot, String os, String appium, String driver, Consumer<String> log) {
        List<String> cmd = "windows".equals(os)
                ? List.of("cmd", "/c", appium, "driver", "install", driver)
                : List.of(appium, "driver", "install", driver);
        log.accept("Installing Appium driver: " + driver);
        DashboardProcessStreamer.CommandResult res = DashboardProcessStreamer.execCapture(repoRoot, cmd, 120);
        log.accept(res.output());
        return (res.exitCode() == 0 || res.output().contains("already installed")) ? 0 : 1;
    }

    private static int createDefaultAvd(Path repoRoot, Map<String, Object> req, Consumer<String> log)
            throws IOException {
        String os = HostEnvSupport.detectOsFamily();
        Path avdHome = AndroidAvdResolver.resolveAvdHome(System.getenv(), System.getProperty("user.home", ""));
        return createDefaultAvdWith(
                repoRoot,
                HostEnvSupport.resolveExecutable(os, "sdkmanager"),
                HostEnvSupport.resolveExecutable(os, "avdmanager"),
                avdHome,
                req,
                log);
    }

    static int createDefaultAvdWith(
            Path repoRoot,
            @Nullable String sdkMgr,
            @Nullable String avdMgr,
            Path avdHome,
            Map<String, Object> req,
            Consumer<String> log) throws IOException {
        String arch = "arm64".equals(HostEnvSupport.detectArch()) ? "arm64-v8a" : "x86_64";
        String avdName = DashboardJson.str(req, "avdName", DEFAULT_AVD_NAME).trim();
        if (avdName.isEmpty()) {
            avdName = DEFAULT_AVD_NAME;
        }
        if (sdkMgr == null || avdMgr == null) {
            log.accept("Android sdkmanager/avdmanager not found. Configure Android SDK cmdline-tools first.");
            return 1;
        }
        DashboardProcessStreamer.CommandResult sdkList = DashboardProcessStreamer.execCapture(
                repoRoot, List.of(sdkMgr, "--list"), 30);
        String sysImg = selectLatestSystemImage(sdkList.output(), arch);
        DashboardProcessStreamer.CommandResult devList = DashboardProcessStreamer.execCapture(
                repoRoot, List.of(avdMgr, "list", "device", "-c"), 15);
        String deviceProfile = selectLatestPixelDevice(devList.output());
        log.accept("Resolved AVD image=" + sysImg + " device=" + deviceProfile);

        DashboardProcessStreamer.CommandResult inst = DashboardProcessStreamer.execCapture(
                repoRoot, List.of(sdkMgr, sysImg), 300);
        log.accept("sdkmanager system-image exit=" + inst.exitCode());
        DashboardProcessStreamer.CommandResult create = DashboardProcessStreamer.execCapture(
                repoRoot, List.of(avdMgr, "create", "avd", "-f", "-n", avdName, "-k", sysImg, "-d", deviceProfile), 60);
        log.accept("avdmanager create exit=" + create.exitCode());
        tuneAvdConfigIni(avdHome, avdName, log);
        AndroidAvdResolver.selectBestCompatibleAvd(avdHome, avdName);
        return create.exitCode() == 0 ? 0 : 1;
    }

    static String selectLatestSystemImage(@Nullable String sdkListOut, String arch) {
        String fallback = "system-images;android-35;google_apis;" + arch;
        if (sdkListOut == null || sdkListOut.isBlank()) {
            return fallback;
        }
        Pattern pat = Pattern.compile(
                "system-images;android-(\\d+);(google_apis(?:_playstore)?);"
                        + Pattern.quote(arch) + "(?![A-Za-z0-9_-])");
        String bestPkg = null;
        int bestApi = -1;
        boolean bestIsPureGoogleApis = false;
        Matcher m = pat.matcher(sdkListOut);
        while (m.find()) {
            int api = parseIntSafe(m.group(1));
            if (api <= 0 || api > MAX_COMPATIBLE_API) {
                continue;
            }
            String flavor = m.group(2);
            boolean pureGoogleApis = "google_apis".equals(flavor);
            if (api > bestApi || (api == bestApi && pureGoogleApis && !bestIsPureGoogleApis)) {
                bestApi = api;
                bestIsPureGoogleApis = pureGoogleApis;
                bestPkg = m.group(0);
            }
        }
        return bestPkg != null ? bestPkg : fallback;
    }

    private record PixelCandidate(String id, int gen, int suffixLen) {}

    static String selectLatestPixelDevice(@Nullable String avdDeviceListOut) {
        String fallback = "pixel_7";
        if (avdDeviceListOut == null || avdDeviceListOut.isBlank()) {
            return fallback;
        }
        PixelCandidate best = null;
        for (String line : avdDeviceListOut.split("\\R", -1)) {
            PixelCandidate candidate = parsePixelCandidate(line);
            if (candidate != null && isBetterPixelCandidate(candidate, best)) {
                best = candidate;
            }
        }
        return best != null ? best.id() : fallback;
    }

    private static @Nullable PixelCandidate parsePixelCandidate(String line) {
        String trimmed = line.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (isExcludedDeviceFormFactor(lower)) {
            return null;
        }
        Matcher m = PIXEL_DEVICE.matcher(lower);
        if (!m.matches()) {
            return null;
        }
        int gen = parseIntSafe(m.group(1));
        String suffix = m.group(2);
        return new PixelCandidate(trimmed, gen, suffix == null ? 0 : suffix.length());
    }

    private static boolean isExcludedDeviceFormFactor(String lower) {
        return lower.isEmpty()
                || lower.contains("fold")
                || lower.contains("tablet")
                || lower.contains("watch")
                || lower.contains("tv");
    }

    private static boolean isBetterPixelCandidate(
            PixelCandidate candidate, @Nullable PixelCandidate currentBest) {
        if (currentBest == null) {
            return true;
        }
        if (candidate.gen() != currentBest.gen()) {
            return candidate.gen() > currentBest.gen();
        }
        return candidate.suffixLen() < currentBest.suffixLen();
    }

    private static int parseIntSafe(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static void tuneAvdConfigIni(Path avdHome, String avdName, Consumer<String> log) throws IOException {
        Path cfgIni = avdHome.resolve(avdName + ".avd").resolve("config.ini");
        if (!Files.isRegularFile(cfgIni) || Files.isSymbolicLink(cfgIni)) {
            return;
        }
        String text = Files.readString(cfgIni, StandardCharsets.UTF_8);
        String updated = upsertIniKey(text, "hw.keyboard", "yes");
        updated = upsertIniKey(updated, "hw.ramSize", "3072");
        updated = upsertIniKey(updated, "disk.dataPartition.size", "6144M");
        if (!updated.equals(text)) {
            Files.writeString(cfgIni, updated, StandardCharsets.UTF_8);
            log.accept("Tuned AVD config.ini (keyboard=yes, ramSize=3072, dataPartition=6144M) for " + avdName);
        }
    }

    private static String upsertIniKey(String ini, String key, String val) {
        String regex = "(?m)^" + key.replace(".", "\\.") + "=.*$";
        if (ini.matches("(?s).*" + regex + ".*")) {
            return ini.replaceAll(regex, key + "=" + val);
        }
        return ini.endsWith("\n") ? (ini + key + "=" + val + "\n") : (ini + "\n" + key + "=" + val + "\n");
    }

    private static int xcodeFirstLaunch(Path repoRoot, Map<String, Object> req, Consumer<String> log) {
        return xcodeFirstLaunchWith(repoRoot, HostEnvSupport.detectOsFamily(), log);
    }

    static int xcodeFirstLaunchWith(Path repoRoot, String os, Consumer<String> log) {
        if (!"macos".equals(os)) {
            log.accept("Xcode first-launch is macOS-only.");
            return 1;
        }
        DashboardProcessStreamer.CommandResult res = DashboardProcessStreamer.execCapture(
                repoRoot, List.of("xcodebuild", "-runFirstLaunch"), 120);
        log.accept(res.output());
        return res.exitCode() == 0 ? 0 : 1;
    }

    private static int downloadIosRuntime(Path repoRoot, Map<String, Object> req, Consumer<String> log) {
        return downloadIosRuntimeWith(repoRoot, HostEnvSupport.detectOsFamily(), log);
    }

    static int downloadIosRuntimeWith(Path repoRoot, String os, Consumer<String> log) {
        if (!"macos".equals(os)) {
            log.accept("iOS Simulator runtime download is macOS-only.");
            return 1;
        }
        DashboardProcessStreamer.CommandResult res = DashboardProcessStreamer.execCapture(
                repoRoot, List.of("xcodebuild", "-downloadPlatform", "iOS"), 600);
        log.accept(res.output());
        return res.exitCode() == 0 ? 0 : 1;
    }

    private static int resetHostProxy(Path repoRoot, Map<String, Object> req, Consumer<String> log) {
        return resetHostProxyWith(repoRoot, HostEnvSupport.detectOsFamily(), req, log);
    }

    static int resetHostProxyWith(
            Path repoRoot, String os, Map<String, Object> req, Consumer<String> log) {
        String confirm = DashboardJson.str(req, "confirm", "").trim();
        if (!"RESET".equals(confirm)) {
            log.accept("Refusing reset-host-proxy: explicit confirmation confirm=\"RESET\" is required.");
            return 1;
        }
        if (!"macos".equals(os)) {
            log.accept("Host proxy reset via networksetup is macOS-only.");
            return 1;
        }
        DashboardProcessStreamer.CommandResult listRes = DashboardProcessStreamer.execCapture(
                repoRoot, List.of("networksetup", "-listallnetworkservices"), 10);
        if (listRes.exitCode() != 0) {
            log.accept("Failed to enumerate macOS network services (exit=" + listRes.exitCode() + ").");
            return 1;
        }
        List<String> services = parseMacNetworkServices(listRes.output());
        if (services.isEmpty()) {
            log.accept("No active macOS network services found to reset.");
            return 0;
        }
        int failures = 0;
        for (String svc : services) {
            failures += disableProxyType(repoRoot, "-setwebproxystate", svc);
            failures += disableProxyType(repoRoot, "-setsecurewebproxystate", svc);
            failures += disableProxyType(repoRoot, "-setsocksfirewallproxystate", svc);
        }
        log.accept("Disabled HTTP/HTTPS/SOCKS proxies across " + services.size()
                + " macOS network service(s) (failures=" + failures + ").");
        return failures == 0 ? 0 : 1;
    }

    private static int disableProxyType(Path repoRoot, String flag, String service) {
        DashboardProcessStreamer.CommandResult r = DashboardProcessStreamer.execCapture(
                repoRoot, List.of("networksetup", flag, service, "off"), 5);
        return r.exitCode() == 0 ? 0 : 1;
    }

    static List<String> parseMacNetworkServices(@Nullable String output) {
        if (output == null || output.isBlank()) {
            return List.of();
        }
        List<String> services = new ArrayList<>();
        for (String line : output.split("\\R", -1)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("An asterisk") || trimmed.startsWith("*")) {
                continue;
            }
            services.add(trimmed);
        }
        return services;
    }

    private static int deviceReset(Path repoRoot, Map<String, Object> req, Consumer<String> log) {
        String os = HostEnvSupport.detectOsFamily();
        return deviceResetWith(repoRoot, HostEnvSupport.resolveExecutable(os, "adb"), req, log);
    }

    static int deviceResetWith(
            Path repoRoot, @Nullable String adb, Consumer<String> log) {
        return deviceResetWith(repoRoot, adb, Map.of(), log);
    }

    static int deviceResetWith(
            Path repoRoot, @Nullable String adb, Map<String, Object> req, Consumer<String> log) {
        if (adb == null) {
            log.accept("adb not found on PATH.");
            return 1;
        }
        DashboardProcessStreamer.execCapture(
                repoRoot, List.of(adb, "shell", "settings", "put", "global", "http_proxy", ":0"), 5);
        DashboardProcessStreamer.CommandResult r = DashboardProcessStreamer.execCapture(
                repoRoot, List.of(adb, "shell", "locksettings", "clear"), 5);
        log.accept("ADB device reset completed (locksettings exit=" + r.exitCode() + ").");

        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repoRoot);
        String explicitApk = DashboardJson.str(req, "apkPath", "").trim();
        Path apkToStage = null;
        if (!explicitApk.isEmpty()) {
            apkToStage = resolveSafeContainedFile(repoRoot, explicitApk);
            if (apkToStage == null) {
                log.accept("Rejected invalid or missing apkPath: " + explicitApk);
                return 1;
            }
        } else if (!cfg.mobile().androidAppPaths().isEmpty()) {
            for (String rel : cfg.mobile().androidAppPaths()) {
                Path candidate = YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repoRoot, rel);
                if (candidate != null && Files.isRegularFile(candidate)) {
                    apkToStage = candidate;
                    break;
                }
            }
        }
        if (apkToStage != null) {
            String aapt = resolveAaptExecutable(HostEnvSupport.detectOsFamily());
            return stageApkWith(repoRoot, adb, apkToStage, aapt, cfg.mobile().forbiddenPackageIds(), log);
        }
        return 0;
    }

    static int stageApkWith(
            Path repoRoot,
            String adb,
            Path apkPath,
            @Nullable String aaptBin,
            List<String> forbiddenPackageIds,
            Consumer<String> log) {
        if (!verifyZipIntegrity(apkPath)) {
            log.accept("Aborted APK staging: ZIP/CRC integrity check failed for " + apkPath);
            return 1;
        }
        if (!forbiddenPackageIds.isEmpty()) {
            if (aaptBin == null || aaptBin.isBlank()) {
                log.accept("Aborted APK staging: forbiddenPackageIds configured but aapt executable was not found.");
                return 1;
            }
            DashboardProcessStreamer.CommandResult badging = DashboardProcessStreamer.execCapture(
                    repoRoot, List.of(aaptBin, "dump", "badging", apkPath.toString()), 15);
            if (badging.exitCode() != 0 || extractPackageIdFromAapt(badging.output()) == null) {
                log.accept("Aborted APK staging: unable to verify APK package ID via aapt (exit="
                        + badging.exitCode() + ").");
                return 1;
            }
            String forbidden = checkForbiddenPackageId(badging.output(), forbiddenPackageIds);
            if (forbidden != null) {
                log.accept("Aborted APK staging: forbidden package ID detected (" + forbidden + ").");
                return 1;
            }
        }
        DashboardProcessStreamer.CommandResult inst = DashboardProcessStreamer.execCapture(
                repoRoot, List.of(adb, "install", "-r", apkPath.toString()), 60);
        log.accept("ADB APK staging exit=" + inst.exitCode() + " (" + apkPath.getFileName() + ")");
        return inst.exitCode() == 0 ? 0 : 1;
    }

    static boolean verifyZipIntegrity(@Nullable Path apk) {
        if (apk == null || !Files.isRegularFile(apk) || Files.isSymbolicLink(apk)) {
            return false;
        }
        byte[] buffer = new byte[8192];
        int entryCount = 0;
        try (InputStream fis = Files.newInputStream(apk);
             ZipInputStream zis = new ZipInputStream(fis)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                while (zis.read(buffer) != -1) {
                    // Drain entry to trigger full CRC32 verification.
                }
                zis.closeEntry();
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return entryCount > 0;
    }

    static @Nullable String checkForbiddenPackageId(
            @Nullable String aaptOutput, List<String> forbiddenIds) {
        if (aaptOutput == null || aaptOutput.isBlank() || forbiddenIds == null || forbiddenIds.isEmpty()) {
            return null;
        }
        String pkg = extractPackageIdFromAapt(aaptOutput);
        if (pkg == null) {
            return null;
        }
        for (String forbidden : forbiddenIds) {
            if (forbidden != null && !forbidden.isBlank() && pkg.equalsIgnoreCase(forbidden.trim())) {
                return pkg;
            }
        }
        return null;
    }

    private static @Nullable String extractPackageIdFromAapt(String aaptOutput) {
        Matcher m1 = AAPT_PACKAGE_SINGLE.matcher(aaptOutput);
        if (m1.find()) {
            return m1.group(1).trim();
        }
        Matcher m2 = AAPT_PACKAGE_DOUBLE.matcher(aaptOutput);
        if (m2.find()) {
            return m2.group(1).trim();
        }
        return null;
    }

    private static @Nullable Path resolveSafeContainedFile(Path repoRoot, @Nullable String relPath) {
        if (relPath == null || relPath.isBlank() || relPath.contains("..")
                || relPath.contains("\\") || relPath.indexOf('\0') >= 0) {
            return null;
        }
        Path parsed = Path.of(relPath.trim());
        if (parsed.isAbsolute()) {
            return null;
        }
        try {
            Path realRoot = repoRoot.toAbsolutePath().normalize().toRealPath();
            Path candidate = realRoot.resolve(parsed).normalize();
            if (!candidate.startsWith(realRoot) || !Files.isRegularFile(candidate) || Files.isSymbolicLink(candidate)) {
                return null;
            }
            Path realTarget = candidate.toRealPath();
            return realTarget.startsWith(realRoot) ? realTarget : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static @Nullable String resolveAaptExecutable(String osFamily) {
        String onPath = HostEnvSupport.resolveExecutable(osFamily, "aapt");
        if (onPath != null) {
            return onPath;
        }
        Path sdk = HostEnvSupport.resolveAndroidSdk(osFamily);
        if (sdk == null) {
            return null;
        }
        String binName = "windows".equals(osFamily) ? "aapt.exe" : "aapt";
        for (Path verDir : HostEnvSupport.listSubdirsSortedBySemverDesc(sdk.resolve("build-tools"))) {
            Path candidate = verDir.resolve(binName);
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        return null;
    }
}
