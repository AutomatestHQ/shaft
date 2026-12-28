package com.shaft.capture.desktop;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
}
