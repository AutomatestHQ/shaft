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
    }
}
