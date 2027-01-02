package com.shaft.dashboard.runner;

import com.shaft.dashboard.cloud.CloudTargetResolver;
import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.hooks.HookResult;
import com.shaft.dashboard.hooks.PreflightHookRunner;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.internal.DashboardProcessStreamer.TaskInfo;
import com.shaft.dashboard.internal.DashboardRunValidator;
import com.shaft.dashboard.internal.HostEnvSupport;
import com.shaft.dashboard.results.ResultInspector;
import com.shaft.dashboard.results.RunArchiver;
import com.shaft.dashboard.secrets.SecretsStore;
import com.shaft.dashboard.setup.AppiumSetupAction;
import org.jspecify.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Builds validated Maven/Gradle execution plans via {@link ExecutionPlanBuilder} and
 * {@link TargetProvider}, enforces the single-run atomic lock, streams secret-redacted logs,
 * supports failed-test reruns, and archives completed results into {@code target/run-archive/}.
 */
public final class TestRunner {

    static final String LAST_RUN_APPIUM_LOG_REL = "target/shaft-dashboard/last-run-appium.log";
    static final String MOBILE_PREFLIGHT_LOG_REL = "target/shaft-dashboard/mobile-preflight.log";
    static final int MAX_DIAGNOSTIC_LOG_BYTES = 2 * 1024 * 1024;
    private static final long PREFLIGHT_CACHE_TTL_MS = 20_000L;
    private static final Path MACOS_CAFFEINATE = Paths.get("/usr/bin/caffeinate");

    private record CachedPreflight(long fetchedAtMs, List<HookResult> results) {}

    private record LocalMobilePrep(boolean ready, @Nullable String resolvedUdid) {}

    record RunContext(String platform, String target, Map<String, Object> params) {
        boolean isLocalMobile() {
            return "local".equals(target) && ("android".equals(platform) || "ios".equals(platform));
        }

        boolean verboseMobileLogs() {
            return DashboardJson.bool(params, "verboseMobileLogs", false);
        }

        boolean isCloud() {
            return !"local".equals(target);
        }
    }

    private final Path repoRoot;
    private final DashboardProcessStreamer streamer;
    private final ResultInspector resultInspector;
    private final RunArchiver runArchiver = new RunArchiver();
    private final TargetProvider targetProvider;
    private final ExecutionPlanBuilder planBuilder;
    private final PreflightHookRunner hookRunner;
    private final UnaryOperator<String> redactor;
    private final String mobileHostOsFamily;
    private final String appiumBaseUrl;
    private final CloudSessionLifecycle cloudSessionLifecycle;
    private final Map<String, CachedPreflight> preflightCache = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Map<String, Object> lastRunParams = Map.of(
            "testScope", "all",
            "targetPlatform", "web",
            "browser", "chrome");

    /** Creates a test runner bound to {@code repoRoot} with default target/plan/hook services. */
    public TestRunner(Path repoRoot, DashboardProcessStreamer streamer) {
        this(repoRoot, streamer, new ResultInspector(repoRoot), new SecretsStore(repoRoot));
    }

    /** Creates a test runner sharing an existing {@link ResultInspector} and {@link SecretsStore}. */
    public TestRunner(
            Path repoRoot,
            DashboardProcessStreamer streamer,
            ResultInspector resultInspector,
            SecretsStore secretsStore) {
        this(repoRoot, streamer, resultInspector,
                new DefaultTargetProvider(new CloudTargetResolver(secretsStore), secretsStore),
                new DefaultExecutionPlanBuilder(resultInspector),
                new PreflightHookRunner(repoRoot, secretsStore),
                HostEnvSupport.detectOsFamily(),
                secretsStore::redact,
                LocalMobileLifecycle.DEFAULT_APPIUM_URL,
                new CloudSessionLifecycle(secretsStore));
    }

    /** Creates a test runner with explicit SPI implementations. */
    public TestRunner(
            Path repoRoot,
            DashboardProcessStreamer streamer,
            ResultInspector resultInspector,
            TargetProvider targetProvider,
            ExecutionPlanBuilder planBuilder,
            PreflightHookRunner hookRunner) {
        this(repoRoot, streamer, resultInspector, targetProvider, planBuilder, hookRunner,
                HostEnvSupport.detectOsFamily(),
                UnaryOperator.identity(),
                LocalMobileLifecycle.DEFAULT_APPIUM_URL,
                new CloudSessionLifecycle(new SecretsStore(repoRoot)));
    }

    TestRunner(
            Path repoRoot,
            DashboardProcessStreamer streamer,
            ResultInspector resultInspector,
            TargetProvider targetProvider,
            ExecutionPlanBuilder planBuilder,
            PreflightHookRunner hookRunner,
            String mobileHostOsFamily) {
        this(repoRoot, streamer, resultInspector, targetProvider, planBuilder, hookRunner,
                mobileHostOsFamily,
                UnaryOperator.identity(),
                LocalMobileLifecycle.DEFAULT_APPIUM_URL,
                new CloudSessionLifecycle(new SecretsStore(repoRoot)));
    }

    TestRunner(
            Path repoRoot,
            DashboardProcessStreamer streamer,
            ResultInspector resultInspector,
            TargetProvider targetProvider,
            ExecutionPlanBuilder planBuilder,
            PreflightHookRunner hookRunner,
            String mobileHostOsFamily,
            UnaryOperator<String> redactor) {
        this(repoRoot, streamer, resultInspector, targetProvider, planBuilder, hookRunner,
                mobileHostOsFamily,
                redactor,
                LocalMobileLifecycle.DEFAULT_APPIUM_URL,
                new CloudSessionLifecycle(new SecretsStore(repoRoot)));
    }

    TestRunner(
            Path repoRoot,
            DashboardProcessStreamer streamer,
            ResultInspector resultInspector,
            TargetProvider targetProvider,
            ExecutionPlanBuilder planBuilder,
            PreflightHookRunner hookRunner,
            String mobileHostOsFamily,
            String appiumBaseUrl,
            CloudSessionLifecycle cloudSessionLifecycle) {
        this(repoRoot, streamer, resultInspector, targetProvider, planBuilder, hookRunner,
                mobileHostOsFamily,
                UnaryOperator.identity(),
                appiumBaseUrl,
                cloudSessionLifecycle);
    }

    TestRunner(
            Path repoRoot,
            DashboardProcessStreamer streamer,
            ResultInspector resultInspector,
            TargetProvider targetProvider,
            ExecutionPlanBuilder planBuilder,
            PreflightHookRunner hookRunner,
            String mobileHostOsFamily,
            UnaryOperator<String> redactor,
            String appiumBaseUrl,
            CloudSessionLifecycle cloudSessionLifecycle) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.streamer = streamer;
        this.resultInspector = resultInspector;
        this.targetProvider = targetProvider;
        this.planBuilder = planBuilder;
        this.hookRunner = hookRunner;
        this.mobileHostOsFamily = mobileHostOsFamily;
        this.redactor = redactor != null ? redactor : UnaryOperator.identity();
        this.appiumBaseUrl = appiumBaseUrl;
        this.cloudSessionLifecycle = cloudSessionLifecycle;
    }

    /** Returns the run archiver used for archiving and pruning {@code target/run-archive/}. */
    public RunArchiver getRunArchiver() {
        return runArchiver;
    }

    /** Clears cached preflight hook results (e.g., when secrets or session tokens update). */
    public void clearPreflightCache() {
        preflightCache.clear();
    }

    /** Resolves local-first target recommendations for the given platform. */
    public Map<String, Object> resolveRecommendedTarget(@Nullable String rawPlatform) {
        String platform = DashboardRunValidator.normalizePlatform(rawPlatform);
        if (targetProvider instanceof DefaultTargetProvider dtp) {
            return dtp.resolveRecommendedTarget(repoRoot, platform);
        }
        return targetProvider.resolveTarget(repoRoot, platform, "local");
    }

    /** Validates a run configuration and builds the exact Maven/Gradle argv preview. */
    public Map<String, Object> preview(@Nullable Map<String, Object> params) {
        return planBuilder.buildPlan(repoRoot, params, targetProvider);
    }

    private Map<String, Object> buildMaterializedPlan(@Nullable Map<String, Object> params) {
        Map<String, Object> materialized = new LinkedHashMap<>(params != null ? params : Map.of());
        materialized.put("_materializeTransientSuite", true);
        return planBuilder.buildPlan(repoRoot, materialized, targetProvider);
    }

    private List<HookResult> runPreflightHooksCached(Map<String, Object> params) {
        String cacheKey = DashboardRunValidator.normalizePlatform(DashboardJson.str(params, "targetPlatform", "web"))
                + ":" + DashboardRunValidator.normalizeTarget(DashboardJson.str(params, "target", "local"));
        long now = System.currentTimeMillis();
        CachedPreflight cached = preflightCache.get(cacheKey);
        if (cached != null && (now - cached.fetchedAtMs()) < PREFLIGHT_CACHE_TTL_MS) {
            return cached.results();
        }
        List<HookResult> results = hookRunner.runAll(params);
        if (results.stream().allMatch(HookResult::ok)) {
            preflightCache.put(cacheKey, new CachedPreflight(now, results));
        }
        return results;
    }

    /** Atomically reserves the active run slot and launches an asynchronous test run. */
    public Map<String, Object> startRun(@Nullable Map<String, Object> params) {
        if (!streamer.tryReserveTestRun()) {
            throw new IllegalStateException(
                    "A test run is already active. Wait for it to finish or stop it from Live Console.");
        }
        boolean handedOff = false;
        try {
            Map<String, Object> plan = buildMaterializedPlan(params);
            if (!Boolean.TRUE.equals(plan.get("suiteValid"))
                    || !Boolean.TRUE.equals(plan.get("canExecuteLocally"))) {
                throw new IllegalArgumentException("Cannot run invalid configuration: " + plan.get("warnings"));
            }
            Map<String, Object> safeParams = params != null ? params : Map.of();
            List<HookResult> hooks = runPreflightHooksCached(safeParams);
            List<HookResult> blockers = hooks.stream()
                    .filter(h -> !h.ok() && "error".equalsIgnoreCase(h.severity()))
                    .toList();
            if (!blockers.isEmpty()) {
                throw new IllegalArgumentException("Preflight hook failed: " + blockers.get(0).message());
            }
            List<String> execCmd = DashboardRunValidator.validateCommandArgs(
                    DashboardJson.asStringList(plan.get("cmdArgs")));
            String scope = String.valueOf(plan.get("testScope"));
            String scopeId = String.valueOf(plan.getOrDefault("scopeId", ""));
            String platform = String.valueOf(plan.get("targetPlatform"));
            String target = DashboardRunValidator.normalizeTarget(
                    DashboardJson.str(plan, "target", "local"));
            boolean autoAllure = Boolean.TRUE.equals(plan.get("autoAllure"));
            if (!"failed".equals(scope) && params != null) {
                this.lastRunParams = new LinkedHashMap<>(params);
            }
            String label = buildRunLabel(scope, scopeId, platform);
            RunContext runCtx = new RunContext(platform, target, new LinkedHashMap<>(safeParams));
            TaskInfo task = launchSingleTask(label, execCmd, scope, scopeId, runCtx, autoAllure, hooks);
            handedOff = true;
            return Map.of(
                    "accepted", true,
                    "taskId", task.id,
                    "buildTool", String.valueOf(plan.getOrDefault("buildTool", "maven")),
                    "message", "Started " + label);
        } finally {
            if (!handedOff) {
                streamer.releaseTestRunReservation();
            }
        }
    }

    private TaskInfo launchSingleTask(
            String label,
            List<String> execCmd,
            String scope,
            String scopeId,
            RunContext runCtx,
            boolean autoAllure,
            List<HookResult> hooks) {
        String archiveTag = "suite".equals(scope) || "group".equals(scope) || "feature".equals(scope)
                ? sanitizeTag(scopeId)
                : scope;
        return streamer.startReservedTestTask(
                label,
                (taskInfo, log) -> executeRunBody(taskInfo, execCmd, runCtx, log, hooks),
                () -> finalizeSingleRun(archiveTag, runCtx.platform(), autoAllure));
    }

    private int executeRunBody(
            TaskInfo taskInfo,
            List<String> execCmd,
            RunContext runCtx,
            Consumer<String> log,
            List<HookResult> hooks)
            throws IOException {
        if (isStopped(taskInfo)) {
            return 130;
        }
        Set<String> ownedCloudSessions = java.util.concurrent.ConcurrentHashMap.newKeySet();
        int exitCode = 1;
        Path appiumLog = repoRoot.resolve(AppiumSetupAction.APPIUM_LOG_REL_PATH).normalize();
        long appiumStartOffset = captureAppiumOffsetIfLocalMobile(runCtx, appiumLog);
        boolean diagnosticsFinalized = false;
        try {
            long preStart = System.currentTimeMillis();
            logPreflightWarnings(hooks, log);
            LocalMobilePrep prep = prepareLocalMobileRun(taskInfo, runCtx, log);
            if (!prep.ready()) {
                exitCode = 130;
                return exitCode;
            }
            List<String> effectiveCmd = applyLocalMobileCommandAndPreflight(execCmd, runCtx, prep.resolvedUdid());
            cleanRunResultDirs(log);
            taskInfo.preflightDurationSec = elapsedSec(preStart);

            List<String> runCmd = withExecutionOriginAndRunId(effectiveCmd, taskInfo.id);
            Consumer<String> lineSink = runCtx.isCloud()
                    ? line -> {
                        CloudSessionLifecycle.captureSessionIds(line, ownedCloudSessions);
                        log.accept(line);
                    }
                    : log;
            long execStart = System.currentTimeMillis();
            int rc = runStreamingProcess(taskInfo, runCmd, "", lineSink);
            taskInfo.execDurationSec = elapsedSec(execStart);
            if (isStopped(taskInfo)) {
                exitCode = 130;
                return exitCode;
            }
            ResultInspector.RunOutcome outcome = resultInspector.summarizeWorkspaceOutcome();
            recordOutcome(taskInfo, outcome, log);
            exitCode = computeRunExitCode(rc, outcome);
            diagnosticsFinalized = maybeFinalizeLocalMobileDiagnostics(
                    appiumLog, appiumStartOffset, runCtx, prep.resolvedUdid(), exitCode, outcome, log);
            return exitCode;
        } finally {
            sliceAppiumLogIfNeeded(runCtx, diagnosticsFinalized, appiumLog, appiumStartOffset);
            if (isStopped(taskInfo) && runCtx.isCloud() && !ownedCloudSessions.isEmpty()) {
                cloudSessionLifecycle.terminateOwnedCloudSessions(
                        runCtx.target(), runCtx.platform(), Set.copyOf(ownedCloudSessions), log);
            }
            cleanupLocalMobileAfterFailureOrStop(taskInfo, runCtx, exitCode, log);
            restoreConfiguredPostRunPaths(log);
        }
    }

    private static void logPreflightWarnings(List<HookResult> hooks, Consumer<String> log) {
        for (HookResult hr : hooks) {
            if (!hr.ok()) {
                log.accept("[preflight:" + hr.id() + "] " + hr.severity().toUpperCase(java.util.Locale.ROOT)
                        + ": " + hr.message());
            }
        }
    }

    private static long captureAppiumOffsetIfLocalMobile(RunContext runCtx, Path appiumLog) {
        return runCtx.isLocalMobile() ? currentFileSize(appiumLog) : 0L;
    }

    private List<String> applyLocalMobileCommandAndPreflight(
            List<String> execCmd, RunContext runCtx, @Nullable String resolvedUdid) {
        if (!runCtx.isLocalMobile()) {
            return execCmd;
        }
        List<String> effectiveCmd = injectBootedSimulatorUdid(execCmd, resolvedUdid);
        writeMobilePreflightLog(
                repoRoot.resolve(MOBILE_PREFLIGHT_LOG_REL).normalize(),
                runCtx, resolvedUdid, effectiveCmd, redactor);
        return effectiveCmd;
    }

    private static int computeRunExitCode(int rc, ResultInspector.RunOutcome outcome) {
        if (rc != 0) {
            return rc;
        }
        return outcome.hasFailures() ? 1 : 0;
    }

    private boolean maybeFinalizeLocalMobileDiagnostics(
            Path appiumLog,
            long appiumStartOffset,
            RunContext runCtx,
            @Nullable String resolvedUdid,
            int exitCode,
            ResultInspector.RunOutcome outcome,
            Consumer<String> log) {
        if (!runCtx.isLocalMobile()) {
            return false;
        }
        finalizeLocalMobileDiagnostics(appiumLog, appiumStartOffset, runCtx, resolvedUdid, exitCode, outcome, log);
        return true;
    }

    private void sliceAppiumLogIfNeeded(
            RunContext runCtx, boolean diagnosticsFinalized, Path appiumLog, long appiumStartOffset) {
        if (runCtx.isLocalMobile() && !diagnosticsFinalized) {
            sliceAppiumLog(
                    appiumLog,
                    appiumStartOffset,
                    repoRoot.resolve(LAST_RUN_APPIUM_LOG_REL).normalize(),
                    redactor,
                    MAX_DIAGNOSTIC_LOG_BYTES);
        }
    }

    private void finalizeSingleRun(String archiveTag, String platform, boolean autoAllure) {
        TaskInfo latest = findActiveOrLastTestTask();
        if (latest != null && "stopped".equals(latest.status)) {
            return;
        }
        long archStart = System.currentTimeMillis();
        String clsSummary = resultInspector.formatClassificationSummary(
                repoRoot.resolve("target/surefire-reports"),
                resultInspector.resolveWorkspaceAllureDir());
        if (!clsSummary.isBlank()) {
            streamer.logSystem("Result summary: " + clsSummary);
        }
        String archived = runArchiver.archiveRunResults(repoRoot, archiveTag, platform, streamer::logSystem);
        if (latest != null) {
            latest.archiveDurationSec = elapsedSec(archStart);
            if (archived != null && !archived.isEmpty()) {
                latest.addArchivedFolder(archived);
                streamer.logSystem("Archived run results -> target/run-archive/" + archived);
            }
        }
        if (autoAllure) {
            long alStart = System.currentTimeMillis();
            Instant minResultTimestamp = latest != null
                    ? Instant.ofEpochMilli((latest.startedEpochMs / 1000L) * 1000L)
                    : null;
            ResultInspector.generateAllureReport(repoRoot, null, minResultTimestamp, streamer::logSystem);
            if (latest != null) {
                latest.allureDurationSec = elapsedSec(alStart);
            }
        }
    }

    private @Nullable TaskInfo findActiveOrLastTestTask() {
        List<Map<String, Object>> recent = streamer.listTasks();
        for (Map<String, Object> m : recent) {
            if ("test-run".equals(m.get("kind"))) {
                return streamer.getTask(String.valueOf(m.get("id")));
            }
        }
        return null;
    }

    /** Re-runs failed tests from {@code target/surefire-reports/testng-failed.xml}. */
    public Map<String, Object> reRunFailed(@Nullable Map<String, Object> overrideParams) {
        if (!resultInspector.hasFailedSuite()) {
            throw new IllegalArgumentException(
                    "No failed suite found at target/surefire-reports/testng-failed.xml — run a suite with failures first.");
        }
        Map<String, Object> merged = new LinkedHashMap<>(this.lastRunParams);
        if (overrideParams != null) {
            merged.putAll(overrideParams);
        }
        merged.put("testScope", "failed");
        return startRun(merged);
    }

    /** Previews a sequential multi-suite/class batch execution plan. */
    public Map<String, Object> previewBatch(@Nullable Map<String, Object> params) {
        List<String> items = DashboardRunValidator.extractBatchItems(params);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("Select at least one suite or class in batchItems.");
        }
        List<Map<String, Object>> itemPlans = new ArrayList<>();
        List<String> allWarnings = new ArrayList<>();
        for (String item : items) {
            Map<String, Object> p = preview(buildBatchItemParams(params, item));
            itemPlans.add(Map.of(
                    "item", item,
                    "suiteValid", Boolean.TRUE.equals(p.get("suiteValid")),
                    "commandPreview", p.getOrDefault("commandPreview", ""),
                    "warnings", p.getOrDefault("warnings", List.of())));
            for (String w : DashboardJson.asStringList(p.get("warnings"))) {
                if (!allWarnings.contains(w)) {
                    allWarnings.add(w);
                }
            }
        }
        boolean allValid = itemPlans.stream().allMatch(it -> Boolean.TRUE.equals(it.get("suiteValid")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchMode", true);
        out.put("batchItems", items);
        out.put("items", itemPlans);
        out.put("targetPlatform", DashboardRunValidator.normalizePlatform(
                DashboardJson.str(params, "targetPlatform", "web")));
        out.put("suiteValid", allValid);
        out.put("canExecuteLocally", allValid);
        out.put("warnings", allWarnings);
        out.put("commandPreview", "# Sequential Batch Queue (" + items.size() + " items): " + String.join(", ", items));
        return out;
    }

    /** Starts a sequential batch queue run archiving each item independently. */
    public Map<String, Object> startBatchRun(@Nullable Map<String, Object> params) {
        if (!streamer.tryReserveTestRun()) {
            throw new IllegalStateException("A test run is already active.");
        }
        boolean handedOff = false;
        try {
            Map<String, Object> batchPlan = previewBatch(params);
            if (!Boolean.TRUE.equals(batchPlan.get("suiteValid"))) {
                throw new IllegalArgumentException("One or more batch items are invalid: " + batchPlan.get("warnings"));
            }
            List<String> items = DashboardJson.asStringList(batchPlan.get("batchItems"));
            boolean stopOnFailure = DashboardJson.bool(params, "stopOnFailure", false);
            String platform = String.valueOf(batchPlan.get("targetPlatform"));
            String label = "Batch Queue (" + items.size() + " items) [" + platform + "]";

            TaskInfo task = streamer.startReservedTestTask(
                    label,
                    (taskInfo, log) -> executeBatchBody(taskInfo, params, items, platform, stopOnFailure, log),
                    null);
            handedOff = true;
            return Map.of(
                    "accepted", true,
                    "batchMode", true,
                    "taskId", task.id,
                    "batchItems", items,
                    "message", "Started " + label);
        } finally {
            if (!handedOff) {
                streamer.releaseTestRunReservation();
            }
        }
    }

    private record BatchItemOutcome(boolean stopped, int exitCode) {}

    private int executeBatchBody(
            TaskInfo taskInfo,
            @Nullable Map<String, Object> params,
            List<String> items,
            String platform,
            boolean stopOnFailure,
            Consumer<String> log) throws IOException {
        taskInfo.batchMode = true;
        taskInfo.batchTotal = items.size();
        taskInfo.batchSucceeded.set(0);
        taskInfo.batchFailed.set(0);
        String target = DashboardRunValidator.normalizeTarget(DashboardJson.str(params, "target", "local"));
        RunContext runCtx = new RunContext(platform, target, params != null ? new LinkedHashMap<>(params) : Map.of());
        Path appiumLog = repoRoot.resolve(AppiumSetupAction.APPIUM_LOG_REL_PATH).normalize();
        long appiumStartOffset = captureAppiumOffsetIfLocalMobile(runCtx, appiumLog);
        Set<String> ownedCloudSessions = java.util.concurrent.ConcurrentHashMap.newKeySet();
        Consumer<String> itemSink = runCtx.isCloud()
                ? line -> {
                    CloudSessionLifecycle.captureSessionIds(line, ownedCloudSessions);
                    log.accept(line);
                }
                : log;
        long[] execAccum = {0L};
        int overallExit = 0;
        try {
            LocalMobilePrep prep = prepareLocalMobileRun(taskInfo, runCtx, log);
            if (!prep.ready()) {
                overallExit = 130;
                return overallExit;
            }
            applyLocalMobileCommandAndPreflight(List.of(), runCtx, prep.resolvedUdid());
            overallExit = runBatchLoop(taskInfo, params, prep.resolvedUdid(), items, platform, stopOnFailure, execAccum, itemSink);
            return overallExit;
        } finally {
            sliceAppiumLogIfNeeded(runCtx, false, appiumLog, appiumStartOffset);
            if (isStopped(taskInfo) && runCtx.isCloud() && !ownedCloudSessions.isEmpty()) {
                cloudSessionLifecycle.terminateOwnedCloudSessions(
                        runCtx.target(), runCtx.platform(), Set.copyOf(ownedCloudSessions), log);
            }
            cleanupLocalMobileAfterFailureOrStop(taskInfo, runCtx, overallExit, log);
            restoreConfiguredPostRunPaths(log);
        }
    }

    private int runBatchLoop(
            TaskInfo taskInfo,
            @Nullable Map<String, Object> params,
            @Nullable String resolvedUdid,
            List<String> items,
            String platform,
            boolean stopOnFailure,
            long[] execAccum,
            Consumer<String> log) throws IOException {
        int overallExit = 0;
        for (int idx = 0; idx < items.size(); idx++) {
            if (isStopped(taskInfo)) {
                return 130;
            }
            BatchItemOutcome itemResult = executeBatchItem(
                    taskInfo, params, resolvedUdid, items.get(idx), idx + 1, items.size(), platform, execAccum, log);
            if (itemResult.stopped()) {
                return 130;
            }
            if (itemResult.exitCode() != 0) {
                overallExit = itemResult.exitCode();
                if (stopOnFailure) {
                    break;
                }
            }
        }
        return overallExit;
    }

    private BatchItemOutcome executeBatchItem(
            TaskInfo taskInfo,
            @Nullable Map<String, Object> params,
            @Nullable String resolvedUdid,
            String item,
            int index,
            int total,
            String platform,
            long[] execAccum,
            Consumer<String> log) throws IOException {
        taskInfo.batchIndex = index;
        taskInfo.batchCurrentScope = item;
        log.accept("=== Batch [" + index + "/" + total + "] " + item + " ===");

        Map<String, Object> itemPlan = buildMaterializedPlan(buildBatchItemParams(params, item));
        List<String> execCmd = withExecutionOriginAndRunId(
                injectBootedSimulatorUdid(
                        DashboardRunValidator.validateCommandArgs(DashboardJson.asStringList(itemPlan.get("cmdArgs"))),
                        resolvedUdid),
                taskInfo.id);
        cleanRunResultDirs(log);
        long execStart = System.currentTimeMillis();
        int rc = runStreamingProcess(taskInfo, execCmd, "[" + sanitizeTag(item) + "] ", log);
        execAccum[0] += elapsedSec(execStart);
        taskInfo.execDurationSec = execAccum[0];
        if (isStopped(taskInfo)) {
            return new BatchItemOutcome(true, 130);
        }
        ResultInspector.RunOutcome outcome = resultInspector.summarizeWorkspaceOutcome();
        recordOutcome(taskInfo, outcome, log);
        String archived = runArchiver.archiveRunResults(repoRoot, sanitizeTag(item), platform, log);
        if (archived != null && !archived.isEmpty()) {
            taskInfo.addArchivedFolder(archived);
        }
        if (rc == 0 && !outcome.hasFailures()) {
            taskInfo.batchSucceeded.incrementAndGet();
            return new BatchItemOutcome(false, 0);
        }
        taskInfo.batchFailed.incrementAndGet();
        return new BatchItemOutcome(false, rc != 0 ? rc : 1);
    }

    private LocalMobilePrep prepareLocalMobileRun(TaskInfo taskInfo, RunContext runCtx, Consumer<String> log) {
        if (!runCtx.isLocalMobile()) {
            return new LocalMobilePrep(true, null);
        }
        if (!LocalMobileLifecycle.waitForActiveAutoPrepare(streamer, () -> isStopped(taskInfo), log)) {
            return new LocalMobilePrep(false, null);
        }
        ensureLocalAppiumRunning(runCtx.verboseMobileLogs(), log);
        int remainingSessions = LocalMobileLifecycle.cleanupOrphanAppiumSessions(appiumBaseUrl, log);
        String resolvedUdid = null;
        if ("ios".equals(runCtx.platform())) {
            LocalMobileLifecycle.cleanupStaleWdaPort(repoRoot, mobileHostOsFamily, remainingSessions, log);
            String simDevice = DashboardJson.str(runCtx.params(), "simDevice", "").trim();
            String simOs = DashboardJson.str(runCtx.params(), "simOs", "").trim();
            String relApp = DefaultTargetProvider.findLocalMobileArtifact(repoRoot, "ios");
            Path appPath = relApp.isEmpty() ? null : resolveArtifactPath(relApp);
            resolvedUdid = LocalMobileLifecycle.ensureIosSimulatorReady(
                    repoRoot, mobileHostOsFamily, simDevice.isEmpty() ? null : simDevice,
                    simOs.isEmpty() ? null : simOs, appPath, log);
            if (resolvedUdid != null && !resolvedUdid.isBlank()) {
                log.accept("Resolved iOS Simulator UDID for run: " + resolvedUdid);
            }
        }
        return new LocalMobilePrep(!isStopped(taskInfo), resolvedUdid);
    }

    Path resolveArtifactPath(String rawPath) {
        Path p = Paths.get(rawPath);
        return p.isAbsolute() ? p.normalize() : repoRoot.resolve(p).normalize();
    }

    private void ensureLocalAppiumRunning(boolean verbose, Consumer<String> log) {
        try {
            int rc = LocalMobileLifecycle.DEFAULT_APPIUM_URL.equals(appiumBaseUrl)
                    ? AppiumSetupAction.ensureRunning(repoRoot, verbose, log)
                    : AppiumSetupAction.ensureRunning(repoRoot, appiumBaseUrl, null, verbose, log);
            if (rc != 0) {
                log.accept("Warning: Appium auto-start returned exit=" + rc
                        + "; proceeding so configured remote/external Appium errors surface explicitly.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.accept("Interrupted while ensuring local Appium server.");
        } catch (IOException | RuntimeException e) {
            log.accept("Warning: could not auto-start local Appium server: " + e.getMessage());
        }
    }

    static List<String> injectBootedSimulatorUdid(List<String> cmd, @Nullable String bootedUdid) {
        if (bootedUdid == null || bootedUdid.isBlank()) {
            return cmd;
        }
        String trimmed = bootedUdid.trim();
        if (!DashboardRunValidator.SAFE_CLI_ARG.matcher(trimmed).matches()) {
            return cmd;
        }
        for (String arg : cmd) {
            if (arg.startsWith("-Dmobile_udid=")) {
                return cmd;
            }
        }
        List<String> updated = new ArrayList<>(cmd.size() + 1);
        updated.addAll(cmd);
        updated.add("-Dmobile_udid=" + trimmed);
        return updated;
    }

    static long currentFileSize(Path path) {
        try {
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                return Files.size(path);
            }
        } catch (IOException ignored) {
            // Treat missing/unreadable file as offset 0.
        }
        return 0L;
    }

    static void sliceAppiumLog(
            Path sourceLog, long startOffset, Path destLog, UnaryOperator<String> redactor, int maxBytes) {
        try {
            if (!Files.isRegularFile(sourceLog, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            long fileLen = Files.size(sourceLog);
            long effectiveStart = (startOffset >= 0L && startOffset <= fileLen) ? startOffset : 0L;
            long delta = fileLen - effectiveStart;
            if (delta <= 0L) {
                return;
            }
            long readFrom = delta > maxBytes ? (fileLen - maxBytes) : effectiveStart;
            int readLen = (int) (fileLen - readFrom);
            byte[] buf = new byte[readLen];
            try (RandomAccessFile raf = new RandomAccessFile(sourceLog.toFile(), "r")) {
                raf.seek(readFrom);
                raf.readFully(buf);
            }
            String text = new String(buf, StandardCharsets.UTF_8);
            if (delta > maxBytes) {
                text = "[truncated to last " + maxBytes + " bytes]\n" + text;
            }
            String safeText = redactor.apply(text);
            Path parent = destLog.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(destLog, safeText, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Best-effort diagnostic log capture.
        }
    }

    static void writeMobilePreflightLog(
            Path destLog,
            RunContext runCtx,
            @Nullable String resolvedUdid,
            List<String> execCmd,
            UnaryOperator<String> redactor) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("timestamp=").append(Instant.now()).append('\n');
            sb.append("platform=").append(runCtx.platform()).append('\n');
            sb.append("target=").append(runCtx.target()).append('\n');
            sb.append("verboseMobileLogs=").append(runCtx.verboseMobileLogs()).append('\n');
            sb.append("resolvedUdid=").append(resolvedUdid == null ? "" : resolvedUdid).append('\n');
            for (String arg : execCmd) {
                if (arg.startsWith("-Dmobile_")
                        || arg.startsWith("-DexecutionAddress=")
                        || arg.startsWith("-DtargetOperatingSystem=")) {
                    sb.append(arg).append('\n');
                }
            }
            Path parent = destLog.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(destLog, redactor.apply(sb.toString()), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Best-effort diagnostic log capture.
        }
    }

    void finalizeLocalMobileDiagnostics(
            Path appiumLog,
            long appiumStartOffset,
            RunContext runCtx,
            @Nullable String resolvedUdid,
            int exitCode,
            ResultInspector.RunOutcome outcome,
            Consumer<String> log) {
        Path lastRunAppium = repoRoot.resolve(LAST_RUN_APPIUM_LOG_REL).normalize();
        sliceAppiumLog(appiumLog, appiumStartOffset, lastRunAppium, redactor, MAX_DIAGNOSTIC_LOG_BYTES);
        if (runCtx.verboseMobileLogs() && exitCode != 0) {
            appendDeviceLogTailOnFailure(runCtx, resolvedUdid, lastRunAppium, log);
        }
        boolean shouldAttach = outcome.hasFailures()
                || outcome.broken() > 0
                || outcome.skipped() > 0
                || exitCode != 0
                || runCtx.verboseMobileLogs();
        if (shouldAttach && Files.isRegularFile(lastRunAppium, LinkOption.NOFOLLOW_LINKS)) {
            Path allureDir = resultInspector.resolveWorkspaceAllureDir();
            if (allureDir != null && Files.isDirectory(allureDir)) {
                try {
                    Files.copy(lastRunAppium, allureDir.resolve("appium-server.log"), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {
                    // Best-effort attachment copy.
                }
            }
        }
    }

    void appendDeviceLogTailOnFailure(
            RunContext runCtx, @Nullable String resolvedUdid, Path destLog, Consumer<String> log) {
        List<String> cmd;
        if ("ios".equals(runCtx.platform()) && "macos".equals(mobileHostOsFamily)) {
            String simTarget = (resolvedUdid != null && !resolvedUdid.isBlank()) ? resolvedUdid : "booted";
            cmd = List.of("xcrun", "simctl", "spawn", simTarget, "log", "show", "--last", "2m", "--style", "compact");
        } else if ("android".equals(runCtx.platform())) {
            cmd = List.of("adb", "logcat", "-d", "-t", "500");
        } else {
            return;
        }
        DashboardProcessStreamer.CommandResult res = DashboardProcessStreamer.execCapture(repoRoot, cmd, 15);
        if (res.output().isBlank()) {
            return;
        }
        try {
            String existing = Files.isRegularFile(destLog, LinkOption.NOFOLLOW_LINKS)
                    ? Files.readString(destLog, StandardCharsets.UTF_8)
                    : "";
            String combined = existing + "\n=== DEVICE LOG TAIL ===\n" + res.output();
            if (combined.length() > MAX_DIAGNOSTIC_LOG_BYTES) {
                combined = combined.substring(combined.length() - MAX_DIAGNOSTIC_LOG_BYTES);
            }
            Path parent = destLog.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(destLog, redactor.apply(combined), StandardCharsets.UTF_8);
            log.accept("Captured device log tail into " + LAST_RUN_APPIUM_LOG_REL);
        } catch (IOException ignored) {
            // Best-effort device log capture.
        }
    }

    private void cleanupLocalMobileAfterFailureOrStop(
            TaskInfo taskInfo, RunContext runCtx, int exitCode, Consumer<String> log) {
        if (!runCtx.isLocalMobile()) {
            return;
        }
        if (!isStopped(taskInfo) && exitCode == 0) {
            return;
        }
        int remainingSessions = LocalMobileLifecycle.cleanupOrphanAppiumSessions(appiumBaseUrl, log);
        if ("ios".equals(runCtx.platform())) {
            LocalMobileLifecycle.cleanupStaleWdaPort(
                    repoRoot, mobileHostOsFamily, remainingSessions, log);
        }
    }

    private void restoreConfiguredPostRunPaths(Consumer<String> log) {
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repoRoot);
        LocalMobileLifecycle.restorePostRunPaths(repoRoot, cfg.runner().postRunRestorePaths(), log);
    }

    private static Map<String, Object> buildBatchItemParams(@Nullable Map<String, Object> base, String item) {
        Map<String, Object> single = new LinkedHashMap<>(base != null ? base : Map.of());
        if (item.endsWith(".xml")) {
            single.put("testScope", "suite");
            single.put("scopeId", item);
        } else if (item.endsWith(".feature")) {
            single.put("testScope", "feature");
            single.put("scopeId", item);
        } else {
            single.put("testScope", "class");
            single.put("customClass", item);
        }
        return single;
    }

    static void recordOutcome(TaskInfo taskInfo, ResultInspector.RunOutcome outcome, Consumer<String> log) {
        taskInfo.aggPassed.addAndGet(outcome.passed());
        taskInfo.aggFailed.addAndGet(outcome.failed());
        taskInfo.aggBroken.addAndGet(outcome.broken());
        taskInfo.aggSkipped.addAndGet(outcome.skipped());
        taskInfo.aggTotal.addAndGet(outcome.total());
        if (outcome.total() > 0) {
            log.accept("Run outcome: total=" + outcome.total()
                    + " passed=" + outcome.passed()
                    + " failed=" + outcome.failed()
                    + " broken=" + outcome.broken()
                    + " skipped=" + outcome.skipped());
        }
    }

    int runStreamingProcess(
            TaskInfo taskInfo, List<String> cmd, String prefix, Consumer<String> log) throws IOException {
        String osFamily = HostEnvSupport.detectOsFamily();
        List<String> effectiveCmd = maybeWrapWithCaffeinate(cmd, osFamily, MACOS_CAFFEINATE);
        ProcessBuilder pb = new ProcessBuilder(effectiveCmd);
        pb.directory(repoRoot.toFile());
        pb.redirectInput(DashboardProcessStreamer.nullInputRedirect());
        pb.redirectErrorStream(true);
        pb.environment().putAll(HostEnvSupport.buildChildEnv(osFamily));
        Process proc = pb.start();
        taskInfo.process = proc;
        try {
            if (isStopped(taskInfo)) {
                DashboardProcessStreamer.destroyProcessTree(proc);
                return 130;
            }
            readProcessLines(streamer, taskInfo, proc, prefix, log);
            try {
                return proc.waitFor();
            } catch (InterruptedException e) {
                DashboardProcessStreamer.destroyProcessTree(proc);
                Thread.currentThread().interrupt();
                return 130;
            }
        } finally {
            taskInfo.process = null;
        }
    }

    static List<String> maybeWrapWithCaffeinate(List<String> cmd, String osFamily, Path caffeinateBin) {
        if (!"macos".equals(osFamily) || cmd.isEmpty() || !Files.isExecutable(caffeinateBin)) {
            return cmd;
        }
        List<String> wrapped = new ArrayList<>(cmd.size() + 3);
        wrapped.add(caffeinateBin.toString());
        wrapped.add("-i");
        wrapped.add("--");
        wrapped.addAll(cmd);
        return wrapped;
    }

    private static void readProcessLines(
            DashboardProcessStreamer streamer,
            TaskInfo taskInfo,
            Process proc,
            String prefix,
            Consumer<String> log) throws IOException {
        try (BufferedInputStream processOutput = new BufferedInputStream(proc.getInputStream())) {
            DashboardProcessStreamer.consumeStreamWithCrCoalescing(
                    processOutput,
                    () -> isStopped(taskInfo),
                    () -> DashboardProcessStreamer.destroyProcessTree(proc),
                    (line, replaceLast) -> {
                        if (replaceLast) {
                            streamer.emitTaskLine(taskInfo, prefix + line, true);
                        } else {
                            log.accept(prefix + line);
                        }
                    });
        } catch (IOException e) {
            if (!isStopped(taskInfo)) {
                throw e;
            }
        }
    }

    void cleanRunResultDirs(Consumer<String> logger) throws IOException {
        clearDirectoryContents(repoRoot.resolve("allure-results"));
        clearDirectoryContents(repoRoot.resolve("target/allure-results"));
        clearDirectoryContents(repoRoot.resolve("target/surefire-reports"));
        clearDirectoryContents(repoRoot.resolve("allure-report"));
        clearDirectoryContents(repoRoot.resolve("target/allure-report"));
        logger.accept("Cleared workspace allure-results/, target/surefire-reports/, and allure-report/ before run.");
    }

    static List<String> withExecutionOriginAndRunId(List<String> execCmd, @Nullable String taskId) {
        boolean hasOrigin = false;
        boolean hasRunId = false;
        for (String arg : execCmd) {
            if (arg.startsWith("-Dshaft.executionOrigin=")) {
                hasOrigin = true;
            } else if (arg.startsWith("-Dshaft.executionRunId=")) {
                hasRunId = true;
            }
        }
        String runIdFlag = (taskId != null && !taskId.isBlank())
                ? "-Dshaft.executionRunId=" + taskId.trim()
                : "";
        boolean addRunId = !hasRunId && !runIdFlag.isEmpty()
                && DashboardRunValidator.SAFE_CLI_ARG.matcher(runIdFlag).matches();
        if (hasOrigin && !addRunId) {
            return execCmd;
        }
        List<String> out = new ArrayList<>(execCmd);
        if (!hasOrigin) {
            out.add("-Dshaft.executionOrigin=dashboard");
        }
        if (addRunId) {
            out.add(runIdFlag);
        }
        return out;
    }

    private static void clearDirectoryContents(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> children = walk.filter(p -> !p.equals(dir))
                    .sorted(Comparator.reverseOrder())
                    .toList();
            for (Path child : children) {
                Files.deleteIfExists(child);
            }
        }
    }

    static boolean isStopped(TaskInfo taskInfo) {
        return "stopped".equals(taskInfo.status) || Thread.currentThread().isInterrupted();
    }

    private static String buildRunLabel(String scope, String scopeId, String platform) {
        String detail = scopeId.isBlank() ? "" : " (" + scopeId + ")";
        return "Run " + scope + detail + " [" + platform + "]";
    }

    static String sanitizeTag(String raw) {
        String s = raw.replaceAll("[^A-Za-z0-9_.-]", "");
        if (s.length() > 36) {
            s = s.substring(s.length() - 36);
        }
        return s.isEmpty() ? "run" : s;
    }

    static long elapsedSec(long startMs) {
        return Math.max(0L, (System.currentTimeMillis() - startMs) / 1000L);
    }
}
