package com.shaft.validation.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Pure-JDK SARIF 2.1.0 security findings exporter with mandatory {@code [vault]} secret masking
 * (#8611 / #8613). Only emits confirmed PoC-verified findings unless {@code includePassed} is set.
 */
public final class Sarif210Exporter {
    private static final String SARIF_SCHEMA =
            "https://json.schemastore.org/sarif-2.1.0.json";
    private static final Pattern BEARER_RE = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+");
    private static final Pattern SECRET_KV_RE = Pattern.compile(
            "(?i)(\"?(?:password|passwd|token|secret|api[-_]?key|authorization)\"?\\s*[=:]\\s*)(?:\"[^\"]*\"|'[^']*'|[^\\s,;}\"]+)");

    private Sarif210Exporter() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Masks bearer tokens and credential assignments (both plain and JSON-quoted) using {@code [vault]}.
     *
     * @param raw input text
     * @return credential-free text
     */
    public static String redactSecrets(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String pass1 = BEARER_RE.matcher(raw).replaceAll("$1[vault]");
        return SECRET_KV_RE.matcher(pass1).replaceAll("$1[vault]");
    }

    /**
     * Renders confirmed PoC receipts as a valid SARIF 2.1.0 JSON document with {@code [vault]} masking.
     *
     * @param receipts PoC verification receipts
     * @return SARIF 2.1.0 JSON string
     */
    public static String toSarifJson(List<PocReceipt> receipts) {
        List<PocReceipt> confirmed = receipts == null
                ? List.of()
                : receipts.stream().filter(PocReceipt::confirmedVulnerable).toList();
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"$schema\": \"").append(SARIF_SCHEMA).append("\",\n");
        sb.append("  \"version\": \"2.1.0\",\n");
        sb.append("  \"runs\": [\n");
        sb.append("    {\n");
        sb.append("      \"tool\": {\n");
        sb.append("        \"driver\": {\n");
        sb.append("          \"name\": \"SHAFT-DAST\",\n");
        sb.append("          \"informationUri\": \"https://shafthq.github.io/\"\n");
        sb.append("        }\n");
        sb.append("      },\n");
        sb.append("      \"results\": [");
        appendResults(sb, confirmed);
        sb.append("]\n");
        sb.append("    }\n");
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Writes SARIF 2.1.0 findings to {@code outputFile} after rejecting symlink targets.
     *
     * @param receipts   PoC receipts
     * @param outputFile destination path (e.g., {@code target/shaft-reports/security-findings.sarif})
     * @return normalized destination path
     * @throws IOException when writing fails or the target is a symlink
     */
    public static Path writeSarif(List<PocReceipt> receipts, Path outputFile) throws IOException {
        Path normalized = outputFile.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(normalized)) {
            throw new IOException("Refusing to overwrite symlink SARIF target: " + normalized);
        }
        Path parent = normalized.getParent();
        if (parent != null) {
            if (Files.isSymbolicLink(parent)) {
                throw new IOException("Refusing symlink parent directory: " + parent);
            }
            if (!Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(parent);
            }
        }
        Files.writeString(normalized, toSarifJson(receipts), StandardCharsets.UTF_8);
        return normalized;
    }

    private static void appendResults(StringBuilder sb, List<PocReceipt> confirmed) {
        for (int i = 0; i < confirmed.size(); i++) {
            PocReceipt r = confirmed.get(i);
            if (i > 0) {
                sb.append(',');
            }
            String message = redactSecrets(r.redactedEvidence());
            String endpoint = redactSecrets(r.endpoint());
            sb.append("\n        {\n");
            sb.append("          \"ruleId\": \"").append(escapeJson(r.ruleId())).append("\",\n");
            sb.append("          \"level\": \"error\",\n");
            sb.append("          \"message\": {\"text\": \"").append(escapeJson(message)).append("\"},\n");
            sb.append("          \"properties\": {\"cwe\": \"").append(escapeJson(r.cweId()))
                    .append("\", \"method\": \"").append(escapeJson(r.method()))
                    .append("\", \"ownerStatus\": ").append(r.ownerStatus())
                    .append(", \"challengerStatus\": ").append(r.challengerStatus()).append("},\n");
            sb.append("          \"locations\": [{\"physicalLocation\": {\"artifactLocation\": {\"uri\": \"")
                    .append(escapeJson(endpoint)).append("\"}}}]\n");
            sb.append("        }");
        }
        if (!confirmed.isEmpty()) {
            sb.append("\n      ");
        }
    }

    private static String escapeJson(String raw) {
        return raw == null ? "" : raw.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r");
    }
}
