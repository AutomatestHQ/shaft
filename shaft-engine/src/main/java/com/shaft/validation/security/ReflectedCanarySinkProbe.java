package com.shaft.validation.security;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * Benign non-executing reflected XSS canary and open-redirect probe with zero external callbacks
 * (#8611 / #8613).
 */
public final class ReflectedCanarySinkProbe {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final String CANARY_MARKER = "shaftCanary9x7\"<>";
    private static final String REDIRECT_CANARY = "https://canary-redirect.invalid/path";

    private ReflectedCanarySinkProbe() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Sends a benign non-executing marker in query parameter {@code paramName} and confirms a
     * reflected XSS sink only when the raw unencoded {@code <>"} marker is reflected in an HTML response.
     *
     * @param client       JDK {@link HttpClient} with {@link HttpClient.Redirect#NEVER}
     * @param baseUri      target URI (must pass {@link DastTargetGuard})
     * @param allowedHosts explicit target host allowlist
     * @param paramName    query parameter name to probe
     * @return deterministic {@link PocReceipt}
     * @throws Exception when the HTTP request fails or host/client is blocked
     */
    public static PocReceipt verifyReflectedCanaryEscaped(
            HttpClient client,
            URI baseUri,
            Set<String> allowedHosts,
            String paramName) throws Exception {
        DastTargetGuard.assertSafeClient(client);
        DastTargetGuard.assertAllowedTarget(baseUri, allowedHosts);
        URI probeUri = appendQueryParam(baseUri, paramName, CANARY_MARKER);
        HttpRequest req = HttpRequest.newBuilder(probeUri).timeout(REQUEST_TIMEOUT).GET().build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        String contentType = resp.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
        String body = resp.body() == null ? "" : resp.body();
        boolean htmlLike = contentType.isEmpty() || contentType.contains("html");
        boolean reflectedUnescaped = htmlLike && body.contains(CANARY_MARKER);
        return new PocReceipt(
                "SHAFT-DAST-XSS-001", "CWE-79", "GET", safePath(baseUri),
                resp.statusCode(), 0, reflectedUnescaped,
                reflectedUnescaped
                        ? "Unescaped canary markup reflected in HTML response for param '" + paramName + "'."
                        : "Canary properly encoded or not reflected.");
    }

    /**
     * Probes an allowlisted endpoint for open redirect by passing a non-routable {@code .invalid} URL
     * in {@code redirectParam} and checking the {@code Location} header without following redirects.
     *
     * @param client        JDK {@link HttpClient} with {@link HttpClient.Redirect#NEVER}
     * @param baseUri       target URI (must pass {@link DastTargetGuard})
     * @param allowedHosts  explicit target host allowlist
     * @param redirectParam query parameter controlling redirect target
     * @return deterministic {@link PocReceipt}
     * @throws Exception when the HTTP request fails or host/client is blocked
     */
    public static PocReceipt verifyOpenRedirectBlocked(
            HttpClient client,
            URI baseUri,
            Set<String> allowedHosts,
            String redirectParam) throws Exception {
        DastTargetGuard.assertSafeClient(client);
        DastTargetGuard.assertAllowedTarget(baseUri, allowedHosts);
        URI probeUri = appendQueryParam(baseUri, redirectParam, REDIRECT_CANARY);
        HttpRequest req = HttpRequest.newBuilder(probeUri).timeout(REQUEST_TIMEOUT).GET().build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        String location = resp.headers().firstValue("Location").orElse("").trim();
        boolean openRedirect = resp.statusCode() >= 300 && resp.statusCode() < 400
                && location.toLowerCase(Locale.ROOT).startsWith("https://canary-redirect.invalid");
        return new PocReceipt(
                "SHAFT-DAST-REDIR-001", "CWE-601", "GET", safePath(baseUri),
                resp.statusCode(), 0, openRedirect,
                openRedirect
                        ? "Open redirect reflected untrusted Location target for param '" + redirectParam + "'."
                        : "Untrusted redirect target rejected.");
    }

    static URI appendQueryParam(URI base, String key, String value) {
        String encodedKey = URLEncoder.encode(key == null ? "q" : key, StandardCharsets.UTF_8);
        String encodedVal = URLEncoder.encode(value, StandardCharsets.UTF_8);
        String baseStr = base.toString();
        int hashIdx = baseStr.indexOf('#');
        String beforeHash = hashIdx >= 0 ? baseStr.substring(0, hashIdx) : baseStr;
        String fragment = hashIdx >= 0 ? baseStr.substring(hashIdx) : "";
        String sep = base.getRawQuery() == null ? "?" : "&";
        return URI.create(beforeHash + sep + encodedKey + "=" + encodedVal + fragment);
    }

    private static String safePath(URI uri) {
        return uri.getRawPath() == null || uri.getRawPath().isBlank() ? "/" : uri.getRawPath();
    }
}
