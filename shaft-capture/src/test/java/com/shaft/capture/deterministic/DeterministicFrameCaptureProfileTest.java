package com.shaft.capture.deterministic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeterministicFrameCaptureProfileTest {

    @Test
    void rationalFrameTimePreservesFractionalNtscRatesAndValidatesBounds() {
        double ntsc2997 = DeterministicFrameCaptureProfile.frameTimeSeconds(3000L, 30_000, 1001);
        double ntsc23976 = DeterministicFrameCaptureProfile.frameTimeSeconds(2400L, 24_000, 1001);
        double ntsc5994 = DeterministicFrameCaptureProfile.frameTimeSeconds(6000L, 60_000, 1001);
        assertEquals(100.1d, ntsc2997, 1e-9);
        assertEquals(100.1d, ntsc23976, 1e-9);
        assertEquals(100.1d, ntsc5994, 1e-9);
        assertEquals(0.0d, DeterministicFrameCaptureProfile.frameTimeSeconds(0L, 30, 1), 0.0d);

        assertThrows(IllegalArgumentException.class,
                () -> DeterministicFrameCaptureProfile.frameTimeSeconds(-1L, 30, 1));
        assertThrows(IllegalArgumentException.class,
                () -> DeterministicFrameCaptureProfile.frameTimeSeconds(10L, 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> DeterministicFrameCaptureProfile.frameTimeSeconds(10L, 30, 0));
    }

    @Test
    void mulberry32SampleAndPreloadSnippetAreDeterministic() {
        double a = DeterministicFrameCaptureProfile.mulberry32Sample(42, 180L);
        double b = DeterministicFrameCaptureProfile.mulberry32Sample(42, 180L);
        double c = DeterministicFrameCaptureProfile.mulberry32Sample(42, 181L);
        assertEquals(a, b, 0.0d);
        assertTrue(a >= 0.0d && a < 1.0d);
        assertTrue(Math.abs(a - c) > 1e-6);

        String js = DeterministicFrameCaptureProfile.buildVirtualFrameClockPreloadJs(42, 30_000, 1001);
        assertTrue(js.contains("const S=42,N=30000,D=1001;"));
        assertTrue(js.contains("window.__shaftSeekFrame"));
        assertTrue(js.contains("window.__SHAFT_VIRTUAL_TIME_MS__"));
        assertTrue(js.contains("Math.random=mb32(S^idx)"));

        assertThrows(IllegalArgumentException.class,
                () -> DeterministicFrameCaptureProfile.buildVirtualFrameClockPreloadJs(1, 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> DeterministicFrameCaptureProfile.buildVirtualFrameClockPreloadJs(1, 30, -1));
    }

    @Test
    void chromiumFlagsSelectBeginFrameOnLinuxAndPartialRasterFallbackOnMacAndClampLowCoreRunners() {
        List<String> linuxLowCore = DeterministicFrameCaptureProfile.chromiumDeterministicFlags("Linux", 2);
        assertTrue(linuxLowCore.contains("--deterministic-mode"));
        assertTrue(linuxLowCore.contains("--enable-begin-frame-control"));
        assertTrue(linuxLowCore.contains("--shaft-render-concurrency=1"));
        assertFalse(linuxLowCore.contains("--disable-partial-raster"));

        List<String> mac8Core = DeterministicFrameCaptureProfile.chromiumDeterministicFlags("Mac OS X", 8);
        assertTrue(mac8Core.contains("--disable-partial-raster"));
        assertFalse(mac8Core.contains("--deterministic-mode"));
        assertFalse(mac8Core.contains("--shaft-render-concurrency=1"));

        List<String> nullOsSingleCore = DeterministicFrameCaptureProfile.chromiumDeterministicFlags(null, 1);
        assertTrue(nullOsSingleCore.contains("--disable-partial-raster"));
        assertTrue(nullOsSingleCore.contains("--shaft-render-concurrency=1"));
    }

    @Test
    void cssVariableIdAndLoopbackHostGuardsRejectInjectionSmugglingAndDnsRebinding() {
        assertTrue(DeterministicFrameCaptureProfile.isSafeCssVariableId("--shaft-brand-cyan"));
        assertTrue(DeterministicFrameCaptureProfile.isSafeCssVariableId("-webkit-custom_1"));
        assertFalse(DeterministicFrameCaptureProfile.isSafeCssVariableId(null));
        assertFalse(DeterministicFrameCaptureProfile.isSafeCssVariableId(""));
        assertFalse(DeterministicFrameCaptureProfile.isSafeCssVariableId("--" + "a".repeat(70)));
        assertFalse(DeterministicFrameCaptureProfile.isSafeCssVariableId("--x: red; background: url(evil)"));
        assertFalse(DeterministicFrameCaptureProfile.isSafeCssVariableId("--x{color:red}"));
        assertFalse(DeterministicFrameCaptureProfile.isSafeCssVariableId("--x\ncolor:red"));
        assertFalse(DeterministicFrameCaptureProfile.isSafeCssVariableId("--x\u007f"));
        assertFalse(DeterministicFrameCaptureProfile.isSafeCssVariableId("no-leading-dash"));
        assertFalse(DeterministicFrameCaptureProfile.isSafeCssVariableId("--123-starts-with-digit"));

        assertTrue(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("127.0.0.1:9333", 9333));
        assertTrue(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("LOCALHOST:9333", 9333));
        assertTrue(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("[::1]:9333", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader(null, 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("127.0.0.1:9333", 0));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("127.0.0.1:9333", 70_000));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("attacker.dns-rebind.invalid:9333", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("127.0.0.1:8080", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("127.0.0.1:9333\r\nX-Injected: 1", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("127.0.0.1:9333\u007f", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("[::1%eth0]:9333", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("[::1%25eth0]:9333", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader(" 127.0.0.1:9333", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("127.0.0.1:9333 ", 9333));
        assertFalse(DeterministicFrameCaptureProfile.isTrustedLoopbackHostHeader("localhost:9333\u00A0", 9333));
    }
}
