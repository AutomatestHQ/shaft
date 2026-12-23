package com.shaft.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local-model edit-format router, {@code n_ctx >= 8192} gate, untrusted import-delta firewall
 * (Aider #5058), and ACP {@code json_schema} preflight (Goose #11296) (#8566).
 */
public final class LocalModelEditPolicy {
    private static final int MIN_NUM_CTX = 8_192;
    private static final int MAX_WHOLE_FILE_LINES = 350;
    private static final Pattern IMPORT_LINE = Pattern.compile("(?m)^\\s*import\\s+(?:static\\s+)?([A-Za-z0-9_.*]+)\\s*;");

    private LocalModelEditPolicy() {
        throw new IllegalStateException("Utility class");
    }

    /** Rejects local Ollama/llama.cpp context windows below {@code 8192}. */
    public static int requireContextWindow(int configuredNumCtx) {
        if (configuredNumCtx < MIN_NUM_CTX) {
            throw new IllegalStateException("Local model context window num_ctx=" + configuredNumCtx
                    + " is below minimum " + MIN_NUM_CTX + " (silent truncation risk).");
        }
        return configuredNumCtx;
    }

    /** Selects {@code "whole"}, {@code "method"}, or {@code "diff"} edit format based on model size and file length. */
    public static String selectEditFormat(int modelBillions, int targetLineCount) {
        if (modelBillions > 0 && modelBillions <= 32) {
            return targetLineCount <= MAX_WHOLE_FILE_LINES ? "whole" : "method";
        }
        return "diff";
    }

    /** Returns newly added Java imports not allowed by {@code allowedPrefixes} (Aider #5058). Static guard only; never replaces sandboxing. */
    public static List<String> unauthorizedNewImports(
            String originalSource, String patchedSource, Set<String> allowedPrefixes) {
        List<String> existing = extractImports(originalSource);
        List<String> patched = extractImports(patchedSource);
        Set<String> deniedExec = Set.of("java.lang.Runtime", "java.lang.ProcessBuilder", "java.lang.reflect", "javax.script");
        Set<String> safeJdk = Set.of("java.util", "java.time", "java.math", "java.nio.charset", "java.util.regex");
        List<String> denied = new ArrayList<>();
        for (String imp : patched) {
            if (existing.contains(imp)) {
                continue;
            }
            if (matchesSegment(imp, deniedExec)) {
                denied.add(imp);
                continue;
            }
            boolean allowed = matchesSegment(imp, safeJdk)
                    || matchesPrefix(imp, "com.shaft.")
                    || (allowedPrefixes != null && matchesSegment(imp, allowedPrefixes));
            if (!allowed) {
                denied.add(imp);
            }
        }
        return List.copyOf(denied);
    }

    private static boolean matchesSegment(String imp, Set<String> prefixes) {
        for (String raw : prefixes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String clean = raw.endsWith(".") ? raw.substring(0, raw.length() - 1) : raw;
            if (imp.equals(clean) || imp.startsWith(clean + ".")) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesPrefix(String imp, String prefixWithDot) {
        return imp.startsWith(prefixWithDot);
    }

    /** Fails fast in 1 turn when an ACP bridge does not advertise {@code json_schema} support (#11296). */
    public static boolean supportsJsonSchema(Set<String> advertisedCapabilities) {
        return advertisedCapabilities != null && advertisedCapabilities.contains("json_schema");
    }

    private static List<String> extractImports(String source) {
        List<String> imports = new ArrayList<>();
        if (source == null || source.isEmpty()) {
            return imports;
        }
        Matcher m = IMPORT_LINE.matcher(source);
        while (m.find()) {
            imports.add(m.group(1));
        }
        return imports;
    }
}
