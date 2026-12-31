package com.shaft.dashboard.setup;

import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.MobileConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.ServiceConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.hooks.HookResult;
import com.shaft.dashboard.hooks.PreflightHookRunner;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.internal.DashboardRunValidator;
import com.shaft.dashboard.internal.HostEnvSupport;
import com.shaft.dashboard.probe.SystemProbe;
import com.shaft.dashboard.secrets.SecretsStore;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Coordinates cross-OS remediation guides and allowlisted {@link SetupAction} execution
 * streamed asynchronously over {@link DashboardProcessStreamer}.
 */
public final class SetupManager {

    private static final int SERVICE_PORT_TIMEOUT_MS = 400;
    private static final Pattern SAFE_SCHEME_PARAM = Pattern.compile("^[A-Za-z0-9_. -]+$");
    private static final Pattern SAFE_GRADLE_TASK = Pattern.compile("^[A-Za-z0-9_.:-]+$");

    private final Path repoRoot;
    private final DashboardProcessStreamer streamer;
    private final SecretsStore secretsStore;
    private final Map<String, SetupAction> actions = new LinkedHashMap<>();
    private final Map<String, String> actionAliases = Map.of(
            "appium-start", "start-appium",
            "appium-stop", "stop-appium",
            "start-emulator", "boot-emulator",
            "start-ios-sim", "boot-simulator");

    /** Creates a setup manager with built-in cross-OS remediation actions. */
    public SetupManager(Path repoRoot, DashboardProcessStreamer streamer, SystemProbe systemProbe) {
        this(repoRoot, streamer, systemProbe, new SecretsStore(repoRoot));
    }

    /** Creates a setup manager with built-in remediation, service, hook, and mobile build actions. */
    public SetupManager(
            Path repoRoot,
            DashboardProcessStreamer streamer,
            SystemProbe systemProbe,
            SecretsStore secretsStore) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.streamer = streamer;
        this.secretsStore = secretsStore;
        register(new AutoPrepareSetupAction(systemProbe));
        register(new AppiumSetupAction(true, systemProbe));
        register(new AppiumSetupAction(false, systemProbe));
        register(new EmulatorSetupAction(true));
        register(new EmulatorSetupAction(false));
        register(new IosSimulatorSetupAction(true));
        register(new IosSimulatorSetupAction(false));
        register(new PlaywrightSetupAction());
        for (SetupAction extra : MobileRemediationActions.createAll()) {
            register(extra);
        }
        register(inlineAction("service-start", this::executeServiceStart));
        register(inlineAction("service-stop", this::executeServiceStop));
        register(inlineAction("run-hook", this::executeRunHook));
        register(inlineAction("build-mobile-app", this::executeBuildMobileApp));
    }

    /** Registers a {@link SetupAction} SPI implementation. */
    public void register(SetupAction action) {
        actions.put(action.actionId(), action);
    }

    /** Returns OS-tailored remediation steps and AI setup prompt. */
    public Map<String, Object> getSetupGuide() {
        String osFamily = HostEnvSupport.detectOsFamily();
        Map<String, List<Map<String, String>>> guides = new LinkedHashMap<>();
        guides.put("linux", List.of(
                step("jdk", "Install JDK 25", "sdk install java 25-tem || sudo apt-get install openjdk-25-jdk"),
                step("playwright", "Pre-warm Playwright browsers", "mvn -B exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args=\"install\""),
                step("android", "Android Emulator (API <= 36, swiftshader_indirect)", "emulator -avd <avd> -no-audio -no-boot-anim -gpu swiftshader_indirect"),
                step("appium", "Install & Start Appium 2/3", "npm install -g appium && appium driver install uiautomator2")));
        guides.put("macos", List.of(
                step("jdk", "Install JDK 25", "brew install --cask temurin@25"),
                step("ios", "Xcode & iOS Simulators", "sudo xcode-select -s /Applications/Xcode.app/Contents/Developer"),
                step("android", "Android SDK & API <= 36 AVD", "brew install --cask android-commandlinetools"),
                step("appium", "Install Appium + XCUITest + UiAutomator2", "npm install -g appium && appium driver install xcuitest uiautomator2")));
        guides.put("windows", List.of(
                step("jdk", "Install JDK 25", "winget install EclipseAdoptium.Temurin.25.JDK"),
                step("android", "Configure ANDROID_HOME", "setx ANDROID_HOME \"%LOCALAPPDATA%\\Android\\Sdk\""),
                step("appium", "Install & Start Appium", "npm install -g appium && appium driver install uiautomator2")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("osFamily", osFamily);
        out.put("availableActions", List.copyOf(actions.keySet()));
        out.put("guides", guides);
        out.put("currentGuide", guides.getOrDefault(osFamily, List.of()));
        out.put("aiPrompt", "Audit this SHAFT workstation for JDK 25, Maven/Gradle, Playwright, "
                + "Android API <= 36 AVD, iOS Simulator (macOS), and Appium, then run `shaft-cli dashboard --self-test`.");
        return out;
    }

    /**
     * Probes TCP loopback status ({@code 127.0.0.1:<tcpPort>}, 400ms timeout) for every
     * declarative service configured in {@code shaft-dashboard.yaml}.
     */
    public Map<String, Object> getServicesStatus() {
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repoRoot);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ServiceConfig svc : cfg.services()) {
            boolean running = svc.tcpPort() > 0 && isLoopbackPortOpen(svc.tcpPort(), SERVICE_PORT_TIMEOUT_MS);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", svc.id());
            row.put("label", svc.label());
            row.put("tcpPort", svc.tcpPort());
            row.put("running", running);
            row.put("hasStartCommand", !svc.startCommand().isEmpty());
            row.put("hasStopCommand", !svc.stopCommand().isEmpty());
            rows.add(row);
        }
        return Map.of("services", rows);
    }

    /** Validates and launches an allowlisted setup action asynchronously via SSE. */
    public Map<String, Object> executeAction(@Nullable Map<String, Object> body) {
        if (body == null) {
            throw new IllegalArgumentException("Setup action payload cannot be empty");
        }
        String rawAction = DashboardJson.str(body, "action", "").trim().toLowerCase(Locale.ROOT);
        String resolvedAction = actionAliases.getOrDefault(rawAction, rawAction);
        SetupAction action = actions.get(resolvedAction);
        if (action == null) {
            throw new IllegalArgumentException("Unsupported setup action: " + rawAction);
        }
        validateTokenField(body, "avd");
        validateTokenField(body, "avdName");
        validateDeviceNameField(body, "simDevice");
        validateTokenField(body, "simOs");
        validateTokenField(body, "platform");
        validateTokenField(body, "serviceId");
        validateTokenField(body, "hookId");
        validateTokenField(body, "buildTarget");
        validateTokenField(body, "confirm");
        validateSchemeField(body, "scheme");

        Map<String, Object> safeReq = new LinkedHashMap<>(body);
        DashboardProcessStreamer.TaskInfo task = streamer.startJavaTaskWithInfo(
                "Setup: " + rawAction,
                "setup",
                (info, log) -> action.execute(repoRoot, safeReq, log),
                null);
        return Map.of(
                "accepted", true,
                "action", rawAction,
                "taskId", task.id,
                "message", "Started setup action: " + rawAction);
    }

    private int executeServiceStart(Path root, Map<String, Object> request, Consumer<String> log)
            throws IOException {
        String serviceId = DashboardJson.str(request, "serviceId", "").trim();
        ServiceConfig svc = findConfiguredService(root, serviceId);
        if (svc == null) {
            log.accept("Unknown configured service: " + serviceId);
            return 1;
        }
        if (svc.startCommand().isEmpty()) {
            log.accept("No startCommand configured for service: " + svc.id());
            return 1;
        }
        if (svc.tcpPort() > 0 && isLoopbackPortOpen(svc.tcpPort(), SERVICE_PORT_TIMEOUT_MS)) {
            log.accept("Service '" + svc.label() + "' is already listening on 127.0.0.1:" + svc.tcpPort());
            return 0;
        }
        List<String> cmd = DashboardRunValidator.validateCommandArgs(svc.startCommand());
        if (svc.tcpPort() <= 0) {
            log.accept("Starting service '" + svc.label() + "': " + DashboardRunValidator.formatCommand(cmd));
            return runCaptureAndLog(root, cmd, 60, log);
        }
        return startDaemonService(root, svc, cmd, log);
    }

    private static int startDaemonService(
            Path root, ServiceConfig svc, List<String> cmd, Consumer<String> log) throws IOException {
        Path logFile = root.resolve("target/shaft-dashboard/service-" + svc.id() + ".log").normalize();
        Path logParent = logFile.getParent();
        if (logParent != null) {
            Files.createDirectories(logParent);
        }
        log.accept("Starting service '" + svc.label() + "' on 127.0.0.1:" + svc.tcpPort() + ": "
                + DashboardRunValidator.formatCommand(cmd));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(root.toFile());
        pb.redirectInput(DashboardProcessStreamer.nullInputRedirect());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
        pb.environment().putAll(HostEnvSupport.buildChildEnv(HostEnvSupport.detectOsFamily()));
        return awaitServiceReady(pb.start(), svc, log);
    }

    private static int awaitServiceReady(Process proc, ServiceConfig svc, Consumer<String> log) {
        try {
            for (int i = 0; i < 15; i++) {
                if (isLoopbackPortOpen(svc.tcpPort(), SERVICE_PORT_TIMEOUT_MS)) {
                    log.accept("Service '" + svc.label() + "' ready on 127.0.0.1:" + svc.tcpPort());
                    return 0;
                }
                if (!proc.isAlive() && proc.exitValue() != 0) {
                    log.accept("Service '" + svc.label() + "' exited early with code " + proc.exitValue());
                    return 1;
                }
                Thread.sleep(1000L);
            }
        } catch (InterruptedException e) {
            DashboardProcessStreamer.destroyProcessTree(proc);
            Thread.currentThread().interrupt();
            log.accept("Interrupted while waiting for service '" + svc.label() + "'.");
            return 1;
        }
        if (proc.isAlive()) {
            DashboardProcessStreamer.destroyProcessTree(proc);
        }
        log.accept("Timed out waiting for service '" + svc.label() + "' on 127.0.0.1:" + svc.tcpPort());
        return 1;
    }

    private int executeServiceStop(Path root, Map<String, Object> request, Consumer<String> log) {
        String serviceId = DashboardJson.str(request, "serviceId", "").trim();
        ServiceConfig svc = findConfiguredService(root, serviceId);
        if (svc == null) {
            log.accept("Unknown configured service: " + serviceId);
            return 1;
        }
        if (svc.stopCommand().isEmpty()) {
            log.accept("No stopCommand configured for service: " + svc.id());
            return 1;
        }
        List<String> cmd = DashboardRunValidator.validateCommandArgs(svc.stopCommand());
        log.accept("Stopping service '" + svc.label() + "': " + DashboardRunValidator.formatCommand(cmd));
        DashboardProcessStreamer.CommandResult res = DashboardProcessStreamer.execCapture(root, cmd, 30);
        if (!res.output().isBlank()) {
            log.accept(res.output());
        }
        return res.exitCode() == 0 ? 0 : 1;
    }

    private int executeRunHook(Path root, Map<String, Object> request, Consumer<String> log) {
        String hookId = DashboardJson.str(request, "hookId", "").trim();
        if (hookId.isEmpty()) {
            log.accept("hookId is required for run-hook action.");
            return 1;
        }
        try {
            PreflightHookRunner runner = new PreflightHookRunner(root, secretsStore);
            HookResult result = runner.runHookById(hookId, Map.of("refreshSessions", true));
            log.accept("[" + result.id() + "] " + result.severity().toUpperCase(Locale.ROOT) + ": " + result.message());
            return result.ok() ? 0 : 1;
        } catch (IllegalArgumentException e) {
            log.accept("Hook execution rejected: " + e.getMessage());
            return 1;
        }
    }

    private int executeBuildMobileApp(Path root, Map<String, Object> request, Consumer<String> log) {
        MobileConfig mobile = YamlConfigLoader.loadOrDefault(root).mobile();
        String platform = DashboardJson.str(request, "platform",
                DashboardJson.str(request, "buildTarget", "")).trim().toLowerCase(Locale.ROOT);
        if ("android".equals(platform)) {
            return buildAndroidApp(root, mobile, log);
        }
        if ("ios".equals(platform)) {
            return buildIosApp(root, mobile, DashboardJson.str(request, "scheme", "").trim(), log);
        }
        log.accept("Unsupported mobile build platform: '" + platform + "' (expected android or ios).");
        return 1;
    }

    private static int buildAndroidApp(Path root, MobileConfig mobile, Consumer<String> log) {
        String rawDir = mobile.androidBuildDir().trim();
        String task = mobile.androidBuildTask().trim();
        Path buildDir = resolveAndroidBuildDir(root, rawDir, task, log);
        if (buildDir == null) {
            return 1;
        }
        String gradleExe = DashboardRunValidator.resolveGradleExecutable(buildDir, HostEnvSupport.detectOsFamily());
        List<String> cmd = DashboardRunValidator.validateCommandArgs(List.of(gradleExe, task));
        log.accept("Building Android app in " + rawDir + ": " + DashboardRunValidator.formatCommand(cmd));
        return runCaptureAndLog(buildDir, cmd, 600, log);
    }

    private static @Nullable Path resolveAndroidBuildDir(
            Path root, String rawDir, String task, Consumer<String> log) {
        if (rawDir.isEmpty() || task.isEmpty()) {
            log.accept("mobile.androidBuildDir and mobile.androidBuildTask must be configured in shaft-dashboard.yaml.");
            return null;
        }
        if (!isSafeAndroidBuildConfig(root, rawDir, task)) {
            log.accept("Rejected unsafe Android build directory or Gradle task configuration.");
            return null;
        }
        Path buildDir = YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(root, rawDir);
        if (buildDir == null || !Files.isDirectory(buildDir)) {
            log.accept("Android build directory not found or rejected: " + rawDir);
            return null;
        }
        return buildDir;
    }

    private static boolean isSafeAndroidBuildConfig(Path root, String rawDir, String task) {
        return YamlConfigLoader.isSafeRepoOrSiblingPath(root, rawDir)
                && !task.contains("..")
                && SAFE_GRADLE_TASK.matcher(task).matches();
    }

    private static int buildIosApp(Path root, MobileConfig mobile, String requestedScheme, Consumer<String> log) {
        if (!"macos".equals(HostEnvSupport.detectOsFamily())) {
            log.accept("iOS simulator app builds require macOS with Xcode.");
            return 1;
        }
        String rawWorkspace = mobile.iosBuildWorkspace().trim();
        if (rawWorkspace.isEmpty() || !YamlConfigLoader.isSafeRepoOrSiblingPath(root, rawWorkspace)) {
            log.accept("mobile.iosBuildWorkspace is missing or invalid in shaft-dashboard.yaml.");
            return 1;
        }
        String scheme = resolveIosScheme(mobile, requestedScheme, log);
        if (scheme == null) {
            return 1;
        }
        Path wsPath = resolveExistingIosWorkspace(root, rawWorkspace, log);
        if (wsPath == null) {
            return 1;
        }
        Path workDir = wsPath.getParent() != null ? wsPath.getParent() : root;
        List<String> cmd = DashboardRunValidator.validateCommandArgs(List.of(
                "xcodebuild", "-workspace", wsPath.toString(), "-scheme", scheme, "-sdk", "iphonesimulator", "build"));
        log.accept("Building iOS simulator app (" + scheme + "): " + DashboardRunValidator.formatCommand(cmd));
        return runCaptureAndLog(workDir, cmd, 600, log);
    }

    private static @Nullable String resolveIosScheme(
            MobileConfig mobile, String requestedScheme, Consumer<String> log) {
        List<String> allowedSchemes = mobile.iosBuildSchemes();
        if (allowedSchemes.isEmpty()) {
            log.accept("mobile.iosBuildSchemes must declare at least one allowlisted scheme in shaft-dashboard.yaml.");
            return null;
        }
        String scheme = requestedScheme.isEmpty() ? allowedSchemes.getFirst() : requestedScheme;
        if (!allowedSchemes.contains(scheme)) {
            log.accept("Requested iOS scheme '" + scheme + "' is not in mobile.iosBuildSchemes allowlist.");
            return null;
        }
        return scheme;
    }

    private static @Nullable Path resolveExistingIosWorkspace(
            Path root, String rawWorkspace, Consumer<String> log) {
        Path wsPath = YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(root, rawWorkspace);
        if (wsPath == null || !Files.exists(wsPath)) {
            log.accept("iOS workspace not found or rejected: " + rawWorkspace);
            return null;
        }
        return wsPath;
    }

    private static int runCaptureAndLog(
            Path workDir, List<String> cmd, int timeoutSec, Consumer<String> log) {
        DashboardProcessStreamer.CommandResult res = DashboardProcessStreamer.execCapture(workDir, cmd, timeoutSec);
        if (!res.output().isBlank()) {
            log.accept(res.output());
        }
        return res.exitCode() == 0 ? 0 : 1;
    }

    private static @Nullable ServiceConfig findConfiguredService(Path root, String serviceId) {
        if (serviceId.isEmpty()) {
            return null;
        }
        for (ServiceConfig svc : YamlConfigLoader.loadOrDefault(root).services()) {
            if (serviceId.equals(svc.id())) {
                return svc;
            }
        }
        return null;
    }

    private static boolean isLoopbackPortOpen(int port, int timeoutMs) {
        if (port < 1 || port > 65535) {
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), timeoutMs);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static SetupAction inlineAction(String id, ActionBody body) {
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
    private interface ActionBody {
        int run(Path repoRoot, Map<String, Object> request, Consumer<String> log) throws Exception;
    }

    private static void validateDeviceNameField(Map<String, Object> body, String key) {
        Object raw = body.get(key);
        if (raw == null) {
            return;
        }
        String val = String.valueOf(raw).trim();
        if (!val.isEmpty() && (val.contains("..") || !DashboardRunValidator.SAFE_DEVICE_NAME.matcher(val).matches())) {
            throw new IllegalArgumentException("Invalid characters in setup parameter '" + key + "'");
        }
    }

    private static void validateTokenField(Map<String, Object> body, String key) {
        Object raw = body.get(key);
        if (raw == null) {
            return;
        }
        String val = String.valueOf(raw).trim();
        if (!val.isEmpty() && !DashboardRunValidator.SAFE_TOKEN.matcher(val).matches()) {
            throw new IllegalArgumentException("Invalid characters in setup parameter '" + key + "'");
        }
    }

    private static void validateSchemeField(Map<String, Object> body, String key) {
        Object raw = body.get(key);
        if (raw == null) {
            return;
        }
        String val = String.valueOf(raw).trim();
        if (!val.isEmpty() && (val.contains("..") || !SAFE_SCHEME_PARAM.matcher(val).matches())) {
            throw new IllegalArgumentException("Invalid characters in setup parameter '" + key + "'");
        }
    }

    private static Map<String, String> step(String id, String title, String command) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("title", title);
        m.put("command", command);
        return m;
    }
}
