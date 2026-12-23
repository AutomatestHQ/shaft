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
    private static final Set<String> BROAD_WILDCARDS = Set.of(
            "*.google.com", "*.googleapis.com", "*.microsoft.com", "*.amazonaws.com", "*.cloudflare.com");
    private static final List<String> BOUNCE_HOST_MARKERS = List.of(
            "translate.google.", "webcache.googleusercontent.com", "ampproject.org", "web.archive.org");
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
            String p = pattern == null ? "" : pattern.trim().toLowerCase(Locale.ROOT);
            if (BROAD_WILDCARDS.contains(p)) {
                throw new IllegalArgumentException("Broad multi-tenant wildcard rejected in allowlist: " + pattern);
            }
        }
    }

    /** Returns {@code true} when {@code rawUrl} targets an allowed origin with no bounce-proxy bypass. */
    public static boolean isAllowed(String rawUrl, Set<String> exactAllowedHosts) {
        return isAllowed(rawUrl, exactAllowedHosts, 0);
    }

    private static boolean isAllowed(@Nullable String rawUrl, @Nullable Set<String> exactAllowedHosts, int depth) {
        URI uri = parseHttpUri(rawUrl, exactAllowedHosts, depth);
        if (uri == null || exactAllowedHosts == null) {
            return false;
        }
        String host = lowerOrEmpty(uri.getHost());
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
        return exactAllowedHosts.stream()
                .filter(h -> h != null && !h.isBlank())
                .map(h -> h.trim().toLowerCase(Locale.ROOT))
                .anyMatch(host::equals);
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
        String key = pair.substring(0, eq).toLowerCase(Locale.ROOT);
        if (!REDIRECT_KEYS.contains(key)) {
            return false;
        }
        String decoded = decodeBounded(pair.substring(eq + 1));
        if (decoded == null) {
            return true;
        }
        String candidate = normalizeRedirectCandidate(decoded);
        String lower = candidate.toLowerCase(Locale.ROOT);
        boolean isHttp = lower.startsWith("http://") || lower.startsWith("https://");
        return isHttp && !isAllowed(candidate, allowedHosts, depth + 1);
    }

    private static String normalizeRedirectCandidate(String decoded) {
        String candidate = decoded.trim();
        return candidate.startsWith("//") ? "https:" + candidate : candidate;
    }

    private static @Nullable String decodeBounded(String raw) {
        String current = raw;
        try {
            for (int i = 0; i < 3; i++) {
                String next = URLDecoder.decode(current, StandardCharsets.UTF_8);
                if (next.equals(current)) {
                    return next;
                }
                current = next;
            }
            return current;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
