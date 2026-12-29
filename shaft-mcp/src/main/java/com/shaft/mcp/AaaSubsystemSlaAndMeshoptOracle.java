package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Clean-room AAA Subsystem SLA and Meshopt GLB 2.0 Oracle (pure JDK 17, +0 deps).
 */
public final class AaaSubsystemSlaAndMeshoptOracle {
    /** Little-endian GLB 2.0 magic value ({@code "glTF"}). */
    public static final int GLB_MAGIC_LE = 0x46546C67;
    /** Required binary glTF container version. */
    public static final int GLB_VERSION_2 = 2;
    /** Maximum allowed quadric mesh simplification error. */
    public static final double MAX_SIMPLIFY_ERROR = 0.001d;
    /** Maximum allowed FIFO vertex cache miss ratio (ACMR). */
    public static final double MAX_FIFO_ACMR = 1.25d;
    /** Maximum allowed FIFO average transform vertex ratio (ATVR). */
    public static final double MAX_FIFO_ATVR = 2.0d;
    /** Maximum allowed p99 Jolt fixed-step duration in milliseconds at 60 Hz. */
    public static final double MAX_JOLT_STEP_P99_MS = 4.0d;
    /** Maximum allowed concurrent Recast {@code dtCrowd} agents. */
    public static final int MAX_RECAST_CROWD_AGENTS = 25;
    /** Maximum allowed Recast crowd simulation step duration in milliseconds. */
    public static final double MAX_RECAST_STEP_MS = 0.5d;
    /** Maximum allowed corridor polygon count before waypoint chaining is required. */
    public static final int MAX_RECAST_CORRIDOR_POLYS = 256;
    /** Maximum allowed FastNoise2 cross-ISA {@code L_inf} numerical drift. */
    public static final double MAX_FASTNOISE_LINF_DRIFT = 1e-5d;

    private AaaSubsystemSlaAndMeshoptOracle() {
    }

    /**
     * Validates a GLB 2.0 header, {@code EXT_meshopt_compression} version lock ({@code v0}),
     * and the {@code fbx2ozz} proprietary-converter firewall.
     *
     * @param glbBytes raw GLB header bytes (at least 12 bytes required)
     * @param extMeshoptVersion {@code EXT_meshopt_compression} version number
     * @param animationConverter animation converter identifier (optional)
     * @return immutable list of validation error codes, empty when compliant
     */
    public static List<String> verifyGlbMeshoptV0AndProvenance(
            byte @Nullable [] glbBytes, int extMeshoptVersion, @Nullable String animationConverter) {
        List<String> errors = new ArrayList<>();
        if (glbBytes == null || glbBytes.length < 12) {
            errors.add("glb_truncated_header");
        } else {
            ByteBuffer bb = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN);
            int magic = bb.getInt(0);
            int version = bb.getInt(4);
            if (magic != GLB_MAGIC_LE) {
                errors.add("glb_invalid_magic");
            }
            if (version != GLB_VERSION_2) {
                errors.add("glb_version_must_be_2");
            }
        }
        if (extMeshoptVersion != 0) {
            errors.add("ext_meshopt_compression_must_be_v0");
        }
        if (animationConverter != null
                && animationConverter.trim().toLowerCase(Locale.ROOT).contains("fbx2ozz")) {
            errors.add("firewalled_proprietary_fbx2ozz");
        }
        return Collections.unmodifiableList(errors);
    }

    /**
     * Validates meshoptimizer LOD simplification error and FIFO cache metrics.
     *
     * @param simplifyError quadric simplification error
     * @param fifoAcmr average cache miss ratio
     * @param fifoAtvr average transform vertex ratio
     * @return immutable list of validation error codes, empty when within budgets
     */
    public static List<String> verifyMeshoptLodBudgets(
            double simplifyError, double fifoAcmr, double fifoAtvr) {
        List<String> errors = new ArrayList<>();
        if (!Double.isFinite(simplifyError) || simplifyError > MAX_SIMPLIFY_ERROR) {
            errors.add("simplify_error_exceeds_0_001");
        }
        if (!Double.isFinite(fifoAcmr) || fifoAcmr > MAX_FIFO_ACMR) {
            errors.add("fifo_acmr_exceeds_1_25");
        }
        if (!Double.isFinite(fifoAtvr) || fifoAtvr > MAX_FIFO_ATVR) {
            errors.add("fifo_atvr_exceeds_2_0");
        }
        return Collections.unmodifiableList(errors);
    }

    /**
     * Validates Jolt physics step timing, {@code StateRecorder} replay hash parity,
     * and upstream hazard flags ({@code #2307}, {@code #2170}).
     *
     * @param stepP99Ms measured p99 simulation step time in milliseconds
     * @param liveStateHash digest of the live simulation state
     * @param rollbackStateHash digest of the replayed rollback state
     * @param boxSphereEpaHazard whether the {@code #2307} box-sphere EPA hazard is present
     * @param triangleEdgeSeamHazard whether the {@code #2170} triangle-edge seam hazard is present
     * @return immutable list of validation error codes, empty when compliant
     */
    public static List<String> verifyJoltStepAndReplayParity(
            double stepP99Ms,
            @Nullable String liveStateHash,
            @Nullable String rollbackStateHash,
            boolean boxSphereEpaHazard,
            boolean triangleEdgeSeamHazard) {
        List<String> errors = new ArrayList<>();
        if (!Double.isFinite(stepP99Ms) || stepP99Ms > MAX_JOLT_STEP_P99_MS) {
            errors.add("jolt_step_p99_exceeds_4ms");
        }
        if (liveStateHash == null || rollbackStateHash == null
                || !MessageDigest.isEqual(
                        liveStateHash.getBytes(StandardCharsets.UTF_8),
                        rollbackStateHash.getBytes(StandardCharsets.UTF_8))) {
            errors.add("jolt_state_recorder_hash_mismatch");
        }
        if (boxSphereEpaHazard) {
            errors.add("jolt_issue_2307_box_sphere_epa_hazard");
        }
        if (triangleEdgeSeamHazard) {
            errors.add("jolt_issue_2170_triangle_edge_seam_hazard");
        }
        return Collections.unmodifiableList(errors);
    }

    /**
     * Validates Recast crowd budgets, corridor polygon chaining bounds, and FastNoise2 drift.
     *
     * @param activeCrowdAgents number of active {@code dtCrowd} agents
     * @param crowdStepMs crowd simulation step duration in milliseconds
     * @param corridorPolys polygon count in the active navigation corridor
     * @param fastNoiseLinfDrift measured cross-ISA {@code L_inf} drift
     * @return immutable list of validation error codes, empty when within budgets
     */
    public static List<String> verifyRecastAndFastNoiseSla(
            int activeCrowdAgents,
            double crowdStepMs,
            int corridorPolys,
            double fastNoiseLinfDrift) {
        List<String> errors = new ArrayList<>();
        if (activeCrowdAgents > MAX_RECAST_CROWD_AGENTS
                || !Double.isFinite(crowdStepMs) || crowdStepMs > MAX_RECAST_STEP_MS) {
            errors.add("recast_crowd_budget_exceeded");
        }
        if (corridorPolys > MAX_RECAST_CORRIDOR_POLYS) {
            errors.add("recast_corridor_requires_waypoint_chaining");
        }
        if (!Double.isFinite(fastNoiseLinfDrift) || fastNoiseLinfDrift > MAX_FASTNOISE_LINF_DRIFT) {
            errors.add("fastnoise2_cross_isa_drift_exceeded");
        }
        return Collections.unmodifiableList(errors);
    }

    /**
     * Builds a minimal 12-byte little-endian GLB 2.0 header clamped to at least 12 bytes.
     *
     * @param totalLength total GLB payload byte length
     * @return 12-byte GLB 2.0 header
     */
    public static byte[] buildMinimalGlbHeader(int totalLength) {
        ByteBuffer bb = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(GLB_MAGIC_LE);
        bb.putInt(GLB_VERSION_2);
        bb.putInt(Math.max(12, totalLength));
        return bb.array();
    }

    /**
     * Returns a deterministic UTF-8 byte-length tag for placeholder digest wiring.
     *
     * @param input input text (nullable)
     * @return length tag formatted as {@code utf8-len:<bytes>}
     */
    public static String sha256PlaceholderTag(@Nullable String input) {
        byte[] bytes = (input == null ? "" : input).getBytes(StandardCharsets.UTF_8);
        return "utf8-len:" + bytes.length;
    }
}
