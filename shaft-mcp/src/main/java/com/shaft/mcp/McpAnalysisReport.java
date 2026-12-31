package com.shaft.mcp;

import com.shaft.doctor.model.CauseCategory;
import com.shaft.doctor.model.Confidence;
import com.shaft.doctor.model.Diagnosis;

import java.util.List;

/**
 * Local-stdio MCP report for failed Allure analysis and remediation snippets.
 *
 * @param schemaVersion report schema version
 * @param status report status
 * @param bundleId evidence bundle identifier
 * @param primaryCause deterministic primary cause
 * @param confidence deterministic confidence
 * @param summary concise deterministic summary
 * @param diagnosis full deterministic diagnosis
 * @param actions recorded remediation actions
 * @param codeBlocks copy-paste code blocks
 * @param providerFallback optional AI fallback status
 * @param bundlePath written evidence bundle path
 * @param jsonReportPath written JSON report path
 * @param markdownReportPath written Markdown report path
 * @param warnings safe warnings
 */
public record McpAnalysisReport(
        String schemaVersion,
        Status status,
        String bundleId,
        CauseCategory primaryCause,
        Confidence confidence,
        String summary,
        Diagnosis diagnosis,
        List<McpActionRecord> actions,
        List<McpCodeBlock> codeBlocks,
        McpProviderFallback providerFallback,
        String bundlePath,
        String jsonReportPath,
        String markdownReportPath,
        List<String> warnings) {
    /**
     * Current report schema version.
     */
    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    /**
     * Report status.
     */
    public enum Status {
        DETERMINISTIC,
        WITH_PROVIDER_ADVISORY
    }

    /**
     * Creates an immutable analysis report.
     */
    public McpAnalysisReport {
        schemaVersion = trimOrDefault(schemaVersion, CURRENT_SCHEMA_VERSION);
        status = orDefault(status, Status.DETERMINISTIC);
        bundleId = trimOrEmpty(bundleId);
        primaryCause = orDefault(primaryCause, CauseCategory.UNKNOWN);
        confidence = orDefault(confidence, Confidence.UNKNOWN);
        summary = trimOrEmpty(summary);
        actions = List.copyOf(java.util.Objects.requireNonNullElse(actions, List.of()));
        codeBlocks = List.copyOf(java.util.Objects.requireNonNullElse(codeBlocks, List.of()));
        providerFallback = orDefault(providerFallback, McpProviderFallback.disabled());
        bundlePath = trimOrEmpty(bundlePath);
        jsonReportPath = trimOrEmpty(jsonReportPath);
        markdownReportPath = trimOrEmpty(markdownReportPath);
        warnings = List.copyOf(java.util.Objects.requireNonNullElse(warnings, List.of()));
    }

    private static String trimOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String trimOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static <T> T orDefault(T value, T fallback) {
        return value == null ? fallback : value;
    }
}
