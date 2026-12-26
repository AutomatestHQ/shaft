package com.shaft.mcp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 observability ontology and causal E2E failure RCA oracle for shaft-mcp.
 * Zero external dependencies; zero copied lines from unlicensed third-party repositories.
 */
public final class ObservabilityOntologyRcaOracle {

    public static final String ONTOLOGY_SEMVER = "1.0.0";
    public static final long FAST_HORIZON_MS = 10L * 60L * 1000L;
    public static final long SLOW_HORIZON_MS = 6L * 60L * 60L * 1000L;
    public static final int DEFAULT_MAX_FAN_OUT = 25;
    public static final double DEFAULT_MAD_FLOOR = 1.0e-6d;
    public static final double DEFAULT_LAPLACE_PRIOR = 1.0d;
    public static final double DEFAULT_REJECTED_PENALTY = 0.25d;

    public static final Set<String> NAMESPACES = Set.of(
            "obo_inc", "obo_chg", "obo_dep", "obo_cfg", "obo_log", "obo_met", "obo_dom",
            "obo_net", "obo_cat", "obo_own", "obo_evi", "obo_hyp", "obo_fly", "obo_sh"
    );

    private static final Set<String> GENERIC_SERVICE_TYPES = Set.of(
            "service", "unknown", "generic", "app", "system", "target", "n/a", "none"
    );

    public enum SignalKind {
        WEBDRIVER_DOM_FAILURE,
        HTTP_GRAPHQL_ERROR,
        CONSOLE_LOG,
        SUT_DEPLOY_EVENT,
        SUT_CONFIG_CHANGE,
        SUT_LATENCY_DRIFT,
        SUITE_OWNERSHIP,
        CANARY_FUTURE_FACT
    }

    public record TriClock(long occurredEpochMs, long ingestedEpochMs, long availableEpochMs) {
        public TriClock {
            if (occurredEpochMs < 0L || ingestedEpochMs < 0L || availableEpochMs < 0L) {
                throw new IllegalArgumentException("TriClock timestamps must be non-negative");
            }
            if (ingestedEpochMs < occurredEpochMs) {
                throw new IllegalArgumentException("ingestedEpochMs must be >= occurredEpochMs");
            }
            if (availableEpochMs < ingestedEpochMs) {
                throw new IllegalArgumentException("availableEpochMs must be >= ingestedEpochMs");
            }
        }
    }

    public record RawFact(
            @Nullable String evidenceId,
            @Nullable String namespace,
            @Nullable SignalKind kind,
            @Nullable String targetId,
            @Nullable String targetType,
            @Nullable String summary,
            @Nullable Object confidenceRaw,
            @Nullable TriClock clock,
            List<String> affectedTargets,
            double metricValue
    ) {
        public RawFact {
            affectedTargets = affectedTargets == null ? List.of() : List.copyOf(affectedTargets);
        }
    }

    public record ValidatedFact(
            String evidenceId,
            String namespace,
            SignalKind kind,
            String targetId,
            String targetType,
            String summary,
            double confidence,
            TriClock clock,
            List<String> affectedTargets,
            double metricValue
    ) {
        public ValidatedFact {
            affectedTargets = List.copyOf(affectedTargets);
        }
    }

    public record ShaclViolation(String evidenceId, String ruleCode, String message) {}

    public record ShaclGateResult(
            List<ValidatedFact> accepted,
            List<ShaclViolation> violations
    ) {
        public ShaclGateResult {
            accepted = List.copyOf(accepted);
            violations = List.copyOf(violations);
        }
    }

    public record CatalogEntry(
            String targetId,
            String targetType,
            String ownerTeam,
            long validFromMs,
            long validToMs
    ) {
        public CatalogEntry {
            Objects.requireNonNull(targetId, "targetId");
            Objects.requireNonNull(targetType, "targetType");
            Objects.requireNonNull(ownerTeam, "ownerTeam");
            if (validFromMs < 0L || validToMs < validFromMs) {
                throw new IllegalArgumentException("Invalid catalog validity range");
            }
        }

        public boolean isActiveAt(long epochMs) {
            return epochMs >= validFromMs && epochMs <= validToMs;
        }
    }

    public record UnregisteredCandidate(String targetId, String evidenceId, String reason) {}

    public record RankedHypothesis(
            String hypothesisId,
            String targetId,
            String horizon,
            double causalScore,
            double flywheelLift,
            double combinedScore,
            boolean suppressedByNegativeMemory,
            List<String> evidenceIds
    ) {
        public RankedHypothesis {
            evidenceIds = List.copyOf(evidenceIds);
        }
    }

    public record RejectedHypothesis(String patternKey, String targetId, long rejectedEpochMs, String reason) {}

    public record FlywheelStats(int approvedCount, int rejectedCount, int totalDeploysInWindow) {
        public FlywheelStats {
            if (approvedCount < 0 || rejectedCount < 0 || totalDeploysInWindow < 0) {
                throw new IllegalArgumentException("FlywheelStats counts must be non-negative");
            }
        }
    }

    public record AsOfFactBundle(
            String ontologySemVer,
            long t0EpochMs,
            List<ValidatedFact> visibleFacts,
            List<UnregisteredCandidate> quarantinedCandidates,
            List<RankedHypothesis> rankedHypotheses,
            Set<String> allowedEvidenceIds,
            List<String> canaryIdsPlanted,
            Map<String, Double> targetBaselineMedians,
            Map<String, Double> targetMadFloors
    ) {
        public AsOfFactBundle {
            visibleFacts = List.copyOf(visibleFacts);
            quarantinedCandidates = List.copyOf(quarantinedCandidates);
            rankedHypotheses = List.copyOf(rankedHypotheses);
            allowedEvidenceIds = Set.copyOf(allowedEvidenceIds);
            canaryIdsPlanted = List.copyOf(canaryIdsPlanted);
            targetBaselineMedians = Map.copyOf(targetBaselineMedians);
            targetMadFloors = Map.copyOf(targetMadFloors);
        }
    }

    public record CitationVerificationResult(
            boolean allVerified,
            List<String> verifiedIds,
            List<String> hallucinatedIds
    ) {
        public CitationVerificationResult {
            verifiedIds = List.copyOf(verifiedIds);
            hallucinatedIds = List.copyOf(hallucinatedIds);
        }
    }

    private final int maxFanOut;
    private final double madFloor;

    public ObservabilityOntologyRcaOracle() {
        this(DEFAULT_MAX_FAN_OUT, DEFAULT_MAD_FLOOR);
    }

    public ObservabilityOntologyRcaOracle(int maxFanOut, double madFloor) {
        if (maxFanOut <= 0) {
            throw new IllegalArgumentException("maxFanOut must be positive");
        }
        if (!Double.isFinite(madFloor) || madFloor <= 0.0d) {
            throw new IllegalArgumentException("madFloor must be finite and positive");
        }
        this.maxFanOut = maxFanOut;
        this.madFloor = madFloor;
    }

    public static boolean checkSemVerCompatible(@Nullable String requiredSemVer, @Nullable String candidateSemVer) {
        int[] req = parseSemVer(requiredSemVer);
        int[] cand = parseSemVer(candidateSemVer);
        if (req == null || cand == null) {
            return false;
        }
        if (req[0] != cand[0]) {
            return false;
        }
        if (req[0] == 0) {
            return cand[1] == req[1] && cand[2] >= req[2];
        }
        return cand[1] > req[1] || (cand[1] == req[1] && cand[2] >= req[2]);
    }

    private static int @Nullable [] parseSemVer(@Nullable String version) {
        if (version == null || version.isEmpty()) {
            return null;
        }
        String[] parts = version.split("\\.", -1);
        if (parts.length != 3) {
            return null;
        }
        int[] out = new int[3];
        for (int i = 0; i < 3; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 9 || (p.length() > 1 && p.charAt(0) == '0')) {
                return null;
            }
            int val = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                val = val * 10 + (c - '0');
            }
            out[i] = val;
        }
        return out;
    }

    public ShaclGateResult validateWriteGate(List<RawFact> rawFacts) {
        Objects.requireNonNull(rawFacts, "rawFacts");
        List<ValidatedFact> accepted = new ArrayList<>();
        List<ShaclViolation> violations = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();

        for (RawFact raw : rawFacts) {
            if (raw == null) {
                violations.add(new ShaclViolation("<null>", "SH_NULL_FACT", "Fact record is null"));
                continue;
            }
            String rawEid = raw.evidenceId();
            String eid = rawEid == null ? "" : rawEid.trim();
            if (eid.isEmpty()) {
                violations.add(new ShaclViolation("<missing>", "SH_MISSING_EVIDENCE_ID", "evidenceId is required"));
                continue;
            }
            if (!seenIds.add(eid)) {
                violations.add(new ShaclViolation(eid, "SH_DUPLICATE_EVIDENCE_ID",
                        "Duplicate evidenceId in batch"));
                continue;
            }
            String namespace = raw.namespace();
            if (namespace == null || !NAMESPACES.contains(namespace)) {
                violations.add(new ShaclViolation(eid, "SH_UNKNOWN_NAMESPACE", "Unknown ontology namespace"));
                continue;
            }
            SignalKind kind = raw.kind();
            if (kind == null) {
                violations.add(new ShaclViolation(eid, "SH_MISSING_KIND", "SignalKind is required"));
                continue;
            }
            String rawTargetId = raw.targetId();
            String targetId = rawTargetId == null ? "" : rawTargetId.trim();
            if (targetId.isEmpty()) {
                violations.add(new ShaclViolation(eid, "SH_MISSING_TARGET", "targetId is required"));
                continue;
            }
            String rawTargetType = raw.targetType();
            String targetType = rawTargetType == null ? "" : rawTargetType.trim();
            if (isGenericTargetType(targetType)) {
                violations.add(new ShaclViolation(eid, "SH_GENERIC_TARGET_TYPE",
                        "Generic Service target type is disallowed"));
                continue;
            }
            TriClock clock = raw.clock();
            if (clock == null) {
                violations.add(new ShaclViolation(eid, "SH_MISSING_TRICLOCK", "Bi-temporal TriClock is required"));
                continue;
            }
            if (raw.affectedTargets().size() > maxFanOut) {
                violations.add(new ShaclViolation(eid, "SH_FAN_OUT_EXCEEDED",
                        "affectedTargets exceeded maxFanOut=" + maxFanOut));
                continue;
            }
            if (!Double.isFinite(raw.metricValue())) {
                violations.add(new ShaclViolation(eid, "SH_NON_FINITE_METRIC", "metricValue must be finite"));
                continue;
            }
            Object confObj = raw.confidenceRaw();
            if (!(confObj instanceof Double d)) {
                violations.add(new ShaclViolation(eid, "SH_CONFIDENCE_NOT_DOUBLE",
                        "confidence must be Double, not String or untyped literal"));
                continue;
            }
            if (!Double.isFinite(d) || d < 0.0d || d > 1.0d) {
                violations.add(new ShaclViolation(eid, "SH_CONFIDENCE_RANGE",
                        "confidence must be within [0.0, 1.0]"));
                continue;
            }
            String rawSummary = raw.summary();
            String summary = rawSummary == null ? "" : rawSummary.trim();
            accepted.add(new ValidatedFact(
                    eid,
                    namespace,
                    kind,
                    targetId,
                    targetType,
                    summary,
                    d,
                    clock,
                    raw.affectedTargets(),
                    raw.metricValue()
            ));
        }
        return new ShaclGateResult(accepted, violations);
    }

    private static boolean isGenericTargetType(@Nullable String targetType) {
        if (targetType == null) {
            return true;
        }
        String norm = targetType.trim().toLowerCase(Locale.ROOT);
        return norm.isEmpty() || GENERIC_SERVICE_TYPES.contains(norm);
    }

    public AsOfFactBundle buildAsOfFactBundle(
            long t0EpochMs,
            List<ValidatedFact> validatedFacts,
            Map<String, CatalogEntry> catalog,
            @Nullable Map<String, List<Double>> historicalBaselinesByTarget,
            @Nullable Map<String, FlywheelStats> flywheelByTarget,
            @Nullable List<RejectedHypothesis> negativeMemory
    ) {
        Objects.requireNonNull(validatedFacts, "validatedFacts");
        Objects.requireNonNull(catalog, "catalog");
        Map<String, List<Double>> baselines = historicalBaselinesByTarget == null
                ? Map.of() : historicalBaselinesByTarget;
        Map<String, FlywheelStats> flywheel = flywheelByTarget == null ? Map.of() : flywheelByTarget;
        List<RejectedHypothesis> rejected = negativeMemory == null ? List.of() : negativeMemory;

        List<ValidatedFact> visibleFacts = new ArrayList<>();
        List<UnregisteredCandidate> quarantined = new ArrayList<>();
        List<String> canaryIds = new ArrayList<>();
        Set<String> allowedIds = new LinkedHashSet<>();
        Map<String, List<ValidatedFact>> factsByTarget = new LinkedHashMap<>();

        for (ValidatedFact fact : validatedFacts) {
            if (fact.kind() == SignalKind.CANARY_FUTURE_FACT) {
                canaryIds.add(fact.evidenceId());
            }
            if (fact.clock().availableEpochMs() > t0EpochMs) {
                continue;
            }
            if (fact.kind() == SignalKind.CANARY_FUTURE_FACT) {
                continue;
            }
            CatalogEntry entry = catalog.get(fact.targetId());
            if (entry == null) {
                quarantined.add(new UnregisteredCandidate(
                        fact.targetId(), fact.evidenceId(), "NOT_IN_CATALOG"));
                continue;
            }
            if (!entry.isActiveAt(t0EpochMs)) {
                quarantined.add(new UnregisteredCandidate(
                        fact.targetId(), fact.evidenceId(), "RETIRED_OR_NOT_YET_VALID_AT_T0"));
                continue;
            }
            visibleFacts.add(fact);
            allowedIds.add(fact.evidenceId());
            factsByTarget.computeIfAbsent(fact.targetId(), k -> new ArrayList<>()).add(fact);
        }

        Map<String, Double> medians = new LinkedHashMap<>();
        Map<String, Double> mads = new LinkedHashMap<>();
        List<RankedHypothesis> hypotheses = new ArrayList<>();

        for (Map.Entry<String, List<ValidatedFact>> entry : factsByTarget.entrySet()) {
            String targetId = entry.getKey();
            List<ValidatedFact> targetFacts = entry.getValue();
            List<Double> history = baselines.getOrDefault(targetId, List.of());
            double median = computeMedian(history);
            double mad = computeMad(history, median, madFloor);
            medians.put(targetId, median);
            mads.put(targetId, mad);

            double fastScore = 0.0d;
            double slowScore = 0.0d;
            List<String> evIds = new ArrayList<>();
            for (ValidatedFact f : targetFacts) {
                if (f.kind() == SignalKind.SUITE_OWNERSHIP) {
                    continue;
                }
                long ageMs = t0EpochMs - f.clock().occurredEpochMs();
                if (ageMs < 0L) {
                    continue;
                }
                double z = Math.abs(f.metricValue() - median) / mad;
                double boundedZ = Math.min(z, 10.0d) / 10.0d;
                double weight = f.confidence() * (0.5d + 0.5d * boundedZ);
                if (ageMs <= FAST_HORIZON_MS && isFastSignal(f.kind())) {
                    fastScore += weight;
                    evIds.add(f.evidenceId());
                } else if (ageMs <= SLOW_HORIZON_MS) {
                    slowScore += weight * 0.8d;
                    evIds.add(f.evidenceId());
                }
            }
            if (evIds.isEmpty()) {
                continue;
            }
            String horizon = fastScore >= slowScore ? "FAST_10M" : "SLOW_6H";
            double causalScore = Math.max(fastScore, slowScore) + 0.25d * Math.min(fastScore, slowScore);
            FlywheelStats stats = flywheel.getOrDefault(targetId, new FlywheelStats(0, 0, 1));
            double lift = computeLaplaceFlywheelLift(stats);
            boolean suppressed = isSuppressedByNegativeMemory(targetId, horizon, t0EpochMs, rejected);
            double combined = causalScore * lift * (suppressed ? DEFAULT_REJECTED_PENALTY : 1.0d);
            hypotheses.add(new RankedHypothesis(
                    "hyp:" + targetId + ":" + horizon,
                    targetId,
                    horizon,
                    round4(causalScore),
                    round4(lift),
                    round4(combined),
                    suppressed,
                    evIds
            ));
        }

        hypotheses.sort(Comparator.comparingDouble(RankedHypothesis::combinedScore).reversed()
                .thenComparing(RankedHypothesis::targetId));

        return new AsOfFactBundle(
                ONTOLOGY_SEMVER,
                t0EpochMs,
                visibleFacts,
                quarantined,
                hypotheses,
                allowedIds,
                canaryIds,
                medians,
                mads
        );
    }

    private static boolean isFastSignal(SignalKind kind) {
        return kind == SignalKind.SUT_DEPLOY_EVENT
                || kind == SignalKind.SUT_CONFIG_CHANGE
                || kind == SignalKind.WEBDRIVER_DOM_FAILURE
                || kind == SignalKind.HTTP_GRAPHQL_ERROR;
    }

    private static boolean isSuppressedByNegativeMemory(
            String targetId,
            String horizon,
            long t0EpochMs,
            List<RejectedHypothesis> negativeMemory
    ) {
        String key = targetId + ":" + horizon;
        for (RejectedHypothesis rh : negativeMemory) {
            if (rh != null && targetId.equals(rh.targetId())
                    && rh.rejectedEpochMs() <= t0EpochMs && key.equals(rh.patternKey())) {
                return true;
            }
        }
        return false;
    }

    public static double computeLaplaceFlywheelLift(FlywheelStats stats) {
        Objects.requireNonNull(stats, "stats");
        double approved = stats.approvedCount();
        double rejected = stats.rejectedCount();
        double posterior = (approved + DEFAULT_LAPLACE_PRIOR)
                / (approved + rejected + 2.0d * DEFAULT_LAPLACE_PRIOR);
        double baseRatePenalty = 1.0d / (1.0d + Math.log1p(Math.max(0, stats.totalDeploysInWindow())));
        return posterior * (0.5d + baseRatePenalty);
    }

    public static boolean verifyNoCanaryLeakage(AsOfFactBundle bundle) {
        Objects.requireNonNull(bundle, "bundle");
        Set<String> canaries = new LinkedHashSet<>(bundle.canaryIdsPlanted());
        for (String canaryId : canaries) {
            if (bundle.allowedEvidenceIds().contains(canaryId)) {
                return false;
            }
        }
        for (ValidatedFact vf : bundle.visibleFacts()) {
            if (canaries.contains(vf.evidenceId())) {
                return false;
            }
        }
        for (RankedHypothesis rh : bundle.rankedHypotheses()) {
            for (String eid : rh.evidenceIds()) {
                if (canaries.contains(eid)) {
                    return false;
                }
            }
        }
        return true;
    }

    public static CitationVerificationResult verifyEvidenceIds(
            AsOfFactBundle bundle,
            List<String> citedIds
    ) {
        Objects.requireNonNull(bundle, "bundle");
        Objects.requireNonNull(citedIds, "citedIds");
        List<String> verified = new ArrayList<>();
        List<String> hallucinated = new ArrayList<>();
        Set<String> allowed = bundle.allowedEvidenceIds();
        for (String id : citedIds) {
            if (id != null && allowed.contains(id)) {
                verified.add(id);
            } else {
                hallucinated.add(id == null ? "<null>" : id);
            }
        }
        return new CitationVerificationResult(hallucinated.isEmpty(), verified, hallucinated);
    }

    public static double computeMedian(@Nullable List<Double> values) {
        if (values == null || values.isEmpty()) {
            return 0.0d;
        }
        double[] copy = new double[values.size()];
        int n = 0;
        for (Double v : values) {
            if (v != null && Double.isFinite(v)) {
                copy[n++] = v;
            }
        }
        if (n == 0) {
            return 0.0d;
        }
        Arrays.sort(copy, 0, n);
        int mid = n / 2;
        if ((n & 1) == 1) {
            return copy[mid];
        }
        return copy[mid - 1] + 0.5d * (copy[mid] - copy[mid - 1]);
    }

    public static double computeMad(@Nullable List<Double> values, double median, double floor) {
        if (values == null || values.isEmpty()) {
            return floor;
        }
        List<Double> deviations = new ArrayList<>(values.size());
        for (Double v : values) {
            if (v != null && Double.isFinite(v)) {
                deviations.add(Math.abs(v - median));
            }
        }
        if (deviations.isEmpty()) {
            return floor;
        }
        double rawMad = computeMedian(deviations);
        return Math.max(rawMad, floor);
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }

    public static List<String> immutableNamespacesSorted() {
        List<String> list = new ArrayList<>(NAMESPACES);
        Collections.sort(list);
        return List.copyOf(list);
    }
}
