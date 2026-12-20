package com.shaft.tools.io.internal.agui;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * INV-03 sanitizer for ChaosHub AG-UI payloads. Strips source locations, DOM, credentials, and PII
 * before JSON serialization.
 */
public final class ChaosHubAguiSanitizer {
    private static final Pattern SOURCE_LOCATION = Pattern.compile(
            "(?i)([A-Za-z0-9_./\\\\-]+\\.(java|kt|py|js|ts):\\d+)");
    private static final Pattern HTML = Pattern.compile("(?is)<[^>]+>");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(password|passwd|secret|token|authorization|api[_-]?key)\\s*[:=]\\s*\\S+");

    private ChaosHubAguiSanitizer() {
        throw new IllegalStateException("Utility class");
    }

    /** Returns a SHA-256 hex digest, or empty when {@code value} is blank. */
    public static String hash(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Removes forbidden INV-03 fragments from free-form text. */
    public static String scrub(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String scrubbed = SOURCE_LOCATION.matcher(value).replaceAll("");
        scrubbed = HTML.matcher(scrubbed).replaceAll("");
        scrubbed = SECRET.matcher(scrubbed).replaceAll("");
        return scrubbed.trim();
    }

    /** Builds the sanitized {@code chaoshub:shaft_autoheal} value object. */
    public static Map<String, Object> autoHealValue(
            String runId,
            String threadId,
            String stepName,
            String originalLocator,
            String healedLocator,
            String healingStrategy,
            double confidenceScore,
            double confidenceDelta,
            int retryAttempt,
            boolean quarantineCandidate,
            long elapsedMs) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("runId", scrub(runId));
        value.put("threadId", scrub(threadId));
        value.put("stepName", hash(stepName));
        value.put("originalLocatorHash", hash(originalLocator));
        value.put("healedLocatorHash", hash(healedLocator));
        value.put("healingStrategy", scrub(healingStrategy).toLowerCase(Locale.ROOT));
        value.put("confidenceScore", confidenceScore);
        value.put("confidenceDelta", confidenceDelta);
        value.put("retryAttempt", retryAttempt);
        value.put("quarantineCandidate", quarantineCandidate);
        value.put("elapsedMs", elapsedMs);
        return value;
    }
}
