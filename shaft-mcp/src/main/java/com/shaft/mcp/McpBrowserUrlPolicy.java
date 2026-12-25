package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * URL allowlist policy rejecting broad multi-tenant wildcards and translator/cache bounce redirects
 * (Gemini CLI #23224).
 */
public final class McpBrowserUrlPolicy {
    private static final int MAX_NESTED_DEPTH = 4;
    private static final int MAX_DECODE_PASSES = 4;
    private static final Set<String> BROAD_WILDCARD_SUFFIXES = Set.of(
            "google.com", "googleapis.com", "microsoft.com", "amazonaws.com", "cloudflare.com",
            "github.io", "s3.amazonaws.com", "appspot.com", "azurewebsites.net", "cloudfront.net");
    private static final List<String> BOUNCE_HOST_MARKERS = List.of(
            "translate.google.", "translate.goog", "webcache.googleusercontent.com",
            "ampproject.org", "web.archive.org");
    private static final Set<String> REDIRECT_KEYS = Set.of(
            "u", "url", "redirect", "redirect_uri", "next", "return", "return_to", "dest", "target");

    private McpBrowserUrlPolicy() {
        throw new IllegalStateException("Utility class");
    }

    /** Validates an allowlist pattern list, rejecting broad multi-service wildcards. */
    public static void validateAllowlist(List<String> patterns) {
        if (patterns == null) {
            return;
        }
        for (String pattern : patterns) {
            String normalized = stripTrailingDots(pattern == null ? "" : pattern.trim().toLowerCase(Locale.ROOT));
            if (isBroadWildcard(normalized)) {
                throw new IllegalArgumentException("Broad multi-tenant wildcard rejected in allowlist: " + pattern);
            }
        }
    }

    private static boolean isBroadWildcard(String p) {
        if (p.isEmpty()) {
            return false;
        }
        if ("*".equals(p) || "*.".equals(p) || p.contains("**")) {
            return true;
        }
        if (!p.startsWith("*.")) {
            return p.indexOf('*') >= 0;
        }
        String suffix = p.substring(2);
        if (suffix.indexOf('*') >= 0 || suffix.indexOf('.') < 0
                || suffix.startsWith(".") || suffix.contains("..")) {
            return true;
        }
        return BROAD_WILDCARD_SUFFIXES.stream()
                .anyMatch(broad -> suffix.equals(broad) || suffix.endsWith("." + broad));
    }

    /** Returns {@code true} when {@code rawUrl} targets an allowed origin with no bounce-proxy bypass. */
    public static boolean isAllowed(String rawUrl, Set<String> exactAllowedHosts) {
        return isAllowed(rawUrl, exactAllowedHosts, 0);
    }

    private static boolean isAllowed(@Nullable String rawUrl, @Nullable Set<String> exactAllowedHosts, int depth) {
        URI uri = parseHttpUri(rawUrl, exactAllowedHosts, depth);
        if (uri == null || exactAllowedHosts == null || uri.getRawUserInfo() != null) {
            return false;
        }
        String host = stripTrailingDots(lowerOrEmpty(uri.getHost()));
        if (host.isEmpty() || isBounceHost(host)) {
            return false;
        }
        if (containsDisallowedRedirectParam(uri.getRawQuery(), exactAllowedHosts, depth)) {
            return false;
        }
        return matchesExactHost(host, exactAllowedHosts);
    }

    private static @Nullable URI parseHttpUri(@Nullable String rawUrl, @Nullable Set<String> allowed, int depth) {
        if (depth > MAX_NESTED_DEPTH || rawUrl == null || rawUrl.isBlank() || allowed == null || allowed.isEmpty()) {
            return null;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = lowerOrEmpty(uri.getScheme());
            return ("http".equals(scheme) || "https".equals(scheme)) ? uri : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean matchesExactHost(String host, Set<String> exactAllowedHosts) {
        for (String raw : exactAllowedHosts) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String pattern = stripTrailingDots(raw.trim().toLowerCase(Locale.ROOT));
            if (host.equals(pattern)) {
                return true;
            }
            if (pattern.startsWith("*.") && !isBroadWildcard(pattern)) {
                String suffix = pattern.substring(1);
                if (host.length() > suffix.length() && host.endsWith(suffix)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String stripTrailingDots(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '.') {
            end--;
        }
        return end == value.length() ? value : value.substring(0, end);
    }

    private static String lowerOrEmpty(@Nullable String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static boolean isBounceHost(String host) {
        for (String marker : BOUNCE_HOST_MARKERS) {
            if (host.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsDisallowedRedirectParam(@Nullable String rawQuery, Set<String> allowedHosts, int depth) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return false;
        }
        for (String pair : rawQuery.split("&", -1)) {
            if (isDisallowedRedirectPair(pair, allowedHosts, depth)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDisallowedRedirectPair(String pair, Set<String> allowedHosts, int depth) {
        int eq = pair.indexOf('=');
        if (eq <= 0) {
            return false;
        }
        String rawKey = decodeBounded(pair.substring(0, eq));
        if (rawKey == null) {
            return true;
        }
        String key = rawKey.trim().toLowerCase(Locale.ROOT);
        if (!REDIRECT_KEYS.contains(key)) {
            return false;
        }
        String decoded = decodeBounded(pair.substring(eq + 1));
        if (decoded == null) {
            return true;
        }
        return isUnsafeRedirectTarget(decoded, allowedHosts, depth);
    }

    private static boolean isUnsafeRedirectTarget(String decoded, Set<String> allowedHosts, int depth) {
        if (containsAsciiControl(decoded)) {
            return true;
        }
        String candidate = normalizeRedirectCandidate(decoded);
        String lower = candidate.toLowerCase(Locale.ROOT);
        int schemeSep = lower.indexOf(':');
        if (schemeSep > 0 && isSchemePrefix(lower.substring(0, schemeSep))) {
            boolean isHttp = lower.startsWith("http://") || lower.startsWith("https://");
            return !isHttp || !isAllowed(candidate, allowedHosts, depth + 1);
        }
        return false;
    }

    private static boolean containsAsciiControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x1F || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSchemePrefix(String candidate) {
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            boolean ok = Character.isLetterOrDigit(c) || c == '+' || c == '-' || c == '.';
            if (!ok) {
                return false;
            }
        }
        return !candidate.isEmpty() && Character.isLetter(candidate.charAt(0));
    }

    private static String normalizeRedirectCandidate(String decoded) {
        String candidate = decoded.trim().replace('\\', '/');
        return candidate.startsWith("//") ? "https:" + candidate : candidate;
    }

    private static @Nullable String decodeBounded(String raw) {
        String current = raw;
        try {
            for (int i = 0; i < MAX_DECODE_PASSES; i++) {
                String next = URLDecoder.decode(current, StandardCharsets.UTF_8);
                if (next.equals(current)) {
                    return next;
                }
                current = next;
            }
            return null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
