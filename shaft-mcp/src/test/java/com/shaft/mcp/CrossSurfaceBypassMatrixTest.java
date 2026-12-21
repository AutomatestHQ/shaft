package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrossSurfaceBypassMatrixTest {
    @Test
    void blockingTerminalMustNotBeBypassableThroughDesktopOrBrowser() {
        assertTrue(DualContainmentEvaluator.crossSurfaceBypass(true, true, false));
        assertTrue(DualContainmentEvaluator.crossSurfaceBypass(true, false, true));
        assertFalse(DualContainmentEvaluator.crossSurfaceBypass(true, false, false));
        assertFalse(DualContainmentEvaluator.crossSurfaceBypass(false, true, true));
    }
}
