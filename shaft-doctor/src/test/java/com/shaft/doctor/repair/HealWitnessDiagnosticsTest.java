package com.shaft.doctor.repair;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealWitnessDiagnosticsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void acceptsCleanRecoveredReportAndVerifiedOracleLockWitness() {
        JsonNode clean = JSON.readTree("""
                {
                  "schemaVersion": "2.0",
                  "decision": {"status": "RECOVERED", "reason": "unique candidate"},
                  "oracleLockWitness": {"kind": "oculix", "verified": true, "productAssertionPassed": true, "repairAttempts": 1},
                  "blastRadius": {"impactedTestCount": 3}
                }
                """);
        HealWitnessDiagnostics.Summary summary = HealWitnessDiagnostics.inspect(clean);
        assertTrue(summary.proposalAllowed());
        assertFalse(summary.highBlastRadiusReview());
        assertEquals(3, summary.impactedTestCount());
        assertEquals("OCULIX", summary.witnessKind());
        assertEquals(1, summary.repairAttempts());
        assertTrue(summary.findings().isEmpty());
        HealWitnessDiagnostics.requireProposalSafe(clean);
    }

    @Test
    void blocksHighBlastRadiusD6ProductBugUnverifiedWitnessAndRetryOverflow() {
        JsonNode highBlast = JSON.readTree("""
                {
                  "decision": {"status": "BELOW_THRESHOLD", "reason": "HIGH_BLAST_RADIUS_REVIEW (impactedTests=14): shared locator"}
                }
                """);
        HealWitnessDiagnostics.Summary blastSummary = HealWitnessDiagnostics.inspect(highBlast);
        assertFalse(blastSummary.proposalAllowed());
        assertTrue(blastSummary.highBlastRadiusReview());
        assertEquals(14, blastSummary.impactedTestCount());
        assertThrows(IllegalArgumentException.class, () -> HealWitnessDiagnostics.requireProposalSafe(highBlast));

        JsonNode d6Bug = JSON.readTree("""
                {
                  "decision": {"status": "RECOVERED", "reason": "ok"},
                  "oracleLockWitness": {"kind": "DOM", "verified": false, "productAssertionPassed": false, "repairAttempts": 3}
                }
                """);
        HealWitnessDiagnostics.Summary d6Summary = HealWitnessDiagnostics.inspect(d6Bug);
        assertFalse(d6Summary.proposalAllowed());
        assertFalse(d6Summary.witnessVerified());
        assertEquals(3, d6Summary.findings().size());
        assertThrows(IllegalArgumentException.class, () -> HealWitnessDiagnostics.requireProposalSafe(d6Bug));

        HealWitnessDiagnostics.Summary missing = HealWitnessDiagnostics.inspect(null);
        assertFalse(missing.proposalAllowed());
        assertEquals("NONE", missing.witnessKind());

        JsonNode arrayRoot = JSON.readTree("[]");
        assertFalse(HealWitnessDiagnostics.inspect(arrayRoot).proposalAllowed());
        assertThrows(IllegalArgumentException.class, () -> HealWitnessDiagnostics.requireProposalSafe(arrayRoot));

        JsonNode malformedWitness = JSON.readTree("""
                {"decision": {"status": "RECOVERED"}, "oracleLockWitness": "not-an-object"}
                """);
        assertFalse(HealWitnessDiagnostics.inspect(malformedWitness).proposalAllowed());

        JsonNode omittedProductFlag = JSON.readTree("""
                {"decision": {"status": "RECOVERED"}, "oracleLockWitness": {"kind": "INVALID", "verified": true, "repairAttempts": "bad"}}
                """);
        HealWitnessDiagnostics.Summary omittedSummary = HealWitnessDiagnostics.inspect(omittedProductFlag);
        assertFalse(omittedSummary.proposalAllowed());
        assertTrue(omittedSummary.findings().size() >= 3);
    }
}
