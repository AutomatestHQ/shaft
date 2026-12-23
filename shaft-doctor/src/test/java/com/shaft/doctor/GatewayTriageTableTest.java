package com.shaft.doctor;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GatewayTriageTableTest {
    @Test
    void classifiesLayeredGatewayErrors() {
        assertEquals("TLS_SPKI_MISMATCH", GatewayTriageTable.classify(403, "SPKI pin mismatch").category());
        assertEquals("DPOP_JTI_REPLAY", GatewayTriageTable.classify(401, "DPoP jti replay").category());
        assertEquals("TOOL_TIMEOUT_120S", GatewayTriageTable.classify(504, "gateway timeout").category());
        assertEquals("AUTH_BEARER_OR_DPOP", GatewayTriageTable.classify(401, "expired").category());
        assertEquals("POLICY_OR_ALLOWLIST_DENIED", GatewayTriageTable.classify(403, "denied").category());
        assertEquals("RATE_LIMITED", GatewayTriageTable.classify(429, "quota").category());
    }
}
