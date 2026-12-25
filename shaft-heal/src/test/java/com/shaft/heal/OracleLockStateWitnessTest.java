package com.shaft.heal;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.concurrent.atomic.AtomicInteger;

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
        Assert.assertFalse(OracleLockWitnessVerifier.acceptHeal(
                new OracleLockWitnessVerifier.StateWitness(OracleLockWitnessVerifier.Kind.DOM, true), true, -1));
        Assert.assertTrue(OracleLockWitnessVerifier.wouldFalseGreen(true, true));
        Assert.assertFalse(OracleLockWitnessVerifier.acceptHeal(
                new OracleLockWitnessVerifier.StateWitness(OracleLockWitnessVerifier.Kind.DOM, true), false, 1));
        Assert.assertEquals(OracleLockWitnessVerifier.parse(" "), OracleLockWitnessVerifier.Kind.DOM);
        Assert.assertEquals(OracleLockWitnessVerifier.parse("oculix"), OracleLockWitnessVerifier.Kind.OCULIX);
        Assert.assertEquals(OracleLockWitnessVerifier.parse("os_predicate"), OracleLockWitnessVerifier.Kind.OS_PREDICATE);
    }

    @Test
    public void boundedRepairLoopNeverExceedsTwoRetriesAndZeroFalseGreensOnD6() {
        AtomicInteger calls = new AtomicInteger();
        OracleLockWitnessVerifier.RepairOutcome recoveredOnSecond = OracleLockWitnessVerifier.verifyWithBoundedRepair(
                OracleLockWitnessVerifier.Kind.OCULIX,
                kind -> new OracleLockWitnessVerifier.StateWitness(kind, calls.get() >= 2),
                () -> true,
                attempt -> {
                    calls.incrementAndGet();
                    return true;
                });
        Assert.assertTrue(recoveredOnSecond.accepted());
        Assert.assertEquals(recoveredOnSecond.attemptsUsed(), 2);
        Assert.assertEquals(recoveredOnSecond.witnessKind(), OracleLockWitnessVerifier.Kind.OCULIX);

        AtomicInteger d6Repairs = new AtomicInteger();
        OracleLockWitnessVerifier.RepairOutcome d6Blocked = OracleLockWitnessVerifier.verifyWithBoundedRepair(
                OracleLockWitnessVerifier.Kind.DOM,
                kind -> new OracleLockWitnessVerifier.StateWitness(kind, true),
                () -> false,
                attempt -> {
                    d6Repairs.incrementAndGet();
                    return true;
                });
        Assert.assertFalse(d6Blocked.accepted());
        Assert.assertEquals(d6Repairs.get(), 0);
        Assert.assertEquals(d6Blocked.reason(), "D6_PRODUCT_ASSERTION_FAILED");

        AtomicInteger exhaustedCalls = new AtomicInteger();
        OracleLockWitnessVerifier.RepairOutcome exhausted = OracleLockWitnessVerifier.verifyWithBoundedRepair(
                OracleLockWitnessVerifier.Kind.OS_PREDICATE,
                kind -> new OracleLockWitnessVerifier.StateWitness(kind, false),
                () -> true,
                attempt -> {
                    exhaustedCalls.incrementAndGet();
                    return true;
                });
        Assert.assertFalse(exhausted.accepted());
        Assert.assertEquals(exhausted.attemptsUsed(), OracleLockWitnessVerifier.MAX_REPAIR_ATTEMPTS);
        Assert.assertEquals(exhaustedCalls.get(), 2);

        OracleLockWitnessVerifier.RepairOutcome unavailable = OracleLockWitnessVerifier.verifyWithBoundedRepair(
                null,
                kind -> new OracleLockWitnessVerifier.StateWitness(kind, false),
                () -> true,
                attempt -> false);
        Assert.assertFalse(unavailable.accepted());
        Assert.assertEquals(unavailable.reason(), "REPAIR_ACTION_UNAVAILABLE");

        OracleLockWitnessVerifier.RepairOutcome missing = OracleLockWitnessVerifier.verifyWithBoundedRepair(
                OracleLockWitnessVerifier.Kind.DOM, null, () -> true, null);
        Assert.assertFalse(missing.accepted());
        Assert.assertEquals(missing.reason(), "MISSING_WITNESS_OR_ASSERTION");
    }
}
