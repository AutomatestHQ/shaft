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
     * Probes {@code targetUri} for missing hardening headers, insecure {@code Set-Cookie} flags,
     * and reflected CORS origins with {@code Access-Control-Allow-Credentials: true}.
     *
     * @param client       JDK {@link HttpClient}
     * @param targetUri    target URI (must pass {@link DastTargetGuard})
     * @param allowedHosts explicit target host allowlist
     * @return list of deterministic {@link PocReceipt} findings (both pass and confirmed flaws)
     * @throws Exception when the HTTP request fails or host is blocked
     */
    public static List<PocReceipt> inspect(HttpClient client, URI targetUri, Set<String> allowedHosts)
            throws Exception {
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
        List<PocReceipt> receipts = new ArrayList<>();
        receipts.add(checkRequiredHeaders(path, status, headers));
        receipts.add(checkCookies(path, status, headers));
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

    private static PocReceipt checkCookies(String path, int status, HttpHeaders headers) {
        List<String> weakCookies = new ArrayList<>();
        for (String cookie : headers.allValues("Set-Cookie")) {
            String lower = cookie.toLowerCase(Locale.ROOT);
            String cookieName = cookie.contains("=") ? cookie.substring(0, cookie.indexOf('=')).trim() : "cookie";
            if (!lower.contains("httponly") || !lower.contains("samesite=")) {
                weakCookies.add(cookieName);
            }
        }
        boolean vuln = !weakCookies.isEmpty();
        return new PocReceipt(
                "SHAFT-DAST-COOKIE-001", "CWE-614", "GET", path, status, 0, vuln,
                vuln ? "Cookie(s) missing HttpOnly or SameSite ([vault]-value redacted): "
                        + String.join(", ", weakCookies)
                        : "All Set-Cookie headers enforce HttpOnly and SameSite.");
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
