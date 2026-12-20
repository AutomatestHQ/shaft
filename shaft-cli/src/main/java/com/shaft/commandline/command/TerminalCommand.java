package com.shaft.commandline.command;

import com.shaft.commandline.mcp.McpException;
import com.shaft.commandline.runtime.ArgumentParser;
import com.shaft.commandline.runtime.ConnectionFactory;
import com.shaft.commandline.runtime.McpConnector;
import com.shaft.commandline.runtime.ToolOptions;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;
import tools.jackson.databind.node.ObjectNode;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * Curated workspace-governed shell and remote Docker/SSH execution shortcuts.
 */
@Command(mixinStandardHelpOptions = true,
        name = "terminal",
        description = "Terminal shortcuts: exec | run.")
public final class TerminalCommand implements Callable<Integer> {

    private static final Map<String, String> ACTIONS = Map.of(
            "exec", "terminal_exec",
            "run", "terminal_exec",
            "ssh-connect", "ssh_connect",
            "ssh-exec", "ssh_exec",
            "sftp-transfer", "sftp_transfer",
            "ssh-port-forward", "ssh_port_forward",
            "ssh-disconnect", "ssh_disconnect");

    private static final Set<String> SSH_ACTIONS = Set.of(
            "ssh-connect", "ssh-exec", "sftp-transfer", "ssh-port-forward", "ssh-disconnect");

    @Parameters(index = "0", paramLabel = "ACTION", description = "exec | run | ssh-connect | ssh-exec | sftp-transfer | ssh-port-forward | ssh-disconnect")
    private String action = "";

    @Parameters(index = "1..*", paramLabel = "key=value", description = "Arguments as key=value pairs.")
    private List<String> keyValues = new ArrayList<>();

    @Option(names = "--password-env-var", paramLabel = "ENV_VAR", description = "Environment variable name holding the SSH password (ssh-connect only; raw passwords are rejected).")
    private @Nullable String passwordEnvVar;

    @Mixin
    private ToolOptions options = new ToolOptions();

    @SuppressWarnings("NullAway.Init")
    @Spec
    private CommandSpec spec;

    private final McpConnector factory;

    /** Creates a {@code terminal} command backed by the default {@link ConnectionFactory}. */
    public TerminalCommand() {
        this(new ConnectionFactory());
    }

    /** Creates a {@code terminal} command using a supplied MCP connector. */
    public TerminalCommand(McpConnector factory) {
        this.factory = factory;
    }

    @Override
    public Integer call() {
        String normalized = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        PrintWriter err = spec.commandLine().getErr();
        boolean isSshConnect = "ssh-connect".equals(normalized);
        if (passwordEnvVar != null && !isSshConnect) {
            return usageError(err, "--password-env-var is only supported with 'terminal ssh-connect'.");
        }
        List<String> resolved = new ArrayList<>(keyValues);
        if (isSshConnect) {
            if (passwordEnvVar != null && passwordEnvVar.isBlank()) {
                return usageError(err, "--password-env-var must not be blank.");
            }
            ObjectNode parsed;
            try {
                parsed = ArgumentParser.parse(options.argsJson, resolved);
            } catch (McpException ex) {
                return usageError(err, ex.getMessage() == null ? "Invalid arguments." : ex.getMessage());
            }
            if (parsed.has("password")) {
                return usageError(err, "Raw 'password' is not accepted; use --password-env-var <ENV_NAME> or passwordEnvVar=<ENV_NAME>.");
            }
            if (passwordEnvVar != null && !parsed.has("passwordEnvVar")) {
                resolved.add("passwordEnvVar=" + passwordEnvVar.trim());
            }
        }
        return AliasSupport.invokeAction(ACTIONS, action, "terminal", factory, options, resolved,
                SSH_ACTIONS.contains(normalized), spec);
    }

    private static int usageError(PrintWriter err, String message) {
        err.println(message);
        err.flush();
        return 2;
    }
}
