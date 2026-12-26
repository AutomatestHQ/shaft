package com.shaft.mcp;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 spatial 3D QA oracle (+0 Maven dependencies):
 * - Little-endian binary GLB 2.0 (0x46546C67) header, JSON chunk, taint, SPDX &amp; external-URI verifier.
 * - Directed half-edge watertightness (WT), non-manifold edge count (NM), and Euler (V - E + F) oracle.
 * - Signed-tetrahedron volume, Center of Mass (CoM), and 2D convex-hull support-polygon tipping margin.
 * - Pairwise AABB relational assertions (on, align, clearance) and contact-graph classification.
 */
public final class Spatial3dManifoldAndClearanceOracle {

    public static final int GLB_MAGIC = 0x46546C67;
    public static final int GLB_VERSION_2 = 2;
    public static final int CHUNK_JSON = 0x4E4F534A;
    public static final int CHUNK_BIN = 0x004E4942;

    public enum ContactRelation {
        INTERSECTING,
        CONTACT,
        NEAR_GAP,
        DISJOINT
    }

    public record GlbInspectionResult(boolean valid, int byteLength, int binChunkBytes, String diagnostic) {}

    @SuppressWarnings("ArrayRecordComponent")
    public record ManifoldReport(boolean watertight, int nonManifoldEdges, int eulerCharacteristic,
                                 double volume, double[] centerOfMass) {
        public ManifoldReport {
            centerOfMass = centerOfMass == null ? new double[]{0.0, 0.0, 0.0} : centerOfMass.clone();
        }

        @Override
        public double[] centerOfMass() {
            return centerOfMass.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ManifoldReport m
                    && watertight == m.watertight
                    && nonManifoldEdges == m.nonManifoldEdges
                    && eulerCharacteristic == m.eulerCharacteristic
                    && Double.compare(volume, m.volume) == 0
                    && Arrays.equals(centerOfMass, m.centerOfMass);
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(watertight, nonManifoldEdges, eulerCharacteristic, volume);
            return 31 * h + Arrays.hashCode(centerOfMass);
        }

        @Override
        public String toString() {
            return "ManifoldReport[watertight=" + watertight
                    + ", nonManifoldEdges=" + nonManifoldEdges
                    + ", eulerCharacteristic=" + eulerCharacteristic
                    + ", volume=" + volume
                    + ", centerOfMass=" + Arrays.toString(centerOfMass) + "]";
        }
    }

    public record TippingReport(boolean stable, double supportMargin) {}

    public record Aabb3d(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        public Aabb3d {
            if (!isValidSpan(minX, maxX) || !isValidSpan(minY, maxY) || !isValidSpan(minZ, maxZ)) {
                throw new IllegalArgumentException("Invalid AABB bounds");
            }
        }

        private static boolean isValidSpan(double lo, double hi) {
            return Double.isFinite(lo) && Double.isFinite(hi) && lo <= hi;
        }

        /** Returns the midpoint coordinate along axis {@code x}, {@code y}, or {@code z}. */
        public double center(char axis) {
            return switch (Character.toLowerCase(axis)) {
                case 'x' -> midpoint(minX, maxX);
                case 'y' -> midpoint(minY, maxY);
                case 'z' -> midpoint(minZ, maxZ);
                default -> throw new IllegalArgumentException("Unsupported axis: " + axis);
            };
        }

        private static double midpoint(double lo, double hi) {
            double span = hi - lo;
            return Double.isFinite(span) ? lo + 0.5 * span : 0.5 * lo + 0.5 * hi;
        }
    }

    private Spatial3dManifoldAndClearanceOracle() {}

    private static final List<String> FORBIDDEN_SPDX_MARKERS = List.of(
            "GPL 3", "GPL 2", "GPL3", "GPL2", "GPL V3", "GPL V2",
            "GPL.3", "GPL.2", "GPLV3", "GPLV2", "AGPL", "LGPL", "BLENDER DERIVATIVE"
    );

    /** Inspects a binary GLB 2.0 container for header, JSON policy, taint, SPDX, and URI safety. */
    public static GlbInspectionResult inspectBinaryGlbV2(byte[] glbBytes, boolean rejectApproximateTaint) {
        Objects.requireNonNull(glbBytes, "glbBytes");
        if (glbBytes.length < 20) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLB_TRUNCATED");
        }
        ByteBuffer buf = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN);
        if (!hasValidGlbHeader(buf, glbBytes.length)) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLB_HEADER_MISMATCH");
        }
        int jsonLen = buf.getInt();
        int jsonType = buf.getInt();
        if (!isValidJsonChunkHeader(jsonType, jsonLen, glbBytes.length)) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLB_JSON_CHUNK_INVALID");
        }
        Map<?, ?> root = parseGlbJsonRoot(glbBytes, jsonLen);
        if (root == null) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLB_JSON_CHUNK_INVALID");
        }
        String policyError = validateGlbRootPolicy(root, rejectApproximateTaint);
        if (policyError != null) {
            return new GlbInspectionResult(false, glbBytes.length, 0, policyError);
        }
        return scanTrailingChunks(buf, glbBytes.length, 20 + jsonLen);
    }

    private static boolean hasValidGlbHeader(ByteBuffer buf, int length) {
        return buf.getInt() == GLB_MAGIC && buf.getInt() == GLB_VERSION_2 && buf.getInt() == length;
    }

    private static boolean isValidJsonChunkHeader(int jsonType, int jsonLen, int totalLen) {
        return jsonType == CHUNK_JSON && jsonLen > 0 && (jsonLen & 3) == 0 && jsonLen <= totalLen - 20;
    }

    private static @Nullable Map<?, ?> parseGlbJsonRoot(byte[] glbBytes, int jsonLen) {
        String jsonText = new String(glbBytes, 20, jsonLen, StandardCharsets.UTF_8);
        try {
            Object parsed = new MiniJsonParser(jsonText).parseValueAndEof();
            return parsed instanceof Map<?, ?> map ? map : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static @Nullable String validateGlbRootPolicy(Map<?, ?> root, boolean rejectApproximateTaint) {
        Object assetObj = root.get("asset");
        if (!(assetObj instanceof Map<?, ?> asset) || !"2.0".equals(asset.get("version"))) {
            return "GLTF_VERSION_NOT_2_0";
        }
        if (rejectApproximateTaint && hasTrueBooleanKey(root, "boolean_approximate")) {
            return "GLTF_APPROXIMATE_TAINT_REJECTED";
        }
        if (hasForbiddenSpdx(root)) {
            return "GLTF_SPDX_FORBIDDEN";
        }
        return hasForbiddenUri(root) ? "GLTF_EXTERNAL_URI_FORBIDDEN" : null;
    }

    private static GlbInspectionResult scanTrailingChunks(ByteBuffer buf, int totalLen, int startOffset) {
        int offset = startOffset;
        int binBytes = 0;
        while (offset < totalLen) {
            if (offset > totalLen - 8) {
                return new GlbInspectionResult(false, totalLen, binBytes, "GLB_TRAILING_CHUNK_TRUNCATED");
            }
            int cLen = buf.getInt(offset);
            int cType = buf.getInt(offset + 4);
            if (cLen < 0 || (cLen & 3) != 0 || cLen > totalLen - (offset + 8)) {
                return new GlbInspectionResult(false, totalLen, binBytes, "GLB_CHUNK_OVERFLOW");
            }
            if (cType == CHUNK_BIN) {
                binBytes += cLen;
            }
            offset += 8 + cLen;
        }
        return new GlbInspectionResult(true, totalLen, binBytes, "OK");
    }

    private static boolean hasTrueBooleanKey(@Nullable Object node, String targetKey) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (targetKey.equals(e.getKey()) && Boolean.TRUE.equals(e.getValue())) {
                    return true;
                }
                if (hasTrueBooleanKey(e.getValue(), targetKey)) {
                    return true;
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                if (hasTrueBooleanKey(item, targetKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasForbiddenSpdx(@Nullable Object node) {
        if (node instanceof String s) {
            String norm = s.toUpperCase(Locale.ROOT)
                    .replace('-', ' ')
                    .replace('_', ' ')
                    .replaceAll("\\s+", " ")
                    .trim();
            return FORBIDDEN_SPDX_MARKERS.stream().anyMatch(norm::contains);
        }
        if (node instanceof Map<?, ?> map) {
            return map.entrySet().stream()
                    .anyMatch(e -> hasForbiddenSpdx(e.getKey()) || hasForbiddenSpdx(e.getValue()));
        }
        if (node instanceof List<?> list) {
            return list.stream().anyMatch(Spatial3dManifoldAndClearanceOracle::hasForbiddenSpdx);
        }
        return false;
    }

    private static boolean isAllowedEmbeddedDataUri(String uri) {
        String lower = uri.toLowerCase(Locale.ROOT);
        return lower.startsWith("data:application/octet-stream;base64,")
                || lower.startsWith("data:image/png;base64,")
                || lower.startsWith("data:image/jpeg;base64,")
                || lower.startsWith("data:image/webp;base64,")
                || lower.startsWith("data:image/ktx2;base64,");
    }

    private static boolean hasForbiddenUri(@Nullable Object node) {
        if (node instanceof Map<?, ?> map) {
            return map.entrySet().stream()
                    .anyMatch(e -> isDisallowedUriEntry(e) || hasForbiddenUri(e.getValue()));
        }
        if (node instanceof List<?> list) {
            return list.stream().anyMatch(Spatial3dManifoldAndClearanceOracle::hasForbiddenUri);
        }
        return false;
    }

    private static boolean isDisallowedUriEntry(Map.Entry<?, ?> entry) {
        if (!(entry.getKey() instanceof String key) || !"uri".equalsIgnoreCase(key)) {
            return false;
        }
        if (!(entry.getValue() instanceof String uri)) {
            return true;
        }
        String trimmed = uri.trim();
        return !trimmed.isEmpty() && !isAllowedEmbeddedDataUri(trimmed);
    }

    private static final class MiniJsonParser {
        private static final int MAX_DEPTH = 64;
        private final String s;
        private int pos;

        MiniJsonParser(String s) {
            this.s = s;
        }

        @Nullable Object parseValueAndEof() {
            Object val = parseValue(0);
            skipWs();
            if (pos != s.length()) {
                throw new IllegalArgumentException("Trailing JSON content");
            }
            return val;
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private @Nullable Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON too deep");
            }
            skipWs();
            if (pos >= s.length()) {
                throw new IllegalArgumentException("Unexpected EOF");
            }
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", true);
                case 'f' -> parseLiteral("false", false);
                case 'n' -> parseLiteral("null", null);
                default -> parseNumber();
            };
        }

        private Map<String, @Nullable Object> parseObject(int depth) {
            pos++;
            Map<String, @Nullable Object> out = new HashMap<>();
            skipWs();
            if (consumeIf('}')) {
                return out;
            }
            while (true) {
                readObjectEntry(out, depth);
                if (consumeObjectSeparator()) {
                    return out;
                }
            }
        }

        private boolean consumeIf(char expected) {
            if (pos < s.length() && s.charAt(pos) == expected) {
                pos++;
                return true;
            }
            return false;
        }

        private void readObjectEntry(Map<String, @Nullable Object> out, int depth) {
            skipWs();
            if (pos >= s.length() || s.charAt(pos) != '"') {
                throw new IllegalArgumentException("Expected object key");
            }
            String key = parseString();
            skipWs();
            if (!consumeIf(':')) {
                throw new IllegalArgumentException("Expected colon");
            }
            if (out.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate JSON key");
            }
            out.put(key, parseValue(depth));
        }

        private boolean consumeObjectSeparator() {
            skipWs();
            if (pos >= s.length()) {
                throw new IllegalArgumentException("Unterminated object");
            }
            char sep = s.charAt(pos++);
            if (sep == '}') {
                return true;
            }
            if (sep != ',') {
                throw new IllegalArgumentException("Expected comma");
            }
            return false;
        }

        private List<@Nullable Object> parseArray(int depth) {
            pos++;
            List<@Nullable Object> out = new ArrayList<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') {
                pos++;
                return out;
            }
            while (true) {
                out.add(parseValue(depth));
                skipWs();
                if (pos >= s.length()) {
                    throw new IllegalArgumentException("Unterminated array");
                }
                char sep = s.charAt(pos++);
                if (sep == ']') {
                    return out;
                }
                if (sep != ',') {
                    throw new IllegalArgumentException("Expected comma");
                }
            }
        }

        private String parseString() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("Unescaped control char");
                }
                if (c == '\\') {
                    appendEscape(sb);
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private void appendEscape(StringBuilder sb) {
            if (pos >= s.length()) {
                throw new IllegalArgumentException("Unterminated escape");
            }
            char esc = s.charAt(pos++);
            switch (esc) {
                case '"', '\\', '/' -> sb.append(esc);
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> sb.append(parseUnicodeEscape());
                default -> throw new IllegalArgumentException("Invalid escape");
            }
        }

        private char parseUnicodeEscape() {
            if (pos > s.length() - 4) {
                throw new IllegalArgumentException("Short unicode escape");
            }
            int code = 0;
            for (int i = 0; i < 4; i++) {
                int digit = Character.digit(s.charAt(pos + i), 16);
                if (digit < 0) {
                    throw new IllegalArgumentException("Invalid unicode escape");
                }
                code = (code << 4) | digit;
            }
            pos += 4;
            return (char) code;
        }

        private @Nullable Object parseLiteral(String literal, @Nullable Object value) {
            if (!s.startsWith(literal, pos)) {
                throw new IllegalArgumentException("Invalid literal");
            }
            pos += literal.length();
            return value;
        }

        private Double parseNumber() {
            int start = pos;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            if (pos == start) {
                throw new IllegalArgumentException("Expected value");
            }
            return Double.valueOf(s.substring(start, pos));
        }
    }

    /** Audits triangle mesh watertightness, non-manifold edges, Euler characteristic, volume, and CoM. */
    public static ManifoldReport auditMeshTopologyAndMass(double[][] vertices, int[][] faces) {
        Objects.requireNonNull(vertices, "vertices");
        Objects.requireNonNull(faces, "faces");
        Map<Long, Integer> directed = new HashMap<>();
        Map<Long, Integer> undirected = new HashMap<>();
        double[] accum = new double[4];

        for (int[] tri : faces) {
            if (!isValidTriangle(tri, vertices)) {
                return new ManifoldReport(false, 1, 0, 0.0, new double[]{0.0, 0.0, 0.0});
            }
            recordTriangleEdges(tri, directed, undirected);
            accumulateTetrahedron(vertices[tri[0]], vertices[tri[1]], vertices[tri[2]], accum);
        }

        int nmEdges = countNonManifoldEdges(undirected);
        int unpaired = countUnpairedDirectedEdges(directed);
        if (!allFinite(accum)) {
            return new ManifoldReport(false, nmEdges, 0, 0.0, new double[]{0.0, 0.0, 0.0});
        }
        boolean wt = nmEdges == 0 && unpaired == 0 && faces.length >= 4;
        int euler = vertices.length - undirected.size() + faces.length;
        double vol = Math.abs(accum[0]) / 6.0;
        double[] com = Math.abs(accum[0]) > 1e-12
                ? new double[]{accum[1] / (4.0 * accum[0]), accum[2] / (4.0 * accum[0]), accum[3] / (4.0 * accum[0])}
                : new double[]{0.0, 0.0, 0.0};
        return new ManifoldReport(wt, nmEdges, euler, vol, com);
    }

    private static boolean isValidTriangle(int @Nullable [] tri, double[][] vertices) {
        if (tri == null || tri.length != 3) {
            return false;
        }
        int a = tri[0];
        int b = tri[1];
        int c = tri[2];
        if (!isValidIndex(a, vertices.length) || !isValidIndex(b, vertices.length) || !isValidIndex(c, vertices.length)) {
            return false;
        }
        return a != b && b != c && a != c
                && isValidVertex(vertices[a]) && isValidVertex(vertices[b]) && isValidVertex(vertices[c]);
    }

    private static boolean isValidIndex(int idx, int bound) {
        return idx >= 0 && idx < bound;
    }

    private static void recordTriangleEdges(
            int[] tri, Map<Long, Integer> directed, Map<Long, Integer> undirected) {
        int[][] edges = {{tri[0], tri[1]}, {tri[1], tri[2]}, {tri[2], tri[0]}};
        for (int[] e : edges) {
            directed.merge(edgeKey(e[0], e[1]), 1, Integer::sum);
            undirected.merge(edgeKey(Math.min(e[0], e[1]), Math.max(e[0], e[1])), 1, Integer::sum);
        }
    }

    private static long edgeKey(int u, int v) {
        return (((long) u) << 32) | (v & 0xFFFFFFFFL);
    }

    private static void accumulateTetrahedron(double[] va, double[] vb, double[] vc, double[] accum) {
        double det = va[0] * (vb[1] * vc[2] - vb[2] * vc[1])
                - va[1] * (vb[0] * vc[2] - vb[2] * vc[0])
                + va[2] * (vb[0] * vc[1] - vb[1] * vc[0]);
        accum[0] += det;
        accum[1] += det * (va[0] + vb[0] + vc[0]);
        accum[2] += det * (va[1] + vb[1] + vc[1]);
        accum[3] += det * (va[2] + vb[2] + vc[2]);
    }

    private static int countNonManifoldEdges(Map<Long, Integer> undirected) {
        int nmEdges = 0;
        for (int count : undirected.values()) {
            if (count != 2) {
                nmEdges++;
            }
        }
        return nmEdges;
    }

    private static int countUnpairedDirectedEdges(Map<Long, Integer> directed) {
        int unpaired = 0;
        for (Map.Entry<Long, Integer> entry : directed.entrySet()) {
            long key = entry.getKey();
            long rev = edgeKey((int) key, (int) (key >> 32));
            if (entry.getValue() != 1 || directed.getOrDefault(rev, 0) != 1) {
                unpaired++;
            }
        }
        return unpaired;
    }

    private static boolean allFinite(double[] values) {
        for (double v : values) {
            if (!Double.isFinite(v)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidVertex(double[] v) {
        return v != null && v.length >= 3
                && Double.isFinite(v[0]) && Double.isFinite(v[1]) && Double.isFinite(v[2]);
    }

    /** Evaluates whether the projected center of mass sits inside the 2D ground support polygon. */
    public static TippingReport evaluateTippingStability(double[][] vertices, double[] centerOfMass,
                                                         double groundEpsilon, double minMargin) {
        Objects.requireNonNull(vertices, "vertices");
        Objects.requireNonNull(centerOfMass, "centerOfMass");
        if (!hasValidTippingInputs(vertices, centerOfMass, groundEpsilon, minMargin)) {
            return new TippingReport(false, -1.0);
        }
        double minZ = findMinZ(vertices);
        if (!Double.isFinite(minZ)) {
            return new TippingReport(false, -1.0);
        }
        List<double[]> hull = convexHull2d(collectContactPoints(vertices, minZ, groundEpsilon));
        if (hull.size() < 3) {
            return new TippingReport(false, -1.0);
        }
        double minEdgeSignedDist = minInwardHullDistance(hull, centerOfMass);
        return Double.isFinite(minEdgeSignedDist)
                ? new TippingReport(minEdgeSignedDist >= minMargin, minEdgeSignedDist)
                : new TippingReport(false, -1.0);
    }

    private static boolean hasValidTippingInputs(
            double[][] vertices, double[] centerOfMass, double groundEpsilon, double minMargin) {
        return vertices.length > 0 && centerOfMass.length >= 2
                && Double.isFinite(centerOfMass[0]) && Double.isFinite(centerOfMass[1])
                && Double.isFinite(groundEpsilon) && groundEpsilon >= 0.0
                && Double.isFinite(minMargin);
    }

    private static double findMinZ(double[][] vertices) {
        double minZ = Double.POSITIVE_INFINITY;
        for (double[] v : vertices) {
            if (!isValidVertex(v)) {
                return Double.NaN;
            }
            minZ = Math.min(minZ, v[2]);
        }
        return minZ;
    }

    private static List<double[]> collectContactPoints(double[][] vertices, double minZ, double groundEpsilon) {
        List<double[]> contactPts = new ArrayList<>();
        for (double[] v : vertices) {
            if (Math.abs(v[2] - minZ) <= groundEpsilon) {
                contactPts.add(new double[]{v[0], v[1]});
            }
        }
        return contactPts;
    }

    private static double minInwardHullDistance(List<double[]> hull, double[] centerOfMass) {
        double minDist = Double.POSITIVE_INFINITY;
        for (int i = 0; i < hull.size(); i++) {
            double[] p0 = hull.get(i);
            double[] p1 = hull.get((i + 1) % hull.size());
            double ex = p1[0] - p0[0];
            double ey = p1[1] - p0[1];
            double len = Math.hypot(ex, ey);
            if (len < 1e-12) {
                continue;
            }
            // Signed inward distance for CCW hull
            double signedDist = (ex * (centerOfMass[1] - p0[1]) - ey * (centerOfMass[0] - p0[0])) / len;
            minDist = Math.min(minDist, signedDist);
        }
        return minDist;
    }

    private static List<double[]> convexHull2d(List<double[]> pts) {
        if (pts.size() <= 1) {
            return new ArrayList<>(pts);
        }
        List<double[]> sorted = new ArrayList<>(pts);
        sorted.sort(Comparator.comparingDouble((double[] p) -> p[0]).thenComparingDouble(p -> p[1]));
        List<double[]> lower = new ArrayList<>();
        for (double[] p : sorted) {
            while (lower.size() >= 2 && cross(lower.get(lower.size() - 2), lower.get(lower.size() - 1), p) <= 1e-12) {
                lower.remove(lower.size() - 1);
            }
            lower.add(p);
        }
        List<double[]> upper = new ArrayList<>();
        for (int i = sorted.size() - 1; i >= 0; i--) {
            double[] p = sorted.get(i);
            while (upper.size() >= 2 && cross(upper.get(upper.size() - 2), upper.get(upper.size() - 1), p) <= 1e-12) {
                upper.remove(upper.size() - 1);
            }
            upper.add(p);
        }
        lower.remove(lower.size() - 1);
        upper.remove(upper.size() - 1);
        lower.addAll(upper);
        return lower;
    }

    private static double cross(double[] o, double[] a, double[] b) {
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0]);
    }

    /** Computes signed penetration (negative) or Euclidean gap distance (positive) between two AABBs. */
    public static double computeClearance(Aabb3d a, Aabb3d b) {
        double gx = Math.max(0.0, Math.max(b.minX() - a.maxX(), a.minX() - b.maxX()));
        double gy = Math.max(0.0, Math.max(b.minY() - a.maxY(), a.minY() - b.maxY()));
        double gz = Math.max(0.0, Math.max(b.minZ() - a.maxZ(), a.minZ() - b.maxZ()));
        if (gx == 0.0 && gy == 0.0 && gz == 0.0) {
            double px = Math.min(a.maxX() - b.minX(), b.maxX() - a.minX());
            double py = Math.min(a.maxY() - b.minY(), b.maxY() - a.minY());
            double pz = Math.min(a.maxZ() - b.minZ(), b.maxZ() - a.minZ());
            return -Math.min(px, Math.min(py, pz));
        }
        double m = Math.max(gx, Math.max(gy, gz));
        if (!Double.isFinite(m)) {
            return m;
        }
        double nx = gx / m;
        double ny = gy / m;
        double nz = gz / m;
        return m * Math.sqrt(nx * nx + ny * ny + nz * nz);
    }

    /** Classifies the pairwise contact relation between two AABBs using distance thresholds. */
    public static ContactRelation classifyContact(Aabb3d a, Aabb3d b, double contactTol, double nearGapThreshold) {
        if (!Double.isFinite(contactTol) || contactTol < 0.0
                || !Double.isFinite(nearGapThreshold) || nearGapThreshold < contactTol) {
            throw new IllegalArgumentException("Invalid contact tolerance thresholds");
        }
        double c = computeClearance(a, b);
        if (c < -contactTol) {
            return ContactRelation.INTERSECTING;
        }
        if (Math.abs(c) <= contactTol) {
            return ContactRelation.CONTACT;
        }
        if (c <= nearGapThreshold) {
            return ContactRelation.NEAR_GAP;
        }
        return ContactRelation.DISJOINT;
    }

    /** Returns true when {@code upper} rests vertically on top of {@code base} within {@code tol}. */
    public static boolean assertRestingOn(Aabb3d upper, Aabb3d base, double tol) {
        if (!Double.isFinite(tol) || tol < 0.0) {
            throw new IllegalArgumentException("Invalid resting tolerance");
        }
        boolean zTouch = Math.abs(upper.minZ() - base.maxZ()) <= tol;
        boolean xyOverlap = Math.min(upper.maxX(), base.maxX()) - Math.max(upper.minX(), base.minX()) >= -tol
                && Math.min(upper.maxY(), base.maxY()) - Math.max(upper.minY(), base.minY()) >= -tol;
        return zTouch && xyOverlap;
    }
}
