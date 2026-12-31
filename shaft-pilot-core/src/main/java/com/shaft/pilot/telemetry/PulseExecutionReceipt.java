package com.shaft.pilot.telemetry;

import com.shaft.pilot.audit.AiAuditEvent;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable input model for emitting a deterministic, zero-PII SHAFT Pilot Pulse execution summary receipt.
 *
 * @param externalRunId caller-owned idempotency run identifier (1..128 characters)
 * @param repoSlug lowercase repository slug such as {@code automatesthq/shaft} (3..127 characters)
 * @param gitBranch git branch name (1..128 characters)
 * @param commitSha git commit SHA (7..64 characters)
 * @param prNumber optional positive pull request number
 * @param durationMs non-negative total run duration in milliseconds
 * @param artifactUri optional external metadata-only URI ({@code http://}, {@code https://}, or {@code s3://})
 * @param cases executed test case summaries (up to 2000 items)
 * @param healSuggestions optional locator-healing suggestions (up to 100 items)
 * @param auditEvents optional SHAFT Pilot audit events recorded during the run
 * @param extraSummaryMeta optional caller metadata merged under {@code summary_meta} after redaction
 */
public record PulseExecutionReceipt(
        String externalRunId,
        String repoSlug,
        String gitBranch,
        String commitSha,
        @Nullable Integer prNumber,
        long durationMs,
        String artifactUri,
        List<PulseCaseSummary> cases,
        List<PulseHealSuggestion> healSuggestions,
        List<AiAuditEvent> auditEvents,
        Map<String, Object> extraSummaryMeta) {
    /**
     * Validates structural bounds and takes immutable copies.
     */
    public PulseExecutionReceipt {
        externalRunId = requireText(externalRunId, "externalRunId", 1, 128);
        repoSlug = requireText(repoSlug, "repoSlug", 3, 127);
        gitBranch = requireText(gitBranch, "gitBranch", 1, 128);
        commitSha = requireText(commitSha, "commitSha", 7, 64);
        if (prNumber != null && prNumber < 1) {
            throw new IllegalArgumentException("prNumber must be positive when provided.");
        }
        if (durationMs < 0) {
            throw new IllegalArgumentException("durationMs must be non-negative.");
        }
        artifactUri = artifactUri == null ? "" : artifactUri.trim();
        cases = cases == null ? List.of() : List.copyOf(cases);
        if (cases.size() > 2000) {
            throw new IllegalArgumentException("cases cannot exceed 2000 items.");
        }
        healSuggestions = healSuggestions == null ? List.of() : List.copyOf(healSuggestions);
        if (healSuggestions.size() > 100) {
            throw new IllegalArgumentException("healSuggestions cannot exceed 100 items.");
        }
        auditEvents = auditEvents == null ? List.of() : List.copyOf(auditEvents);
        extraSummaryMeta = extraSummaryMeta == null ? Map.of() : Map.copyOf(dropNullEntries(extraSummaryMeta));
    }

    private static Map<String, Object> dropNullEntries(Map<String, Object> source) {
        Map<String, Object> clean = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (k != null && v != null) {
                clean.put(k, v);
            }
        });
        return clean;
    }

    private static String requireText(String value, String field, int minLength, int maxLength) {
        String trimmed = Objects.requireNonNull(value, field).trim();
        if (trimmed.length() < minLength || trimmed.length() > maxLength) {
            throw new IllegalArgumentException(field + " must be " + minLength + ".." + maxLength + " characters.");
        }
        return trimmed;
    }
}
