package com.shaft.pilot.telemetry;

import java.util.List;
import java.util.Objects;

/**
 * Immutable metadata summary of one executed test case in a SHAFT Pilot Pulse receipt.
 *
 * @param testFqn fully qualified test name (1..512 characters)
 * @param outcome normalized test outcome
 * @param durationMs non-negative execution duration in milliseconds
 * @param retryCount retry count between 0 and 20 inclusive
 * @param tags sorted non-sensitive test tags (up to 64 items)
 * @param doctorCategory optional SHAFT Doctor root-cause category (up to 128 characters)
 * @param rawTrace optional failure trace excerpt (redacted and bounded to 4096 characters on emission)
 * @param artifactUri optional external metadata-only URI ({@code http://}, {@code https://}, or {@code s3://})
 */
public record PulseCaseSummary(
        String testFqn,
        PulseCaseOutcome outcome,
        long durationMs,
        int retryCount,
        List<String> tags,
        String doctorCategory,
        String rawTrace,
        String artifactUri) {
    /**
     * Validates core invariants and takes defensive copies.
     */
    public PulseCaseSummary {
        testFqn = Objects.requireNonNull(testFqn, "testFqn").trim();
        if (testFqn.isEmpty() || testFqn.length() > 512) {
            throw new IllegalArgumentException("testFqn must be 1..512 characters.");
        }
        Objects.requireNonNull(outcome, "outcome");
        if (durationMs < 0) {
            throw new IllegalArgumentException("durationMs must be non-negative.");
        }
        if (retryCount < 0 || retryCount > 20) {
            throw new IllegalArgumentException("retryCount must be between 0 and 20.");
        }
        List<String> safeTags = tags == null ? List.of() : tags.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .distinct()
                .sorted()
                .toList();
        if (safeTags.size() > 64) {
            throw new IllegalArgumentException("tags cannot exceed 64 items.");
        }
        tags = List.copyOf(safeTags);
        doctorCategory = doctorCategory == null ? "" : doctorCategory.trim();
        rawTrace = rawTrace == null ? "" : rawTrace;
        artifactUri = artifactUri == null ? "" : artifactUri.trim();
    }
}
