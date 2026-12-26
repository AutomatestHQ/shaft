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

        /** Returns true when this catalog entry is active at {@code epochMs}. */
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

    /** Creates an oracle using default fan-out and MAD floor thresholds. */
    public ObservabilityOntologyRcaOracle() {
        this(DEFAULT_MAX_FAN_OUT, DEFAULT_MAD_FLOOR);
    }

    /** Creates an oracle with explicit fan-out cap and finite positive MAD floor. */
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

    /** Returns true when {@code candidateSemVer} is SemVer-compatible with {@code requiredSemVer}. */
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

    /** Validates raw ontology facts against SHACL shape, uniqueness, clock, and confidence rules. */
    public ShaclGateResult validateWriteGate(List<RawFact> rawFacts) {
        Objects.requireNonNull(rawFacts, "rawFacts");
        List<ValidatedFact> accepted = new ArrayList<>();
        List<ShaclViolation> violations = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        for (RawFact raw : rawFacts) {
            validateSingleRawFact(raw, seenIds, accepted, violations);
        }
        return new ShaclGateResult(accepted, violations);
    }

    private void validateSingleRawFact(
            @Nullable RawFact raw,
            Set<String> seenIds,
            List<ValidatedFact> accepted,
            List<ShaclViolation> violations) {
        if (raw == null) {
            violations.add(new ShaclViolation("<null>", "SH_NULL_FACT", "Fact record is null"));
            return;
        }
        String eid = trimOrEmpty(raw.evidenceId());
        String namespace = validateFactIdentity(raw, eid, seenIds, violations);
        if (namespace == null) {
            return;
        }
        ValidatedFact validated = validateFactPayload(raw, eid, namespace, violations);
        if (validated != null) {
            accepted.add(validated);
        }
    }

    private static @Nullable String validateFactIdentity(
            RawFact raw, String eid, Set<String> seenIds, List<ShaclViolation> violations) {
        if (eid.isEmpty()) {
            violations.add(new ShaclViolation("<missing>", "SH_MISSING_EVIDENCE_ID", "evidenceId is required"));
            return null;
        }
        if (!seenIds.add(eid)) {
            violations.add(new ShaclViolation(eid, "SH_DUPLICATE_EVIDENCE_ID", "Duplicate evidenceId in batch"));
            return null;
        }
        String namespace = raw.namespace();
        if (namespace == null || !NAMESPACES.contains(namespace)) {
            violations.add(new ShaclViolation(eid, "SH_UNKNOWN_NAMESPACE", "Unknown ontology namespace"));
            return null;
        }
        if (raw.kind() == null) {
            violations.add(new ShaclViolation(eid, "SH_MISSING_KIND", "SignalKind is required"));
            return null;
        }
        return namespace;
    }

    private @Nullable ValidatedFact validateFactPayload(
            RawFact raw, String eid, String namespace, List<ShaclViolation> violations) {
        String targetId = trimOrEmpty(raw.targetId());
        if (targetId.isEmpty()) {
            violations.add(new ShaclViolation(eid, "SH_MISSING_TARGET", "targetId is required"));
            return null;
        }
        String targetType = trimOrEmpty(raw.targetType());
        if (isGenericTargetType(targetType)) {
            violations.add(new ShaclViolation(eid, "SH_GENERIC_TARGET_TYPE",
                    "Generic Service target type is disallowed"));
            return null;
        }
        TriClock clock = raw.clock();
        if (clock == null) {
            violations.add(new ShaclViolation(eid, "SH_MISSING_TRICLOCK", "Bi-temporal TriClock is required"));
            return null;
        }
        Double confidence = validateNumericBounds(raw, eid, violations);
        SignalKind kind = raw.kind();
        if (confidence == null || kind == null) {
            return null;
        }
        return new ValidatedFact(
                eid, namespace, kind, targetId, targetType,
                trimOrEmpty(raw.summary()), confidence, clock, raw.affectedTargets(), raw.metricValue());
    }

    private @Nullable Double validateNumericBounds(RawFact raw, String eid, List<ShaclViolation> violations) {
        if (raw.affectedTargets().size() > maxFanOut) {
            violations.add(new ShaclViolation(eid, "SH_FAN_OUT_EXCEEDED",
                    "affectedTargets exceeded maxFanOut=" + maxFanOut));
            return null;
        }
        if (!Double.isFinite(raw.metricValue())) {
            violations.add(new ShaclViolation(eid, "SH_NON_FINITE_METRIC", "metricValue must be finite"));
            return null;
        }
        if (!(raw.confidenceRaw() instanceof Double d)) {
            violations.add(new ShaclViolation(eid, "SH_CONFIDENCE_NOT_DOUBLE",
                    "confidence must be Double, not String or untyped literal"));
            return null;
        }
        if (!Double.isFinite(d) || d < 0.0d || d > 1.0d) {
            violations.add(new ShaclViolation(eid, "SH_CONFIDENCE_RANGE", "confidence must be within [0.0, 1.0]"));
            return null;
        }
        return d;
    }

    private static String trimOrEmpty(@Nullable String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean isGenericTargetType(@Nullable String targetType) {
        if (targetType == null) {
            return true;
        }
        String norm = targetType.trim().toLowerCase(Locale.ROOT);
        return norm.isEmpty() || GENERIC_SERVICE_TYPES.contains(norm);
    }

    /** Builds a leakage-free as-of {@code t0} fact bundle and ranked causal RCA hypotheses. */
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
        partitionVisibleFacts(
                t0EpochMs, validatedFacts, catalog, visibleFacts, quarantined, canaryIds, allowedIds, factsByTarget);

        Map<String, Double> medians = new LinkedHashMap<>();
        Map<String, Double> mads = new LinkedHashMap<>();
        List<RankedHypothesis> hypotheses = new ArrayList<>();
        for (Map.Entry<String, List<ValidatedFact>> entry : factsByTarget.entrySet()) {
            RankedHypothesis hyp = scoreTargetHypothesis(
                    t0EpochMs, entry.getKey(), entry.getValue(), baselines, flywheel, rejected, medians, mads);
            if (hyp != null) {
                hypotheses.add(hyp);
            }
        }
        hypotheses.sort(Comparator.comparingDouble(RankedHypothesis::combinedScore).reversed()
                .thenComparing(RankedHypothesis::targetId));

        return new AsOfFactBundle(
                ONTOLOGY_SEMVER, t0EpochMs, visibleFacts, quarantined,
                hypotheses, allowedIds, canaryIds, medians, mads);
    }

    private static void partitionVisibleFacts(
            long t0EpochMs,
            List<ValidatedFact> validatedFacts,
            Map<String, CatalogEntry> catalog,
            List<ValidatedFact> visibleFacts,
            List<UnregisteredCandidate> quarantined,
            List<String> canaryIds,
            Set<String> allowedIds,
            Map<String, List<ValidatedFact>> factsByTarget) {
        for (ValidatedFact fact : validatedFacts) {
            if (fact.kind() == SignalKind.CANARY_FUTURE_FACT) {
                canaryIds.add(fact.evidenceId());
                continue;
            }
            if (fact.clock().availableEpochMs() > t0EpochMs) {
                continue;
            }
            if (!checkCatalogActive(fact, catalog, t0EpochMs, quarantined)) {
                continue;
            }
            visibleFacts.add(fact);
            allowedIds.add(fact.evidenceId());
            factsByTarget.computeIfAbsent(fact.targetId(), k -> new ArrayList<>()).add(fact);
        }
    }

    private static boolean checkCatalogActive(
            ValidatedFact fact,
            Map<String, CatalogEntry> catalog,
            long t0EpochMs,
            List<UnregisteredCandidate> quarantined) {
        CatalogEntry entry = catalog.get(fact.targetId());
        if (entry == null) {
            quarantined.add(new UnregisteredCandidate(fact.targetId(), fact.evidenceId(), "NOT_IN_CATALOG"));
            return false;
        }
        if (!entry.isActiveAt(t0EpochMs)) {
            quarantined.add(new UnregisteredCandidate(
                    fact.targetId(), fact.evidenceId(), "RETIRED_OR_NOT_YET_VALID_AT_T0"));
            return false;
        }
        return true;
    }

    private @Nullable RankedHypothesis scoreTargetHypothesis(
            long t0EpochMs,
            String targetId,
            List<ValidatedFact> targetFacts,
            Map<String, List<Double>> baselines,
            Map<String, FlywheelStats> flywheel,
            List<RejectedHypothesis> rejected,
            Map<String, Double> medians,
            Map<String, Double> mads) {
        List<Double> history = baselines.getOrDefault(targetId, List.of());
        double median = computeMedian(history);
        double mad = computeMad(history, median, madFloor);
        medians.put(targetId, median);
        mads.put(targetId, mad);

        double[] scores = new double[2];
        List<String> evIds = new ArrayList<>();
        accumulateTargetSignals(t0EpochMs, targetFacts, median, mad, scores, evIds);
        if (evIds.isEmpty()) {
            return null;
        }
        double fastScore = scores[0];
        double slowScore = scores[1];
        String horizon = fastScore >= slowScore ? "FAST_10M" : "SLOW_6H";
        double causalScore = Math.max(fastScore, slowScore) + 0.25d * Math.min(fastScore, slowScore);
        double lift = computeLaplaceFlywheelLift(flywheel.getOrDefault(targetId, new FlywheelStats(0, 0, 1)));
        boolean suppressed = isSuppressedByNegativeMemory(targetId, horizon, t0EpochMs, rejected);
        double combined = causalScore * lift * (suppressed ? DEFAULT_REJECTED_PENALTY : 1.0d);
        return new RankedHypothesis(
                "hyp:" + targetId + ":" + horizon, targetId, horizon,
                round4(causalScore), round4(lift), round4(combined), suppressed, evIds);
    }

    private static void accumulateTargetSignals(
            long t0EpochMs,
            List<ValidatedFact> targetFacts,
            double median,
            double mad,
            double[] scores,
            List<String> evIds) {
        for (ValidatedFact f : targetFacts) {
            long ageMs = t0EpochMs - f.clock().occurredEpochMs();
            if (f.kind() == SignalKind.SUITE_OWNERSHIP || ageMs < 0L) {
                continue;
            }
            double boundedZ = Math.min(Math.abs(f.metricValue() - median) / mad, 10.0d) / 10.0d;
            double weight = f.confidence() * (0.5d + 0.5d * boundedZ);
            if (ageMs <= FAST_HORIZON_MS && isFastSignal(f.kind())) {
                scores[0] += weight;
                evIds.add(f.evidenceId());
            } else if (ageMs <= SLOW_HORIZON_MS) {
                scores[1] += weight * 0.8d;
                evIds.add(f.evidenceId());
            }
        }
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

    /** Computes the Laplace-smoothed flywheel lift factor adjusted for deploy volume. */
    public static double computeLaplaceFlywheelLift(FlywheelStats stats) {
        Objects.requireNonNull(stats, "stats");
        double approved = stats.approvedCount();
        double rejected = stats.rejectedCount();
        double posterior = (approved + DEFAULT_LAPLACE_PRIOR)
                / (approved + rejected + 2.0d * DEFAULT_LAPLACE_PRIOR);
        double baseRatePenalty = 1.0d / (1.0d + Math.log1p(Math.max(0, stats.totalDeploysInWindow())));
        return posterior * (0.5d + baseRatePenalty);
    }

    /** Returns true when no planted canary evidence ID leaked into visible facts or hypotheses. */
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

    /** Verifies cited evidence IDs against the allowed IDs of {@code bundle}. */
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

    /** Computes the median of finite non-null values, or {@code 0.0} when empty. */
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

    /** Computes the median absolute deviation bounded below by {@code floor}. */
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

    /** Returns all registered ontology namespaces in sorted immutable order. */
    public static List<String> immutableNamespacesSorted() {
        List<String> list = new ArrayList<>(NAMESPACES);
        Collections.sort(list);
        return List.copyOf(list);
    }
}
