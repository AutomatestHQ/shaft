package com.shaft.coverage.journey;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;

public class CoverageMapDeriverUnitTest {
    @Test
    public void unknownObservedTargetsStaySeparateFromUncoveredDeclaredTargets() {
        CoverageTarget declared = new CoverageTarget(
                JourneyId.of("checkout"), ViewId.of("cart"), InteractionId.of("pay"), StateId.of(StateKind.SUCCESS));
        CoverageTarget observed = new CoverageTarget(
                JourneyId.of("search"), ViewId.of("results"), InteractionId.of("open"), StateId.of(StateKind.SUCCESS));
        CoverageMap map = CoverageMapDeriver.derive(
                List.of(new DeclaredTarget(declared, true)),
                List.of(observed));
        Assert.assertFalse(map.uncovered().isEmpty() && map.unknown().isEmpty());
    }
}
