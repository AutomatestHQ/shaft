package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Frame;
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
        try (MacOsNativeFrameSource source = new MacOsNativeFrameSource()) {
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

            verifyHudExclusion(source);
        }
    }

    private static void verifyHudExclusion(MacOsNativeFrameSource source) throws Exception {
        String hudIdRaw = System.getenv("SHAFT_MACOS_HUD_WINDOW_ID");
        boolean explicitHud = hudIdRaw != null && hudIdRaw.matches("\\d+");
        Frame hud = explicitHud ? null : spawnHudFrame();
        try {
            long hudId = explicitHud
                    ? Long.parseLong(hudIdRaw)
                    : waitForHudWindowId(ProcessHandle.current().pid());
            MacOsWindowBoundsLookup lookup = new MacOsWindowBoundsLookup();
            Rectangle bounds = hudId > 0L ? lookup.bounds(hudId) : null;
            boolean requireLiveHud = "true".equalsIgnoreCase(System.getenv("SHAFT_REQUIRE_LIVE_MACOS_HUD"));
            if (explicitHud || requireLiveHud) {
                assertTrue(hudId > 0L, "macOS HUD window ID must resolve");
                assertNotNull(bounds, "Configured macOS HUD window bounds must resolve");
            }
            int[] hits = measureHudExclusion(source, lookup, hudId, explicitHud, bounds);
            boolean nativeHudProven = hits[0] > 0 && hits[1] == 0;
            boolean maskedHudProven = bounds != null && hits[2] == 0;
            if (requireLiveHud) {
                assertTrue(nativeHudProven,
                        "Live macOS HUD proof must observe raw magenta pixels and zero after native exclusion");
                assertTrue(maskedHudProven, "Live macOS HUD proof must verify masked exclusion");
            }
            writeHudExclusionReceipt(source, hudId, bounds != null, hits, nativeHudProven, maskedHudProven);
        } finally {
            if (hud != null) {
                hud.dispose();
            }
        }
    }

    private static int[] measureHudExclusion(
            MacOsNativeFrameSource source,
            MacOsWindowBoundsLookup lookup,
            long hudId,
            boolean explicitHud,
            @Nullable Rectangle bounds) {
        if (bounds == null) {
            return new int[]{-1, -1, -1};
        }
        Rectangle origin = source.captureBounds();
        BufferedImage raw = explicitHud ? source.capture() : waitForMagentaFrame(source, bounds, origin);
        int rawHits = countColor(raw, Color.MAGENTA.getRGB(), bounds, origin);
        source.setExcludedWindowIds(Set.of(hudId));
        BufferedImage nativeExcluded = rawHits > 0
                ? waitForZeroMagentaFrame(source, bounds, origin)
                : source.capture();
        int nativeExcludedHits = countColor(nativeExcluded, Color.MAGENTA.getRGB(), bounds, origin);
        DesktopFrameCapturer capturer = new DesktopFrameCapturer(source, lookup);
        BufferedImage masked = capturer.capture(
                new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of(hudId))).image();
        int maskedExcludedHits = countColor(masked, Color.MAGENTA.getRGB(), bounds, origin);
        int cx = Math.min(masked.getWidth() - 1, Math.max(0, bounds.x - origin.x + bounds.width / 2));
        int cy = Math.min(masked.getHeight() - 1, Math.max(0, bounds.y - origin.y + bounds.height / 2));
        assertEquals(0, maskedExcludedHits, "Masked macOS capture must contain zero magenta pixels");
        assertEquals(0xFF000000, masked.getRGB(cx, cy));
        if (rawHits > 0) {
            assertEquals(0, nativeExcludedHits,
                    "Native macOS capture after exclusion must contain zero magenta pixels");
        }
        return new int[]{rawHits, nativeExcludedHits, maskedExcludedHits};
    }

    private static void writeHudExclusionReceipt(
            MacOsNativeFrameSource source,
            long hudId,
            boolean boundsResolved,
            int[] hits,
            boolean nativeHudProven,
            boolean maskedHudProven) throws Exception {
        Path outDir = NativeDesktopTimingReport.resolveOutputDirectory();
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("session", "macos");
        receipt.put("backend", source.backendName());
        receipt.put("hud_window_id", hudId);
        receipt.put("bounds_resolved", boundsResolved);
        receipt.put("raw_hud_pixels", hits[0]);
        receipt.put("native_excluded_hud_pixels", hits[1]);
        receipt.put("masked_excluded_hud_pixels", hits[2]);
        receipt.put("native_hud_proven", nativeHudProven);
        receipt.put("masked_hud_proven", maskedHudProven);
        NativeDesktopTimingReport.writeJson(outDir.resolve("hud-exclusion.json"), receipt);
    }

    private static Frame spawnHudFrame() {
        Frame hud = new Frame("shaft-macos-hud-proof-" + System.nanoTime());
        hud.setUndecorated(true);
        hud.setAlwaysOnTop(true);
        hud.setBackground(Color.MAGENTA);
        hud.setBounds(48, 48, 96, 64);
        hud.setVisible(true);
        hud.toFront();
        return hud;
    }

    private static long waitForHudWindowId(long ownerPid) {
        long deadline = System.nanoTime() + 2_000_000_000L;
        long hudId = MacOsWindowBoundsLookup.findWindowIdByOwnerPid(ownerPid, 80, 50);
        while (hudId == 0L && System.nanoTime() - deadline < 0L) {
            Thread.onSpinWait();
            hudId = MacOsWindowBoundsLookup.findWindowIdByOwnerPid(ownerPid, 80, 50);
        }
        return hudId;
    }

    private static BufferedImage waitForMagentaFrame(
            MacOsNativeFrameSource source, Rectangle bounds, Rectangle origin) {
        long deadline = System.nanoTime() + 2_000_000_000L;
        BufferedImage last = source.capture();
        while (System.nanoTime() - deadline < 0L) {
            if (countColor(last, Color.MAGENTA.getRGB(), bounds, origin) > 0) {
                return last;
            }
            Thread.onSpinWait();
            last = source.capture();
        }
        return last;
    }

    private static BufferedImage waitForZeroMagentaFrame(
            MacOsNativeFrameSource source, Rectangle bounds, Rectangle origin) {
        long deadline = System.nanoTime() + 2_000_000_000L;
        BufferedImage last = source.capture();
        while (System.nanoTime() - deadline < 0L) {
            if (countColor(last, Color.MAGENTA.getRGB(), bounds, origin) == 0) {
                return last;
            }
            Thread.onSpinWait();
            last = source.capture();
        }
        return last;
    }

    private static int countColor(BufferedImage image, int rgb, Rectangle bounds, Rectangle origin) {
        int hits = 0;
        int x0 = Math.max(0, bounds.x - origin.x);
        int y0 = Math.max(0, bounds.y - origin.y);
        int x1 = Math.min(image.getWidth(), bounds.x - origin.x + bounds.width);
        int y1 = Math.min(image.getHeight(), bounds.y - origin.y + bounds.height);
        int expected = rgb | 0xFF000000;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                if ((image.getRGB(x, y) | 0xFF000000) == expected) {
                    hits++;
                }
            }
        }
        return hits;
    }
}
