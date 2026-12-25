package com.shaft.doctor.repair;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Inspects SHAFT Heal 2.0 reports for oracle-lock witness verification ({@code k <= 2}, zero
 * {@code D6} false greens) and {@code HIGH_BLAST_RADIUS_REVIEW} gating before Doctor proposes
 * automatic locator replacements.
 */
public final class HealWitnessDiagnostics {
    private static final int MAX_REPAIR_ATTEMPTS = 2;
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
        if (healReport == null || healReport.isMissingNode() || healReport.isNull()) {
            findings.add("Heal report is missing.");
            return new Summary(false, false, 1, false, "NONE", 0, findings);
        }
        String reason = healReport.path("decision").path("reason").asText("");
        boolean highBlast = reason.contains("HIGH_BLAST_RADIUS_REVIEW");
        int impacted = parseImpactedTests(healReport, reason);
        if (highBlast) {
            findings.add("HIGH_BLAST_RADIUS_REVIEW: shared locator impacts " + impacted
                    + " tests and requires human review before replacement.");
        }
        JsonNode witnessNode = healReport.path("oracleLockWitness");
        boolean witnessOk = true;
        String witnessKind = "NONE";
        int repairAttempts = 0;
        if (witnessNode != null && witnessNode.isObject()) {
            witnessKind = witnessNode.path("kind").asText("DOM").toUpperCase(Locale.ROOT);
            repairAttempts = witnessNode.path("repairAttempts").asInt(0);
            boolean verified = witnessNode.path("verified").asBoolean(false);
            boolean productPassed = witnessNode.path("productAssertionPassed").asBoolean(true);
            if (repairAttempts < 0 || repairAttempts > MAX_REPAIR_ATTEMPTS) {
                witnessOk = false;
                findings.add("Oracle-lock repair attempts (" + repairAttempts + ") exceeded bound k<=2.");
            }
            if (!productPassed) {
                witnessOk = false;
                findings.add("D6 product assertion failed; refusing locator replacement to prevent false green.");
            }
            if (!verified) {
                witnessOk = false;
                findings.add("Post-step " + witnessKind + " state witness was not verified.");
            }
        }
        boolean allowed = !highBlast && witnessOk;
        return new Summary(allowed, highBlast, impacted, witnessOk, witnessKind, repairAttempts, findings);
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
