package com.shaft.validation.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * PoC-verified Security Header, Cookie ({@code HttpOnly}/{@code Secure}/{@code SameSite}), and
 * CORS Origin Reflection probe (#8611 / #8613).
 */
public final class SecurityHeadersAndCookieProbe {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final String CANARY_ORIGIN = "https://canary-origin.invalid";

    private SecurityHeadersAndCookieProbe() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Probes {@code targetUri} for missing hardening headers, insecure {@code Set-Cookie} attributes,
     * and reflected CORS origins with {@code Access-Control-Allow-Credentials: true}.
     *
     * @param client       JDK {@link HttpClient} with {@link HttpClient.Redirect#NEVER}
     * @param targetUri    target URI (must pass {@link DastTargetGuard})
     * @param allowedHosts explicit target host allowlist
     * @return list of deterministic {@link PocReceipt} findings (both pass and confirmed flaws)
     * @throws Exception when the HTTP request fails or host/client is blocked
     */
    public static List<PocReceipt> inspect(HttpClient client, URI targetUri, Set<String> allowedHosts)
            throws Exception {
        DastTargetGuard.assertSafeClient(client);
        DastTargetGuard.assertAllowedTarget(targetUri, allowedHosts);
        HttpRequest req = HttpRequest.newBuilder(targetUri)
                .timeout(REQUEST_TIMEOUT)
                .header("Origin", CANARY_ORIGIN)
                .GET()
                .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        return evaluateHeaders(targetUri, resp.statusCode(), resp.headers());
    }

    static List<PocReceipt> evaluateHeaders(URI targetUri, int status, HttpHeaders headers) {
        String path = targetUri.getRawPath() == null || targetUri.getRawPath().isBlank() ? "/" : targetUri.getRawPath();
        boolean isHttps = "https".equalsIgnoreCase(targetUri.getScheme());
        List<PocReceipt> receipts = new ArrayList<>();
        receipts.add(checkRequiredHeaders(path, status, headers));
        receipts.add(checkCookies(path, status, isHttps, headers));
        receipts.add(checkCorsReflection(path, status, headers));
        return List.copyOf(receipts);
    }

    private static PocReceipt checkRequiredHeaders(String path, int status, HttpHeaders headers) {
        List<String> missing = new ArrayList<>();
        for (String h : List.of("X-Content-Type-Options", "X-Frame-Options", "Content-Security-Policy")) {
            if (headers.firstValue(h).orElse("").isBlank()) {
                missing.add(h);
            }
        }
        boolean vuln = !missing.isEmpty();
        return new PocReceipt(
                "SHAFT-DAST-HDR-001", "CWE-693", "GET", path, status, 0, vuln,
                vuln ? "Missing security header(s): " + String.join(", ", missing)
                        : "Core security headers present.");
    }

    private static PocReceipt checkCookies(String path, int status, boolean isHttps, HttpHeaders headers) {
        List<String> weakCookies = new ArrayList<>();
        for (String cookie : headers.allValues("Set-Cookie")) {
            if (!cookieAttributesSecure(cookie, isHttps)) {
                weakCookies.add(extractCookieName(cookie));
            }
        }
        boolean vuln = !weakCookies.isEmpty();
        return new PocReceipt(
                "SHAFT-DAST-COOKIE-001", "CWE-614", "GET", path, status, 0, vuln,
                vuln ? "Cookie(s) missing HttpOnly, SameSite, or Secure ([vault]-value redacted): "
                        + String.join(", ", weakCookies)
                        : "All Set-Cookie headers enforce HttpOnly, SameSite, and required Secure flags.");
    }

    static boolean cookieAttributesSecure(String cookie, boolean isHttps) {
        String[] parts = cookie.split(";", -1);
        boolean httpOnly = false;
        boolean secure = false;
        String sameSite = "";
        for (int i = 1; i < parts.length; i++) {
            String attr = parts[i].trim().toLowerCase(Locale.ROOT);
            int eq = attr.indexOf('=');
            if ("httponly".equals(attr)) {
                httpOnly = true;
            } else if ("secure".equals(attr)) {
                secure = true;
            } else if (eq > 0 && "samesite".equals(attr.substring(0, eq).trim())) {
                sameSite = attr.substring(eq + 1).trim();
            }
        }
        boolean validSameSite = "strict".equals(sameSite) || "lax".equals(sameSite) || "none".equals(sameSite);
        boolean needsSecure = isHttps || "none".equals(sameSite);
        return httpOnly && validSameSite && (!needsSecure || secure);
    }

    private static String extractCookieName(String cookie) {
        int eq = cookie.indexOf('=');
        return eq > 0 ? cookie.substring(0, eq).trim() : "cookie";
    }

    private static PocReceipt checkCorsReflection(String path, int status, HttpHeaders headers) {
        String acao = headers.firstValue("Access-Control-Allow-Origin").orElse("").trim();
        String acac = headers.firstValue("Access-Control-Allow-Credentials").orElse("").trim();
        boolean reflectedWithCreds = CANARY_ORIGIN.equalsIgnoreCase(acao) && "true".equalsIgnoreCase(acac);
        return new PocReceipt(
                "SHAFT-DAST-CORS-001", "CWE-942", "GET", path, status, 0, reflectedWithCreds,
                reflectedWithCreds
                        ? "Server reflected arbitrary Origin with Access-Control-Allow-Credentials: true."
                        : "CORS origin reflection with credentials blocked.");
    }
}
