package com.shaft.heal;

import org.testng.Assert;
import org.testng.annotations.Test;

public class OracleLockStateWitnessTest {
    @Test
    public void missingWitnessOrProductBugFailsClosedAndRetriesAreBounded() {
        Assert.assertFalse(OracleLockWitnessVerifier.acceptHeal(null, true, 0));
        Assert.assertFalse(OracleLockWitnessVerifier.acceptHeal(
                new OracleLockWitnessVerifier.StateWitness(OracleLockWitnessVerifier.Kind.DOM, false), true, 0));
        Assert.assertFalse(OracleLockWitnessVerifier.acceptHeal(
                new OracleLockWitnessVerifier.StateWitness(OracleLockWitnessVerifier.Kind.DOM, true), false, 0));
        Assert.assertTrue(OracleLockWitnessVerifier.acceptHeal(
                new OracleLockWitnessVerifier.StateWitness(OracleLockWitnessVerifier.Kind.OCULIX, true), true, 2));
        Assert.assertFalse(OracleLockWitnessVerifier.acceptHeal(
                new OracleLockWitnessVerifier.StateWitness(OracleLockWitnessVerifier.Kind.OS_PREDICATE, true), true, 3));
        Assert.assertTrue(OracleLockWitnessVerifier.wouldFalseGreen(true, true));
        Assert.assertFalse(OracleLockWitnessVerifier.acceptHeal(
                new OracleLockWitnessVerifier.StateWitness(OracleLockWitnessVerifier.Kind.DOM, true), false, 1));
    }
}
