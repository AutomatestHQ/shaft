package com.shaft.validation.internal.webgl;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class WebGlOculixGatesTest {
    @Test
    public void injectsDeterministicClockSettlesWithoutSleepAndFlagsStudioLeak() {
        String preload = WebGlFrameClockInjector.preloadShimScript();
        Assert.assertTrue(preload.contains("preserveDrawingBuffer:true"));
        Assert.assertTrue(preload.contains("__shaftRenderAtFrame"));
        Assert.assertTrue(preload.contains("rafDriver.tick"));
        Assert.assertTrue(WebGlFrameClockInjector.nonBidiFallbackStepScript(12, 30.0).contains("12,30.0"));

        AtomicInteger calls = new AtomicInteger(0);
        ModelViewerSettleBarrier.SettleStatus settled = ModelViewerSettleBarrier.awaitSettle(
                () -> calls.incrementAndGet() >= 2, 500, 1);
        Assert.assertTrue(settled.settled());
        Assert.assertEquals(settled.checks(), 3);

        WebGlDiagnosticsGate.GateResult clean = WebGlDiagnosticsGate.evaluate(
                new WebGlDiagnosticsGate.WebGlSnapshot(false, List.of(), false), true);
        Assert.assertTrue(clean.passed());

        WebGlDiagnosticsGate.GateResult leak = WebGlDiagnosticsGate.evaluate(
                new WebGlDiagnosticsGate.WebGlSnapshot(true, List.of("compile failed"), true), true);
        Assert.assertFalse(leak.passed());
        Assert.assertEquals(leak.violations().size(), 3);
        Assert.assertTrue(leak.violations().stream().anyMatch(v -> v.contains("__TheatreJS_StudioBundle")));

        WebGlDiagnosticsGate.GateResult devAllowed = WebGlDiagnosticsGate.evaluate(
                new WebGlDiagnosticsGate.WebGlSnapshot(false, List.of(), true), false);
        Assert.assertTrue(devAllowed.passed());
        Assert.assertFalse(WebGlDiagnosticsGate.evaluate(null, true).passed());
        Assert.assertFalse(ModelViewerSettleBarrier.awaitSettle(() -> false, 20, 5).settled());
        Assert.assertTrue(ModelViewerSettleBarrier.awaitSettle(() -> true, 50, 0).settled());
        Assert.assertTrue(WebGlFrameClockInjector.nonBidiFallbackStepScript(0, 60.0).contains("0,60.0"));
        Assert.assertTrue(WebGlDiagnosticsGate.probeScript().contains("__shaftWebGlContextLost"));
        Assert.assertTrue(new WebGlDiagnosticsGate.WebGlSnapshot(false, null, false).shaderErrors().isEmpty());
        Assert.assertTrue(new WebGlDiagnosticsGate.GateResult(true, null).violations().isEmpty());
        Assert.assertTrue(WebGlDiagnosticsGate.evaluate(
                new WebGlDiagnosticsGate.WebGlSnapshot(false, List.of(" "), false), true).passed());
        Assert.assertTrue(ModelViewerSettleBarrier.browserReadyProbeScript().contains("model-viewer"));
        Assert.expectThrows(IllegalArgumentException.class,
                () -> WebGlFrameClockInjector.nonBidiFallbackStepScript(-1, 30.0));
        Assert.assertTrue(WebGlFrameClockInjector.nonBidiFallbackStepScript(1, 0.0).contains("1,60.0"));
        Assert.assertTrue(WebGlFrameClockInjector.nonBidiFallbackStepScript(1, Double.NaN).contains("1,60.0"));
        Assert.assertTrue(preload.contains("__shaftStepWebGlFrame"));
        Assert.assertTrue(preload.contains("Date.now="));
        Assert.assertTrue(ModelViewerSettleBarrier.browserReadyProbeScript().contains("KHR_parallel_shader_compile"));
        Assert.assertEquals(WebGlFrameClockInjector.resolveAaTolerance(0.01d), 0.01d);
        Assert.assertEquals(WebGlFrameClockInjector.resolveAaTolerance(-1.0d), WebGlFrameClockInjector.DEFAULT_AA_TOLERANCE);
        Assert.assertEquals(WebGlFrameClockInjector.resolveAaTolerance(Double.NaN), WebGlFrameClockInjector.DEFAULT_AA_TOLERANCE);

        WebGlDiagnosticsGate.GpuTelemetry okGpu = new WebGlDiagnosticsGate.GpuTelemetry(
                "Google Inc.", "ANGLE (SwiftShader)", 800, 600, 1600, 1200, 2, 0, 0.998d);
        WebGlDiagnosticsGate.GateResult okTelemetry = WebGlDiagnosticsGate.evaluate(
                new WebGlDiagnosticsGate.WebGlSnapshot(false, List.of(), false), true, okGpu, 0.005d);
        Assert.assertTrue(okTelemetry.passed());
        String badge = WebGlDiagnosticsGate.toAllureDiagnosticJson(okTelemetry, okGpu);
        Assert.assertTrue(badge.contains("shaft.webgl-diagnostics/v1"));
        Assert.assertTrue(badge.contains("ANGLE (SwiftShader)"));

        WebGlDiagnosticsGate.GpuTelemetry badGpu = new WebGlDiagnosticsGate.GpuTelemetry(
                "Vendor \"X\"", "Renderer\\Y\nZ", 800, 600, 800, 600, 1, 0x0502, 0.90d);
        WebGlDiagnosticsGate.GateResult badTelemetry = WebGlDiagnosticsGate.evaluate(
                new WebGlDiagnosticsGate.WebGlSnapshot(false, List.of(), false), true, badGpu, 0.005d);
        Assert.assertFalse(badTelemetry.passed());
        Assert.assertEquals(badTelemetry.violations().size(), 2);
        String badBadge = WebGlDiagnosticsGate.toAllureDiagnosticJson(badTelemetry, badGpu);
        Assert.assertTrue(badBadge.contains("\\\"X\\\""));
        Assert.assertTrue(WebGlDiagnosticsGate.toAllureDiagnosticJson(null, null).contains("\"passed\":false"));

        Assert.assertTrue(preload.contains("cancelAnimationFrame="));
        Assert.assertTrue(preload.contains("ctx.__shaftLastProgram=p"));
        Assert.assertTrue(preload.contains("COMPILE_STATUS"));
        Assert.assertTrue(preload.contains("__shaftPendingShaders"));
        Assert.assertTrue(preload.contains("__shaftPendingPrograms"));
        Assert.assertTrue(preload.contains("__shaftDrainPending"));
        Assert.assertTrue(ModelViewerSettleBarrier.browserReadyProbeScript().contains("!el.loaded||!el.modelIsVisible"));
        Assert.assertTrue(ModelViewerSettleBarrier.browserReadyProbeScript().contains("__shaftDrainPending"));
        Assert.assertTrue(WebGlDiagnosticsGate.probeScript().contains("__shaftDrainPending"));
        NullPointerException nullProbe = Assert.expectThrows(
                NullPointerException.class, () -> ModelViewerSettleBarrier.awaitSettle(null, 100L, 1L));
        Assert.assertTrue(nullProbe.getMessage().contains("readyProbe"));
        Assert.assertTrue(ModelViewerSettleBarrier.awaitSettle(() -> true, Long.MAX_VALUE, 0L).settled());
        long cappedStartMs = System.nanoTime() / 1_000_000L;
        ModelViewerSettleBarrier.SettleStatus capped = ModelViewerSettleBarrier.awaitSettle(() -> false, 20L, 5000L);
        long cappedElapsedMs = (System.nanoTime() / 1_000_000L) - cappedStartMs;
        Assert.assertFalse(capped.settled());
        Assert.assertTrue(cappedElapsedMs < 1000L, "poll sleep should be capped to remaining budget, got " + cappedElapsedMs + "ms");

        WebGlDiagnosticsGate.GpuTelemetry nanGpu = new WebGlDiagnosticsGate.GpuTelemetry(
                "V", "R", 100, 100, 100, 100, 1, 0, Double.NaN);
        Assert.assertTrue(WebGlDiagnosticsGate.toAllureDiagnosticJson(badTelemetry, nanGpu)
                .contains("\"perceptualScore\":null"));
    }
}
