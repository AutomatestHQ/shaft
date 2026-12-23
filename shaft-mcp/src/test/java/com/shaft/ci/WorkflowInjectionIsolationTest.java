package com.shaft.ci;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guard against untrusted GitHub event metadata interpolated directly into {@code run:} shell
 * blocks (GHSA-9ppg-jx86-fqw7, CVE-2025-58371) (#8574).
 */
class WorkflowInjectionIsolationTest {
    private static final Pattern UNTRUSTED_EXPR = Pattern.compile(
            "\\$\\{\\{\\s*github\\.event\\.(?:issue\\.(?:title|body)|pull_request\\.(?:title|body|head\\.ref)|comment\\.body)");

    @Test
    void workflowsDoNotInterpolateUntrustedEventMetadataInRunBlocks() throws IOException {
        Path workflows = Path.of("..", ".github", "workflows");
        if (!Files.isDirectory(workflows)) {
            workflows = Path.of(".github", "workflows");
        }
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.list(workflows)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".yml")).sorted().toList()) {
                scanWorkflow(file, violations);
            }
        }
        assertTrue(violations.isEmpty(), "Untrusted run: interpolation(s): " + violations);
    }

    private static void scanWorkflow(Path file, List<String> violations) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        boolean inRun = false;
        int runIndent = -1;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            int indent = line.length() - line.stripLeading().length();
            if (trimmed.startsWith("run:") || trimmed.startsWith("- run:")) {
                inRun = true;
                runIndent = indent;
                checkLine(file, i + 1, line, violations);
                continue;
            }
            if (inRun) {
                if (!trimmed.isEmpty() && indent <= runIndent && !trimmed.startsWith("#")) {
                    inRun = false;
                } else {
                    checkLine(file, i + 1, line, violations);
                }
            }
        }
    }

    private static void checkLine(Path file, int lineNo, String line, List<String> violations) {
        if (UNTRUSTED_EXPR.matcher(line).find()) {
            violations.add(file.getFileName() + ":" + lineNo);
        }
    }
}
