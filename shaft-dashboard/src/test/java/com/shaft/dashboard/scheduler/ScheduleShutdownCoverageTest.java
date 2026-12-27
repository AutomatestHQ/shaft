package com.shaft.dashboard.scheduler;

import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.probe.SystemProbe;
import com.shaft.dashboard.results.ResultInspector;
import com.shaft.dashboard.runner.TestRunner;
import com.shaft.dashboard.setup.SetupAction;
import com.shaft.dashboard.setup.SetupManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers scheduler shutdown races and {@code autoAllure} precedence that the
 * public happy-path tests do not reach: stopped early-returns, drain-thread
 * join branches, and {@link ScheduleEngine} launch fallbacks.
 */
class ScheduleShutdownCoverageTest {

    @Test
    void triggerNowAfterStopReturnsStoppedAndLaunchesNothing(@TempDir Path temp) throws Exception {
        Fixture fx = Fixture.create(temp, "stopped-trigger");
        try {
            fx.upsert("pipe-a");
            fx.mgr.stop();
            Map<String, Object> launched = fx.mgr.triggerNow("pipe-a");
            assertEquals(false, launched.get("triggered"));
            assertEquals(false, launched.get("queued"));
            assertEquals("Scheduler is stopped", launched.get("message"));
            assertEquals("", launched.get("taskId"));
            assertFalse(fx.streamer.hasRunningTestTask());
            assertTrue(fx.streamer.listTasks().isEmpty(), "stopped trigger must not start a run");
        } finally {
            fx.close();
        }
    }

    @Test
    void launchPipelineSecondStoppedCheckWhenStopWinsTheLock(@TempDir Path temp) throws Exception {
        Fixture fx = Fixture.create(temp, "stopped-lock");
        try {
            fx.upsert("pipe-b");
            Object lock = field(fx.mgr, "lock").get(fx.mgr);
            AtomicReference<Map<String, Object>> result = new AtomicReference<>();
            AtomicReference<Throwable> error = new AtomicReference<>();
            CountDownLatch started = new CountDownLatch(1);
            Thread launcher = new Thread(() -> {
                started.countDown();
                try {
                    result.set(fx.mgr.triggerNow("pipe-b"));
                } catch (Throwable t) {
                    error.set(t);
                }
            }, "test-launch-second-stop");
            synchronized (lock) {
                launcher.start();
                assertTrue(started.await(5, TimeUnit.SECONDS));
                awaitState(launcher, Thread.State.BLOCKED, 5_000L);
                setStopped(fx.mgr, true);
            }
            launcher.join(5_000L);
            assertNull(error.get(), String.valueOf(error.get()));
            assertNotNull(result.get());
            assertEquals(false, result.get().get("triggered"));
            assertEquals("Scheduler is stopped", result.get().get("message"));
            assertTrue(fx.streamer.listTasks().isEmpty(), "second stopped check must not launch");
        } finally {
            fx.close();
        }
    }

    @Test
    void launchPipelineThirdStoppedCheckAfterSnapshot(@TempDir Path temp) throws Exception {
        Fixture fx = Fixture.create(temp, "stopped-snapshot");
        try {
            fx.upsert("pipe-c");
            CountDownLatch inGet = new CountDownLatch(1);
            CountDownLatch releaseGet = new CountDownLatch(1);
            replacePipelinesWithBlockingGet(fx.mgr, inGet, releaseGet);

            AtomicReference<Map<String, Object>> result = new AtomicReference<>();
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread launcher = new Thread(() -> {
                try {
                    result.set(fx.mgr.triggerNow("pipe-c"));
                } catch (Throwable t) {
                    error.set(t);
                }
            }, "test-launch-third-stop");
            launcher.start();
            assertTrue(inGet.await(5, TimeUnit.SECONDS), "launch must snapshot the pipeline under the lock");
            setStopped(fx.mgr, true);
            releaseGet.countDown();
            launcher.join(5_000L);
            assertNull(error.get(), String.valueOf(error.get()));
            assertNotNull(result.get());
            assertEquals(false, result.get().get("triggered"));
            assertEquals("Scheduler is stopped", result.get().get("message"));
            assertTrue(fx.streamer.listTasks().isEmpty(), "third stopped check must not launch");
        } finally {
            fx.close();
        }
    }

    @Test
    void drainQueueAsyncSkipsStartWhenStoppedUnderLock(@TempDir Path temp) throws Exception {
        Fixture fx = Fixture.create(temp, "drain-skip");
        try {
            fx.upsert("pipe-d");
            Object lock = field(fx.mgr, "lock").get(fx.mgr);
            Method drain = ScheduleManager.class.getDeclaredMethod("drainQueueAsync");
            drain.setAccessible(true);
            AtomicReference<Throwable> error = new AtomicReference<>();
            CountDownLatch started = new CountDownLatch(1);
            Thread drainer = new Thread(() -> {
                started.countDown();
                try {
                    drain.invoke(fx.mgr);
                } catch (Throwable t) {
                    error.set(t);
                }
            }, "test-drain-skip-start");
            synchronized (lock) {
                drainer.start();
                assertTrue(started.await(5, TimeUnit.SECONDS));
                awaitState(drainer, Thread.State.BLOCKED, 5_000L);
                setStopped(fx.mgr, true);
            }
            drainer.join(5_000L);
            assertNull(error.get(), String.valueOf(error.get()));
            assertNull(findLiveThread("shaft-dash-queue-drain"),
                    "drainQueueAsync must not start a drain thread after stop");
        } finally {
            fx.close();
        }
    }

    @Test
    void pollNextPendingReturnsNullWhenStoppedAfterDrainStarts(@TempDir Path temp) throws Exception {
        Fixture fx = Fixture.create(temp, "poll-stopped");
        try {
            fx.upsert("pipe-e");
            assertTrue(fx.streamer.tryReserveTestRun());
            try {
                assertEquals(true, fx.mgr.triggerNow("pipe-e").get("queued"));
            } finally {
                fx.streamer.releaseTestRunReservation();
            }
            Object lock = field(fx.mgr, "lock").get(fx.mgr);
            AtomicReference<Throwable> error = new AtomicReference<>();
            CountDownLatch started = new CountDownLatch(1);
            Thread drainer = new Thread(() -> {
                started.countDown();
                try {
                    fx.mgr.drainNextFromQueue();
                } catch (Throwable t) {
                    error.set(t);
                }
            }, "test-poll-stopped");
            synchronized (lock) {
                drainer.start();
                assertTrue(started.await(5, TimeUnit.SECONDS));
                awaitState(drainer, Thread.State.BLOCKED, 5_000L);
                setStopped(fx.mgr, true);
            }
            drainer.join(5_000L);
            assertNull(error.get(), String.valueOf(error.get()));
            assertTrue(fx.streamer.listTasks().isEmpty(), "stopped poll must not launch the queued pipeline");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> queued = (List<Map<String, Object>>) fx.mgr.listSchedules().get("queuedPipelines");
            assertEquals(1, queued.size(), "stopped poll must leave the FIFO entry in place");
        } finally {
            fx.close();
        }
    }

    @Test
    void drainNextFromQueueReturnsWhenStoppedAfterSuccessfulPoll(@TempDir Path temp) throws Exception {
        Fixture fx = Fixture.create(temp, "drain-after-poll");
        try {
            fx.upsert("pipe-f");
            assertTrue(fx.streamer.tryReserveTestRun());
            try {
                assertEquals(true, fx.mgr.triggerNow("pipe-f").get("queued"));
            } finally {
                fx.streamer.releaseTestRunReservation();
            }
            CountDownLatch inPoll = new CountDownLatch(1);
            CountDownLatch releasePoll = new CountDownLatch(1);
            replaceQueueWithBlockingPoll(fx.mgr, inPoll, releasePoll);

            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread drainer = new Thread(() -> {
                try {
                    fx.mgr.drainNextFromQueue();
                } catch (Throwable t) {
                    error.set(t);
                }
            }, "test-drain-stopped-after-poll");
            drainer.start();
            assertTrue(inPoll.await(5, TimeUnit.SECONDS), "drain must poll the FIFO queue");
            setStopped(fx.mgr, true);
            releasePoll.countDown();
            drainer.join(5_000L);
            assertNull(error.get(), String.valueOf(error.get()));
            assertTrue(fx.streamer.listTasks().isEmpty(),
                    "drain must not launch a pipeline polled after the scheduler stopped");
        } finally {
            fx.close();
        }
    }

    @Test
    void stopJoinsDrainThreadThatInvokesStopOnItself(@TempDir Path temp) throws Exception {
        Fixture fx = Fixture.create(temp, "drain-self-stop");
        CountDownLatch stoppedFromDrain = new CountDownLatch(1);
        AtomicBoolean stopReturnedOnDrain = new AtomicBoolean();
        fx.streamer.addListener(entry -> {
            if (entry.line() != null && entry.line().contains("triggered")
                    && Thread.currentThread().getName().equals("shaft-dash-queue-drain")) {
                fx.mgr.stop();
                stopReturnedOnDrain.set(true);
                stoppedFromDrain.countDown();
            }
        });
        try {
            fx.upsert("pipe-g");
            assertTrue(fx.streamer.tryReserveTestRun());
            try {
                assertEquals(true, fx.mgr.triggerNow("pipe-g").get("queued"));
            } finally {
                fx.streamer.releaseTestRunReservation();
            }
            fx.mgr.start();
            CountDownLatch seedEnded = latchForTestRunEnd(fx.streamer);
            new TestRunner(fx.repo, fx.streamer).startRun(Map.of("testScope", "all", "autoAllure", false));
            assertTrue(seedEnded.await(15, TimeUnit.SECONDS), "seed run must finish so the queue can drain");
            assertTrue(stoppedFromDrain.await(10, TimeUnit.SECONDS),
                    "drain thread must be able to call stop() without joining itself");
            assertTrue(stopReturnedOnDrain.get());
        } finally {
            fx.close();
        }
    }

    @Test
    void stopReturnsAfterDrainJoinDeadlineWhenDrainStaysAlive(@TempDir Path temp) throws Exception {
        BlockedDrain blocked = BlockedDrain.start(temp, "drain-deadline");
        try {
            CountDownLatch stopReturned = new CountDownLatch(1);
            Thread stopper = new Thread(() -> {
                blocked.mgr.stop();
                stopReturned.countDown();
            }, "test-stop-drain-deadline");
            stopper.start();
            assertFalse(stopReturned.await(300, TimeUnit.MILLISECONDS),
                    "stop must wait while the drain thread is still alive");
            assertTrue(stopReturned.await(3, TimeUnit.SECONDS),
                    "stop must return after the 2s drain-join deadline");
            assertTrue(blocked.drain.isAlive(), "drain may still be alive after the join deadline");
            blocked.prepareRelease.countDown();
            blocked.drain.join(5_000L);
            assertFalse(blocked.drain.isAlive());
            stopper.join(1_000L);
        } finally {
            blocked.close();
        }
    }

    @Test
    void interruptedStopRestoresInterruptFlagAfterJoiningDrain(@TempDir Path temp) throws Exception {
        BlockedDrain blocked = BlockedDrain.start(temp, "drain-interrupt");
        try {
            CountDownLatch stopEntered = new CountDownLatch(1);
            CountDownLatch stopReturned = new CountDownLatch(1);
            AtomicBoolean interruptRestored = new AtomicBoolean();
            Thread stopper = new Thread(() -> {
                stopEntered.countDown();
                blocked.mgr.stop();
                interruptRestored.set(Thread.currentThread().isInterrupted());
                stopReturned.countDown();
            }, "test-stop-drain-interrupt");
            stopper.start();
            assertTrue(stopEntered.await(5, TimeUnit.SECONDS));
            assertFalse(stopReturned.await(300, TimeUnit.MILLISECONDS),
                    "stop must be blocked in drain join before the interrupt");
            stopper.interrupt();
            blocked.prepareRelease.countDown();
            assertTrue(stopReturned.await(3, TimeUnit.SECONDS), "interrupted stop must still return");
            assertTrue(interruptRestored.get(), "stop must restore the interrupt flag");
            assertFalse(blocked.drain.isAlive(), "drain thread must exit after release");
            stopper.join(1_000L);
        } finally {
            blocked.close();
        }
    }

    @Test
    void scheduleEngineHonoursRunConfigAutoAllureWhenTopLevelKeyOmitted(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("engine-autoallure"));
        createFakeWrapper(repo);
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
        TestRunner runner = new TestRunner(repo, streamer);
        ScheduleEngine engine = new ScheduleEngine(repo, runner, streamer, new ResultInspector(repo));
        try {
            Map<String, Object> nightlyOff = Map.of(
                    "id", "cfg-off",
                    "name", "Cfg Off",
                    "runConfig", Map.of("runType", "nightly", "testScope", "all", "autoAllure", false));
            CountDownLatch offEnded = latchForTestRunEnd(streamer);
            Map<String, Object> offLaunch = engine.launchPipeline("cfg-off", nightlyOff, "manual");
            assertEquals(true, offLaunch.get("triggered"));
            assertTrue(offEnded.await(15, TimeUnit.SECONDS));
            List<Map<String, Object>> recorded = new ArrayList<>();
            engine.handleLogEvent(
                    new DashboardProcessStreamer.LogEntry(
                            1L, "", "end", String.valueOf(offLaunch.get("taskId")),
                            "Cfg Off", "test-run", "succeeded"),
                    Map.of("cfg-off", nightlyOff),
                    (pid, entry) -> recorded.add(entry),
                    () -> { });
            assertEquals(1, recorded.size());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> offStages = (List<Map<String, Object>>) recorded.getFirst().get("stages");
            assertEquals("skipped", offStages.get(3).get("status"),
                    "runConfig.autoAllure=false must win over the nightly default");

            Map<String, Object> immediateOn = Map.of(
                    "id", "cfg-on",
                    "name", "Cfg On",
                    "runConfig", Map.of("runType", "immediate", "testScope", "all", "autoAllure", true));
            CountDownLatch onEnded = latchForTestRunEnd(streamer);
            Map<String, Object> onLaunch = engine.launchPipeline("cfg-on", immediateOn, "manual");
            assertEquals(true, onLaunch.get("triggered"));
            assertTrue(onEnded.await(15, TimeUnit.SECONDS));
            engine.handleLogEvent(
                    new DashboardProcessStreamer.LogEntry(
                            2L, "", "end", String.valueOf(onLaunch.get("taskId")),
                            "Cfg On", "test-run", "succeeded"),
                    Map.of("cfg-on", immediateOn),
                    (pid, entry) -> recorded.add(entry),
                    () -> { });
            assertEquals(2, recorded.size());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> onStages = (List<Map<String, Object>>) recorded.get(1).get("stages");
            assertEquals("passed", recorded.get(1).get("status"));
            assertNotNull(onStages.get(3).get("status"),
                    "runConfig.autoAllure=true must be honoured when the top-level key is omitted");
        } finally {
            streamer.stopAllRunningTasks();
        }
    }

    @Test
    void scheduleEngineStoppedSupplierRefusesLaunch(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("engine-stopped"));
        createFakeWrapper(repo);
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
        ScheduleEngine engine = new ScheduleEngine(
                repo, new TestRunner(repo, streamer), streamer, new ResultInspector(repo),
                null, () -> true);
        try {
            Map<String, Object> pipe = Map.of(
                    "id", "halt", "name", "Halt",
                    "runConfig", Map.of("testScope", "all", "autoAllure", false));
            Map<String, Object> launched = engine.launchPipeline("halt", pipe, "manual");
            assertEquals(false, launched.get("triggered"));
            assertEquals("Scheduler is stopped", launched.get("message"));
            assertTrue(streamer.listTasks().isEmpty());
        } finally {
            streamer.stopAllRunningTasks();
        }
    }

    private static void createFakeWrapper(Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path mvnw = repo.resolve("mvnw");
        Files.writeString(mvnw,
                "#!/bin/sh\necho 'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0'\nexit 0\n",
                StandardCharsets.UTF_8);
        mvnw.toFile().setExecutable(true);
        Files.writeString(repo.resolve("mvnw.cmd"), "@echo off\r\nexit /b 0\r\n", StandardCharsets.UTF_8);
    }

    private static CountDownLatch latchForTestRunEnd(DashboardProcessStreamer streamer) {
        CountDownLatch ended = new CountDownLatch(1);
        streamer.addListener(entry -> {
            if ("end".equals(entry.eventType()) && "test-run".equals(entry.taskKind())) {
                ended.countDown();
            }
        });
        return ended;
    }

    private static Field field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void setStopped(ScheduleManager mgr, boolean stopped) throws Exception {
        field(mgr, "stopped").setBoolean(mgr, stopped);
    }

    @SuppressWarnings("unchecked")
    private static void replacePipelinesWithBlockingGet(
            ScheduleManager mgr, CountDownLatch entered, CountDownLatch release) throws Exception {
        Field pipelinesField = field(mgr, "pipelines");
        Map<String, Map<String, Object>> current =
                (Map<String, Map<String, Object>>) pipelinesField.get(mgr);
        BlockingGetMap blocking = new BlockingGetMap(entered, release);
        blocking.putAll(current);
        pipelinesField.set(mgr, blocking);
    }

    @SuppressWarnings("unchecked")
    private static void replaceQueueWithBlockingPoll(
            ScheduleManager mgr, CountDownLatch entered, CountDownLatch release) throws Exception {
        Field queueField = field(mgr, "pendingQueue");
        Deque<ScheduleStore.PendingTrigger> current =
                (Deque<ScheduleStore.PendingTrigger>) queueField.get(mgr);
        BlockingPollDeque blocking = new BlockingPollDeque(entered, release);
        blocking.addAll(current);
        queueField.set(mgr, blocking);
    }

    private static void awaitState(Thread thread, Thread.State state, long timeoutMs) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (thread.getState() != state) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError(thread.getName() + " did not reach " + state
                        + " (was " + thread.getState() + ")");
            }
            Thread.onSpinWait();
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

    private static final class BlockingGetMap extends LinkedHashMap<String, Map<String, Object>> {
        private final CountDownLatch entered;
        private final CountDownLatch release;

        private BlockingGetMap(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        @Override
        public Map<String, Object> get(Object key) {
            entered.countDown();
            awaitIgnoringInterrupt(release);
            return super.get(key);
        }
    }

    private static final class BlockingPollDeque extends ArrayDeque<ScheduleStore.PendingTrigger> {
        private final CountDownLatch entered;
        private final CountDownLatch release;

        private BlockingPollDeque(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        @Override
        public ScheduleStore.PendingTrigger pollFirst() {
            entered.countDown();
            awaitIgnoringInterrupt(release);
            return super.pollFirst();
        }
    }

    private static final class Fixture {
        final Path repo;
        final DashboardProcessStreamer streamer;
        final ScheduleManager mgr;

        private Fixture(Path repo, DashboardProcessStreamer streamer, ScheduleManager mgr) {
            this.repo = repo;
            this.streamer = streamer;
            this.mgr = mgr;
        }

        static Fixture create(Path temp, String name) throws Exception {
            Path repo = Files.createDirectories(temp.resolve(name));
            createFakeWrapper(repo);
            DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
            ScheduleManager mgr = new ScheduleManager(
                    repo, new TestRunner(repo, streamer), streamer, new ResultInspector(repo),
                    ZoneId.of("UTC"));
            return new Fixture(repo, streamer, mgr);
        }

        void upsert(String id) throws Exception {
            mgr.upsertSchedule(Map.of(
                    "id", id,
                    "name", id,
                    "scheduleType", "cron",
                    "cronExpression", "0 6 * * *",
                    "runConfig", Map.of("testScope", "all", "autoAllure", false)));
        }

        void close() {
            mgr.stop();
            streamer.stopAllRunningTasks();
        }
    }

    private static final class BlockedDrain {
        final ScheduleManager mgr;
        final DashboardProcessStreamer streamer;
        final CountDownLatch prepareRelease;
        final Thread drain;

        private BlockedDrain(
                ScheduleManager mgr,
                DashboardProcessStreamer streamer,
                CountDownLatch prepareRelease,
                Thread drain) {
            this.mgr = mgr;
            this.streamer = streamer;
            this.prepareRelease = prepareRelease;
            this.drain = drain;
        }

        static BlockedDrain start(Path temp, String name) throws Exception {
            Path repo = Files.createDirectories(temp.resolve(name));
            createFakeWrapper(repo);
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
                public int execute(Path repoRoot, Map<String, Object> request,
                        java.util.function.Consumer<String> log) {
                    prepareStarted.countDown();
                    awaitIgnoringInterrupt(prepareRelease);
                    return 0;
                }
            });
            ScheduleManager mgr = new ScheduleManager(
                    repo, runner, streamer, new ResultInspector(repo), ZoneId.of("UTC"), setupManager);
            mgr.start();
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
                assertEquals(true, mgr.triggerNow("drain-pipe").get("queued"));
            } finally {
                streamer.releaseTestRunReservation();
            }
            CountDownLatch firstRunEnded = latchForTestRunEnd(streamer);
            runner.startRun(Map.of("testScope", "all", "autoAllure", false));
            assertTrue(firstRunEnded.await(15, TimeUnit.SECONDS), "seed run must finish so the queue can drain");
            assertTrue(prepareStarted.await(10, TimeUnit.SECONDS),
                    "queue-drain thread must enter auto-prepare");
            Thread drain = findLiveThread("shaft-dash-queue-drain");
            assertNotNull(drain, "drain thread must be alive while auto-prepare is blocked");
            return new BlockedDrain(mgr, streamer, prepareRelease, drain);
        }

        void close() {
            prepareRelease.countDown();
            mgr.stop();
            streamer.stopAllRunningTasks();
        }
    }
}
