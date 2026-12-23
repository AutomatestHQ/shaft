package com.shaft.capture.desktop;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("native-desktop-proof")
class NativeDesktopWindowsProofTest {
    @Test
    void capturesNativeWindowsFramesWithTimingReceipt() {
        assertTrue(WindowsNativeFrameSource.isWindows(), "Requires windows-latest runner");
        WindowsNativeFrameSource source = new WindowsNativeFrameSource();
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
        System.out.println("WINDOWS_CAPTURE_PROOF backend=" + source.backendName()
                + " width=" + warm.getWidth() + " height=" + warm.getHeight()
                + " p50_ms=" + String.format(java.util.Locale.ROOT, "%.3f", p50Ms)
                + " wda_flag=0x" + Integer.toHexString(WindowsNativeFrameSource.WDA_EXCLUDEFROMCAPTURE));
        assertTrue(warm.getWidth() >= 640 && warm.getHeight() >= 480);
    }
}
