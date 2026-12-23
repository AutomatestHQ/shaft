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
    }
}
