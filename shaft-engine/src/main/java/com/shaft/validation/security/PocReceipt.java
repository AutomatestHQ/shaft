package com.shaft.validation.security;

/**
 * Deterministic PoC-verified security finding receipt with {@code [vault]}-redacted evidence
 * (Strix clean-room pattern, #8611 / #8613).
 *
 * @param ruleId              stable SHAFT DAST rule identifier
 * @param cweId               CWE identifier (e.g. {@code CWE-639})
 * @param method              HTTP method used for the PoC
 * @param endpoint            endpoint path probed
 * @param ownerStatus         baseline status code (or primary response status)
 * @param challengerStatus    replay status code (or {@code 0} when single-request probe)
 * @param confirmedVulnerable true only when PoC evidence deterministically verified the flaw
 * @param redactedEvidence    credential-free evidence summary
 */
public record PocReceipt(
        String ruleId,
        String cweId,
        String method,
        String endpoint,
        int ownerStatus,
        int challengerStatus,
        boolean confirmedVulnerable,
        String redactedEvidence) {
}
