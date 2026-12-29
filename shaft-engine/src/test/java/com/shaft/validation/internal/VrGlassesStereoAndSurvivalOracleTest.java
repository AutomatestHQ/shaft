// SPDX-License-Identifier: Apache-2.0
package com.shaft.validation.internal;

import org.testng.Assert;
import org.testng.annotations.Test;

public class VrGlassesStereoAndSurvivalOracleTest {

    @Test
    public void disparity25PxAt1920And90DegIsKidSafe() {
        Assert.assertTrue(VrGlassesStereoAndSurvivalOracle.isDisparityKidSafe(25.0, 1920, 90.0), "25px safe");
    }

    @Test
    public void disparity60PxAt1920And90DegExceedsLimit() {
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.isDisparityKidSafe(60.0, 1920, 90.0), "60px unsafe");
    }

    @Test
    public void calmFadeTriggersZeroWcagFlashes() {
        double[] calm = {0.1, 0.15, 0.2, 0.25, 0.3, 0.35};
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(calm, 0.1), 0);
    }

    @Test
    public void sixHzStrobeExceedsWcagFlashLimit() {
        double[] strobe = strobeSamples(13);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(strobe, 1.0 / 12.0), 6);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(strobeSamples(3), 0.1), 1);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(strobeSamples(7), 1.0 / 6.0), 3);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(strobeSamples(9), 1.0 / 8.0), 4);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(strobeSamples(9), 1e-12), 4);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(strobeSamples(5), Double.NaN), 0);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(null, 0.1), 0);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(new double[]{0.5}, 0.1), 0);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(strobeSamples(5), 0.0), 0);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(strobeSamples(5), 1.5), 0);
        Assert.assertEquals(VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(
                new double[]{0.82, 0.98, 0.82, 0.98}, 0.1), 0);
        Assert.assertThrows(IllegalArgumentException.class,
                () -> VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(new double[]{0.1, Double.NaN}, 0.1));
    }

    @Test
    public void steppedTerrainOneBlockStepUpIsSolvable() {
        int[][][] world = flatWorld();
        world[1][2][2] = 1; // 1-block hill at (2,2), standable at y=2
        Assert.assertTrue(
                VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(world, 0, 1, 0, 2, 2, 2),
                "1-block step-up solvable");
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(null, 0, 1, 0, 0, 1, 0));
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(new int[2][1][1], 0, 1, 0, 0, 1, 0));
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(new int[3][][], 0, 1, 0, 0, 1, 0));
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(new int[3][0][], 0, 1, 0, 0, 1, 0));
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(new int[3][1][], 0, 1, 0, 0, 1, 0));
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(new int[3][1][0], 0, 1, 0, 0, 1, 0));
        int[][][] nullSlice = flatWorld();
        nullSlice[2] = null;
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(nullSlice, 0, 1, 0, 2, 1, 2));
        int[][][] wrongDepth = flatWorld();
        wrongDepth[2] = new int[2][4];
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(wrongDepth, 0, 1, 0, 2, 1, 2));
        int[][][] nullRow = flatWorld();
        nullRow[2][0] = null;
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(nullRow, 0, 1, 0, 2, 1, 2));
        int[][][] ragged = flatWorld();
        ragged[2][0] = new int[2];
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(ragged, 0, 1, 0, 2, 1, 2));
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(world, -1, 1, 0, 2, 2, 2));
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(world, 0, 1, 0, 2, 4, 2));
        // Step-down from elevated spawn succeeds when overhang is clear and fails when ceiling blocks jump/drop.
        Assert.assertTrue(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(world, 2, 2, 2, 0, 1, 0));
        int[][][] lowCeiling = flatWorld();
        lowCeiling[1][0][1] = 1;
        lowCeiling[3][0][0] = 1;
        lowCeiling[2][0][1] = 0;
        lowCeiling[2][1][0] = 1;
        lowCeiling[1][1][0] = 1;
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(lowCeiling, 0, 1, 0, 1, 2, 0));
        int[][][] blockedFeet = flatWorld();
        blockedFeet[1][0][1] = 1;
        blockedFeet[2][0][1] = 1;
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(blockedFeet, 0, 1, 0, 1, 1, 0));
        int[][][] blockedDrop = flatWorld();
        blockedDrop[1][0][0] = 1;
        blockedDrop[0][0][0] = 1;
        blockedDrop[3][0][1] = 1;
        blockedDrop[2][0][1] = 1;
        blockedDrop[3][1][0] = 1;
        blockedDrop[2][1][0] = 1;
        Assert.assertFalse(VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(blockedDrop, 0, 2, 0, 1, 1, 0));
    }

    @Test
    public void lavaMoatBlocksReachability() {
        int[][][] world = flatWorld();
        world[1][2][2] = 1;
        for (int x = 0; x < 4; x++) {
            world[0][1][x] = 2;
        }
        Assert.assertFalse(
                VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(world, 0, 1, 0, 2, 2, 2),
                "lava moat unsolvable");
    }

    @Test
    public void zeroEyeWidthAndNanHfovAreRejected() {
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> VrGlassesStereoAndSurvivalOracle.computeAngularDisparityDeg(10.0, 0, 90.0));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> VrGlassesStereoAndSurvivalOracle.computeAngularDisparityDeg(10.0, 1920, Double.NaN));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> VrGlassesStereoAndSurvivalOracle.computeAngularDisparityDeg(10.0, 1920, 0.0));
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> VrGlassesStereoAndSurvivalOracle.computeAngularDisparityDeg(10.0, 1920, 179.0));
    }

    private static double[] strobeSamples(int len) {
        double[] strobe = new double[len];
        for (int i = 0; i < strobe.length; i++) {
            strobe[i] = (i % 2 == 0) ? 0.05 : 0.95;
        }
        return strobe;
    }

    private static int[][][] flatWorld() {
        int[][][] world = new int[5][4][4];
        for (int z = 0; z < 4; z++) {
            for (int x = 0; x < 4; x++) {
                world[0][z][x] = 1;
            }
        }
        return world;
    }
}
