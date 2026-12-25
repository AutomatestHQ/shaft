package com.shaft.pilot.agent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Hardens local Autobot subprocess execution against malicious git hooks, fsmonitor daemons,
 * external diff helpers, and pager/SSH env injection ({@code CVE-2026-72718} / {@code CVE-2026-44463},
 * #8611 / #8613).
 */
public final class AutobotGitProcessSanitizer {
    /** Environment variables always stripped before spawning Autobot / git subprocesses. */
    public static final Set<String> SCRUBBED_ENV_VARS = Set.of(
            "PAGER", "GIT_PAGER", "GIT_EXTERNAL_DIFF", "GIT_SSH_COMMAND");

    private static final Set<String> DIFF_SUBCOMMANDS = Set.of("diff", "show", "log");

    private AutobotGitProcessSanitizer() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Injects {@code -c core.fsmonitor=false -c core.hooksPath=/dev/null} (and {@code --no-ext-diff}
     * for diff/show/log subcommands) when {@code command} invokes {@code git}.
     *
     * @param command raw argv command list
     * @return hardened command list
     */
    public static List<String> hardenCommand(List<String> command) {
        if (command == null || command.isEmpty() || !isGitExecutable(command.getFirst())) {
            return command == null ? List.of() : List.copyOf(command);
        }
        List<String> hardened = new ArrayList<>(command.size() + 6);
        hardened.add(command.getFirst());
        hardened.add("-c");
        hardened.add("core.fsmonitor=false");
        hardened.add("-c");
        hardened.add("core.hooksPath=/dev/null");
        boolean insertedNoExtDiff = false;
        for (int i = 1; i < command.size(); i++) {
            String token = command.get(i);
            hardened.add(token);
            if (!insertedNoExtDiff && DIFF_SUBCOMMANDS.contains(token.toLowerCase(Locale.ROOT))) {
                hardened.add("--no-ext-diff");
                insertedNoExtDiff = true;
            }
        }
        return List.copyOf(hardened);
    }

    /**
     * Strips dangerous pager/diff/SSH override variables from {@code processEnv} and applies
     * any non-dangerous caller overrides on top.
     *
     * @param processEnv mutable {@link ProcessBuilder#environment()} map
     * @param overrides  optional caller environment variables
     */
    public static void sanitizeEnvironment(Map<String, String> processEnv, Map<String, String> overrides) {
        for (String banned : SCRUBBED_ENV_VARS) {
            processEnv.remove(banned);
        }
        if (overrides != null) {
            for (Map.Entry<String, String> entry : overrides.entrySet()) {
                if (entry.getKey() != null && !isScrubbedKey(entry.getKey()) && entry.getValue() != null) {
                    processEnv.put(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    /**
     * Returns a sanitized copy of an environment map with all {@link #SCRUBBED_ENV_VARS} removed.
     *
     * @param source input environment map
     * @return scrubbed copy
     */
    public static Map<String, String> scrubbedCopy(Map<String, String> source) {
        Map<String, String> copy = new LinkedHashMap<>();
        if (source != null) {
            for (Map.Entry<String, String> entry : source.entrySet()) {
                if (entry.getKey() != null && !isScrubbedKey(entry.getKey()) && entry.getValue() != null) {
                    copy.put(entry.getKey(), entry.getValue());
                }
            }
        }
        return Map.copyOf(copy);
    }

    private static boolean isScrubbedKey(String key) {
        return SCRUBBED_ENV_VARS.contains(key.trim().toUpperCase(Locale.ROOT));
    }

    private static boolean isGitExecutable(String firstArg) {
        if (firstArg == null || firstArg.isBlank()) {
            return false;
        }
        Path fileName = Path.of(firstArg).getFileName();
        String base = (fileName == null ? firstArg : fileName.toString()).toLowerCase(Locale.ROOT);
        return "git".equals(base) || "git.exe".equals(base);
    }
}
