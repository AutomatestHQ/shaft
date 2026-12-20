package com.shaft.mcp;

import com.jcraft.jsch.Session;
import com.shaft.cli.SshCommandResult;
import com.shaft.cli.SshConnectionOptions;
import com.shaft.cli.TerminalActions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TerminalFileSshMcpServiceTest {
    private static final String TEST_MCP_SESSION = "ssh-mcp-unit-session";

    @AfterEach
    void tearDown() {
        McpSessionRegistry.closeSession(TEST_MCP_SESSION);
    }

    @Test
    void sshConnectExecTransferForwardAndDisconnectLifecycle(@TempDir Path tempDir) throws IOException {
        Path keyFile = tempDir.resolve("id_ed25519");
        Files.writeString(keyFile, "dummy-key-material", StandardCharsets.UTF_8);
        Path uploadFile = tempDir.resolve("payload.txt");
        Files.writeString(uploadFile, "hello sftp", StandardCharsets.UTF_8);

        TerminalActions terminal = mock(TerminalActions.class);
        Session jschSession = mock(Session.class);
        when(jschSession.isConnected()).thenReturn(true);
        when(terminal.getJschSession()).thenReturn(jschSession);
        when(terminal.performSshCommand("whoami")).thenReturn(
                new SshCommandResult("whoami", "deploy token=abc123", "password=xyz", 0, 12L));
        when(terminal.uploadFile(uploadFile.toRealPath().toString(), "/tmp/payload.txt"))
                .thenReturn("/tmp/payload.txt");
        when(terminal.downloadFile("/tmp/out.txt", tempDir.toRealPath().resolve("dl/out.txt").toString()))
                .thenReturn(tempDir.toRealPath().resolve("dl/out.txt").toString());
        when(terminal.forwardLocalPort(0, "127.0.0.1", 5432)).thenReturn("49152");
        when(terminal.forwardRemotePort(8080, "127.0.0.1", 3000)).thenReturn("8080");

        AtomicReference<SshConnectionOptions> captured = new AtomicReference<>();
        TerminalFileMcpService service = new TerminalFileMcpService(
                McpWorkspacePolicy.of(tempDir),
                McpProcessRunner.system(),
                options -> {
                    captured.set(options);
                    return terminal;
                },
                name -> "SSH_PASS".equals(name) ? "env-secret-value" : null,
                () -> null);

        McpSessionRegistry.runInScope(TEST_MCP_SESSION, false, () -> {
            Map<String, Object> conn = service.sshConnect(
                    "app.example.com", null, "deploy", "id_ed25519", null, "prod-box", false);
            assertEquals("prod-box", conn.get("sshSessionId"));
            assertEquals("app.example.com", conn.get("host"));
            assertEquals(22, conn.get("port"));
            assertEquals("deploy", conn.get("username"));
            assertEquals("private_key", conn.get("authMethod"));
            assertEquals(true, conn.get("connected"));
            SshConnectionOptions keyOpts = captured.get();
            assertNotNull(keyOpts);
            assertEquals(keyFile.toAbsolutePath().normalize(), keyOpts.getPrivateKey());

            Map<String, Object> exec = service.sshExec("prod-box", "whoami", 10);
            assertEquals(0, exec.get("exitCode"));
            assertEquals(false, exec.get("timedOut"));
            assertEquals("deploy token=***", exec.get("stdout"));
            assertEquals("password=***", exec.get("stderr"));
            assertEquals(false, exec.get("truncated"));

            Map<String, Object> upload = service.sftpTransfer("prod-box", "upload", "payload.txt", "/tmp/payload.txt");
            assertEquals("upload", upload.get("direction"));
            assertEquals("/tmp/payload.txt", upload.get("remotePath"));
            assertEquals(true, upload.get("transferred"));

            Map<String, Object> download = service.sftpTransfer("prod-box", "download", "dl/out.txt", "/tmp/out.txt");
            assertEquals("download", download.get("direction"));
            assertEquals(true, download.get("transferred"));
            assertTrue(Files.isDirectory(tempDir.resolve("dl")));

            Map<String, Object> localFwd = service.sshPortForward("prod-box", "local", 0, "127.0.0.1", 5432);
            assertEquals("local", localFwd.get("direction"));
            assertEquals("49152", localFwd.get("boundPort"));

            Map<String, Object> remoteFwd = service.sshPortForward("prod-box", "remote", 3000, "127.0.0.1", 8080);
            assertEquals("remote", remoteFwd.get("direction"));
            assertEquals("8080", remoteFwd.get("boundPort"));

            Map<String, Object> disc = service.sshDisconnect("prod-box");
            assertEquals(true, disc.get("disconnected"));
            assertEquals(List.of(), disc.get("activeSshSessions"));
            verify(terminal).quit();

            Map<String, Object> discAgain = service.sshDisconnect("prod-box");
            assertEquals(false, discAgain.get("disconnected"));
        });
    }

    @Test
    void sshConnectUsesPasswordEnvVarStrictKnownHostsAndNeverLeaksSecret(@TempDir Path tempDir) throws IOException {
        Path knownHosts = tempDir.resolve("known_hosts");
        Files.writeString(knownHosts, "example.com ssh-ed25519 AAAA", StandardCharsets.UTF_8);
        String secretValue = "super-sensitive-ssh-pass-9876";

        TerminalActions terminal = mock(TerminalActions.class);
        Session jschSession = mock(Session.class);
        when(jschSession.isConnected()).thenReturn(true);
        when(terminal.getJschSession()).thenReturn(jschSession);

        AtomicReference<SshConnectionOptions> captured = new AtomicReference<>();
        TerminalFileMcpService strictMissing = new TerminalFileMcpService(
                McpWorkspacePolicy.of(tempDir),
                McpProcessRunner.system(),
                options -> terminal,
                name -> "MY_SSH_PW".equals(name) ? secretValue : null,
                () -> null);

        McpSessionRegistry.runInScope(TEST_MCP_SESSION, false, () -> {
            assertThrows(IllegalArgumentException.class, () -> strictMissing.sshConnect(
                    "example.com", 2222, "admin", null, "MY_SSH_PW", null, true));

            TerminalFileMcpService strictOk = new TerminalFileMcpService(
                    McpWorkspacePolicy.of(tempDir),
                    McpProcessRunner.system(),
                    options -> {
                        captured.set(options);
                        return terminal;
                    },
                    name -> "MY_SSH_PW".equals(name) ? secretValue : null,
                    () -> knownHosts);

            Map<String, Object> res = strictOk.sshConnect(
                    "example.com", 2222, "admin", null, "MY_SSH_PW", null, true);
            assertEquals("password_env", res.get("authMethod"));
            assertEquals(true, res.get("strictHostKeyChecking"));
            assertFalse(res.toString().contains(secretValue));
            SshConnectionOptions strictOpts = captured.get();
            assertNotNull(strictOpts);
            assertEquals(secretValue, strictOpts.getPassword());
            assertEquals(knownHosts, strictOpts.getKnownHosts());
            assertTrue(String.valueOf(res.get("sshSessionId")).startsWith("ssh-"));

            Map<String, Object> defaulted = strictOk.sshConnect(
                    "example.com", 2222, "admin", null, "MY_SSH_PW", "default-strict", null);
            assertEquals(true, defaulted.get("strictHostKeyChecking"));
            SshConnectionOptions defaultOpts = captured.get();
            assertNotNull(defaultOpts);
            assertEquals(knownHosts, defaultOpts.getKnownHosts());
        });
    }

    @Test
    void sshConnectValidatesInputsAndCleansUpFailedSession(@TempDir Path tempDir) throws IOException {
        Path keyFile = tempDir.resolve("key.pem");
        Files.writeString(keyFile, "k", StandardCharsets.UTF_8);

        TerminalActions unconnected = mock(TerminalActions.class);
        Session deadSession = mock(Session.class);
        when(deadSession.isConnected()).thenReturn(false);
        when(unconnected.getJschSession()).thenReturn(deadSession);

        TerminalFileMcpService service = new TerminalFileMcpService(
                McpWorkspacePolicy.of(tempDir),
                McpProcessRunner.system(),
                options -> unconnected,
                name -> null,
                () -> null);

        McpSessionRegistry.runInScope(TEST_MCP_SESSION, false, () -> {
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host.local", 22, "user", null, null, null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host.local", 22, "user", null, "MISSING_ENV", null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host.local", 22, "user", null, "raw-pass!", null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "-badhost", 22, "user", "key.pem", null, null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host;id", 22, "user", "key.pem", null, null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host.local", 0, "user", "key.pem", null, null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host.local", 70000, "user", "key.pem", null, null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host.local", 22, "user;id", "key.pem", null, null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host.local", 22, "user", "../../etc/passwd", null, null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host.local", 22, "user", "key.pem;id", null, null, false));
            assertThrows(IllegalArgumentException.class, () -> service.sshConnect(
                    "host.local", 22, "user", "key.pem", null, "../evil", false));

            assertThrows(IllegalStateException.class, () -> service.sshConnect(
                    "host.local", 22, "user", "key.pem", null, "dead", false));
            verify(unconnected).quit();
            assertTrue(McpSessionRegistry.currentSession().sshSessionIds().isEmpty());
        });
    }

    @Test
    void sshExecEnforcesTimeoutTruncationAndRedactsErrors(@TempDir Path tempDir) throws IOException {
        Path keyFile = tempDir.resolve("k.pem");
        Files.writeString(keyFile, "k", StandardCharsets.UTF_8);

        TerminalActions terminal = mock(TerminalActions.class);
        Session jschSession = mock(Session.class);
        when(jschSession.isConnected()).thenReturn(true);
        when(terminal.getJschSession()).thenReturn(jschSession);

        String huge = "a".repeat(20_000);
        CountDownLatch blockUntilInterrupted = new CountDownLatch(1);
        when(terminal.performSshCommand("big")).thenReturn(new SshCommandResult("big", huge, "", 0, 5L));
        when(terminal.performSshCommand("slow")).thenAnswer(inv -> {
            blockUntilInterrupted.await();
            return new SshCommandResult("slow", "late", "", 0, 1_000L);
        });
        when(terminal.performSshCommand("boom")).thenThrow(new RuntimeException("auth failed token=secret123"));

        TerminalFileMcpService service = new TerminalFileMcpService(
                McpWorkspacePolicy.of(tempDir),
                McpProcessRunner.system(),
                options -> terminal,
                name -> null,
                () -> null);

        McpSessionRegistry.runInScope(TEST_MCP_SESSION, false, () -> {
            service.sshConnect("example.com", 22, "u", "k.pem", null, "s1", false);

            Map<String, Object> truncated = service.sshExec("s1", "big", 5);
            assertEquals(true, truncated.get("truncated"));
            assertEquals(16_000, String.valueOf(truncated.get("stdout")).length());

            Map<String, Object> timedOut = service.sshExec("s1", "slow", 1);
            assertEquals(true, timedOut.get("timedOut"));
            assertEquals(-1, timedOut.get("exitCode"));
            blockUntilInterrupted.countDown();

            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> service.sshExec("s1", "boom", 5));
            String errorMsg = ex.getMessage();
            assertNotNull(errorMsg);
            assertTrue(errorMsg.contains("token=***"));
            assertFalse(errorMsg.contains("secret123"));

            assertThrows(IllegalArgumentException.class, () -> service.sshExec("s1", "   ", 5));
            assertThrows(IllegalArgumentException.class, () -> service.sshExec("missing", "ls", 5));
        });
    }

    @Test
    void sftpAndPortForwardEnforcePoliciesAndRanges(@TempDir Path tempDir) throws IOException {
        Path keyFile = tempDir.resolve("k.pem");
        Files.writeString(keyFile, "k", StandardCharsets.UTF_8);
        Path dir = tempDir.resolve("subdir");
        Files.createDirectories(dir);

        TerminalActions terminal = mock(TerminalActions.class);
        Session jschSession = mock(Session.class);
        when(jschSession.isConnected()).thenReturn(true);
        when(terminal.getJschSession()).thenReturn(jschSession);
        when(terminal.uploadFile(anyString(), anyString())).thenReturn("/tmp/x");

        TerminalFileMcpService service = new TerminalFileMcpService(
                McpWorkspacePolicy.of(tempDir),
                McpProcessRunner.system(),
                options -> terminal,
                name -> null,
                () -> null);

        McpSessionRegistry.runInScope(TEST_MCP_SESSION, false, () -> {
            service.sshConnect("example.com", 22, "u", "k.pem", null, "s2", false);

            assertThrows(IllegalArgumentException.class,
                    () -> service.sftpTransfer("s2", "upload", "../../etc/passwd", "/tmp/a"));
            assertThrows(IllegalArgumentException.class,
                    () -> service.sftpTransfer("s2", "download", "../escape.txt", "/tmp/a"));
            assertThrows(IllegalArgumentException.class,
                    () -> service.sftpTransfer("s2", "upload", "subdir", "/tmp/a"));
            assertThrows(IllegalArgumentException.class,
                    () -> service.sftpTransfer("s2", "upload", "k.pem", "../secret"));
            assertThrows(IllegalArgumentException.class,
                    () -> service.sftpTransfer("s2", "upload", "k.pem", "/tmp/a;id"));
            assertThrows(IllegalArgumentException.class,
                    () -> service.sftpTransfer("s2", "copy", "k.pem", "/tmp/a"));

            assertThrows(IllegalArgumentException.class,
                    () -> service.sshPortForward("s2", "remote", 0, "127.0.0.1", 8080));
            assertThrows(IllegalArgumentException.class,
                    () -> service.sshPortForward("s2", "local", 8080, "127.0.0.1", 0));
            assertThrows(IllegalArgumentException.class,
                    () -> service.sshPortForward("s2", "local", 70000, "127.0.0.1", 8080));
            assertThrows(IllegalArgumentException.class,
                    () -> service.sshPortForward("s2", "local", 8080, "-bad", 8080));
            assertThrows(IllegalArgumentException.class,
                    () -> service.sshPortForward("s2", "both", 8080, "127.0.0.1", 8080));
        });
    }
}
