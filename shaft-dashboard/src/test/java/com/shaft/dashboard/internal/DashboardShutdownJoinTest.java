package com.shaft.dashboard.internal;

import com.shaft.dashboard.probe.SystemProbe;
import com.shaft.dashboard.results.ResultInspector;
import com.shaft.dashboard.runner.TestRunner;
import com.shaft.dashboard.scheduler.ScheduleManager;
import com.shaft.dashboard.setup.SetupAction;
import com.shaft.dashboard.setup.SetupManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D10: shutdown must join every live dashboard writer, including workers that
 * already left {@code running} and the untracked schedule queue-drain thread.
 */
class DashboardShutdownJoinTest {

    @Test
    void stopAllRunningTasksJoinsWorkerStillAliveAfterStopTask(@TempDir Path temp) throws Exception {
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(temp);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DashboardProcessStreamer.TaskInfo task = streamer.startJavaTaskWithInfo(
                "PostStop", "setup", (info, log) -> {
                    started.countDown();
                    awaitIgnoringInterrupt(release);
                    return 0;
                }, null);
        assertTrue(started.await(5, TimeUnit.SECONDS));
        Thread worker = task.workerThread;
        assertNotNull(worker);
        assertTrue(streamer.stopTask(task.id));
        assertTrue(worker.isAlive(), "worker must still be unwinding after stopTask");

        CountDownLatch stopReturned = new CountDownLatch(1);
        Thread stopper = new Thread(() -> {
            streamer.stopAllRunningTasks();
            stopReturned.countDown();
        }, "test-stop-all-window-a");
        stopper.start();
        assertFalse(stopReturned.await(300, TimeUnit.MILLISECONDS),
                "stopAllRunningTasks must join a worker that is still alive after stopTask");
        release.countDown();
        assertTrue(stopReturned.await(3, TimeUnit.SECONDS), "stopAllRunningTasks must return after the worker exits");
        assertFalse(worker.isAlive(), "window A worker must be dead after stopAllRunningTasks");
        stopper.join(1000);
    }

    @Test
    void stopAllRunningTasksJoinsWorkerInsideEndListener(@TempDir Path temp) throws Exception {
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(temp);
        CountDownLatch inEnd = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        streamer.addListener(entry -> {
            if ("end".equals(entry.eventType())) {
                inEnd.countDown();
                awaitIgnoringInterrupt(release);
            }
        });
        DashboardProcessStreamer.TaskInfo task = streamer.startJavaTaskWithInfo(
                "EndListener", "setup", (info, log) -> 0, null);
        assertTrue(inEnd.await(5, TimeUnit.SECONDS), "end listener must run before stop");
        Thread worker = task.workerThread;
        assertNotNull(worker);
        assertTrue(worker.isAlive(), "worker must still be inside the end listener");

        CountDownLatch stopReturned = new CountDownLatch(1);
        Thread stopper = new Thread(() -> {
            streamer.stopAllRunningTasks();
            stopReturned.countDown();
        }, "test-stop-all-window-b");
        stopper.start();
        assertFalse(stopReturned.await(300, TimeUnit.MILLISECONDS),
                "stopAllRunningTasks must join a worker that is still dispatching end");
        release.countDown();
        assertTrue(stopReturned.await(3, TimeUnit.SECONDS), "stopAllRunningTasks must return after end listeners finish");
        assertFalse(worker.isAlive(), "window B worker must be dead after stopAllRunningTasks");
        stopper.join(1000);
    }

    @Test
    void stopAllRunningTasksJoinsOnlyLiveWorkersAndClearsCleanupFlag(@TempDir Path temp) throws Exception {
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(temp);
        CountDownLatch finished = new CountDownLatch(1);
        streamer.addListener(entry -> {
            if ("end".equals(entry.eventType())) {
                finished.countDown();
            }
        });
        DashboardProcessStreamer.TaskInfo finishedTask = streamer.startJavaTaskWithInfo(
                "AlreadyDone", "setup", (info, log) -> 0, null);
        assertTrue(finished.await(5, TimeUnit.SECONDS), "setup task must finish before stopAll");
        Thread finishedWorker = finishedTask.workerThread;
        assertNotNull(finishedWorker);
        finishedWorker.join(2_000L);
        assertFalse(finishedWorker.isAlive());
        assertFalse(finishedTask.cleanupInProgress, "cleanupInProgress must clear in the end-event finally");

        finishedTask.workerThread = null;
        streamer.stopAllRunningTasks();

        CountDownLatch workerSawStopAll = new CountDownLatch(1);
        DashboardProcessStreamer.TaskInfo selfStop = streamer.startJavaTaskWithInfo(
                "SelfStopAll", "setup", (info, log) -> {
                    streamer.stopAllRunningTasks();
                    workerSawStopAll.countDown();
                    return 0;
                }, null);
        assertTrue(workerSawStopAll.await(5, TimeUnit.SECONDS),
                "stopAllRunningTasks must skip joining the worker that called it");
        Thread selfWorker = selfStop.workerThread;
        assertNotNull(selfWorker);
        selfWorker.join(2_000L);
        assertFalse(selfWorker.isAlive());
    }

    @Test
    void scheduleManagerStopJoinsQueueDrainThread(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("drain-repo"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path mvnw = repo.resolve("mvnw");
        Files.writeString(mvnw,
                "#!/bin/sh\necho 'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0'\nexit 0\n",
                StandardCharsets.UTF_8);
        mvnw.toFile().setExecutable(true);
        Files.writeString(repo.resolve("mvnw.cmd"), "@echo off\r\nexit /b 0\r\n", StandardCharsets.UTF_8);

        DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
        TestRunner runner = new TestRunner(repo, streamer);
        SetupManager setupManager = new SetupManager(repo, streamer, new SystemProbe(repo));
        CountDownLatch prepareStarted = new CountDownLatch(1);
        CountDownLatch prepareRelease = new CountDownLatch(1);
        setupManager.register(new SetupAction() {
            @Override
            public String actionId() {
                return "auto-prepare";
            }

            @Override
            public int execute(Path repoRoot, Map<String, Object> request, java.util.function.Consumer<String> log) {
                prepareStarted.countDown();
                awaitIgnoringInterrupt(prepareRelease);
                return 0;
            }
        });
        ScheduleManager mgr = new ScheduleManager(
                repo, runner, streamer, new ResultInspector(repo),
                java.time.ZoneId.of("UTC"), setupManager);
        mgr.start();
        try {
            mgr.upsertSchedule(Map.of(
                    "id", "drain-pipe",
                    "name", "Drain Pipe",
                    "scheduleType", "cron",
                    "cronExpression", "0 6 * * *",
                    "autoPrepareDevice", true,
                    "runConfig", Map.of(
                            "targetPlatform", "android",
                            "testScope", "all",
                            "autoAllure", false)));
            assertTrue(streamer.tryReserveTestRun());
            try {
                assertTrue(Boolean.TRUE.equals(mgr.triggerNow("drain-pipe").get("queued")));
            } finally {
                streamer.releaseTestRunReservation();
            }

            CountDownLatch firstRunEnded = new CountDownLatch(1);
            streamer.addListener(entry -> {
                if ("end".equals(entry.eventType()) && "test-run".equals(entry.taskKind())) {
                    firstRunEnded.countDown();
                }
            });
            runner.startRun(Map.of("testScope", "all", "autoAllure", false));
            assertTrue(firstRunEnded.await(15, TimeUnit.SECONDS), "seed run must finish so the queue can drain");
            assertTrue(prepareStarted.await(10, TimeUnit.SECONDS),
                    "queue-drain thread must enter auto-prepare for the queued pipeline");
            Thread drain = findLiveThread("shaft-dash-queue-drain");
            assertNotNull(drain, "drain thread must be alive while auto-prepare is blocked");

            CountDownLatch stopReturned = new CountDownLatch(1);
            Thread stopper = new Thread(() -> {
                mgr.stop();
                stopReturned.countDown();
            }, "test-schedule-stop-window-c");
            stopper.start();
            assertFalse(stopReturned.await(300, TimeUnit.MILLISECONDS),
                    "ScheduleManager.stop must join the live queue-drain thread");
            prepareRelease.countDown();
            assertTrue(stopReturned.await(3, TimeUnit.SECONDS), "ScheduleManager.stop must return after drain exits");
            assertFalse(drain.isAlive(), "window C drain thread must be dead after stop");
            stopper.join(1000);

            Path dashboardDir = repo.resolve(".shaft-dashboard");
            Map<String, FileTime> before = snapshotTree(dashboardDir);
            TimeUnit.MILLISECONDS.sleep(250);
            assertEqualsSnapshot(before, snapshotTree(dashboardDir));
            assertTrue(findLiveThread("shaft-dash-queue-drain") == null,
                    "drain thread must not restart after stop");
        } finally {
            prepareRelease.countDown();
            mgr.stop();
            streamer.stopAllRunningTasks();
        }
    }

    private static void awaitIgnoringInterrupt(CountDownLatch latch) {
        boolean interrupted = false;
        try {
            while (latch.getCount() > 0L) {
                try {
                    latch.await(50, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static Thread findLiveThread(String name) {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.isAlive() && name.equals(thread.getName())) {
                return thread;
            }
        }
        return null;
    }

    private static Map<String, FileTime> snapshotTree(Path root) throws Exception {
        Map<String, FileTime> snapshot = new LinkedHashMap<>();
        if (!Files.exists(root)) {
            return snapshot;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = walk.sorted().toList();
            for (Path path : paths) {
                snapshot.put(root.relativize(path).toString(), Files.getLastModifiedTime(path));
            }
        }
        return snapshot;
    }

    private static void assertEqualsSnapshot(Map<String, FileTime> before, Map<String, FileTime> after) {
        assertTrue(before.equals(after), "no .shaft-dashboard writes after stop() returns: before="
                + before + " after=" + after);
    }
}
