package com.shaft.capture.desktop;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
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
}
