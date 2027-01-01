package com.shaft.dashboard.observability;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Hybrid Quarantine State Machine, fail-safe CI exit code resolver,
 * Quality Gate evaluator, and LPT static shard bin-packer.
 */
public final class QuarantineAndQualityGateGovernor {
    /** Per-test quarantine governance policy. */
    public enum QuarantinePolicy {
        AUTO, ALWAYS_QUARANTINE, NEVER_QUARANTINE
    }

    /** Lifecycle state of a test in the quarantine state machine. */
    public enum QuarantineState {
        ACTIVE, QUARANTINED
    }

    /** Input metrics driving a single quarantine transition decision. */
    public record TestHealthInput(
            String testId,
            QuarantinePolicy policy,
            QuarantineState currentState,
            int runs30d,
            double failRate30d,
            double ewmaFlake,
            boolean alwaysFailing,
            int consecutivePasses,
            int distinctPassRuns
    ) {
    }

    /** Evaluated next quarantine state and human-readable transition reason. */
    public record QuarantineDecision(String testId, QuarantineState nextState, String reason) {
    }

    /** Six-metric release/CI quality gate policy thresholds. */
    public record QualityGatePolicy(
            int minTestsCount,
            int maxFailures,
            int maxNewFailures,
            double minSuccessRate,
            int maxUnreviewedHeals,
            double maxDurationP95DeltaPct,
            boolean fastFail
    ) {
    }

    /** Observed execution metrics evaluated against a {@link QualityGatePolicy}. */
    public record RunMetrics(
            int totalTests,
            int failures,
            int newFailures,
            double successRate,
            int unreviewedHeals,
            double durationP95DeltaPct
    ) {
    }

    /** Outcome of quality gate evaluation with explicit violation messages. */
    public record GateResult(boolean passed, List<String> violations) {
    }

    /** Historical test duration input for LPT shard bin-packing. */
    public record TestDuration(String testId, double durationMs) {
    }

    /** Balanced LPT shard allocation with makespan, ideal load, and Load Imbalance Ratio (LIR). */
    @SuppressWarnings("ArrayRecordComponent")
    public record ShardPlan(List<List<String>> shards, double[] loads, double makespan, double ideal, double lir) {
        /** Canonical constructor defensively cloning {@code loads}. */
        public ShardPlan {
            loads = loads.clone();
        }

        @Override
        public double[] loads() {
            return loads.clone();
        }
    }

    private QuarantineAndQualityGateGovernor() {
    }

    /** Evaluates the hybrid auto-quarantine / auto-unquarantine state machine. */
    public static QuarantineDecision evaluateQuarantine(TestHealthInput in) {
        if (in.policy() == QuarantinePolicy.ALWAYS_QUARANTINE) {
            return new QuarantineDecision(in.testId(), QuarantineState.QUARANTINED, "POLICY_ALWAYS_QUARANTINE");
        }
        if (in.policy() == QuarantinePolicy.NEVER_QUARANTINE) {
            return new QuarantineDecision(in.testId(), QuarantineState.ACTIVE, "POLICY_NEVER_QUARANTINE");
        }
        if (in.currentState() == QuarantineState.QUARANTINED) {
            if (in.consecutivePasses() >= 10 && in.distinctPassRuns() >= 2) {
                return new QuarantineDecision(in.testId(), QuarantineState.ACTIVE, "AUTO_UNQUARANTINE_CLEAN_PASSES");
            }
            return new QuarantineDecision(in.testId(), QuarantineState.QUARANTINED, "REMAIN_QUARANTINED");
        }
        boolean autoTrip = !in.alwaysFailing()
                && in.runs30d() >= 30
                && in.failRate30d() >= 0.10
                && in.ewmaFlake() >= 0.20;
        if (autoTrip) {
            return new QuarantineDecision(in.testId(), QuarantineState.QUARANTINED, "AUTO_QUARANTINE_FLAKY");
        }
        return new QuarantineDecision(in.testId(), QuarantineState.ACTIVE, "ACTIVE_HEALTHY");
    }

    /**
     * Fail-safe CI exit code: non-zero ({@code 2}) when {@code executedTests <= 0} so crashed builds never mask as green.
     */
    public static int resolveCiExitCode(int executedTests, int unquarantinedFailures) {
        if (executedTests <= 0) {
            return 2;
        }
        return unquarantinedFailures > 0 ? 1 : 0;
    }

    /** Evaluates all six quality gate thresholds with optional {@code fastFail} short-circuiting. */
    public static GateResult evaluateQualityGate(QualityGatePolicy policy, RunMetrics metrics) {
        List<String> checks = List.of(
                metrics.totalTests() < policy.minTestsCount()
                        ? "minTestsCount violated: " + metrics.totalTests() + " < " + policy.minTestsCount() : "",
                metrics.failures() > policy.maxFailures()
                        ? "maxFailures violated: " + metrics.failures() + " > " + policy.maxFailures() : "",
                metrics.newFailures() > policy.maxNewFailures()
                        ? "maxNewFailures violated: " + metrics.newFailures() + " > " + policy.maxNewFailures() : "",
                !Double.isFinite(metrics.successRate()) || metrics.successRate() < policy.minSuccessRate()
                        ? "minSuccessRate violated: " + metrics.successRate() + " < " + policy.minSuccessRate() : "",
                metrics.unreviewedHeals() > policy.maxUnreviewedHeals()
                        ? "maxUnreviewedHeals violated: " + metrics.unreviewedHeals() + " > " + policy.maxUnreviewedHeals() : "",
                !Double.isFinite(metrics.durationP95DeltaPct()) || metrics.durationP95DeltaPct() > policy.maxDurationP95DeltaPct()
                        ? "maxDurationP95DeltaPct violated: " + metrics.durationP95DeltaPct() + " > " + policy.maxDurationP95DeltaPct() : ""
        );
        return collectViolations(checks, policy.fastFail());
    }

    private static GateResult collectViolations(List<String> candidates, boolean fastFail) {
        List<String> violations = new ArrayList<>();
        for (String msg : candidates) {
            if (msg.isEmpty()) {
                continue;
            }
            violations.add(msg);
            if (fastFail) {
                return new GateResult(false, List.copyOf(violations));
            }
        }
        return new GateResult(violations.isEmpty(), List.copyOf(violations));
    }

    /**
     * Longest Processing Time First (LPT) static shard bin-packer.
     */
    public static ShardPlan packLptShards(@Nullable List<TestDuration> tests, int shardCount) {
        if (shardCount < 1) {
            throw new IllegalArgumentException("shardCount must be >= 1");
        }
        List<List<String>> shards = new ArrayList<>(shardCount);
        double[] loads = new double[shardCount];
        for (int i = 0; i < shardCount; i++) {
            shards.add(new ArrayList<>());
        }
        List<TestDuration> sorted = new ArrayList<>();
        if (tests != null) {
            for (TestDuration td : tests) {
                double safeDur = Double.isFinite(td.durationMs()) ? Math.max(0.0, td.durationMs()) : 0.0;
                sorted.add(new TestDuration(td.testId(), safeDur));
            }
        }
        sorted.sort(Comparator.comparingDouble(TestDuration::durationMs).reversed()
                .thenComparing(TestDuration::testId));
        double total = 0.0;
        for (TestDuration td : sorted) {
            int minIdx = 0;
            for (int i = 1; i < shardCount; i++) {
                if (loads[i] < loads[minIdx]) {
                    minIdx = i;
                }
            }
            double d = td.durationMs();
            shards.get(minIdx).add(td.testId());
            loads[minIdx] += d;
            total += d;
        }
        double makespan = Arrays.stream(loads).max().orElse(0.0);
        double ideal = total / shardCount;
        double lir = ideal > 0.0 ? (makespan / ideal) : 1.0;
        List<List<String>> frozenShards = shards.stream().map(List::copyOf).toList();
        return new ShardPlan(frozenShards, loads, makespan, ideal, lir);
    }
}
