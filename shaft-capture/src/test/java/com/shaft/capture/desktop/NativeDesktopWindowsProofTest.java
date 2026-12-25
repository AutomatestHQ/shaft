package com.shaft.capture.desktop;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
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
class NativeDesktopWindowsProofTest {
    @Test
    void capturesNativeWindowsFramesWithTimingReceipt() throws Exception {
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
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("wgc_runtime_available", WindowsNativeFrameSource.isWgcRuntimeAvailable());
        details.put("wda_flag", "0x" + Integer.toHexString(WindowsNativeFrameSource.WDA_EXCLUDEFROMCAPTURE));
        NativeDesktopTimingReport.TimingSummary summary = NativeDesktopTimingReport.summarize(
                "windows", source.backendName(), warm.getWidth(), warm.getHeight(), samples, details);
        Path report = NativeDesktopTimingReport.writeTimingReport(summary);
        System.out.println("WINDOWS_CAPTURE_PROOF backend=" + summary.backend()
                + " width=" + summary.width() + " height=" + summary.height()
                + " median_ms=" + String.format(Locale.ROOT, "%.3f", summary.medianMs())
                + " p95_ms=" + String.format(Locale.ROOT, "%.3f", summary.p95Ms())
                + " wgc_runtime=" + WindowsNativeFrameSource.isWgcRuntimeAvailable()
                + " wda_flag=0x" + Integer.toHexString(WindowsNativeFrameSource.WDA_EXCLUDEFROMCAPTURE)
                + " report=" + report);
        assertTrue(warm.getWidth() >= 640 && warm.getHeight() >= 480);

        if (!GraphicsEnvironment.isHeadless()) {
            Frame hud = new Frame("shaft-win-hud-proof");
            hud.setUndecorated(true);
            hud.setBackground(Color.MAGENTA);
            hud.setBounds(48, 48, 80, 60);
            hud.setVisible(true);
            try {
                source.setExcludedWindowIds(Set.of(0L));
                DesktopFrameCapturer capturer = new DesktopFrameCapturer(source, new WindowsWindowBoundsLookup());
                DesktopFrameCapturer.CaptureResult result = capturer.capture(
                        new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of(0L)));
                assertEquals(warm.getWidth(), result.image().getWidth());
            } finally {
                hud.dispose();
            }
        }
    }
}
