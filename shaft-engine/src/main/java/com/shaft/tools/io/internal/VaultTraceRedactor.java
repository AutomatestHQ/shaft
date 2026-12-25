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
    private static final Pattern BUILTIN_PATTERN = Pattern.compile(
            "(?i:Bearer)[ \\t]++[^\\s\"'<>]++"
                    + "|(?i:Basic)[ \\t]++[A-Za-z0-9+/=]++"
                    + "|(?i:Set-Cookie|Cookie)[ \\t]*+:[ \\t]*+[^\\r\\n]++"
                    + "|eyJ[A-Za-z0-9_-]{8,}+\\.[A-Za-z0-9_-]{8,}+\\.[A-Za-z0-9_-]{8,}+"
                    + "|(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}+"
                    + "|github_pat_[A-Za-z0-9_]{20,}+"
                    + "|AKIA[0-9A-Z]{16}"
                    + "|AIza[^\\s\"'<>]{10,}+"
                    + "|sk-[^\\s\"'<>]{10,}+");

    private record Span(int start, int end) {
    }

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
     * Collects structured credential spans (Bearer/Basic/Cookie/JWT/GitHub/AWS/Google/sk-)
     * and literal {@code vaultSecrets} spans separately, merges overlapping intervals, and
     * replaces them in one left-to-right pass so emitted {@code [vault:<sha256-8>]} tokens
     * are never re-scanned or leaked.
     *
     * @param payload raw report, HTML, JSON, HAR, or log string
     * @param vaultSecrets registered secret values to replace with {@code [vault:<sha256-8>]}
     * @return redacted string guaranteed to contain zero plaintext vault secret bytes
     */
    public static String redact(@Nullable String payload, @Nullable Collection<String> vaultSecrets) {
        if (payload == null || payload.isEmpty()) {
            return "";
        }
        List<Span> spans = new ArrayList<>();
        collectBuiltinSpans(payload, spans);
        collectLiteralSpans(payload, vaultSecrets, spans);
        if (spans.isEmpty()) {
            return payload;
        }
        List<Span> merged = mergeSpans(spans);
        StringBuilder out = new StringBuilder(payload.length());
        int cursor = 0;
        for (Span span : merged) {
            out.append(payload, cursor, span.start());
            out.append(vaultToken(payload.substring(span.start(), span.end())));
            cursor = span.end();
        }
        out.append(payload, cursor, payload.length());
        return out.toString();
    }

    private static void collectBuiltinSpans(String payload, List<Span> spans) {
        Matcher matcher = BUILTIN_PATTERN.matcher(payload);
        while (matcher.find()) {
            spans.add(new Span(matcher.start(), matcher.end()));
        }
    }

    private static void collectLiteralSpans(
            String payload, @Nullable Collection<String> vaultSecrets, List<Span> spans) {
        if (vaultSecrets == null || vaultSecrets.isEmpty()) {
            return;
        }
        for (String secret : vaultSecrets) {
            if (secret == null || secret.isEmpty()) {
                continue;
            }
            int from = 0;
            while (from < payload.length()) {
                int idx = payload.indexOf(secret, from);
                if (idx < 0) {
                    break;
                }
                spans.add(new Span(idx, idx + secret.length()));
                from = idx + secret.length();
            }
        }
    }

    private static List<Span> mergeSpans(List<Span> spans) {
        spans.sort(Comparator.comparingInt(Span::start)
                .thenComparing(Comparator.comparingInt(Span::end).reversed()));
        List<Span> merged = new ArrayList<>(spans.size());
        Span current = spans.get(0);
        for (int i = 1; i < spans.size(); i++) {
            Span next = spans.get(i);
            if (next.start() <= current.end()) {
                current = new Span(current.start(), Math.max(current.end(), next.end()));
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        return merged;
    }
}
