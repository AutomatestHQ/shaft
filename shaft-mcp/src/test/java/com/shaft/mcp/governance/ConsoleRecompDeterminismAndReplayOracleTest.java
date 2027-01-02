package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.ConsoleRecompDeterminismAndReplayOracle.ByodInput;
import com.shaft.mcp.governance.ConsoleRecompDeterminismAndReplayOracle.ControllerProfileInput;
import com.shaft.mcp.governance.ConsoleRecompDeterminismAndReplayOracle.OracleVerdict;
import com.shaft.mcp.governance.ConsoleRecompDeterminismAndReplayOracle.ReplayInput;
import com.shaft.mcp.governance.ConsoleRecompDeterminismAndReplayOracle.SoakInput;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit tests for {@link ConsoleRecompDeterminismAndReplayOracle}. */
class ConsoleRecompDeterminismAndReplayOracleTest {

    @Test
    void validVerdictAndBoundaryEscalationAtMaxStrikes() {
        OracleVerdict v = ConsoleRecompDeterminismAndReplayOracle.evaluate(
                new ReplayInput(new long[] {10, 11, 12, 15}, 0L, 0x73, 0xFFEF),
                new SoakInput(0, 1, true),
                new ControllerProfileInput("DUALSHOCK2", 0.15, true, 0, 1),
                new ByodInput("GPL-3.0", "external_process_or_stream", false));
        assertTrue(v.passed());
        assertFalse(v.escalateArchitect());
        assertEquals(List.of(), v.failures());

        OracleVerdict strikeThree = ConsoleRecompDeterminismAndReplayOracle.evaluate(
                new ReplayInput(new long[] {42}, 0L, 0x73, 0x0000),
                new SoakInput(0, 3, true),
                new ControllerProfileInput("switch_labels", 0.15, false, 0, 1),
                new ByodInput("MIT", "in_process", false));
        assertTrue(strikeThree.passed());
        assertTrue(strikeThree.escalateArchitect());
    }

    @Test
    void rejectionsEscalationAndHelperMethods() {
        assertFalse(ConsoleRecompDeterminismAndReplayOracle.isMonotonicPollFrames(null));
        assertFalse(ConsoleRecompDeterminismAndReplayOracle.isMonotonicPollFrames(new long[0]));
        assertTrue(ConsoleRecompDeterminismAndReplayOracle.isMonotonicPollFrames(new long[] {1}));
        assertTrue(ConsoleRecompDeterminismAndReplayOracle.isMonotonicPollFrames(new long[] {1, 2, 5}));
        assertFalse(ConsoleRecompDeterminismAndReplayOracle.isMonotonicPollFrames(new long[] {2, 2}));
        assertFalse(ConsoleRecompDeterminismAndReplayOracle.isMonotonicPollFrames(new long[] {3, 2}));

        assertTrue(ConsoleRecompDeterminismAndReplayOracle.isActiveLowMaskValid(0));
        assertTrue(ConsoleRecompDeterminismAndReplayOracle.isActiveLowMaskValid(0xFFFF));
        assertFalse(ConsoleRecompDeterminismAndReplayOracle.isActiveLowMaskValid(-1));
        assertFalse(ConsoleRecompDeterminismAndReplayOracle.isActiveLowMaskValid(0x10000));

        OracleVerdict v = ConsoleRecompDeterminismAndReplayOracle.evaluate(
                new ReplayInput(new long[] {5, 5, 4}, 12L, 0x41, 0x1FFFF),
                new SoakInput(2, 4, false),
                new ControllerProfileInput("SWITCH_LABELS", 0.05, true, 1, 1),
                new ByodInput("AGPL-3.0", "in_process", true));
        assertFalse(v.passed());
        assertTrue(v.escalateArchitect());
        assertEquals(List.of(
                "non_monotonic_poll_frames",
                "wall_clock_sleep_drift_nonzero",
                "dualshock2_mode_not_0x73",
                "invalid_active_low_button_mask",
                "orphaned_child_pids_present",
                "boot_not_classified",
                "strikes_exceeded_max",
                "radial_deadzone_mismatch",
                "switch_labels_must_not_flag_positional",
                "player_ports_collided",
                "proprietary_asset_detected",
                "copyleft_not_process_isolated"), v.failures());
    }

    @Test
    void handlesNullInputsNonFiniteDeadzoneAndGateCoverage() {
        OracleVerdict missing = ConsoleRecompDeterminismAndReplayOracle.evaluate(null, null, null, null);
        assertFalse(missing.passed());
        assertFalse(missing.escalateArchitect());
        assertEquals(List.of(
                "replay_input_missing",
                "soak_input_missing",
                "controller_input_missing",
                "byod_input_missing"), missing.failures());

        OracleVerdict nonFinite = ConsoleRecompDeterminismAndReplayOracle.evaluate(
                new ReplayInput(null, 0L, 0x73, 0xFFFF),
                new SoakInput(0, 0, true),
                new ControllerProfileInput(null, Double.NaN, false, 0, 1),
                new ByodInput(null, null, false));
        assertFalse(nonFinite.passed());
        assertEquals(List.of(
                "non_monotonic_poll_frames",
                "unsupported_controller_profile",
                "radial_deadzone_mismatch"), nonFinite.failures());

        OracleVerdict infDeadzone = ConsoleRecompDeterminismAndReplayOracle.evaluate(
                new ReplayInput(new long[] {1, 2}, 0L, 0x73, 0xFFFF),
                new SoakInput(0, -1, true),
                new ControllerProfileInput("DUALSENSE", Double.POSITIVE_INFINITY, false, 0, 1),
                new ByodInput("GPL-3.0", null, false));
        assertEquals(
                List.of("invalid_strike_count", "radial_deadzone_mismatch", "copyleft_not_process_isolated"),
                infDeadzone.failures());

        assertEquals(13, ConsoleRecompDeterminismAndReplayOracle.REQUIRED_GATES.size());
        assertTrue(ConsoleRecompDeterminismAndReplayOracle.REQUIRED_GATES.contains("CSK01"));
        assertTrue(ConsoleRecompDeterminismAndReplayOracle.REQUIRED_GATES.contains("CSK12"));
        assertTrue(ConsoleRecompDeterminismAndReplayOracle.REQUIRED_GATES.contains("INJ01"));
        assertEquals(6, ConsoleRecompDeterminismAndReplayOracle.SUPPORTED_PROFILES.size());
    }

    @Test
    @SuppressWarnings("NullAway")
    void enforcesDefensiveCloningAndVerdictImmutability() {
        long[] frames = new long[] {1, 2, 3};
        ReplayInput replay = new ReplayInput(frames, 0L, 0x73, 0xFFFF);
        frames[0] = 999;
        long[] copy = replay.pollFrames();
        assertArrayEquals(new long[] {1, 2, 3}, copy);
        copy[1] = 888;
        assertArrayEquals(new long[] {1, 2, 3}, replay.pollFrames());
        assertEquals(0L, replay.maxWallClockSleepDriftMs());
        assertEquals(0x73, replay.controllerModeByte());
        assertEquals(0xFFFF, replay.activeLowButtonMask());
        assertEquals(new ReplayInput(new long[] {1, 2, 3}, 0L, 0x73, 0xFFFF), replay);
        assertEquals(new ReplayInput(new long[] {1, 2, 3}, 0L, 0x73, 0xFFFF).hashCode(), replay.hashCode());
        assertTrue(replay.toString().contains("[1, 2, 3]"));
        Object other = "not-a-replay";
        assertFalse(replay.equals(other));
        assertNull(new ReplayInput(null, 0L, 0x73, 0).pollFrames());

        List<String> mutableFailures = new ArrayList<>(List.of("f1"));
        List<String> mutableGates = new ArrayList<>(List.of("CSK01"));
        OracleVerdict verdict = new OracleVerdict(false, false, mutableFailures, mutableGates);
        mutableFailures.clear();
        mutableGates.clear();
        assertEquals(List.of("f1"), verdict.failures());
        assertEquals(List.of("CSK01"), verdict.gatesChecked());
        assertThrows(UnsupportedOperationException.class, () -> verdict.failures().add("x"));
        assertThrows(UnsupportedOperationException.class, () -> verdict.gatesChecked().add("x"));
        assertThrows(NullPointerException.class, () -> new OracleVerdict(true, false, null, List.of("CSK01")));
        assertThrows(NullPointerException.class, () -> new OracleVerdict(true, false, List.of(), null));
    }
}
