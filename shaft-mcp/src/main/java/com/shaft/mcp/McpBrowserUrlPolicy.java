package com.shaft.mcp;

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

    private static boolean isAllowed(String rawUrl, Set<String> exactAllowedHosts, int depth) {
        if (depth > MAX_NESTED_DEPTH || rawUrl == null || rawUrl.isBlank()
                || exactAllowedHosts == null || exactAllowedHosts.isEmpty()) {
            return false;
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (host.isEmpty() || isBounceHost(host)) {
            return false;
        }
        if (containsDisallowedRedirectParam(uri.getRawQuery(), exactAllowedHosts, depth)) {
            return false;
        }
        return exactAllowedHosts.stream().filter(h -> h != null && !h.isBlank())
                .map(h -> h.trim().toLowerCase(Locale.ROOT)).anyMatch(host::equals);
    }

    private static boolean isBounceHost(String host) {
        for (String marker : BOUNCE_HOST_MARKERS) {
            if (host.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsDisallowedRedirectParam(String rawQuery, Set<String> allowedHosts, int depth) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return false;
        }
        for (String pair : rawQuery.split("&", -1)) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = pair.substring(0, eq).toLowerCase(Locale.ROOT);
            if (!REDIRECT_KEYS.contains(key)) {
                continue;
            }
            String decoded = decodeBounded(pair.substring(eq + 1));
            if (decoded == null) {
                return true;
            }
            String candidate = decoded.trim();
            String lower = candidate.toLowerCase(Locale.ROOT);
            if (lower.startsWith("//")) {
                candidate = "https:" + candidate;
                lower = candidate.toLowerCase(Locale.ROOT);
            }
            if (lower.startsWith("http://") || lower.startsWith("https://")) {
                if (!isAllowed(candidate, allowedHosts, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String decodeBounded(String raw) {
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
