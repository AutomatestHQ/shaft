package com.shaft.capture.desktop;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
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
        assertTrue(warm.getWidth() >= 640 && warm.getHeight() >= 480);
        if ("true".equalsIgnoreCase(System.getenv("SHAFT_REQUIRE_NATIVE_MACOS"))) {
            assertTrue(source.backendName().startsWith("coregraphics")
                            || "screencapturekit".equals(source.backendName()),
                    "macOS proof degraded to fallback: " + source.backendName());
        }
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

        String hudIdRaw = System.getenv("SHAFT_MACOS_HUD_WINDOW_ID");
        if (hudIdRaw != null && hudIdRaw.matches("\\d+")) {
            long hudId = Long.parseLong(hudIdRaw);
            MacOsWindowBoundsLookup lookup = new MacOsWindowBoundsLookup();
            Rectangle bounds = lookup.bounds(hudId);
            assertNotNull(bounds, "Configured macOS HUD window bounds must resolve");
            source.setExcludedWindowIds(Set.of(hudId));
            DesktopFrameCapturer capturer = new DesktopFrameCapturer(source, lookup);
            BufferedImage excluded = capturer.capture(
                    new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of(hudId))).image();
            Rectangle origin = source.captureBounds();
            int cx = Math.min(excluded.getWidth() - 1, Math.max(0, bounds.x - origin.x + bounds.width / 2));
            int cy = Math.min(excluded.getHeight() - 1, Math.max(0, bounds.y - origin.y + bounds.height / 2));
            assertEquals(0xFF000000, excluded.getRGB(cx, cy));
        }
    }
}
