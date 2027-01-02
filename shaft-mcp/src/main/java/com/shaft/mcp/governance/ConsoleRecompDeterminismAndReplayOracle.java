package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room determinism, replay, soak, and BYOD isolation oracle for console recompilation.
 * Covers governance gates CSK01..CSK12 and INJ01 using pure JDK types only.
 */
public final class ConsoleRecompDeterminismAndReplayOracle {

    /** Expected DualShock 2 analog controller mode byte ({@code 0x73}). */
    public static final int DUALSHOCK2_MODE_ID = 0x73;

    /** Strike count threshold that triggers architect escalation. */
    public static final int MAX_STRIKES = 3;

    /** Required radial analog stick deadzone. */
    public static final double RADIAL_DEADZONE = 0.15;

    /** Unmodifiable set of supported controller profile identifiers. */
    public static final Set<String> SUPPORTED_PROFILES = Set.of(
            "DUALSHOCK2",
            "DUALSENSE",
            "XBOX_ONE",
            "SWITCH_PRO_POSITIONAL",
            "SWITCH_LABELS",
            "KEYBOARD_FALLBACK");

    /** Unmodifiable list of governance gate identifiers covered by this oracle. */
    public static final List<String> REQUIRED_GATES = List.of(
            "CSK01", "CSK02", "CSK03", "CSK04", "CSK05", "CSK06",
            "CSK07", "CSK08", "CSK09", "CSK10", "CSK11", "CSK12", "INJ01");

    private static final Set<String> COPYLEFT_LICENSES = Set.of(
            "GPL-3.0", "GPL-3.0-ONLY", "GPL-3.0-OR-LATER",
            "AGPL-3.0", "AGPL-3.0-ONLY", "AGPL-3.0-OR-LATER");

    private ConsoleRecompDeterminismAndReplayOracle() {
    }

    /**
     * Immutable replay determinism probe input.
     *
     * <p>Implemented as a final value class rather than a record so the primitive {@code long[]}
     * frame sequence uses defensive cloning and value-based equality/hashing.
     */
    public static final class ReplayInput {

        private final long @Nullable [] pollFrames;
        private final long maxWallClockSleepDriftMs;
        private final int controllerModeByte;
        private final int activeLowButtonMask;

        /**
         * Creates an immutable replay probe input with a defensive copy of {@code pollFrames}.
         *
         * @param pollFrames strictly increasing sampled poll frame indices, may be {@code null}
         * @param maxWallClockSleepDriftMs maximum observed wall-clock sleep drift in milliseconds (must be {@code 0})
         * @param controllerModeByte reported controller mode byte (must equal {@link #DUALSHOCK2_MODE_ID})
         * @param activeLowButtonMask 16-bit active-low button mask in {@code [0, 0xFFFF]}
         */
        public ReplayInput(
                long @Nullable [] pollFrames,
                long maxWallClockSleepDriftMs,
                int controllerModeByte,
                int activeLowButtonMask) {
            this.pollFrames = pollFrames == null ? null : pollFrames.clone();
            this.maxWallClockSleepDriftMs = maxWallClockSleepDriftMs;
            this.controllerModeByte = controllerModeByte;
            this.activeLowButtonMask = activeLowButtonMask;
        }

        /**
         * Returns a defensive clone of {@code pollFrames}, or {@code null} if absent.
         *
         * @return cloned frame array, or {@code null}
         */
        public long @Nullable [] pollFrames() {
            return pollFrames == null ? null : pollFrames.clone();
        }

        /**
         * Returns the maximum observed wall-clock sleep drift in milliseconds.
         *
         * @return wall-clock sleep drift in milliseconds
         */
        public long maxWallClockSleepDriftMs() {
            return maxWallClockSleepDriftMs;
        }

        /**
         * Returns the reported DualShock 2 controller mode byte.
         *
         * @return controller mode byte
         */
        public int controllerModeByte() {
            return controllerModeByte;
        }

        /**
         * Returns the 16-bit active-low button mask.
         *
         * @return active-low button mask
         */
        public int activeLowButtonMask() {
            return activeLowButtonMask;
        }

        @Override
        public boolean equals(@Nullable Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ReplayInput other)) {
                return false;
            }
            return Arrays.equals(pollFrames, other.pollFrames)
                    && maxWallClockSleepDriftMs == other.maxWallClockSleepDriftMs
                    && controllerModeByte == other.controllerModeByte
                    && activeLowButtonMask == other.activeLowButtonMask;
        }

        @Override
        public int hashCode() {
            int result = Arrays.hashCode(pollFrames);
            result = 31 * result + Long.hashCode(maxWallClockSleepDriftMs);
            result = 31 * result + Integer.hashCode(controllerModeByte);
            result = 31 * result + Integer.hashCode(activeLowButtonMask);
            return result;
        }

        @Override
        public String toString() {
            return "ReplayInput[pollFrames=" + Arrays.toString(pollFrames)
                    + ", maxWallClockSleepDriftMs=" + maxWallClockSleepDriftMs
                    + ", controllerModeByte=" + controllerModeByte
                    + ", activeLowButtonMask=" + activeLowButtonMask + "]";
        }
    }

    /**
     * Soak stability probe input.
     *
     * @param orphanedChildPids count of orphaned child processes after teardown (must be {@code 0})
     * @param strikes accumulated failure strikes compared against {@link #MAX_STRIKES}
     * @param bootClassified {@code true} when boot sequence completed with a known classification
     */
    public record SoakInput(
            int orphanedChildPids,
            int strikes,
            boolean bootClassified) {
    }

    /**
     * Controller profile configuration input.
     *
     * @param profileName controller profile identifier, may be {@code null}
     * @param deadzone configured radial deadzone (must match {@link #RADIAL_DEADZONE})
     * @param positionalMapping {@code true} when mapping uses physical positions rather than printed labels
     * @param player1Port assigned port index for player 1
     * @param player2Port assigned port index for player 2 (must differ from {@code player1Port})
     */
    public record ControllerProfileInput(
            @Nullable String profileName,
            double deadzone,
            boolean positionalMapping,
            int player1Port,
            int player2Port) {
    }

    /**
     * Bring-your-own-disc isolation and licensing input.
     *
     * @param spdxLicense SPDX license identifier, may be {@code null}
     * @param isolationBoundary isolation mechanism name, may be {@code null}
     * @param proprietaryAssetDetected {@code true} when proprietary assets were found inside the repository
     */
    public record ByodInput(
            @Nullable String spdxLicense,
            @Nullable String isolationBoundary,
            boolean proprietaryAssetDetected) {
    }

    /**
     * Immutable verdict returned by {@link #evaluate(ReplayInput, SoakInput, ControllerProfileInput, ByodInput)}.
     *
     * @param passed {@code true} when zero failure codes were recorded
     * @param escalateArchitect {@code true} when soak strikes reached or exceeded {@link #MAX_STRIKES}
     * @param failures unmodifiable list of failure codes
     * @param gatesChecked unmodifiable list of gate identifiers checked
     */
    public record OracleVerdict(
            boolean passed,
            boolean escalateArchitect,
            List<String> failures,
            List<String> gatesChecked) {

        /**
         * Defensively copies {@code failures} and {@code gatesChecked}.
         *
         * @param passed {@code true} when zero failure codes were recorded
         * @param escalateArchitect {@code true} when escalation is required
         * @param failures non-null list of failure codes
         * @param gatesChecked non-null list of gate identifiers
         * @throws NullPointerException if {@code failures} or {@code gatesChecked} (or any element) is {@code null}
         */
        public OracleVerdict {
            failures = List.copyOf(Objects.requireNonNull(failures, "failures"));
            gatesChecked = List.copyOf(Objects.requireNonNull(gatesChecked, "gatesChecked"));
        }
    }

    /**
     * Checks that {@code frames} is non-null, non-empty, and strictly increasing.
     *
     * @param frames sampled poll frame sequence, may be {@code null}
     * @return {@code true} if every element is strictly greater than the previous element
     */
    public static boolean isMonotonicPollFrames(long @Nullable [] frames) {
        if (frames == null || frames.length == 0) {
            return false;
        }
        for (int i = 1; i < frames.length; i++) {
            if (frames[i] <= frames[i - 1]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks whether an active-low button mask fits in an unsigned 16-bit integer.
     *
     * @param mask candidate button mask
     * @return {@code true} when {@code mask} is in {@code [0, 0xFFFF]}
     */
    public static boolean isActiveLowMaskValid(int mask) {
        return mask >= 0 && mask <= 0xFFFF;
    }

    /**
     * Evaluates replay, soak, controller profile, and BYOD inputs against governance gates CSK01..CSK12 and INJ01.
     *
     * <p>Missing ({@code null}) input records and non-finite floating-point values fail closed with explicit codes.
     *
     * @param replay replay probe input, may be {@code null}
     * @param soak soak probe input, may be {@code null}
     * @param controller controller profile input, may be {@code null}
     * @param byod BYOD isolation and licensing input, may be {@code null}
     * @return immutable {@link OracleVerdict}
     */
    public static OracleVerdict evaluate(
            @Nullable ReplayInput replay,
            @Nullable SoakInput soak,
            @Nullable ControllerProfileInput controller,
            @Nullable ByodInput byod) {
        List<String> failures = new ArrayList<>();
        evaluateReplay(replay, failures);
        boolean escalate = evaluateSoak(soak, failures);
        evaluateController(controller, failures);
        evaluateByod(byod, failures);
        return new OracleVerdict(failures.isEmpty(), escalate, failures, REQUIRED_GATES);
    }

    private static void evaluateReplay(@Nullable ReplayInput replay, List<String> failures) {
        if (replay == null) {
            failures.add("replay_input_missing");
            return;
        }
        if (!isMonotonicPollFrames(replay.pollFrames())) {
            failures.add("non_monotonic_poll_frames");
        }
        if (replay.maxWallClockSleepDriftMs() != 0L) {
            failures.add("wall_clock_sleep_drift_nonzero");
        }
        if (replay.controllerModeByte() != DUALSHOCK2_MODE_ID) {
            failures.add("dualshock2_mode_not_0x73");
        }
        if (!isActiveLowMaskValid(replay.activeLowButtonMask())) {
            failures.add("invalid_active_low_button_mask");
        }
    }

    private static boolean evaluateSoak(@Nullable SoakInput soak, List<String> failures) {
        if (soak == null) {
            failures.add("soak_input_missing");
            return false;
        }
        if (soak.orphanedChildPids() != 0) {
            failures.add("orphaned_child_pids_present");
        }
        if (!soak.bootClassified()) {
            failures.add("boot_not_classified");
        }
        if (soak.strikes() < 0) {
            failures.add("invalid_strike_count");
            return false;
        }
        if (soak.strikes() > MAX_STRIKES) {
            failures.add("strikes_exceeded_max");
            return true;
        }
        return soak.strikes() == MAX_STRIKES;
    }

    private static void evaluateController(@Nullable ControllerProfileInput controller, List<String> failures) {
        if (controller == null) {
            failures.add("controller_input_missing");
            return;
        }
        String rawProfile = controller.profileName();
        String normProfile = rawProfile == null
                ? ""
                : rawProfile.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_PROFILES.contains(normProfile)) {
            failures.add("unsupported_controller_profile");
        }
        if (!Double.isFinite(controller.deadzone())
                || Math.abs(controller.deadzone() - RADIAL_DEADZONE) > 1e-6) {
            failures.add("radial_deadzone_mismatch");
        }
        if ("SWITCH_LABELS".equals(normProfile) && controller.positionalMapping()) {
            failures.add("switch_labels_must_not_flag_positional");
        }
        if (controller.player1Port() == controller.player2Port()) {
            failures.add("player_ports_collided");
        }
    }

    private static void evaluateByod(@Nullable ByodInput byod, List<String> failures) {
        if (byod == null) {
            failures.add("byod_input_missing");
            return;
        }
        if (byod.proprietaryAssetDetected()) {
            failures.add("proprietary_asset_detected");
        }
        String rawSpdx = byod.spdxLicense();
        String spdx = rawSpdx == null ? "" : rawSpdx.trim().toUpperCase(Locale.ROOT);
        String rawBoundary = byod.isolationBoundary();
        String boundary = rawBoundary == null
                ? ""
                : rawBoundary.trim().toLowerCase(Locale.ROOT);
        if (COPYLEFT_LICENSES.contains(spdx) && !"external_process_or_stream".equals(boundary)) {
            failures.add("copyleft_not_process_isolated");
        }
    }
}
