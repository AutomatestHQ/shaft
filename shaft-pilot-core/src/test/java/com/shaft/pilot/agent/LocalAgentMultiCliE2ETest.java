package com.shaft.pilot.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real spawned-subprocess E2E parity and sandboxing verification for all supported local agent CLIs (#8796).
 */
@DisabledOnOs(OS.WINDOWS)
class LocalAgentMultiCliE2ETest {
    private static final String SHELL_META_PROMPT =
            "Check login $(touch shell-injected.txt) 'single' \"double\"; echo unsafe";

    @TempDir
    Path temp;

    @Test
    void allSixClisEnforceReadOnlyDefaultsAndApproveWritesOnlyInApprovedAgentMode() throws Exception {
        Path binDir = Files.createDirectories(temp.resolve("bin"));
        for (LocalAgentClient client : LocalAgentClient.values()) {
            installStub(binDir, client);
        }
        assertEquals(6, LocalAgentClient.values().length);

        JdkLocalAgentProcessRunner realRunner = new JdkLocalAgentProcessRunner();
        LocalAgentProcessRunner stubbingRunner = (cmd, wd, env, stdin, timeout) -> {
            List<String> routed = new ArrayList<>(cmd);
            routed.set(0, binDir.resolve(cmd.getFirst()).toString());
            return realRunner.run(routed, wd, env, stdin, timeout);
        };
        LocalAgentService service = new LocalAgentService(cmd -> true, stubbingRunner);

        List<Scenario> scenarios = List.of(
                new Scenario(LocalAgentMode.ASK, false, false),
                new Scenario(LocalAgentMode.ASK, true, false),
                new Scenario(LocalAgentMode.PLAN, false, false),
                new Scenario(LocalAgentMode.PLAN, true, false),
                new Scenario(LocalAgentMode.AGENT, false, false),
                new Scenario(LocalAgentMode.AGENT, true, true));

        for (LocalAgentClient client : LocalAgentClient.values()) {
            for (Scenario scenario : scenarios) {
                Path runDir = Files.createDirectories(temp.resolve(
                        client.executableName() + "-" + scenario.mode().name() + "-" + scenario.allowSourceMutation()));
                LocalAgentRequest request = LocalAgentRequest.builder(client, scenario.mode(), SHELL_META_PROMPT)
                        .workingDirectory(runDir)
                        .allowSourceMutation(scenario.allowSourceMutation())
                        .timeout(Duration.ofSeconds(5))
                        .build();

                LocalAgentResponse response = service.execute(request);
                String label = client.name() + "/" + scenario.mode() + "/approve=" + scenario.allowSourceMutation();

                assertEquals(LocalAgentStatus.SUCCESS, response.status(), label + " stderr=" + response.stderr());
                assertEquals(0, response.exitCode(), label);
                assertFalse(Files.exists(runDir.resolve("shell-injected.txt")),
                        label + " must never shell-interpolate prompt");

                List<String> capturedArgv = Files.readAllLines(runDir.resolve("argv.log"), StandardCharsets.UTF_8);
                assertEquals(response.command().subList(1, response.command().size()), capturedArgv,
                        label + " argv mismatch");

                String capturedStdin = Files.readString(runDir.resolve("stdin.log"), StandardCharsets.UTF_8);
                assertEquals(SHELL_META_PROMPT, capturedStdin, label + " stdin mismatch");

                Path writeProbe = runDir.resolve("write-probe.txt");
                if (scenario.expectWriteAllowed()) {
                    assertTrue(Files.exists(writeProbe), label + " should permit writes when explicitly approved");
                    assertTrue(response.stdout().contains("WRITE_ALLOWED"), label + " stdout=" + response.stdout());
                } else {
                    assertFalse(Files.exists(writeProbe), label + " must deny writes in read-only mode");
                    assertTrue(response.stdout().contains("READ_ONLY_OK"), label + " stdout=" + response.stdout());
                }

                if (client == LocalAgentClient.OPENCODE) {
                    String openCodeEnv = Files.readString(runDir.resolve("opencode-env.log"), StandardCharsets.UTF_8)
                            .trim();
                    assertEquals("1", openCodeEnv, label + " must set OPENCODE_DISABLE_FREE_MODELS=1");
                }
            }
        }
        assertEquals(0, JdkLocalAgentProcessRunner.activeShutdownHooks());
    }

    @Test
    void legacyCliVersionRejectionProducesStructuredDiagnosticsOverRealSubprocess() throws Exception {
        Path binDir = Files.createDirectories(temp.resolve("legacy-bin"));
        for (LocalAgentClient client : LocalAgentClient.values()) {
            installStub(binDir, client);
        }
        JdkLocalAgentProcessRunner realRunner = new JdkLocalAgentProcessRunner();
        LocalAgentProcessRunner stubbingRunner = (cmd, wd, env, stdin, timeout) -> {
            List<String> routed = new ArrayList<>(cmd);
            routed.set(0, binDir.resolve(cmd.getFirst()).toString());
            return realRunner.run(routed, wd, env, stdin, timeout);
        };
        LocalAgentService service = new LocalAgentService(cmd -> true, stubbingRunner);

        Path runDir = Files.createDirectories(temp.resolve("legacy-run"));
        LocalAgentRequest request = LocalAgentRequest.builder(
                        LocalAgentClient.COPILOT_CLI, LocalAgentMode.PLAN, "Explain failure")
                .workingDirectory(runDir)
                .environment(Map.of("LEGACY_FAIL", "1"))
                .timeout(Duration.ofSeconds(5))
                .build();

        LocalAgentResponse response = service.execute(request);

        assertEquals(LocalAgentStatus.FAILED, response.status());
        assertEquals(2, response.exitCode());
        assertTrue(response.stderr().contains("Invalid command format"), response.stderr());
        assertFalse(response.warnings().isEmpty(), "Expected structured unsupported-option warning.");
        assertTrue(response.warnings().getFirst().startsWith("[CLI_OPTION_UNSUPPORTED]"),
                response.warnings().toString());
        assertTrue(response.warnings().getFirst().contains("Copilot CLI"), response.warnings().toString());
        assertEquals(0, JdkLocalAgentProcessRunner.activeShutdownHooks());
    }

    private static void installStub(Path binDir, LocalAgentClient client) throws Exception {
        String script = switch (client) {
            case CODEX -> """
                    #!/usr/bin/env bash
                    set -euo pipefail
                    if [ "${LEGACY_FAIL:-0}" = "1" ]; then
                      echo "Error: Invalid command format: unknown option --sandbox" >&2
                      exit 2
                    fi
                    printf '%s\\n' "$@" > argv.log
                    cat > stdin.log
                    args=" $* "
                    if [[ "$args" == *" --sandbox workspace-write "* ]]; then
                      echo WRITTEN > write-probe.txt
                      echo WRITE_ALLOWED
                    elif [[ "$args" == *" --sandbox read-only "* ]]; then
                      echo READ_ONLY_OK
                    else
                      echo "missing sandbox flag: $*" >&2
                      exit 3
                    fi
                    """;
            case CLAUDE_CODE -> """
                    #!/usr/bin/env bash
                    set -euo pipefail
                    if [ "${LEGACY_FAIL:-0}" = "1" ]; then
                      echo "Error: Invalid command format: unknown option --permission-mode" >&2
                      exit 2
                    fi
                    printf '%s\\n' "$@" > argv.log
                    cat > stdin.log
                    args=" $* "
                    if [[ "$args" == *" --permission-mode acceptEdits "* ]]; then
                      echo WRITTEN > write-probe.txt
                      echo WRITE_ALLOWED
                    elif [[ "$args" == *" --permission-mode plan "* ]]; then
                      echo READ_ONLY_OK
                    else
                      echo "missing permission-mode flag: $*" >&2
                      exit 3
                    fi
                    """;
            case COPILOT_CLI -> """
                    #!/usr/bin/env bash
                    set -euo pipefail
                    if [ "${LEGACY_FAIL:-0}" = "1" ]; then
                      echo "Error: Invalid command format: unknown option --mode" >&2
                      exit 2
                    fi
                    printf '%s\\n' "$@" > argv.log
                    cat > stdin.log
                    args=" $* "
                    if [[ "$args" == *" --allow-tool=write "* ]] && [[ "$args" != *" --deny-tool=write "* ]]; then
                      echo WRITTEN > write-probe.txt
                      echo WRITE_ALLOWED
                    elif [[ "$args" == *" --deny-tool=write "* ]] && [[ "$args" == *" --deny-tool=shell "* ]]; then
                      echo READ_ONLY_OK
                    else
                      echo "missing tool policy flags: $*" >&2
                      exit 3
                    fi
                    """;
            case GROK -> """
                    #!/usr/bin/env bash
                    set -euo pipefail
                    if [ "${LEGACY_FAIL:-0}" = "1" ]; then
                      echo "Error: Invalid command format: unrecognized flag --permission-mode" >&2
                      exit 2
                    fi
                    printf '%s\\n' "$@" > argv.log
                    cat > stdin.log
                    args=" $* "
                    if [[ "$args" == *" --permission-mode acceptEdits "* ]]; then
                      echo WRITTEN > write-probe.txt
                      echo WRITE_ALLOWED
                    elif [[ "$args" == *" --permission-mode plan "* ]] || [[ "$args" == *" --tools read_file,grep,list_dir "* ]]; then
                      echo READ_ONLY_OK
                    else
                      echo "missing grok read-only flag: $*" >&2
                      exit 3
                    fi
                    """;
            case GEMINI -> """
                    #!/usr/bin/env bash
                    set -euo pipefail
                    if [ "${LEGACY_FAIL:-0}" = "1" ]; then
                      echo "Error: Invalid command format: unknown option --approval-mode" >&2
                      exit 2
                    fi
                    printf '%s\\n' "$@" > argv.log
                    cat > stdin.log
                    args=" $* "
                    if [[ "$args" == *" --sandbox "* ]] && [[ "$args" == *" --approval-mode auto_edit "* ]]; then
                      echo WRITTEN > write-probe.txt
                      echo WRITE_ALLOWED
                    elif [[ "$args" == *" --sandbox "* ]] && [[ "$args" == *" --approval-mode plan "* ]]; then
                      echo READ_ONLY_OK
                    else
                      echo "missing gemini sandbox/approval flag: $*" >&2
                      exit 3
                    fi
                    """;
            case OPENCODE -> """
                    #!/usr/bin/env bash
                    set -euo pipefail
                    if [ "${LEGACY_FAIL:-0}" = "1" ]; then
                      echo "Error: Invalid command format: unknown flag --agent" >&2
                      exit 2
                    fi
                    printf '%s\\n' "$@" > argv.log
                    cat > stdin.log
                    printf '%s' "${OPENCODE_DISABLE_FREE_MODELS:-}" > opencode-env.log
                    args=" $* "
                    if [[ "$args" == *" --agent build "* ]]; then
                      echo WRITTEN > write-probe.txt
                      echo WRITE_ALLOWED
                    elif [[ "$args" == *" --agent plan "* ]]; then
                      echo READ_ONLY_OK
                    else
                      echo "missing opencode agent flag: $*" >&2
                      exit 3
                    fi
                    """;
        };
        Path stub = binDir.resolve(client.executableName());
        Files.writeString(stub, script, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(stub, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    private record Scenario(LocalAgentMode mode, boolean allowSourceMutation, boolean expectWriteAllowed) {
    }
}
