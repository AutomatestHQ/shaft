package com.shaft.mcp;

import com.shaft.mcp.KidGameSolvabilityAndDeterminismOracle.AccessibilityReport;
import com.shaft.mcp.KidGameSolvabilityAndDeterminismOracle.InputFrame;
import com.shaft.mcp.KidGameSolvabilityAndDeterminismOracle.ReplayResult;
import com.shaft.mcp.KidGameSolvabilityAndDeterminismOracle.SimState;
import com.shaft.mcp.KidGameSolvabilityAndDeterminismOracle.SolvabilityReport;
import com.shaft.mcp.KidGameSolvabilityAndDeterminismOracle.VoxelGrid;
import com.shaft.mcp.KidGameSolvabilityAndDeterminismOracle.VoxelPos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KidGameSolvabilityAndDeterminismOracleTest {

    @Test
    void provesSimpleBridgeWithObjectiveAndExitSolvable() {
        VoxelGrid grid = new VoxelGrid(10, 6, 3);
        for (int x = 0; x < 10; x++) {
            grid.setSolid(x, 0, 1, true);
        }
        SolvabilityReport report = KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                grid,
                new VoxelPos(0, 1, 1),
                List.of(new VoxelPos(5, 1, 1)),
                new VoxelPos(9, 1, 1),
                1, 2, 2
        );
        assertTrue(report.solvable());
        assertEquals("SOLVABLE", report.reason());
        assertEquals(new VoxelPos(0, 1, 1), report.path().get(0));
        assertEquals(new VoxelPos(9, 1, 1), report.path().get(report.path().size() - 1));
        assertEquals(9, new VoxelPos(0, 1, 1).manhattanTo(new VoxelPos(9, 1, 1)));
        assertTrue(grid.inBounds(0, 0, 1));
        assertFalse(grid.inBounds(-1, 0, 1));
        assertTrue(grid.isSolid(0, 0, 1));
        assertFalse(grid.isSolid(0, 1, 1));
        assertTrue(grid.isStandable(0, 1, 1, 2));
        assertFalse(grid.isStandable(0, 0, 1, 2));
    }

    @Test
    void provesTwoVoxelGapCrossableWithJumpArc() {
        VoxelGrid grid = new VoxelGrid(10, 6, 3);
        for (int x = 0; x < 4; x++) grid.setSolid(x, 0, 1, true);
        for (int x = 6; x < 10; x++) grid.setSolid(x, 0, 1, true);
        SolvabilityReport ok = KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                grid, new VoxelPos(0, 1, 1), List.of(), new VoxelPos(8, 1, 1), 1, 2, 2
        );
        assertTrue(ok.solvable());

        SolvabilityReport blocked = KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                grid, new VoxelPos(0, 1, 1), List.of(), new VoxelPos(8, 1, 1), 1, 2, 0
        );
        assertFalse(blocked.solvable());
    }

    @Test
    void rejectsLowCeilingSoftlock() {
        VoxelGrid grid = new VoxelGrid(8, 6, 3);
        for (int x = 0; x < 8; x++) {
            grid.setSolid(x, 0, 1, true);
        }
        // Block head clearance at x = 4
        grid.setSolid(4, 2, 1, true);
        SolvabilityReport report = KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                grid, new VoxelPos(0, 1, 1), List.of(), new VoxelPos(7, 1, 1), 1, 2, 0
        );
        assertFalse(report.solvable());
    }

    @Test
    void verifiesFixedStepReplayDeterminismAndFrameClamp() {
        assertEquals(0.050, KidGameSolvabilityAndDeterminismOracle.clampFrameDeltaSeconds(0.250));
        assertEquals(0.0, KidGameSolvabilityAndDeterminismOracle.clampFrameDeltaSeconds(-1.0));
        List<InputFrame> inputs = List.of(
                new InputFrame(1.0, true),
                new InputFrame(1.0, false),
                new InputFrame(0.0, false),
                new InputFrame(-0.5, false)
        );
        SimState init = new SimState(0, 0.0, 0.0, 0.0, 0.0, 0);
        ReplayResult r1 = KidGameSolvabilityAndDeterminismOracle.runFixedStepReplay(init, inputs, -9.8);
        ReplayResult r2 = KidGameSolvabilityAndDeterminismOracle.runFixedStepReplay(init, inputs, -9.8);
        assertTrue(KidGameSolvabilityAndDeterminismOracle.replaysMatchDeterministically(r1, r2));
        assertEquals(4, r1.stepHashes().size());
        assertEquals(r1.finalHash(), KidGameSolvabilityAndDeterminismOracle.hashState(r1.finalState()));
    }

    @Test
    void passesSafeLuminanceAndPreReaderTouchTargets() {
        double[] safe = new double[60];
        for (int i = 0; i < safe.length; i++) safe[i] = 0.45;
        AccessibilityReport report = KidGameSolvabilityAndDeterminismOracle.evaluateKidUxSafety(
                safe, 60.0, new int[]{56, 72, 64}, new int[]{16, 20}
        );
        assertTrue(report.passed());
        assertEquals(0, report.violations().size());
    }

    @Test
    void catchesExcessiveFlashRateAndSmallTargets() {
        double[] strobe = new double[60];
        for (int i = 0; i < strobe.length; i++) strobe[i] = (i % 2 == 0) ? 0.0 : 1.0;
        AccessibilityReport report = KidGameSolvabilityAndDeterminismOracle.evaluateKidUxSafety(
                strobe, 60.0, new int[]{32, 60}, new int[]{8, 18}
        );
        assertFalse(report.passed());
        assertTrue(report.maxFlashesPerSecond() > 3.0);
        assertTrue(report.violations().size() >= 3);
        assertThrows(IllegalArgumentException.class, () -> KidGameSolvabilityAndDeterminismOracle.evaluateKidUxSafety(
                new double[]{0.5, Double.NaN}, 60.0, new int[]{60}, new int[]{16}));
        assertEquals(0, Double.compare(0.0, KidGameSolvabilityAndDeterminismOracle.clampFrameDeltaSeconds(-0.0)));
        assertThrows(ArithmeticException.class, () -> new VoxelGrid(1291, 1291, 2576));

        VoxelGrid bridge = new VoxelGrid(6, 7, 3);
        for (int x = 0; x < 6; x++) {
            bridge.setSolid(x, 0, 1, true);
            bridge.setSolid(x, 3, 1, true);
        }
        assertTrue(KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                bridge, new VoxelPos(0, 4, 1), List.of(), new VoxelPos(5, 4, 1), 2, 2, 0).solvable());

        VoxelGrid jumpBridge = new VoxelGrid(4, 7, 1);
        jumpBridge.setSolid(0, 2, 0, true);
        jumpBridge.setSolid(2, 0, 0, true);
        jumpBridge.setSolid(2, 3, 0, true);
        jumpBridge.setSolid(3, 3, 0, true);
        assertTrue(KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                jumpBridge, new VoxelPos(0, 3, 0), List.of(), new VoxelPos(3, 4, 0), 1, 2, 1).solvable());

        VoxelGrid roofBlocked = new VoxelGrid(3, 7, 1);
        roofBlocked.setSolid(0, 2, 0, true);
        roofBlocked.setSolid(2, 0, 0, true);
        for (int y = 3; y <= 5; y++) roofBlocked.setSolid(2, y, 0, true);
        assertFalse(KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                roofBlocked, new VoxelPos(0, 3, 0), List.of(), new VoxelPos(2, 1, 0), 1, 2, 1).solvable());
    }

    @Test
    void coversValidationEndpointsAndJumpArcBranches() {
        assertThrows(IllegalArgumentException.class, () -> new VoxelGrid(0, 2, 2));
        VoxelGrid g = new VoxelGrid(5, 6, 3);
        assertThrows(IndexOutOfBoundsException.class, () -> g.setSolid(-1, 0, 0, true));
        assertThrows(IllegalArgumentException.class, () -> g.isStandable(0, 1, 1, 0));
        assertFalse(g.isStandable(0, 5, 1, 2));
        g.setSolid(0, 0, 1, true);
        g.setSolid(4, 0, 1, true);
        assertThrows(IllegalArgumentException.class, () -> KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                g, new VoxelPos(0, 1, 1), null, new VoxelPos(4, 1, 1), -1, 2, 1));
        assertFalse(KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                g, new VoxelPos(1, 1, 1), null, new VoxelPos(4, 1, 1), 1, 2, 1).solvable());
        assertFalse(KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                g, new VoxelPos(0, 1, 1), null, new VoxelPos(3, 1, 1), 1, 2, 1).solvable());
        assertFalse(KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                g, new VoxelPos(0, 1, 1), List.of(new VoxelPos(2, 1, 1)), new VoxelPos(4, 1, 1), 1, 2, 1).solvable());
        assertTrue(KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                g, new VoxelPos(0, 1, 1), null, new VoxelPos(0, 1, 1), 1, 2, 0).solvable());

        g.setSolid(2, 0, 1, true);
        g.setSolid(0, 3, 1, true); // blocks takeoff headroom
        assertFalse(KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                g, new VoxelPos(0, 1, 1), List.of(), new VoxelPos(2, 1, 1), 1, 2, 1).solvable());
        g.setSolid(0, 3, 1, false);
        g.setSolid(1, 2, 1, true); // blocks midpoint arc
        assertFalse(KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                g, new VoxelPos(0, 1, 1), List.of(), new VoxelPos(2, 1, 1), 1, 2, 1).solvable());
    }

    @Test
    void coversReplayAndUxValidationEdges() {
        assertEquals(0.0, KidGameSolvabilityAndDeterminismOracle.clampFrameDeltaSeconds(Double.NaN));
        SimState init = new SimState(0, 0.0, 0.0, 0.0, 0.0, 0);
        ReplayResult empty = KidGameSolvabilityAndDeterminismOracle.runFixedStepReplay(init, List.of(), -9.8);
        assertEquals(0, empty.stepHashes().size());
        ReplayResult nonEmpty = KidGameSolvabilityAndDeterminismOracle.runFixedStepReplay(
                init, List.of(new InputFrame(0.0, false)), -9.8);
        assertFalse(KidGameSolvabilityAndDeterminismOracle.replaysMatchDeterministically(empty, nonEmpty));
        assertThrows(IllegalArgumentException.class, () -> KidGameSolvabilityAndDeterminismOracle.evaluateKidUxSafety(
                new double[]{0.5}, 0.0, new int[]{60}, new int[]{16}));
    }

    @Test
    void aStarFindsOptimalPathAcrossLargeVerticalStep() {
        VoxelGrid grid = new VoxelGrid(4, 7, 2);
        // Cost-3 high route: (0,1,0) -> (1,5,0) -> (2,5,0) -> (3,1,0)
        grid.setSolid(0, 0, 0, true);
        grid.setSolid(1, 4, 0, true);
        grid.setSolid(2, 4, 0, true);
        grid.setSolid(3, 0, 0, true);
        // Cost-4 flat detour: (0,1,0) -> (0,1,1) -> (1,1,1) -> (2,1,1) -> (3,1,0)
        grid.setSolid(0, 0, 1, true);
        grid.setSolid(1, 0, 1, true);
        grid.setSolid(2, 0, 1, true);

        SolvabilityReport report = KidGameSolvabilityAndDeterminismOracle.proveLevelSolvable(
                grid, new VoxelPos(0, 1, 0), List.of(), new VoxelPos(3, 1, 0), 4, 2, 0);
        assertTrue(report.solvable());
        assertEquals(List.of(
                new VoxelPos(0, 1, 0),
                new VoxelPos(1, 5, 0),
                new VoxelPos(2, 5, 0),
                new VoxelPos(3, 1, 0)), report.path());
        assertThrows(UnsupportedOperationException.class, () -> report.path().add(new VoxelPos(0, 0, 0)));
        assertTrue(new SolvabilityReport(true, 1, null, "OK").path().isEmpty());
        ReplayResult nullReplay = new ReplayResult(null, "h", new SimState(0, 0, 0, 0, 0, 0));
        assertTrue(nullReplay.stepHashes().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> nullReplay.stepHashes().add("x"));
        AccessibilityReport nullA11y = new AccessibilityReport(true, 0.0, 56, 16, null);
        assertTrue(nullA11y.violations().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> nullA11y.violations().add("x"));
    }
}
