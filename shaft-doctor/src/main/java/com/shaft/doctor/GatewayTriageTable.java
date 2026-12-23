package com.shaft.doctor;

/**
 * Layered HTTP/MCP gateway error classifier for {@code shaft-doctor} triage (#8565).
 */
public final class GatewayTriageTable {
    /** Structured diagnosis with risk class and remediation. */
    public record Diagnosis(String category, String risk, String remediation) {
    }

    private GatewayTriageTable() {
        throw new IllegalStateException("Utility class");
    }

    /** Classifies remote {@code shaft-mcp} HTTP status and diagnostic text into an ordered remediation branch. */
    public static Diagnosis classify(int httpStatus, String detail) {
        String text = detail == null ? "" : detail.toLowerCase(java.util.Locale.ROOT);
        if (text.contains("spki") || text.contains("pin mismatch") || text.contains("tls")) {
            return new Diagnosis("TLS_SPKI_MISMATCH", "HIGH", "Verify server certificate SPKI pin and CA trust store.");
        }
        if (text.contains("jti") || text.contains("replay")) {
            return new Diagnosis("DPOP_JTI_REPLAY", "MEDIUM", "Mint a fresh 128-bit CSPRNG DPoP jti per request.");
        }
        if (text.contains("timeout") || httpStatus == 504 || httpStatus == 408) {
            return new Diagnosis("TOOL_TIMEOUT_120S", "LOW", "Inspect slow downstream tool call against the 120s envelope.");
        }
        return switch (httpStatus) {
            case 401 -> new Diagnosis("AUTH_BEARER_OR_DPOP", "LOW", "Check bearer token expiry and DPoP proof signature/htm/htu.");
            case 403 -> new Diagnosis("POLICY_OR_ALLOWLIST_DENIED", "LOW", "Check remote McpToolsets allowlist; never auto-escalate role.");
            case 429 -> new Diagnosis("RATE_LIMITED", "LOW", "Back off and honor Retry-After quota window.");
            default -> new Diagnosis("GATEWAY_HTTP_" + httpStatus, "LOW", "Inspect server logs and verify endpoint health.");
        };
    }
}
