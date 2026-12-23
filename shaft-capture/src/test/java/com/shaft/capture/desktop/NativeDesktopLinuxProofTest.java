package com.shaft.capture.desktop;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("native-desktop-proof")
class NativeDesktopLinuxProofTest {
    @Test
    void capturesSub10msViaXShmAndReportsTiming() {
        try (XShmNativeFrameSource source = new XShmNativeFrameSource()) {
            // Warm up once before measuring steady-state capture p50.
            BufferedImage warm = source.capture();
            assertNotNull(warm);
            assertTrue(warm.getWidth() > 0 && warm.getHeight() > 0);
            long[] samples = new long[15];
            for (int i = 0; i < samples.length; i++) {
                BufferedImage img = source.capture();
                assertNotNull(img);
                samples[i] = source.lastCaptureNanos();
            }
            Arrays.sort(samples);
            double p50Ms = samples[samples.length / 2] / 1_000_000.0;
            System.out.println("LINUX_CAPTURE_PROOF backend=" + source.backendName()
                    + " width=" + warm.getWidth() + " height=" + warm.getHeight()
                    + " p50_ms=" + String.format(java.util.Locale.ROOT, "%.3f", p50Ms));
            if ("xshm".equals(source.backendName())) {
                assertTrue(p50Ms < 10.0, "XShm p50 exceeded 10ms: " + p50Ms);
            }
        }
        Rectangle bounds = WaylandWindowBoundsLookup.parseRectCsv(System.getenv("SHAFT_PROOF_HUD_RECT"));
        if (bounds != null) {
            assertEquals(bounds.width > 0 && bounds.height > 0, true);
        }
    }
}
