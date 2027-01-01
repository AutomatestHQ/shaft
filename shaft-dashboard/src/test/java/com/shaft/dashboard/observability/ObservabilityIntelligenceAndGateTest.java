package com.shaft.dashboard.observability;

import com.shaft.dashboard.observability.ObservabilityIntelligenceEngine.DefectCategory;
import com.shaft.dashboard.observability.ObservabilityIntelligenceEngine.DefectRule;
import com.shaft.dashboard.observability.ObservabilityIntelligenceEngine.FailureRecord;
import com.shaft.dashboard.observability.ObservabilityIntelligenceEngine.MatchMode;
import com.shaft.dashboard.observability.ObservabilityIntelligenceEngine.RunOutcome;
import com.shaft.dashboard.observability.QuarantineAndQualityGateGovernor.QualityGatePolicy;
import com.shaft.dashboard.observability.QuarantineAndQualityGateGovernor.QuarantinePolicy;
import com.shaft.dashboard.observability.QuarantineAndQualityGateGovernor.QuarantineState;
import com.shaft.dashboard.observability.QuarantineAndQualityGateGovernor.RunMetrics;
import com.shaft.dashboard.observability.QuarantineAndQualityGateGovernor.TestDuration;
import com.shaft.dashboard.observability.QuarantineAndQualityGateGovernor.TestHealthInput;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic JUnit 5 assertion suite for SDB-SHF-E3 (#8864).
 */
class ObservabilityIntelligenceAndGateTest {

    @Test
    void errorFingerprintingParetoClusteringFlakeScoringSmartTagsAndDefectRules() {
        String fp1 = ObservabilityIntelligenceEngine.errorFingerprint(
                "Timeout at 2026-12-30T10:11:12Z id=12345678-1234-1234-1234-1234567890ab addr=0x7fff12 http://localhost:8080/api/99999 /home/alice/repo",
                "at com.shaft.App.login(App.java:42)\nat java.base/java.lang.Thread.run(Thread.java:833)\n"
                        + "at com.shaft.B.f1(B.java:1)\nat com.shaft.B.f2(B.java:2)\nat com.shaft.B.f3(B.java:3)\n"
                        + "at com.shaft.B.f4(B.java:4)\nat com.shaft.B.f5(B.java:5)");
        String fp2 = ObservabilityIntelligenceEngine.errorFingerprint(
                "Timeout at 2026-12-31T22:23:24Z id=aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee addr=0x123456 http://localhost:9090/api/11111 /Users/bob/repo",
                "at com.shaft.App.login(App.java:42)\nat org.testng.internal.Invoker.invoke(Invoker.java:1)\n"
                        + "at com.shaft.B.f1(B.java:1)\nat com.shaft.B.f2(B.java:2)\nat com.shaft.B.f3(B.java:3)\n"
                        + "at com.shaft.B.f4(B.java:4)\nat com.shaft.B.f6(B.java:6)");
        assertEquals(16, fp1.length());
        assertEquals(fp1, fp2);
        String norm = ObservabilityIntelligenceEngine.normalizeErrorText("Error /home/u/x", "at com.shaft.A.b(A.java:1)");
        assertTrue(norm.contains("<ws>"));
        assertEquals("Er", norm.subSequence(0, 2).toString());

        assertTrue(ObservabilityIntelligenceEngine.clusterFailures(List.of()).isEmpty());
        var clusters = ObservabilityIntelligenceEngine.clusterFailures(List.of(
                new FailureRecord("t1", "Error A 1234", ""),
                new FailureRecord("t2", "Error A 5678", ""),
                new FailureRecord("t3", "Error B", "")));
        assertEquals(2, clusters.size());
        assertEquals(2, clusters.getFirst().count());
        assertTrue(Math.abs(clusters.getFirst().pctOfFailures() - (200.0 / 3.0)) < 0.01);

        var emptyFlake = ObservabilityIntelligenceEngine.scoreFlake(List.of());
        assertEquals(0, emptyFlake.effectiveRuns());
        assertEquals(1.0 / 20.0, emptyFlake.betaPosteriorFailProb(), 1e-9);

        var flake = ObservabilityIntelligenceEngine.scoreFlake(List.of(
                new RunOutcome("sha1", "r1", true, 20, 12), // burst -> ignored
                new RunOutcome("sha2", "r2", false, 20, 0),
                new RunOutcome("sha2", "r3", true, 20, 1)));
        assertTrue(flake.infraBurstSuspected());
        assertTrue(flake.sameCommitConflict());
        assertEquals(2, flake.effectiveRuns());
        assertEquals(1, flake.effectiveFailures());
        assertEquals(0.25, flake.ewmaFlake(), 1e-9);
        assertEquals((1.0 + 1.0) / (1.0 + 19.0 + 2.0), flake.betaPosteriorFailProb(), 1e-9);

        Set<String> tags = ObservabilityIntelligenceEngine.computeSmartTags(flake, true, true, 500.0, 300.0);
        assertTrue(tags.containsAll(Set.of("is_flaky", "is_new_failure", "is_perf_anomaly")));

        var alwaysFail = ObservabilityIntelligenceEngine.scoreFlake(List.of(
                new RunOutcome("s1", "r1", true, 10, 1),
                new RunOutcome("s2", "r2", true, 10, 1),
                new RunOutcome("s3", "r3", true, 10, 1)));
        Set<String> alwaysTags = ObservabilityIntelligenceEngine.computeSmartTags(alwaysFail, false, true, 100.0, 300.0);
        assertTrue(alwaysTags.containsAll(Set.of("is_always_failing", "is_recovered")));

        List<DefectRule> rules = List.of(
                new DefectRule("R-CLOSED", DefectCategory.PB, MatchMode.LITERAL_CONTAINS, "timeout", true),
                new DefectRule("R-REGEX", DefectCategory.SI, MatchMode.REGEX, "time.*out", false),
                new DefectRule("R-LIT", DefectCategory.AB, MatchMode.LITERAL_CONTAINS, "timeout", false));
        var litMatch = ObservabilityIntelligenceEngine.matchDefectRule("element timeout reached", rules);
        assertEquals("R-LIT", litMatch.ruleId());
        assertEquals(DefectCategory.AB, litMatch.category());

        var regexMatch = ObservabilityIntelligenceEngine.matchDefectRule("time---out reached", rules);
        assertEquals("R-REGEX", regexMatch.ruleId());
        assertEquals(DefectCategory.SI, regexMatch.category());

        var defaultMatch = ObservabilityIntelligenceEngine.matchDefectRule("unmatched", rules);
        assertEquals("DEFAULT-TI", defaultMatch.ruleId());
        assertEquals(DefectCategory.TI, defaultMatch.category());
        assertEquals("DEFAULT-TI", ObservabilityIntelligenceEngine.matchDefectRule(null, rules).ruleId());

        List<DefectRule> badRules = List.of(
                new DefectRule("R-BLANK", DefectCategory.PB, MatchMode.LITERAL_CONTAINS, "", false),
                new DefectRule("R-BAD-REGEX", DefectCategory.SI, MatchMode.REGEX, "[unclosed", false),
                new DefectRule("R-REDOS", DefectCategory.SI, MatchMode.REGEX, "(a+)+$", false));
        assertEquals("DEFAULT-TI", ObservabilityIntelligenceEngine.matchDefectRule(
                "a".repeat(40) + "!", badRules).ruleId());
    }

    @Test
    void quarantineStateMachineCiExitCodeQualityGateAndLptShards() {
        var alwaysQ = QuarantineAndQualityGateGovernor.evaluateQuarantine(
                new TestHealthInput("t0", QuarantinePolicy.ALWAYS_QUARANTINE, QuarantineState.ACTIVE,
                        1, 0.0, 0.0, false, 0, 0));
        assertEquals(QuarantineState.QUARANTINED, alwaysQ.nextState());

        var autoQ = QuarantineAndQualityGateGovernor.evaluateQuarantine(
                new TestHealthInput("t1", QuarantinePolicy.AUTO, QuarantineState.ACTIVE,
                        40, 0.15, 0.25, false, 0, 0));
        assertEquals(QuarantineState.QUARANTINED, autoQ.nextState());

        var healthy = QuarantineAndQualityGateGovernor.evaluateQuarantine(
                new TestHealthInput("t1b", QuarantinePolicy.AUTO, QuarantineState.ACTIVE,
                        5, 0.0, 0.0, false, 5, 1));
        assertEquals(QuarantineState.ACTIVE, healthy.nextState());

        var neverQ = QuarantineAndQualityGateGovernor.evaluateQuarantine(
                new TestHealthInput("t2", QuarantinePolicy.NEVER_QUARANTINE, QuarantineState.ACTIVE,
                        40, 0.50, 0.50, false, 0, 0));
        assertEquals(QuarantineState.ACTIVE, neverQ.nextState());

        var stayQ = QuarantineAndQualityGateGovernor.evaluateQuarantine(
                new TestHealthInput("t3a", QuarantinePolicy.AUTO, QuarantineState.QUARANTINED,
                        50, 0.10, 0.10, false, 5, 1));
        assertEquals(QuarantineState.QUARANTINED, stayQ.nextState());

        var releaseQ = QuarantineAndQualityGateGovernor.evaluateQuarantine(
                new TestHealthInput("t3", QuarantinePolicy.AUTO, QuarantineState.QUARANTINED,
                        50, 0.10, 0.10, false, 10, 2));
        assertEquals(QuarantineState.ACTIVE, releaseQ.nextState());

        assertEquals(2, QuarantineAndQualityGateGovernor.resolveCiExitCode(0, 0));
        assertEquals(1, QuarantineAndQualityGateGovernor.resolveCiExitCode(10, 1));
        assertEquals(0, QuarantineAndQualityGateGovernor.resolveCiExitCode(10, 0));

        var gate = QuarantineAndQualityGateGovernor.evaluateQualityGate(
                new QualityGatePolicy(10, 0, 0, 99.0, 0, 10.0, false),
                new RunMetrics(8, 1, 1, 87.5, 2, 15.0));
        assertFalse(gate.passed());
        assertEquals(6, gate.violations().size());

        var fastFailGate = QuarantineAndQualityGateGovernor.evaluateQualityGate(
                new QualityGatePolicy(10, 0, 0, 99.0, 0, 10.0, true),
                new RunMetrics(8, 1, 1, 87.5, 2, 15.0));
        assertFalse(fastFailGate.passed());
        assertEquals(1, fastFailGate.violations().size());

        var passingGate = QuarantineAndQualityGateGovernor.evaluateQualityGate(
                new QualityGatePolicy(5, 1, 1, 80.0, 1, 20.0, true),
                new RunMetrics(10, 0, 0, 100.0, 0, 2.0));
        assertTrue(passingGate.passed());

        var nanGate = QuarantineAndQualityGateGovernor.evaluateQualityGate(
                new QualityGatePolicy(0, 1, 1, 80.0, 1, 20.0, false),
                new RunMetrics(1, 0, 0, Double.NaN, 0, Double.NaN));
        assertFalse(nanGate.passed());
        assertEquals(2, nanGate.violations().size());

        assertThrows(IllegalArgumentException.class,
                () -> QuarantineAndQualityGateGovernor.packLptShards(List.of(), 0));
        var plan = QuarantineAndQualityGateGovernor.packLptShards(List.of(
                new TestDuration("a", 10),
                new TestDuration("b", 10),
                new TestDuration("c", 5),
                new TestDuration("d", 5)), 2);
        assertEquals(15.0, plan.makespan(), 1e-9);
        assertEquals(1.0, plan.lir(), 1e-9);
        assertEquals(2, plan.loads().length);
        assertEquals(1.0, QuarantineAndQualityGateGovernor.packLptShards(null, 2).lir(), 1e-9);
        var nanPlan = QuarantineAndQualityGateGovernor.packLptShards(List.of(new TestDuration("x", Double.NaN)), 2);
        assertTrue(Double.isFinite(nanPlan.makespan()) && Double.isFinite(nanPlan.lir()));
    }
}
