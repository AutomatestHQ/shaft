package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WindowsWgcSessionTest {
    private static final int E_FAIL = 0x80004005;

    @Test
    void capturesDrainsResizesRereadsStagingAndClosesIdempotently() {
        try (Arena arena = Arena.ofShared()) {
            FakeWgcOps ops = new FakeWgcOps(arena, 2, 2, 8);
            ops.enqueueFrame(bgraFrame(arena, 2, 2, 8, 0x00112233, 0x00445566, 0x00778899, 0x00AABBCC));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, ops, 50L)) {
                assertTrue(session.initialize());
                assertTrue(session.initialize());
                assertEquals("ok", session.diagnostic());
                assertEquals(List.of(WindowsWgcSession.D3D_DRIVER_TYPE_HARDWARE), ops.driverTypesTried);

                BufferedImage first = session.captureFrame();
                assertNotNull(first);
                assertEquals(2, first.getWidth());
                assertEquals(2, first.getHeight());
                assertEquals(0xFF112233, first.getRGB(0, 0));
                assertEquals(0xFF445566, first.getRGB(1, 0));
                assertEquals(0xFF778899, first.getRGB(0, 1));
                assertEquals(0xFFAABBCC, first.getRGB(1, 1));
                assertEquals(1, ops.createTex2dCount);
                assertEquals(1, ops.copyResourceCount);
                assertEquals(1, ops.mapCount);
                assertEquals(1, ops.unmapCount);

                // Static screen: TryGetNextFrame returns NULL -> re-reads live staging texture without CopyResource.
                BufferedImage staticReread = session.captureFrame();
                assertNotNull(staticReread);
                assertEquals(0xFF112233, staticReread.getRGB(0, 0));
                assertEquals(1, ops.copyResourceCount);
                assertEquals(2, ops.mapCount);
                assertEquals(2, ops.unmapCount);

                // Drain multiple queued frames: newest wins, older frames closed + released immediately.
                int closedBefore = ops.closedFrames;
                int releasedBefore = ops.releasedFrames;
                ops.enqueueFrame(bgraFrame(arena, 2, 2, 8, 0x00010101, 0x00010101, 0x00010101, 0x00010101));
                ops.enqueueFrame(bgraFrame(arena, 2, 2, 8, 0x00020202, 0x00020202, 0x00020202, 0x00020202));
                ops.enqueueFrame(bgraFrame(arena, 2, 2, 8, 0x00CAFE00, 0x00030303, 0x00040404, 0x00050505));
                BufferedImage newest = session.captureFrame();
                assertNotNull(newest);
                assertEquals(0xFFCAFE00, newest.getRGB(0, 0));
                assertEquals(closedBefore + 3, ops.closedFrames);
                assertEquals(releasedBefore + 3, ops.releasedFrames);
                assertEquals(1, ops.createTex2dCount);

                // Dynamic resize + padded stride (rowPitch = 16 for width = 2).
                ops.nextWidth = 2;
                ops.nextHeight = 3;
                ops.nextContentWidth = 2;
                ops.nextContentHeight = 3;
                ops.nextRowPitch = 16;
                MemorySegment padded = arena.allocate(48L, 4L);
                padded.set(ValueLayout.JAVA_INT_UNALIGNED, 0L, 0x00102030);
                padded.set(ValueLayout.JAVA_INT_UNALIGNED, 4L, 0x00405060);
                padded.set(ValueLayout.JAVA_INT_UNALIGNED, 16L, 0x00111213);
                padded.set(ValueLayout.JAVA_INT_UNALIGNED, 20L, 0x00141516);
                padded.set(ValueLayout.JAVA_INT_UNALIGNED, 32L, 0x00212223);
                padded.set(ValueLayout.JAVA_INT_UNALIGNED, 36L, 0x00242526);
                ops.enqueueFrame(padded);
                BufferedImage resized = session.captureFrame();
                assertNotNull(resized);
                assertEquals(2, resized.getWidth());
                assertEquals(3, resized.getHeight());
                assertEquals(0xFF102030, resized.getRGB(0, 0));
                assertEquals(0xFF141516, resized.getRGB(1, 1));
                assertEquals(0xFF212223, resized.getRGB(0, 2));
                assertEquals(1, ops.recreatePoolCount);
                assertEquals(2, ops.createTex2dCount);

                session.close();
                session.close();
                assertNull(session.captureFrame());
                assertFalse(session.initialize());
            }
            assertEquals(1, ops.roUninitCount);
            assertTrue(ops.closedObjects.contains(ops.sessionPtr.address()));
            assertTrue(ops.closedObjects.contains(ops.poolPtr.address()));
            assertTrue(ops.closedObjects.contains(ops.d3dWinrtDevPtr.address()));
            assertTrue(ops.releasedObjects.contains(ops.stagingTexPtr.address()));
            assertTrue(ops.releasedObjects.contains(ops.itemPtr.address()));
            assertTrue(ops.releasedObjects.contains(ops.ctxPtr.address()));
            assertTrue(ops.releasedObjects.contains(ops.devPtr.address()));
        }
    }

    @Test
    void supportsWarpFallbackAndRpcEChangedModeWithoutRoUninitialize() {
        try (Arena arena = Arena.ofShared()) {
            FakeWgcOps ops = new FakeWgcOps(arena, 2, 2, 8);
            ops.roInitHr = WindowsWgcSession.RPC_E_CHANGED_MODE;
            ops.hardwareCreateHr = E_FAIL;
            ops.warpCreateHr = 0;
            ops.enqueueFrame(bgraFrame(arena, 2, 2, 8, 0x00ABCDEF, 0, 0, 0));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, ops, 50L)) {
                assertTrue(session.initialize());
                assertEquals(List.of(WindowsWgcSession.D3D_DRIVER_TYPE_HARDWARE,
                        WindowsWgcSession.D3D_DRIVER_TYPE_WARP), ops.driverTypesTried);
                BufferedImage img = session.captureFrame();
                assertNotNull(img);
                assertEquals(0xFFABCDEF, img.getRGB(0, 0));
            }
            assertEquals(0, ops.roUninitCount);
        }
    }

    @Test
    void rejectsMultiMonitorAndAllInitFailuresCleanly() {
        assertEquals("multi-monitor-fallback-gdi", runInitFailure(ops -> ops.monitorCount = 2));
        assertEquals("ro-init-failed:0x80004005", runInitFailure(ops -> ops.roInitHr = E_FAIL));
        assertEquals("d3d11-create-failed:0x80004005", runInitFailure(ops -> {
            ops.hardwareCreateHr = E_FAIL;
            ops.warpCreateHr = E_FAIL;
        }));
        assertEquals("qi-dxgi-device-failed:0x80004005", runInitFailure(ops -> ops.qiDxgiHr = E_FAIL));
        assertEquals("winrt-d3d-wrap-failed:0x80004005", runInitFailure(ops -> ops.wrapWinrtHr = E_FAIL));
        assertEquals("qi-d3d-winrt-failed:0x80004005", runInitFailure(ops -> ops.qiWinrtDevHr = E_FAIL));
        assertEquals("monitor-from-point-null", runInitFailure(ops -> ops.nullMonitor = true));
        assertEquals("item-factory-failed:0x80004005", runInitFailure(ops -> ops.itemFactoryHr = E_FAIL));
        assertEquals("item-factory-failed:0x00000000", runInitFailure(ops -> ops.nullItemFactory = true));
        assertEquals("create-for-monitor-failed:0x80004005", runInitFailure(ops -> ops.createForMonitorHr = E_FAIL));
        assertEquals("item-size-failed:0x80004005", runInitFailure(ops -> ops.itemSizeHr = E_FAIL));
        assertEquals("invalid-monitor-size:0x2", runInitFailure(ops -> ops.itemWidth = 0));
        assertEquals("pool-factory-failed:0x80004005", runInitFailure(ops -> ops.poolFactoryHr = E_FAIL));
        assertEquals("pool-factory-failed:0x00000000", runInitFailure(ops -> ops.nullPoolFactory = true));
        assertEquals("create-pool-failed:0x80004005", runInitFailure(ops -> ops.createPoolHr = E_FAIL));
        assertEquals("create-session-failed:0x80004005", runInitFailure(ops -> ops.createSessionHr = E_FAIL));
        assertEquals("start-capture-failed:0x80004005", runInitFailure(ops -> ops.startCaptureHr = E_FAIL));
        assertEquals("init-error:IllegalStateException", runInitFailure(ops -> ops.throwOnGetMetrics = true));
    }

    @Test
    void handlesInitialFrameTimeoutAndPerFrameFailures() {
        try (Arena arena = Arena.ofShared()) {
            FakeWgcOps timeoutOps = new FakeWgcOps(arena, 2, 2, 8);
            try (WindowsWgcSession session = new WindowsWgcSession(arena, timeoutOps, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("initial-frame-timeout", session.diagnostic());
            }

            FakeWgcOps surfaceFail = new FakeWgcOps(arena, 2, 2, 8);
            surfaceFail.getSurfaceHr = E_FAIL;
            surfaceFail.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, surfaceFail, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("get-surface-failed:0x80004005", session.diagnostic());
            }

            FakeWgcOps accessFail = new FakeWgcOps(arena, 2, 2, 8);
            accessFail.qiAccessHr = E_FAIL;
            accessFail.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, accessFail, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("qi-dxgi-access-failed:0x80004005", session.diagnostic());
            }

            FakeWgcOps texFail = new FakeWgcOps(arena, 2, 2, 8);
            texFail.getDxgiTexHr = E_FAIL;
            texFail.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, texFail, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("get-texture2d-failed:0x80004005", session.diagnostic());
            }

            FakeWgcOps stagingFail = new FakeWgcOps(arena, 2, 2, 8);
            stagingFail.createTexHr = E_FAIL;
            stagingFail.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, stagingFail, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("create-staging-failed:0x80004005", session.diagnostic());
            }

            FakeWgcOps mapFail = new FakeWgcOps(arena, 2, 2, 8);
            mapFail.mapHr = E_FAIL;
            mapFail.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, mapFail, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("map-failed:0x80004005", session.diagnostic());
            }

            FakeWgcOps badTexSize = new FakeWgcOps(arena, 2, 2, 8);
            badTexSize.nextWidth = 0;
            badTexSize.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, badTexSize, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("invalid-texture-size:0x2", session.diagnostic());
            }
        }
    }

    @Test
    void handlesCrossThreadCloseAndInterruptedClose() throws Exception {
        try (Arena arena = Arena.ofShared()) {
            // Cross-thread close runs roInitialize and roUninitialize on the same dedicated COM worker thread.
            Thread callerThread = Thread.currentThread();
            for (int cycle = 0; cycle < 3; cycle++) {
                FakeWgcOps crossOps = new FakeWgcOps(arena, 2, 2, 8);
                WindowsWgcSession crossSession = new WindowsWgcSession(arena, crossOps, 5L);
                assertTrue(crossSession.initialize());
                Thread closer = new Thread(crossSession::close, "wgc-closer-" + cycle);
                closer.start();
                closer.join(5_000L);
                assertEquals(1, crossOps.roInitCount);
                assertEquals(1, crossOps.roUninitCount);
                Thread initThread = Objects.requireNonNull(crossOps.roInitThread);
                assertSame(initThread, crossOps.roUninitThread);
                assertEquals("shaft-wgc-com", initThread.getName());
                assertNotEquals(callerThread, initThread);
                assertNotEquals(closer, initThread);
            }

            // Close with caller interrupt flag set still completes COM teardown and preserves interrupt flag.
            FakeWgcOps intCloseOps = new FakeWgcOps(arena, 2, 2, 8);
            WindowsWgcSession intCloseSession = new WindowsWgcSession(arena, intCloseOps, 5L);
            assertTrue(intCloseSession.initialize());
            Thread.currentThread().interrupt();
            try {
                intCloseSession.close();
                assertTrue(Thread.interrupted());
            } finally {
                Thread.interrupted();
            }
            assertEquals(1, intCloseOps.roUninitCount);
            assertSame(intCloseOps.roInitThread, intCloseOps.roUninitThread);

            // Interrupted initialize fails fast without running COM work and preserves interrupt flag.
            FakeWgcOps intInitOps = new FakeWgcOps(arena, 2, 2, 8);
            try (WindowsWgcSession intInitSession = new WindowsWgcSession(arena, intInitOps, 5L)) {
                Thread.currentThread().interrupt();
                try {
                    assertFalse(intInitSession.initialize());
                    assertEquals("init-interrupted", intInitSession.diagnostic());
                    assertTrue(Thread.interrupted());
                } finally {
                    Thread.interrupted();
                }
                assertEquals(0, intInitOps.roInitCount);
            }
        }
    }

    @Test
    void handlesInitInterruptedMidFlightAndCloseTimeoutWithoutPrematureArenaClose() throws Exception {
        // 1. Mid-flight interrupted initialize: late COM thread sees closed=true and cleans up without marking ok.
        try (Arena arena = Arena.ofShared()) {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicBoolean comInterrupted = new AtomicBoolean();
            AtomicBoolean initReturned = new AtomicBoolean(true);
            FakeWgcOps slowInit = new FakeWgcOps(arena, 2, 2, 8);
            slowInit.onStartCapture = () -> {
                entered.countDown();
                try {
                    assertFalse(release.await(5L, TimeUnit.SECONDS),
                            "COM init thread should be interrupted before release latch opens");
                } catch (InterruptedException ignored) {
                    // Continue to test late completion when initCaller has already set cancelled=true.
                    comInterrupted.set(true);
                }
            };
            WindowsWgcSession session = new WindowsWgcSession(arena, slowInit, 5L);
            Thread initCaller = new Thread(() -> initReturned.set(session.initialize()), "wgc-init-caller");
            initCaller.start();
            try {
                assertTrue(entered.await(5L, TimeUnit.SECONDS));
                initCaller.interrupt();
                initCaller.join(5_000L);
            } finally {
                release.countDown();
            }
            assertFalse(initCaller.isAlive(), "wgc-init-caller did not exit after interrupt");
            assertTrue(comInterrupted.get(), "Expected future.cancel(true) to interrupt COM init thread");
            assertFalse(initReturned.get());
            assertEquals("init-interrupted", session.diagnostic());
            assertNull(session.captureFrame());
            assertEquals(1, slowInit.roUninitCount);
        }

        // 2. Close teardown timeout: returns false from awaitTeardown and skips premature Arena.close().
        Arena owned = createOwnedSharedArena();
        CountDownLatch inRelease = new CountDownLatch(1);
        CountDownLatch allowExit = new CountDownLatch(1);
        try {
            FakeWgcOps hangingTeardown = new FakeWgcOps(owned, 2, 2, 8);
            hangingTeardown.onRoUninit = () -> {
                inRelease.countDown();
                while (allowExit.getCount() > 0) {
                    try {
                        allowExit.await(100L, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        // Simulate non-interruptible native COM teardown stuck past deadline.
                    }
                }
            };
            WindowsWgcSession session = new WindowsWgcSession(
                    owned, true, hangingTeardown, 5L, "pending", TimeUnit.MILLISECONDS.toNanos(200L));
            assertTrue(session.initialize());
            session.close();
            assertTrue(inRelease.await(5L, TimeUnit.SECONDS));
            assertTrue(owned.scope().isAlive(), "Owned arena must stay alive when teardown timed out");
        } finally {
            allowExit.countDown();
            if (owned.scope().isAlive()) {
                owned.close();
            }
        }
    }

    @Test
    void handlesPollErrorsFormatChecksInterruptAndResizeEdges() {
        try (Arena arena = Arena.ofShared()) {

            // tryGetNextFrame hr < 0 aborts immediately without masking as initial-frame-timeout.
            FakeWgcOps pollFail = new FakeWgcOps(arena, 2, 2, 8);
            pollFail.tryGetFrameHr = E_FAIL;
            try (WindowsWgcSession session = new WindowsWgcSession(arena, pollFail, 500L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("try-get-frame-failed:0x80004005", session.diagnostic());
            }

            // Unsupported DXGI texture format is rejected before BGRA copy.
            FakeWgcOps badFmt = new FakeWgcOps(arena, 2, 2, 8);
            badFmt.nextFormat = 10;
            badFmt.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, badFmt, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("unsupported-format:10", session.diagnostic());
            }

            // Unexpected throw during captureFrame sets capture-error diagnostic.
            FakeWgcOps throwOps = new FakeWgcOps(arena, 2, 2, 8);
            throwOps.throwOnTryGetFrame = true;
            try (WindowsWgcSession session = new WindowsWgcSession(arena, throwOps, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("capture-error:IllegalStateException", session.diagnostic());
            }

            // Interrupted initial wait records initial-frame-interrupted and restores interrupt flag.
            FakeWgcOps intOps = new FakeWgcOps(arena, 2, 2, 8);
            try (WindowsWgcSession session = new WindowsWgcSession(arena, intOps, 50L)) {
                assertTrue(session.initialize());
                Thread.currentThread().interrupt();
                try {
                    assertNull(session.captureFrame());
                    assertEquals("initial-frame-interrupted", session.diagnostic());
                    assertTrue(Thread.interrupted());
                } finally {
                    Thread.interrupted();
                }
            }

            // Interrupted capture after a frame is already staged records capture-interrupted.
            FakeWgcOps intCapOps = new FakeWgcOps(arena, 2, 2, 8);
            intCapOps.enqueueFrame(bgraFrame(arena, 2, 2, 8, 0x00112233, 0, 0, 0));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, intCapOps, 50L)) {
                assertTrue(session.initialize());
                assertNotNull(session.captureFrame());
                Thread.currentThread().interrupt();
                try {
                    assertNull(session.captureFrame());
                    assertEquals("capture-interrupted", session.diagnostic());
                    assertTrue(Thread.interrupted());
                } finally {
                    Thread.interrupted();
                }
            }

            // Resize edges: failed contentSize falls back to tex dims; failed recreatePool still stages frame.
            FakeWgcOps resizeEdge = new FakeWgcOps(arena, 2, 2, 8);
            resizeEdge.contentSizeHr = E_FAIL;
            resizeEdge.recreatePoolHr = E_FAIL;
            resizeEdge.nextWidth = 3;
            resizeEdge.nextHeight = 2;
            resizeEdge.nextRowPitch = 12;
            resizeEdge.enqueueFrame(bgraFrame(arena, 3, 2, 12, 0x00112233, 0, 0, 0, 0, 0));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, resizeEdge, 5L)) {
                assertTrue(session.initialize());
                BufferedImage img = session.captureFrame();
                assertNotNull(img);
                assertEquals(3, img.getWidth());
                assertEquals(1, resizeEdge.recreatePoolCount);
            }
        }
    }

    @Test
    void coversFrameSourceWgcWiringAndFallbackOnMultiMonitor() {
        BufferedImage fallbackImg = new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB);
        DesktopFrameCapturer.FrameSource fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);

        // Success path through WindowsNativeFrameSource constructor accepting Supplier<WindowsWgcSession>.
        AtomicInteger openCalls = new AtomicInteger();
        try (Arena arena = Arena.ofShared()) {
            FakeWgcOps ops = new FakeWgcOps(arena, 4, 2, 16);
            ops.enqueueFrame(bgraFrame(arena, 4, 2, 16, 0x00123456, 0, 0, 0, 0, 0, 0, 0));
            try (WindowsNativeFrameSource src = new WindowsNativeFrameSource(
                    fallback, Set.of(), () -> {
                        openCalls.incrementAndGet();
                        return new WindowsWgcSession(arena, ops, 5L);
                    }, () -> { throw new IllegalStateException("GDI should not run"); }, () -> true)) {
                BufferedImage img = src.capture();
                assertEquals(4, img.getWidth());
                assertEquals(0xFF123456, img.getRGB(0, 0));
                assertEquals("wgc-d3d11", src.backendName());
                assertEquals("ok", src.wgcDiagnostic());
                assertTrue(src.lastCaptureNanos() >= 0L);
                assertEquals(1, openCalls.get());
            }
        }

        // Failure path: multi-monitor WGC init fails once -> records diagnostic, falls back, does NOT retry.
        AtomicInteger failOpenCalls = new AtomicInteger();
        try (Arena arena = Arena.ofShared()) {
            FakeWgcOps multiMon = new FakeWgcOps(arena, 4, 2, 16);
            multiMon.monitorCount = 2;
            try (WindowsNativeFrameSource src = new WindowsNativeFrameSource(
                    fallback, Set.of(), () -> {
                        failOpenCalls.incrementAndGet();
                        return new WindowsWgcSession(arena, multiMon, 5L);
                    }, () -> { throw new IllegalStateException("no gdi"); }, () -> true)) {
                assertEquals(3, src.capture().getWidth());
                assertEquals("robot-fallback", src.backendName());
                assertEquals("multi-monitor-fallback-gdi", src.wgcDiagnostic());
                assertEquals(3, src.capture().getWidth());
                assertEquals(1, failOpenCalls.get());
            }
        }
    }

    @Test
    void coversFrameSourceOffWindowsThrowingOpenerAndTimeoutNoRetry() {
        BufferedImage fallbackImg = new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB);
        DesktopFrameCapturer.FrameSource fallback = new DesktopFrameCapturer.MockFrameSource(fallbackImg);

        // Off-Windows short-circuit.
        try (WindowsNativeFrameSource offWin = new WindowsNativeFrameSource(
                fallback, Set.of(), () -> { throw new AssertionError("must not open off Windows"); },
                () -> { throw new AssertionError("must not open GDI off Windows"); }, () -> false)) {
            assertEquals(3, offWin.capture().getWidth());
            assertEquals("not-windows", offWin.wgcDiagnostic());
        }

        // Opener throws -> records error diagnostic and falls back cleanly.
        try (WindowsNativeFrameSource throwing = new WindowsNativeFrameSource(
                fallback, Set.of(), () -> { throw new IllegalStateException("boom"); },
                () -> { throw new IllegalStateException("no gdi"); }, () -> true)) {
            assertEquals(3, throwing.capture().getWidth());
            assertEquals("error:IllegalStateException", throwing.wgcDiagnostic());
        }

        // Initial frame timeout -> closes WGC session, records diagnostic, falls back without retry.
        AtomicInteger timeoutOpens = new AtomicInteger();
        try (Arena arena = Arena.ofShared()) {
            FakeWgcOps timeoutOps = new FakeWgcOps(arena, 4, 2, 16);
            try (WindowsNativeFrameSource timeoutSrc = new WindowsNativeFrameSource(
                    fallback, Set.of(), () -> {
                        timeoutOpens.incrementAndGet();
                        return new WindowsWgcSession(arena, timeoutOps, 5L);
                    }, () -> { throw new IllegalStateException("no gdi"); }, () -> true)) {
                assertEquals(3, timeoutSrc.capture().getWidth());
                assertEquals("initial-frame-timeout", timeoutSrc.wgcDiagnostic());
                assertEquals(3, timeoutSrc.capture().getWidth());
                assertEquals(1, timeoutOpens.get());
            }
        }

        if (!WindowsNativeFrameSource.isWindows()) {
            try (WindowsWgcSession nativeStub = WindowsWgcSession.openNative()) {
                assertEquals("not-windows", nativeStub.diagnostic());
                assertFalse(nativeStub.initialize());
                assertNull(nativeStub.captureFrame());
            }
        }

        // Owned arena is closed deterministically on close().
        Arena owned = createOwnedSharedArena();
        try (WindowsWgcSession ownedSession = new WindowsWgcSession(owned, true, null, 5L, "owned")) {
            assertTrue(owned.scope().isAlive());
            ownedSession.close();
            assertFalse(owned.scope().isAlive());
        }
    }

    // Closed deterministically by the owning WindowsWgcSession.close() call in the test above.
    @SuppressWarnings("MustBeClosedChecker")
    private static Arena createOwnedSharedArena() {
        return Arena.ofShared();
    }

    @Test
    void exercisesNativeWgcOpsVtableDispatchCachingAndActivationFactory() throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            NativeOpsStub stub = new NativeOpsStub(arena);
            WindowsWgcSession.NativeWgcOps ops = stub.createOps();
            MemorySegment obj = stub.newComObj(arena);
            MemorySegment poolObj = stub.newComObj(arena);
            MemorySegment staticsObj = stub.newComObj(arena);
            MemorySegment sessionObj = stub.newComObj(arena);
            MemorySegment frameObj = stub.newComObj(arena);
            MemorySegment texObj = stub.newComObj(arena);
            MemorySegment out = arena.allocate(ValueLayout.ADDRESS);
            MemorySegment buf = arena.allocate(48L, 8L);

            assertEquals(1, ops.getSystemMetrics(WindowsWgcSession.SM_CMONITORS));
            assertEquals(0, ops.roInitialize(WindowsWgcSession.RO_INIT_MULTITHREADED));
            ops.roUninitialize();
            assertEquals(1, stub.roUninitCalls);
            assertEquals(0, ops.d3d11CreateDevice(1, 0x20, 7, out, out));
            assertEquals(0, ops.createDirect3D11DeviceFromDxgiDevice(obj, out));
            assertEquals(stub.monitorPtr.address(), ops.monitorFromPoint(0, 0, 1).address());

            assertEquals(0, ops.getActivationFactory(WindowsNativeFrameSource.WGC_ITEM_CLASS, buf, out));
            assertEquals(1, stub.deleteStrCalls);
            stub.createStrHr = E_FAIL;
            assertEquals(E_FAIL, ops.getActivationFactory(WindowsNativeFrameSource.WGC_ITEM_CLASS, buf, out));
            assertEquals(1, stub.deleteStrCalls);

            assertEquals(0, ops.queryInterface(obj, buf, out));
            ops.releaseCom(obj);
            assertEquals(0, ops.closeClosable(obj, buf));
            stub.qiHr = E_FAIL;
            assertEquals(E_FAIL, ops.closeClosable(obj, buf));
            stub.qiWritesOutOnError = true;
            int releasesBeforeQiFail = stub.releaseCalls;
            assertEquals(E_FAIL, ops.closeClosable(obj, buf));
            assertEquals(releasesBeforeQiFail + 1, stub.releaseCalls,
                    "closeClosable must release non-null out-pointer returned on hr < 0");
            stub.qiWritesOutOnError = false;
            stub.qiHr = 0;

            assertEquals(0, ops.createForMonitor(obj, stub.monitorPtr, buf, out));
            assertEquals(0, ops.getCaptureItemSize(obj, buf));
            assertEquals(0, ops.createFreeThreadedPool(staticsObj, obj, 87, 2, 16, 16, out));
            assertEquals(0, ops.recreatePool(poolObj, obj, 87, 2, 16, 16));
            assertEquals(0, ops.createCaptureSession(poolObj, obj, out));
            assertEquals(0, ops.startCapture(sessionObj));
            assertEquals(0, ops.tryGetNextFrame(poolObj, out));
            int downcallsAfterFirst = stub.downcallCount;
            assertEquals(0, ops.tryGetNextFrame(poolObj, out));
            assertEquals(downcallsAfterFirst, stub.downcallCount, "vtable handle must be cached per (vtable, slot)");
            assertEquals(0, ops.getFrameSurface(frameObj, out));
            assertEquals(0, ops.getFrameContentSize(frameObj, buf));
            assertEquals(0, ops.getDxgiInterface(frameObj, buf, out));
            ops.getTexture2DDesc(texObj, buf);
            assertEquals(0, ops.createTexture2D(obj, buf, out));
            ops.copyResource(obj, obj, obj);
            assertEquals(0, ops.mapResource(obj, obj, 0, 1, 0, buf));
            ops.unmapResource(obj, obj, 0);

            MemorySegment nullVtable = arena.allocate(ValueLayout.ADDRESS);
            nullVtable.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            assertThrows(IllegalStateException.class, () -> ops.startCapture(nullVtable));
            assertThrows(IllegalStateException.class, () -> ops.startCapture(MemorySegment.NULL));
        }
    }

    @Test
    void coversStagingDescCopyValidationAndVtableGuards() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(WindowsWgcSession.D3D11_TEXTURE2D_DESC_BYTES, 4L);
            WindowsWgcSession.buildStagingTextureDesc(desc, 128, 72, WindowsWgcSession.DXGI_FORMAT_B8G8R8A8_UNORM);
            assertEquals(128, desc.get(ValueLayout.JAVA_INT, 0L));
            assertEquals(72, desc.get(ValueLayout.JAVA_INT, 4L));
            assertEquals(1, desc.get(ValueLayout.JAVA_INT, 8L));
            assertEquals(1, desc.get(ValueLayout.JAVA_INT, 12L));
            assertEquals(WindowsWgcSession.DXGI_FORMAT_B8G8R8A8_UNORM, desc.get(ValueLayout.JAVA_INT, 16L));
            assertEquals(1, desc.get(ValueLayout.JAVA_INT, 20L));
            assertEquals(0, desc.get(ValueLayout.JAVA_INT, 24L));
            assertEquals(WindowsWgcSession.D3D11_USAGE_STAGING, desc.get(ValueLayout.JAVA_INT, 28L));
            assertEquals(0, desc.get(ValueLayout.JAVA_INT, 32L));
            assertEquals(WindowsWgcSession.D3D11_CPU_ACCESS_READ, desc.get(ValueLayout.JAVA_INT, 36L));
            assertEquals(0, desc.get(ValueLayout.JAVA_INT, 40L));

            MemorySegment packed = bgraFrame(arena, 2, 1, 8, 0x00112233, 0x00445566);
            BufferedImage ok = WindowsWgcSession.copyMappedBgraPixels(packed, 2, 1, 8);
            assertEquals(0xFF112233, ok.getRGB(0, 0));
            assertEquals(0xFF445566, ok.getRGB(1, 0));
            BufferedImage reinterpreted = WindowsWgcSession.copyMappedBgraPixels(
                    MemorySegment.ofAddress(packed.address()), 2, 1, 8);
            assertEquals(0xFF112233, reinterpreted.getRGB(0, 0));

            assertThrows(IllegalStateException.class,
                    () -> WindowsWgcSession.copyMappedBgraPixels(MemorySegment.NULL, 2, 1, 8));
            assertThrows(IllegalArgumentException.class,
                    () -> WindowsWgcSession.copyMappedBgraPixels(packed, 0, 1, 8));
            assertThrows(IllegalArgumentException.class,
                    () -> WindowsWgcSession.copyMappedBgraPixels(packed, 2, 1, 4));
            assertThrows(IllegalArgumentException.class,
                    () -> WindowsWgcSession.copyMappedBgraPixels(packed, 2, 200_000, 1500));

            assertThrows(IllegalStateException.class,
                    () -> WindowsWgcSession.resolveVtableFn(MemorySegment.NULL, 0));
            MemorySegment nullVtableObj = arena.allocate(ValueLayout.ADDRESS);
            nullVtableObj.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            assertThrows(IllegalStateException.class,
                    () -> WindowsWgcSession.resolveVtableFn(nullVtableObj, 0));

            MemorySegment vtable = arena.allocate(ValueLayout.ADDRESS.byteSize() * 4L, ValueLayout.ADDRESS.byteSize());
            vtable.setAtIndex(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            MemorySegment validFn = arena.allocate(8L);
            vtable.setAtIndex(ValueLayout.ADDRESS, 1L, validFn);
            MemorySegment comObj = arena.allocate(ValueLayout.ADDRESS);
            comObj.set(ValueLayout.ADDRESS, 0L, vtable);
            assertThrows(IllegalStateException.class, () -> WindowsWgcSession.resolveVtableFn(comObj, 0));
            assertEquals(validFn.address(), WindowsWgcSession.resolveVtableFn(comObj, 1).address());
        }
    }

    @Test
    void rejectsUnsupportedTextureLayoutsBeforeCopyResource() {
        assertLayoutRejected(2, 1, 1, "unsupported-texture-layout:2x1x1");
        assertLayoutRejected(1, 2, 1, "unsupported-texture-layout:1x2x1");
        assertLayoutRejected(1, 1, 4, "unsupported-texture-layout:1x1x4");
    }

    private static void assertLayoutRejected(int mipLevels, int arraySize, int sampleCount, String expectedDiag) {
        try (Arena arena = Arena.ofShared()) {
            FakeWgcOps ops = new FakeWgcOps(arena, 2, 2, 8);
            ops.nextMipLevels = mipLevels;
            ops.nextArraySize = arraySize;
            ops.nextSampleCount = sampleCount;
            ops.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, ops, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals(expectedDiag, session.diagnostic());
                assertEquals(0, ops.copyResourceCount);
            }
        }
    }

    @Test
    void releasesNonNullComOutPointersReturnedOnFailure() {
        try (Arena arena = Arena.ofShared()) {
            // createWinrtDevice
            FakeWgcOps wrapFail = new FakeWgcOps(arena, 2, 2, 8);
            wrapFail.wrapWinrtHr = E_FAIL;
            wrapFail.writeOutOnError = true;
            try (WindowsWgcSession session = new WindowsWgcSession(arena, wrapFail, 5L)) {
                assertFalse(session.initialize());
                assertEquals("winrt-d3d-wrap-failed:0x80004005", session.diagnostic());
            }
            assertTrue(wrapFail.releasedObjects.contains(wrapFail.inspectablePtr.address()));

            // startCaptureSession
            FakeWgcOps sessionFail = new FakeWgcOps(arena, 2, 2, 8);
            sessionFail.createSessionHr = E_FAIL;
            sessionFail.writeOutOnError = true;
            try (WindowsWgcSession session = new WindowsWgcSession(arena, sessionFail, 5L)) {
                assertFalse(session.initialize());
                assertEquals("create-session-failed:0x80004005", session.diagnostic());
            }
            assertTrue(sessionFail.closedObjects.contains(sessionFail.sessionPtr.address()));
            assertTrue(sessionFail.releasedObjects.contains(sessionFail.sessionPtr.address()));

            // createDeviceWithFallback (HARDWARE fail before WARP + WARP fail)
            FakeWgcOps hwFail = new FakeWgcOps(arena, 2, 2, 8);
            hwFail.hardwareCreateHr = E_FAIL;
            hwFail.warpCreateHr = E_FAIL;
            hwFail.writeOutOnError = true;
            try (WindowsWgcSession session = new WindowsWgcSession(arena, hwFail, 5L)) {
                assertFalse(session.initialize());
                assertEquals("d3d11-create-failed:0x80004005", session.diagnostic());
            }
            long devReleases = hwFail.releasedObjects.stream()
                    .filter(addr -> addr == hwFail.devPtr.address()).count();
            long ctxReleases = hwFail.releasedObjects.stream()
                    .filter(addr -> addr == hwFail.ctxPtr.address()).count();
            assertEquals(2L, devReleases);
            assertEquals(2L, ctxReleases);

            // queryRequired
            FakeWgcOps qiFail = new FakeWgcOps(arena, 2, 2, 8);
            qiFail.qiDxgiHr = E_FAIL;
            qiFail.writeOutOnError = true;
            try (WindowsWgcSession session = new WindowsWgcSession(arena, qiFail, 5L)) {
                assertFalse(session.initialize());
                assertEquals("qi-dxgi-device-failed:0x80004005", session.diagnostic());
            }
            assertTrue(qiFail.releasedObjects.contains(qiFail.dxgiDevPtr.address()));

            // pollNextFrame
            FakeWgcOps pollFail = new FakeWgcOps(arena, 2, 2, 8);
            pollFail.tryGetFrameHr = E_FAIL;
            pollFail.writeOutOnError = true;
            pollFail.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, pollFail, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("try-get-frame-failed:0x80004005", session.diagnostic());
            }
            assertEquals(1, pollFail.closedFrames);
            assertEquals(1, pollFail.releasedFrames);
        }
    }

    @Test
    void releasesNonNullComOutPointersForMonitorPoolAndStagingOnFailure() {
        try (Arena arena = Arena.ofShared()) {
            // createForMonitor
            FakeWgcOps monitorFail = new FakeWgcOps(arena, 2, 2, 8);
            monitorFail.createForMonitorHr = E_FAIL;
            monitorFail.writeOutOnError = true;
            try (WindowsWgcSession session = new WindowsWgcSession(arena, monitorFail, 5L)) {
                assertFalse(session.initialize());
                assertEquals("create-for-monitor-failed:0x80004005", session.diagnostic());
            }
            assertTrue(monitorFail.releasedObjects.contains(monitorFail.itemPtr.address()));

            // createFreeThreadedPool
            FakeWgcOps poolFail = new FakeWgcOps(arena, 2, 2, 8);
            poolFail.createPoolHr = E_FAIL;
            poolFail.writeOutOnError = true;
            try (WindowsWgcSession session = new WindowsWgcSession(arena, poolFail, 5L)) {
                assertFalse(session.initialize());
                assertEquals("create-pool-failed:0x80004005", session.diagnostic());
            }
            assertTrue(poolFail.closedObjects.contains(poolFail.poolPtr.address()));
            assertTrue(poolFail.releasedObjects.contains(poolFail.poolPtr.address()));

            // ensureStagingTexture
            FakeWgcOps texFail = new FakeWgcOps(arena, 2, 2, 8);
            texFail.createTexHr = E_FAIL;
            texFail.writeOutOnError = true;
            texFail.enqueueFrame(bgraFrame(arena, 2, 2, 8, 1, 2, 3, 4));
            try (WindowsWgcSession session = new WindowsWgcSession(arena, texFail, 5L)) {
                assertTrue(session.initialize());
                assertNull(session.captureFrame());
                assertEquals("create-staging-failed:0x80004005", session.diagnostic());
            }
            assertTrue(texFail.releasedObjects.contains(texFail.stagingTexPtr.address()));
        }
    }

    @Test
    void probesAllRequiredWgcRuntimeSymbolsAcrossD3d11CombaseAndUser32() {
        Set<String> d3d11Syms = Set.of("D3D11CreateDevice", "CreateDirect3D11DeviceFromDXGIDevice");
        Set<String> combaseSyms = Set.of(
                "RoInitialize", "RoUninitialize", "RoGetActivationFactory",
                "WindowsCreateString", "WindowsDeleteString");
        Set<String> user32Syms = Set.of("GetSystemMetrics", "MonitorFromPoint");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment sentinel = arena.allocate(8L);
            assertTrue(WindowsNativeFrameSource.hasWgcRuntimeSymbols(
                    lookupOf(d3d11Syms, sentinel),
                    lookupOf(combaseSyms, sentinel),
                    lookupOf(user32Syms, sentinel)));
            for (String missing : d3d11Syms) {
                assertFalse(WindowsNativeFrameSource.hasWgcRuntimeSymbols(
                        lookupWithout(d3d11Syms, missing, sentinel),
                        lookupOf(combaseSyms, sentinel),
                        lookupOf(user32Syms, sentinel)), "missing d3d11 symbol: " + missing);
            }
            for (String missing : combaseSyms) {
                assertFalse(WindowsNativeFrameSource.hasWgcRuntimeSymbols(
                        lookupOf(d3d11Syms, sentinel),
                        lookupWithout(combaseSyms, missing, sentinel),
                        lookupOf(user32Syms, sentinel)), "missing combase symbol: " + missing);
            }
            for (String missing : user32Syms) {
                assertFalse(WindowsNativeFrameSource.hasWgcRuntimeSymbols(
                        lookupOf(d3d11Syms, sentinel),
                        lookupOf(combaseSyms, sentinel),
                        lookupWithout(user32Syms, missing, sentinel)), "missing user32 symbol: " + missing);
            }
        }
    }

    private static SymbolLookup lookupOf(Set<String> symbols, MemorySegment sentinel) {
        return name -> symbols.contains(name) ? Optional.of(sentinel) : Optional.empty();
    }

    private static SymbolLookup lookupWithout(Set<String> symbols, String missing, MemorySegment sentinel) {
        return name -> (!name.equals(missing) && symbols.contains(name)) ? Optional.of(sentinel) : Optional.empty();
    }

    private static String runInitFailure(java.util.function.Consumer<FakeWgcOps> mutator) {
        try (Arena arena = Arena.ofShared()) {
            FakeWgcOps ops = new FakeWgcOps(arena, 2, 2, 8);
            mutator.accept(ops);
            try (WindowsWgcSession session = new WindowsWgcSession(arena, ops, 5L)) {
                assertFalse(session.initialize());
                return session.diagnostic();
            }
        }
    }

    private static MemorySegment bgraFrame(Arena arena, int w, int h, int pitch, int... pixels) {
        MemorySegment seg = arena.allocate((long) pitch * h, 4L);
        for (int i = 0; i < pixels.length; i++) {
            int y = i / w;
            int x = i % w;
            seg.set(ValueLayout.JAVA_INT_UNALIGNED, (long) y * pitch + (long) x * 4L, pixels[i]);
        }
        return seg;
    }

    // Stub methods are bound reflectively via MethodHandles.lookup().findVirtual.
    @SuppressWarnings("UnusedMethod")
    private static final class NativeOpsStub {
        private static final int MAX_SLOT = 48;
        final MemorySegment comObj;
        final MemorySegment monitorPtr;
        private final MemorySegment hstrPtr;
        private final Map<Long, Integer> fnToSlot = new HashMap<>();
        int roUninitCalls;
        int deleteStrCalls;
        int releaseCalls;
        int createStrHr;
        int qiHr;
        boolean qiWritesOutOnError;
        int downcallCount;

        NativeOpsStub(Arena arena) {
            this.monitorPtr = arena.allocate(8L);
            this.hstrPtr = arena.allocate(8L);
            this.comObj = newComObj(arena);
        }

        MemorySegment newComObj(Arena arena) {
            long ptrSize = ValueLayout.ADDRESS.byteSize();
            MemorySegment vtable = arena.allocate(ptrSize * MAX_SLOT, ptrSize);
            for (int slot = 0; slot < MAX_SLOT; slot++) {
                MemorySegment fn = arena.allocate(8L);
                vtable.setAtIndex(ValueLayout.ADDRESS, slot, fn);
                fnToSlot.put(fn.address(), slot);
            }
            MemorySegment obj = arena.allocate(ValueLayout.ADDRESS);
            obj.set(ValueLayout.ADDRESS, 0L, vtable);
            return obj;
        }

        WindowsWgcSession.NativeWgcOps createOps() {
            return new WindowsWgcSession.NativeWgcOps(
                    this::downcall,
                    bind("getSystemMetrics", MethodType.methodType(int.class, int.class)),
                    bind("monitorFromPoint", MethodType.methodType(MemorySegment.class, MemorySegment.class, int.class)),
                    constInt(0, int.class),
                    bind("roUninit", MethodType.methodType(void.class)),
                    bind("createStr", MethodType.methodType(int.class, MemorySegment.class, int.class, MemorySegment.class)),
                    bind("deleteStr", MethodType.methodType(int.class, MemorySegment.class)),
                    constInt(0, MemorySegment.class, MemorySegment.class, MemorySegment.class),
                    constInt(0, MemorySegment.class, int.class, MemorySegment.class, int.class,
                            MemorySegment.class, int.class, int.class, MemorySegment.class,
                            MemorySegment.class, MemorySegment.class),
                    constInt(0, MemorySegment.class, MemorySegment.class));
        }

        private static MethodHandle constInt(int value, Class<?>... paramTypes) {
            return MethodHandles.dropArguments(MethodHandles.constant(int.class, value), 0, paramTypes);
        }

        private MethodHandle downcall(MemorySegment fn, FunctionDescriptor desc) {
            downcallCount++;
            int slot = fnToSlot.getOrDefault(fn.address(), -1);
            if (slot == 0) {
                return bind("qi", MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class));
            }
            if (slot == 2) {
                return bind("release", MethodType.methodType(int.class, MemorySegment.class));
            }
            MethodType mt = desc.toMethodType();
            if (mt.returnType() == void.class) {
                return MethodHandles.empty(mt);
            }
            return MethodHandles.dropArguments(MethodHandles.constant(int.class, 0), 0, mt.parameterList());
        }

        private MethodHandle bind(String name, MethodType mt) {
            try {
                return MethodHandles.lookup().findVirtual(NativeOpsStub.class, name, mt).bindTo(this);
            } catch (ReflectiveOperationException ex) {
                throw new LinkageError("Failed to bind NativeOpsStub method: " + name, ex);
            }
        }

        int getSystemMetrics(int idx) {
            return idx == WindowsWgcSession.SM_CMONITORS ? 1 : 0;
        }

        MemorySegment monitorFromPoint(MemorySegment pt, int flags) {
            assertNotNull(pt);
            assertEquals(WindowsWgcSession.MONITOR_DEFAULTTOPRIMARY, flags);
            return monitorPtr;
        }

        void roUninit() {
            roUninitCalls++;
        }

        int createStr(MemorySegment buf, int len, MemorySegment out) {
            assertNotNull(buf);
            assertTrue(len > 0);
            if (createStrHr < 0) {
                return createStrHr;
            }
            out.set(ValueLayout.ADDRESS, 0L, hstrPtr);
            return 0;
        }

        int deleteStr(MemorySegment hstr) {
            assertEquals(hstrPtr.address(), hstr.address());
            deleteStrCalls++;
            return 0;
        }

        int qi(MemorySegment self, MemorySegment iid, MemorySegment out) {
            assertNotNull(self);
            assertNotNull(iid);
            if (qiHr < 0) {
                if (qiWritesOutOnError) {
                    out.set(ValueLayout.ADDRESS, 0L, comObj);
                }
                return qiHr;
            }
            out.set(ValueLayout.ADDRESS, 0L, comObj);
            return 0;
        }

        int release(MemorySegment self) {
            assertNotNull(self);
            releaseCalls++;
            return -1;
        }
    }

    private static final class FakeWgcOps implements WindowsWgcSession.WgcOps {
        final MemorySegment devPtr;
        final MemorySegment ctxPtr;
        final MemorySegment dxgiDevPtr;
        final MemorySegment inspectablePtr;
        final MemorySegment d3dWinrtDevPtr;
        final MemorySegment hMonitor;
        final MemorySegment interopPtr;
        final MemorySegment itemPtr;
        final MemorySegment statics2Ptr;
        final MemorySegment poolPtr;
        final MemorySegment sessionPtr;
        final MemorySegment surfacePtr;
        final MemorySegment accessPtr;
        final MemorySegment frameTexPtr;
        final MemorySegment stagingTexPtr;

        final Deque<MemorySegment> frameQueue = new ArrayDeque<>();
        final List<Integer> driverTypesTried = new ArrayList<>();
        final List<Long> closedObjects = new ArrayList<>();
        final List<Long> releasedObjects = new ArrayList<>();

        int monitorCount = 1;
        int roInitHr;
        int hardwareCreateHr;
        int warpCreateHr;
        int qiDxgiHr;
        int wrapWinrtHr;
        int qiWinrtDevHr;
        boolean nullMonitor;
        int itemFactoryHr;
        boolean nullItemFactory;
        int createForMonitorHr;
        int itemSizeHr;
        int itemWidth;
        int itemHeight;
        int poolFactoryHr;
        boolean nullPoolFactory;
        int createPoolHr;
        int createSessionHr;
        int startCaptureHr;
        int tryGetFrameHr;
        boolean throwOnTryGetFrame;
        int contentSizeHr;
        int recreatePoolHr;
        int getSurfaceHr;
        int qiAccessHr;
        int getDxgiTexHr;
        int createTexHr;
        int mapHr;
        boolean throwOnGetMetrics;

        int nextWidth;
        int nextHeight;
        int nextMipLevels = 1;
        int nextArraySize = 1;
        int nextFormat = WindowsWgcSession.DXGI_FORMAT_B8G8R8A8_UNORM;
        int nextSampleCount = 1;
        int nextContentWidth;
        int nextContentHeight;
        int nextRowPitch;
        boolean writeOutOnError;
        int createTex2dCount;
        int copyResourceCount;
        int recreatePoolCount;
        int mapCount;
        int unmapCount;
        int closedFrames;
        int releasedFrames;
        int roInitCount;
        int roUninitCount;
        @Nullable Thread roInitThread;
        @Nullable Thread roUninitThread;
        @Nullable Runnable onStartCapture;
        @Nullable Runnable onRoUninit;

        private final Arena arena;
        private MemorySegment activeMappedData = MemorySegment.NULL;
        private MemorySegment lastStagedData = MemorySegment.NULL;
        private int nextFrameId = 1;
        private final List<Long> frameAddrs = new ArrayList<>();
        private final Deque<MemorySegment> queuedPixels = new ArrayDeque<>();

        FakeWgcOps(Arena arena, int width, int height, int rowPitch) {
            this.arena = arena;
            this.itemWidth = width;
            this.itemHeight = height;
            this.nextWidth = width;
            this.nextHeight = height;
            this.nextContentWidth = width;
            this.nextContentHeight = height;
            this.nextRowPitch = rowPitch;
            this.devPtr = arena.allocate(8L);
            this.ctxPtr = arena.allocate(8L);
            this.dxgiDevPtr = arena.allocate(8L);
            this.inspectablePtr = arena.allocate(8L);
            this.d3dWinrtDevPtr = arena.allocate(8L);
            this.hMonitor = arena.allocate(8L);
            this.interopPtr = arena.allocate(8L);
            this.itemPtr = arena.allocate(8L);
            this.statics2Ptr = arena.allocate(8L);
            this.poolPtr = arena.allocate(8L);
            this.sessionPtr = arena.allocate(8L);
            this.surfacePtr = arena.allocate(8L);
            this.accessPtr = arena.allocate(8L);
            this.frameTexPtr = arena.allocate(8L);
            this.stagingTexPtr = arena.allocate(8L);
        }

        void enqueueFrame(MemorySegment pixelData) {
            MemorySegment frameToken = arena.allocate(8L);
            frameToken.set(ValueLayout.JAVA_INT, 0L, nextFrameId++);
            frameAddrs.add(frameToken.address());
            queuedPixels.addLast(pixelData);
            frameQueue.addLast(frameToken);
        }

        @Override
        public int getSystemMetrics(int index) {
            assertEquals(WindowsWgcSession.SM_CMONITORS, index);
            if (throwOnGetMetrics) {
                throw new IllegalStateException("metrics boom");
            }
            return monitorCount;
        }

        @Override
        public int roInitialize(int initType) {
            assertEquals(WindowsWgcSession.RO_INIT_MULTITHREADED, initType);
            roInitCount++;
            roInitThread = Thread.currentThread();
            return roInitHr;
        }

        @Override
        public void roUninitialize() {
            roUninitCount++;
            roUninitThread = Thread.currentThread();
            if (onRoUninit != null) {
                onRoUninit.run();
            }
        }

        @Override
        public int d3d11CreateDevice(
                int driverType, int flags, int sdkVersion, MemorySegment ppDevice, MemorySegment ppContext) {
            assertEquals(WindowsWgcSession.D3D11_CREATE_DEVICE_BGRA_SUPPORT, flags);
            assertEquals(WindowsWgcSession.D3D11_SDK_VERSION, sdkVersion);
            driverTypesTried.add(driverType);
            int hr = driverType == WindowsWgcSession.D3D_DRIVER_TYPE_HARDWARE ? hardwareCreateHr : warpCreateHr;
            if (hr >= 0 || writeOutOnError) {
                ppDevice.set(ValueLayout.ADDRESS, 0L, devPtr);
                ppContext.set(ValueLayout.ADDRESS, 0L, ctxPtr);
            }
            return hr;
        }

        @Override
        public int createDirect3D11DeviceFromDxgiDevice(MemorySegment dxgiDevice, MemorySegment ppInspectable) {
            if (wrapWinrtHr >= 0 || writeOutOnError) {
                ppInspectable.set(ValueLayout.ADDRESS, 0L, inspectablePtr);
            }
            return wrapWinrtHr;
        }

        @Override
        public MemorySegment monitorFromPoint(int x, int y, int flags) {
            return nullMonitor ? MemorySegment.NULL : hMonitor;
        }

        @Override
        public int getActivationFactory(String runtimeClass, MemorySegment iid, MemorySegment ppFactory) {
            if (WindowsNativeFrameSource.WGC_ITEM_CLASS.equals(runtimeClass)) {
                if (itemFactoryHr >= 0 && !nullItemFactory) {
                    ppFactory.set(ValueLayout.ADDRESS, 0L, interopPtr);
                }
                return itemFactoryHr;
            }
            if (poolFactoryHr >= 0 && !nullPoolFactory) {
                ppFactory.set(ValueLayout.ADDRESS, 0L, statics2Ptr);
            }
            return poolFactoryHr;
        }

        @Override
        public int queryInterface(MemorySegment comPtr, MemorySegment iid, MemorySegment ppOut) {
            if (comPtr.address() == devPtr.address()) {
                if (qiDxgiHr >= 0 || writeOutOnError) {
                    ppOut.set(ValueLayout.ADDRESS, 0L, dxgiDevPtr);
                }
                return qiDxgiHr;
            }
            if (comPtr.address() == inspectablePtr.address()) {
                if (qiWinrtDevHr >= 0 || writeOutOnError) {
                    ppOut.set(ValueLayout.ADDRESS, 0L, d3dWinrtDevPtr);
                }
                return qiWinrtDevHr;
            }
            if (comPtr.address() == surfacePtr.address()) {
                if (qiAccessHr >= 0 || writeOutOnError) {
                    ppOut.set(ValueLayout.ADDRESS, 0L, accessPtr);
                }
                return qiAccessHr;
            }
            return E_FAIL;
        }

        @Override
        public void releaseCom(MemorySegment comPtr) {
            releasedObjects.add(comPtr.address());
            if (frameAddrs.contains(comPtr.address())) {
                releasedFrames++;
            }
        }

        @Override
        public int closeClosable(MemorySegment comPtr, MemorySegment iidClosable) {
            closedObjects.add(comPtr.address());
            if (frameAddrs.contains(comPtr.address())) {
                closedFrames++;
            }
            return 0;
        }

        @Override
        public int createForMonitor(
                MemorySegment interop, MemorySegment hMon, MemorySegment iid, MemorySegment ppItem) {
            if (createForMonitorHr >= 0 || writeOutOnError) {
                ppItem.set(ValueLayout.ADDRESS, 0L, itemPtr);
            }
            return createForMonitorHr;
        }

        @Override
        public int getCaptureItemSize(MemorySegment item, MemorySegment sizeOut) {
            sizeOut.set(ValueLayout.JAVA_INT, 0L, itemWidth);
            sizeOut.set(ValueLayout.JAVA_INT, 4L, itemHeight);
            return itemSizeHr;
        }

        @Override
        public int createFreeThreadedPool(
                MemorySegment statics2, MemorySegment d3dWinrtDevice,
                int pixelFormat, int numBuffers, int width, int height, MemorySegment ppPool) {
            if (createPoolHr >= 0 || writeOutOnError) {
                ppPool.set(ValueLayout.ADDRESS, 0L, poolPtr);
            }
            return createPoolHr;
        }

        @Override
        public int recreatePool(
                MemorySegment pool, MemorySegment d3dWinrtDevice,
                int pixelFormat, int numBuffers, int width, int height) {
            recreatePoolCount++;
            return recreatePoolHr;
        }

        @Override
        public int createCaptureSession(MemorySegment pool, MemorySegment item, MemorySegment ppSession) {
            if (createSessionHr >= 0 || writeOutOnError) {
                ppSession.set(ValueLayout.ADDRESS, 0L, sessionPtr);
            }
            return createSessionHr;
        }

        @Override
        public int startCapture(MemorySegment session) {
            if (onStartCapture != null) {
                onStartCapture.run();
            }
            return startCaptureHr;
        }

        @Override
        public int tryGetNextFrame(MemorySegment pool, MemorySegment ppFrame) {
            if (throwOnTryGetFrame) {
                throw new IllegalStateException("tryGetNextFrame boom");
            }
            if (tryGetFrameHr < 0) {
                if (writeOutOnError) {
                    MemorySegment leaked = frameQueue.pollFirst();
                    if (leaked != null) {
                        queuedPixels.removeFirst();
                        ppFrame.set(ValueLayout.ADDRESS, 0L, leaked);
                    }
                }
                return tryGetFrameHr;
            }
            MemorySegment next = frameQueue.pollFirst();
            if (next != null) {
                activeMappedData = queuedPixels.removeFirst();
                ppFrame.set(ValueLayout.ADDRESS, 0L, next);
            } else {
                ppFrame.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
            }
            return 0;
        }

        @Override
        public int getFrameSurface(MemorySegment frame, MemorySegment ppSurface) {
            if (getSurfaceHr >= 0) {
                ppSurface.set(ValueLayout.ADDRESS, 0L, surfacePtr);
            }
            return getSurfaceHr;
        }

        @Override
        public int getFrameContentSize(MemorySegment frame, MemorySegment sizeOut) {
            sizeOut.set(ValueLayout.JAVA_INT, 0L, nextContentWidth);
            sizeOut.set(ValueLayout.JAVA_INT, 4L, nextContentHeight);
            return contentSizeHr;
        }

        @Override
        public int getDxgiInterface(MemorySegment access, MemorySegment iid, MemorySegment ppOut) {
            if (getDxgiTexHr >= 0) {
                ppOut.set(ValueLayout.ADDRESS, 0L, frameTexPtr);
            }
            return getDxgiTexHr;
        }

        @Override
        public void getTexture2DDesc(MemorySegment tex, MemorySegment descOut) {
            descOut.fill((byte) 0);
            descOut.set(ValueLayout.JAVA_INT, 0L, nextWidth);
            descOut.set(ValueLayout.JAVA_INT, 4L, nextHeight);
            descOut.set(ValueLayout.JAVA_INT, 8L, nextMipLevels);
            descOut.set(ValueLayout.JAVA_INT, 12L, nextArraySize);
            descOut.set(ValueLayout.JAVA_INT, 16L, nextFormat);
            descOut.set(ValueLayout.JAVA_INT, 20L, nextSampleCount);
        }

        @Override
        public int createTexture2D(MemorySegment device, MemorySegment desc, MemorySegment ppTex) {
            createTex2dCount++;
            if (createTexHr >= 0 || writeOutOnError) {
                ppTex.set(ValueLayout.ADDRESS, 0L, stagingTexPtr);
            }
            return createTexHr;
        }

        @Override
        public void copyResource(MemorySegment ctx, MemorySegment dst, MemorySegment src) {
            copyResourceCount++;
            lastStagedData = activeMappedData;
        }

        @Override
        public int mapResource(
                MemorySegment ctx, MemorySegment res, int subresource, int mapType,
                int mapFlags, MemorySegment mappedOut) {
            mapCount++;
            if (mapHr >= 0) {
                mappedOut.set(ValueLayout.ADDRESS, 0L, lastStagedData);
                mappedOut.set(ValueLayout.JAVA_INT, 8L, nextRowPitch);
            }
            return mapHr;
        }

        @Override
        public void unmapResource(MemorySegment ctx, MemorySegment res, int subresource) {
            unmapCount++;
        }
    }
}
