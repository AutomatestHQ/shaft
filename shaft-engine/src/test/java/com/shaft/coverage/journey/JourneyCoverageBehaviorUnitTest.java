package com.shaft.coverage.journey;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.time.Instant;
import java.util.List;

/**
 * Behavioral unit coverage for journey identity, observation, derivation, and baseline comparison.
 */
public class JourneyCoverageBehaviorUnitTest {

    private static CoverageTarget target(String journey, String view, String interaction, StateKind kind) {
        return new CoverageTarget(
                JourneyId.of(journey),
                ViewId.of(view),
                InteractionId.of(interaction),
                StateId.of(kind));
    }

    @Test
    public void stableIdentityStripsRetryDuplicateAndVolatilePathTokens() {
        Assert.assertEquals(StableIdentity.normalize(" Checkout-retry-2 "), "checkout");
        Assert.assertEquals(StableIdentity.normalize("/orders/123e4567-e89b-12d3-a456-426614174000?x=1"),
                "/orders/{id}");
        Assert.assertEquals(StableIdentity.normalize("/users/42/profile"), "/users/{id}/profile");
        Assert.expectThrows(NullPointerException.class, () -> StableIdentity.normalize(null));
        Assert.expectThrows(IllegalArgumentException.class, () -> StableIdentity.normalize("   "));
    }

    @Test
    public void observationRecorderCollapsesRetriesAndDeriverSeparatesUnknownAndUnobservable() {
        CoverageTarget loading = target("checkout", "/cart", "pay", StateKind.LOADING);
        CoverageTarget hidden = target("checkout", "/cart", "promo", StateKind.SUCCESS);
        CoverageTarget unknown = target("checkout", "/cart", "ghost", StateKind.UNKNOWN);

        ObservationRecorder recorder = new ObservationRecorder();
        recorder.record(new ExecutionObservation(loading, "first", Instant.parse("2026-01-01T00:00:00Z")));
        recorder.record(loading, "retry");
        Assert.assertEquals(recorder.hitCount(loading), 2);
        Assert.assertEquals(recorder.distinctCount(), 1);
        Assert.expectThrows(IllegalArgumentException.class, () -> recorder.record(null));

        CoverageMap map = CoverageMapDeriver.derive(
                List.of(DeclaredTarget.observable(loading), DeclaredTarget.unobservable(hidden)),
                recorder);
        Assert.assertTrue(map.covered().contains(loading));
        Assert.assertTrue(map.unobservable().contains(hidden));

        recorder.record(unknown, "unknown");
        CoverageMap withUnknown = CoverageMapDeriver.derive(
                List.of(DeclaredTarget.observable(loading)), recorder);
        Assert.assertTrue(withUnknown.unknown().contains(unknown));
        recorder.reset();
        Assert.assertEquals(recorder.distinctCount(), 0);
    }

    @Test
    public void baselineComparisonReportsReductionsSeparatelyFromAdditions() {
        CoverageTarget loading = target("checkout", "/cart", "pay", StateKind.LOADING);
        CoverageTarget success = target("checkout", "/cart", "pay", StateKind.SUCCESS);
        CoverageBaseline baseline = new CoverageBaseline("main", List.of(
                DeclaredTarget.observable(loading),
                DeclaredTarget.observable(success)));

        ObservationRecorder recorder = new ObservationRecorder();
        recorder.record(loading, "pr");
        CoverageTarget extra = target("checkout", "/cart", "coupon", StateKind.SUCCESS);
        recorder.record(extra, "new");

        BaselineComparison comparison = BaselineComparison.compare(baseline, recorder);
        Assert.assertTrue(comparison.hasReductions());
        Assert.assertTrue(comparison.reductions().contains(success));
        Assert.assertTrue(comparison.additions().contains(extra));
        Assert.expectThrows(IllegalArgumentException.class,
                () -> new BaselineComparison(" ", comparison.map(), comparison.reductions(),
                        comparison.additions(), true));
    }
}
