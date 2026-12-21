package com.shaft.capture.ecr;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Typed {@code shaft.ecr.trace/v1} trajectory.
 */
public record EcrTrace(String schema, List<EcrStep> steps, AuthPrefix auth) {
    /**
     * Canonical schema id.
     */
    public static final String SCHEMA = "shaft.ecr.trace/v1";

    /**
     * Normalizes schema and copies collections.
     */
    public EcrTrace {
        schema = schema == null || schema.isBlank() ? SCHEMA : schema;
        steps = steps == null ? List.of() : List.copyOf(steps);
        auth = auth == null ? AuthPrefix.none() : auth;
    }

    /**
     * One recorded step.
     *
     * @param action action verb
     * @param locator locator expression
     * @param matchCount uniqueness count observed before the action
     * @param value optional typed value; secrets must already be vault keys
     */
    public record EcrStep(String action, String locator, int matchCount, String value) {
        /**
         * Normalizes step fields.
         */
        public EcrStep {
            action = action == null ? "" : action.toLowerCase(Locale.ROOT);
            locator = locator == null ? "" : locator;
            value = value == null ? "" : value;
        }
    }

    /**
     * Vault-key-only auth prefix. Plaintext OTP/secrets are rejected.
     *
     * @param vaultKey vault key reference
     * @param otpVaultKey OTP vault key reference
     */
    public record AuthPrefix(String vaultKey, String otpVaultKey) {
        /**
         * Empty auth prefix.
         *
         * @return none
         */
        public static AuthPrefix none() {
            return new AuthPrefix("", "");
        }

        /**
         * Detects live secrets that are not vault-key references.
         *
         * @return {@code true} when either value looks like a live secret rather than a vault key
         */
        public boolean containsPlaintextSecret() {
            return looksSecret(vaultKey) || looksSecret(otpVaultKey);
        }

        private static boolean looksSecret(String value) {
            if (value == null || value.isBlank()) {
                return false;
            }
            String lower = value.toLowerCase(Locale.ROOT);
            return lower.startsWith("otp:") || (lower.matches(".*\\d{6}.*") && !lower.startsWith("vault:"));
        }
    }

    /**
     * Rejects traces whose pre-action locator is not unique or whose auth prefix leaks secrets.
     *
     * @return validation errors, empty when valid
     */
    public List<String> validate() {
        List<String> errors = new ArrayList<>();
        if (!SCHEMA.equals(schema)) {
            errors.add("schema must be " + SCHEMA);
        }
        if (auth.containsPlaintextSecret()) {
            errors.add("auth prefix must reference vault keys only");
        }
        for (EcrStep step : steps) {
            if (step.matchCount() != 1) {
                errors.add("locator uniqueness gate failed for " + step.locator());
            }
            if (step.value().toLowerCase(Locale.ROOT).contains("password=")
                    || (step.value().matches(".*\\b\\d{6}\\b.*") && !step.value().startsWith("vault:"))) {
                errors.add("step value leaked a secret");
            }
        }
        return errors;
    }
}
