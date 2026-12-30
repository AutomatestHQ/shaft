package com.shaft.mcp.evidence;

import com.shaft.mcp.evidence.StrataMoeTelemetryAndGolden36Oracle.AbbaParityResult;
import com.shaft.mcp.evidence.StrataMoeTelemetryAndGolden36Oracle.Golden36Result;
import com.shaft.mcp.evidence.StrataMoeTelemetryAndGolden36Oracle.TierUsage;

/**
 * Deterministic standalone assertions for {@link StrataMoeTelemetryAndGolden36Oracle}.
 */
public final class StrataMoeTelemetryAndGolden36OracleTest {

    private StrataMoeTelemetryAndGolden36OracleTest() {
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    /** Runs all standalone deterministic assertions. */
    public static void runAllAssertions() {
        TierUsage okUsage = new TierUsage(0.91, 1400, 120, 78, 100, 44.2, 4367);
        assertTrue(StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(okUsage),
                "Expected valid tier telemetry");
        assertTrue(Math.abs(okUsage.mtpAcceptRatio() - 0.78) <= 1e-9,
                "Unexpected MTP accept ratio");

        TierUsage overVram = new TierUsage(0.85, 900, 200, 40, 100, 28.5, 5470);
        assertTrue(!StrataMoeTelemetryAndGolden36Oracle.isTierTelemetryValid(overVram),
                "Expected over-VRAM telemetry to fail");

        Golden36Result pass = StrataMoeTelemetryAndGolden36Oracle.evaluateGolden36(0.022, 0.0005, 0.90);
        assertTrue(pass.passed(), "Expected Golden-36 PASS");

        Golden36Result fail = StrataMoeTelemetryAndGolden36Oracle.evaluateGolden36(0.08, 0.002, 0.90);
        assertTrue(!fail.passed(), "Expected Golden-36 FAIL");

        AbbaParityResult abba = StrataMoeTelemetryAndGolden36Oracle.evaluateAbba(38.67, 71.78, 71.50, 38.80, 1.50);
        assertTrue(abba.significant() && abba.speedupRatio() >= 1.80,
                "Expected ABBA significant speedup >= 1.80x");
    }

    /**
     * Standalone entrypoint.
     *
     * @param args CLI arguments (unused)
     */
    public static void main(String[] args) {
        runAllAssertions();
        System.out.println("StrataMoeTelemetryAndGolden36OracleTest: ALL PASSED");
    }
}
