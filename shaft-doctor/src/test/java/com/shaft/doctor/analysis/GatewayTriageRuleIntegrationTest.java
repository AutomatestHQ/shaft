package com.shaft.doctor.analysis;

import com.shaft.doctor.GatewayTriageTable;
import com.shaft.doctor.model.CauseCategory;
import com.shaft.doctor.model.Diagnosis;
import com.shaft.doctor.model.EvidenceBundle;
import com.shaft.doctor.model.EvidenceCategory;
import com.shaft.doctor.model.EvidenceItem;
import com.shaft.doctor.model.EvidenceProvenance;
import com.shaft.doctor.model.RedactionSummary;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayTriageRuleIntegrationTest {

    @Test
    void deterministicRuleEngineMatchesGatewayTriageSignaturesAndDelegatesClassifier() {
        GatewayTriageTable.Diagnosis dpop = DeterministicRuleEngine.classifyGatewayFailure(401, "DPoP jti replay");
        assertEquals("DPOP_JTI_REPLAY", dpop.category());
        GatewayTriageTable.Diagnosis spki = DeterministicRuleEngine.classifyGatewayFailure(403, "SPKI pin mismatch");
        assertEquals("TLS_SPKI_MISMATCH", spki.category());

        EvidenceItem failing = new EvidenceItem(
                "ev-1",
                EvidenceCategory.ALLURE_RESULT,
                "application/json",
                "allure-results/1-result.json",
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                128L,
                "SHAFT_MCP_INVALID_DPOP: DPoP jti replay rejected by remote gateway",
                false,
                false,
                Map.of("status", "failed", "testName", "gatewayTest"),
                new EvidenceProvenance("allure", "allure-results/1-result.json", "abc123"));
        EvidenceBundle bundle = new EvidenceBundle(
                EvidenceBundle.CURRENT_SCHEMA_VERSION,
                "bundle-gateway-1",
                List.of(failing),
                new RedactionSummary(List.of(), List.of(), 0),
                Map.of());

        Diagnosis diagnosis = new DeterministicRuleEngine().diagnose(bundle, List.of());
        assertEquals(CauseCategory.ENVIRONMENT_CONFIGURATION, diagnosis.primaryCause());
        assertTrue(diagnosis.findings().stream()
                        .anyMatch(f -> f.title().toLowerCase(java.util.Locale.ROOT).contains("gateway")),
                () -> "Expected gateway triage finding: " + diagnosis.findings());
    }
}
