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
    private static final Pattern AUTH_HEADER_SCHEME = Pattern.compile(
            "(?i)\\b(?:Bearer|Basic)\\s++[A-Za-z0-9._~+/=-]++");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(password|passwd|secret|token|authorization|api[_-]?key)\\s*+[:=]\\s*+(?:\"[^\"\\r\\n]*+\"|'[^'\\r\\n]*+'|\\S++)");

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
        scrubbed = AUTH_HEADER_SCHEME.matcher(scrubbed).replaceAll("");
        scrubbed = SECRET.matcher(scrubbed).replaceAll("");
        scrubbed = stripEmails(scrubbed);
        return scrubbed.trim();
    }

    private static String stripEmails(String text) {
        int at = text.indexOf('@');
        if (at < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int cursor = 0;
        while (at >= 0) {
            int start = scanEmailLocalStart(text, at, cursor);
            int end = scanEmailDomainEnd(text, at);
            if (start < at && isValidEmailDomain(text, at + 1, end)) {
                out.append(text, cursor, start);
                cursor = end;
                at = text.indexOf('@', cursor);
            } else {
                at = text.indexOf('@', at + 1);
            }
        }
        out.append(text, cursor, text.length());
        return out.toString();
    }

    private static int scanEmailLocalStart(String text, int at, int cursor) {
        int pos = at;
        while (pos > cursor && isLocalChar(text.charAt(pos - 1))) {
            pos--;
        }
        return pos;
    }

    private static int scanEmailDomainEnd(String text, int at) {
        int pos = at + 1;
        while (pos < text.length() && isDomainChar(text.charAt(pos))) {
            pos++;
        }
        while (pos > at + 1 && text.charAt(pos - 1) == '.') {
            pos--;
        }
        return pos;
    }

    private static boolean isValidEmailDomain(String text, int start, int end) {
        for (int i = end - 1; i >= start; i--) {
            if (text.charAt(i) == '.') {
                return i > start && (end - i - 1) >= 2;
            }
        }
        return false;
    }

    private static boolean isLocalChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '.' || ch == '_' || ch == '%' || ch == '+' || ch == '-';
    }

    private static boolean isDomainChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '-' || ch == '.';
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
        value.put("impactedTestCount", 1);
        value.put("directCallersCount", 1);
        value.put("blastRadiusDepth", 1);
        value.put("graphProvenance", "asm");
        return value;
    }

    /**
     * Builds the sanitized autoheal payload with blast-radius impact fields.
     *
     * @param runId run id
     * @param threadId thread id
     * @param stepName step name
     * @param originalLocator original locator
     * @param healedLocator healed locator
     * @param healingStrategy strategy
     * @param confidenceScore confidence
     * @param confidenceDelta delta
     * @param retryAttempt retry
     * @param quarantineCandidate quarantine flag
     * @param elapsedMs elapsed
     * @param impactedTestCount reverse-caller fan-in
     * @param directCallersCount direct callers
     * @param blastRadiusDepth closure depth
     * @param graphProvenance asm or scip
     * @return sanitized payload
     */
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
            long elapsedMs,
            int impactedTestCount,
            int directCallersCount,
            int blastRadiusDepth,
            String graphProvenance) {
        Map<String, Object> value = autoHealValue(
                runId, threadId, stepName, originalLocator, healedLocator, healingStrategy,
                confidenceScore, confidenceDelta, retryAttempt, quarantineCandidate, elapsedMs);
        value.put("impactedTestCount", Math.max(1, impactedTestCount));
        value.put("directCallersCount", Math.max(1, directCallersCount));
        value.put("blastRadiusDepth", Math.max(1, blastRadiusDepth));
        value.put("graphProvenance", graphProvenance == null || graphProvenance.isBlank() ? "asm" : scrub(graphProvenance));
        return value;
    }
}
