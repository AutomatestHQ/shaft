package com.shaft.validation.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Fail-closed target host and HTTP client guard for SHAFT DAST E2E probes (#8611 / #8613).
 * Refuses any target outside loopback ({@code 127.0.0.1}, {@code localhost}, {@code ::1})
 * unless explicitly allowlisted via {@code allowedHosts} or {@code shaft.security.allowedHosts},
 * and refuses clients configured to follow HTTP redirects automatically.
 */
public final class DastTargetGuard {
    /** System property declaring comma-separated additional allowlisted DAST target hosts. */
    public static final String ALLOWED_HOSTS_PROPERTY = "shaft.security.allowedHosts";
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "::1", "[::1]");

    private DastTargetGuard() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Ensures {@code client} disables automatic redirect following so allowlist checks cannot be
     * bypassed via server-side 30x redirects to private or metadata endpoints.
     *
     * @param client JDK {@link HttpClient}
     * @throws SecurityException when {@code client} is null or allows redirects
     */
    public static void assertSafeClient(HttpClient client) {
        if (client == null || client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new SecurityException("DAST probe requires HttpClient with Redirect.NEVER.");
        }
    }

    /**
     * Validates scheme ({@code http}/{@code https}), absence of embedded userinfo, port bounds,
     * IPv4 octet hygiene, and host allowlist.
     *
     * @param targetUri    target URI to probe
     * @param allowedHosts explicitly allowlisted hostnames (nullable/empty allowed for loopback-only)
     * @throws SecurityException when the target violates scheme, host, or allowlist policy
     */
    public static void assertAllowedTarget(URI targetUri, Set<String> allowedHosts) {
        Objects.requireNonNull(targetUri, "targetUri");
        validateSchemeAndPort(targetUri);
        if (targetUri.getRawUserInfo() != null) {
            throw new SecurityException("DAST probe rejected URI with embedded userinfo.");
        }
        String host = requireNormalizedHost(targetUri);
        validateIpv4LiteralIfNumeric(host);
        if (!LOOPBACK_HOSTS.contains(host) && !combineAllowlist(allowedHosts).contains(host)) {
            throw new SecurityException("DAST probe blocked outside explicit target allowlist: " + host);
        }
    }

    private static void validateSchemeAndPort(URI targetUri) {
        String scheme = targetUri.getScheme() == null ? "" : targetUri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new SecurityException("DAST probe requires http or https scheme, got: " + scheme);
        }
        int port = targetUri.getPort();
        if (port < -1 || port == 0 || port > 65535) {
            throw new SecurityException("DAST probe rejected invalid port: " + port);
        }
    }

    private static String requireNormalizedHost(URI targetUri) {
        String rawHost = targetUri.getHost();
        if (rawHost == null || rawHost.isBlank()) {
            throw new SecurityException("DAST probe rejected URI without host: " + targetUri);
        }
        return rawHost.trim().toLowerCase(Locale.ROOT);
    }

    private static Set<String> combineAllowlist(Set<String> explicit) {
        Set<String> merged = new LinkedHashSet<>();
        if (explicit != null) {
            for (String h : explicit) {
                if (h != null && !h.isBlank()) {
                    merged.add(h.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        String prop = System.getProperty(ALLOWED_HOSTS_PROPERTY, "");
        for (String part : prop.split(",", -1)) {
            String trimmed = part.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                merged.add(trimmed);
            }
        }
        return merged;
    }

    private static void validateIpv4LiteralIfNumeric(String host) {
        if (!isDigitsAndDots(host)) {
            return;
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            throw new SecurityException("DAST probe rejected malformed IPv4 host: " + host);
        }
        for (String part : parts) {
            validateIpv4Octet(host, part);
        }
    }

    private static boolean isDigitsAndDots(String host) {
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if ((c < '0' || c > '9') && c != '.') {
                return false;
            }
        }
        return true;
    }

    private static void validateIpv4Octet(String host, String part) {
        if (part.isEmpty() || part.length() > 3 || (part.length() > 1 && part.charAt(0) == '0')) {
            throw new SecurityException("DAST probe rejected leading-zero, oversized, or empty IPv4 octet: " + host);
        }
        int val = Integer.parseInt(part);
        if (val < 0 || val > 255) {
            throw new SecurityException("DAST probe rejected out-of-range IPv4 octet: " + host);
        }
    }
}
