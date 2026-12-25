package com.shaft.tools.io.internal;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Blind {@code [vault:<sha256-8>]} credential &amp; PII trace redactor for Allure attachments,
 * HAR logs, and MCP responses (#8597).
 */
public final class VaultTraceRedactor {
    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)Bearer[ \\t]++[A-Za-z0-9._~+/=-]++");
    private static final Pattern KEY_PATTERN = Pattern.compile("(?:AIza[0-9A-Za-z_-]{10,}+|sk-[A-Za-z0-9_-]{10,}+)");

    private VaultTraceRedactor() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Computes the deterministic blind vault placeholder {@code [vault:<sha256-8>]} for a secret.
     *
     * @param secret raw secret string
     * @return deterministic blind token preserving correlation without leaking plaintext
     */
    public static String vaultToken(String secret) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest((secret == null ? "" : secret).getBytes(StandardCharsets.UTF_8));
            return "[vault:" + HexFormat.of().formatHex(hash).substring(0, 8) + "]";
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * Redacts every registered vault secret (longest-first to avoid partial substring leakage)
     * plus standard Bearer/API key patterns from {@code payload}.
     *
     * @param payload raw report, HTML, JSON, HAR, or log string
     * @param vaultSecrets registered secret values to replace with {@code [vault:<sha256-8>]}
     * @return redacted string guaranteed to contain zero plaintext vault secret bytes
     */
    public static String redact(@Nullable String payload, @Nullable Collection<String> vaultSecrets) {
        if (payload == null || payload.isEmpty()) {
            return "";
        }
        String result = payload;
        if (vaultSecrets != null && !vaultSecrets.isEmpty()) {
            List<String> ordered = vaultSecrets.stream()
                    .filter(s -> s != null && !s.isEmpty())
                    .distinct()
                    .sorted(Comparator.comparingInt(String::length).reversed())
                    .toList();
            for (String secret : ordered) {
                result = result.replace(secret, vaultToken(secret));
            }
        }
        result = BEARER_PATTERN.matcher(result).replaceAll(m -> vaultToken(m.group()));
        result = KEY_PATTERN.matcher(result).replaceAll(m -> vaultToken(m.group()));
        return result;
    }
}
