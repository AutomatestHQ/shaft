package com.shaft.commandline.dashboard;

import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JDK zero-browser {@code events.ndjson} analyzer for AI coding agents.
 * Supports {@code summary}, {@code failures}, {@code heals}, {@code diff}, and {@code gate} modes
 * in compact Markdown or JSON.
 */
public final class AgentDashboardInspector {
    private static final Pattern EVENT_TYPE_RE = Pattern.compile("\"eventType\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern STATUS_RE = Pattern.compile("\"status\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern TEST_ID_RE = Pattern.compile("\"testId\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** Structured inspection output with compact Markdown and machine-readable JSON representations. */
    public record InspectionReport(
            String mode,
            int totalEvents,
            int passed,
            int failed,
            int heals,
            List<String> failedTests,
            String markdown,
            String json
    ) {
        /** Returns {@code true} when at least one test executed and zero tests failed. */
        public boolean gatePassed() {
            return failed == 0 && (passed + failed) > 0;
        }
    }

    private AgentDashboardInspector() {
    }

    /** Streams {@code eventsNdjson} line-by-line and evaluates the requested agent inspection mode. */
    public static InspectionReport inspectFile(Path eventsNdjson, @Nullable String mode) throws IOException {
        Accumulator acc = new Accumulator();
        try (BufferedReader reader = Files.newBufferedReader(eventsNdjson, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                acc.accept(line);
            }
        }
        return acc.finish(mode);
    }

    /** Analyzes NDJSON lines in memory and renders compact Markdown + JSON for {@code mode}. */
    public static InspectionReport inspectLines(@Nullable List<String> ndjsonLines, @Nullable String mode) {
        Accumulator acc = new Accumulator();
        if (ndjsonLines != null) {
            for (String line : ndjsonLines) {
                acc.accept(line);
            }
        }
        return acc.finish(mode);
    }

    private static final class Accumulator {
        int total;
        int passed;
        int failed;
        int heals;
        final List<String> failedTests = new ArrayList<>();

        void accept(@Nullable String line) {
            if (line == null || line.isBlank()) {
                return;
            }
            total++;
            String type = extract(EVENT_TYPE_RE, line);
            String status = extract(STATUS_RE, line).toUpperCase(Locale.ROOT);
            String testId = extract(TEST_ID_RE, line);
            if ("PASSED".equals(status) && type.startsWith("TEST")) {
                passed++;
            } else if ("FAILED".equals(status) && type.startsWith("TEST")) {
                failed++;
                if (!testId.isEmpty()) {
                    failedTests.add(testId);
                }
            }
            if (type.contains("HEAL")) {
                heals++;
            }
        }

        InspectionReport finish(@Nullable String mode) {
            String normMode = (mode == null || mode.isBlank()) ? "summary" : mode.trim().toLowerCase(Locale.ROOT);
            String gateStatus = failed == 0 && (passed + failed) > 0 ? "PASS" : "FAIL";
            String md = switch (normMode) {
                case "failures" -> "### Failures (" + failed + ")\n"
                        + (failedTests.isEmpty() ? "- none\n" : "- " + String.join("\n- ", failedTests) + "\n");
                case "heals" -> "### Self-Heals\n- count: " + heals + "\n";
                case "diff" -> "### Run Diff\n- events: " + total + ", failed: " + failed + "\n";
                case "gate" -> "### Gate: " + gateStatus + "\n- passed: " + passed + ", failed: " + failed + "\n";
                default -> "### Summary\n- events: " + total + "\n- passed: " + passed
                        + "\n- failed: " + failed + "\n- heals: " + heals + "\n";
            };
            StringBuilder failedJson = new StringBuilder("[");
            for (int i = 0; i < failedTests.size(); i++) {
                if (i > 0) {
                    failedJson.append(',');
                }
                failedJson.append('"').append(escapeJson(failedTests.get(i))).append('"');
            }
            failedJson.append(']');
            String json = "{\"mode\":\"" + escapeJson(normMode)
                    + "\",\"totalEvents\":" + total
                    + ",\"passed\":" + passed
                    + ",\"failed\":" + failed
                    + ",\"heals\":" + heals
                    + ",\"failedTests\":" + failedJson
                    + ",\"gate\":\"" + gateStatus + "\"}";
            return new InspectionReport(normMode, total, passed, failed, heals, List.copyOf(failedTests), md, json);
        }
    }

    private static String extract(Pattern p, String line) {
        Matcher m = p.matcher(line);
        return m.find() ? unescapeJsonString(m.group(1)) : "";
    }

    private static String unescapeJsonString(String raw) {
        if (raw.indexOf('\\') < 0) {
            return raw;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                switch (next) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    default -> sb.append(next);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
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
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
