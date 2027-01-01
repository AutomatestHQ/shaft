package com.shaft.dashboard.trace;

import org.jspecify.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Ingestion-time secret/PII redactor, Time-Travel StepTrace with JVM resource sparklines,
 * Self-Heal receipt + POM Java diff generator, cohort matrix heatmap, and rerun-plan.json builder.
 */
public final class StepTraceScrubberAndHealAudit {
    private static final Pattern JWT_RE = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b");
    private static final Pattern BEARER_RE = Pattern.compile("(?i)((?:Bearer|Basic)\\s+)[A-Za-z0-9._~+/=-]+");
    private static final Pattern HEADER_SECRET_RE = Pattern.compile(
            "(?i)(Authorization|Cookie|Set-Cookie)(\"?\\s*[:=]\\s*\"?)([^\\r\\n\"'}]+)");
    private static final Pattern KV_SECRET_RE = Pattern.compile(
            "(?i)(apiKey|password|token)(\"?\\s*[:=]\\s*[\"']?)([^\\s\"'&;,}]+)");
    private static final Pattern SAFE_DTEST_SELECTOR = Pattern.compile("^[A-Za-z0-9_.#$*?+-]+$");

    /** Human review state for auto-healed locators. */
    public enum ReviewState {
        PENDING, ACCEPTED, REJECTED
    }

    /** Point-in-time JVM and host resource telemetry for step sparklines. */
    public record ResourceSnapshot(
            long timestampMs,
            double systemLoadAverage,
            long heapUsedBytes,
            long heapMaxBytes,
            int threadCount
    ) {
    }

    /** Scrubbed time-travel trace span capturing visual, DOM/XML, HAR, OculiX, DB, and JVM evidence. */
    public record StepSpan(
            String stepId,
            String beforeScreenshotRef,
            String afterScreenshotRef,
            String boundingBox,
            String domOrXmlHash,
            List<String> harRequests,
            double oculixDiffScore,
            String dbQuerySummary,
            ResourceSnapshot resources
    ) {
    }

    /** Amber {@code SELF_HEAL_RECEIPT} audit record with 1-click copyable Java POM diff patch. */
    public record SelfHealReceipt(
            String receiptId,
            String originalLocator,
            String healedLocator,
            String strategy,
            double confidence,
            String sourceFileHint,
            ReviewState reviewState
    ) {
        /** Returns a copy of this receipt transitioned to {@code nextState}. */
        public SelfHealReceipt withReviewState(ReviewState nextState) {
            return new SelfHealReceipt(receiptId, originalLocator, healedLocator,
                    strategy, confidence, sourceFileHint, nextState);
        }

        /** Formats a unified Java Page Object locator patch diff reflecting current review state. */
        public String toPomJavaDiff() {
            return "--- a/" + sourceFileHint + "\n"
                    + "+++ b/" + sourceFileHint + "\n"
                    + "@@ -1,1 +1,1 @@\n"
                    + "-private static final By TARGET = " + originalLocator + ";\n"
                    + "+private static final By TARGET = " + healedLocator + "; // strategy=" + strategy
                    + " confidence=" + confidence + " state=" + reviewState + "\n";
        }
    }

    /** Single cell input for a {@code testCaseId x envKey} cohort matrix heatmap. */
    public record MatrixEntry(String testCaseId, String envKey, String status) {
    }

    private StepTraceScrubberAndHealAudit() {
    }

    /** Scrubs Authorization, Bearer, Cookie, Set-Cookie, apiKey, password, token, and 3-part JWT values. */
    public static String redactSecrets(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = JWT_RE.matcher(raw).replaceAll("[REDACTED_JWT]");
        s = BEARER_RE.matcher(s).replaceAll("$1[REDACTED]");
        s = HEADER_SECRET_RE.matcher(s).replaceAll("$1$2[REDACTED]");
        s = KV_SECRET_RE.matcher(s).replaceAll("$1$2[REDACTED]");
        return s;
    }

    /** Samples current JVM heap, thread count, and OS load average via JMX MXBeans. */
    public static ResourceSnapshot sampleJvmResources() {
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        return new ResourceSnapshot(
                System.currentTimeMillis(),
                os.getSystemLoadAverage(),
                mem.getHeapMemoryUsage().getUsed(),
                mem.getHeapMemoryUsage().getMax(),
                threads.getThreadCount());
    }

    /** Creates a secret-scrubbed {@link StepSpan} stamped with live JVM resource metrics. */
    public static StepSpan createScrubbedStepSpan(
            String stepId,
            String beforeScreenshotRef,
            String afterScreenshotRef,
            String boundingBox,
            String domOrXmlHash,
            @Nullable List<String> harRequests,
            double oculixDiffScore,
            @Nullable String dbQuerySummary
    ) {
        List<String> scrubbedHar = new ArrayList<>();
        if (harRequests != null) {
            for (String req : harRequests) {
                scrubbedHar.add(redactSecrets(req));
            }
        }
        return new StepSpan(
                stepId,
                beforeScreenshotRef,
                afterScreenshotRef,
                boundingBox,
                domOrXmlHash,
                List.copyOf(scrubbedHar),
                oculixDiffScore,
                redactSecrets(dbQuerySummary),
                sampleJvmResources());
    }

    /** Builds a {@code testCaseId -> envKey -> status} heatmap preserving insertion order. */
    public static Map<String, Map<String, String>> buildCohortMatrix(@Nullable List<MatrixEntry> entries) {
        Map<String, Map<String, String>> matrix = new LinkedHashMap<>();
        if (entries != null) {
            for (MatrixEntry e : entries) {
                matrix.computeIfAbsent(e.testCaseId(), k -> new LinkedHashMap<>())
                        .put(e.envKey(), e.status());
            }
        }
        return matrix;
    }

    /** Generates an {@code ALLURE_TESTPLAN_PATH}-compatible {@code rerun-plan.json} payload. */
    public static String buildAllureRerunPlanJson(@Nullable List<String> failedTestIds) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"version\":\"1.0\",\"tests\":[");
        int emitted = 0;
        if (failedTestIds != null) {
            for (String raw : failedTestIds) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                if (emitted++ > 0) {
                    sb.append(',');
                }
                String id = escapeJson(raw);
                sb.append("{\"id\":\"").append(id).append("\",\"selector\":\"").append(id).append("\"}");
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    /** Generates a shell-safe Maven {@code -Dtest=} command for failed tests, rejecting unsafe metacharacters. */
    public static String buildMavenRerunCommand(@Nullable List<String> failedTestIds) {
        if (failedTestIds == null || failedTestIds.isEmpty()) {
            return "";
        }
        List<String> valid = new ArrayList<>();
        for (String id : failedTestIds) {
            if (id == null || id.isBlank()) {
                continue;
            }
            String trimmed = id.trim();
            if (!SAFE_DTEST_SELECTOR.matcher(trimmed).matches()) {
                throw new IllegalArgumentException("Unsafe Maven -Dtest selector: " + trimmed);
            }
            valid.add(trimmed);
        }
        if (valid.isEmpty()) {
            return "";
        }
        return "mvn test -Dtest=" + String.join(",", valid);
    }

    private static String escapeJson(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
