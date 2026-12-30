package com.shaft.pilot.agent;

import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Routes SHAFT Autobot requests to local agent CLIs.
 */
public final class LocalAgentService {
    /**
     * @deprecated Agent mode can run without source mutation approval; custom Agent commands still require it.
     */
    @Deprecated(since = "2026.6", forRemoval = false)
    public static final String AGENT_MODE_APPROVAL_WARNING =
            "Agent mode can run without source-mutation approval; custom Agent commands still require it.";
    private static final String CUSTOM_AGENT_APPROVAL_WARNING =
            "Custom Agent commands require source-mutation approval because SHAFT cannot enforce read-only execution.";
    private static final List<String> COPILOT_READ_ONLY =
            List.of("copilot", "--silent", "--deny-tool=write", "--deny-tool=shell");
    private static final Map<String, String> OPENCODE_ENV =
            Map.of("OPENCODE_DISABLE_FREE_MODELS", "1");
    private static final Pattern UNSUPPORTED_OPTION_PATTERN = Pattern.compile(
            "(?i)(invalid command format|unknown option|unknown flag|unrecognized flag|unrecognized option|"
                    + "unexpected argument|invalid option|unknown command|flag provided but not defined|"
                    + "is not a recognized|unknown argument)");
    private static final int MAX_DIAGNOSTIC_SNIPPET_LENGTH = 160;

    private final Predicate<String> commandAvailable;
    private final LocalAgentProcessRunner runner;

    /**
     * Creates a service backed by the local JDK process runner.
     */
    public LocalAgentService() {
        this(LocalAgentService::isCommandAvailable, new JdkLocalAgentProcessRunner());
    }

    /**
     * Creates a service with injectable command discovery and process execution.
     *
     * @param commandAvailable executable availability check
     * @param runner process runner
     */
    public LocalAgentService(Predicate<String> commandAvailable, LocalAgentProcessRunner runner) {
        this.commandAvailable = Objects.requireNonNull(commandAvailable, "commandAvailable");
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    /**
     * Executes a local agent request.
     *
     * @param request request
     * @return safe response
     */
    public LocalAgentResponse execute(LocalAgentRequest request) {
        Objects.requireNonNull(request, "request");
        boolean customCommand = !request.command().isEmpty();
        if (customCommand && request.mode() == LocalAgentMode.AGENT && !request.allowSourceMutation()) {
            return response(request, LocalAgentStatus.REJECTED, request.command(), -1, "", "", false,
                    Duration.ZERO, List.of(CUSTOM_AGENT_APPROVAL_WARNING));
        }
        List<String> command = customCommand ? request.command() : defaultCommand(request);
        if (!customCommand && !commandAvailable.test(command.getFirst())) {
            return response(request, LocalAgentStatus.UNAVAILABLE, command, -1, "", "", false, Duration.ZERO,
                    List.of(request.client().displayName() + " executable is not available on PATH."));
        }
        Map<String, String> effectiveEnv = effectiveEnvironment(request, customCommand);
        String effectivePath = effectiveEnv.getOrDefault("PATH", System.getenv("PATH"));
        String effectivePathExt = effectiveEnv.getOrDefault("PATHEXT", System.getenv("PATHEXT"));
        List<String> executableCommand = normalizeWindowsBatchCommand(
                command, isWindows(), effectivePath, effectivePathExt);

        LocalAgentProcessResult result = runner.run(executableCommand, request.workingDirectory(), effectiveEnv,
                request.prompt(), request.timeout());
        LocalAgentStatus status = status(result);
        List<String> warnings = status == LocalAgentStatus.FAILED
                ? diagnosticsForFailure(request.client(), command, result)
                : List.of();
        return response(request, status, command, result.exitCode(), result.stdout(), result.stderr(), result.timedOut(),
                result.duration(), warnings);
    }

    private static Map<String, String> effectiveEnvironment(LocalAgentRequest request, boolean customCommand) {
        if (!customCommand && request.client() == LocalAgentClient.OPENCODE) {
            Map<String, String> env = new LinkedHashMap<>(request.environment());
            env.putAll(OPENCODE_ENV);
            return Map.copyOf(env);
        }
        return request.environment();
    }

    static List<String> diagnosticsForFailure(
            LocalAgentClient client, List<String> command, LocalAgentProcessResult result) {
        List<String> warnings = new ArrayList<>();
        String combined = (result.stderr() + "\n" + result.stdout()).trim();
        Matcher matcher = UNSUPPORTED_OPTION_PATTERN.matcher(combined);
        if (matcher.find()) {
            String executable = command.isEmpty() ? client.executableName() : command.getFirst();
            String snippet = extractDiagnosticLine(combined, matcher.start());
            warnings.add("[CLI_OPTION_UNSUPPORTED] " + client.displayName() + " (" + executable
                    + ") rejected the non-interactive arguments (exit " + result.exitCode()
                    + "). Upgrade " + client.displayName() + " or verify '" + executable
                    + " --version' and '--help' support the required flags; matched: \"" + snippet + "\".");
        }
        if (client == LocalAgentClient.GEMINI) {
            if (result.exitCode() == 42) {
                warnings.add("[GEMINI_INPUT_ERROR] Gemini CLI rejected the prompt or CLI options (exit 42).");
            } else if (result.exitCode() == 53) {
                warnings.add("[GEMINI_TURN_LIMIT_EXCEEDED] Gemini CLI reached its turn limit (exit 53).");
            }
        }
        return List.copyOf(warnings);
    }

    private static String extractDiagnosticLine(String text, int matchStart) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, matchStart - 1)) + 1;
        int lineEnd = text.indexOf('\n', matchStart);
        String line = (lineEnd < 0 ? text.substring(lineStart) : text.substring(lineStart, lineEnd))
                .replace('\r', ' ')
                .replace('"', '\'')
                .trim();
        if (line.length() > MAX_DIAGNOSTIC_SNIPPET_LENGTH) {
            return line.substring(0, MAX_DIAGNOSTIC_SNIPPET_LENGTH) + "...";
        }
        return line;
    }

    private static LocalAgentStatus status(LocalAgentProcessResult result) {
        if (result.timedOut()) {
            return LocalAgentStatus.TIMEOUT;
        }
        return result.exitCode() == 0 ? LocalAgentStatus.SUCCESS : LocalAgentStatus.FAILED;
    }

    private static LocalAgentResponse response(
            LocalAgentRequest request,
            LocalAgentStatus status,
            List<String> command,
            int exitCode,
            String stdout,
            String stderr,
            boolean timedOut,
            Duration duration,
            List<String> warnings) {
        return new LocalAgentResponse(status, request.client(), request.mode(), command, exitCode, stdout, stderr,
                timedOut, duration, false, warnings);
    }

    private static List<String> defaultCommand(LocalAgentRequest request) {
        return switch (request.client()) {
            case CODEX -> codexCommand(request.mode(), request.allowSourceMutation());
            case CLAUDE_CODE -> claudeCommand(request.mode(), request.allowSourceMutation());
            case COPILOT_CLI -> copilotCommand(request.mode(), request.allowSourceMutation());
            case GROK -> grokCommand(request.mode(), request.allowSourceMutation(), request.prompt());
            case GEMINI -> geminiCommand(request.mode(), request.allowSourceMutation());
            case OPENCODE -> openCodeCommand(request.mode(), request.allowSourceMutation());
        };
    }

    private static List<String> codexCommand(LocalAgentMode mode, boolean allowSourceMutation) {
        return switch (mode) {
            case ASK, PLAN -> List.of("codex", "exec", "--skip-git-repo-check", "--sandbox", "read-only", "-");
            case AGENT -> List.of(
                    "codex", "exec",
                    "--skip-git-repo-check",
                    "--sandbox", allowSourceMutation ? "workspace-write" : "read-only",
                    "-c", "mcp_servers.shaft-mcp.default_tools_approval_mode=\"approve\"",
                    "-c", "mcp_servers.shaft-mcp.tool_timeout_sec=600",
                    "-");
        };
    }

    private static List<String> claudeCommand(LocalAgentMode mode, boolean allowSourceMutation) {
        return switch (mode) {
            case ASK, PLAN -> List.of("claude", "--print", "--permission-mode", "plan");
            case AGENT -> List.of("claude", "--print", "--permission-mode", allowSourceMutation ? "acceptEdits" : "plan");
        };
    }

    private static List<String> grokCommand(LocalAgentMode mode, boolean allowSourceMutation, String prompt) {
        return switch (mode) {
            case ASK -> List.of("grok", "-p", prompt, "--permission-mode", "default",
                    "--tools", "read_file,grep,list_dir");
            case PLAN -> List.of("grok", "-p", prompt, "--permission-mode", "plan");
            case AGENT -> allowSourceMutation
                    ? List.of("grok", "-p", prompt, "--permission-mode", "acceptEdits")
                    : List.of("grok", "-p", prompt, "--permission-mode", "default",
                    "--tools", "read_file,grep,list_dir");
        };
    }

    private static List<String> copilotCommand(LocalAgentMode mode, boolean allowSourceMutation) {
        return switch (mode) {
            case ASK -> COPILOT_READ_ONLY;
            case PLAN -> List.of("copilot", "--silent", "--mode", "plan", "--deny-tool=write", "--deny-tool=shell");
            case AGENT -> allowSourceMutation
                    ? List.of("copilot", "--silent", "--allow-tool=write")
                    : COPILOT_READ_ONLY;
        };
    }

    private static List<String> geminiCommand(LocalAgentMode mode, boolean allowSourceMutation) {
        return switch (mode) {
            case ASK, PLAN -> List.of("gemini", "--sandbox", "--approval-mode", "plan");
            case AGENT -> List.of("gemini", "--sandbox", "--approval-mode",
                    allowSourceMutation ? "auto_edit" : "plan");
        };
    }

    private static List<String> openCodeCommand(LocalAgentMode mode, boolean allowSourceMutation) {
        return switch (mode) {
            case ASK, PLAN -> List.of("opencode", "run", "--agent", "plan");
            case AGENT -> List.of("opencode", "run", "--agent",
                    allowSourceMutation ? "build" : "plan");
        };
    }

    static List<String> normalizeWindowsBatchCommand(
            List<String> command, boolean windows, @Nullable String pathEnv, @Nullable String pathextEnv) {
        if (!windows || command.isEmpty()) {
            return command;
        }
        @Nullable Path resolved = resolveExecutablePath(command.getFirst(), true, pathEnv, pathextEnv);
        if (resolved == null) {
            return command;
        }
        @Nullable Path fileNamePath = resolved.getFileName();
        String fileName = fileNamePath == null ? "" : fileNamePath.toString().toLowerCase(Locale.ROOT);
        if (fileName.endsWith(".cmd") || fileName.endsWith(".bat")) {
            List<String> wrapped = new ArrayList<>(command.size() + 2);
            wrapped.add("cmd");
            wrapped.add("/c");
            wrapped.add(resolved.toString());
            wrapped.addAll(command.subList(1, command.size()));
            return List.copyOf(wrapped);
        }
        return command;
    }

    private static boolean isCommandAvailable(String command) {
        return resolveExecutablePath(command, isWindows(), System.getenv("PATH"), System.getenv("PATHEXT")) != null;
    }

    static @Nullable Path resolveExecutablePath(
            String command, boolean windows, @Nullable String path, @Nullable String pathextEnv) {
        if (command == null || command.isBlank() || path == null || path.isBlank()) {
            return null;
        }
        String sep = windows ? ";" : ":";
        for (String rawDir : path.split(sep, -1)) {
            String directory = stripOuterQuotes(rawDir);
            if (directory.isEmpty()) {
                continue;
            }
            @Nullable Path found = probeDirectoryForExecutable(directory, command, windows, pathextEnv);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static @Nullable Path probeDirectoryForExecutable(
            String directory, String command, boolean windows, @Nullable String pathextEnv) {
        if (windows) {
            for (String extension : windowsExecutableExtensions(pathextEnv)) {
                @Nullable Path candidate = safePath(directory, command + extension);
                if (candidate != null && Files.isRegularFile(candidate)) {
                    return candidate;
                }
            }
        }
        @Nullable Path direct = safePath(directory, command);
        return direct != null && isExecutable(direct) ? direct : null;
    }

    private static @Nullable Path safePath(String directory, String fileName) {
        try {
            return Path.of(directory, fileName);
        } catch (InvalidPathException ignored) {
            return null;
        }
    }

    private static String stripOuterQuotes(String raw) {
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    private static boolean isExecutable(Path candidate) {
        return Files.isRegularFile(candidate) && Files.isExecutable(candidate);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static List<String> windowsExecutableExtensions(@Nullable String pathext) {
        if (pathext == null || pathext.isBlank()) {
            return List.of(".exe", ".cmd", ".bat");
        }
        return java.util.Arrays.stream(pathext.split(";", -1))
                .filter(value -> !value.isBlank())
                .map(value -> value.trim().toLowerCase(Locale.ROOT))
                .map(value -> value.startsWith(".") ? value : "." + value)
                .toList();
    }
}
