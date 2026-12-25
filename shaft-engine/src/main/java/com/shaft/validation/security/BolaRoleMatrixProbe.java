package com.shaft.validation.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;

/**
 * PoC-verified BOLA / IDOR cross-tenant authorization replay probe (inspired defensively by
 * Onlook {@code CVE-2026-65013}, #8611 / #8613). Fails closed on non-allowlisted hosts and never
 * logs or echoes raw bearer tokens.
 */
public final class BolaRoleMatrixProbe {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private BolaRoleMatrixProbe() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Replays a GET request against {@code targetUri} as the owner token and then as a challenger
     * (or unauthenticated when {@code challengerBearerToken} is blank) and flags a confirmed BOLA
     * vulnerability only when both return HTTP 200 and the challenger response contains the owner canary.
     *
     * @param client                  JDK {@link HttpClient}
     * @param targetUri               endpoint URI (must be loopback or in {@code allowedHosts})
     * @param allowedHosts            explicit target host allowlist
     * @param ownerBearerToken        authorized owner token (never echoed)
     * @param challengerBearerToken   unauthorized challenger token, or blank for unauthenticated replay
     * @param sensitiveCanarySubstring non-empty owner-only substring confirming data cross-leak
     * @return deterministic {@link PocReceipt}
     * @throws Exception when the HTTP request fails or the host is blocked by {@link DastTargetGuard}
     */
    public static PocReceipt verifyCrossTenantReadBlocked(
            HttpClient client,
            URI targetUri,
            Set<String> allowedHosts,
            String ownerBearerToken,
            String challengerBearerToken,
            String sensitiveCanarySubstring) throws Exception {
        DastTargetGuard.assertAllowedTarget(targetUri, allowedHosts);
        HttpRequest ownerReq = buildGetRequest(targetUri, ownerBearerToken);
        HttpResponse<String> ownerResp = client.send(ownerReq, HttpResponse.BodyHandlers.ofString());

        HttpRequest chalReq = buildGetRequest(targetUri, challengerBearerToken);
        HttpResponse<String> chalResp = client.send(chalReq, HttpResponse.BodyHandlers.ofString());

        String canary = sensitiveCanarySubstring == null ? "" : sensitiveCanarySubstring;
        String chalBody = chalResp.body() == null ? "" : chalResp.body();
        boolean leaked = ownerResp.statusCode() == 200
                && chalResp.statusCode() == 200
                && !canary.isEmpty()
                && chalBody.contains(canary);

        String path = targetUri.getRawPath() == null || targetUri.getRawPath().isBlank() ? "/" : targetUri.getRawPath();
        return new PocReceipt(
                "SHAFT-DAST-BOLA-001",
                "CWE-639",
                "GET",
                path,
                ownerResp.statusCode(),
                chalResp.statusCode(),
                leaked,
                leaked
                        ? "Challenger HTTP 200 contained owner canary ([vault]-redacted)."
                        : "Cross-tenant access properly denied (status=" + chalResp.statusCode() + ").");
    }

    private static HttpRequest buildGetRequest(URI targetUri, String bearerToken) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(targetUri)
                .timeout(REQUEST_TIMEOUT)
                .GET();
        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return builder.build();
    }
}
