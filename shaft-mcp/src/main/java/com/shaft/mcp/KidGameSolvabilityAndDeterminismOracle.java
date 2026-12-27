package com.shaft.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Pure-JDK 17 deterministic QA oracle: voxel A* solvability, 1/60s SHA-256 replay, WCAG 2.3.1/motor gate. */
public final class KidGameSolvabilityAndDeterminismOracle {
    /** Fixed simulation step duration in seconds (60 Hz). */
    public static final double FIXED_DT_SECONDS = 1.0 / 60.0;
    /** Maximum allowed clamped frame delta in seconds to avoid tunneling. */
    public static final double MAX_FRAME_DELTA_SECONDS = 0.050;
    /** Maximum WCAG 2.3.1 safe flash frequency in Hz. */
    public static final double MAX_WCAG_FLASH_HZ = 3.0;
    /** Minimum touch-target dimension in pixels for pre-reader controls. */
    public static final int MIN_PRE_READER_TARGET_PX = 56;
    /** Minimum spacing gap in pixels between interactive targets. */
    public static final int MIN_PRE_READER_GAP_PX = 16;

    private KidGameSolvabilityAndDeterminismOracle() {}

    /** Integer voxel grid coordinate. */
    public record VoxelPos(int x, int y, int z) {
        /**
         * Returns the 3D L1 Manhattan distance to {@code o}. Note: {@code aStarLeg} uses horizontal
         * L1 distance ({@code |dx| + |dz|}) because vertical walk/jump steps cost {@code 1}
         * regardless of {@code |dy|}.
         */
        public int manhattanTo(VoxelPos o) { return Math.abs(x - o.x) + Math.abs(y - o.y) + Math.abs(z - o.z); }
    }

    /** Bounded 3D boolean voxel occupancy grid for walkability and jump-arc proofs. */
    public static final class VoxelGrid {
        private final int width, height, depth;
        private final boolean[] solid;

        /** Creates a grid with positive dimensions {@code width x height x depth}. */
        public VoxelGrid(int width, int height, int depth) {
            if (width <= 0 || height <= 0 || depth <= 0) throw new IllegalArgumentException("Grid dims must be positive");
            this.width = width; this.height = height; this.depth = depth;
            this.solid = new boolean[Math.multiplyExact(Math.multiplyExact(width, height), depth)];
        }
        /** Returns {@code true} when {@code (x, y, z)} lies within grid bounds. */
        public boolean inBounds(int x, int y, int z) { return x >= 0 && x < width && y >= 0 && y < height && z >= 0 && z < depth; }
        private int idx(int x, int y, int z) { return (y * depth + z) * width + x; }
        /** Sets occupancy for voxel {@code (x, y, z)}. */
        public void setSolid(int x, int y, int z, boolean v) {
            if (!inBounds(x, y, z)) throw new IndexOutOfBoundsException("Out of bounds: " + x + "," + y + "," + z);
            solid[idx(x, y, z)] = v;
        }
        /** Returns {@code true} if {@code (x, y, z)} is in bounds and marked solid. */
        public boolean isSolid(int x, int y, int z) { return inBounds(x, y, z) && solid[idx(x, y, z)]; }
        /** Returns {@code true} if a player has solid floor beneath and {@code minHeadClearance} free voxels above. */
        public boolean isStandable(int x, int y, int z, int minHeadClearance) {
            if (minHeadClearance < 1) throw new IllegalArgumentException("minHeadClearance must be >= 1");
            if (!inBounds(x, y, z) || y == 0 || !isSolid(x, y - 1, z)) return false;
            for (int dy = 0; dy < minHeadClearance; dy++) {
                if (!inBounds(x, y + dy, z) || isSolid(x, y + dy, z)) return false;
            }
            return true;
        }
    }

    /** Result of a multi-waypoint voxel A* solvability proof. */
    public record SolvabilityReport(boolean solvable, int visitedStates, List<VoxelPos> path, String reason) {
        /** Defensively copies {@code path} into an unmodifiable list. */
        public SolvabilityReport {
            path = path == null ? List.of() : List.copyOf(path);
        }

        @Override
        public List<VoxelPos> path() {
            return List.copyOf(path);
        }
    }
    private record Node(VoxelPos pos, int g, int f) {}

    private static final int[][] CARDINAL_DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Proves whether {@code spawn} can reach each waypoint in {@code objectives} and then {@code exit}. */
    public static SolvabilityReport proveLevelSolvable(
            VoxelGrid grid, VoxelPos spawn, List<VoxelPos> objectives, VoxelPos exit,
            int maxStepUp, int minHeadClearance, int maxJumpHorizontal) {
        Objects.requireNonNull(grid, "grid"); Objects.requireNonNull(spawn, "spawn"); Objects.requireNonNull(exit, "exit");
        if (maxStepUp < 0 || minHeadClearance < 1 || maxJumpHorizontal < 0) throw new IllegalArgumentException("Invalid constraints");
        String endpointError = validateEndpoints(grid, spawn, exit, minHeadClearance);
        if (endpointError != null) return new SolvabilityReport(false, 0, List.of(), endpointError);

        List<VoxelPos> waypoints = buildWaypoints(objectives, exit);
        List<VoxelPos> fullPath = new ArrayList<>();
        fullPath.add(spawn);
        VoxelPos cur = spawn;
        int visited = 0;
        for (VoxelPos goal : waypoints) {
            if (!grid.isStandable(goal.x(), goal.y(), goal.z(), minHeadClearance))
                return new SolvabilityReport(false, visited, List.of(), "Unstandable waypoint: " + goal);
            SolvabilityReport leg = aStarLeg(grid, cur, goal, maxStepUp, minHeadClearance, maxJumpHorizontal);
            visited += leg.visitedStates();
            if (!leg.solvable()) return new SolvabilityReport(false, visited, List.of(), "Unreachable: " + goal);
            appendPathWithoutStart(fullPath, leg.path());
            cur = goal;
        }
        return new SolvabilityReport(true, visited, Collections.unmodifiableList(fullPath), "SOLVABLE");
    }

    private static String validateEndpoints(VoxelGrid grid, VoxelPos spawn, VoxelPos exit, int minHeadClearance) {
        if (!grid.isStandable(spawn.x(), spawn.y(), spawn.z(), minHeadClearance)) return "Spawn voxel is not standable";
        if (!grid.isStandable(exit.x(), exit.y(), exit.z(), minHeadClearance)) return "Exit voxel is not standable";
        return null;
    }

    private static List<VoxelPos> buildWaypoints(List<VoxelPos> objectives, VoxelPos exit) {
        List<VoxelPos> waypoints = new ArrayList<>();
        if (objectives != null) waypoints.addAll(objectives);
        waypoints.add(exit);
        return waypoints;
    }

    private static void appendPathWithoutStart(List<VoxelPos> fullPath, List<VoxelPos> legPath) {
        for (int i = 1; i < legPath.size(); i++) fullPath.add(legPath.get(i));
    }

    private static SolvabilityReport aStarLeg(
            VoxelGrid g, VoxelPos start, VoxelPos goal, int maxStepUp, int headClr, int maxJump) {
        if (start.equals(goal)) return new SolvabilityReport(true, 1, List.of(start), "OK");
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingInt(Node::f).thenComparingInt(Node::g));
        Map<VoxelPos, Integer> bestG = new HashMap<>();
        Map<VoxelPos, VoxelPos> cameFrom = new HashMap<>();
        Set<VoxelPos> closed = new HashSet<>();
        open.add(new Node(start, 0, aStarHeuristic(start, goal)));
        bestG.put(start, 0);
        int visited = 0;
        while (!open.isEmpty()) {
            Node curr = open.poll();
            if (!closed.add(curr.pos())) continue;
            visited++;
            if (curr.pos().equals(goal)) {
                return new SolvabilityReport(true, visited, reconstructPath(goal, cameFrom), "OK");
            }
            expandWalkNeighbors(g, curr, goal, maxStepUp, headClr, open, bestG, cameFrom, closed);
            expandJumpNeighbors(g, curr, goal, maxStepUp, headClr, maxJump, open, bestG, cameFrom, closed);
        }
        return new SolvabilityReport(false, visited, List.of(), "UNREACHABLE");
    }

    private static List<VoxelPos> reconstructPath(VoxelPos goal, Map<VoxelPos, VoxelPos> cameFrom) {
        ArrayDeque<VoxelPos> rev = new ArrayDeque<>();
        for (VoxelPos p = goal; p != null; p = cameFrom.get(p)) rev.addFirst(p);
        return new ArrayList<>(rev);
    }

    private static void expandWalkNeighbors(VoxelGrid g, Node curr, VoxelPos goal, int maxStepUp, int headClr,
            PriorityQueue<Node> open, Map<VoxelPos, Integer> bestG, Map<VoxelPos, VoxelPos> cameFrom, Set<VoxelPos> closed) {
        int minDy = -Math.max(2, maxStepUp + 1);
        for (int[] d : CARDINAL_DIRS) {
            int nx = curr.pos().x() + d[0], nz = curr.pos().z() + d[1];
            for (int dy = minDy; dy <= maxStepUp; dy++) {
                int ny = curr.pos().y() + dy;
                if (g.isStandable(nx, ny, nz, headClr)) {
                    relax(curr, new VoxelPos(nx, ny, nz), 1, goal, open, bestG, cameFrom, closed);
                }
            }
        }
    }

    private static void expandJumpNeighbors(VoxelGrid g, Node curr, VoxelPos goal, int maxStepUp, int headClr, int maxJump,
            PriorityQueue<Node> open, Map<VoxelPos, Integer> bestG, Map<VoxelPos, VoxelPos> cameFrom, Set<VoxelPos> closed) {
        for (int dist = 2; dist <= maxJump + 1; dist++) {
            for (int[] d : CARDINAL_DIRS) {
                int nx = curr.pos().x() + d[0] * dist, nz = curr.pos().z() + d[1] * dist;
                for (int dy = -2; dy <= maxStepUp; dy++) {
                    VoxelPos to = new VoxelPos(nx, curr.pos().y() + dy, nz);
                    if (g.isStandable(to.x(), to.y(), to.z(), headClr) && clearJumpArc(g, curr.pos(), to, headClr)) {
                        relax(curr, to, dist, goal, open, bestG, cameFrom, closed);
                    }
                }
            }
        }
    }

    private static boolean clearJumpArc(VoxelGrid g, VoxelPos from, VoxelPos to, int headClr) {
        int apexY = Math.max(from.y(), to.y()) + 1;
        if (!isRangeClear(g, from.x(), from.z(), from.y() + headClr, apexY + headClr - 1)) return false;
        int steps = Math.max(Math.abs(to.x() - from.x()), Math.abs(to.z() - from.z()));
        for (int i = 1; i < steps; i++) {
            int ix = from.x() + ((to.x() - from.x()) * i) / steps;
            int iz = from.z() + ((to.z() - from.z()) * i) / steps;
            if (!isRangeClear(g, ix, iz, apexY, apexY + headClr - 1)) return false;
        }
        if (!isRangeClear(g, to.x(), to.z(), to.y() + headClr, apexY + headClr - 1)) return false;
        return true;
    }

    private static boolean isRangeClear(VoxelGrid g, int x, int z, int minY, int maxY) {
        for (int y = minY; y <= maxY; y++) {
            if (!g.inBounds(x, y, z) || g.isSolid(x, y, z)) return false;
        }
        return true;
    }

    private static void relax(Node curr, VoxelPos next, int cost, VoxelPos goal,
            PriorityQueue<Node> open, Map<VoxelPos, Integer> bestG, Map<VoxelPos, VoxelPos> cameFrom, Set<VoxelPos> closed) {
        if (closed.contains(next)) return;
        int tg = curr.g() + cost;
        if (tg < bestG.getOrDefault(next, Integer.MAX_VALUE)) {
            bestG.put(next, tg); cameFrom.put(next, curr.pos());
            open.add(new Node(next, tg, tg + aStarHeuristic(next, goal)));
        }
    }

    /** Admissible horizontal L1 heuristic: every walk/jump edge costs at least {@code |dx| + |dz|}. */
    private static int aStarHeuristic(VoxelPos a, VoxelPos b) {
        return Math.abs(a.x() - b.x()) + Math.abs(a.z() - b.z());
    }

    /** Immutable snapshot of deterministic fixed-step simulation state. */
    public record SimState(int tick, double x, double y, double vx, double vy, int score) {}
    /** Per-tick player input command fed into fixed-step replay. */
    public record InputFrame(double moveX, boolean jump) {}
    /** Per-step SHA-256 digest trace and terminal state produced by a replay run. */
    public record ReplayResult(List<String> stepHashes, String finalHash, SimState finalState) {
        /** Defensively copies {@code stepHashes} into an unmodifiable list. */
        public ReplayResult {
            stepHashes = stepHashes == null ? List.of() : List.copyOf(stepHashes);
        }

        @Override
        public List<String> stepHashes() {
            return List.copyOf(stepHashes);
        }
    }

    /** Clamps raw frame delta into {@code [0.0, MAX_FRAME_DELTA_SECONDS]}, returning {@code 0.0} for non-finite values. */
    public static double clampFrameDeltaSeconds(double rawDelta) {
        double clamped = (!Double.isFinite(rawDelta) || rawDelta < 0.0) ? 0.0 : Math.min(rawDelta, MAX_FRAME_DELTA_SECONDS);
        return clamped == 0.0 ? 0.0 : clamped;
    }

    /** Executes a deterministic fixed-timestep simulation replay and hashes every tick state via SHA-256. */
    public static ReplayResult runFixedStepReplay(SimState initial, List<InputFrame> inputs, double gravityPerSec2) {
        Objects.requireNonNull(initial, "initial"); Objects.requireNonNull(inputs, "inputs");
        List<String> hashes = new ArrayList<>(inputs.size());
        SimState s = initial;
        for (InputFrame in : inputs) {
            double vx = in.moveX() * 4.0;
            double vy = ((in.jump() && s.y() == 0.0) ? 7.5 : s.vy()) + gravityPerSec2 * FIXED_DT_SECONDS;
            double nx = s.x() + vx * FIXED_DT_SECONDS, ny = s.y() + vy * FIXED_DT_SECONDS;
            if (ny <= 0.0) { ny = 0.0; vy = 0.0; }
            s = new SimState(s.tick() + 1, round6(nx), round6(ny), round6(vx), round6(vy), s.score() + (in.moveX() > 0.0 ? 1 : 0));
            hashes.add(hashState(s));
        }
        return new ReplayResult(Collections.unmodifiableList(hashes), hashes.isEmpty() ? hashState(s) : hashes.get(hashes.size() - 1), s);
    }

    /** Returns {@code true} when two replay traces produce identical step and final SHA-256 hashes. */
    public static boolean replaysMatchDeterministically(ReplayResult a, ReplayResult b) {
        return a.stepHashes().equals(b.stepHashes()) && a.finalHash().equals(b.finalHash());
    }

    private static double round6(double v) {
        double rounded = Math.rint(v * 1_000_000.0) / 1_000_000.0;
        return rounded == 0.0 ? 0.0 : rounded;
    }

    /** Computes the canonical lowercase hex SHA-256 hash of a {@link SimState}. */
    public static String hashState(SimState s) {
        String payload = String.format(Locale.ROOT, "t=%d|x=%.6f|y=%.6f|vx=%.6f|vy=%.6f|sc=%d",
                s.tick(), s.x(), s.y(), s.vx(), s.vy(), s.score());
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(d.length * 2);
            for (byte b : d) hex.append(String.format(Locale.ROOT, "%02x", b));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }

    /** Summary of WCAG 2.3.1 flash-rate and pre-reader touch-target accessibility checks. */
    public record AccessibilityReport(boolean passed, double maxFlashesPerSecond, int minTargetPx, int minGapPx, List<String> violations) {
        /** Defensively copies {@code violations} into an unmodifiable list. */
        public AccessibilityReport {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }

        @Override
        public List<String> violations() {
            return List.copyOf(violations);
        }
    }

    /** Evaluates luminance flash frequency and touch target sizes/spacing against kid-UX safety limits. */
    public static AccessibilityReport evaluateKidUxSafety(double[] lum, double sampleRateHz, int[] targetsPx, int[] gapsPx) {
        Objects.requireNonNull(lum, "lum"); Objects.requireNonNull(targetsPx, "targetsPx"); Objects.requireNonNull(gapsPx, "gapsPx");
        if (!Double.isFinite(sampleRateHz) || sampleRateHz <= 0.0) throw new IllegalArgumentException("Invalid sampleRateHz");
        List<String> violations = new ArrayList<>();
        double flashHz = computeFlashRateHz(lum, sampleRateHz);
        if (flashHz > MAX_WCAG_FLASH_HZ) violations.add(String.format(Locale.ROOT, "WCAG 2.3.1 flash %.2f Hz > 3.0 Hz", flashHz));
        int minT = collectMinViolations(targetsPx, MIN_PRE_READER_TARGET_PX, "Target", violations);
        int minG = collectMinViolations(gapsPx, MIN_PRE_READER_GAP_PX, "Gap", violations);
        return new AccessibilityReport(violations.isEmpty(), flashHz, minT, minG, Collections.unmodifiableList(violations));
    }

    private static double computeFlashRateHz(double[] lum, double sampleRateHz) {
        for (double v : lum) {
            if (!Double.isFinite(v)) throw new IllegalArgumentException("Non-finite luminance value");
        }
        int trans = 0;
        for (int i = 1; i < lum.length; i++) {
            if (Math.abs(lum[i] - lum[i - 1]) >= 0.10 && Math.min(lum[i - 1], lum[i]) < 0.80) trans++;
        }
        return (trans / 2.0) / Math.max(1.0, lum.length / sampleRateHz);
    }

    private static int collectMinViolations(int[] values, int floor, String label, List<String> violations) {
        int min = Arrays.stream(values).min().orElse(0);
        for (int v : values) if (v < floor) violations.add(label + " " + v + " px < " + floor + " px");
        return min;
    }
}
