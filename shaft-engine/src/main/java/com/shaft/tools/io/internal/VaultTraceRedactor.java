package com.shaft.tools.io.internal;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Single-pass non-overlapping blind {@code [vault:<sha256-8>]} credential &amp; PII trace
 * redactor for Allure attachments, HAR logs, and MCP responses (#8597).
 */
public final class VaultTraceRedactor {
    private static final String BUILTIN_SECRET_REGEX =
            "(?i)Bearer[ \\t]++[A-Za-z0-9._~+/=-]++"
                    + "|(?i)Basic[ \\t]++[A-Za-z0-9+/=]++"
                    + "|(?i)(?:Set-Cookie|Cookie)[ \\t]*+:[ \\t]*+[^\\r\\n]++"
                    + "|eyJ[A-Za-z0-9_-]{8,}+\\.[A-Za-z0-9_-]{8,}+\\.[A-Za-z0-9_-]{8,}+"
                    + "|(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}+"
                    + "|github_pat_[A-Za-z0-9_]{20,}+"
                    + "|AKIA[0-9A-Z]{16}"
                    + "|AIza[0-9A-Za-z_-]{10,}+"
                    + "|sk-[A-Za-z0-9_-]{10,}+";
    private static final Pattern BUILTIN_PATTERN = Pattern.compile(BUILTIN_SECRET_REGEX);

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
     * Redacts structured credential patterns (Bearer/Basic/Cookie/JWT/GitHub/AWS/Google/sk-)
     * and registered vault secrets in a single non-overlapping pass so emitted
     * {@code [vault:<sha256-8>]} tokens are never re-scanned or expanded.
     *
     * @param payload raw report, HTML, JSON, HAR, or log string
     * @param vaultSecrets registered secret values to replace with {@code [vault:<sha256-8>]}
     * @return redacted string guaranteed to contain zero plaintext vault secret bytes
     */
    public static String redact(@Nullable String payload, @Nullable Collection<String> vaultSecrets) {
        if (payload == null || payload.isEmpty()) {
            return "";
        }
        Pattern combined = buildCombinedPattern(vaultSecrets);
        Matcher matcher = combined.matcher(payload);
        StringBuilder out = new StringBuilder(payload.length());
        while (matcher.find()) {
            matcher.appendReplacement(out, Matcher.quoteReplacement(vaultToken(matcher.group())));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static Pattern buildCombinedPattern(@Nullable Collection<String> vaultSecrets) {
        if (vaultSecrets == null || vaultSecrets.isEmpty()) {
            return BUILTIN_PATTERN;
        }
        List<String> literals = new ArrayList<>();
        for (String secret : vaultSecrets) {
            if (secret != null && !secret.isEmpty() && !literals.contains(secret)) {
                literals.add(secret);
            }
        }
        if (literals.isEmpty()) {
            return BUILTIN_PATTERN;
        }
        literals.sort(Comparator.comparingInt(String::length).reversed());
        StringBuilder regex = new StringBuilder(BUILTIN_SECRET_REGEX);
        for (String secret : literals) {
            regex.append('|').append(Pattern.quote(secret));
        }
        return Pattern.compile(regex.toString());
    }
}
