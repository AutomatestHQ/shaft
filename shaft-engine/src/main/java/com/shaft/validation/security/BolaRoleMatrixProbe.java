package com.shaft.validation.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;

/**
 * PoC-verified BOLA / IDOR cross-tenant authorization replay probe (inspired defensively by
 * Onlook {@code CVE-2026-65013}, #8611 / #8613). Fails closed on non-allowlisted hosts, requires
 * {@link HttpClient.Redirect#NEVER}, and never logs or echoes raw bearer tokens.
 */
public final class BolaRoleMatrixProbe {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private BolaRoleMatrixProbe() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Replays a GET request against {@code targetUri} as the owner token and then as a challenger
     * (or unauthenticated when {@code challengerBearerToken} is blank) and flags a confirmed BOLA
     * vulnerability when both return HTTP 2xx and the challenger response contains the owner canary.
     *
     * @param client                   JDK {@link HttpClient} with {@link HttpClient.Redirect#NEVER}
     * @param targetUri                endpoint URI (must be loopback or in {@code allowedHosts})
     * @param allowedHosts             explicit target host allowlist
     * @param ownerBearerToken         authorized owner token (never echoed)
     * @param challengerBearerToken    unauthorized challenger token, or blank for unauthenticated replay
     * @param sensitiveCanarySubstring non-empty owner-only substring confirming data cross-leak
     * @return deterministic {@link PocReceipt}
     * @throws Exception when the HTTP request fails or the target/client is blocked by {@link DastTargetGuard}
     */
    public static PocReceipt verifyCrossTenantReadBlocked(
            HttpClient client,
            URI targetUri,
            Set<String> allowedHosts,
            String ownerBearerToken,
            String challengerBearerToken,
            String sensitiveCanarySubstring) throws Exception {
        DastTargetGuard.assertSafeClient(client);
        DastTargetGuard.assertAllowedTarget(targetUri, allowedHosts);
        HttpResponse<String> ownerResp = client.send(
                buildGetRequest(targetUri, ownerBearerToken), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> chalResp = client.send(
                buildGetRequest(targetUri, challengerBearerToken), HttpResponse.BodyHandlers.ofString());

        int ownerCode = ownerResp.statusCode();
        int chalCode = chalResp.statusCode();
        boolean ownerOk = isSuccess2xx(ownerCode);
        String canary = sensitiveCanarySubstring == null ? "" : sensitiveCanarySubstring;
        String chalBody = chalResp.body() == null ? "" : chalResp.body();
        boolean leaked = ownerOk && isSuccess2xx(chalCode) && !canary.isEmpty() && chalBody.contains(canary);

        String path = targetUri.getRawPath() == null || targetUri.getRawPath().isBlank() ? "/" : targetUri.getRawPath();
        return new PocReceipt(
                "SHAFT-DAST-BOLA-001", "CWE-639", "GET", path, ownerCode, chalCode, leaked,
                evidenceSummary(ownerOk, ownerCode, chalCode, leaked));
    }

    private static boolean isSuccess2xx(int status) {
        return status >= 200 && status < 300;
    }

    private static String evidenceSummary(boolean ownerOk, int ownerCode, int chalCode, boolean leaked) {
        if (!ownerOk) {
            return "owner_baseline_not_2xx: baseline probe failed with status=" + ownerCode + " (inconclusive).";
        }
        return leaked
                ? "Challenger HTTP " + chalCode + " contained owner canary ([vault]-redacted)."
                : "Cross-tenant access properly denied (status=" + chalCode + ").";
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
