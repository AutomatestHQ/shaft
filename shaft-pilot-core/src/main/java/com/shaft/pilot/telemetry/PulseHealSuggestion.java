package com.shaft.pilot.telemetry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable metadata summary of a locator-healing suggestion in a SHAFT Pilot Pulse receipt.
 *
 * @param filePath repository-relative source file path (1..512 characters)
 * @param lineNumber 1-based line number in {@code filePath}
 * @param oldLocator failing locator expression (1..512 characters)
 * @param newLocator replacement locator expression (1..512 characters)
 * @param confidence normalized confidence score between 0.0 and 1.0 inclusive
 * @param downstreamPassed whether downstream verification passed with the replacement locator
 * @param healEvidence optional structured metadata supporting the heal suggestion
 */
public record PulseHealSuggestion(
        String filePath,
        int lineNumber,
        String oldLocator,
        String newLocator,
        double confidence,
        boolean downstreamPassed,
        Map<String, Object> healEvidence) {
    /**
     * Validates core invariants and takes defensive copies.
     */
    public PulseHealSuggestion {
        filePath = requireBoundedText(filePath, "filePath", 512);
        if (lineNumber < 1) {
            throw new IllegalArgumentException("lineNumber must be >= 1.");
        }
        oldLocator = requireBoundedText(oldLocator, "oldLocator", 512);
        newLocator = requireBoundedText(newLocator, "newLocator", 512);
        if (Double.isNaN(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("confidence must be within [0.0, 1.0].");
        }
        healEvidence = healEvidence == null ? Map.of() : Map.copyOf(dropNullEntries(healEvidence));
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

    private static String requireBoundedText(String value, String field, int maxLength) {
        String trimmed = Objects.requireNonNull(value, field).trim();
        if (trimmed.isEmpty() || trimmed.length() > maxLength) {
            throw new IllegalArgumentException(field + " must be 1.." + maxLength + " characters.");
        }
        return trimmed;
    }
}
