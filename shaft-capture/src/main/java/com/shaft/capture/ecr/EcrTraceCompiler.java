package com.shaft.capture.ecr;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Byte-deterministic Java 25 JUnit 6 + Page Object compiler for {@code shaft.ecr.trace/v1}.
 */
public final class EcrTraceCompiler {
    private EcrTraceCompiler() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Compiled artifacts.
     *
     * @param testJava JUnit 6 test source
     * @param pageObjectJava page object source
     */
    public record Compiled(String testJava, String pageObjectJava) {
        /**
         * Concatenates the compiled test and page-object sources.
         *
         * @return UTF-8 bytes of both artifacts concatenated with a separator
         */
        public byte[] bytes() {
            return (testJava + "\n--\n" + pageObjectJava).getBytes(StandardCharsets.UTF_8);
        }
    }

    /**
     * Compiles a validated trace. Steps are stably sorted by action then locator.
     *
     * @param trace trajectory
     * @return compiled sources
     */
    public static Compiled compile(EcrTrace trace) {
        Objects.requireNonNull(trace, "trace");
        List<String> errors = trace.validate();
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", errors));
        }
        List<EcrTrace.EcrStep> steps = new ArrayList<>(trace.steps());
        for (EcrTrace.EcrStep step : steps) {
            if (!EcrTrace.ALLOWED_ACTIONS.contains(step.action())) {
                throw new IllegalArgumentException("unsupported action verb: " + step.action());
            }
        }
        steps.sort(Comparator.comparing(EcrTrace.EcrStep::action).thenComparing(EcrTrace.EcrStep::locator));
        return new Compiled(renderTest(trace, steps), renderPage(steps));
    }

    /**
     * Compares two compiles for byte drift.
     *
     * @param previous previously compiled bytes
     * @param current newly compiled bytes
     * @return {@code true} when the two compiles drifted
     */
    public static boolean drifted(byte[] previous, byte[] current) {
        return !java.util.Arrays.equals(previous, current);
    }

    private static String renderTest(EcrTrace trace, List<EcrTrace.EcrStep> steps) {
        StringBuilder src = new StringBuilder();
        src.append("import org.junit.jupiter.api.Test;\n");
        src.append("class GeneratedEcrTest {\n");
        src.append("  @Test void replay() {\n");
        if (!trace.auth().vaultKey().isBlank()) {
            src.append("    loginFromVault(\"").append(escapeJava(trace.auth().vaultKey())).append("\");\n");
        }
        if (!trace.auth().otpVaultKey().isBlank()) {
            src.append("    otpFromVault(\"").append(escapeJava(trace.auth().otpVaultKey())).append("\");\n");
        }
        for (EcrTrace.EcrStep step : steps) {
            src.append("    page.").append(step.action()).append("(")
                    .append("\"").append(escapeJava(step.locator())).append("\");\n");
        }
        src.append("  }\n}\n");
        return src.toString();
    }

    private static String renderPage(List<EcrTrace.EcrStep> steps) {
        Map<String, String> locators = new LinkedHashMap<>();
        for (EcrTrace.EcrStep step : steps) {
            locators.putIfAbsent(step.locator(), step.locator());
        }
        Set<String> usedNames = new LinkedHashSet<>();
        StringBuilder src = new StringBuilder();
        src.append("class GeneratedEcrPage {\n");
        for (String locator : locators.keySet()) {
            String fieldName = uniqueFieldName(locator, usedNames);
            src.append("  static final String ").append(fieldName).append(" = \"")
                    .append(escapeJava(locator)).append("\";\n");
        }
        src.append("}\n");
        return src.toString();
    }

    private static String uniqueFieldName(String locator, Set<String> usedNames) {
        String base = safeName(locator);
        if (usedNames.add(base)) {
            return base;
        }
        int suffix = 2;
        while (!usedNames.add(base + "_" + suffix)) {
            suffix++;
        }
        return base + "_" + suffix;
    }

    static String escapeJava(String rawValue) {
        StringBuilder out = new StringBuilder(rawValue.length());
        for (int i = 0; i < rawValue.length(); i++) {
            char ch = rawValue.charAt(i);
            appendEscapedChar(out, ch);
        }
        return out.toString();
    }

    private static void appendEscapedChar(StringBuilder out, char ch) {
        switch (ch) {
            case '\\' -> out.append("\\\\");
            case '"' -> out.append("\\\"");
            case '\n' -> out.append("\\n");
            case '\r' -> out.append("\\r");
            case '\t' -> out.append("\\t");
            default -> {
                if (needsUnicodeEscape(ch)) {
                    out.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                } else {
                    out.append(ch);
                }
            }
        }
    }

    private static boolean needsUnicodeEscape(char ch) {
        return ch < 0x20
                || ch == 0x7F
                || ch == '\u2028'
                || ch == '\u2029'
                || (ch >= '\u202A' && ch <= '\u202E')
                || (ch >= '\u2066' && ch <= '\u2069');
    }

    private static String safeName(String locator) {
        String cleaned = locator.replaceAll("[^A-Za-z0-9]", "_");
        return "LOC_" + cleaned;
    }
}
