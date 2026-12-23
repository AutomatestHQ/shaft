package com.shaft.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Capture-time masking policy replacing sensitive credential/PII values with {@code {{VAULT_SECRET:...}}}
 * placeholders prior to disk or trace persistence. Handles multi-token auth headers, quoted JSON keys,
 * and never echoes raw secret input in placeholder names.
 */
public final class RecorderMaskingPolicy {
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwd", "passphrase", "pwd", "otp", "totp", "pin", "cvv", "cvc",
            "token", "secret", "credential", "private_key", "client_secret", "apikey", "api_key",
            "authorization", "cookie", "set-cookie", "bearer", "session", "jwt", "credit_card", "card", "ssn");
    private static final Pattern SENSITIVE_FIELD_PATTERN = Pattern.compile(
            "(?i)(?:password|passwd|passphrase|private_key|client_secret|api_?key|authorization|set-cookie|cookie|bearer|session|secret|token|credential|credit_card|\\b(?:pwd|otp|totp|pin|cvv|cvc|jwt|card|ssn)\\b)");
    private static final Pattern AUTH_SCHEME = Pattern.compile(
            "(?i)(authorization\\s*[\"']?\\s*[:=]\\s*[\"']?)(?:bearer|basic|digest|token|apikey|aws4-hmac-sha256)\\s+[^\"'\\r\\n,;]+");
    private static final Pattern BEARER_STANDALONE = Pattern.compile("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern KV_SECRET_QUOTED = Pattern.compile(
            "(?i)(?<!VAULT_)([\"']?)(password|passwd|passphrase|otp|totp|pin|cvv|cvc|token|secret|credential|private_key|client_secret|api[-_]?key|authorization|set-cookie|cookie|jwt|ssn)\\1\\s*([=:])\\s*([\"'])((?:\\\\.|(?!\\4)[^\\\\])+)\\4");
    private static final Pattern KV_SECRET = Pattern.compile(
            "(?i)(?<!VAULT_)(?:^|(?<=[\\s&,;{]))(password|passwd|passphrase|otp|totp|pin|cvv|cvc|token|secret|credential|private_key|client_secret|api[-_]?key|authorization|set-cookie|cookie|jwt|ssn)\\s*([=:])\\s*([^\\r\\n,;&}]+)");

    private RecorderMaskingPolicy() {
        throw new IllegalStateException("Utility class");
    }

    /** Returns {@code true} when the field or locator name carries sensitive user secrets. */
    public static boolean isSensitiveField(String fieldOrLocator) {
        if (fieldOrLocator == null || fieldOrLocator.isBlank()) {
            return false;
        }
        String normalized = fieldOrLocator.replace('_', ' ').replace('-', ' ');
        return SENSITIVE_FIELD_PATTERN.matcher(normalized).find()
                || SENSITIVE_FIELD_PATTERN.matcher(fieldOrLocator).find();
    }

    /** Masks a recorded action value before persistence when the field is sensitive or contains secrets. */
    public static String maskValue(String fieldOrLocator, String rawValue, boolean includeSensitiveValues) {
        if (includeSensitiveValues || rawValue == null || rawValue.isEmpty()) {
            return rawValue == null ? "" : rawValue;
        }
        if (isSensitiveField(fieldOrLocator)) {
            return "{{VAULT_SECRET:" + safePlaceholderTag(fieldOrLocator) + "}}";
        }
        String masked = AUTH_SCHEME.matcher(rawValue).replaceAll("$1{{VAULT_SECRET:AUTH}}");
        masked = BEARER_STANDALONE.matcher(masked).replaceAll("Bearer {{VAULT_SECRET:BEARER}}");
        masked = KV_SECRET_QUOTED.matcher(masked).replaceAll("$1$2$1$3$4{{VAULT_SECRET:$2}}$4");
        return KV_SECRET.matcher(masked).replaceAll("$1$2{{VAULT_SECRET:$1}}");
    }

    private static String safePlaceholderTag(String fieldOrLocator) {
        String lower = fieldOrLocator.toLowerCase(Locale.ROOT);
        for (String key : SENSITIVE_KEYS) {
            if (lower.contains(key)) {
                return key.toUpperCase(Locale.ROOT).replace('-', '_');
            }
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return "REF_" + HexFormat.of().formatHex(md.digest(fieldOrLocator.getBytes(StandardCharsets.UTF_8)))
                    .substring(0, 8).toUpperCase(Locale.ROOT);
        } catch (NoSuchAlgorithmException ex) {
            return "REDACTED";
        }
    }
}
