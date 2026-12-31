package com.shaft.dashboard.runner;

import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.internal.HostEnvSupport;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Local mobile runtime lifecycle helpers for waiting on active {@code Auto-Prepare} tasks,
 * cleaning orphan Appium sessions, terminating stale macOS WebDriverAgent listeners on {@code :8100},
 * validating SDK-matched prebuilt WDA artifacts, reusing booted iOS Simulators, and safely restoring
 * configured repository paths after test execution.
 */
public final class LocalMobileLifecycle {

    /** Default local Appium server base URL. */
    public static final String DEFAULT_APPIUM_URL = "http://127.0.0.1:4723";

    private static final long DEFAULT_AUTO_PREPARE_WAIT_SEC = 180L;
    private static final long DEFAULT_AUTO_PREPARE_POLL_MS = 1000L;
    private static final String LSOF_PATH = "/usr/sbin/lsof";
    private static final Pattern LEADING_MAJOR = Pattern.compile("^\\s*(\\d+)");
    private static final Pattern NUMERIC_PID = Pattern.compile("^\\d+$");
    private static final HttpClient SHARED_HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    private LocalMobileLifecycle() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Waits up to 180 seconds for any active {@code Auto-Prepare} setup task in {@code streamer}
     * to finish before launching a local mobile run.
     *
     * @return {@code true} when clear to proceed, {@code false} when stopped, interrupted, or timed out
     */
    public static boolean waitForActiveAutoPrepare(
            DashboardProcessStreamer streamer,
            BooleanSupplier stoppedCheck,
            Consumer<String> log) {
        return waitForActiveAutoPrepare(
                streamer, stoppedCheck, DEFAULT_AUTO_PREPARE_WAIT_SEC, DEFAULT_AUTO_PREPARE_POLL_MS, log);
    }

    /**
     * Bounded wait for any active {@code Auto-Prepare} setup task in {@code streamer}.
     *
     * @return {@code true} when no {@code Auto-Prepare} task is running, {@code false} when stopped or timed out
     */
    public static boolean waitForActiveAutoPrepare(
            DashboardProcessStreamer streamer,
            BooleanSupplier stoppedCheck,
            long maxWaitSeconds,
            long pollIntervalMs,
            Consumer<String> log) {
        if (!hasRunningAutoPrepareTask(streamer)) {
            return true;
        }
        log.accept("Waiting for active Auto-Prepare setup task to finish before starting local mobile run...");
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(1L, maxWaitSeconds));
        long sleepMs = Math.max(10L, pollIntervalMs);
        while (hasRunningAutoPrepareTask(streamer)) {
            if (stoppedCheck.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                return false;
            }
            if (System.nanoTime() >= deadlineNanos) {
                log.accept("Timed out waiting for Auto-Prepare setup task after " + maxWaitSeconds + "s.");
                return false;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        log.accept("Auto-Prepare setup task finished; proceeding with local mobile run.");
        return true;
    }

    static boolean hasRunningAutoPrepareTask(DashboardProcessStreamer streamer) {
        for (Map<String, Object> task : streamer.listTasks()) {
            String kind = DashboardJson.str(task, "kind", "");
            String status = DashboardJson.str(task, "status", "");
            String name = DashboardJson.str(task, "name", "").toLowerCase(Locale.ROOT);
            if ("setup".equalsIgnoreCase(kind)
                    && "running".equalsIgnoreCase(status)
                    && name.contains("auto-prepare")) {
                return true;
            }
        }
        return false;
    }

    /** Cleans orphan Appium sessions at {@link #DEFAULT_APPIUM_URL} using the shared {@link HttpClient}. */
    public static int cleanupOrphanAppiumSessions(Consumer<String> log) {
        return cleanupOrphanAppiumSessions(DEFAULT_APPIUM_URL, log);
    }

    /** Cleans orphan Appium sessions at {@code baseUrl} using the shared {@link HttpClient}. */
    public static int cleanupOrphanAppiumSessions(String baseUrl, Consumer<String> log) {
        return cleanupOrphanAppiumSessions(SHARED_HTTP, baseUrl, log);
    }

    /**
     * Queries {@code GET /appium/sessions} (falling back to {@code GET /sessions} on 404/405)
     * and deletes each validated orphan session via {@code DELETE /session/<encodedId>}.
     * Fails soft silently when Appium is offline.
     *
     * @return number of remaining active sessions that could not be deleted, or {@code 0} when offline/all cleaned
     */
    public static int cleanupOrphanAppiumSessions(HttpClient http, String baseUrl, Consumer<String> log) {
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        HttpResponse<String> listResp = fetchSessionsResponse(http, normalized);
        if (listResp == null || listResp.statusCode() != 200) {
            return 0;
        }
        List<String> sessionIds = extractSessionIds(listResp.body());
        if (sessionIds.isEmpty()) {
            return 0;
        }
        int remaining = 0;
        int cleaned = 0;
        for (String id : sessionIds) {
            if (deleteAppiumSession(http, normalized, id)) {
                cleaned++;
            } else {
                remaining++;
            }
        }
        if (cleaned > 0) {
            log.accept("Cleaned " + cleaned + " orphan Appium session(s).");
        }
        return remaining;
    }

    private static @Nullable HttpResponse<String> fetchSessionsResponse(HttpClient http, String baseUrl) {
        try {
            HttpRequest primary = HttpRequest.newBuilder(URI.create(baseUrl + "/appium/sessions"))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<String> resp = http.send(primary, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 404 || resp.statusCode() == 405) {
                HttpRequest fallback = HttpRequest.newBuilder(URI.create(baseUrl + "/sessions"))
                        .timeout(Duration.ofSeconds(3))
                        .GET()
                        .build();
                return http.send(fallback, HttpResponse.BodyHandlers.ofString());
            }
            return resp;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean deleteAppiumSession(HttpClient http, String baseUrl, String sessionId) {
        String encoded = URLEncoder.encode(sessionId, StandardCharsets.UTF_8);
        try {
            HttpRequest del = HttpRequest.newBuilder(URI.create(baseUrl + "/session/" + encoded))
                    .timeout(Duration.ofSeconds(5))
                    .DELETE()
                    .build();
            HttpResponse<String> resp = http.send(del, HttpResponse.BodyHandlers.ofString());
            int status = resp.statusCode();
            return (status >= 200 && status < 300) || status == 404;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static List<String> extractSessionIds(@Nullable String body) {
        if (body == null || body.isBlank()) {
            return List.of();
        }
        try {
            Object parsed = DashboardJson.MAPPER.readValue(body, Object.class);
            List<?> rawList = unwrapSessionList(parsed);
            if (rawList == null) {
                return List.of();
            }
            Set<String> ids = new LinkedHashSet<>();
            for (Object item : rawList) {
                if (!(item instanceof Map<?, ?> m)) {
                    continue;
                }
                Map<String, Object> row = DashboardJson.asObjectMap(m);
                String candidate = DashboardJson.str(row, "id", "").trim();
                if (candidate.isEmpty()) {
                    candidate = DashboardJson.str(row, "sessionId", "").trim();
                }
                if (isValidSessionId(candidate)) {
                    ids.add(candidate);
                }
            }
            return new ArrayList<>(ids);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static @Nullable List<?> unwrapSessionList(@Nullable Object parsed) {
        if (parsed instanceof List<?> list) {
            return list;
        }
        if (parsed instanceof Map<?, ?> m) {
            Object val = m.get("value");
            if (val instanceof List<?> list) {
                return list;
            }
            Object sessions = m.get("sessions");
            if (sessions instanceof List<?> list) {
                return list;
            }
        }
        return null;
    }

    static boolean isValidSessionId(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        if (".".equals(id) || "..".equals(id)) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c < 0x20 || c == 0x7F || Character.isWhitespace(c) || c == '/' || c == '\\') {
                return false;
            }
        }
        return true;
    }

    /**
     * macOS-only stale WebDriverAgent listener cleanup on TCP port {@code :8100}.
     * Executes ONLY on {@code macos} AND ONLY when {@code activeAppiumSessions == 0}.
     * Kills only {@code xcodebuild}, {@code iproxy}, or executables whose basename contains
     * {@code webdriveragent}.
     *
     * @return count of terminated stale WDA listener processes
     */
    public static int cleanupStaleWdaPort(
            Path repoRoot, String osFamily, int activeAppiumSessions, Consumer<String> log) {
        if (!"macos".equals(osFamily) || activeAppiumSessions > 0) {
            return 0;
        }
        if (!Files.isExecutable(Paths.get(LSOF_PATH))) {
            return 0;
        }
        DashboardProcessStreamer.CommandResult lsofRes = DashboardProcessStreamer.execCapture(
                repoRoot, List.of(LSOF_PATH, "-nP", "-ti", "tcp:8100", "-sTCP:LISTEN"), 4);
        if (lsofRes.exitCode() != 0 || lsofRes.output().isBlank()) {
            return 0;
        }
        int killed = 0;
        for (String line : lsofRes.output().split("\\R", -1)) {
            if (tryTerminateWdaPid(repoRoot, line, log)) {
                killed++;
            }
        }
        return killed;
    }

    private static boolean tryTerminateWdaPid(Path repoRoot, String rawLine, Consumer<String> log) {
        String pid = rawLine.trim();
        if (!NUMERIC_PID.matcher(pid).matches()) {
            return false;
        }
        long pidVal;
        try {
            pidVal = Long.parseLong(pid);
        } catch (NumberFormatException e) {
            return false;
        }
        if (pidVal <= 1L) {
            return false;
        }
        DashboardProcessStreamer.CommandResult psRes = DashboardProcessStreamer.execCapture(
                repoRoot, List.of("ps", "-p", pid, "-o", "comm="), 3);
        if (psRes.exitCode() != 0 || !isKillableWdaProcess(psRes.output())) {
            return false;
        }
        if (!terminatePid(pidVal)) {
            return false;
        }
        log.accept("Terminated stale WDA listener on :8100 (pid=" + pid + ", comm="
                + psRes.output().trim() + ").");
        return true;
    }

    static boolean isKillableWdaProcess(@Nullable String commOutput) {
        if (commOutput == null || commOutput.isBlank()) {
            return false;
        }
        String firstLine = "";
        for (String line : commOutput.split("\\R", -1)) {
            if (!line.isBlank()) {
                firstLine = line.trim();
                break;
            }
        }
        if (firstLine.isEmpty()) {
            return false;
        }
        int slash = Math.max(firstLine.lastIndexOf('/'), firstLine.lastIndexOf('\\'));
        String base = (slash >= 0 ? firstLine.substring(slash + 1) : firstLine).toLowerCase(Locale.ROOT);
        return "xcodebuild".equals(base) || "iproxy".equals(base) || base.contains("webdriveragent");
    }

    private static boolean terminatePid(long pid) {
        return ProcessHandle.of(pid).map(ph -> {
            ph.destroy();
            if (ph.isAlive()) {
                try {
                    ph.onExit().get(500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    ph.destroyForcibly();
                    Thread.currentThread().interrupt();
                } catch (Exception ignored) {
                    ph.destroyForcibly();
                }
            }
            return true;
        }).orElse(false);
    }

    /**
     * Checks whether {@code derivedDataPath} contains a valid prebuilt {@code WebDriverAgentRunner-Runner.app}
     * and an {@code *.xctestrun} manifest matching the major iOS simulator SDK version in {@code simOs}.
     */
    public static boolean hasPrebuiltWda(@Nullable Path derivedDataPath, @Nullable String simOs) {
        if (derivedDataPath == null || !Files.isDirectory(derivedDataPath)) {
            return false;
        }
        Path productsDir = derivedDataPath.resolve("Build").resolve("Products");
        if (!Files.isDirectory(productsDir)) {
            return false;
        }
        return scanProductsForPrebuiltWda(productsDir, buildSdkPattern(simOs));
    }

    private static @Nullable Pattern buildSdkPattern(@Nullable String simOs) {
        String major = extractMajorVersion(simOs);
        if (major == null) {
            return null;
        }
        return Pattern.compile("iphonesimulator" + Pattern.quote(major) + "(?!\\d)", Pattern.CASE_INSENSITIVE);
    }

    private static boolean scanProductsForPrebuiltWda(Path productsDir, @Nullable Pattern sdkPattern) {
        boolean hasRunnerApp = false;
        boolean hasMatchingXctestrun = false;
        try (Stream<Path> walk = Files.walk(productsDir, 5)) {
            for (Path p : walk.toList()) {
                String name = DashboardJson.fileNameOf(p);
                if ("WebDriverAgentRunner-Runner.app".equals(name)) {
                    hasRunnerApp = true;
                } else if (isMatchingXctestrun(p, name, sdkPattern)) {
                    hasMatchingXctestrun = true;
                }
                if (hasRunnerApp && hasMatchingXctestrun) {
                    return true;
                }
            }
        } catch (IOException e) {
            return false;
        }
        return false;
    }

    private static boolean isMatchingXctestrun(Path path, String name, @Nullable Pattern sdkPattern) {
        if (!Files.isRegularFile(path) || !name.toLowerCase(Locale.ROOT).endsWith(".xctestrun")) {
            return false;
        }
        return sdkPattern == null || sdkPattern.matcher(name).find();
    }

    static @Nullable String extractMajorVersion(@Nullable String rawVersion) {
        if (rawVersion == null || rawVersion.isBlank()) {
            return null;
        }
        Matcher m = LEADING_MAJOR.matcher(rawVersion);
        return m.find() ? m.group(1) : null;
    }

    /**
     * Ensures a macOS iOS Simulator is booted (reusing an already-booted simulator when available)
     * and optionally installs {@code appPath} if present on disk.
     *
     * @return resolved simulator UDID or {@code null} when unavailable or non-macOS
     */
    public static @Nullable String ensureIosSimulatorReady(
            Path repoRoot,
            String osFamily,
            @Nullable String simDevice,
            @Nullable String simOs,
            @Nullable Path appPath,
            Consumer<String> log) {
        if (!"macos".equals(osFamily)) {
            return null;
        }
        String udid = findBootedSimulatorUdid(repoRoot, simDevice, simOs);
        if (udid != null) {
            log.accept("Reusing already-booted iOS Simulator: " + udid);
        } else {
            udid = bootAvailableSimulator(repoRoot, simDevice, simOs, log);
            if (udid == null) {
                return null;
            }
        }
        if (appPath != null && Files.exists(appPath)) {
            String absApp = appPath.toAbsolutePath().normalize().toString();
            if (absApp.indexOf('\0') < 0) {
                DashboardProcessStreamer.CommandResult inst = DashboardProcessStreamer.execCapture(
                        repoRoot, List.of("xcrun", "simctl", "install", udid, absApp), 60);
                if (inst.exitCode() == 0) {
                    log.accept("Installed iOS app onto simulator " + udid + ": " + absApp);
                } else {
                    log.accept("Warning: xcrun simctl install exited " + inst.exitCode() + " for " + absApp);
                }
            }
        }
        return udid;
    }

    private static @Nullable String findBootedSimulatorUdid(
            Path repoRoot, @Nullable String simDevice, @Nullable String simOs) {
        DashboardProcessStreamer.CommandResult res = DashboardProcessStreamer.execCapture(
                repoRoot, List.of("xcrun", "simctl", "list", "devices", "booted", "--json"), 8);
        if (res.exitCode() != 0 || res.output().isBlank()) {
            return null;
        }
        return selectBootedSimulatorUdid(res.output(), simDevice, simOs);
    }

    private static @Nullable String bootAvailableSimulator(
            Path repoRoot, @Nullable String simDevice, @Nullable String simOs, Consumer<String> log) {
        DashboardProcessStreamer.CommandResult avail = DashboardProcessStreamer.execCapture(
                repoRoot, List.of("xcrun", "simctl", "list", "devices", "available", "--json"), 8);
        if (avail.exitCode() != 0 || avail.output().isBlank()) {
            return null;
        }
        String udid = selectAvailableSimulatorUdid(avail.output(), simDevice, simOs);
        if (udid == null) {
            log.accept("No available iOS Simulator found via xcrun simctl.");
            return null;
        }
        DashboardProcessStreamer.CommandResult bootRes = DashboardProcessStreamer.execCapture(
                repoRoot, List.of("xcrun", "simctl", "boot", udid), 30);
        if (bootRes.exitCode() != 0 && !bootRes.output().contains("Booted")) {
            log.accept("Warning: xcrun simctl boot failed for " + udid + ": " + bootRes.output());
            return null;
        }
        DashboardProcessStreamer.CommandResult statusRes = DashboardProcessStreamer.execCapture(
                repoRoot, List.of("xcrun", "simctl", "bootstatus", udid, "-b"), 90);
        if (statusRes.exitCode() != 0) {
            log.accept("Warning: xcrun simctl bootstatus failed for " + udid + " (exit=" + statusRes.exitCode() + ").");
            return null;
        }
        log.accept("Booted iOS Simulator: " + udid);
        return udid;
    }

    private record SimCandidate(String udid, String name, String osVersion, boolean booted) {}

    static @Nullable String selectBootedSimulatorUdid(
            String bootedJson, @Nullable String simDevice, @Nullable String simOs) {
        List<SimCandidate> booted = parseSimulatorCandidates(bootedJson, true);
        return pickBestCandidate(booted, simDevice, simOs);
    }

    static @Nullable String selectAvailableSimulatorUdid(
            String availableJson, @Nullable String simDevice, @Nullable String simOs) {
        List<SimCandidate> available = parseSimulatorCandidates(availableJson, false);
        return pickBestCandidate(available, simDevice, simOs);
    }

    private static List<SimCandidate> parseSimulatorCandidates(String json, boolean bootedOnly) {
        if (json.isBlank()) {
            return List.of();
        }
        try {
            Map<String, Object> parsed = DashboardJson.parseObject(json);
            Map<String, Object> devices = DashboardJson.asObjectMap(parsed.get("devices"));
            List<SimCandidate> out = new ArrayList<>();
            for (Map.Entry<String, Object> entry : devices.entrySet()) {
                String osVer = parseRuntimeOsVersion(entry.getKey());
                if (!(entry.getValue() instanceof List<?> list)) {
                    continue;
                }
                for (Object item : list) {
                    if (!(item instanceof Map<?, ?> m)) {
                        continue;
                    }
                    Map<String, Object> dev = DashboardJson.asObjectMap(m);
                    if (!DashboardJson.bool(dev, "isAvailable", true)) {
                        continue;
                    }
                    String name = DashboardJson.str(dev, "name", "");
                    String udid = DashboardJson.str(dev, "udid", "").trim();
                    if (udid.isEmpty() || !name.toLowerCase(Locale.ROOT).contains("iphone")) {
                        continue;
                    }
                    boolean isBooted = "Booted".equalsIgnoreCase(DashboardJson.str(dev, "state", ""));
                    if (bootedOnly && !isBooted) {
                        continue;
                    }
                    out.add(new SimCandidate(udid, name, osVer, isBooted));
                }
            }
            out.sort(Comparator.comparing(SimCandidate::booted).reversed()
                    .thenComparing((a, b) -> HostEnvSupport.compareSemverDesc(a.osVersion(), b.osVersion()))
                    .thenComparing(SimCandidate::name));
            return out;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static @Nullable String pickBestCandidate(
            List<SimCandidate> candidates, @Nullable String simDevice, @Nullable String simOs) {
        if (candidates.isEmpty()) {
            return null;
        }
        String wantDev = trimOrEmpty(simDevice);
        String wantOs = trimOrEmpty(simOs);
        String exact = findExactCandidate(candidates, wantDev, wantOs);
        if (exact != null) {
            return exact;
        }
        String partial = findPartialCandidate(candidates, wantDev, wantOs);
        return partial != null ? partial : candidates.get(0).udid();
    }

    private static String trimOrEmpty(@Nullable String value) {
        return value == null ? "" : value.trim();
    }

    private static @Nullable String findExactCandidate(
            List<SimCandidate> candidates, String wantDev, String wantOs) {
        if (wantDev.isEmpty() || wantOs.isEmpty()) {
            return null;
        }
        return findFirstCandidate(candidates, c -> matchesDevice(c, wantDev) && matchesOs(c, wantOs));
    }

    private static @Nullable String findPartialCandidate(
            List<SimCandidate> candidates, String wantDev, String wantOs) {
        if (!wantDev.isEmpty()) {
            String byDev = findFirstCandidate(candidates, c -> matchesDevice(c, wantDev));
            if (byDev != null) {
                return byDev;
            }
        }
        if (!wantOs.isEmpty()) {
            return findFirstCandidate(candidates, c -> matchesOs(c, wantOs));
        }
        return null;
    }

    private static @Nullable String findFirstCandidate(
            List<SimCandidate> candidates, Predicate<SimCandidate> predicate) {
        for (SimCandidate c : candidates) {
            if (predicate.test(c)) {
                return c.udid();
            }
        }
        return null;
    }

    private static boolean matchesDevice(SimCandidate c, String requested) {
        return c.udid().equalsIgnoreCase(requested) || c.name().equalsIgnoreCase(requested);
    }

    private static boolean matchesOs(SimCandidate c, String requested) {
        return c.osVersion().equalsIgnoreCase(requested)
                || c.osVersion().startsWith(requested + ".");
    }

    private static String parseRuntimeOsVersion(String runtimeKey) {
        int idx = runtimeKey.indexOf("iOS-");
        if (idx >= 0) {
            return runtimeKey.substring(idx + 4).replace('-', '.');
        }
        return runtimeKey;
    }

    /**
     * Safely restores configured repository-relative paths via {@code git checkout -- <path>}
     * after test run completion, failure, or stop.
     *
     * @return list of validated relative paths for which restore was attempted
     */
    public static List<String> restorePostRunPaths(
            Path repoRoot, @Nullable List<String> rawPaths, Consumer<String> log) {
        if (rawPaths == null || rawPaths.isEmpty()) {
            return List.of();
        }
        Path normRoot = repoRoot.toAbsolutePath().normalize();
        List<String> restored = new ArrayList<>();
        for (String raw : rawPaths) {
            String safeRel = validateSafeRestorePath(normRoot, raw);
            if (safeRel == null) {
                log.accept("Skipped unsafe or missing postRunRestorePath: " + raw);
                continue;
            }
            DashboardProcessStreamer.CommandResult res = DashboardProcessStreamer.execCapture(
                    normRoot, List.of("git", "checkout", "--", safeRel), 10);
            if (res.exitCode() == 0) {
                restored.add(safeRel);
                log.accept("Restored post-run path via git checkout: " + safeRel);
            } else {
                log.accept("Warning: git checkout -- " + safeRel + " exited " + res.exitCode());
            }
        }
        return restored;
    }

    static @Nullable String validateSafeRestorePath(Path repoRoot, @Nullable String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return null;
        }
        String trimmed = rawPath.trim();
        if (hasUnsafeRestoreSyntax(trimmed)) {
            return null;
        }
        Path relPath = parseRelativeRestorePath(trimmed);
        if (relPath == null) {
            return null;
        }
        Path normRoot = repoRoot.toAbsolutePath().normalize();
        Path target = normRoot.resolve(relPath).normalize();
        if (!target.startsWith(normRoot) || target.equals(normRoot)) {
            return null;
        }
        return isContainedExistingRealPath(normRoot, target) ? trimmed : null;
    }

    private static boolean hasUnsafeRestoreSyntax(String trimmed) {
        return trimmed.startsWith("-")
                || trimmed.contains("..")
                || trimmed.contains("\\")
                || trimmed.indexOf('\0') >= 0
                || trimmed.startsWith("/");
    }

    private static @Nullable Path parseRelativeRestorePath(String trimmed) {
        try {
            Path relPath = Paths.get(trimmed);
            return relPath.isAbsolute() ? null : relPath;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean isContainedExistingRealPath(Path normRoot, Path target) {
        if (!Files.exists(target) || hasSymlinkInChain(normRoot, target)) {
            return false;
        }
        try {
            Path realRoot = normRoot.toRealPath();
            Path realTarget = target.toRealPath();
            return realTarget.startsWith(realRoot) && !realTarget.equals(realRoot);
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean hasSymlinkInChain(Path root, Path target) {
        Path cursor = target;
        while (cursor != null && !cursor.equals(root)) {
            if (Files.isSymbolicLink(cursor)) {
                return true;
            }
            cursor = cursor.getParent();
        }
        return false;
    }
}
