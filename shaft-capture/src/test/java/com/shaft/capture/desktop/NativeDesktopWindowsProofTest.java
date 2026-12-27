package com.shaft.capture.desktop;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Frame;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("native-desktop-proof")
class NativeDesktopWindowsProofTest {
    @Test
    void capturesNativeWindowsFramesWithTimingReceipt() throws Throwable {
        assertTrue(WindowsNativeFrameSource.isWindows(), "Requires windows-latest runner");
        try (WindowsNativeFrameSource source = new WindowsNativeFrameSource()) {
            BufferedImage warm = source.capture();
            assertNotNull(warm);
            assertTrue(warm.getWidth() >= 640 && warm.getHeight() >= 480);
            assertTrue("win32-gdi-wda".equals(source.backendName()) || "wgc-d3d11".equals(source.backendName()),
                    "Windows proof must run on native backend, got: " + source.backendName());

            long[] samples = new long[15];
            for (int i = 0; i < samples.length; i++) {
                BufferedImage img = source.capture();
                assertNotNull(img);
                samples[i] = source.lastCaptureNanos();
            }
            String wgcActivationHr = WindowsNativeFrameSource.probeWgcActivationHresult();
            String wgcStatus = source.wgcDiagnostic();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("wgc_runtime_available", WindowsNativeFrameSource.isWgcRuntimeAvailable());
            details.put("wgc_activation_hr", wgcActivationHr);
            details.put("wgc_status", wgcStatus);
            details.put("gdi_dib_section", true);
            details.put("wda_flag", "0x" + Integer.toHexString(WindowsNativeFrameSource.WDA_EXCLUDEFROMCAPTURE));
            NativeDesktopTimingReport.TimingSummary summary = NativeDesktopTimingReport.summarize(
                    "windows", source.backendName(), warm.getWidth(), warm.getHeight(), samples, details);
            Path report = NativeDesktopTimingReport.writeTimingReport(summary);
            System.out.println("WINDOWS_CAPTURE_PROOF backend=" + summary.backend()
                    + " width=" + summary.width() + " height=" + summary.height()
                    + " median_ms=" + String.format(Locale.ROOT, "%.3f", summary.medianMs())
                    + " p95_ms=" + String.format(Locale.ROOT, "%.3f", summary.p95Ms())
                    + " wgc_runtime=" + WindowsNativeFrameSource.isWgcRuntimeAvailable()
                    + " wgc_activation_hr=" + wgcActivationHr
                    + " wgc_status=" + wgcStatus
                    + " gdi_dib_section=true"
                    + " wda_flag=0x" + Integer.toHexString(WindowsNativeFrameSource.WDA_EXCLUDEFROMCAPTURE)
                    + " report=" + report);

            String hudTitle = "shaft-win-hud-proof-" + System.nanoTime();
            Frame hud = new Frame(hudTitle);
            hud.setUndecorated(true);
            hud.setAlwaysOnTop(true);
            hud.setBackground(Color.MAGENTA);
            hud.setBounds(48, 48, 96, 64);
            hud.setVisible(true);
            try {
                hud.toFront();
                long hwnd = waitForHwndByTitle(hudTitle);
                assertNotEquals(0L, hwnd, "Failed to resolve real Win32 HWND for HUD window");
                WindowsWindowBoundsLookup boundsLookup = new WindowsWindowBoundsLookup();
                Rectangle bounds = boundsLookup.bounds(hwnd);
                assertNotNull(bounds, "WindowsWindowBoundsLookup must resolve real HUD HWND bounds");
                Rectangle origin = source.captureBounds();
                BufferedImage raw = waitForMagentaFrame(source, bounds, origin);
                int rawHits = countColor(raw, Color.MAGENTA.getRGB(), bounds, origin);
                assertTrue(rawHits > 0, "Raw Windows capture must contain magenta HUD pixels before exclusion");

                assertTrue(WindowsNativeFrameSource.excludeWindowFromCapture(hwnd),
                        "SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE) must succeed for HUD HWND");
                source.setExcludedWindowIds(Set.of(hwnd));
                BufferedImage nativeExcluded = waitForZeroMagentaFrame(source, bounds, origin);
                int nativeExcludedHits = countColor(nativeExcluded, Color.MAGENTA.getRGB(), bounds, origin);
                assertEquals(0, nativeExcludedHits,
                        "Native Windows capture after WDA_EXCLUDEFROMCAPTURE must contain zero magenta pixels");

                Path outDir = NativeDesktopTimingReport.resolveOutputDirectory();
                NativeDesktopTimingReport.writeJson(outDir.resolve("hud-exclusion.json"), Map.of(
                        "session", "windows",
                        "backend", source.backendName(),
                        "hwnd", hwnd,
                        "raw_hud_pixels", rawHits,
                        "native_excluded_hud_pixels", nativeExcludedHits));
            } finally {
                hud.dispose();
            }
        }
    }

    private static BufferedImage waitForMagentaFrame(
            WindowsNativeFrameSource source, Rectangle bounds, Rectangle origin) {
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
            WindowsNativeFrameSource source, Rectangle bounds, Rectangle origin) {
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
        int x1 = Math.min(image.getWidth(), x0 + bounds.width);
        int y1 = Math.min(image.getHeight(), y0 + bounds.height);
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

    private static long waitForHwndByTitle(String title) throws Throwable {
        long deadline = System.nanoTime() + 2_000_000_000L;
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);
            MethodHandle findWindow = linker.downcallHandle(
                    user32.find("FindWindowA").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MemorySegment cTitle = arena.allocateFrom(title);
            while (System.nanoTime() < deadline) {
                MemorySegment hwnd = (MemorySegment) findWindow.invokeExact(MemorySegment.NULL, cTitle);
                if (!hwnd.equals(MemorySegment.NULL)) {
                    return hwnd.address();
                }
                Thread.onSpinWait();
            }
        }
        return 0L;
    }
}
