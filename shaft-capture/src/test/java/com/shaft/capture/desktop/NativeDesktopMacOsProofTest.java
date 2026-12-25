package com.shaft.capture.desktop;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("native-desktop-proof")
class NativeDesktopMacOsProofTest {
    @Test
    void capturesNativeMacOsFramesWithTimingReceipt() throws Exception {
        assertTrue(MacOsNativeFrameSource.isMacOs(), "Requires macos runner");
        MacOsNativeFrameSource source = new MacOsNativeFrameSource();
        BufferedImage warm = source.capture();
        assertNotNull(warm);
        assertTrue(warm.getWidth() > 0 && warm.getHeight() > 0);
        long[] samples = new long[15];
        for (int i = 0; i < samples.length; i++) {
            BufferedImage img = source.capture();
            assertNotNull(img);
            samples[i] = source.lastCaptureNanos();
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("screencapturekit_available", MacOsNativeFrameSource.isScreenCaptureKitAvailable());
        details.put("cgdisplaystream_available", MacOsNativeFrameSource.isCgDisplayStreamAvailable());
        NativeDesktopTimingReport.TimingSummary summary = NativeDesktopTimingReport.summarize(
                "macos", source.backendName(), warm.getWidth(), warm.getHeight(), samples, details);
        Path report = NativeDesktopTimingReport.writeTimingReport(summary);
        System.out.println("MACOS_CAPTURE_PROOF backend=" + summary.backend()
                + " width=" + summary.width() + " height=" + summary.height()
                + " median_ms=" + String.format(Locale.ROOT, "%.3f", summary.medianMs())
                + " p95_ms=" + String.format(Locale.ROOT, "%.3f", summary.p95Ms())
                + " sck=" + MacOsNativeFrameSource.isScreenCaptureKitAvailable()
                + " cgds=" + MacOsNativeFrameSource.isCgDisplayStreamAvailable()
                + " report=" + report);
        assertTrue(warm.getWidth() >= 640 && warm.getHeight() >= 480);

        source.setExcludedWindowIds(Set.of());
        DesktopFrameCapturer capturer = new DesktopFrameCapturer(source, new MacOsWindowBoundsLookup());
        DesktopFrameCapturer.CaptureResult excluded = capturer.capture(
                new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of()));
        assertEquals(warm.getWidth(), excluded.image().getWidth());
    }
}
