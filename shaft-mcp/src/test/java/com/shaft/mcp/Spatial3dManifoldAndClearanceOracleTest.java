package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class Spatial3dManifoldAndClearanceOracleTest {

    private static byte[] buildGlb(String json) {
        byte[] jRaw = json.getBytes(StandardCharsets.UTF_8);
        int jPad = (4 - (jRaw.length % 4)) % 4;
        int jLen = jRaw.length + jPad;
        int bLen = 4;
        int total = 12 + 8 + jLen + 8 + bLen;
        ByteBuffer buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(Spatial3dManifoldAndClearanceOracle.GLB_MAGIC);
        buf.putInt(2);
        buf.putInt(total);
        buf.putInt(jLen);
        buf.putInt(Spatial3dManifoldAndClearanceOracle.CHUNK_JSON);
        buf.put(jRaw);
        for (int i = 0; i < jPad; i++) {
            buf.put((byte) ' ');
        }
        buf.putInt(bLen);
        buf.putInt(Spatial3dManifoldAndClearanceOracle.CHUNK_BIN);
        buf.putInt(0);
        return buf.array();
    }

    @Test
    public void verifyBinaryGlbV2TaintAndExternalUriFence() {
        byte[] clean = buildGlb("{\"asset\":{\"version\":\"2.0\",\"extras\":{\"boolean_approximate\":false}}}");
        var ok = Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(clean, true);
        assertTrue(ok.valid());
        assertEquals(4, ok.binChunkBytes());

        byte[] tainted = buildGlb("{\"asset\":{\"version\":\"2.0\",\"extras\":{\"boolean_approximate\":true}}}");
        assertFalse(Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(tainted, true).valid());

        byte[] ssrf = buildGlb("{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"uri\":\"http://127.0.0.1/x.bin\"}]}");
        assertFalse(Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(ssrf, true).valid());
    }

    @Test
    public void verifyWatertightBoxMassAndTippingStability() {
        double[][] verts = {
                {-1, -1, 0}, {1, -1, 0}, {1, 1, 0}, {-1, 1, 0},
                {-1, -1, 2}, {1, -1, 2}, {1, 1, 2}, {-1, 1, 2}
        };
        int[][] faces = {
                {0, 2, 1}, {0, 3, 2},
                {4, 5, 6}, {4, 6, 7},
                {0, 1, 5}, {0, 5, 4},
                {1, 2, 6}, {1, 6, 5},
                {2, 3, 7}, {2, 7, 6},
                {3, 0, 4}, {3, 4, 7}
        };
        var rep = Spatial3dManifoldAndClearanceOracle.auditMeshTopologyAndMass(verts, faces);
        assertTrue(rep.watertight());
        assertEquals(0, rep.nonManifoldEdges());
        assertEquals(2, rep.eulerCharacteristic());
        assertEquals(8.0, rep.volume(), 1e-6);
        assertEquals(1.0, rep.centerOfMass()[2], 1e-6);

        var tipOk = Spatial3dManifoldAndClearanceOracle.evaluateTippingStability(verts, rep.centerOfMass(), 1e-6, 0.25);
        assertTrue(tipOk.stable());
        assertEquals(1.0, tipOk.supportMargin(), 1e-6);

        var tipFail = Spatial3dManifoldAndClearanceOracle.evaluateTippingStability(verts, new double[]{1.8, 0.0, 1.0}, 1e-6, 0.05);
        assertFalse(tipFail.stable());
    }

    @Test
    public void verifyContactGraphAndRestingOnAssertions() {
        var base = new Spatial3dManifoldAndClearanceOracle.Aabb3d(-2, -2, 0, 2, 2, 1);
        var resting = new Spatial3dManifoldAndClearanceOracle.Aabb3d(-1, -1, 1, 1, 1, 3);
        var near = new Spatial3dManifoldAndClearanceOracle.Aabb3d(-1, -1, 1.08, 1, 1, 3);
        var intersect = new Spatial3dManifoldAndClearanceOracle.Aabb3d(-1, -1, 0.5, 1, 1, 2.5);

        assertTrue(Spatial3dManifoldAndClearanceOracle.assertRestingOn(resting, base, 1e-4));
        assertEquals(Spatial3dManifoldAndClearanceOracle.ContactRelation.CONTACT,
                Spatial3dManifoldAndClearanceOracle.classifyContact(base, resting, 1e-4, 0.2));
        assertEquals(Spatial3dManifoldAndClearanceOracle.ContactRelation.NEAR_GAP,
                Spatial3dManifoldAndClearanceOracle.classifyContact(base, near, 1e-4, 0.2));
        assertEquals(Spatial3dManifoldAndClearanceOracle.ContactRelation.INTERSECTING,
                Spatial3dManifoldAndClearanceOracle.classifyContact(base, intersect, 1e-4, 0.2));

        var disjoint = new Spatial3dManifoldAndClearanceOracle.Aabb3d(-1, -1, 5, 1, 1, 7);
        assertEquals(Spatial3dManifoldAndClearanceOracle.ContactRelation.DISJOINT,
                Spatial3dManifoldAndClearanceOracle.classifyContact(base, disjoint, 1e-4, 0.2));
        assertEquals(4.0, Spatial3dManifoldAndClearanceOracle.computeClearance(base, disjoint), 1e-6);
        assertFalse(Spatial3dManifoldAndClearanceOracle.assertRestingOn(disjoint, base, 1e-4));

        assertEquals(0.0, base.center('x'), 1e-6);
        assertEquals(0.0, base.center('y'), 1e-6);
        assertEquals(0.5, base.center('z'), 1e-6);
        assertThrows(IllegalArgumentException.class, () -> base.center('w'));
        assertThrows(IllegalArgumentException.class,
                () -> new Spatial3dManifoldAndClearanceOracle.Aabb3d(2, 0, 0, 1, 1, 1));
    }

    @Test
    public void verifyGlbErrorPathsAndMalformedMeshAndTippingEdgeCases() {
        assertEquals("GLB_TRUNCATED",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(new byte[10], true).diagnostic());

        byte[] badHeader = new byte[20];
        assertEquals("GLB_HEADER_MISMATCH",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(badHeader, true).diagnostic());

        ByteBuffer badJsonChunk = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        badJsonChunk.putInt(Spatial3dManifoldAndClearanceOracle.GLB_MAGIC);
        badJsonChunk.putInt(2);
        badJsonChunk.putInt(24);
        badJsonChunk.putInt(Integer.MAX_VALUE);
        badJsonChunk.putInt(Spatial3dManifoldAndClearanceOracle.CHUNK_JSON);
        assertEquals("GLB_JSON_CHUNK_INVALID",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(badJsonChunk.array(), true).diagnostic());

        byte[] badVer = buildGlb("{\"asset\":{\"version\":\"1.0\"}}");
        assertEquals("GLTF_VERSION_NOT_2_0",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(badVer, true).diagnostic());

        byte[] gpl = buildGlb("{\"asset\":{\"version\":\"2.0\",\"license\":\"GPL-3.0\"}}");
        assertEquals("GLTF_SPDX_FORBIDDEN",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(gpl, true).diagnostic());

        byte[] upperSsrf = buildGlb("{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"uri\":\"HTTPS://evil/x.bin\"}]}");
        assertEquals("GLTF_EXTERNAL_URI_FORBIDDEN",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(upperSsrf, true).diagnostic());

        byte[] relTraversal = buildGlb("{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"uri\":\"a\\\\..\\\\b\"}]}");
        assertEquals("GLTF_EXTERNAL_URI_FORBIDDEN",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(relTraversal, true).diagnostic());

        byte[] shortJson = ByteBuffer.allocate(24 + 4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(Spatial3dManifoldAndClearanceOracle.GLB_MAGIC)
                .putInt(2).putInt(28).putInt(4).putInt(Spatial3dManifoldAndClearanceOracle.CHUNK_JSON)
                .put("{}".getBytes(StandardCharsets.UTF_8)).put((byte) ' ').put((byte) ' ')
                .putInt(0).array();
        assertEquals("GLTF_VERSION_NOT_2_0",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(shortJson, true).diagnostic());

        String jStr = "{\"asset\":{\"version\":\"2.0\"}}";
        byte[] jBytes = jStr.getBytes(StandardCharsets.UTF_8);
        int jPad = (4 - (jBytes.length % 4)) % 4;
        int jLen = jBytes.length + jPad;
        int truncTotal = 12 + 8 + jLen + 4;
        ByteBuffer truncBuf = ByteBuffer.allocate(truncTotal).order(ByteOrder.LITTLE_ENDIAN);
        truncBuf.putInt(Spatial3dManifoldAndClearanceOracle.GLB_MAGIC).putInt(2).putInt(truncTotal);
        truncBuf.putInt(jLen).putInt(Spatial3dManifoldAndClearanceOracle.CHUNK_JSON).put(jBytes);
        for (int i = 0; i < jPad; i++) {
            truncBuf.put((byte) ' ');
        }
        truncBuf.putInt(0);
        assertEquals("GLB_TRAILING_CHUNK_TRUNCATED",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(truncBuf.array(), true).diagnostic());

        int ovfTotal = 12 + 8 + jLen + 8;
        ByteBuffer ovfBuf = ByteBuffer.allocate(ovfTotal).order(ByteOrder.LITTLE_ENDIAN);
        ovfBuf.putInt(Spatial3dManifoldAndClearanceOracle.GLB_MAGIC).putInt(2).putInt(ovfTotal);
        ovfBuf.putInt(jLen).putInt(Spatial3dManifoldAndClearanceOracle.CHUNK_JSON).put(jBytes);
        for (int i = 0; i < jPad; i++) {
            ovfBuf.put((byte) ' ');
        }
        ovfBuf.putInt(Integer.MAX_VALUE).putInt(Spatial3dManifoldAndClearanceOracle.CHUNK_BIN);
        assertEquals("GLB_CHUNK_OVERFLOW",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(ovfBuf.array(), true).diagnostic());

        byte[] taintedAllowed = buildGlb("{\"asset\":{\"version\":\"2.0\",\"extras\":{\"boolean_approximate\":true}}}");
        assertTrue(Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(taintedAllowed, false).valid());

        double[][] verts = {{0, 0, 0}, {1, 0, 0}, {0, 1, 0}};
        var badIdx = Spatial3dManifoldAndClearanceOracle.auditMeshTopologyAndMass(verts, new int[][]{{0, 1, 9}});
        assertFalse(badIdx.watertight());
        var mut = badIdx.centerOfMass();
        mut[0] = 999.0;
        assertEquals(0.0, badIdx.centerOfMass()[0], 1e-9);

        var openTri = Spatial3dManifoldAndClearanceOracle.auditMeshTopologyAndMass(verts, new int[][]{{0, 1, 2}});
        assertFalse(openTri.watertight());
        assertEquals(3, openTri.nonManifoldEdges());

        var nullVert = Spatial3dManifoldAndClearanceOracle.auditMeshTopologyAndMass(
                new double[][]{{0, 0, 0}, null, {0, 1, 0}}, new int[][]{{0, 1, 2}});
        assertFalse(nullVert.watertight());

        assertFalse(Spatial3dManifoldAndClearanceOracle.evaluateTippingStability(new double[0][], new double[]{0, 0}, 1e-6, 0.1).stable());
        assertFalse(Spatial3dManifoldAndClearanceOracle.evaluateTippingStability(
                new double[][]{{0, 0, 0}, {1, 0, 0}}, new double[]{0, 0, 0}, 1e-6, 0.1).stable());
        assertFalse(Spatial3dManifoldAndClearanceOracle.evaluateTippingStability(
                new double[][]{{0, 0, 0}, {1, 0, 0}, {2, 0, 0}}, new double[]{0.5, 0}, 1e-6, 0.1).stable());
        assertFalse(Spatial3dManifoldAndClearanceOracle.evaluateTippingStability(
                new double[][]{{0, 0, 0}, {1, 0, 0}, {0, 1, 0}}, new double[]{0.2}, 1e-6, 0.1).stable());
        assertEquals(0.0, new Spatial3dManifoldAndClearanceOracle.ManifoldReport(false, 0, 0, 0.0, new double[]{0.0, 0.0, 0.0}).centerOfMass()[0], 1e-9);
        var mr1 = new Spatial3dManifoldAndClearanceOracle.ManifoldReport(true, 0, 2, 8.0, new double[]{0.0, 0.0, 1.0});
        var mr2 = new Spatial3dManifoldAndClearanceOracle.ManifoldReport(true, 0, 2, 8.0, new double[]{0.0, 0.0, 1.0});
        assertEquals(mr1, mr2);
        assertEquals(mr1.hashCode(), mr2.hashCode());
        assertTrue(mr1.toString().contains("1.0"));

        byte[] escapedUri = buildGlb("{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"uri\":\"http:\\/\\/127.0.0.1/x.bin\"}]}");
        assertEquals("GLTF_EXTERNAL_URI_FORBIDDEN",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(escapedUri, true).diagnostic());
        byte[] relBinUri = buildGlb("{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"uri\":\"other.bin\"}]}");
        assertEquals("GLTF_EXTERNAL_URI_FORBIDDEN",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(relBinUri, true).diagnostic());
        byte[] dataUri = buildGlb("{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"uri\":\"data:application/octet-stream;base64,AAAA\"}]}");
        assertTrue(Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(dataUri, true).valid());
        byte[] escTaint = buildGlb("{\"asset\":{\"version\":\"2.0\",\"extras\":{\"\\u0062oolean_approximate\":true}}}");
        assertEquals("GLTF_APPROXIMATE_TAINT_REJECTED",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(escTaint, true).diagnostic());
        byte[] gplSpace = buildGlb("{\"asset\":{\"version\":\"2.0\",\"copyright\":\"GPL 3.0\"}}");
        assertEquals("GLTF_SPDX_FORBIDDEN",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(gplSpace, true).diagnostic());
        byte[] fakeVer = buildGlb("{\"asset\":{\"version\":\"1.0\"},\"meta\":{\"version\":\"2.0\"}}");
        assertEquals("GLTF_VERSION_NOT_2_0",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(fakeVer, true).diagnostic());
        byte[] dupKey = buildGlb("{\"asset\":{\"version\":\"2.0\"},\"asset\":{\"version\":\"1.0\"}}");
        assertEquals("GLB_JSON_CHUNK_INVALID",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(dupKey, true).diagnostic());
        byte[] badJson = buildGlb("{invalid");
        assertEquals("GLB_JSON_CHUNK_INVALID",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(badJson, true).diagnostic());
        byte[] arrRoot = buildGlb("[\"2.0\"]");
        assertEquals("GLB_JSON_CHUNK_INVALID",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(arrRoot, true).diagnostic());
        byte[] extraFields = buildGlb("{\"asset\":{\"version\":\"2.0\"},\"extras\":{\"flag\":false,\"n\":null,\"arr\":[1.5e0,\"ok\\n\\t\\r\\b\\f\\\"\\\\\"]}}");
        assertTrue(Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(extraFields, true).valid());

        assertThrows(IllegalArgumentException.class,
                () -> new Spatial3dManifoldAndClearanceOracle.Aabb3d(Double.NaN, 0, 0, 1, 1, 1));
        assertFalse(Spatial3dManifoldAndClearanceOracle.auditMeshTopologyAndMass(
                new double[][]{{Double.NaN, 0, 0}, {1, 0, 0}, {0, 1, 0}}, new int[][]{{0, 1, 2}}).watertight());
        assertFalse(Spatial3dManifoldAndClearanceOracle.evaluateTippingStability(
                new double[][]{{0, 0, 0}, {1, 0, 0}, {0, 1, 0}}, new double[]{Double.NaN, 0}, 1e-6, 0.1).stable());
        assertFalse(Spatial3dManifoldAndClearanceOracle.evaluateTippingStability(
                new double[][]{{0, 0, 0}, {1, 0, 0}, null}, new double[]{0.2, 0.2}, 1e-6, 0.1).stable());
        assertThrows(IllegalArgumentException.class,
                () -> Spatial3dManifoldAndClearanceOracle.classifyContact(
                        new Spatial3dManifoldAndClearanceOracle.Aabb3d(0, 0, 0, 1, 1, 1),
                        new Spatial3dManifoldAndClearanceOracle.Aabb3d(0, 0, 0, 1, 1, 1), -0.1, 0.2));
        assertThrows(IllegalArgumentException.class,
                () -> Spatial3dManifoldAndClearanceOracle.assertRestingOn(
                        new Spatial3dManifoldAndClearanceOracle.Aabb3d(0, 0, 0, 1, 1, 1),
                        new Spatial3dManifoldAndClearanceOracle.Aabb3d(0, 0, 0, 1, 1, 1), -0.1));
        assertEquals("GLTF_SPDX_FORBIDDEN",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(
                        buildGlb("{\"asset\":{\"version\":\"2.0\",\"license\":\"GPL-v3\"}}"), true).diagnostic());
        assertEquals("GLB_JSON_CHUNK_INVALID",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(
                        buildGlb("{\"asset\":{\"version\":\"2.0\",\"note\":\"\\u+041\"}}"), true).diagnostic());
        String deep = "{\"asset\":{\"version\":\"2.0\"},\"d\":" + "[".repeat(70) + "]".repeat(70) + "}";
        assertEquals("GLB_JSON_CHUNK_INVALID",
                Spatial3dManifoldAndClearanceOracle.inspectBinaryGlbV2(buildGlb(deep), true).diagnostic());
        assertFalse(Spatial3dManifoldAndClearanceOracle.auditMeshTopologyAndMass(verts, new int[][]{{0, 0, 1}}).watertight());
        assertFalse(Spatial3dManifoldAndClearanceOracle.auditMeshTopologyAndMass(verts, new int[][]{{0, 1}}).watertight());
        assertFalse(Spatial3dManifoldAndClearanceOracle.auditMeshTopologyAndMass(verts, new int[][]{{0, 1, -1}}).watertight());
        assertFalse(Spatial3dManifoldAndClearanceOracle.auditMeshTopologyAndMass(
                new double[][]{{0, 0, 0}, {1, 0}, {0, 1, 0}}, new int[][]{{0, 1, 2}}).watertight());

        var base = new Spatial3dManifoldAndClearanceOracle.Aabb3d(0, 0, 0, 1, 1, 1);
        var beside = new Spatial3dManifoldAndClearanceOracle.Aabb3d(3, 0, 1, 4, 1, 2);
        assertFalse(Spatial3dManifoldAndClearanceOracle.assertRestingOn(beside, base, 1e-4));
        assertThrows(IllegalArgumentException.class,
                () -> new Spatial3dManifoldAndClearanceOracle.Aabb3d(0, 2, 0, 1, 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new Spatial3dManifoldAndClearanceOracle.Aabb3d(0, 0, 2, 1, 1, 1));
    }
}
