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
        double[] strobe = new double[13];
        for (int i = 0; i < strobe.length; i++) {
            strobe[i] = (i % 2 == 0) ? 0.05 : 0.95;
        }
        Assert.assertTrue(
                VrGlassesStereoAndSurvivalOracle.countWcagFlashesInOneSecond(strobe, 1.0 / 12.0) > 3,
                "strobe > 3Hz detected");
    }

    @Test
    public void steppedTerrainOneBlockStepUpIsSolvable() {
        int[][][] world = flatWorld();
        world[1][2][2] = 1; // 1-block hill at (2,2), standable at y=2
        Assert.assertTrue(
                VrGlassesStereoAndSurvivalOracle.proveSurvivalSpawnSolvable(world, 0, 1, 0, 2, 2, 2),
                "1-block step-up solvable");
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
    public void zeroEyeWidthIsRejected() {
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> VrGlassesStereoAndSurvivalOracle.computeAngularDisparityDeg(10.0, 0, 90.0));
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
