package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;

class AaaSubsystemSlaAndMeshoptOracleTest {

    @Test
    void verifiesGlbMagicVersionAndFbx2OzzFirewall() {
        byte[] goodGlb = AaaSubsystemSlaAndMeshoptOracle.buildMinimalGlbHeader(24);
        assertTrue(AaaSubsystemSlaAndMeshoptOracle
                .verifyGlbMeshoptV0AndProvenance(goodGlb, 0, "gltf2ozz").isEmpty());
        assertTrue(AaaSubsystemSlaAndMeshoptOracle
                .verifyGlbMeshoptV0AndProvenance(goodGlb, 0, null).isEmpty());

        byte[] clampedGlb = AaaSubsystemSlaAndMeshoptOracle.buildMinimalGlbHeader(4);
        assertEquals(12, ByteBuffer.wrap(clampedGlb).order(ByteOrder.LITTLE_ENDIAN).getInt(8));

        List<String> nullBad = AaaSubsystemSlaAndMeshoptOracle
                .verifyGlbMeshoptV0AndProvenance(null, 0, "gltf2ozz");
        assertEquals(List.of("glb_truncated_header"), nullBad);

        List<String> bad = AaaSubsystemSlaAndMeshoptOracle
                .verifyGlbMeshoptV0AndProvenance(new byte[]{1, 2, 3}, 1, "  FBX2OZZ ");
        assertTrue(bad.contains("glb_truncated_header"));
        assertTrue(bad.contains("ext_meshopt_compression_must_be_v0"));
        assertTrue(bad.contains("firewalled_proprietary_fbx2ozz"));

        byte[] badHeader = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x12345678)
                .putInt(1)
                .putInt(12)
                .array();
        List<String> badMagicVersion = AaaSubsystemSlaAndMeshoptOracle
                .verifyGlbMeshoptV0AndProvenance(badHeader, 0, "gltf2ozz");
        assertEquals(List.of("glb_invalid_magic", "glb_version_must_be_2"), badMagicVersion);
    }

    @Test
    void verifiesMeshoptAndJoltAndRecastOracles() {
        assertTrue(AaaSubsystemSlaAndMeshoptOracle
                .verifyMeshoptLodBudgets(0.0008, 1.19, 1.42).isEmpty());
        assertEquals(3, AaaSubsystemSlaAndMeshoptOracle
                .verifyMeshoptLodBudgets(0.005, 1.5, 2.5).size());
        assertEquals(3, AaaSubsystemSlaAndMeshoptOracle
                .verifyMeshoptLodBudgets(Double.NaN, Double.POSITIVE_INFINITY, Double.NaN).size());

        assertTrue(AaaSubsystemSlaAndMeshoptOracle
                .verifyJoltStepAndReplayParity(3.2, "abc", "abc", false, false).isEmpty());
        assertEquals(4, AaaSubsystemSlaAndMeshoptOracle
                .verifyJoltStepAndReplayParity(5.1, "abc", "def", true, true).size());
        assertEquals(2, AaaSubsystemSlaAndMeshoptOracle
                .verifyJoltStepAndReplayParity(Double.NaN, null, "def", false, false).size());
        assertEquals(1, AaaSubsystemSlaAndMeshoptOracle
                .verifyJoltStepAndReplayParity(1.0, "abc", null, false, false).size());

        assertTrue(AaaSubsystemSlaAndMeshoptOracle
                .verifyRecastAndFastNoiseSla(20, 0.4, 128, 1e-6).isEmpty());
        assertEquals(
                List.of("recast_crowd_budget_exceeded",
                        "recast_corridor_requires_waypoint_chaining",
                        "fastnoise2_cross_isa_drift_exceeded"),
                AaaSubsystemSlaAndMeshoptOracle.verifyRecastAndFastNoiseSla(40, 0.9, 300, 1e-3));
        assertEquals(
                List.of("recast_crowd_budget_exceeded", "fastnoise2_cross_isa_drift_exceeded"),
                AaaSubsystemSlaAndMeshoptOracle.verifyRecastAndFastNoiseSla(10, Double.NaN, 128, Double.NaN));
        assertEquals(
                List.of("recast_crowd_budget_exceeded"),
                AaaSubsystemSlaAndMeshoptOracle.verifyRecastAndFastNoiseSla(10, 0.8, 128, 1e-6));

        assertEquals("utf8-len:0", AaaSubsystemSlaAndMeshoptOracle.sha256PlaceholderTag(null));
        assertEquals("utf8-len:5", AaaSubsystemSlaAndMeshoptOracle.sha256PlaceholderTag("hello"));
    }
}
