package com.shaft.doctor.repair;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Inspects SHAFT Heal 2.0 reports for oracle-lock witness verification ({@code k <= 2}, zero
 * {@code D6} false greens) and {@code HIGH_BLAST_RADIUS_REVIEW} gating before Doctor proposes
 * automatic locator replacements.
 */
public final class HealWitnessDiagnostics {
    private static final int MAX_REPAIR_ATTEMPTS = 2;
    private static final Set<String> ALLOWED_WITNESS_KINDS = Set.of("DOM", "OCULIX", "OS_PREDICATE");
    private static final Pattern IMPACTED_TESTS = Pattern.compile("impactedTests=(\\d++)");

    private HealWitnessDiagnostics() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Diagnostic summary extracted from a SHAFT Heal 2.0 report.
     *
     * @param proposalAllowed whether automatic locator replacement is permitted
     * @param highBlastRadiusReview whether high fan-in requires manual review
     * @param impactedTestCount parsed reverse-caller fan-in count (minimum 1)
     * @param witnessVerified whether the optional {@code oracleLockWitness} verified cleanly
     * @param witnessKind witness source kind ({@code DOM}, {@code OCULIX}, {@code OS_PREDICATE}, or {@code NONE})
     * @param repairAttempts bounded repair attempts recorded
     * @param findings deterministic diagnostic findings explaining any rejection or review gate
     */
    public record Summary(
            boolean proposalAllowed,
            boolean highBlastRadiusReview,
            int impactedTestCount,
            boolean witnessVerified,
            String witnessKind,
            int repairAttempts,
            List<String> findings) {
        /**
         * Normalizes findings into an immutable copy.
         */
        public Summary {
            witnessKind = witnessKind == null || witnessKind.isBlank() ? "NONE" : witnessKind;
            findings = findings == null ? List.of() : List.copyOf(findings);
        }
    }

    /**
     * Evaluates oracle-lock witness and blast-radius gates on a SHAFT Heal report.
     *
     * @param healReport parsed SHAFT Heal 2.0 JSON report
     * @return deterministic triage summary
     */
    public static Summary inspect(JsonNode healReport) {
        List<String> findings = new ArrayList<>();
        if (healReport == null || healReport.isMissingNode() || healReport.isNull() || !healReport.isObject()) {
            findings.add("Heal report is missing or not a JSON object.");
            return new Summary(false, false, 1, false, "NONE", 0, findings);
        }
        String reason = healReport.path("decision").path("reason").asText("");
        boolean highBlast = reason.contains("HIGH_BLAST_RADIUS_REVIEW");
        int impacted = parseImpactedTests(healReport, reason);
        if (highBlast) {
            findings.add("HIGH_BLAST_RADIUS_REVIEW: shared locator impacts " + impacted
                    + " tests and requires human review before replacement.");
        }
        WitnessCheck witness = inspectWitness(healReport.path("oracleLockWitness"), findings);
        boolean allowed = !highBlast && witness.ok();
        return new Summary(allowed, highBlast, impacted, witness.ok(), witness.kind(), witness.repairAttempts(), findings);
    }

    /**
     * Fails closed when a heal report violates oracle-lock witness or high-blast-radius rules.
     *
     * @param healReport parsed SHAFT Heal 2.0 JSON report
     */
    public static void requireProposalSafe(JsonNode healReport) {
        Summary summary = inspect(healReport);
        if (!summary.proposalAllowed()) {
            throw new IllegalArgumentException(String.join(" ", summary.findings()));
        }
    }

    private record WitnessCheck(boolean ok, String kind, int repairAttempts) {
    }

    private static WitnessCheck inspectWitness(JsonNode witnessNode, List<String> findings) {
        if (witnessNode == null || witnessNode.isMissingNode() || witnessNode.isNull()) {
            return new WitnessCheck(true, "NONE", 0);
        }
        if (!witnessNode.isObject()) {
            findings.add("Malformed oracleLockWitness: expected JSON object.");
            return new WitnessCheck(false, "INVALID", 0);
        }
        String kind = parseWitnessKind(witnessNode.path("kind"), findings);
        int repairAttempts = parseRepairAttempts(witnessNode.path("repairAttempts"), findings);
        boolean flagsOk = validateWitnessFlags(witnessNode, kind, findings);
        boolean ok = !"INVALID".equals(kind) && repairAttempts >= 0 && repairAttempts <= MAX_REPAIR_ATTEMPTS && flagsOk;
        return new WitnessCheck(ok, kind, Math.max(0, repairAttempts));
    }

    private static String parseWitnessKind(JsonNode kindNode, List<String> findings) {
        String kind = kindNode.asText("").trim().toUpperCase(Locale.ROOT);
        if (ALLOWED_WITNESS_KINDS.contains(kind)) {
            return kind;
        }
        findings.add("Unsupported oracle-lock witness kind: " + (kind.isEmpty() ? "<missing>" : kind));
        return "INVALID";
    }

    private static boolean validateWitnessFlags(JsonNode witnessNode, String kind, List<String> findings) {
        boolean ok = true;
        JsonNode productNode = witnessNode.path("productAssertionPassed");
        if (!productNode.isBoolean() || !productNode.booleanValue()) {
            ok = false;
            findings.add("D6 product assertion did not explicitly pass; refusing locator replacement to prevent false green.");
        }
        JsonNode verifiedNode = witnessNode.path("verified");
        if (!verifiedNode.isBoolean() || !verifiedNode.booleanValue()) {
            ok = false;
            findings.add("Post-step " + kind + " state witness was not verified.");
        }
        return ok;
    }

    private static int parseRepairAttempts(JsonNode attemptsNode, List<String> findings) {
        if (attemptsNode == null || attemptsNode.isMissingNode() || attemptsNode.isNull()) {
            return 0;
        }
        if (!attemptsNode.isIntegralNumber() || !attemptsNode.canConvertToInt()) {
            findings.add("Oracle-lock repairAttempts must be an integer within 0..2.");
            return -1;
        }
        int attempts = attemptsNode.asInt();
        if (attempts < 0 || attempts > MAX_REPAIR_ATTEMPTS) {
            findings.add("Oracle-lock repair attempts (" + attempts + ") exceeded bound k<=2.");
        }
        return attempts;
    }

    private static int parseImpactedTests(JsonNode healReport, String reason) {
        int explicit = healReport.path("blastRadius").path("impactedTestCount").asInt(0);
        if (explicit > 0) {
            return explicit;
        }
        Matcher matcher = IMPACTED_TESTS.matcher(reason);
        if (matcher.find()) {
            try {
                return Math.max(1, Integer.parseInt(matcher.group(1)));
            } catch (NumberFormatException ignored) {
                return 1;
            }
        }
        return 1;
    }
}
