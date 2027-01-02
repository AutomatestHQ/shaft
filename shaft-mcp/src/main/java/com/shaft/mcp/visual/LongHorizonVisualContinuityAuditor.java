package com.shaft.mcp.visual;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Pure JDK 17 3-axis visual continuity auditor for long-horizon media verification.
 */
public final class LongHorizonVisualContinuityAuditor {

    /**
     * Input scores and pixel-drift tolerances for a long-horizon visual continuity audit.
     *
     * @param persistentStateScore measured persistent scene-state score
     * @param entityIdentityScore measured entity-identity score within the horizon
     * @param locationRevisitScore measured location-revisit consistency score
     * @param postHorizonIdentityScore measured entity-identity score past the horizon
     * @param haloDriftPixels measured boundary halo drift in pixels
     * @param maxHaloTolerancePixels maximum allowed halo drift in pixels
     * @param minAxisScore minimum passing score required for each continuity axis
     */
    public record AuditInput(
            double persistentStateScore,
            double entityIdentityScore,
            double locationRevisitScore,
            double postHorizonIdentityScore,
            int haloDriftPixels,
            int maxHaloTolerancePixels,
            double minAxisScore) {
    }

    /**
     * Result produced by {@link #audit(AuditInput)}.
     *
     * @param passed {@code true} when no continuity or halo-drift findings were recorded
     * @param findings immutable list of finding codes in deterministic evaluation order
     */
    public record AuditResult(boolean passed, List<String> findings) {

        /** Defensively copies {@code findings} into an immutable list. */
        public AuditResult {
            findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        }
    }

    private LongHorizonVisualContinuityAuditor() {
    }

    /**
     * Audits persistent state, entity identity, post-horizon identity, location revisit,
     * and halo drift. Non-finite scores or thresholds fail closed.
     *
     * @param input audit scores and thresholds (must not be {@code null})
     * @return audit result with pass flag and immutable findings list
     * @throws IllegalArgumentException if {@code input} is {@code null}
     */
    public static AuditResult audit(@Nullable AuditInput input) {
        if (input == null) {
            throw new IllegalArgumentException("input must not be null");
        }
        double min = input.minAxisScore();
        List<String> findings = new ArrayList<>();
        if (isBelowThreshold(input.persistentStateScore(), min)) {
            findings.add("PERSISTENT_STATE_BELOW_THRESHOLD");
        }
        if (isBelowThreshold(input.entityIdentityScore(), min)) {
            findings.add("ENTITY_IDENTITY_BELOW_THRESHOLD");
        }
        if (isBelowThreshold(input.postHorizonIdentityScore(), min)) {
            findings.add("POST_HORIZON_IDENTITY_COLLAPSE");
        }
        if (isBelowThreshold(input.locationRevisitScore(), min)) {
            findings.add("LOCATION_REVISIT_BELOW_THRESHOLD");
        }
        if (input.haloDriftPixels() > input.maxHaloTolerancePixels()) {
            findings.add("HALO_DRIFT_EXCEEDS_TOLERANCE");
        }
        return new AuditResult(findings.isEmpty(), findings);
    }

    private static boolean isBelowThreshold(double score, double minAxisScore) {
        return !Double.isFinite(score) || !Double.isFinite(minAxisScore) || !(score >= minAxisScore);
    }
}
