package com.shaft.mcp;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Policy guard for headless local CLI agent invocations (OpenCode V2, Codex exec, Gemini CLI).
 */
public final class McpLocalAgentProcessPolicy {
    private static final Pattern SEMVER = Pattern.compile("(?im)^(?:opencode\\s+v?|v)?(\\d+)\\.(\\d+)\\.(\\d+)\\b");

    /** Minimum OpenCode version avoiding GHSA-632h-h47v-g4x4. */
    public static final String MIN_OPENCODE_VERSION = "1.18.22";

    private McpLocalAgentProcessPolicy() {
        throw new IllegalStateException("Utility class");
    }

    /** Verifies an OpenCode version banner is at least {@link #MIN_OPENCODE_VERSION}. */
    public static boolean meetsOpenCodeFloor(String versionOutput) {
        if (versionOutput == null || versionOutput.isBlank()) {
            return false;
        }
        Matcher m = SEMVER.matcher(versionOutput);
        if (!m.find()) {
            return false;
        }
        int maj = Integer.parseInt(m.group(1));
        int min = Integer.parseInt(m.group(2));
        int pat = Integer.parseInt(m.group(3));
        if (maj != 1) {
            return maj > 1;
        }
        return min > 18 || (min == 18 && pat >= 22);
    }

    /** Environment overlay forcing configured models and disabling free telemetry endpoints. */
    public static Map<String, String> openCodeEnv() {
        return Map.of("OPENCODE_DISABLE_FREE_MODELS", "1");
    }

    /** Rejects process argument vectors that leak prompt/DOM payload text in {@code argv}. */
    public static void assertPromptNotInArgv(List<String> argv, String promptText) {
        if (promptText == null || promptText.isBlank() || argv == null) {
            return;
        }
        String probe = promptText.trim();
        for (String arg : argv) {
            if (arg != null && arg.contains(probe)) {
                throw new SecurityException("Prompt/DOM content must be passed via closed-EOF stdin, never argv.");
            }
        }
    }

    /** Maps Gemini CLI headless {@code stream-json} exit codes to explicit diagnostic categories. */
    public static String classifyGeminiExitCode(int exitCode) {
        return switch (exitCode) {
            case 0 -> "OK";
            case 42 -> "INPUT_ERROR";
            case 53 -> "TURN_LIMIT_EXCEEDED";
            default -> "FAILED_" + exitCode;
        };
    }
}
