package com.shaft.coverage.journey;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;

public class CoverageMapDeriverUnitTest {
    private static CoverageTarget target(String journey, String view, String interaction, StateKind kind) {
        return new CoverageTarget(
                JourneyId.of(journey), ViewId.of(view), InteractionId.of(interaction), StateId.of(kind));
    }

    @Test
    public void unknownObservedTargetsStaySeparateFromUncoveredDeclaredTargets() {
        CoverageTarget declared = target("checkout", "cart", "pay", StateKind.SUCCESS);
        CoverageTarget observed = target("search", "results", "open", StateKind.SUCCESS);
        CoverageMap map = CoverageMapDeriver.derive(
                List.of(new DeclaredTarget(declared, true)),
                List.of(observed));
        Assert.assertTrue(map.covered().isEmpty());
        Assert.assertEquals(map.uncovered(), java.util.Set.of(declared));
        Assert.assertEquals(map.unknown(), java.util.Set.of(observed));
        Assert.assertTrue(map.unobservable().isEmpty());
    }

    @Test
    public void deduplicatesCatalogAndClassifiesUnobservableStateKindRegardlessOfFlag() {
        CoverageTarget duplicate = target("checkout", "cart", "pay", StateKind.SUCCESS);
        CoverageTarget unobservableState = target("checkout", "cart", "audit", StateKind.UNOBSERVABLE);
        CoverageMap map = CoverageMapDeriver.derive(
                List.of(
                        DeclaredTarget.observable(duplicate),
                        DeclaredTarget.unobservable(duplicate),
                        DeclaredTarget.observable(unobservableState)),
                List.of(duplicate));
        Assert.assertEquals(map.covered(), java.util.Set.of(duplicate));
        Assert.assertEquals(map.unobservable(), java.util.Set.of(unobservableState));
        Assert.assertTrue(map.uncovered().isEmpty());
        Assert.assertTrue(map.unknown().isEmpty());
    }

    @Test
    public void deriveRejectsNullInputsAndHandlesEmptyCollections() {
        Assert.expectThrows(NullPointerException.class, () -> CoverageMapDeriver.derive(null, List.of()));
        Assert.expectThrows(NullPointerException.class, () -> CoverageMapDeriver.derive(List.of(), (List<CoverageTarget>) null));
        CoverageMap empty = CoverageMapDeriver.derive(List.of(), List.of());
        Assert.assertTrue(empty.covered().isEmpty());
        Assert.assertTrue(empty.uncovered().isEmpty());
        Assert.assertTrue(empty.unknown().isEmpty());
        Assert.assertTrue(empty.unobservable().isEmpty());
    }
}
