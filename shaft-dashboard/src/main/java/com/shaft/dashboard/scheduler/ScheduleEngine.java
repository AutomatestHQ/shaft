package com.shaft.dashboard.scheduler;

import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.hooks.HookResult;
import com.shaft.dashboard.hooks.PreflightHookRunner;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.internal.DashboardProcessStreamer.LogEntry;
import com.shaft.dashboard.internal.DashboardProcessStreamer.TaskInfo;
import com.shaft.dashboard.reporting.AllureBrander;
import com.shaft.dashboard.results.ResultInspector;
import com.shaft.dashboard.runner.TestRunner;
import com.shaft.dashboard.secrets.SecretsStore;
import com.shaft.dashboard.setup.SetupManager;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * Pipeline launch, dry-run preflight, 4-stage completion recording, digest output,
 * and post-run archive pruning engine backing {@link ScheduleManager}.
 */
final class ScheduleEngine {

    private final Path repoRoot;
    private final TestRunner testRunner;
    private final DashboardProcessStreamer streamer;
    private final ResultInspector resultInspector;
    private final @Nullable SetupManager setupManager;
    private final AllureBrander allureBrander;
    private final Map<String, ActivePipelineRun> activeRunsByTaskId = new ConcurrentHashMap<>();
    private final Object runTrackingLock = new Object();
    private final BooleanSupplier schedulerStopped;

    @FunctionalInterface
    interface CompletionRecorder {
        void recordCompletion(String pipelineId, Map<String, Object> histEntry);
    }

    @FunctionalInterface
    interface QueueDrainer {
        void drainQueueAsync();
    }

    record ActivePipelineRun(
            String pipelineId,
            String pipelineName,
            String trigger,
            long startedEpochMs,
            String startedAt,
            boolean autoAllure,
            String runType,
            boolean batchMode,
            int autoPruneKeep) {}

    ScheduleEngine(
            Path repoRoot,
            TestRunner testRunner,
            DashboardProcessStreamer streamer,
            ResultInspector resultInspector) {
        this(repoRoot, testRunner, streamer, resultInspector, null);
    }

    ScheduleEngine(
            Path repoRoot,
            TestRunner testRunner,
            DashboardProcessStreamer streamer,
            ResultInspector resultInspector,
            @Nullable SetupManager setupManager) {
        this(repoRoot, testRunner, streamer, resultInspector, setupManager, () -> false);
    }

    ScheduleEngine(
            Path repoRoot,
            TestRunner testRunner,
            DashboardProcessStreamer streamer,
            ResultInspector resultInspector,
            @Nullable SetupManager setupManager,
            BooleanSupplier schedulerStopped) {
        this.repoRoot = repoRoot;
        this.testRunner = testRunner;
        this.streamer = streamer;
        this.resultInspector = resultInspector;
        this.setupManager = setupManager;
        this.allureBrander = new AllureBrander(repoRoot);
        this.schedulerStopped = schedulerStopped;
    }

    boolean isPipelineRunning(String pipelineId) {
        return activeRunsByTaskId.values().stream().anyMatch(r -> pipelineId.equals(r.pipelineId()));
    }

    @Nullable String activeTaskIdFor(String pipelineId) {
        return activeRunsByTaskId.entrySet().stream()
                .filter(e -> pipelineId.equals(e.getValue().pipelineId()))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(null);
    }

    int activeRunCount() {
        return activeRunsByTaskId.size();
    }

    Map<String, Object> launchPipeline(String id, Map<String, Object> rawPipeline, String trigger) {
        String name = DashboardJson.str(rawPipeline, "name", id);
        Map<String, Object> runCfg = DashboardJson.asObjectMap(rawPipeline.get("runConfig"));
        String runType = DashboardJson.str(runCfg, "runType", "nightly");
        boolean defaultAllure = "nightly".equalsIgnoreCase(runType);
        // Precedence: explicit top-level autoAllure, then explicit runConfig.autoAllure,
        // then autoBrandAllure, then the nightly default. A stored top-level key that
        // upsert derived from runConfig already carries the runConfig value.
        boolean autoAllure;
        if (rawPipeline.containsKey("autoAllure")) {
            autoAllure = DashboardJson.bool(rawPipeline, "autoAllure", defaultAllure);
        } else if (runCfg.containsKey("autoAllure")) {
            autoAllure = DashboardJson.bool(runCfg, "autoAllure", defaultAllure);
        } else if (rawPipeline.containsKey("autoBrandAllure")) {
            autoAllure = DashboardJson.bool(rawPipeline, "autoBrandAllure", defaultAllure);
        } else {
            autoAllure = defaultAllure;
        }
        boolean autoPrepare = DashboardJson.bool(rawPipeline, "autoPrepareDevice", false);
        int autoPruneKeep = DashboardJson.intVal(rawPipeline.get("autoPruneKeep"), 0);
        Map<String, Object> effectiveRunCfg = buildEffectiveRunConfig(rawPipeline, runCfg, autoAllure);
        boolean batchMode = Boolean.TRUE.equals(effectiveRunCfg.get("batchMode"));
        List<String> refreshHooks = DashboardJson.asStringList(effectiveRunCfg.get("refreshHooks"));

        maybeRunRefreshHooks(name, refreshHooks, effectiveRunCfg);
        maybeAutoPrepareDevice(id, name, autoPrepare, effectiveRunCfg);
        if (schedulerStopped.getAsBoolean()) {
            return Map.of(
                    "triggered", false,
                    "queued", false,
                    "pipelineId", id,
                    "taskId", "",
                    "trigger", trigger,
                    "message", "Scheduler is stopped");
        }

        long startedMs = System.currentTimeMillis();
        String startedIso = Instant.ofEpochMilli(startedMs).toString();
        Map<String, Object> res;
        String taskId;
        synchronized (runTrackingLock) {
            res = batchMode ? testRunner.startBatchRun(effectiveRunCfg) : testRunner.startRun(effectiveRunCfg);
            taskId = DashboardJson.str(res, "taskId", "");
            if (!taskId.isEmpty()) {
                activeRunsByTaskId.put(taskId, new ActivePipelineRun(
                        id, name, trigger, startedMs, startedIso, autoAllure, runType, batchMode, autoPruneKeep));
            }
        }
        streamer.logSystem("Pipeline '" + name + "' triggered (" + trigger + ") -> " + taskId);
        return Map.of(
                "triggered", true,
                "queued", false,
                "pipelineId", id,
                "taskId", taskId,
                "trigger", trigger,
                "message", String.valueOf(res.getOrDefault("message", "Started")));
    }

    static Map<String, Object> buildEffectiveRunConfig(
            Map<String, Object> rawPipeline, Map<String, Object> runCfg, boolean autoAllure) {
        Map<String, Object> effectiveRunCfg = new LinkedHashMap<>(runCfg);
        effectiveRunCfg.put("autoAllure", autoAllure);

        Map<String, Object> mergedParams = new LinkedHashMap<>(DashboardJson.asObjectMap(rawPipeline.get("parameters")));
        mergedParams.putAll(DashboardJson.asObjectMap(runCfg.get("parameters")));
        if (!mergedParams.isEmpty()) {
            effectiveRunCfg.put("parameters", mergedParams);
        }

        putFirstNonEmptyList(effectiveRunCfg, "batchItems", runCfg, rawPipeline);
        if (!effectiveRunCfg.containsKey("batchMode") && Boolean.TRUE.equals(rawPipeline.get("batchMode"))) {
            effectiveRunCfg.put("batchMode", true);
        }
        putFirstNonEmptyList(effectiveRunCfg, "refreshHooks", rawPipeline, runCfg);
        applyCloudOverrides(effectiveRunCfg, runCfg, rawPipeline);
        return effectiveRunCfg;
    }

    private static void putFirstNonEmptyList(
            Map<String, Object> target, String key, Map<String, Object> primary, Map<String, Object> fallback) {
        List<String> values = DashboardJson.asStringList(primary.get(key));
        if (values.isEmpty()) {
            values = DashboardJson.asStringList(fallback.get(key));
        }
        if (!values.isEmpty()) {
            target.put(key, values);
        }
    }

    private static void applyCloudOverrides(
            Map<String, Object> target, Map<String, Object> runCfg, Map<String, Object> rawPipeline) {
        for (String cloudKey : List.of("cloudAppUrl", "cloudDevice", "cloudOsVersion")) {
            String val = DashboardJson.str(runCfg, cloudKey, "").trim();
            if (val.isEmpty()) {
                val = DashboardJson.str(rawPipeline, cloudKey, "").trim();
            }
            if (!val.isEmpty()) {
                target.put(cloudKey, val);
            }
        }
    }

    private void maybeRunRefreshHooks(String name, List<String> refreshHooks, Map<String, Object> runCfg) {
        if (refreshHooks.isEmpty()) {
            return;
        }
        Set<String> requested = new LinkedHashSet<>(refreshHooks);
        streamer.logSystem("Pipeline '" + name + "' running refresh hooks: " + String.join(", ", requested));
        Map<String, Object> hookCtx = new LinkedHashMap<>(runCfg);
        hookCtx.put("refreshHooks", new ArrayList<>(requested));
        PreflightHookRunner hookRunner = new PreflightHookRunner(repoRoot, new SecretsStore(repoRoot));
        for (String hookId : requested) {
            try {
                HookResult hr = hookRunner.runHookById(hookId, hookCtx);
                streamer.logSystem("[refresh-hook:" + hr.id() + "] "
                        + (hr.ok() ? "OK: " : hr.severity().toUpperCase(Locale.ROOT) + ": ") + hr.message());
            } catch (IllegalArgumentException e) {
                streamer.logSystem("[refresh-hook:" + hookId + "] SKIPPED: " + e.getMessage());
            }
        }
        testRunner.clearPreflightCache();
    }

    private void maybeAutoPrepareDevice(
            String id, String name, boolean autoPrepare, Map<String, Object> runCfg) {
        if (!autoPrepare || setupManager == null) {
            return;
        }
        String target = DashboardJson.str(runCfg, "target", "local").trim();
        if (!target.isEmpty() && !"local".equalsIgnoreCase(target) && !"auto".equalsIgnoreCase(target)) {
            return;
        }
        String platform = DashboardJson.str(runCfg, "targetPlatform", "web");
        if (!"android".equalsIgnoreCase(platform) && !"ios".equalsIgnoreCase(platform)) {
            return;
        }
        streamer.logSystem("Pipeline '" + name + "' running Auto-Prepare before tests...");
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("action", "auto-prepare");
        req.put("platform", platform);
        req.put("waitForBoot", true);
        Map<String, Object> prepRes = setupManager.executeAction(req);
        String prepTaskId = DashboardJson.str(prepRes, "taskId", "");
        waitForSetupTask(prepTaskId, id, 240_000L);
    }

    private void waitForSetupTask(String taskId, String pipelineId, long timeoutMs) {
        if (taskId.isEmpty()) {
            return;
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            TaskInfo info = streamer.getTask(taskId);
            if (info == null || !"running".equals(info.status)) {
                return;
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                streamer.logSystem("Pipeline '" + pipelineId + "' auto-prepare wait interrupted.");
                return;
            }
        }
    }

    Map<String, Object> preflightPipeline(String id, Map<String, Object> rawPipeline) {
        String name = DashboardJson.str(rawPipeline, "name", id);
        Map<String, Object> runCfg = DashboardJson.asObjectMap(rawPipeline.get("runConfig"));
        Map<String, Object> effectiveRunCfg = buildEffectiveRunConfig(
                rawPipeline, runCfg, DashboardJson.bool(rawPipeline, "autoAllure", true));
        String platform = DashboardJson.str(effectiveRunCfg, "targetPlatform", "web");
        boolean batchMode = Boolean.TRUE.equals(effectiveRunCfg.get("batchMode"));
        Map<String, Object> targetRec = testRunner.resolveRecommendedTarget(platform);
        Map<String, Object> plan = batchMode
                ? testRunner.previewBatch(effectiveRunCfg)
                : testRunner.preview(effectiveRunCfg);
        boolean valid = Boolean.TRUE.equals(plan.get("suiteValid"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", valid);
        out.put("pipelineId", id);
        out.put("name", name);
        out.put("targetPlatform", platform);
        out.put("resolvedTarget", targetRec.getOrDefault("recommendedTarget", "local"));
        out.put("statusText", targetRec.getOrDefault("statusText", ""));
        out.put("autoPrepareDevice", DashboardJson.bool(rawPipeline, "autoPrepareDevice", false));
        out.put("suiteValid", valid);
        out.put("warnings", plan.getOrDefault("warnings", List.of()));
        out.put("cliCommand", DashboardJson.str(plan, "commandPreview", "").trim());
        return out;
    }

    void handleLogEvent(
            @Nullable LogEntry entry,
            Map<String, Map<String, Object>> pipelinesSnapshot,
            CompletionRecorder recorder,
            QueueDrainer drainer) {
        if (entry == null || !"end".equals(entry.eventType())) {
            return;
        }
        String taskId = entry.taskId();
        if (taskId == null) {
            return;
        }
        ActivePipelineRun active;
        synchronized (runTrackingLock) {
            active = activeRunsByTaskId.remove(taskId);
        }
        if (active == null) {
            if ("test-run".equals(entry.taskKind())) {
                drainer.drainQueueAsync();
            }
            return;
        }
        recordRunCompletion(entry, active, pipelinesSnapshot, recorder);
        boolean stopped = "stopped".equalsIgnoreCase(entry.taskStatus());
        pruneArchivesIfRequested(active, stopped);
        if ("test-run".equals(entry.taskKind())) {
            drainer.drainQueueAsync();
        }
    }

    private void recordRunCompletion(
            LogEntry entry,
            ActivePipelineRun active,
            Map<String, Map<String, Object>> pipelinesSnapshot,
            CompletionRecorder recorder) {
        String taskId = entry.taskId() == null ? "" : entry.taskId();
        TaskInfo taskInfo = streamer.getTask(taskId);
        List<String> archiveFolders = collectArchiveFolders(taskInfo);
        boolean stopped = "stopped".equalsIgnoreCase(entry.taskStatus());
        boolean taskOk = "succeeded".equalsIgnoreCase(entry.taskStatus());

        long extraAllureSec = 0L;
        try {
            extraAllureSec = generateBatchAllureIfNeeded(active, stopped, archiveFolders);
        } catch (RuntimeException e) {
            streamer.logSystem("[scheduler] Allure generation failed for '" + active.pipelineName()
                    + "': " + e.getMessage());
        }
        int[] counts = resolveOutcomeCounts(taskInfo);
        boolean hasFailures = counts[1] > 0 || counts[2] > 0;
        String runStatus = stopped ? "stopped" : (taskOk && !hasFailures ? "passed" : "failed");
        long durationSec = Math.max(0L, (System.currentTimeMillis() - active.startedEpochMs()) / 1000L);
        boolean allureDone = !stopped && resultInspector.findExistingAllureHtml() != null && active.autoAllure();

        Map<String, Object> histEntry = buildHistoryEntry(
                active, taskId, runStatus, durationSec, archiveFolders, counts, taskInfo, allureDone, extraAllureSec);
        if (pipelinesSnapshot.containsKey(active.pipelineId())) {
            recorder.recordCompletion(active.pipelineId(), histEntry);
            ScheduleStore.writeRunDigest(repoRoot, active.pipelineId(), active.pipelineName(), histEntry);
        }
    }

    private static List<String> collectArchiveFolders(@Nullable TaskInfo taskInfo) {
        return taskInfo == null ? List.of() : taskInfo.snapshotArchivedFolders();
    }

    private long generateBatchAllureIfNeeded(
            ActivePipelineRun active, boolean stopped, List<String> archiveFolders) {
        boolean shouldBuild = active.autoAllure();
        if (stopped || !shouldBuild) {
            return 0L;
        }
        long start = System.currentTimeMillis();
        Path reportHtml;
        if (active.batchMode() && !archiveFolders.isEmpty()) {
            List<Path> dirs = new ArrayList<>(archiveFolders.size());
            for (String f : archiveFolders) {
                dirs.add(repoRoot.resolve("target/run-archive").resolve(f));
            }
            reportHtml = ResultInspector.generateAllureReport(repoRoot, dirs, streamer::logSystem);
        } else {
            reportHtml = resultInspector.findExistingAllureHtml();
            if (reportHtml == null) {
                reportHtml = ResultInspector.generateAllureReport(repoRoot, null, streamer::logSystem);
            }
        }
        if (reportHtml != null) {
            try {
                ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repoRoot);
                allureBrander.applyBranding(reportHtml, cfg.brand(), cfg.projectName() + " — " + active.pipelineName());
            } catch (IOException e) {
                streamer.logSystem("Allure branding warning: " + e.getMessage());
            }
        }
        return Math.max(0L, (System.currentTimeMillis() - start) / 1000L);
    }

    private int[] resolveOutcomeCounts(@Nullable TaskInfo taskInfo) {
        if (taskInfo != null && taskInfo.aggTotal.get() > 0) {
            return new int[]{
                    taskInfo.aggPassed.get(),
                    taskInfo.aggFailed.get(),
                    taskInfo.aggBroken.get(),
                    taskInfo.aggSkipped.get(),
                    taskInfo.aggTotal.get()};
        }
        ResultInspector.RunOutcome o = resultInspector.summarizeWorkspaceOutcome();
        return new int[]{o.passed(), o.failed(), o.broken(), o.skipped(), o.total()};
    }

    private static Map<String, Object> buildHistoryEntry(
            ActivePipelineRun active,
            String taskId,
            String runStatus,
            long durationSec,
            List<String> archiveFolders,
            int[] counts,
            @Nullable TaskInfo taskInfo,
            boolean allureDone,
            long extraAllureSec) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("passed", counts[0]);
        summary.put("failed", counts[1]);
        summary.put("broken", counts[2]);
        summary.put("skipped", counts[3]);
        summary.put("total", counts[4]);

        Map<String, Object> histEntry = new LinkedHashMap<>();
        histEntry.put("trigger", active.trigger());
        histEntry.put("startedAt", active.startedAt());
        histEntry.put("finishedAt", Instant.now().toString());
        histEntry.put("durationSec", durationSec);
        histEntry.put("status", runStatus);
        histEntry.put("taskId", taskId);
        histEntry.put("archiveFolder", archiveFolders.isEmpty() ? "" : archiveFolders.get(0));
        histEntry.put("archiveFolders", archiveFolders);
        histEntry.put("summary", summary);
        histEntry.put("stages", buildStageList(runStatus, durationSec, taskInfo, allureDone, extraAllureSec));
        return histEntry;
    }

    private static List<Map<String, Object>> buildStageList(
            String runStatus, long durationSec, @Nullable TaskInfo taskInfo,
            boolean allureDone, long extraAllureSec) {
        if ("stopped".equals(runStatus)) {
            return List.of(
                    stage("Suite & Preflight", "stopped", taskInfo != null ? taskInfo.preflightDurationSec : 0L),
                    stage("Execute Tests", "stopped", resolveExecDuration(taskInfo, durationSec)),
                    stage("Classify & Archive", "skipped", 0L),
                    stage("Allure Report", "skipped", 0L));
        }
        return List.of(
                stage("Suite & Preflight", "passed", taskInfo != null ? taskInfo.preflightDurationSec : 0L),
                stage("Execute Tests", "passed".equals(runStatus) ? "passed" : "failed",
                        resolveExecDuration(taskInfo, durationSec)),
                stage("Classify & Archive", "passed", taskInfo != null ? taskInfo.archiveDurationSec : 0L),
                stage("Allure Report", allureDone ? "passed" : "skipped",
                        resolveAllureDuration(taskInfo, allureDone, extraAllureSec)));
    }

    private static long resolveExecDuration(@Nullable TaskInfo taskInfo, long durationSec) {
        return (taskInfo != null && taskInfo.execDurationSec > 0) ? taskInfo.execDurationSec : durationSec;
    }

    private static long resolveAllureDuration(
            @Nullable TaskInfo taskInfo, boolean allureDone, long extraAllureSec) {
        if (!allureDone) {
            return 0L;
        }
        if (taskInfo != null && taskInfo.allureDurationSec > 0) {
            return taskInfo.allureDurationSec;
        }
        return Math.max(1L, extraAllureSec);
    }

    private void pruneArchivesIfRequested(ActivePipelineRun active, boolean stopped) {
        if (stopped || active.autoPruneKeep() <= 0) {
            return;
        }
        try {
            Map<String, Object> pruned = testRunner.getRunArchiver().pruneArchives(repoRoot, active.autoPruneKeep());
            int del = DashboardJson.intVal(pruned.get("deletedCount"), 0);
            if (del > 0) {
                streamer.logSystem("Pipeline '" + active.pipelineName() + "': auto-pruned " + del + " older archive(s).");
            }
        } catch (Exception e) {
            streamer.logSystem("Auto-prune warning for '" + active.pipelineId() + "': " + e.getMessage());
        }
    }

    private static Map<String, Object> stage(String name, String status, long durationSec) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("status", status);
        m.put("durationSec", durationSec);
        return m;
    }
}
