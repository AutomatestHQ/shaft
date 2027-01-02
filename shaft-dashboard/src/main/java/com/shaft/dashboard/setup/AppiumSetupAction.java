package com.shaft.dashboard.setup;

import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.internal.HostEnvSupport;
import com.shaft.dashboard.probe.SystemProbe;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * Starts or stops the local Appium server on {@code 127.0.0.1:4723} across Windows and POSIX hosts,
 * always enabling {@code --log-timestamp} and explicit {@code --log-level} for deterministic diagnostics.
 */
public final class AppiumSetupAction implements SetupAction {

    /** Repo-relative path to the local Appium server log managed by {@code shaft-dashboard}. */
    public static final String APPIUM_LOG_REL_PATH = "target/shaft-dashboard/appium-4723.log";

    static final String DEFAULT_APPIUM_URL = "http://127.0.0.1:4723";

    static final String SESSION_OVERRIDE_PROPERTY = "dashboard.appiumSessionOverride";
    static final String SESSION_OVERRIDE_ENV = "SHAFT_DASHBOARD_APPIUM_SESSION_OVERRIDE";

    private final boolean start;
    private final SystemProbe systemProbe;
    private final String appiumBaseUrl;

    AppiumSetupAction(boolean start, SystemProbe systemProbe) {
        this(start, systemProbe, DEFAULT_APPIUM_URL);
    }

    AppiumSetupAction(boolean start, SystemProbe systemProbe, String appiumBaseUrl) {
        this.start = start;
        this.systemProbe = systemProbe;
        this.appiumBaseUrl = appiumBaseUrl;
    }

    /**
     * Ensures a local Appium server is listening on {@code 127.0.0.1:4723}, launching it with
     * timestamped logs when absent.
     *
     * @param repoRoot repository root hosting {@value #APPIUM_LOG_REL_PATH}
     * @param verbose  {@code true} to launch Appium with {@code --log-level debug} instead of {@code info:info}
     * @param log      progress log sink
     * @return {@code 0} when Appium is ready, non-zero otherwise
     */
    public static int ensureRunning(Path repoRoot, boolean verbose, Consumer<String> log)
            throws IOException, InterruptedException {
        String osFamily = HostEnvSupport.detectOsFamily();
        return ensureRunning(
                repoRoot,
                DEFAULT_APPIUM_URL,
                HostEnvSupport.resolveExecutable(osFamily, "appium"),
                verbose,
                log);
    }

    /**
     * Ensures an Appium server is listening at {@code appiumBaseUrl}, optionally launching {@code appiumBin}
     * when absent. Passing {@code null} for {@code appiumBin} probes {@code appiumBaseUrl} without spawning
     * a host process (used by isolated unit tests).
     */
    public static int ensureRunning(
            Path repoRoot,
            String appiumBaseUrl,
            @org.jspecify.annotations.Nullable String appiumBin,
            boolean verbose,
            Consumer<String> log)
            throws IOException, InterruptedException {
        SystemProbe probe = new SystemProbe(repoRoot);
        AppiumSetupAction action = new AppiumSetupAction(true, probe, appiumBaseUrl);
        return action.startAppiumWithUrl(
                repoRoot, HostEnvSupport.detectOsFamily(), appiumBaseUrl, appiumBin, verbose, log);
    }

    @Override
    public String actionId() {
        return start ? "start-appium" : "stop-appium";
    }

    @Override
    public int execute(Path repoRoot, Map<String, Object> request, Consumer<String> log) throws Exception {
        String osFamily = HostEnvSupport.detectOsFamily();
        boolean verbose = DashboardJson.bool(request, "verboseMobileLogs", false);
        return start ? startAppium(repoRoot, osFamily, verbose, log) : stopAppium(repoRoot, osFamily, log);
    }

    int startAppium(Path repoRoot, String osFamily, Consumer<String> log) throws IOException, InterruptedException {
        return startAppium(repoRoot, osFamily, false, log);
    }

    int startAppium(Path repoRoot, String osFamily, boolean verbose, Consumer<String> log)
            throws IOException, InterruptedException {
        return startAppiumWithUrl(
                repoRoot, osFamily, appiumBaseUrl,
                HostEnvSupport.resolveExecutable(osFamily, "appium"), verbose, log);
    }

    int startAppiumWithUrl(
            Path repoRoot,
            String osFamily,
            String appiumUrl,
            @org.jspecify.annotations.Nullable String appiumBin,
            Consumer<String> log) throws IOException, InterruptedException {
        return startAppiumWithUrl(repoRoot, osFamily, appiumUrl, appiumBin, false, log);
    }

    int startAppiumWithUrl(
            Path repoRoot,
            String osFamily,
            String appiumUrl,
            @org.jspecify.annotations.Nullable String appiumBin,
            boolean verbose,
            Consumer<String> log) throws IOException, InterruptedException {
        Map<String, Object> status = systemProbe.probeAppiumStatus(appiumUrl);
        if (Boolean.TRUE.equals(status.get("ready"))) {
            if (verbose) {
                log.accept("Appium is already listening on 127.0.0.1:4723 (reusing externally-started server; managed flags such as --session-override and --relaxed-security may not be active, and restart Appium to switch an existing server to --log-level debug).");
            } else {
                log.accept("Appium is already listening on 127.0.0.1:4723 (reusing externally-started server; managed flags such as --session-override and --relaxed-security may not be active).");
            }
            return 0;
        }
        if (appiumBin == null) {
            log.accept("Appium executable not found on PATH. Install via `npm install -g appium`.");
            return 1;
        }
        List<String> cmd = buildStartCommand(osFamily, appiumBin, verbose);
        Path logFile = repoRoot.resolve(APPIUM_LOG_REL_PATH).normalize();
        Path logParent = logFile.getParent();
        if (logParent != null) {
            Files.createDirectories(logParent);
        }
        log.accept("Starting Appium server: " + String.join(" ", cmd) + " (log: " + APPIUM_LOG_REL_PATH + ")");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(repoRoot.toFile());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
        pb.environment().putAll(HostEnvSupport.buildChildEnv(osFamily));
        Process proc = pb.start();
        for (int i = 0; i < 15; i++) {
            if (Boolean.TRUE.equals(systemProbe.probeAppiumStatus(appiumUrl).get("ready"))) {
                log.accept("Appium ready at http://127.0.0.1:4723");
                return 0;
            }
            if (!proc.isAlive()) {
                log.accept("Appium exited early with code " + proc.exitValue());
                return 1;
            }
            Thread.sleep(1000L);
        }
        proc.destroyForcibly();
        log.accept("Timed out waiting for Appium on 127.0.0.1:4723.");
        return 1;
    }

    static List<String> buildStopCommand(String osFamily) {
        return "windows".equals(osFamily)
                ? List.of("powershell", "-NoProfile", "-Command",
                        "Get-NetTCPConnection -LocalPort 4723 -ErrorAction SilentlyContinue "
                                + "| Select-Object -ExpandProperty OwningProcess -Unique "
                                + "| ForEach-Object { Stop-Process -Id $_ -Force -ErrorAction SilentlyContinue }")
                : List.of("pkill", "-f", "appium.*4723");
    }

    static int stopAppium(Path repoRoot, String osFamily, Consumer<String> log) {
        return stopAppium(repoRoot, osFamily, log,
                (dir, cmd) -> DashboardProcessStreamer.execCapture(dir, cmd, 5));
    }

    static int stopAppium(
            Path repoRoot,
            String osFamily,
            Consumer<String> log,
            BiFunction<Path, List<String>, DashboardProcessStreamer.CommandResult> executor) {
        List<String> cmd = buildStopCommand(osFamily);
        DashboardProcessStreamer.CommandResult res = executor.apply(repoRoot, cmd);
        log.accept("Stop Appium signal issued (exit=" + res.exitCode() + ").");
        return 0;
    }

    static boolean isSessionOverrideEnabled() {
        String raw = System.getProperty(SESSION_OVERRIDE_PROPERTY);
        if (raw == null || raw.isBlank()) {
            raw = System.getenv(SESSION_OVERRIDE_ENV);
        }
        if (raw == null || raw.isBlank()) {
            return true;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return !("false".equals(normalized) || "0".equals(normalized) || "no".equals(normalized));
    }

    static List<String> buildStartCommand(String osFamily, String appiumBin) {
        return buildStartCommand(osFamily, appiumBin, new AppiumStartOptions(false, isSessionOverrideEnabled()));
    }

    static List<String> buildStartCommand(String osFamily, String appiumBin, boolean verbose) {
        return buildStartCommand(osFamily, appiumBin, new AppiumStartOptions(verbose, isSessionOverrideEnabled()));
    }

    static List<String> buildStartCommand(String osFamily, String appiumBin, AppiumStartOptions options) {
        String logLevel = options.verbose() ? "debug" : "info:info";
        String lower = appiumBin.toLowerCase(Locale.ROOT);
        List<String> cmd = new ArrayList<>();
        if (lower.endsWith(".js")) {
            String node = HostEnvSupport.resolveExecutable(osFamily, "node");
            cmd.add(node != null ? node : "node");
            cmd.add(appiumBin);
        } else if ("windows".equals(osFamily) && (lower.endsWith(".cmd") || lower.endsWith(".bat"))) {
            cmd.add("cmd");
            cmd.add("/c");
            cmd.add(appiumBin);
        } else {
            cmd.add(appiumBin);
        }
        cmd.add("--address");
        cmd.add("127.0.0.1");
        cmd.add("--port");
        cmd.add("4723");
        cmd.add("--relaxed-security");
        if (options.sessionOverride()) {
            cmd.add("--session-override");
        }
        cmd.add("--base-path");
        cmd.add("/");
        cmd.add("--log-timestamp");
        cmd.add("--log-level");
        cmd.add(logLevel);
        return List.copyOf(cmd);
    }

    record AppiumStartOptions(boolean verbose, boolean sessionOverride) {
    }
}
