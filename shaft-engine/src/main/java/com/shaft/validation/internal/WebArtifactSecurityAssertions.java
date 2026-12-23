package com.shaft.validation.internal;

import com.shaft.gui.browser.internal.BrowserEgressPolicyGuard;

import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reusable response-header, {@code postMessage} targetOrigin, and public-only URL fetch assertions
 * (CVE-2026-47119, CVE-2026-4308) (#8581).
 */
public final class WebArtifactSecurityAssertions {
    private static final Pattern WILDCARD_POST_MESSAGE =
            Pattern.compile("postMessage\\s*\\(.*?,\\s*['\"]\\*['\"]\\s*\\)", Pattern.DOTALL);

    private WebArtifactSecurityAssertions() {
        throw new IllegalStateException("Utility class");
    }

    /** Checks SVG/media response headers enforce strict {@code CSP: sandbox}, {@code nosniff}, and {@code HttpOnly} cookies. */
    public static List<String> checkSvgResponseHeaders(Map<String, String> headers) {
        String cookie = header(headers, "set-cookie");
        return checkSvgResponseHeaders(headers, cookie.isEmpty() ? List.of() : List.of(cookie));
    }

    /** Checks SVG/media response headers including multiple {@code Set-Cookie} header values. */
    public static List<String> checkSvgResponseHeaders(Map<String, String> headers, List<String> setCookies) {
        List<String> issues = new ArrayList<>();
        String csp = header(headers, "content-security-policy");
        if (!hasSafeSandboxDirective(csp)) {
            issues.add("Missing safe Content-Security-Policy sandbox directive for SVG/media endpoint (CVE-2026-47119).");
        }
        String nosniff = header(headers, "x-content-type-options");
        if (!"nosniff".equalsIgnoreCase(nosniff.trim())) {
            issues.add("Missing X-Content-Type-Options: nosniff header.");
        }
        for (String cookie : setCookies == null ? List.<String>of() : setCookies) {
            if (cookie != null && !cookie.isBlank() && !hasHttpOnlyAttribute(cookie)) {
                issues.add("Set-Cookie header missing HttpOnly attribute.");
            }
        }
        return List.copyOf(issues);
    }

    /** Returns {@code true} when JavaScript contains wildcard {@code postMessage(..., '*')} calls. */
    public static boolean hasWildcardPostMessage(String scriptSource) {
        return scriptSource != null && WILDCARD_POST_MESSAGE.matcher(scriptSource).find();
    }

    /** Returns {@code true} when {@code rawUrl} resolves solely to globally routable public IPs. */
    public static boolean isPublicHttpUrl(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            for (InetAddress addr : InetAddress.getAllByName(host)) {
                if (!BrowserEgressPolicyGuard.isPublicAddress(addr)) {
                    return false;
                }
            }
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static boolean hasSafeSandboxDirective(String csp) {
        for (String directive : csp.split(";", -1)) {
            String[] tokens = directive.trim().toLowerCase(Locale.ROOT).split("\\s+");
            if (tokens.length > 0 && "sandbox".equals(tokens[0])) {
                Set<String> flags = Set.copyOf(Arrays.asList(tokens).subList(1, tokens.length));
                return !(flags.contains("allow-scripts") && flags.contains("allow-same-origin"));
            }
        }
        return false;
    }

    private static boolean hasHttpOnlyAttribute(String cookie) {
        String[] parts = cookie.split(";", -1);
        for (int i = 1; i < parts.length; i++) {
            if ("httponly".equalsIgnoreCase(parts[i].trim())) {
                return true;
            }
        }
        return false;
    }

    private static String header(Map<String, String> headers, String targetLower) {
        if (headers == null) {
            return "";
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().toLowerCase(Locale.ROOT).equals(targetLower)) {
                return entry.getValue() == null ? "" : entry.getValue();
            }
        }
        return "";
    }
}
