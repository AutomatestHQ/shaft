package com.shaft.mcp;

import com.jcraft.jsch.Session;
import com.shaft.cli.SshCommandResult;
import com.shaft.cli.SshConnectionOptions;
import com.shaft.cli.TerminalActions;
import com.shaft.tools.io.PdfFileManager;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Workspace-governed CLI execution and File/PDF/checksum automation tools wrapping SHAFT CLI,
 * FileActions, and PdfFileManager with automatic secret redaction.
 */
@Service
public class TerminalFileMcpService {
    private static final int MAX_OUTPUT_CHARS = 16_000;
    private static final int DEFAULT_SSH_PORT = 22;
    private static final int MIN_PORT = 1;
    private static final int MAX_PORT = 65_535;
    private static final Pattern SECRET_PATTERN = Pattern.compile(
            "(?i)(password|passwd|token|secret|api[-_]?key|access[-_]?token|authorization)\\s*[=:]\\s*(?!Bearer\\s+\\*\\*\\*)\\S+");
    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)authorization\\s*:\\s*bearer\\s+\\S+");
    private static final Pattern SAFE_HOST_PATTERN = Pattern.compile("[A-Za-z0-9._:\\[\\]-]+");
    private static final Pattern SAFE_USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9._-]+");
    private static final Pattern SAFE_ENV_VAR_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern FORBIDDEN_PATH_META_PATTERN = Pattern.compile("[\\u0000\\r\\n;|`$]");

    private final McpWorkspacePolicy workspacePolicy;
    private final McpProcessRunner processRunner;
    private final Function<SshConnectionOptions, TerminalActions> sshSessionFactory;
    private final Function<String, @Nullable String> envLookup;
    private final Supplier<@Nullable Path> defaultKnownHostsSupplier;
    private volatile @Nullable FileReadTracker fileReadTracker;

    /** Creates a {@link TerminalFileMcpService} using the active workspace policy and system process runner. */
    public TerminalFileMcpService() {
        this(McpWorkspacePolicy.current(), McpProcessRunner.system());
    }

    TerminalFileMcpService(McpWorkspacePolicy workspacePolicy, McpProcessRunner processRunner) {
        this(workspacePolicy, processRunner, TerminalActions::getRemoteInstance, System::getenv,
                TerminalFileMcpService::defaultKnownHostsPath);
    }

    TerminalFileMcpService(
            McpWorkspacePolicy workspacePolicy,
            McpProcessRunner processRunner,
            Function<SshConnectionOptions, TerminalActions> sshSessionFactory,
            Function<String, @Nullable String> envLookup,
            Supplier<@Nullable Path> defaultKnownHostsSupplier) {
        this.workspacePolicy = workspacePolicy;
        this.processRunner = processRunner;
        this.sshSessionFactory = sshSessionFactory;
        this.envLookup = envLookup;
        this.defaultKnownHostsSupplier = defaultKnownHostsSupplier;
    }

    /** Executes a bounded local, Docker, or SSH shell command inside the workspace with secret redaction. */
    @Tool(name = "terminal_exec", description = "executes a bounded local, Docker, or SSH shell command inside the workspace with automatic secret redaction")
    public Map<String, Object> terminalExec(
            String command,
            @ToolParam(required = false, description = "workspace-relative working directory") String workingDir,
            @ToolParam(required = false, description = "target: local (default), docker, or ssh") String target,
            @ToolParam(required = false, description = "docker container name or SSH user@host when target is docker/ssh") String remoteTarget,
            @ToolParam(required = false, description = "timeout in seconds (default 30, max 300)") Integer timeoutSeconds) {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("command must not be blank.");
        }
        Path cwd = (workingDir == null || workingDir.isBlank())
                ? workspacePolicy.root()
                : workspacePolicy.existing(workingDir, "terminal working directory");
        int timeout = Math.max(1, Math.min(timeoutSeconds == null ? 30 : timeoutSeconds, 300));
        String resolvedTarget = (target == null || target.isBlank()) ? "local" : target.trim().toLowerCase(Locale.ROOT);
        List<String> argv = buildShellCommand(resolvedTarget, remoteTarget, command);
        McpProcessRunner.ProcessResult res = processRunner.run(argv, cwd, Map.of(), Duration.ofSeconds(timeout));
        return Map.of(
                "target", resolvedTarget,
                "exitCode", res.exitCode(),
                "timedOut", res.timedOut(),
                "stdout", trim(redactSecrets(res.stdout()), MAX_OUTPUT_CHARS),
                "stderr", trim(redactSecrets(res.stderr()), MAX_OUTPUT_CHARS));
    }

    /** Reads a workspace text, JSON, CSV, PDF, or SHA-256 checksum within bounded character limits. */
    @Tool(name = "file_read", description = "reads a workspace text, JSON, CSV, PDF, or SHA-256 checksum via SHAFT FileActions within bounded character limits")
    public Map<String, Object> fileRead(
            String path,
            @ToolParam(required = false, description = "mode: text (default), pdf, checksum") String mode,
            @ToolParam(required = false, description = "maximum characters to return (default 16000)") Integer maxChars) {
        Path resolved = workspacePolicy.existing(path, "file_read path");
        String resolvedMode = (mode == null || mode.isBlank()) ? "text" : mode.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(maxChars == null ? MAX_OUTPUT_CHARS : maxChars, 64_000));
        try {
            recordReadIfTrackingEnabled(resolved);
            return switch (resolvedMode) {
                case "checksum", "sha256" -> Map.of(
                        "path", resolved.toString(),
                        "mode", "checksum",
                        "sha256", sha256Hex(resolved));
                case "pdf" -> {
                    String pdfText = PdfFileManager.readFileContent(resolved.toString());
                    String masked = trim(redactSecrets(pdfText), cap);
                    yield Map.of("path", resolved.toString(), "mode", "pdf", "content", masked, "truncated", pdfText.length() > cap);
                }
                default -> {
                    String raw = Files.readString(resolved, StandardCharsets.UTF_8);
                    String masked = trim(redactSecrets(raw), cap);
                    yield Map.of("path", resolved.toString(), "mode", "text", "content", masked, "truncated", raw.length() > cap);
                }
            };
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read workspace file: " + ex.getMessage(), ex);
        }
    }

    /** Writes or appends UTF-8 content to a file inside the governed MCP workspace. */
    @Tool(name = "file_write", description = "writes or appends UTF-8 content to a file inside the governed MCP workspace")
    public Map<String, Object> fileWrite(
            String path,
            String content,
            @ToolParam(required = false, description = "true to append; false/omitted to overwrite") Boolean append) {
        Path dest = workspacePolicy.output(path, "file_write path");
        String body = content == null ? "" : content;
        try {
            verifyReadBeforeEditIfRequired(dest);
            Path parent = dest.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (Boolean.TRUE.equals(append)) {
                Files.writeString(dest, body, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } else {
                Files.writeString(dest, body, StandardCharsets.UTF_8);
            }
            if (Files.exists(dest)) {
                recordReadIfTrackingEnabled(dest);
            }
            return Map.of("path", dest.toString(), "bytesWritten", body.getBytes(StandardCharsets.UTF_8).length,
                    "appended", Boolean.TRUE.equals(append));
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to write workspace file: " + ex.getMessage(), ex);
        }
    }

    private void recordReadIfTrackingEnabled(Path target) throws IOException {
        if (!Boolean.getBoolean("shaft.mcp.requireReadBeforeEdit")) {
            return;
        }
        FileReadTracker tracker = ensureFileReadTracker();
        if (tracker != null) {
            tracker.recordRead(target);
        }
    }

    private synchronized @Nullable FileReadTracker ensureFileReadTracker() throws IOException {
        FileReadTracker current = fileReadTracker;
        if (current != null) {
            return current;
        }
        Path root = workspacePolicy.root();
        if (!Files.exists(root)) {
            return null;
        }
        FileReadTracker created = new FileReadTracker(root);
        fileReadTracker = created;
        return created;
    }

    private void verifyReadBeforeEditIfRequired(Path dest) throws IOException {
        if (!Boolean.getBoolean("shaft.mcp.requireReadBeforeEdit") || !Files.exists(dest)) {
            return;
        }
        FileReadTracker tracker = ensureFileReadTracker();
        if (tracker != null) {
            tracker.verifyFreshForEdit(dest);
        }
    }

    /** Asserts exists, not_exists, contains, matches_regex, or checksum_equals on a workspace file. */
    @Tool(name = "file_assert", description = "asserts exists, not_exists, contains, matches_regex, or checksum_equals on a governed workspace file")
    public Map<String, Object> fileAssert(
            String path,
            @ToolParam(required = false, description = "condition: exists (default), not_exists, contains, matches_regex, checksum_equals") String condition,
            @ToolParam(required = false, description = "expected substring, regex, or SHA-256 hex digest") String expected) {
        String cond = (condition == null || condition.isBlank()) ? "exists" : condition.trim().toLowerCase(Locale.ROOT);
        if ("not_exists".equals(cond)) {
            Path target = workspacePolicy.output(path, "file_assert path");
            boolean absent = !Files.exists(target);
            return Map.of("passed", absent, "condition", cond, "path", target.toString());
        }
        Path target = workspacePolicy.output(path, "file_assert path");
        boolean exists = Files.exists(target);
        if ("exists".equals(cond)) {
            return Map.of("passed", exists, "condition", cond, "path", target.toString());
        }
        if (!exists) {
            return Map.of("passed", false, "condition", cond, "path", target.toString(), "reason", "File does not exist");
        }
        return assertExistingFileContent(target, cond, condition, expected);
    }

    /** Opens and stores a stateful reusable SSH session in the active MCP session context. */
    @Tool(name = "ssh_connect", description = "opens a stateful reusable SSH session stored in the active MCP session using a workspace key or password env var")
    public Map<String, Object> sshConnect(
            String host,
            @ToolParam(required = false, description = "SSH port (1-65535, default 22)") @Nullable Integer port,
            String username,
            @ToolParam(required = false, description = "workspace-relative or governed path to the SSH private key file") @Nullable String privateKeyPath,
            @ToolParam(required = false, description = "environment variable name holding the SSH password (never pass raw passwords)") @Nullable String passwordEnvVar,
            @ToolParam(required = false, description = "optional alias used as sshSessionId ([A-Za-z0-9._-]+)") @Nullable String alias,
            @ToolParam(required = false, description = "verify server host key against known_hosts (default false; requires ~/.ssh/known_hosts when true)") @Nullable Boolean strictHostKeyChecking) {
        SshConnectArgs args = validateSshConnectArgs(host, port, username, alias);
        SshConnectionOptions.Builder optionsBuilder = SshConnectionOptions.builder()
                .host(args.safeHost())
                .port(args.resolvedPort())
                .username(args.safeUser());
        String authMethod = resolveSshAuth(privateKeyPath, passwordEnvVar, optionsBuilder);
        boolean strict = resolveKnownHosts(strictHostKeyChecking, optionsBuilder);
        return openSshHandle(args, strict, authMethod, optionsBuilder.build());
    }

    private record SshConnectArgs(
            String safeHost,
            int resolvedPort,
            String safeUser,
            String sshSessionId,
            String aliasValue) {
    }

    private static SshConnectArgs validateSshConnectArgs(
            @Nullable String host, @Nullable Integer port, @Nullable String username, @Nullable String alias) {
        String safeHost = validateSshHost(host, "host");
        int resolvedPort = port == null ? DEFAULT_SSH_PORT : validatePort(port, false, "port");
        String safeUser = validateSshUsername(username);
        boolean hasAlias = alias != null && !alias.isBlank();
        String sshSessionId = hasAlias
                ? McpSessionRegistry.validateSessionId(alias)
                : "ssh-" + UUID.randomUUID();
        String aliasValue = hasAlias ? sshSessionId : "";
        return new SshConnectArgs(safeHost, resolvedPort, safeUser, sshSessionId, aliasValue);
    }

    private String resolveSshAuth(
            @Nullable String privateKeyPath,
            @Nullable String passwordEnvVar,
            SshConnectionOptions.Builder optionsBuilder) {
        boolean hasKey = applyPrivateKeyAuth(privateKeyPath, optionsBuilder);
        boolean hasPasswordEnv = applyPasswordEnvAuth(passwordEnvVar, optionsBuilder);
        if (!hasKey && !hasPasswordEnv) {
            throw new IllegalArgumentException("Either privateKeyPath or passwordEnvVar is required.");
        }
        if (hasKey && hasPasswordEnv) {
            return "private_key+password_env";
        }
        return hasKey ? "private_key" : "password_env";
    }

    private boolean applyPrivateKeyAuth(
            @Nullable String privateKeyPath, SshConnectionOptions.Builder optionsBuilder) {
        if (privateKeyPath == null || privateKeyPath.isBlank()) {
            return false;
        }
        optionsBuilder.privateKey(resolvePrivateKeyPath(privateKeyPath));
        return true;
    }

    private boolean applyPasswordEnvAuth(
            @Nullable String passwordEnvVar, SshConnectionOptions.Builder optionsBuilder) {
        if (passwordEnvVar == null || passwordEnvVar.isBlank()) {
            return false;
        }
        String envName = validateEnvVarName(passwordEnvVar);
        String password = envLookup.apply(envName);
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("Environment variable '" + envName + "' is not set or blank.");
        }
        optionsBuilder.password(password);
        return true;
    }

    private boolean resolveKnownHosts(
            @Nullable Boolean strictHostKeyChecking, SshConnectionOptions.Builder optionsBuilder) {
        Path knownHosts = defaultKnownHostsSupplier.get();
        boolean hasKnownHosts = knownHosts != null && Files.isRegularFile(knownHosts);
        boolean strict = strictHostKeyChecking == null ? hasKnownHosts : strictHostKeyChecking;
        optionsBuilder.strictHostKeyChecking(strict);
        if (strict) {
            if (!hasKnownHosts || knownHosts == null) {
                throw new IllegalArgumentException("strictHostKeyChecking=true requires an existing known_hosts file.");
            }
            optionsBuilder.knownHosts(knownHosts);
        }
        return strict;
    }

    private Map<String, Object> openSshHandle(
            SshConnectArgs args, boolean strict, String authMethod, SshConnectionOptions options) {
        TerminalActions terminal = null;
        try {
            terminal = sshSessionFactory.apply(options);
            Session jschSession = terminal.getJschSession();
            if (jschSession == null || !jschSession.isConnected()) {
                throw new IllegalStateException("SSH session failed to establish an active connection.");
            }
            McpSessionContext.SshSessionHandle handle = new McpSessionContext.SshSessionHandle(
                    args.sshSessionId(), args.safeHost(), args.resolvedPort(), args.safeUser(),
                    args.aliasValue(), strict, terminal);
            McpSessionRegistry.currentSession().putSshSession(handle);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("sshSessionId", args.sshSessionId());
            result.put("host", args.safeHost());
            result.put("port", args.resolvedPort());
            result.put("username", args.safeUser());
            result.put("alias", args.aliasValue());
            result.put("strictHostKeyChecking", strict);
            result.put("authMethod", authMethod);
            result.put("connected", true);
            result.put("sessionId", McpSessionRegistry.currentSessionId());
            return result;
        } catch (RuntimeException ex) {
            closeTerminalQuietly(terminal);
            String message = Objects.requireNonNullElse(ex.getMessage(), ex.getClass().getSimpleName());
            throw new IllegalStateException("Failed to open SSH session: " + redactSecrets(message), ex);
        }
    }

    private static void closeTerminalQuietly(@Nullable TerminalActions terminal) {
        if (terminal != null) {
            try {
                terminal.quit();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup after failed connect.
            }
        }
    }

    /** Executes a bounded command on an active stateful SSH session with timeout and secret redaction. */
    @Tool(name = "ssh_exec", description = "executes a bounded command on an active stateful SSH session with timeout enforcement and secret redaction")
    public Map<String, Object> sshExec(
            String sshSessionId,
            String command,
            @ToolParam(required = false, description = "timeout in seconds (default 30, max 300)") @Nullable Integer timeoutSeconds) {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("command must not be blank.");
        }
        McpSessionContext.SshSessionHandle handle = requireSshSession(sshSessionId);
        int timeout = Math.max(1, Math.min(timeoutSeconds == null ? 30 : timeoutSeconds, 300));
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "shaft-mcp-ssh-exec");
            thread.setDaemon(true);
            return thread;
        });
        Future<SshCommandResult> future = executor.submit(() -> handle.terminal().performSshCommand(command));
        try {
            SshCommandResult res = future.get(timeout, TimeUnit.SECONDS);
            if (res == null) {
                throw new IllegalStateException("SSH command returned no result.");
            }
            String rawStdout = res.stdout() == null ? "" : res.stdout();
            String rawStderr = res.stderr() == null ? "" : res.stderr();
            boolean truncated = rawStdout.length() > MAX_OUTPUT_CHARS || rawStderr.length() > MAX_OUTPUT_CHARS;
            return Map.of(
                    "sshSessionId", handle.sshSessionId(),
                    "exitCode", res.exitCode(),
                    "timedOut", false,
                    "durationMillis", res.durationMillis(),
                    "stdout", trim(redactSecrets(rawStdout), MAX_OUTPUT_CHARS),
                    "stderr", trim(redactSecrets(rawStderr), MAX_OUTPUT_CHARS),
                    "truncated", truncated);
        } catch (TimeoutException ignored) {
            future.cancel(true);
            return Map.of(
                    "sshSessionId", handle.sshSessionId(),
                    "exitCode", -1,
                    "timedOut", true,
                    "durationMillis", timeout * 1000L,
                    "stdout", "",
                    "stderr", "SSH command timed out after " + timeout + "s",
                    "truncated", false);
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("SSH command interrupted.", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            String message = Objects.requireNonNullElse(cause.getMessage(), cause.getClass().getSimpleName());
            throw new IllegalStateException("SSH command failed: " + redactSecrets(message), cause);
        } finally {
            executor.shutdownNow();
        }
    }

    /** Uploads or downloads a file over SFTP on an active SSH session while enforcing workspace policy on localPath. */
    @Tool(name = "sftp_transfer", description = "uploads or downloads a file over SFTP on an active SSH session with workspace path enforcement on localPath")
    public Map<String, Object> sftpTransfer(
            String sshSessionId,
            @ToolParam(description = "direction: upload or download") String direction,
            @ToolParam(description = "governed workspace path for the local source (upload) or destination (download)") String localPath,
            @ToolParam(description = "remote file path on the SSH host") String remotePath) {
        McpSessionContext.SshSessionHandle handle = requireSshSession(sshSessionId);
        String resolvedDirection = direction == null ? "" : direction.trim().toLowerCase(Locale.ROOT);
        String safeRemote = validateRemotePath(remotePath);
        try {
            return switch (resolvedDirection) {
                case "upload" -> {
                    Path resolvedLocal = workspacePolicy.existing(localPath, "sftp_transfer localPath");
                    if (!Files.isRegularFile(resolvedLocal)) {
                        throw new IllegalArgumentException("sftp_transfer localPath must be a regular file.");
                    }
                    String remoteResult = handle.terminal().uploadFile(resolvedLocal.toString(), safeRemote);
                    yield Map.of(
                            "sshSessionId", handle.sshSessionId(),
                            "direction", "upload",
                            "localPath", resolvedLocal.toString(),
                            "remotePath", remoteResult == null ? safeRemote : remoteResult,
                            "transferred", true);
                }
                case "download" -> {
                    Path resolvedLocal = workspacePolicy.output(localPath, "sftp_transfer localPath");
                    Path localParent = resolvedLocal.getParent();
                    if (localParent != null) {
                        Files.createDirectories(localParent);
                    }
                    String localResult = handle.terminal().downloadFile(safeRemote, resolvedLocal.toString());
                    String savedLocal = localResult == null ? resolvedLocal.toString() : localResult;
                    yield Map.of(
                            "sshSessionId", handle.sshSessionId(),
                            "direction", "download",
                            "localPath", savedLocal,
                            "remotePath", safeRemote,
                            "transferred", true);
                }
                default -> throw new IllegalArgumentException(
                        "Unsupported sftp_transfer direction: " + direction + ". Use upload or download.");
            };
        } catch (IOException ex) {
            String message = Objects.requireNonNullElse(ex.getMessage(), ex.getClass().getSimpleName());
            throw new IllegalStateException("SFTP transfer failed: " + redactSecrets(message), ex);
        }
    }

    /** Creates a local or remote SSH port forward on an active SSH session. */
    @Tool(name = "ssh_port_forward", description = "creates a local or remote port forward on an active stateful SSH session")
    public Map<String, Object> sshPortForward(
            String sshSessionId,
            @ToolParam(description = "direction: local or remote") String direction,
            @ToolParam(description = "local port (0-65535 for local forward where 0 is ephemeral; 1-65535 for remote forward)") int localPort,
            @ToolParam(description = "target host (remote host for local forward, local host for remote forward)") String remoteHost,
            @ToolParam(description = "remote port (1-65535)") int remotePort) {
        McpSessionContext.SshSessionHandle handle = requireSshSession(sshSessionId);
        String resolvedDirection = direction == null ? "" : direction.trim().toLowerCase(Locale.ROOT);
        String safeHost = validateSshHost(remoteHost, "remoteHost");
        int validRemotePort = validatePort(remotePort, false, "remotePort");
        return switch (resolvedDirection) {
            case "local" -> {
                int validLocalPort = validatePort(localPort, true, "localPort");
                String bound = handle.terminal().forwardLocalPort(validLocalPort, safeHost, validRemotePort);
                yield Map.of(
                        "sshSessionId", handle.sshSessionId(),
                        "direction", "local",
                        "localPort", validLocalPort,
                        "remoteHost", safeHost,
                        "remotePort", validRemotePort,
                        "boundPort", bound == null ? "" : bound);
            }
            case "remote" -> {
                int validLocalPort = validatePort(localPort, false, "localPort");
                String bound = handle.terminal().forwardRemotePort(validRemotePort, safeHost, validLocalPort);
                yield Map.of(
                        "sshSessionId", handle.sshSessionId(),
                        "direction", "remote",
                        "localPort", validLocalPort,
                        "remoteHost", safeHost,
                        "remotePort", validRemotePort,
                        "boundPort", bound == null ? "" : bound);
            }
            default -> throw new IllegalArgumentException(
                    "Unsupported ssh_port_forward direction: " + direction + ". Use local or remote.");
        };
    }

    /** Clears active port forwards, disconnects the SSH session, and removes it from the MCP session context. */
    @Tool(name = "ssh_disconnect", description = "clears port forwards, disconnects an active SSH session, and removes it from the MCP session context")
    public Map<String, Object> sshDisconnect(String sshSessionId) {
        String safeId = McpSessionRegistry.validateSessionId(sshSessionId);
        McpSessionContext session = McpSessionRegistry.currentSession();
        McpSessionContext.SshSessionHandle removed = session.removeSshSession(safeId);
        return Map.of(
                "sshSessionId", safeId,
                "disconnected", removed != null,
                "activeSshSessions", session.sshSessionIds());
    }

    private static McpSessionContext.SshSessionHandle requireSshSession(@Nullable String sshSessionId) {
        String safeId = McpSessionRegistry.validateSessionId(sshSessionId);
        McpSessionContext.SshSessionHandle handle = McpSessionRegistry.currentSession().sshSession(safeId);
        if (handle == null) {
            throw new IllegalArgumentException("SSH session not found in current MCP session: " + safeId);
        }
        return handle;
    }

    private Path resolvePrivateKeyPath(String privateKeyPath) {
        String trimmed = privateKeyPath.trim();
        if (FORBIDDEN_PATH_META_PATTERN.matcher(trimmed).find()) {
            throw new IllegalArgumentException("Invalid SSH privateKeyPath (contains forbidden characters).");
        }
        Path resolved = workspacePolicy.existing(trimmed, "SSH privateKeyPath");
        if (!Files.isRegularFile(resolved)) {
            throw new IllegalArgumentException("SSH privateKeyPath must be a regular file.");
        }
        return resolved;
    }

    private static String validateSshHost(@Nullable String host, String label) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank.");
        }
        String trimmed = host.trim();
        if (trimmed.startsWith("-") || trimmed.contains("..") || !SAFE_HOST_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "Invalid " + label + " (must not start with '-', contain '..', spaces, or shell metacharacters).");
        }
        return trimmed;
    }

    private static String validateSshUsername(@Nullable String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank.");
        }
        String trimmed = username.trim();
        if (trimmed.startsWith("-") || trimmed.contains("..") || !SAFE_USERNAME_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "Invalid username (must match [A-Za-z0-9._-]+ and not start with '-' or contain '..').");
        }
        return trimmed;
    }

    private static String validateEnvVarName(@Nullable String envVarName) {
        if (envVarName == null || envVarName.isBlank()) {
            throw new IllegalArgumentException("passwordEnvVar must not be blank.");
        }
        String trimmed = envVarName.trim();
        if (!SAFE_ENV_VAR_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "Invalid passwordEnvVar name (must match [A-Za-z_][A-Za-z0-9_]*).");
        }
        return trimmed;
    }

    private static int validatePort(int port, boolean allowEphemeralZero, String label) {
        int min = allowEphemeralZero ? 0 : MIN_PORT;
        if (port < min || port > MAX_PORT) {
            throw new IllegalArgumentException(label + " must be in range " + min + ".." + MAX_PORT + ".");
        }
        return port;
    }

    private static String validateRemotePath(@Nullable String remotePath) {
        if (remotePath == null || remotePath.isBlank()) {
            throw new IllegalArgumentException("remotePath must not be blank.");
        }
        String trimmed = remotePath.trim();
        if (FORBIDDEN_PATH_META_PATTERN.matcher(trimmed).find()) {
            throw new IllegalArgumentException("Invalid remotePath (contains forbidden characters).");
        }
        for (String segment : trimmed.split("[/\\\\]", -1)) {
            if ("..".equals(segment)) {
                throw new IllegalArgumentException("Invalid remotePath (path traversal '..' is not allowed).");
            }
        }
        return trimmed;
    }

    private static @Nullable Path defaultKnownHostsPath() {
        Path path = Path.of(System.getProperty("user.home", "."), ".ssh", "known_hosts");
        return Files.isRegularFile(path) ? path : null;
    }

    private static Map<String, Object> assertExistingFileContent(
            Path target, String cond, String rawCondition, String expected) {
        try {
            String exp = expected == null ? "" : expected;
            return switch (cond) {
                case "contains" -> {
                    String content = Files.readString(target, StandardCharsets.UTF_8);
                    yield Map.of("passed", content.contains(exp), "condition", cond, "path", target.toString());
                }
                case "matches_regex" -> {
                    String content = Files.readString(target, StandardCharsets.UTF_8);
                    yield Map.of("passed", Pattern.compile(exp, Pattern.DOTALL).matcher(content).find(),
                            "condition", cond, "path", target.toString());
                }
                case "checksum_equals" -> {
                    String actual = sha256Hex(target);
                    yield Map.of("passed", exp.equalsIgnoreCase(actual), "condition", cond,
                            "path", target.toString(), "actualChecksum", actual);
                }
                default -> throw new IllegalArgumentException("Unsupported file_assert condition: " + rawCondition);
            };
        } catch (IOException ex) {
            throw new IllegalStateException("file_assert failed: " + ex.getMessage(), ex);
        }
    }

    private static List<String> buildShellCommand(String target, String remoteTarget, String command) {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return switch (target) {
            case "docker" -> {
                String safeContainer = sanitizeRemoteTarget(remoteTarget, "remoteTarget (container name)");
                yield List.of("docker", "exec", safeContainer, "sh", "-c", command);
            }
            case "ssh" -> {
                String safeHost = sanitizeRemoteTarget(remoteTarget, "remoteTarget (user@host)");
                yield List.of("ssh", "-o", "BatchMode=yes", "--", safeHost, command);
            }
            default -> windows
                    ? List.of("cmd", "/c", command)
                    : List.of("bash", "-lc", command);
        };
    }

    private static String sanitizeRemoteTarget(String remoteTarget, String label) {
        if (remoteTarget == null || remoteTarget.isBlank()) {
            throw new IllegalArgumentException(label + " is required.");
        }
        String trimmed = remoteTarget.trim();
        if (trimmed.startsWith("-") || !trimmed.matches("[A-Za-z0-9._:@-]+")) {
            throw new IllegalArgumentException("Invalid " + label + " (must not start with '-' or contain spaces/metacharacters).");
        }
        return trimmed;
    }

    static String redactSecrets(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String redacted = BEARER_PATTERN.matcher(text).replaceAll("Authorization: Bearer ***");
        return SECRET_PATTERN.matcher(redacted).replaceAll("$1=***");
    }

    private static String sha256Hex(Path path) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String trim(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
