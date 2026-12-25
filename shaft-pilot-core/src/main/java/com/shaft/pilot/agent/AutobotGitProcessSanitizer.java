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
 * config/upload-pack/ext-diff command injection, and pager/SSH/config env injection
 * ({@code CVE-2026-72718} / {@code CVE-2026-44463}, #8611 / #8613).
 */
public final class AutobotGitProcessSanitizer {
    /** Environment variables always stripped before spawning Autobot / git subprocesses. */
    public static final Set<String> SCRUBBED_ENV_VARS = Set.of(
            "PAGER",
            "GIT_PAGER",
            "GIT_EXTERNAL_DIFF",
            "GIT_SSH_COMMAND",
            "GIT_SSH",
            "GIT_CONFIG",
            "GIT_CONFIG_PARAMETERS",
            "GIT_CONFIG_COUNT",
            "GIT_CONFIG_GLOBAL",
            "GIT_CONFIG_SYSTEM",
            "GIT_CONFIG_NOSYSTEM",
            "GIT_EXEC_PATH",
            "GIT_TEMPLATE_DIR",
            "GIT_EDITOR",
            "GIT_SEQUENCE_EDITOR",
            "GIT_ASKPASS",
            "SSH_ASKPASS",
            "GIT_PROXY_COMMAND",
            "GIT_ALLOW_PROTOCOL");

    private static final Set<String> DIFF_SUBCOMMANDS = Set.of("diff", "show", "log");
    private static final Set<String> UPLOAD_PACK_SHORT_U_SUBCOMMANDS = Set.of("clone", "ls-remote");
    private static final Set<String> GIT_GLOBAL_OPTS_WITH_VALUE = Set.of(
            "-C", "--git-dir", "--work-tree", "--namespace", "--super-prefix", "--list-cmds");
    private static final Set<String> FORBIDDEN_LONG_FLAGS = Set.of(
            "--config-env", "--config", "--exec-path", "--template",
            "--upload-pack", "--receive-pack", "--exec", "--ext-diff");
    private static final List<String> FORBIDDEN_LOWER_PREFIXES = List.of(
            "--config-env=", "--config=", "--exec-path=", "--template=",
            "--upload-pack=", "--receive-pack=", "--exec=", "ext::");

    private AutobotGitProcessSanitizer() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Validates git arguments against RCE flags/protocols and injects
     * {@code -c core.fsmonitor=false -c core.hooksPath=/dev/null} (plus {@code --no-ext-diff}
     * immediately after the first non-option subcommand when it is {@code diff}/{@code show}/{@code log}).
     *
     * @param command raw argv command list
     * @return hardened command list
     * @throws IllegalArgumentException when a forbidden git flag or {@code ext::} transport is supplied
     */
    public static List<String> hardenCommand(List<String> command) {
        if (command == null || command.isEmpty() || !isGitExecutable(command.getFirst())) {
            return command == null ? List.of() : List.copyOf(command);
        }
        int subcommandIndex = findFirstGitSubcommandIndex(command);
        String subcommand = subcommandIndex > 0 ? command.get(subcommandIndex).toLowerCase(Locale.ROOT) : "";
        validateGitArgs(command, subcommand);
        List<String> hardened = new ArrayList<>(command.size() + 6);
        hardened.add(command.getFirst());
        hardened.add("-c");
        hardened.add("core.fsmonitor=false");
        hardened.add("-c");
        hardened.add("core.hooksPath=/dev/null");
        for (int i = 1; i < command.size(); i++) {
            String token = command.get(i);
            hardened.add(token);
            if (i == subcommandIndex && DIFF_SUBCOMMANDS.contains(token.toLowerCase(Locale.ROOT))) {
                hardened.add("--no-ext-diff");
            }
        }
        return List.copyOf(hardened);
    }

    /**
     * Strips dangerous pager/diff/SSH/config override variables case-insensitively from
     * {@code processEnv} and applies any non-dangerous caller overrides on top.
     *
     * @param processEnv mutable {@link ProcessBuilder#environment()} map
     * @param overrides  optional caller environment variables
     */
    public static void sanitizeEnvironment(Map<String, String> processEnv, Map<String, String> overrides) {
        processEnv.keySet().removeIf(AutobotGitProcessSanitizer::isScrubbedKey);
        if (overrides != null) {
            for (Map.Entry<String, String> entry : overrides.entrySet()) {
                if (entry.getKey() != null && !isScrubbedKey(entry.getKey()) && entry.getValue() != null) {
                    processEnv.put(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    /**
     * Returns a sanitized copy of an environment map with all {@link #SCRUBBED_ENV_VARS} and
     * {@code GIT_CONFIG_*} keys removed case-insensitively.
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

    private static void validateGitArgs(List<String> command, String subcommand) {
        boolean forbidShortU = UPLOAD_PACK_SHORT_U_SUBCOMMANDS.contains(subcommand);
        for (int i = 1; i < command.size(); i++) {
            String token = command.get(i);
            if (token == null) {
                throw new IllegalArgumentException("Null git argument is forbidden.");
            }
            if (isForbiddenGitToken(token) || (forbidShortU && isShortUploadPackOption(token))) {
                throw new IllegalArgumentException("Forbidden git RCE argument: " + token);
            }
        }
    }

    private static boolean isShortUploadPackOption(String token) {
        return "-u".equals(token) || (token.startsWith("-u") && !token.startsWith("--"));
    }

    private static boolean isForbiddenGitToken(String token) {
        if ("-c".equals(token) || (token.startsWith("-c") && token.contains("="))) {
            return true;
        }
        String lower = token.toLowerCase(Locale.ROOT);
        if (FORBIDDEN_LONG_FLAGS.contains(lower)) {
            return true;
        }
        for (String prefix : FORBIDDEN_LOWER_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static int findFirstGitSubcommandIndex(List<String> command) {
        for (int i = 1; i < command.size(); i++) {
            String token = command.get(i);
            if ("--".equals(token)) {
                return -1;
            }
            if (GIT_GLOBAL_OPTS_WITH_VALUE.contains(token)) {
                i++;
                continue;
            }
            if (!token.startsWith("-")) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isScrubbedKey(String key) {
        if (key == null) {
            return false;
        }
        String upper = key.trim().toUpperCase(Locale.ROOT);
        return SCRUBBED_ENV_VARS.contains(upper) || upper.startsWith("GIT_CONFIG_");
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
