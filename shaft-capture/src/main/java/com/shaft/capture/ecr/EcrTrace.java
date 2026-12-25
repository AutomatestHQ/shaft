package com.shaft.capture.ecr;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Typed {@code shaft.ecr.trace/v1} trajectory.
 */
public record EcrTrace(String schema, List<EcrStep> steps, AuthPrefix auth) {
    /**
     * Canonical schema id.
     */
    public static final String SCHEMA = "shaft.ecr.trace/v1";

    /**
     * Allowlisted step action verbs emitted into generated Java code.
     */
    public static final Set<String> ALLOWED_ACTIONS = Set.of(
            "navigate", "click", "type", "clear", "select", "toggle");

    private static final Pattern VAULT_KEY = Pattern.compile("^vault:[A-Za-z0-9._:/-]++$");
    private static final Pattern MULTILINE_OTP = Pattern.compile("(?s)\\b\\d{6}\\b");
    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?is)(?:password|passwd|secret|token|authorization|api[_-]?key)\\s*+[:=]|\\b(?:Bearer|Basic)\\s++\\S++");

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
         * Normalizes nullable auth fields without stripping control characters so validation fails closed.
         */
        public AuthPrefix {
            vaultKey = vaultKey == null ? "" : vaultKey;
            otpVaultKey = otpVaultKey == null ? "" : otpVaultKey;
        }

        /**
         * Empty auth prefix.
         *
         * @return none
         */
        public static AuthPrefix none() {
            return new AuthPrefix("", "");
        }

        /**
         * Detects live secrets or non-vault references in the auth prefix.
         *
         * @return {@code true} when either non-blank value is not a valid {@code vault:} key
         */
        public boolean containsPlaintextSecret() {
            return invalidAuthRef(vaultKey) || invalidAuthRef(otpVaultKey);
        }

        private static boolean invalidAuthRef(String candidate) {
            if (candidate.isEmpty()) {
                return false;
            }
            if (candidate.isBlank()) {
                return hasControlChar(candidate);
            }
            return hasControlChar(candidate) || !VAULT_KEY.matcher(candidate.trim()).matches();
        }

        private static boolean hasControlChar(String text) {
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) < 0x20 || text.charAt(i) == 0x7F) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Rejects traces whose pre-action locator is not unique, whose action is not allowlisted,
     * or whose auth/step values leak plaintext secrets.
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
            validateStep(step, errors);
        }
        return errors;
    }

    private static void validateStep(EcrStep step, List<String> errors) {
        if (!ALLOWED_ACTIONS.contains(step.action())) {
            errors.add("unsupported action verb: " + step.action());
        }
        if (step.matchCount() != 1) {
            errors.add("locator uniqueness gate failed for " + step.locator());
        }
        if (leaksSecret(step.value())) {
            errors.add("step value leaked a secret");
        }
    }

    private static boolean leaksSecret(String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            return false;
        }
        String trimmed = rawValue.trim();
        if (VAULT_KEY.matcher(trimmed).matches()) {
            return false;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return lower.startsWith("otp:")
                || SECRET_VALUE.matcher(rawValue).find()
                || MULTILINE_OTP.matcher(rawValue).find();
    }
}
