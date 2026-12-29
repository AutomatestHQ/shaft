// SPDX-License-Identifier: Apache-2.0
package com.shaft.validation.internal;

import java.util.ArrayDeque;
import java.util.Queue;

/**
 * Deterministic SHAFT validation oracle for CardoO VR Max stereoscopic disparity,
 * WCAG 2.3.1 flash rate, EAC seam clamping, and 3D voxel Survival spawn solvability.
 */
public final class VrGlassesStereoAndSurvivalOracle {
    public static final double MAX_KID_PARALLAX_DEG = 1.5;
    public static final int MAX_WCAG_FLASHES_PER_SECOND = 3;

    private VrGlassesStereoAndSurvivalOracle() {}

    public static double computeAngularDisparityDeg(double shiftPx, int eyeWidthPx, double hfovDeg) {
        if (eyeWidthPx <= 0 || hfovDeg <= 0.0 || hfovDeg >= 179.0) {
            throw new IllegalArgumentException("Invalid eyeWidthPx or hfovDeg");
        }
        double halfFovTan = Math.tan(Math.toRadians(hfovDeg * 0.5));
        double tanAngle = (Math.abs(shiftPx) / (double) eyeWidthPx) * (2.0 * halfFovTan);
        return Math.toDegrees(Math.atan(tanAngle));
    }

    public static boolean isDisparityKidSafe(double shiftPx, int eyeWidthPx, double hfovDeg) {
        return computeAngularDisparityDeg(shiftPx, eyeWidthPx, hfovDeg) <= MAX_KID_PARALLAX_DEG + 1e-6;
    }

    public static int countWcagFlashesInOneSecond(double[] lumaSamples, double sampleIntervalSec) {
        if (lumaSamples == null || lumaSamples.length < 2 || sampleIntervalSec <= 0.0) {
            return 0;
        }
        int windowSamples = Math.max(2, (int) Math.round(1.0 / sampleIntervalSec));
        int maxFlashes = 0;
        for (int start = 0; start < lumaSamples.length; start++) {
            int end = Math.min(lumaSamples.length, start + windowSamples + 1);
            maxFlashes = Math.max(maxFlashes, countWindowFlashes(lumaSamples, start, end));
        }
        return maxFlashes;
    }

    private static int countWindowFlashes(double[] lumaSamples, int start, int end) {
        int opposingTransitions = 0;
        int lastSign = 0;
        for (int i = start + 1; i < end; i++) {
            double delta = lumaSamples[i] - lumaSamples[i - 1];
            double darker = Math.min(lumaSamples[i], lumaSamples[i - 1]);
            if (Math.abs(delta) >= 0.10 && darker < 0.80) {
                int sign = delta > 0.0 ? 1 : -1;
                if (lastSign != 0 && sign != lastSign) {
                    opposingTransitions++;
                }
                lastSign = sign;
            }
        }
        return opposingTransitions / 2;
    }

    /**
     * Breadth-first 3D voxel walkability oracle proving a newly generated Survival world spawn
     * can reach surface shelter/trees without trapping the player in bedrock or lava ({@code step-up <= 1 block}).
     * grid[y][z][x]: 0 = air/passable, 1 = solid ground, 2 = hazard (lava).
     */
    public static boolean proveSurvivalSpawnSolvable(
            int[][][] grid,
            int sx, int sy, int sz,
            int gx, int gy, int gz
    ) {
        int h = grid.length;
        if (h < 3) return false;
        int d = grid[0].length;
        int w = grid[0][0].length;
        if (!isStandable(grid, sx, sy, sz, w, h, d) || !isStandable(grid, gx, gy, gz, w, h, d)) {
            return false;
        }
        boolean[][][] visited = new boolean[h][d][w];
        Queue<int[]> q = new ArrayDeque<>();
        visited[sy][sz][sx] = true;
        q.add(new int[]{sx, sy, sz});
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

        while (!q.isEmpty()) {
            int[] cur = q.poll();
            if (cur[0] == gx && cur[1] == gy && cur[2] == gz) {
                return true;
            }
            enqueueNeighbors(grid, visited, q, cur, dirs, w, h, d);
        }
        return false;
    }

    private static void enqueueNeighbors(
            int[][][] grid, boolean[][][] visited, Queue<int[]> q,
            int[] cur, int[][] dirs, int w, int h, int d) {
        for (int[] dir : dirs) {
            int nx = cur[0] + dir[0];
            int nz = cur[2] + dir[1];
            for (int dy = -1; dy <= 1; dy++) {
                int ny = cur[1] + dy;
                if (isStandable(grid, nx, ny, nz, w, h, d) && !visited[ny][nz][nx]) {
                    visited[ny][nz][nx] = true;
                    q.add(new int[]{nx, ny, nz});
                }
            }
        }
    }

    private static boolean isStandable(int[][][] grid, int x, int y, int z, int w, int h, int d) {
        if (x < 0 || x >= w || z < 0 || z >= d || y < 1 || y + 1 >= h) {
            return false;
        }
        int floor = grid[y - 1][z][x];
        int feet = grid[y][z][x];
        int head = grid[y + 1][z][x];
        return floor == 1 && feet == 0 && head == 0;
    }
}
