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
            if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
                    || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)
                    || minX > maxX || minY > maxY || minZ > maxZ) {
                throw new IllegalArgumentException("Invalid AABB bounds");
            }
        }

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

    public static GlbInspectionResult inspectBinaryGlbV2(byte[] glbBytes, boolean rejectApproximateTaint) {
        Objects.requireNonNull(glbBytes, "glbBytes");
        if (glbBytes.length < 20) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLB_TRUNCATED");
        }
        ByteBuffer buf = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN);
        int magic = buf.getInt();
        int version = buf.getInt();
        int totalLen = buf.getInt();
        if (magic != GLB_MAGIC || version != GLB_VERSION_2 || totalLen != glbBytes.length) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLB_HEADER_MISMATCH");
        }
        int jsonLen = buf.getInt();
        int jsonType = buf.getInt();
        if (jsonType != CHUNK_JSON || jsonLen <= 0 || (jsonLen & 3) != 0 || jsonLen > glbBytes.length - 20) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLB_JSON_CHUNK_INVALID");
        }
        String jsonText = new String(glbBytes, 20, jsonLen, StandardCharsets.UTF_8);
        Object parsed;
        try {
            parsed = new MiniJsonParser(jsonText).parseValueAndEof();
        } catch (IllegalArgumentException ex) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLB_JSON_CHUNK_INVALID");
        }
        if (!(parsed instanceof Map<?, ?> root)) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLB_JSON_CHUNK_INVALID");
        }
        Object assetObj = root.get("asset");
        if (!(assetObj instanceof Map<?, ?> asset) || !"2.0".equals(asset.get("version"))) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLTF_VERSION_NOT_2_0");
        }
        if (rejectApproximateTaint && hasTrueBooleanKey(root, "boolean_approximate")) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLTF_APPROXIMATE_TAINT_REJECTED");
        }
        if (hasForbiddenSpdx(root)) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLTF_SPDX_FORBIDDEN");
        }
        if (hasForbiddenUri(root)) {
            return new GlbInspectionResult(false, glbBytes.length, 0, "GLTF_EXTERNAL_URI_FORBIDDEN");
        }
        int offset = 20 + jsonLen;
        int binBytes = 0;
        while (offset < glbBytes.length) {
            if (offset > glbBytes.length - 8) {
                return new GlbInspectionResult(false, glbBytes.length, binBytes, "GLB_TRAILING_CHUNK_TRUNCATED");
            }
            int cLen = buf.getInt(offset);
            int cType = buf.getInt(offset + 4);
            if (cLen < 0 || (cLen & 3) != 0 || cLen > glbBytes.length - (offset + 8)) {
                return new GlbInspectionResult(false, glbBytes.length, binBytes, "GLB_CHUNK_OVERFLOW");
            }
            if (cType == CHUNK_BIN) {
                binBytes += cLen;
            }
            offset += 8 + cLen;
        }
        return new GlbInspectionResult(true, glbBytes.length, binBytes, "OK");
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
            return norm.contains("GPL 3") || norm.contains("GPL 2")
                    || norm.contains("GPL3") || norm.contains("GPL2")
                    || norm.contains("GPL V3") || norm.contains("GPL V2")
                    || norm.contains("GPL.3") || norm.contains("GPL.2")
                    || norm.contains("GPLV3") || norm.contains("GPLV2")
                    || norm.contains("AGPL") || norm.contains("LGPL")
                    || norm.contains("BLENDER DERIVATIVE");
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (hasForbiddenSpdx(e.getKey()) || hasForbiddenSpdx(e.getValue())) {
                    return true;
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                if (hasForbiddenSpdx(item)) {
                    return true;
                }
            }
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
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (e.getKey() instanceof String key && "uri".equalsIgnoreCase(key)) {
                    if (!(e.getValue() instanceof String uri)) {
                        return true;
                    }
                    String trimmed = uri.trim();
                    if (!trimmed.isEmpty() && !isAllowedEmbeddedDataUri(trimmed)) {
                        return true;
                    }
                }
                if (hasForbiddenUri(e.getValue())) {
                    return true;
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                if (hasForbiddenUri(item)) {
                    return true;
                }
            }
        }
        return false;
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
            if (pos < s.length() && s.charAt(pos) == '}') {
                pos++;
                return out;
            }
            while (true) {
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected object key");
                }
                String key = parseString();
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected colon");
                }
                pos++;
                if (out.containsKey(key)) {
                    throw new IllegalArgumentException("Duplicate JSON key");
                }
                out.put(key, parseValue(depth));
                skipWs();
                if (pos >= s.length()) {
                    throw new IllegalArgumentException("Unterminated object");
                }
                char sep = s.charAt(pos++);
                if (sep == '}') {
                    return out;
                }
                if (sep != ',') {
                    throw new IllegalArgumentException("Expected comma");
                }
            }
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
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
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
                    case 'u' -> {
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
                        sb.append((char) code);
                    }
                    default -> throw new IllegalArgumentException("Invalid escape");
                }
            }
            throw new IllegalArgumentException("Unterminated string");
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

    public static ManifoldReport auditMeshTopologyAndMass(double[][] vertices, int[][] faces) {
        Objects.requireNonNull(vertices, "vertices");
        Objects.requireNonNull(faces, "faces");
        Map<Long, Integer> directed = new HashMap<>();
        Map<Long, Integer> undirected = new HashMap<>();
        double signedVol6 = 0.0;
        double cx6 = 0.0;
        double cy6 = 0.0;
        double cz6 = 0.0;

        for (int[] tri : faces) {
            if (tri == null || tri.length != 3
                    || tri[0] < 0 || tri[1] < 0 || tri[2] < 0
                    || tri[0] >= vertices.length || tri[1] >= vertices.length || tri[2] >= vertices.length
                    || tri[0] == tri[1] || tri[1] == tri[2] || tri[0] == tri[2]) {
                return new ManifoldReport(false, 1, 0, 0.0, new double[]{0.0, 0.0, 0.0});
            }
            int a = tri[0];
            int b = tri[1];
            int c = tri[2];
            double[] va = vertices[a];
            double[] vb = vertices[b];
            double[] vc = vertices[c];
            if (!isValidVertex(va) || !isValidVertex(vb) || !isValidVertex(vc)) {
                return new ManifoldReport(false, 1, 0, 0.0, new double[]{0.0, 0.0, 0.0});
            }
            int[][] edges = {{a, b}, {b, c}, {c, a}};
            for (int[] e : edges) {
                long dKey = (((long) e[0]) << 32) | (e[1] & 0xFFFFFFFFL);
                directed.merge(dKey, 1, Integer::sum);
                int lo = Math.min(e[0], e[1]);
                int hi = Math.max(e[0], e[1]);
                long uKey = (((long) lo) << 32) | (hi & 0xFFFFFFFFL);
                undirected.merge(uKey, 1, Integer::sum);
            }
            double det = va[0] * (vb[1] * vc[2] - vb[2] * vc[1])
                    - va[1] * (vb[0] * vc[2] - vb[2] * vc[0])
                    + va[2] * (vb[0] * vc[1] - vb[1] * vc[0]);
            signedVol6 += det;
            cx6 += det * (va[0] + vb[0] + vc[0]);
            cy6 += det * (va[1] + vb[1] + vc[1]);
            cz6 += det * (va[2] + vb[2] + vc[2]);
        }

        int nmEdges = 0;
        for (int count : undirected.values()) {
            if (count != 2) {
                nmEdges++;
            }
        }
        int unpaired = 0;
        for (Map.Entry<Long, Integer> entry : directed.entrySet()) {
            long key = entry.getKey();
            int u = (int) (key >> 32);
            int v = (int) key;
            long rev = (((long) v) << 32) | (u & 0xFFFFFFFFL);
            if (entry.getValue() != 1 || directed.getOrDefault(rev, 0) != 1) {
                unpaired++;
            }
        }
        if (!Double.isFinite(signedVol6) || !Double.isFinite(cx6) || !Double.isFinite(cy6) || !Double.isFinite(cz6)) {
            return new ManifoldReport(false, nmEdges, 0, 0.0, new double[]{0.0, 0.0, 0.0});
        }
        boolean wt = nmEdges == 0 && unpaired == 0 && faces.length >= 4;
        int euler = vertices.length - undirected.size() + faces.length;
        double vol = Math.abs(signedVol6) / 6.0;
        double[] com = Math.abs(signedVol6) > 1e-12
                ? new double[]{cx6 / (4.0 * signedVol6), cy6 / (4.0 * signedVol6), cz6 / (4.0 * signedVol6)}
                : new double[]{0.0, 0.0, 0.0};
        return new ManifoldReport(wt, nmEdges, euler, vol, com);
    }

    private static boolean isValidVertex(double[] v) {
        return v != null && v.length >= 3
                && Double.isFinite(v[0]) && Double.isFinite(v[1]) && Double.isFinite(v[2]);
    }

    public static TippingReport evaluateTippingStability(double[][] vertices, double[] centerOfMass,
                                                         double groundEpsilon, double minMargin) {
        Objects.requireNonNull(vertices, "vertices");
        Objects.requireNonNull(centerOfMass, "centerOfMass");
        if (vertices.length == 0 || centerOfMass.length < 2
                || !Double.isFinite(centerOfMass[0]) || !Double.isFinite(centerOfMass[1])
                || !Double.isFinite(groundEpsilon) || groundEpsilon < 0.0
                || !Double.isFinite(minMargin)) {
            return new TippingReport(false, -1.0);
        }
        double minZ = Double.POSITIVE_INFINITY;
        for (double[] v : vertices) {
            if (!isValidVertex(v)) {
                return new TippingReport(false, -1.0);
            }
            minZ = Math.min(minZ, v[2]);
        }
        List<double[]> contactPts = new ArrayList<>();
        for (double[] v : vertices) {
            if (Math.abs(v[2] - minZ) <= groundEpsilon) {
                contactPts.add(new double[]{v[0], v[1]});
            }
        }
        List<double[]> hull = convexHull2d(contactPts);
        if (hull.size() < 3) {
            return new TippingReport(false, -1.0);
        }
        double minEdgeSignedDist = Double.POSITIVE_INFINITY;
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
            minEdgeSignedDist = Math.min(minEdgeSignedDist, signedDist);
        }
        if (!Double.isFinite(minEdgeSignedDist)) {
            return new TippingReport(false, -1.0);
        }
        boolean ok = minEdgeSignedDist >= minMargin;
        return new TippingReport(ok, minEdgeSignedDist);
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
