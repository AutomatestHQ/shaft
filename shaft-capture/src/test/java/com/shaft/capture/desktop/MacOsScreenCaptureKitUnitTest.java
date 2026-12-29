package com.shaft.capture.desktop;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MacOsScreenCaptureKitUnitTest {
    @Test
    void writesGlobalBlockLiteralAndDescriptorMatchingAppleAbi() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment isa = MemorySegment.ofAddress(0x1000L);
            MemorySegment invoke = MemorySegment.ofAddress(0x2000L);
            MemorySegment desc = arena.allocate(MacOsScreenCaptureKit.BLOCK_DESCRIPTOR_SIZE, 8L);
            MemorySegment block = arena.allocate(MacOsScreenCaptureKit.BLOCK_LITERAL_SIZE, 8L);

            MacOsScreenCaptureKit.writeBlockDescriptor(desc);
            MacOsScreenCaptureKit.writeGlobalBlockHeader(block, isa, invoke, desc, 42L);

            assertEquals(0L, desc.get(ValueLayout.JAVA_LONG, 0L));
            assertEquals(MacOsScreenCaptureKit.BLOCK_LITERAL_SIZE, desc.get(ValueLayout.JAVA_LONG, 8L));
            assertEquals(isa, block.get(ValueLayout.ADDRESS, 0L));
            assertEquals(MacOsScreenCaptureKit.BLOCK_IS_GLOBAL, block.get(ValueLayout.JAVA_INT, 8L));
            assertEquals(0, block.get(ValueLayout.JAVA_INT, 12L));
            assertEquals(invoke, block.get(ValueLayout.ADDRESS, 16L));
            assertEquals(desc, block.get(ValueLayout.ADDRESS, 24L));
            assertEquals(42L, block.get(ValueLayout.JAVA_LONG, MacOsScreenCaptureKit.BLOCK_TOKEN_OFFSET));
        }
    }

    @Test
    void normalizesExcludedIdsAndUnsigned32BitWindowIds() {
        long highId = 0x8000_0001L;
        assertEquals(highId, MacOsScreenCaptureKit.normalizeUnsignedWindowId((int) highId));
        assertEquals(Set.of(), MacOsScreenCaptureKit.normalizeExcludedIds(null));
        assertEquals(Set.of(), MacOsScreenCaptureKit.normalizeExcludedIds(Set.of(0L, -1L, 0x1_0000_0000L)));
        assertEquals(Set.of(7L, highId), MacOsScreenCaptureKit.normalizeExcludedIds(Set.of(0L, 7L, highId)));
    }

    @Test
    void selectsDisplayMatchesExcludedWindowsAndFailsClosedOnMissingHud() {
        assertEquals(-1, MacOsScreenCaptureKit.selectDisplayIndex(new int[0], 1));
        assertEquals(1, MacOsScreenCaptureKit.selectDisplayIndex(new int[]{10, 20, 30}, 20));
        assertEquals(0, MacOsScreenCaptureKit.selectDisplayIndex(new int[]{10, 20}, 99));

        assertArrayEquals(new int[0], MacOsScreenCaptureKit.matchExcludedWindowIndices(new long[]{1L, 2L}, Set.of()));
        assertArrayEquals(new int[]{0, 2},
                MacOsScreenCaptureKit.matchExcludedWindowIndices(new long[]{10L, 20L, 30L}, Set.of(10L, 30L)));
        // Missing HUD window must return null so caller falls back to CoreGraphics exclusion instead of leaking HUD.
        assertNull(MacOsScreenCaptureKit.matchExcludedWindowIndices(new long[]{10L, 20L}, Set.of(10L, 99L)));
    }

    @Test
    void enforcesFilterRebuildSizeLimitsTimeoutDisableAndNonMacFallback() {
        assertTrue(MacOsScreenCaptureKit.shouldRebuildFilter(false, 1, 1, Set.of(), Set.of()));
        assertTrue(MacOsScreenCaptureKit.shouldRebuildFilter(true, 1, 2, Set.of(), Set.of()));
        assertTrue(MacOsScreenCaptureKit.shouldRebuildFilter(true, 1, 1, Set.of(1L), Set.of(2L)));
        assertFalse(MacOsScreenCaptureKit.shouldRebuildFilter(true, 1, 1, Set.of(1L), Set.of(1L)));

        assertTrue(MacOsScreenCaptureKit.isValidDisplaySize(1920L, 1080L));
        assertFalse(MacOsScreenCaptureKit.isValidDisplaySize(0L, 1080L));
        assertFalse(MacOsScreenCaptureKit.isValidDisplaySize(1920L, 0L));
        assertFalse(MacOsScreenCaptureKit.isValidDisplaySize(20_000L, 1080L));

        assertFalse(MacOsScreenCaptureKit.isDisabledAfterTimeouts(0));
        assertFalse(MacOsScreenCaptureKit.isDisabledAfterTimeouts(MacOsScreenCaptureKit.MAX_CONSECUTIVE_TIMEOUTS - 1));
        assertTrue(MacOsScreenCaptureKit.isDisabledAfterTimeouts(MacOsScreenCaptureKit.MAX_CONSECUTIVE_TIMEOUTS));

        try (MacOsScreenCaptureKit sck = new MacOsScreenCaptureKit(() -> false, () -> null)) {
            assertNull(sck.tryCapture(Set.of()));
            assertNull(sck.tryCapture(Set.of(42L)));
            sck.close();
            // Idempotent close.
            assertNull(sck.tryCapture(Set.of()));
        }

        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        DesktopFrameCapturer.MockFrameSource fallback = new DesktopFrameCapturer.MockFrameSource(img);
        try (MacOsNativeFrameSource src = new MacOsNativeFrameSource(fallback, Set.of(5L))) {
            assertNotNull(src.capture());
            assertEquals("robot-fallback", src.backendName());
            assertEquals(fallback.captureBounds(), src.captureBounds());
            src.close();
        }
    }

    @Test
    void callbackFastPathSkipsRetainWhenCancelledAndReleasesOnLateCompleteRace() {
        ConcurrentHashMap<Long, CompletableFuture<MemorySegment>> pending = new ConcurrentHashMap<>();
        AtomicInteger retains = new AtomicInteger();
        List<MemorySegment> released = new ArrayList<>();
        MemorySegment nativeObj = MemorySegment.ofAddress(0xCAFEL);

        // Cancelled before callback arrives: retain must never run.
        CompletableFuture<MemorySegment> cancelled = new CompletableFuture<>();
        cancelled.cancel(false);
        pending.put(1L, cancelled);
        MacOsScreenCaptureKit.handleCallback(pending, 1L, nativeObj, MemorySegment.NULL, obj -> {
            retains.incrementAndGet();
            return obj;
        }, released::add);
        assertEquals(0, retains.get());
        assertTrue(released.isEmpty());
        assertTrue(pending.isEmpty());

        // Cancelled between retain and complete: retained native object must be released.
        CompletableFuture<MemorySegment> racing = new CompletableFuture<>();
        pending.put(2L, racing);
        MacOsScreenCaptureKit.handleCallback(pending, 2L, nativeObj, MemorySegment.NULL, obj -> {
            retains.incrementAndGet();
            racing.cancel(false);
            return obj;
        }, released::add);
        assertEquals(1, retains.get());
        assertEquals(List.of(nativeObj), released);
        assertTrue(pending.isEmpty());

        // Error or NULL native object completes with NULL without retaining.
        CompletableFuture<MemorySegment> errored = new CompletableFuture<>();
        pending.put(3L, errored);
        MacOsScreenCaptureKit.handleCallback(pending, 3L, nativeObj, MemorySegment.ofAddress(0xBADL), obj -> {
            retains.incrementAndGet();
            return obj;
        }, released::add);
        assertEquals(1, retains.get());
        assertEquals(MemorySegment.NULL, errored.getNow(MemorySegment.ofAddress(1L)));

        // Complete winning between timeout throw and cancel: awaitCallback must release the late object.
        CompletableFuture<MemorySegment> lateComplete = new CompletableFuture<>() {
            @Override
            public MemorySegment get(long timeout, TimeUnit unit) throws TimeoutException {
                complete(nativeObj);
                throw new TimeoutException("simulated race");
            }
        };
        pending.put(4L, lateComplete);
        List<MemorySegment> lateReleased = new ArrayList<>();
        try (MacOsScreenCaptureKit sck = new MacOsScreenCaptureKit(() -> false, () -> null)) {
            MacOsScreenCaptureKit.BlockSlot held = sck.acquireBlock(
                    MemorySegment.ofAddress(0x1000L), MemorySegment.ofAddress(0x2000L),
                    MemorySegment.ofAddress(0x3000L), 4L);
            MemorySegment res = sck.awaitCallback(pending, 4L, lateComplete, held, lateReleased::add, 10L);
            assertEquals(MemorySegment.NULL, res);
            assertEquals(List.of(nativeObj), lateReleased);
            assertTrue(pending.isEmpty());
        }
    }

    @Test
    void timeoutRetiresReusableBlockFreesSlotAndDisablesAfterThreshold() throws Throwable {
        MemorySegment isa = MemorySegment.ofAddress(0x1000L);
        MemorySegment invoke = MemorySegment.ofAddress(0x2000L);
        MemorySegment desc = MemorySegment.ofAddress(0x3000L);
        try (MacOsScreenCaptureKit sck = new MacOsScreenCaptureKit(() -> false, () -> null)) {
            MacOsScreenCaptureKit.BlockSlot first = sck.acquireBlock(isa, invoke, desc, 10L);
            assertTrue(first.reusable());
            sck.retireTimedOutSlot(first);

            // Timed-out segment is abandoned while the slot becomes usable again for a fresh allocation.
            MacOsScreenCaptureKit.BlockSlot second = sck.acquireBlock(isa, invoke, desc, 11L);
            assertTrue(second.reusable());
            assertNotEquals(first.segment().address(), second.segment().address());
            sck.releaseBlockSlot(second);

            // Healthy release reuses the healthy segment.
            MacOsScreenCaptureKit.BlockSlot third = sck.acquireBlock(isa, invoke, desc, 12L);
            assertTrue(third.reusable());
            assertEquals(second.segment().address(), third.segment().address());
            sck.releaseBlockSlot(third);

            // Dispatch timeout clears pending entry, retires segment, frees slot, and disables after threshold.
            ConcurrentHashMap<Long, CompletableFuture<MemorySegment>> pending = new ConcurrentHashMap<>();
            List<MemorySegment> released = new ArrayList<>();
            Set<Long> timeoutAddresses = new HashSet<>();
            for (int i = 0; i < MacOsScreenCaptureKit.MAX_CONSECUTIVE_TIMEOUTS; i++) {
                MemorySegment res = sck.dispatchAndAwait(
                        pending, isa, invoke, desc, seg -> timeoutAddresses.add(seg.address()), released::add, 10L);
                assertEquals(MemorySegment.NULL, res);
                assertTrue(pending.isEmpty());
            }
            assertEquals(MacOsScreenCaptureKit.MAX_CONSECUTIVE_TIMEOUTS, timeoutAddresses.size());
            assertTrue(sck.isDisabled());
        }
    }

    @Test
    void dispatchCleanupHandlesSendThrowAndInterruptedException() throws Throwable {
        MemorySegment isa = MemorySegment.ofAddress(0x1000L);
        MemorySegment invoke = MemorySegment.ofAddress(0x2000L);
        MemorySegment desc = MemorySegment.ofAddress(0x3000L);
        ConcurrentHashMap<Long, CompletableFuture<MemorySegment>> pending = new ConcurrentHashMap<>();
        try (MacOsScreenCaptureKit sck = new MacOsScreenCaptureKit(() -> false, () -> null)) {
            assertThrows(IllegalStateException.class, () -> sck.dispatchAndAwait(
                    pending, isa, invoke, desc,
                    seg -> {
                        throw new IllegalStateException("objc_msgSend boom");
                    },
                    seg -> { },
                    50L));
            assertTrue(pending.isEmpty());

            // Slot must be released after send failure so next acquire reuses the slot.
            MacOsScreenCaptureKit.BlockSlot slot = sck.acquireBlock(isa, invoke, desc, 20L);
            assertTrue(slot.reusable());
            sck.releaseBlockSlot(slot);

            // InterruptedException cancels future, cleans pending, releases slot, and restores interrupt flag.
            CompletableFuture<MemorySegment> waiting = new CompletableFuture<>();
            pending.put(21L, waiting);
            MacOsScreenCaptureKit.BlockSlot held = sck.acquireBlock(isa, invoke, desc, 21L);
            Thread.currentThread().interrupt();
            try {
                MemorySegment result = sck.awaitCallback(pending, 21L, waiting, held, seg -> { }, 100L);
                assertEquals(MemorySegment.NULL, result);
                assertTrue(Thread.currentThread().isInterrupted());
                assertTrue(waiting.isCancelled());
                assertTrue(pending.isEmpty());
            } finally {
                Thread.interrupted();
            }
            MacOsScreenCaptureKit.BlockSlot afterInterrupt = sck.acquireBlock(isa, invoke, desc, 22L);
            assertTrue(afterInterrupt.reusable());
            assertNotEquals(held.segment().address(), afterInterrupt.segment().address());
            sck.releaseBlockSlot(afterInterrupt);
        }
    }

    @Test
    void nullCaptureInvalidatesCachedFilterAndReleasesFilterAndConfig() {
        MemorySegment filter = MemorySegment.ofAddress(0xF1L);
        MemorySegment config = MemorySegment.ofAddress(0xC0L);
        List<MemorySegment> released = new ArrayList<>();
        try (MacOsScreenCaptureKit sck = new MacOsScreenCaptureKit(() -> false, () -> null)) {
            sck.cacheFilter(1, Set.of(42L), filter, config);
            assertTrue(sck.hasCachedFilter());

            assertFalse(sck.invalidateCachedFilterIfNull(MemorySegment.ofAddress(0x1000L), released::add));
            assertTrue(sck.hasCachedFilter());
            assertTrue(released.isEmpty());

            assertTrue(sck.invalidateCachedFilterIfNull(MemorySegment.NULL, released::add));
            assertFalse(sck.hasCachedFilter());
            assertEquals(List.of(filter, config), released);
        }
    }

    @Test
    void fakeObjcExercisesFullCaptureCacheInvalidationCallbacksAndErrorPaths() throws Throwable {
        MacOsScreenCaptureKit.SharedCallbackStubs prevStubs = MacOsScreenCaptureKit.sharedStubs;
        try (Arena pixels = Arena.ofConfined()) {
            // 2x2 BGRA frame (opaque red pixels).
            MemorySegment buf = pixels.allocate(16L);
            for (int i = 0; i < 4; i++) {
                buf.set(ValueLayout.JAVA_INT_UNALIGNED, i * 4L, 0xFF_FF_00_00);
            }
            FakeObjc fake = new FakeObjc(buf);
            MacOsScreenCaptureKit.SharedCallbackStubs stubs = fake.stubs();
            MacOsScreenCaptureKit.sharedStubs = stubs;
            MacOsScreenCaptureKit.SckApi api = fake.api();
            MacOsNativeFrameSource.CgHandles cg = fake.cgHandles();

            try (MacOsScreenCaptureKit sck = new MacOsScreenCaptureKit(() -> true, () -> cg, api)) {
                // Happy path with excluded HUD window ID.
                BufferedImage frame1 = sck.tryCapture(Set.of(42L));
                assertNotNull(frame1);
                assertEquals(2, frame1.getWidth());
                assertEquals(2, frame1.getHeight());
                assertTrue(sck.hasCachedFilter());
                assertEquals(1, fake.shareableCalls);
                assertEquals(1, fake.captureCalls);
                assertEquals(1, fake.poolPushes);
                assertEquals(1, fake.poolPops);

                // Second call with identical display + excluded set reuses cached filter.
                BufferedImage frame2 = sck.tryCapture(Set.of(42L));
                assertNotNull(frame2);
                assertEquals(1, fake.shareableCalls);
                assertEquals(2, fake.captureCalls);

                // NULL CGImage invalidates cached filter and releases filter + config.
                fake.returnNullImage = true;
                assertNull(sck.tryCapture(Set.of(42L)));
                assertFalse(sck.hasCachedFilter());
                assertTrue(fake.released.contains(FakeObjc.FILTER));
                assertTrue(fake.released.contains(FakeObjc.CONFIG));
                fake.returnNullImage = false;

                // Empty excluded set succeeds and caches filter; close() releases it.
                assertNotNull(sck.tryCapture(Set.of()));
                assertTrue(sck.hasCachedFilter());
                fake.released.clear();
                sck.close();
                assertFalse(sck.hasCachedFilter());
                assertTrue(fake.released.contains(FakeObjc.FILTER));
                assertTrue(fake.released.contains(FakeObjc.CONFIG));
            }

            // Cover negative branches in ensureFilter / buildCachedFilter / buildExcludedWindowArray.
            try (MacOsScreenCaptureKit sck = new MacOsScreenCaptureKit(() -> true, () -> cg, api)) {
                fake.returnNullContent = true;
                assertNull(sck.tryCapture(Set.of(42L)));
                fake.returnNullContent = false;

                fake.returnNullDisplays = true;
                assertNull(sck.tryCapture(Set.of(42L)));
                fake.returnNullDisplays = false;

                fake.displayCount = 0;
                assertNull(sck.tryCapture(Set.of(42L)));
                fake.displayCount = 1;

                fake.displayWidth = 0;
                assertNull(sck.tryCapture(Set.of(42L)));
                fake.displayWidth = 1024;

                fake.returnNullMutableArray = true;
                assertNull(sck.tryCapture(Set.of(42L)));
                fake.returnNullMutableArray = false;

                fake.returnNullWindows = true;
                fake.released.clear();
                assertNull(sck.tryCapture(Set.of(42L)));
                assertTrue(fake.released.contains(FakeObjc.MUTABLE_ARRAY));
                fake.returnNullWindows = false;

                // Missing HUD window fails closed and releases NSMutableArray.
                fake.released.clear();
                assertNull(sck.tryCapture(Set.of(999L)));
                assertTrue(fake.released.contains(FakeObjc.MUTABLE_ARRAY));

                // Throw inside buildExcludedWindowArray releases NSMutableArray and pops pool.
                fake.throwOnWindows = true;
                fake.released.clear();
                int popsBefore = fake.poolPops;
                assertNull(sck.tryCapture(Set.of(42L)));
                assertTrue(fake.released.contains(FakeObjc.MUTABLE_ARRAY));
                assertEquals(popsBefore + 1, fake.poolPops);
                fake.throwOnWindows = false;

                fake.returnNullFilter = true;
                assertNull(sck.tryCapture(Set.of(42L)));
                fake.returnNullFilter = false;

                fake.returnNullConfig = true;
                assertNull(sck.tryCapture(Set.of(42L)));
                fake.returnNullConfig = false;
            }

            // Static null/throwing stub helper safety.
            assertEquals(MemorySegment.NULL, MacOsScreenCaptureKit.retainObjcOrNull(null, FakeObjc.CONTENT));
            assertEquals(MemorySegment.NULL, MacOsScreenCaptureKit.retainCgImageOrNull(null, FakeObjc.CG_IMAGE));
            MacOsScreenCaptureKit.releaseObjcStaticQuietly(null, FakeObjc.CONTENT);
            MacOsScreenCaptureKit.releaseObjcStaticQuietly(stubs, MemorySegment.NULL);
            MacOsScreenCaptureKit.releaseCgImageStaticQuietly(null, FakeObjc.CG_IMAGE);
            MacOsScreenCaptureKit.releaseCgImageStaticQuietly(stubs, MemorySegment.NULL);
            fake.throwOnRetainAndRelease = true;
            assertEquals(MemorySegment.NULL, MacOsScreenCaptureKit.retainObjcOrNull(stubs, FakeObjc.CONTENT));
            assertEquals(MemorySegment.NULL, MacOsScreenCaptureKit.retainCgImageOrNull(stubs, FakeObjc.CG_IMAGE));
            MacOsScreenCaptureKit.releaseObjcStaticQuietly(stubs, FakeObjc.CONTENT);
            MacOsScreenCaptureKit.releaseCgImageStaticQuietly(stubs, FakeObjc.CG_IMAGE);
            // Missing token / null block paths.
            MemorySegment unknownBlock = pixels.allocate(MacOsScreenCaptureKit.BLOCK_LITERAL_SIZE, 8L);
            unknownBlock.set(ValueLayout.JAVA_LONG, MacOsScreenCaptureKit.BLOCK_TOKEN_OFFSET, 987654321L);
            MacOsScreenCaptureKit.onShareableContentCallback(unknownBlock, FakeObjc.CONTENT, MemorySegment.NULL);
            MacOsScreenCaptureKit.onScreenshotCallback(unknownBlock, FakeObjc.CG_IMAGE, MemorySegment.NULL);
            // cgHandleSupplier returning null exits cleanly before init.
            try (MacOsScreenCaptureKit noCg = new MacOsScreenCaptureKit(() -> true, () -> null, api)) {
                assertNull(noCg.tryCapture(Set.of()));
            }
        } finally {
            MacOsScreenCaptureKit.sharedStubs = prevStubs;
        }
    }

    private static final class FakeObjc {
        static final MemorySegment ISA = MemorySegment.ofAddress(0x101L);
        static final MemorySegment DESC = MemorySegment.ofAddress(0x102L);
        static final MemorySegment CONTENT_INVOKE = MemorySegment.ofAddress(0x103L);
        static final MemorySegment IMAGE_INVOKE = MemorySegment.ofAddress(0x104L);
        static final MemorySegment CLS_CONTENT = MemorySegment.ofAddress(0x201L);
        static final MemorySegment CLS_FILTER = MemorySegment.ofAddress(0x202L);
        static final MemorySegment CLS_CONFIG = MemorySegment.ofAddress(0x203L);
        static final MemorySegment CLS_SHOT = MemorySegment.ofAddress(0x204L);
        static final MemorySegment CLS_MUT_ARR = MemorySegment.ofAddress(0x205L);
        static final MemorySegment SEL_ALLOC = MemorySegment.ofAddress(0x301L);
        static final MemorySegment SEL_INIT = MemorySegment.ofAddress(0x302L);
        static final MemorySegment SEL_RELEASE = MemorySegment.ofAddress(0x303L);
        static final MemorySegment SEL_RETAIN = MemorySegment.ofAddress(0x304L);
        static final MemorySegment SEL_GET_SHAREABLE = MemorySegment.ofAddress(0x305L);
        static final MemorySegment SEL_DISPLAYS = MemorySegment.ofAddress(0x306L);
        static final MemorySegment SEL_WINDOWS = MemorySegment.ofAddress(0x307L);
        static final MemorySegment SEL_DISPLAY_ID = MemorySegment.ofAddress(0x308L);
        static final MemorySegment SEL_WIDTH = MemorySegment.ofAddress(0x309L);
        static final MemorySegment SEL_HEIGHT = MemorySegment.ofAddress(0x30AL);
        static final MemorySegment SEL_WINDOW_ID = MemorySegment.ofAddress(0x30BL);
        static final MemorySegment SEL_COUNT = MemorySegment.ofAddress(0x30CL);
        static final MemorySegment SEL_OBJECT_AT = MemorySegment.ofAddress(0x30DL);
        static final MemorySegment SEL_ADD_OBJECT = MemorySegment.ofAddress(0x30EL);
        static final MemorySegment SEL_INIT_FILTER = MemorySegment.ofAddress(0x30FL);
        static final MemorySegment SEL_SET_WIDTH = MemorySegment.ofAddress(0x310L);
        static final MemorySegment SEL_SET_HEIGHT = MemorySegment.ofAddress(0x311L);
        static final MemorySegment SEL_SET_FMT = MemorySegment.ofAddress(0x312L);
        static final MemorySegment SEL_SET_CURSOR = MemorySegment.ofAddress(0x313L);
        static final MemorySegment SEL_CAPTURE = MemorySegment.ofAddress(0x314L);
        static final MemorySegment POOL = MemorySegment.ofAddress(0x401L);
        static final MemorySegment CONTENT = MemorySegment.ofAddress(0x402L);
        static final MemorySegment DISPLAYS = MemorySegment.ofAddress(0x403L);
        static final MemorySegment DISPLAY = MemorySegment.ofAddress(0x404L);
        static final MemorySegment WINDOWS = MemorySegment.ofAddress(0x405L);
        static final MemorySegment WINDOW = MemorySegment.ofAddress(0x406L);
        static final MemorySegment ALLOC_FILTER = MemorySegment.ofAddress(0x407L);
        static final MemorySegment FILTER = MemorySegment.ofAddress(0x408L);
        static final MemorySegment ALLOC_CONFIG = MemorySegment.ofAddress(0x409L);
        static final MemorySegment CONFIG = MemorySegment.ofAddress(0x40AL);
        static final MemorySegment ALLOC_ARR = MemorySegment.ofAddress(0x40BL);
        static final MemorySegment MUTABLE_ARRAY = MemorySegment.ofAddress(0x40CL);
        static final MemorySegment CG_IMAGE = MemorySegment.ofAddress(0x40DL);
        static final MemorySegment PROVIDER = MemorySegment.ofAddress(0x40EL);
        static final MemorySegment CF_DATA = MemorySegment.ofAddress(0x40FL);

        private final MemorySegment pixelBuf;
        final List<MemorySegment> released = new ArrayList<>();
        int shareableCalls;
        int captureCalls;
        int poolPushes;
        int poolPops;
        long displayCount = 1L;
        long displayWidth = 1024L;
        boolean returnNullContent;
        boolean returnNullImage;
        boolean returnNullDisplays;
        boolean returnNullWindows;
        boolean returnNullMutableArray;
        boolean returnNullFilter;
        boolean returnNullConfig;
        boolean throwOnWindows;
        boolean throwOnRetainAndRelease;

        FakeObjc(MemorySegment pixelBuf) {
            this.pixelBuf = pixelBuf;
        }

        private MethodHandle bind(String name, MethodType type) throws ReflectiveOperationException {
            return MethodHandles.lookup().findVirtual(FakeObjc.class, name, type).bindTo(this);
        }

        MacOsScreenCaptureKit.SharedCallbackStubs stubs() throws ReflectiveOperationException {
            return new MacOsScreenCaptureKit.SharedCallbackStubs(
                    ISA, DESC, CONTENT_INVOKE, IMAGE_INVOKE, SEL_RETAIN, SEL_RELEASE,
                    bind("msgId0", MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class)),
                    bind("msgVoid0", MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class)),
                    bind("cgRetain", MethodType.methodType(MemorySegment.class, MemorySegment.class)),
                    bind("cgRelease", MethodType.methodType(void.class, MemorySegment.class)));
        }

        MacOsScreenCaptureKit.SckApi api() throws ReflectiveOperationException {
            return new MacOsScreenCaptureKit.SckApi(
                    ISA, DESC, CONTENT_INVOKE, IMAGE_INVOKE,
                    CLS_CONTENT, CLS_FILTER, CLS_CONFIG, CLS_SHOT, CLS_MUT_ARR,
                    SEL_ALLOC, SEL_INIT, SEL_RELEASE, SEL_GET_SHAREABLE, SEL_DISPLAYS, SEL_WINDOWS,
                    SEL_DISPLAY_ID, SEL_WIDTH, SEL_HEIGHT, SEL_WINDOW_ID, SEL_COUNT, SEL_OBJECT_AT,
                    SEL_ADD_OBJECT, SEL_INIT_FILTER, SEL_SET_WIDTH, SEL_SET_HEIGHT, SEL_SET_FMT,
                    SEL_SET_CURSOR, SEL_CAPTURE,
                    bind("poolPush", MethodType.methodType(MemorySegment.class)),
                    bind("poolPop", MethodType.methodType(void.class, MemorySegment.class)),
                    bind("mainDisplayId", MethodType.methodType(int.class)),
                    bind("msgId0", MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class)),
                    bind("msgId1Long", MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class, long.class)),
                    bind("msgId2Obj", MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class, MemorySegment.class, MemorySegment.class)),
                    bind("msgVoid0", MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class)),
                    bind("msgVoid1Obj", MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class)),
                    bind("msgVoid1Long", MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class, long.class)),
                    bind("msgVoid1Int", MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class, int.class)),
                    bind("msgVoid1Byte", MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class, byte.class)),
                    bind("msgVoid3Obj", MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class, MemorySegment.class, MemorySegment.class)),
                    bind("msgLong0", MethodType.methodType(long.class, MemorySegment.class, MemorySegment.class)),
                    bind("msgInt0", MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class)));
        }

        MacOsNativeFrameSource.CgHandles cgHandles() throws ReflectiveOperationException {
            return new MacOsNativeFrameSource.CgHandles(
                    bind("mainDisplayId", MethodType.methodType(int.class)),
                    bind("unusedBounds", MethodType.methodType(MemorySegment.class, SegmentAllocator.class, int.class)),
                    bind("unusedCreateImg", MethodType.methodType(MemorySegment.class, MemorySegment.class, int.class, int.class, int.class)),
                    bind("unusedCreateImgArr", MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class, int.class)),
                    bind("unusedCfArr", MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class, long.class, MemorySegment.class)),
                    bind("imgDim", MethodType.methodType(long.class, MemorySegment.class)),
                    bind("imgDim", MethodType.methodType(long.class, MemorySegment.class)),
                    bind("imgBpr", MethodType.methodType(long.class, MemorySegment.class)),
                    bind("imgBpp", MethodType.methodType(long.class, MemorySegment.class)),
                    bind("dataProvider", MethodType.methodType(MemorySegment.class, MemorySegment.class)),
                    bind("copyData", MethodType.methodType(MemorySegment.class, MemorySegment.class)),
                    bind("cgRelease", MethodType.methodType(void.class, MemorySegment.class)),
                    bind("cfDataPtr", MethodType.methodType(MemorySegment.class, MemorySegment.class)),
                    bind("cfDataLen", MethodType.methodType(long.class, MemorySegment.class)),
                    bind("cgRelease", MethodType.methodType(void.class, MemorySegment.class)));
        }

        MemorySegment poolPush() {
            poolPushes++;
            return POOL;
        }

        void poolPop(MemorySegment pool) {
            poolPops++;
        }

        int mainDisplayId() {
            return 1;
        }

        MemorySegment msgId0(MemorySegment target, MemorySegment sel) {
            if (sel.equals(SEL_ALLOC)) {
                return msgId0Alloc(target);
            }
            if (sel.equals(SEL_INIT)) {
                return msgId0Init(target);
            }
            return msgId0Property(target, sel);
        }

        private MemorySegment msgId0Alloc(MemorySegment target) {
            if (target.equals(CLS_FILTER)) {
                return ALLOC_FILTER;
            }
            if (target.equals(CLS_CONFIG)) {
                return ALLOC_CONFIG;
            }
            return target.equals(CLS_MUT_ARR) ? ALLOC_ARR : MemorySegment.NULL;
        }

        private MemorySegment msgId0Init(MemorySegment target) {
            if (target.equals(ALLOC_CONFIG)) {
                return returnNullConfig ? MemorySegment.NULL : CONFIG;
            }
            if (target.equals(ALLOC_ARR)) {
                return returnNullMutableArray ? MemorySegment.NULL : MUTABLE_ARRAY;
            }
            return MemorySegment.NULL;
        }

        private MemorySegment msgId0Property(MemorySegment target, MemorySegment sel) {
            if (sel.equals(SEL_RETAIN)) {
                if (throwOnRetainAndRelease) {
                    throw new IllegalStateException("retain boom");
                }
                return target;
            }
            if (sel.equals(SEL_DISPLAYS)) {
                return returnNullDisplays ? MemorySegment.NULL : DISPLAYS;
            }
            if (sel.equals(SEL_WINDOWS)) {
                if (throwOnWindows) {
                    throw new IllegalStateException("windows boom");
                }
                return returnNullWindows ? MemorySegment.NULL : WINDOWS;
            }
            return MemorySegment.NULL;
        }

        MemorySegment msgId1Long(MemorySegment target, MemorySegment sel, long idx) {
            if (target.equals(DISPLAYS)) {
                return DISPLAY;
            }
            return target.equals(WINDOWS) ? WINDOW : MemorySegment.NULL;
        }

        MemorySegment msgId2Obj(MemorySegment target, MemorySegment sel, MemorySegment a, MemorySegment b) {
            return returnNullFilter ? MemorySegment.NULL : FILTER;
        }

        void msgVoid0(MemorySegment target, MemorySegment sel) {
            if (throwOnRetainAndRelease) {
                throw new IllegalStateException("release boom");
            }
            if (sel.equals(SEL_RELEASE)) {
                released.add(target);
            }
        }

        void msgVoid1Obj(MemorySegment target, MemorySegment sel, MemorySegment arg) {
            if (sel.equals(SEL_GET_SHAREABLE)) {
                shareableCalls++;
                MacOsScreenCaptureKit.onShareableContentCallback(
                        arg, returnNullContent ? MemorySegment.NULL : CONTENT, MemorySegment.NULL);
            }
        }

        void msgVoid1Long(MemorySegment target, MemorySegment sel, long value) { }

        void msgVoid1Int(MemorySegment target, MemorySegment sel, int value) { }

        void msgVoid1Byte(MemorySegment target, MemorySegment sel, byte value) { }

        void msgVoid3Obj(MemorySegment target, MemorySegment sel, MemorySegment f, MemorySegment c, MemorySegment block) {
            if (sel.equals(SEL_CAPTURE)) {
                captureCalls++;
                MacOsScreenCaptureKit.onScreenshotCallback(
                        block, returnNullImage ? MemorySegment.NULL : CG_IMAGE, MemorySegment.NULL);
            }
        }

        long msgLong0(MemorySegment target, MemorySegment sel) {
            if (sel.equals(SEL_COUNT)) {
                return target.equals(DISPLAYS) ? displayCount : 1L;
            }
            if (sel.equals(SEL_WIDTH)) {
                return displayWidth;
            }
            return sel.equals(SEL_HEIGHT) ? 768L : 0L;
        }

        int msgInt0(MemorySegment target, MemorySegment sel) {
            return sel.equals(SEL_WINDOW_ID) ? 42 : 1;
        }

        MemorySegment cgRetain(MemorySegment img) {
            if (throwOnRetainAndRelease) {
                throw new IllegalStateException("cgRetain boom");
            }
            return img;
        }

        void cgRelease(MemorySegment img) {
            if (throwOnRetainAndRelease) {
                throw new IllegalStateException("cgRelease boom");
            }
            released.add(img);
        }

        MemorySegment unusedBounds(SegmentAllocator alloc, int id) {
            return MemorySegment.NULL;
        }

        MemorySegment unusedCreateImg(MemorySegment b, int o, int w, int f) {
            return MemorySegment.NULL;
        }

        MemorySegment unusedCreateImgArr(MemorySegment b, MemorySegment a, int f) {
            return MemorySegment.NULL;
        }

        MemorySegment unusedCfArr(MemorySegment a, MemorySegment p, long n, MemorySegment c) {
            return MemorySegment.NULL;
        }

        long imgDim(MemorySegment img) {
            return 2L;
        }

        long imgBpr(MemorySegment img) {
            return 8L;
        }

        long imgBpp(MemorySegment img) {
            return 32L;
        }

        MemorySegment dataProvider(MemorySegment img) {
            return PROVIDER;
        }

        MemorySegment copyData(MemorySegment provider) {
            return CF_DATA;
        }

        MemorySegment cfDataPtr(MemorySegment data) {
            return pixelBuf;
        }

        long cfDataLen(MemorySegment data) {
            return 16L;
        }
    }
}
