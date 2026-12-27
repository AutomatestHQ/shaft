package com.shaft.mcp;

import com.shaft.capture.desktop.WaylandPipeWireFrameSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LinuxDisplayServerBridgeTest {

    private static McpProcessRunner recordingRunner(
            List<List<String>> recorded, List<Map<String, String>> envs, int exitCode, String stdout) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory, Map<String, String> environment, Duration timeout) {
                recorded.add(command);
                envs.add(environment == null ? Map.of() : Map.copyOf(environment));
                if (!command.isEmpty() && "import".equals(command.getFirst()) && exitCode == 0) {
                    try {
                        Files.write(Path.of(command.getLast()), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
                    } catch (IOException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
                return new ProcessResult(exitCode, stdout, "", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new IllegalStateException("spawn unused");
            }
        };
    }

    private static McpProcessRunner recordingRunner(List<List<String>> recorded, int exitCode, String stdout) {
        return recordingRunner(recorded, new ArrayList<>(), exitCode, stdout);
    }

    @Test
    void waylandPortalProviderCapturesFramePersistsRestoreTokenAndDispatchesInput(@TempDir Path tempDir) throws Exception {
        Path tokenFile = tempDir.resolve("restore-token");
        LinuxDisplayServerBridge.saveRestoreToken(tokenFile, "old-token-123");
        AtomicReference<String> seenToken = new AtomicReference<>();
        Map<String, Map<String, Object>> sent = new LinkedHashMap<>();
        byte[] fakePng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D};

        LinuxDisplayServerBridge.PortalProvider portal = new LinuxDisplayServerBridge.PortalProvider() {
            @Override
            public boolean isWayland() {
                return true;
            }

            @Override
            public Optional<String> createScreenCastSession(@Nullable String restoreToken) {
                seenToken.set(restoreToken);
                return Optional.of("/org/freedesktop/portal/desktop/session/s1");
            }

            @Override
            public Optional<String> currentRestoreToken() {
                return Optional.of("new-token-456");
            }

            @Override
            public byte[] captureFramePng(String sessionHandle) {
                return fakePng;
            }

            @Override
            public boolean sendInput(String action, Map<String, Object> payload) {
                sent.put(action, payload);
                return true;
            }
        };

        LinuxDisplayServerBridge bridge = new LinuxDisplayServerBridge(
                recordingRunner(new ArrayList<>(), 0, ""), tempDir, Map.of(), tokenFile, portal);

        assertTrue(bridge.isWaylandSession());
        assertArrayEquals(fakePng, bridge.captureScreenshotPng(":99"));
        assertEquals("old-token-123", seenToken.get());
        assertEquals("new-token-456", Files.readString(tokenFile, StandardCharsets.UTF_8));
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(tokenFile);
            assertEquals(PosixFilePermissions.fromString("rw-------"), perms);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX host filesystem.
        }

        assertEquals(new LinuxDisplayServerBridge.BridgeResult(true, "wayland-portal", ""),
                bridge.dispatchClick(100, 200, null));
        assertEquals(new LinuxDisplayServerBridge.BridgeResult(true, "wayland-portal", ""),
                bridge.dispatchType("hello", null));
        assertEquals(new LinuxDisplayServerBridge.BridgeResult(true, "wayland-portal", ""),
                bridge.dispatchHotkey("CTRL+C", null));
        assertEquals(Map.of("x", 100, "y", 200), sent.get("click"));
        assertEquals(Map.of("text", "hello"), sent.get("type"));
        assertEquals(Map.of("keys", "CTRL+C"), sent.get("hotkey"));
        assertThrows(IllegalArgumentException.class, () -> bridge.dispatchHotkey(" ", null));
    }

    @Test
    void restoreTokenRejectsSymlinksAndInvalidValuesAndGVariantEscapesBackslash(@TempDir Path tempDir) throws Exception {
        Path target = tempDir.resolve("real-target");
        Files.writeString(target, "original", StandardCharsets.UTF_8);
        Path link = tempDir.resolve("tok-link");
        try {
            Files.createSymbolicLink(link, target);
            assertThrows(IOException.class, () -> LinuxDisplayServerBridge.saveRestoreToken(link, "valid-token_1"));
            assertNull(LinuxDisplayServerBridge.loadRestoreToken(link));

            Path realDir = tempDir.resolve("real-dir");
            Files.createDirectories(realDir);
            Path realToken = realDir.resolve("restore-token");
            Files.writeString(realToken, "valid-token_2", StandardCharsets.UTF_8);
            Path symDir = tempDir.resolve("sym-dir");
            Files.createSymbolicLink(symDir, realDir);
            Path tokenViaSymDir = symDir.resolve("restore-token");
            assertThrows(IOException.class, () -> LinuxDisplayServerBridge.saveRestoreToken(tokenViaSymDir, "valid-token_3"));
            assertNull(LinuxDisplayServerBridge.loadRestoreToken(tokenViaSymDir));
            Path unnormalizedViaSymDir = symDir.resolve("sub").resolve("..").resolve("restore-token");
            assertThrows(IOException.class,
                    () -> LinuxDisplayServerBridge.saveRestoreToken(unnormalizedViaSymDir, "valid-token_4"));
            assertNull(LinuxDisplayServerBridge.loadRestoreToken(unnormalizedViaSymDir));

            Path nestedRealDir = realDir.resolve("nested");
            Files.createDirectories(nestedRealDir);
            Files.writeString(nestedRealDir.resolve("restore-token"), "valid-token_5", StandardCharsets.UTF_8);
            Path nestedViaSymAncestor = symDir.resolve("nested").resolve("restore-token");
            assertThrows(IOException.class,
                    () -> LinuxDisplayServerBridge.saveRestoreToken(nestedViaSymAncestor, "valid-token_6"));
            assertNull(LinuxDisplayServerBridge.loadRestoreToken(nestedViaSymAncestor));

            Path missingNestedViaSymAncestor = symDir.resolve("new-nested").resolve("restore-token");
            assertThrows(IOException.class,
                    () -> LinuxDisplayServerBridge.saveRestoreToken(missingNestedViaSymAncestor, "valid-token_7"));
            assertFalse(Files.exists(realDir.resolve("new-nested")));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX host without symlink support.
        }

        Path privateDir = tempDir.resolve("private-token-dir");
        Path privateToken = privateDir.resolve("restore-token");
        LinuxDisplayServerBridge.saveRestoreToken(privateToken, "owner-only-token");
        assertEquals("owner-only-token", LinuxDisplayServerBridge.loadRestoreToken(privateToken));
        try {
            assertEquals(PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(privateDir));
            assertEquals(PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(privateToken));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX host filesystem.
        }

        Path badFile = tempDir.resolve("bad-token");
        Files.writeString(badFile, "bad token with 'quote'", StandardCharsets.UTF_8);
        assertNull(LinuxDisplayServerBridge.loadRestoreToken(badFile));
        assertThrows(IllegalArgumentException.class,
                () -> LinuxDisplayServerBridge.saveRestoreToken(tempDir.resolve("x"), "bad'token"));
        assertThrows(IllegalArgumentException.class,
                () -> LinuxDisplayServerBridge.saveRestoreToken(tempDir.resolve("x"), "  "));

        String options = LinuxDisplayServerBridge.buildSessionOptions("h\\1'a", "tok\\2'b");
        assertTrue(options.contains("'h\\\\1\\'a'"));
        assertTrue(options.contains("'tok\\\\2\\'b'"));
        assertThrows(IllegalArgumentException.class,
                () -> LinuxDisplayServerBridge.buildSessionOptions("h1", "bad\ntoken"));
        assertThrows(IllegalArgumentException.class,
                () -> LinuxDisplayServerBridge.buildSessionOptions("h1\r", null));
        assertThrows(IllegalArgumentException.class,
                () -> LinuxDisplayServerBridge.buildSessionOptions("h1", "bad\u0000tok"));
    }

    @Test
    void systemPortalProviderClearsTokenRejectsRequestHandleAndTranslatesYdotoolChords(@TempDir Path tempDir) {
        List<List<String>> cmds = new ArrayList<>();
        AtomicReference<McpProcessRunner.ProcessResult> nextGdbus = new AtomicReference<>(
                new McpProcessRunner.ProcessResult(0,
                        "(objectpath '/org/freedesktop/portal/desktop/session/s1', {'restore_token': 'tok-1'})", "", false));
        McpProcessRunner runner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                cmds.add(command);
                if (!command.isEmpty() && "gdbus".equals(command.getFirst())) {
                    return nextGdbus.get();
                }
                if (!command.isEmpty() && "grim".equals(command.getFirst())) {
                    return new ProcessResult(127, "", "grim missing", false);
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };

        var provider = new LinuxDisplayServerBridge.SystemPortalProvider(
                runner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"));

        assertEquals(Optional.of("/org/freedesktop/portal/desktop/session/s1"),
                provider.createScreenCastSession(null));
        assertEquals(Optional.of("tok-1"), provider.currentRestoreToken());

        // Async Request handle must NOT be treated as an active Session handle, and stale token must be cleared.
        nextGdbus.set(new McpProcessRunner.ProcessResult(0,
                "(objectpath '/org/freedesktop/portal/desktop/request/1_2/t1',)", "", false));
        assertTrue(provider.createScreenCastSession("tok-1").isEmpty());
        assertTrue(provider.currentRestoreToken().isEmpty());
        assertTrue(provider.lastDiagnostic().contains("Request handle"));

        // Missing/failed grim reports honest diagnostic.
        assertEquals(0, provider.captureFramePng("/org/freedesktop/portal/desktop/session/s1").length);
        assertTrue(provider.lastDiagnostic().contains("grim"));

        // ydotool click & evdev chord translations + unmapped chord failure.
        assertTrue(provider.sendInput("click", Map.of("x", 42, "y", 84)));
        assertTrue(provider.sendInput("hotkey", Map.of("keys", "CTRL+C")));
        assertTrue(provider.sendInput("hotkey", Map.of("keys", "ALT+TAB")));
        assertTrue(provider.sendInput("hotkey", Map.of("keys", "ENTER")));
        assertFalse(provider.sendInput("hotkey", Map.of("keys", "CTRL+UNKNOWNKEY")));
        assertTrue(provider.lastDiagnostic().contains("Unmapped ydotool hotkey chord"));

        assertTrue(cmds.contains(List.of("ydotool", "mousemove", "--absolute", "-x", "42", "-y", "84")));
        assertTrue(cmds.contains(List.of("ydotool", "click", "0xC0")));
        assertTrue(cmds.contains(List.of("ydotool", "key", "29:1", "46:1", "46:0", "29:0")));
        assertTrue(cmds.contains(List.of("ydotool", "key", "56:1", "15:1", "15:0", "56:0")));
        assertTrue(cmds.contains(List.of("ydotool", "key", "28:1", "28:0")));
        assertFalse(provider.sendInput("unknown", Map.of()));
    }

    @Test
    void asyncPortalResponseRestoreTokenIsPersistedFromTheWaitEvidence(@TempDir Path tempDir) {
        McpProcessRunner runner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (!command.isEmpty() && "gdbus".equals(command.getFirst()) && command.contains("call")) {
                    return new ProcessResult(0,
                            "(objectpath '/org/freedesktop/portal/desktop/request/screencast',)", "", false);
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                return finishedProcess(
                        "/org/freedesktop/portal/desktop/request/screencast: "
                                + "org.freedesktop.portal.Request.Response (uint32 0, "
                                + "{'session_handle': <'/org/freedesktop/portal/desktop/session/async'>, "
                                + "'restore_token': <'tok-async'>})\n");
            }
        };
        var provider = new LinuxDisplayServerBridge.SystemPortalProvider(
                runner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"));
        assertEquals(Optional.of("/org/freedesktop/portal/desktop/session/async"),
                provider.createScreenCastSession(null));
        assertEquals(Optional.of("tok-async"), provider.currentRestoreToken());
    }

    @Test
    void pipeWireAutoDiscoveryCapturesWithoutEnvNodeIdOrGrimAndPersistsRestoreToken(@TempDir Path tempDir) throws Exception {
        List<List<String>> cmds = new ArrayList<>();
        byte[] fakePipeWirePng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A};
        McpProcessRunner runner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                cmds.add(command);
                if (!command.isEmpty() && "gdbus".equals(command.getFirst())) {
                    return new ProcessResult(0,
                            "(objectpath '/org/freedesktop/portal/desktop/session/pw1',)", "", false);
                }
                return new ProcessResult(127, "", "grim should not be invoked", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
        Map<String, String> waylandEnv = Map.of("XDG_SESSION_TYPE", "wayland");
        var provider = new LinuxDisplayServerBridge.SystemPortalProvider(
                runner, tempDir, waylandEnv,
                env -> new LinuxDisplayServerBridge.PipeWireCaptureResult(fakePipeWirePng, "pw-token-789"));
        Path tokenFile = tempDir.resolve("pw-restore-token");
        var bridge = new LinuxDisplayServerBridge(runner, tempDir, waylandEnv, tokenFile, provider);

        assertArrayEquals(fakePipeWirePng, bridge.captureScreenshotPng(null));
        assertEquals("pipewire", provider.lastCaptureBackend());
        assertEquals("pipewire", bridge.lastCaptureBackend());
        assertFalse(cmds.stream().anyMatch(c -> !c.isEmpty() && "grim".equals(c.getFirst())));
        assertEquals(Optional.of("pw-token-789"), provider.currentRestoreToken());
        assertEquals("pw-token-789", Files.readString(tokenFile, StandardCharsets.UTF_8));
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(tokenFile);
            assertEquals(PosixFilePermissions.fromString("rw-------"), perms);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX host filesystem.
        }
    }

    @Test
    void pipeWireEmptyResultFallsBackToGrimAndTracksBackendOrDiagnostic(@TempDir Path tempDir) {
        int[] grimExit = {0};
        McpProcessRunner runner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (!command.isEmpty() && "grim".equals(command.getFirst())) {
                    if (grimExit[0] == 0) {
                        writeFakePng(Path.of(command.getLast()));
                    }
                    return new ProcessResult(grimExit[0], "", "", false);
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
        var provider = new LinuxDisplayServerBridge.SystemPortalProvider(
                runner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"),
                env -> LinuxDisplayServerBridge.PipeWireCaptureResult.EMPTY);

        assertEquals(4, provider.captureFramePng("/org/freedesktop/portal/desktop/session/s1").length);
        assertEquals("grim", provider.lastCaptureBackend());

        grimExit[0] = 1;
        assertEquals(0, provider.captureFramePng("/org/freedesktop/portal/desktop/session/s1").length);
        assertEquals("", provider.lastCaptureBackend());
        assertTrue(provider.lastDiagnostic().contains("grim"));
    }

    @Test
    void defaultPipeWireBridgeSkipsLiveDbusWhenEnvironmentLacksBusAndRuntimeDir() {
        assertFalse(LinuxDisplayServerBridge.hasPortalBusEnv(null));
        assertFalse(LinuxDisplayServerBridge.hasPortalBusEnv(Map.of()));
        assertFalse(LinuxDisplayServerBridge.hasPortalBusEnv(Map.of("XDG_SESSION_TYPE", "wayland")));
        assertFalse(LinuxDisplayServerBridge.hasPortalBusEnv(
                Map.of("DBUS_SESSION_BUS_ADDRESS", "  ", "XDG_RUNTIME_DIR", "")));
        assertTrue(LinuxDisplayServerBridge.hasPortalBusEnv(
                Map.of("DBUS_SESSION_BUS_ADDRESS", "unix:path=/run/user/1000/bus")));
        assertTrue(LinuxDisplayServerBridge.hasPortalBusEnv(Map.of("XDG_RUNTIME_DIR", "/run/user/1000")));

        var skipped = LinuxDisplayServerBridge.captureWithDefaultPipeWire(Map.of("XDG_SESSION_TYPE", "wayland"));
        assertEquals(0, skipped.png().length);
        assertNull(skipped.restoreToken());
    }

    @Test
    void captureFromDiscoveryAndPipeWireCaptureResultHandleAllBranches() {
        var nullNode = new WaylandPipeWireFrameSource.ScreenCastDiscovery("/s/1", null, "t0", false);
        assertEquals(0, LinuxDisplayServerBridge.captureFromDiscovery(nullNode, id -> new byte[]{1}).png().length);

        var badNode = new WaylandPipeWireFrameSource.ScreenCastDiscovery("/s/1", "abc", "t0", false);
        assertEquals(0, LinuxDisplayServerBridge.captureFromDiscovery(badNode, id -> new byte[]{1}).png().length);

        var goodNode = new WaylandPipeWireFrameSource.ScreenCastDiscovery("/s/1", "42", "tok-pw", false);
        assertEquals(0, LinuxDisplayServerBridge.captureFromDiscovery(goodNode, id -> new byte[0]).png().length);
        assertEquals(0, LinuxDisplayServerBridge.captureFromDiscovery(goodNode, id -> null).png().length);

        byte[] sample = new byte[]{1, 2, 3, 4};
        var captured = LinuxDisplayServerBridge.captureFromDiscovery(goodNode, id -> sample);
        sample[0] = 9;
        assertEquals(1, captured.png()[0]);
        assertEquals("tok-pw", captured.restoreToken());
        byte[] copy = captured.png();
        copy[1] = 8;
        assertEquals(2, captured.png()[1]);

        var nullPng = new LinuxDisplayServerBridge.PipeWireCaptureResult(null, null);
        assertEquals(0, nullPng.png().length);
        assertNull(nullPng.restoreToken());
        var emptyPng = new LinuxDisplayServerBridge.PipeWireCaptureResult(new byte[0], "t");
        assertEquals(0, emptyPng.png().length);
        assertEquals("t", emptyPng.restoreToken());
    }

    @Test
    void restoreTokenAcceptsBase64RejectsOversizedAndSkipsUpdateOnEmptyPipeWirePng(@TempDir Path tempDir)
            throws Exception {
        Path tokenFile = tempDir.resolve("base64-token");
        String base64Token = "tok+abc/def==";
        LinuxDisplayServerBridge.saveRestoreToken(tokenFile, base64Token);
        assertEquals(base64Token, LinuxDisplayServerBridge.loadRestoreToken(tokenFile));
        try {
            assertEquals(PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(tokenFile));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX host filesystem.
        }

        String tooLong = "a".repeat(1025);
        assertThrows(IllegalArgumentException.class,
                () -> LinuxDisplayServerBridge.saveRestoreToken(tokenFile, tooLong));
        Path oversizedFile = tempDir.resolve("oversized-token");
        Files.writeString(oversizedFile, tooLong, StandardCharsets.UTF_8);
        assertNull(LinuxDisplayServerBridge.loadRestoreToken(oversizedFile));

        McpProcessRunner runner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (!command.isEmpty() && "gdbus".equals(command.getFirst())) {
                    return new ProcessResult(0,
                            "(objectpath '/org/freedesktop/portal/desktop/session/s1', "
                                    + "{'restore_token': <'" + base64Token + "'>})", "", false);
                }
                return new ProcessResult(127, "", "grim unavailable", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
        var provider = new LinuxDisplayServerBridge.SystemPortalProvider(
                runner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"),
                env -> new LinuxDisplayServerBridge.PipeWireCaptureResult(new byte[0], "stale-empty-token"));
        assertEquals(Optional.of("/org/freedesktop/portal/desktop/session/s1"),
                provider.createScreenCastSession(null));
        assertEquals(Optional.of(base64Token), provider.currentRestoreToken());
        assertEquals(0, provider.captureFramePng("/org/freedesktop/portal/desktop/session/s1").length);
        assertEquals(Optional.of(base64Token), provider.currentRestoreToken());

        McpProcessRunner oversizedRunner = recordingRunner(new ArrayList<>(), 0,
                "(objectpath '/org/freedesktop/portal/desktop/session/s2', "
                        + "{'restore_token': <'" + tooLong + "'>})");
        var oversizedProvider = new LinuxDisplayServerBridge.SystemPortalProvider(
                oversizedRunner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"));
        assertEquals(Optional.of("/org/freedesktop/portal/desktop/session/s2"),
                oversizedProvider.createScreenCastSession(null));
        assertTrue(oversizedProvider.currentRestoreToken().isEmpty());
    }

    @Test
    void systemPortalProviderHandlesNodeIdOverridesAndNullOrTokenlessPipeWireResults(@TempDir Path tempDir) {
        McpProcessRunner grimRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (!command.isEmpty() && "grim".equals(command.getFirst())) {
                    writeFakePng(Path.of(command.getLast()));
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };

        // Huge numeric node id overflows Long in capturePipeWirePng and falls back to grim without spawning gst-launch.
        var numericProvider = new LinuxDisplayServerBridge.SystemPortalProvider(
                grimRunner, tempDir,
                Map.of("XDG_SESSION_TYPE", "wayland", "SHAFT_PIPEWIRE_NODE_ID", "999999999999999999999"),
                env -> {
                    throw new AssertionError("bridge must not run when numeric SHAFT_PIPEWIRE_NODE_ID is set");
                });
        assertEquals(4, numericProvider.captureFramePng("/s/1").length);
        assertEquals("grim", numericProvider.lastCaptureBackend());

        // Non-numeric non-blank node id skips bridge and falls back to grim.
        var nonNumericProvider = new LinuxDisplayServerBridge.SystemPortalProvider(
                grimRunner, tempDir,
                Map.of("XDG_SESSION_TYPE", "wayland", "SHAFT_PIPEWIRE_NODE_ID", "not-numeric"),
                env -> {
                    throw new AssertionError("bridge must not run when non-numeric SHAFT_PIPEWIRE_NODE_ID is set");
                });
        assertEquals(4, nonNumericProvider.captureFramePng("/s/1").length);
        assertEquals("grim", nonNumericProvider.lastCaptureBackend());

        // Blank node id delegates to bridge; null result falls back to grim.
        var nullResultProvider = new LinuxDisplayServerBridge.SystemPortalProvider(
                grimRunner, tempDir,
                Map.of("XDG_SESSION_TYPE", "wayland", "SHAFT_PIPEWIRE_NODE_ID", "   "),
                env -> null);
        assertEquals(4, nullResultProvider.captureFramePng("/s/1").length);
        assertEquals("grim", nullResultProvider.lastCaptureBackend());

        byte[] pwPng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D};
        var nullTokenProvider = new LinuxDisplayServerBridge.SystemPortalProvider(
                grimRunner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"),
                env -> new LinuxDisplayServerBridge.PipeWireCaptureResult(pwPng, null));
        assertArrayEquals(pwPng, nullTokenProvider.captureFramePng("/s/1"));
        assertEquals("pipewire", nullTokenProvider.lastCaptureBackend());
        assertTrue(nullTokenProvider.currentRestoreToken().isEmpty());

        var blankTokenProvider = new LinuxDisplayServerBridge.SystemPortalProvider(
                grimRunner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"),
                env -> new LinuxDisplayServerBridge.PipeWireCaptureResult(pwPng, "   "));
        assertArrayEquals(pwPng, blankTokenProvider.captureFramePng("/s/1"));
        assertEquals("pipewire", blankTokenProvider.lastCaptureBackend());
        assertTrue(blankTokenProvider.currentRestoreToken().isEmpty());
    }

    private static Process finishedProcess(String stdout) {
        return new Process() {
            private final java.io.ByteArrayInputStream input = new java.io.ByteArrayInputStream(
                    stdout.getBytes(StandardCharsets.UTF_8));

            @Override public java.io.OutputStream getOutputStream() { return java.io.OutputStream.nullOutputStream(); }
            @Override public java.io.InputStream getInputStream() { return input; }
            @Override public java.io.InputStream getErrorStream() { return java.io.InputStream.nullInputStream(); }
            @Override public int waitFor() { return 0; }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() { }
            @Override public boolean isAlive() { return false; }
        };
    }

    @Test
    void waylandMissingYdotoolReportsHonestFailureWithoutLeakingText(@TempDir Path tempDir) {
        List<List<String>> cmds = new ArrayList<>();
        Map<String, String> waylandEnv = Map.of("XDG_SESSION_TYPE", "wayland", "WAYLAND_DISPLAY", "wayland-0");
        LinuxDisplayServerBridge bridge = new LinuxDisplayServerBridge(
                recordingRunner(cmds, 127, ""), tempDir, waylandEnv, tempDir.resolve("tok"));

        assertTrue(bridge.isWaylandSession());
        var click = bridge.dispatchClick(10, 20, null);
        assertFalse(click.ok());
        assertEquals("wayland-ydotool", click.backend());
        assertTrue(click.diagnostic().contains("ydotool"));

        var typed = bridge.dispatchType("SuperSecretPassword!", null);
        assertFalse(typed.ok());
        assertFalse(typed.diagnostic().contains("SuperSecretPassword!"));
    }

    @Test
    void x11FallbackUsesImportAndXdotoolWithOptionTerminatorAndFormatsChords(@TempDir Path tempDir) {
        List<List<String>> cmds = new ArrayList<>();
        Map<String, String> x11Env = Map.of("XDG_SESSION_TYPE", "x11");
        LinuxDisplayServerBridge bridge = new LinuxDisplayServerBridge(
                recordingRunner(cmds, 0, ""), tempDir, x11Env, tempDir.resolve("tok"));

        assertFalse(bridge.isWaylandSession());
        assertTrue(bridge.captureScreenshotPng(":99").length > 0);
        assertTrue(bridge.dispatchClick(15, 25, ":99").ok());
        assertTrue(bridge.dispatchType("hi", ":99").ok());
        assertTrue(bridge.dispatchHotkey("CTRL+ALT+C", ":99").ok());

        assertEquals("import", cmds.get(0).getFirst());
        assertEquals(List.of("xdotool", "mousemove", "--", "15", "25", "click", "1"), cmds.get(1));
        assertEquals(List.of("xdotool", "type", "--clearmodifiers", "--", "hi"), cmds.get(2));
        assertEquals(List.of("xdotool", "key", "--", "Control_L+Alt_L+c"), cmds.get(3));
        assertTrue(LinuxDisplayServerBridge.isWaylandEnvironment(Map.of("WAYLAND_DISPLAY", "wayland-1")));
        assertFalse(LinuxDisplayServerBridge.isWaylandEnvironment(Map.of("XDG_SESSION_TYPE", "x11")));
    }

    @Test
    void desktopMcpServiceHardensWindowsPsEnvOsGateRedactionWaylandFallbackAndXvfbPriority(@TempDir Path tempDir) {
        List<List<String>> cmds = new ArrayList<>();
        List<Map<String, String>> envs = new ArrayList<>();
        McpWorkspacePolicy policy = McpWorkspacePolicy.of(tempDir);
        LinuxDisplayServerBridge x11Bridge = new LinuxDisplayServerBridge(
                recordingRunner(cmds, envs, 0, ""), tempDir, Map.of("XDG_SESSION_TYPE", "x11"), tempDir.resolve("tok"));
        List<Map<String, Object>> winEntries = new ArrayList<>();
        Map<String, Object> nullTitleEntry = new HashMap<>();
        nullTitleEntry.put("title", null);
        nullTitleEntry.put("name", "Fallback Name");
        winEntries.add(nullTitleEntry);
        winEntries.add(Map.of("title", "   ", "name", "Blank Title Fallback"));
        winEntries.add(Map.of("title", "Notepad - Live", "name", "Ignored"));

        DesktopMcpService service = new DesktopMcpService(
                policy,
                recordingRunner(cmds, envs, 0, ""),
                null,
                x11Bridge,
                () -> winEntries);

        String prevOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Linux");
            McpSessionRegistry.session("desk-nostub").replaceElementRefs(Map.of(
                    "@e1", new McpSessionContext.ElementRefEntry("@e1", "button", "OK", "", "", "ACCESSIBILITY_ID", "OK"),
                    "@e2", new McpSessionContext.ElementRefEntry("@e2", "button", "Submit", "bounds=10,20,100,40", "", "ACCESSIBILITY_ID", "Submit"),
                    "@e3", new McpSessionContext.ElementRefEntry("@e3", "password", "[REDACTED]", "", "", "ACCESSIBILITY_ID", "[REDACTED]"),
                    "@e4", new McpSessionContext.ElementRefEntry("@e4", "button", "Save\u2019;calc", "", "", "ACCESSIBILITY_ID", "Save")),
                    "h", "@e1");

            Map<String, Object> noBounds = service.clickDesktop("@e1", null, null, "desk-nostub");
            assertEquals(false, noBounds.get("clicked"));
            assertEquals("a11y-ref", noBounds.get("mode"));
            assertTrue(String.valueOf(noBounds.get("diagnostic")).contains("no bounding box"));

            Map<String, Object> withBounds = service.clickDesktop("@e2", null, null, "desk-nostub");
            assertEquals(true, withBounds.get("clicked"));
            assertEquals(60, withBounds.get("x"));
            assertEquals(40, withBounds.get("y"));
            assertEquals(List.of("xdotool", "mousemove", "--", "60", "40", "click", "1"), cmds.getLast());

            // Windows: title->name fallback, zero PS interpolation (curly quotes safe), env SHAFT_INPUT, SendKeys escapes, [REDACTED] refused.
            System.setProperty("os.name", "Windows 11");
            Map<String, Object> winList = service.listWindows("desk-nostub");
            assertEquals(List.of("Fallback Name", "Blank Title Fallback", "Notepad - Live"), winList.get("windows"));

            String curlyInput = "a+b'c\u2018\u2019\u201A\u201B{}()^%~[]\n";
            Map<String, Object> winType = service.typeText(curlyInput, "desk-nostub");
            assertEquals(true, winType.get("typed"));
            assertEquals("windows-sendkeys", winType.get("backend"));
            assertFalse(String.join(" ", cmds.getLast()).contains("\u2019"));
            assertFalse(String.join(" ", cmds.getLast()).contains("a{+}b"));
            assertTrue(String.join(" ", cmds.getLast()).contains("$env:SHAFT_INPUT"));
            assertEquals("a{+}b'c\u2018\u2019\u201A\u201B{{}{}}{(}{)}{^}{%}{~}{[}{]}{ENTER}",
                    envs.getLast().get(DesktopOsInputBridge.POWERSHELL_INPUT_ENV));

            Map<String, Object> winHotkey = service.sendHotkey("meta+shift+F4", "desk-nostub");
            assertEquals(true, winHotkey.get("dispatched"));
            assertEquals("^+{F4}", envs.getLast().get(DesktopOsInputBridge.POWERSHELL_INPUT_ENV));
            assertEquals("^c", DesktopOsInputBridge.formatWindowsSendKeysChord("ctrl+C"));
            assertEquals("%{F4}", DesktopOsInputBridge.formatWindowsSendKeysChord("ALT+f4"));
            assertEquals("^{+}", DesktopOsInputBridge.formatWindowsSendKeysChord("CTRL++"));
            assertEquals("^l", DesktopOsInputBridge.formatWindowsSendKeysChord("WIN+L"));
            assertEquals("^k", DesktopOsInputBridge.formatWindowsSendKeysChord("CMD+K"));

            int cmdCountBeforeRedacted = cmds.size();
            Map<String, Object> refused = service.clickDesktop("@e3", null, null, "desk-nostub");
            assertEquals(false, refused.get("clicked"));
            assertTrue(String.valueOf(refused.get("diagnostic")).contains("redacted"));
            assertEquals(cmdCountBeforeRedacted, cmds.size());

            Map<String, Object> uiaCurly = service.clickDesktop("@e4", null, null, "desk-nostub");
            assertEquals(true, uiaCurly.get("clicked"));
            assertFalse(String.join(" ", cmds.getLast()).contains("Save\u2019;calc"));
            assertTrue(String.join(" ", cmds.getLast()).contains("GetForegroundWindow"));
            assertEquals("Save\u2019;calc", envs.getLast().get(DesktopOsInputBridge.POWERSHELL_INPUT_ENV));

            // Unknown OS returns honest unsupported-os diagnostic.
            System.setProperty("os.name", "FreeBSD");
            assertEquals(false, service.typeText("hi", "desk-nostub").get("typed"));
            assertEquals("unsupported-os", service.typeText("hi", "desk-nostub").get("backend"));
            assertEquals(false, service.sendHotkey("CTRL+C", "desk-nostub").get("dispatched"));
            assertEquals("unsupported-os", service.sendHotkey("CTRL+C", "desk-nostub").get("backend"));
            assertEquals(false, service.clickDesktop("@e1", null, null, "desk-nostub").get("clicked"));
            assertTrue(String.valueOf(service.listWindows("desk-nostub").get("note")).contains("Unsupported operating system"));
        } finally {
            System.setProperty("os.name", prevOs);
            McpSessionRegistry.closeSession("desk-nostub");
        }
    }

    private static McpProcessRunner waylandAtspiRunner(List<List<String>> cmds) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                cmds.add(command);
                return handleAtspiOrImportCommand(command);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
    }

    private static McpProcessRunner.ProcessResult handleAtspiOrImportCommand(List<String> command) {
        if (!command.isEmpty() && "gdbus".equals(command.getFirst())) {
            if (command.contains("org.a11y.atspi.Accessible.GetChildren")) {
                return new McpProcessRunner.ProcessResult(0,
                        "([(':1.10', objectpath '/org/a11y/atspi/accessible/1'), (':1.11', objectpath '/org/a11y/atspi/accessible/2')],)",
                        "", false);
            }
            String title = command.contains("/org/a11y/atspi/accessible/1") ? "Firefox" : "Terminal";
            return new McpProcessRunner.ProcessResult(0, "(<'" + title + "'>,) ", "", false);
        }
        if (!command.isEmpty() && "import".equals(command.getFirst())) {
            writeFakePng(Path.of(command.getLast()));
        }
        return new McpProcessRunner.ProcessResult(0, "", "", false);
    }

    private static void writeFakePng(Path target) {
        try {
            Files.write(target, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static LinuxDisplayServerBridge trackingWaylandBridge(
            McpProcessRunner runner, Path tempDir, AtomicReference<Boolean> waylandCalled) {
        return new LinuxDisplayServerBridge(
                runner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"), tempDir.resolve("tok"),
                new LinuxDisplayServerBridge.PortalProvider() {
                    @Override public boolean isWayland() { return true; }
                    @Override public Optional<String> createScreenCastSession(@Nullable String restoreToken) {
                        waylandCalled.set(true);
                        return Optional.empty();
                    }
                    @Override public byte[] captureFramePng(String sessionHandle) {
                        waylandCalled.set(true);
                        return new byte[0];
                    }
                    @Override public boolean sendInput(String action, Map<String, Object> payload) {
                        waylandCalled.set(true);
                        return false;
                    }
                });
    }

    @Test
    void waylandListWindowsAvoidsRawTuplesAndFallsBackToWmctrl(@TempDir Path tempDir) {
        McpProcessRunner runner = waylandAtspiRunner(new ArrayList<>());
        LinuxDisplayServerBridge waylandBridge = trackingWaylandBridge(runner, tempDir, new AtomicReference<>(false));
        DesktopMcpService service = new DesktopMcpService(
                McpWorkspacePolicy.of(tempDir), runner, null, waylandBridge, List::of);
        String prevOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Linux");
            Map<String, Object> listed = service.listWindows("wl-sess-list");
            assertEquals(List.of("Firefox", "Terminal"), listed.get("windows"));
            assertFalse(String.valueOf(listed.get("windows")).contains("objectpath"));
        } finally {
            System.setProperty("os.name", prevOs);
            McpSessionRegistry.closeSession("wl-sess-list");
        }

        McpProcessRunner fallbackRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                if (!command.isEmpty() && "gdbus".equals(command.getFirst())) {
                    return new ProcessResult(0, "([(objectpath '/org/a11y/atspi/accessible/1')],)", "", false);
                }
                if (!command.isEmpty() && "wmctrl".equals(command.getFirst())) {
                    return new ProcessResult(0, "0x01 0 host XWayland App\n", "", false);
                }
                return new ProcessResult(1, "", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
        List<String> fallbackWins = new ArrayList<>();
        new DesktopOsInputBridge(McpWorkspacePolicy.of(tempDir), fallbackRunner, List::of)
                .collectLinuxWindows(fallbackWins, true, null);
        assertEquals(List.of("0x01 0 host XWayland App"), fallbackWins);
    }

    @Test
    void xvfbDisplayBeatsWaylandForScreenshotAndInput(@TempDir Path tempDir) {
        List<List<String>> cmds = new ArrayList<>();
        McpProcessRunner runner = waylandAtspiRunner(cmds);
        AtomicReference<Boolean> waylandCalled = new AtomicReference<>(false);
        LinuxDisplayServerBridge waylandBridge = trackingWaylandBridge(runner, tempDir, waylandCalled);
        DesktopMcpService service = new DesktopMcpService(
                McpWorkspacePolicy.of(tempDir), runner, null, waylandBridge, List::of);
        String prevOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Linux");
            McpSessionRegistry.session("wl-sess-xvfb").setXvfb(":199", null);
            assertEquals(true, service.screenshot(null, "wl-sess-xvfb").get("captured"));
            assertEquals(true, service.clickDesktop(null, 5, 6, "wl-sess-xvfb").get("clicked"));
            assertEquals(true, service.typeText("ok", "wl-sess-xvfb").get("typed"));
            assertEquals(true, service.sendHotkey("CTRL+C", "wl-sess-xvfb").get("dispatched"));
            assertFalse(waylandCalled.get(), "Wayland path must not run when session.xvfbDisplay() is set");
            assertTrue(cmds.stream().anyMatch(c -> "import".equals(c.getFirst())));
            assertTrue(cmds.stream().anyMatch(c -> "xdotool".equals(c.getFirst()) && "mousemove".equals(c.get(1))));
        } finally {
            System.setProperty("os.name", prevOs);
            McpSessionRegistry.closeSession("wl-sess-xvfb");
        }
    }

    private static McpProcessRunner throwingRunner(RuntimeException ex) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                throw ex;
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
    }

    private static LinuxDisplayServerBridge.PortalProvider stubPortal(
            Optional<String> handle, Optional<String> restoreToken, byte @Nullable [] frame,
            boolean sendOk, String diag) {
        return new LinuxDisplayServerBridge.PortalProvider() {
            @Override public boolean isWayland() { return true; }
            @Override public Optional<String> createScreenCastSession(@Nullable String rt) { return handle; }
            @Override public Optional<String> currentRestoreToken() { return restoreToken; }
            @Override public byte[] captureFramePng(String sessionHandle) { return frame; }
            @Override public boolean sendInput(String action, Map<String, Object> payload) { return sendOk; }
            @Override public String lastDiagnostic() { return diag; }
        };
    }

    @Test
    void defaultConstructorAndPortalProviderDefaultMethodsWork() {
        LinuxDisplayServerBridge bridge = new LinuxDisplayServerBridge();
        assertEquals("", bridge.lastDiagnostic());
        assertThrows(NullPointerException.class, () -> bridge.dispatchType(null, null));

        LinuxDisplayServerBridge.PortalProvider defaults = new LinuxDisplayServerBridge.PortalProvider() {
            @Override public boolean isWayland() { return true; }
            @Override public Optional<String> createScreenCastSession(@Nullable String rt) { return Optional.empty(); }
            @Override public byte[] captureFramePng(String sessionHandle) { return new byte[0]; }
            @Override public boolean sendInput(String action, Map<String, Object> payload) { return false; }
        };
        assertTrue(defaults.currentRestoreToken().isEmpty());
        assertEquals("", defaults.lastDiagnostic());
        assertEquals("", defaults.lastCaptureBackend());
    }

    @Test
    void x11CaptureAndCommandsRecordDiagnosticsOnFailureAndException(@TempDir Path tempDir) {
        List<List<String>> cmds = new ArrayList<>();
        LinuxDisplayServerBridge failBridge = new LinuxDisplayServerBridge(
                recordingRunner(cmds, 2, ""), tempDir, Map.of("XDG_SESSION_TYPE", "x11"), tempDir.resolve("tok"));
        assertEquals(0, failBridge.captureX11Png(":99").length);
        assertTrue(failBridge.lastDiagnostic().contains("exit 2"));
        assertEquals(0, failBridge.captureX11Png(null).length);
        assertTrue(failBridge.lastDiagnostic().contains("exit 2"));
        var failClick = failBridge.dispatchX11Click(1, 2, "");
        assertFalse(failClick.ok());
        assertTrue(failClick.diagnostic().contains("exit 2"));
        var failType = failBridge.dispatchX11Type("secret", null);
        assertFalse(failType.ok());
        assertFalse(failType.diagnostic().contains("secret"));

        LinuxDisplayServerBridge boomBridge = new LinuxDisplayServerBridge(
                throwingRunner(new IllegalStateException("no binary")),
                tempDir, Map.of("XDG_SESSION_TYPE", "x11"), tempDir.resolve("tok"));
        assertEquals(0, boomBridge.captureX11Png(":99").length);
        assertTrue(boomBridge.lastDiagnostic().contains("unavailable"));
        var boomHotkey = boomBridge.dispatchX11Hotkey("CTRL+C", ":99");
        assertFalse(boomHotkey.ok());
        assertTrue(boomHotkey.diagnostic().contains("IllegalStateException"));
    }

    @Test
    void waylandCaptureAndDispatchHandleBlankAndNonBlankProviderDiagnostics(@TempDir Path tempDir) {
        Path tok = tempDir.resolve("nested/tok");
        var emptyHandleBlankDiag = new LinuxDisplayServerBridge(
                recordingRunner(new ArrayList<>(), 0, ""), tempDir, null, tok,
                stubPortal(Optional.empty(), Optional.empty(), new byte[0], false, ""));
        assertEquals(0, emptyHandleBlankDiag.captureScreenshotPng(null).length);
        assertTrue(emptyHandleBlankDiag.lastDiagnostic().contains("could not be established"));
        assertTrue(emptyHandleBlankDiag.dispatchHotkey("CTRL+C", null).diagnostic().contains("Wayland hotkey"));

        var blankHandleWithDiag = new LinuxDisplayServerBridge(
                recordingRunner(new ArrayList<>(), 0, ""), tempDir, Map.of(), tok,
                stubPortal(Optional.of("   "), Optional.empty(), new byte[0], false, "portal denied"));
        assertEquals(0, blankHandleWithDiag.captureScreenshotPng(null).length);
        assertEquals("portal denied", blankHandleWithDiag.lastDiagnostic());
        assertEquals("portal denied", blankHandleWithDiag.dispatchClick(1, 2, null).diagnostic());

        var emptyFrameBlankDiag = new LinuxDisplayServerBridge(
                recordingRunner(new ArrayList<>(), 0, ""), tempDir, Map.of(), tok,
                stubPortal(Optional.of("/s/1"), Optional.of("bad'token"), new byte[0], false, ""));
        assertEquals(0, emptyFrameBlankDiag.captureScreenshotPng(null).length);
        assertTrue(emptyFrameBlankDiag.lastDiagnostic().contains("no image bytes"));

        var nullFrameWithDiag = new LinuxDisplayServerBridge(
                recordingRunner(new ArrayList<>(), 0, ""), tempDir, Map.of(), tok,
                stubPortal(Optional.of("/s/1"), Optional.of("   "), null, false, "pipewire error"));
        assertEquals(0, nullFrameWithDiag.captureScreenshotPng(null).length);
        assertEquals("pipewire error", nullFrameWithDiag.lastDiagnostic());
    }

    @Test
    void restoreTokenEnvOptionsAndChordTranslatorsCoverEdgeCases(@TempDir Path tempDir) throws Exception {
        Path nested = tempDir.resolve("a/b/restore-token");
        LinuxDisplayServerBridge.saveRestoreToken(nested, "tok_123:a.b-c");
        assertEquals("tok_123:a.b-c", LinuxDisplayServerBridge.loadRestoreToken(nested));
        assertNull(LinuxDisplayServerBridge.loadRestoreToken(tempDir.resolve("missing")));
        assertNull(LinuxDisplayServerBridge.loadRestoreToken(tempDir));
        assertThrows(IllegalArgumentException.class,
                () -> LinuxDisplayServerBridge.saveRestoreToken(nested, null));

        assertFalse(LinuxDisplayServerBridge.buildSessionOptions("h1", "   ").contains("restore_token"));
        assertThrows(IllegalArgumentException.class,
                () -> LinuxDisplayServerBridge.escapeGVariantString("x\u007Fy"));

        assertFalse(LinuxDisplayServerBridge.isWaylandEnvironment(Map.of()));
        assertFalse(LinuxDisplayServerBridge.isWaylandEnvironment(Map.of("XDG_SESSION_TYPE", "  ", "WAYLAND_DISPLAY", "  ")));
        assertTrue(LinuxDisplayServerBridge.isWaylandEnvironment(Map.of("XDG_SESSION_TYPE", "wayland")));
        assertTrue(LinuxDisplayServerBridge.isWaylandEnvironment(Map.of("XDG_SESSION_TYPE", "x11", "WAYLAND_DISPLAY", "wayland-0")));

        assertEquals("Control_L+Control_L+Alt_L+Shift_L+Super_L+Super_L+Super_L+Super_L+a+Return",
                LinuxDisplayServerBridge.formatXdotoolChord("ctrl+control+alt+shift+meta+super+win+cmd++A+Return"));

        assertTrue(LinuxDisplayServerBridge.translateYdotoolKeyArgs(null).isEmpty());
        assertTrue(LinuxDisplayServerBridge.translateYdotoolKeyArgs("   ").isEmpty());
        assertTrue(LinuxDisplayServerBridge.translateYdotoolKeyArgs("CTRL+NOPE").isEmpty());
        assertEquals(Optional.of(List.of("29:1", "13:1", "13:0", "29:0")),
                LinuxDisplayServerBridge.translateYdotoolKeyArgs("CTRL++"));
        assertEquals(Optional.of(List.of("13:1", "13:0")),
                LinuxDisplayServerBridge.translateYdotoolKeyArgs("++"));
        assertEquals(Optional.of(List.of("29:1", "30:1", "30:0", "29:0")),
                LinuxDisplayServerBridge.translateYdotoolKeyArgs("CTRL+ +A"));
    }

    @Test
    void systemPortalProviderHandlesExitErrorsBlankStdoutUnrecognizedAndGrimSuccess(@TempDir Path tempDir) {
        AtomicReference<McpProcessRunner.ProcessResult> gdbusRes = new AtomicReference<>(
                new McpProcessRunner.ProcessResult(1, "", "denied", false));
        AtomicReference<Integer> moveExit = new AtomicReference<>(0);
        AtomicReference<Integer> clickExit = new AtomicReference<>(0);
        AtomicReference<Integer> grimExit = new AtomicReference<>(0);
        McpProcessRunner runner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                String bin = command.isEmpty() ? "" : command.getFirst();
                if ("gdbus".equals(bin)) {
                    return gdbusRes.get();
                }
                if ("grim".equals(bin)) {
                    if (grimExit.get() == 0) {
                        writeFakePng(Path.of(command.getLast()));
                    }
                    return new ProcessResult(grimExit.get(), "", "", false);
                }
                if ("ydotool".equals(bin) && command.contains("mousemove")) {
                    return new ProcessResult(moveExit.get(), "", "", false);
                }
                if ("ydotool".equals(bin) && command.contains("click")) {
                    return new ProcessResult(clickExit.get(), "", "", false);
                }
                return new ProcessResult(0, "", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };

        var provider = new LinuxDisplayServerBridge.SystemPortalProvider(
                runner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"));

        assertTrue(provider.createScreenCastSession(null).isEmpty());
        assertTrue(provider.lastDiagnostic().contains("exit 1"));

        gdbusRes.set(new McpProcessRunner.ProcessResult(0, "   ", "", false));
        assertTrue(provider.createScreenCastSession(null).isEmpty());

        gdbusRes.set(new McpProcessRunner.ProcessResult(0, "unexpected output", "", false));
        assertTrue(provider.createScreenCastSession(null).isEmpty());
        assertTrue(provider.lastDiagnostic().contains("did not return an active Session handle"));

        gdbusRes.set(new McpProcessRunner.ProcessResult(0, "(objectpath '/org/freedesktop/portal/desktop/session/s2',)", "", false));
        assertEquals(Optional.of("/org/freedesktop/portal/desktop/session/s2"), provider.createScreenCastSession(null));
        assertTrue(provider.currentRestoreToken().isEmpty());

        gdbusRes.set(new McpProcessRunner.ProcessResult(0,
                "(objectpath '/org/freedesktop/portal/desktop/request/sc1',)", "", false));
        McpProcessRunner asyncRunner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                return gdbusRes.get();
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                return new Process() {
                    private final java.io.InputStream stdout = new java.io.ByteArrayInputStream(
                            ("org.freedesktop.portal.Request.Response (uint32 0, {'session_handle': <'/org/freedesktop/portal/desktop/session/async'>})")
                                    .getBytes(StandardCharsets.UTF_8));
                    @Override public java.io.OutputStream getOutputStream() { return java.io.OutputStream.nullOutputStream(); }
                    @Override public java.io.InputStream getInputStream() { return stdout; }
                    @Override public java.io.InputStream getErrorStream() { return java.io.InputStream.nullInputStream(); }
                    @Override public int waitFor() { return 0; }
                    @Override public int exitValue() { return 0; }
                    @Override public void destroy() { }
                    @Override public boolean isAlive() { return false; }
                };
            }
        };
        var asyncProvider = new LinuxDisplayServerBridge.SystemPortalProvider(
                asyncRunner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"));
        assertEquals(Optional.of("/org/freedesktop/portal/desktop/session/async"),
                asyncProvider.createScreenCastSession(null));

        assertEquals(0, provider.captureFramePng(null).length);
        assertTrue(provider.lastDiagnostic().contains("missing"));
        assertEquals(0, provider.captureFramePng("  ").length);
        assertEquals(4, provider.captureFramePng("/s/2").length);
        grimExit.set(1);
        assertEquals(0, provider.captureFramePng("/s/2").length);

        assertFalse(provider.sendInput("click", Map.of("x", 10)));
        moveExit.set(1);
        assertFalse(provider.sendInput("click", Map.of("x", 10, "y", 20)));
        moveExit.set(0);
        clickExit.set(1);
        assertFalse(provider.sendInput("click", Map.of("x", 10, "y", 20)));
        clickExit.set(0);
        assertTrue(provider.sendInput("click", Map.of("x", 10, "y", 20)));
        assertTrue(provider.sendInput("type", Map.of("text", "hi")));
        assertFalse(provider.sendInput("type", Map.of()));
        assertFalse(provider.sendInput("hotkey", Map.of()));

        var boomProvider = new LinuxDisplayServerBridge.SystemPortalProvider(
                throwingRunner(new IllegalStateException("missing gdbus")), tempDir, Map.of("XDG_SESSION_TYPE", "wayland"));
        assertTrue(boomProvider.createScreenCastSession(null).isEmpty());
        assertTrue(boomProvider.lastDiagnostic().contains("exit -1"));
    }

    @Test
    void desktopOsInputBridgeCoversOsChecksAtspiParsingAndXdotoolFallback(@TempDir Path tempDir) {
        assertTrue(DesktopOsInputBridge.isLinux("linux"));
        assertFalse(DesktopOsInputBridge.isLinux("windows"));
        assertTrue(DesktopOsInputBridge.isMac("mac os x"));
        assertTrue(DesktopOsInputBridge.isMac("darwin"));
        assertFalse(DesktopOsInputBridge.isMac("linux"));
        assertFalse(DesktopOsInputBridge.isWindows("darwin"));
        assertTrue(DesktopOsInputBridge.isWindows("windows 10"));
        assertFalse(DesktopOsInputBridge.hasXvfbDisplay(null));
        assertFalse(DesktopOsInputBridge.hasXvfbDisplay("  "));
        assertTrue(DesktopOsInputBridge.hasXvfbDisplay(":99"));
        assertEquals("Unsupported operating system: unknown.", DesktopOsInputBridge.unsupportedOsDiagnostic(null));
        assertEquals("Unsupported operating system: unknown.", DesktopOsInputBridge.unsupportedOsDiagnostic("  "));
        assertEquals("Unsupported operating system: FreeBSD.", DesktopOsInputBridge.unsupportedOsDiagnostic("FreeBSD"));

        assertTrue(DesktopOsInputBridge.parseAtspiChildren(null).isEmpty());
        assertTrue(DesktopOsInputBridge.parseAtspiChildren(" ").isEmpty());
        var parsedChildren = DesktopOsInputBridge.parseAtspiChildren(
                "([(objectpath 'relative/path'), ('', objectpath '/org/a11y/1')],)");
        assertEquals(1, parsedChildren.size());
        assertEquals("org.a11y.atspi.Registry", parsedChildren.getFirst()[0]);
        assertEquals("/org/a11y/1", parsedChildren.getFirst()[1]);
        var namedDest = DesktopOsInputBridge.parseAtspiChildren(
                "('org.example.App', objectpath '/org/a11y/app') objectpath relative objectpath '/org/a11y/2");
        assertEquals("org.example.App", namedDest.getFirst()[0]);
        assertEquals("/org/a11y/app", namedDest.getFirst()[1]);
        assertTrue(DesktopOsInputBridge.parseAtspiChildren("objectpath").isEmpty());
        assertTrue(DesktopOsInputBridge.parseAtspiChildren("objectpath /no-quote").isEmpty());

        assertEquals("", DesktopOsInputBridge.parseDbusPropertyString(null));
        assertEquals("", DesktopOsInputBridge.parseDbusPropertyString(" "));
        assertEquals("", DesktopOsInputBridge.parseDbusPropertyString("objectpath '/x'"));
        assertEquals("", DesktopOsInputBridge.parseDbusPropertyString("(['a'])"));
        assertEquals("Double Title", DesktopOsInputBridge.parseDbusPropertyString("(<\"Double Title\">,)"));
        assertEquals("Single Title", DesktopOsInputBridge.parseDbusPropertyString("('Single Title')"));
        assertEquals("", DesktopOsInputBridge.parseDbusPropertyString("plain text"));

        McpProcessRunner xdotFallback = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> cmd, Path wd, Map<String, String> env, Duration timeout) {
                if ("xdotool".equals(cmd.getFirst())) {
                    return new ProcessResult(0, "12345\n  \n", "", false);
                }
                return new ProcessResult(1, "", "", false);
            }

            @Override
            public Process start(List<String> cmd, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
        List<String> wins = new ArrayList<>();
        var bridge = new DesktopOsInputBridge(McpWorkspacePolicy.of(tempDir), xdotFallback, List::of);
        assertEquals("", bridge.collectLinuxWindows(wins, true, null));
        assertEquals(List.of("12345"), wins);

        var noneBridge = new DesktopOsInputBridge(
                McpWorkspacePolicy.of(tempDir), recordingRunner(new ArrayList<>(), 1, ""), () -> null);
        assertTrue(noneBridge.collectLinuxWindows(new ArrayList<>(), true, null).contains("AT-SPI2"));
        assertTrue(noneBridge.collectLinuxWindows(new ArrayList<>(), false, null).contains("wmctrl"));
        assertTrue(noneBridge.collectLinuxWindows(new ArrayList<>(), true, ":99").contains("wmctrl"));
    }

    @Test
    void desktopOsInputBridgeCoversMacWindowsRefsHotkeysSendKeysAndRunSafe(@TempDir Path tempDir) {
        AtomicReference<Integer> exitCode = new AtomicReference<>(0);
        AtomicReference<String> stdout = new AtomicReference<>("Finder, , Terminal\n");
        McpProcessRunner stub = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> cmd, Path wd, Map<String, String> env, Duration timeout) {
                return new ProcessResult(exitCode.get(), stdout.get(), "", false);
            }

            @Override
            public Process start(List<String> cmd, Path wd, Map<String, String> env) {
                throw new IllegalStateException("spawn unused");
            }
        };
        var bridge = new DesktopOsInputBridge(McpWorkspacePolicy.of(tempDir), stub,
                () -> List.of(Map.of("title", " ", "name", " ")));

        List<String> macWins = new ArrayList<>();
        bridge.collectMacWindows(macWins);
        assertEquals(List.of("Finder", "Terminal"), macWins);
        exitCode.set(1);
        List<String> macEmpty = new ArrayList<>();
        bridge.collectMacWindows(macEmpty);
        assertTrue(macEmpty.isEmpty());

        exitCode.set(0);
        stdout.set("PowerShell Window\n");
        List<String> winFallback = new ArrayList<>();
        bridge.collectWindowsTitles(winFallback);
        assertEquals(List.of("PowerShell Window"), winFallback);

        var okRef = new McpSessionContext.ElementRefEntry("@e1", "button", "OK\"\\", "", "", "ACCESSIBILITY_ID", "OK");
        var redRef = new McpSessionContext.ElementRefEntry("@e2", "password", "[REDACTED]", "", "", "ACCESSIBILITY_ID", "[REDACTED]");
        assertEquals(false, bridge.clickMacRef(redRef).get("clicked"));
        assertEquals(true, bridge.clickMacRef(okRef).get("clicked"));
        exitCode.set(1);
        assertEquals(false, bridge.clickMacRef(okRef).get("clicked"));

        exitCode.set(0);
        assertEquals(true, bridge.clickWindowsUiaRef(okRef).get("clicked"));
        exitCode.set(2);
        assertTrue(String.valueOf(bridge.clickWindowsUiaRef(okRef).get("diagnostic")).contains("not found"));
        exitCode.set(3);
        assertTrue(String.valueOf(bridge.clickWindowsUiaRef(okRef).get("diagnostic")).contains("foreground window"));
        exitCode.set(1);
        assertTrue(String.valueOf(bridge.clickWindowsUiaRef(okRef).get("diagnostic")).contains("exit 1"));

        exitCode.set(0);
        assertEquals(true, bridge.typeMac("hi").get("typed"));
        assertEquals(true, bridge.sendMacHotkey("CTRL+C", "CTRL+C").get("dispatched"));
        assertEquals(true, bridge.sendMacHotkey("A", "A").get("dispatched"));
        exitCode.set(1);
        assertEquals(false, bridge.typeMac("hi").get("typed"));
        assertEquals(false, bridge.typeWindows("hi").get("typed"));
        assertEquals(false, bridge.sendMacHotkey("A", "A").get("dispatched"));
        assertEquals(false, bridge.sendWindowsHotkey("CTRL+C", "CTRL+C").get("dispatched"));

        assertEquals("{{}{}}{(}{)}{+}{^}{%}{~}{[}{]}{ENTER}{TAB}",
                DesktopOsInputBridge.escapeWindowsSendKeys("{}()+^%~[]\r\n\t"));
        assertEquals("^+{F5}", DesktopOsInputBridge.formatWindowsSendKeysChord("CTRL+SHIFT+F5"));
        assertEquals("%{ENTER}", DesktopOsInputBridge.formatWindowsSendKeysChord("ALT+ENTER"));
        assertEquals("{TAB}{ESC}{ESC} {BS}{BS}{DEL}{DEL}{HOME}{END}",
                DesktopOsInputBridge.formatWindowsSendKeysChord("TAB+ESC+ESCAPE+SPACE+BS+BACKSPACE+DEL+DELETE+HOME+END"));
        assertEquals("{PGUP}{PGUP}{PGUP}{PGDN}{PGDN}{PGDN}{UP}{DOWN}{LEFT}{RIGHT}{ENTER}",
                DesktopOsInputBridge.formatWindowsSendKeysChord("PGUP+PAGEUP+PAGE_UP+PGDN+PAGEDOWN+PAGE_DOWN+UP+DOWN+LEFT+RIGHT+RETURN"));
        assertEquals("^^{~}", DesktopOsInputBridge.formatWindowsSendKeysChord("CONTROL+SUPER+ +~"));

        var msgBoom = new DesktopOsInputBridge(McpWorkspacePolicy.of(tempDir), throwingRunner(new RuntimeException("boom")), List::of);
        assertEquals("boom", msgBoom.runSafe(List.of("x"), Map.of()).stderr());
        var nullMsgBoom = new DesktopOsInputBridge(McpWorkspacePolicy.of(tempDir), throwingRunner(new IllegalStateException()), List::of);
        assertEquals("IllegalStateException", nullMsgBoom.runSafe(List.of("x"), Map.of("K", "V")).stderr());
    }

    @Test
    void desktopMcpServiceScreenshotSurfacesDisplayDiagnosticWithoutLeakingAcrossNonLinuxOs(@TempDir Path tempDir) {
        McpProcessRunner failRunner = recordingRunner(new ArrayList<>(), 2, "");
        LinuxDisplayServerBridge failWayland = new LinuxDisplayServerBridge(
                failRunner, tempDir, Map.of("XDG_SESSION_TYPE", "wayland"), tempDir.resolve("tok"),
                stubPortal(Optional.empty(), Optional.empty(), new byte[0], false, "wayland portal offline"));
        DesktopMcpService service = new DesktopMcpService(
                McpWorkspacePolicy.of(tempDir), failRunner, null, failWayland, List::of);
        String prevOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Linux");
            McpSessionRegistry.session("diag-xvfb").setXvfb(":199", null);
            Map<String, Object> xvfbShot = service.screenshot(null, "diag-xvfb");
            assertEquals(false, xvfbShot.get("captured"));
            assertTrue(String.valueOf(xvfbShot.get("diagnostic")).contains("exit 2"));

            Map<String, Object> wlShot = service.screenshot(null, "diag-wl");
            assertEquals(false, wlShot.get("captured"));
            assertEquals("wayland portal offline", wlShot.get("diagnostic"));

            // Trigger stale diagnostic on displayBridge, then switch to non-Linux headless OS.
            assertEquals(0, failWayland.captureScreenshotPng(null).length);
            assertEquals("wayland portal offline", failWayland.lastDiagnostic());
            if (java.awt.GraphicsEnvironment.isHeadless()) {
                System.setProperty("os.name", "FreeBSD");
                Map<String, Object> freebsdShot = service.screenshot(null, "diag-other");
                assertEquals(false, freebsdShot.get("captured"));
                assertEquals("Headless environment has no active X11/Xvfb framebuffer.", freebsdShot.get("diagnostic"));
                assertTrue(String.valueOf(service.listWindows("diag-other").get("note"))
                        .contains("Unsupported operating system"));
            }

            // Linux non-Xvfb Wayland dispatch and macOS ref/type/hotkey branches.
            System.setProperty("os.name", "Linux");
            assertEquals("wayland portal offline", service.clickDesktop(null, 1, 2, "diag-wl").get("diagnostic"));
            assertEquals("wayland portal offline", service.typeText("hi", "diag-wl").get("diagnostic"));
            assertEquals("wayland portal offline", service.sendHotkey("CTRL+C", "diag-wl").get("diagnostic"));

            System.setProperty("os.name", "Mac OS X");
            McpSessionRegistry.session("diag-mac").replaceElementRefs(Map.of(
                    "@e1", new McpSessionContext.ElementRefEntry("@e1", "button", "OK", "bounds=bad", "", "ACCESSIBILITY_ID", "OK")),
                    "h", "@e1");
            assertEquals("macos-osascript", service.clickDesktop("@e1", null, null, "diag-mac").get("backend"));
            assertEquals("macos-osascript", service.typeText("hi", "diag-mac").get("backend"));
            assertEquals("macos-osascript", service.sendHotkey("CMD+C", "diag-mac").get("backend"));
            assertEquals(0, service.listWindows("diag-mac").get("count"));
        } finally {
            System.setProperty("os.name", prevOs);
            McpSessionRegistry.closeSession("diag-xvfb");
            McpSessionRegistry.closeSession("diag-wl");
            McpSessionRegistry.closeSession("diag-other");
            McpSessionRegistry.closeSession("diag-mac");
        }
    }

    @Test
    void linuxNoFollowFlagsResolvePerArchitectureAndRejectUnsupportedHosts() {
        var x86 = new LinuxNoFollowTokenStore.LinuxFlags(0x10000, 0x20000);
        var arm = new LinuxNoFollowTokenStore.LinuxFlags(0x4000, 0x10000);

        assertEquals(x86, LinuxNoFollowTokenStore.flagsFor("Linux", "x86_64"));
        assertEquals(x86, LinuxNoFollowTokenStore.flagsFor("linux", "AMD64"));
        assertEquals(x86, LinuxNoFollowTokenStore.flagsFor("Linux", " riscv64 "));
        assertEquals(x86, LinuxNoFollowTokenStore.flagsFor("Linux", "s390x"));
        assertEquals(arm, LinuxNoFollowTokenStore.flagsFor("Linux", "aarch64"));
        assertEquals(arm, LinuxNoFollowTokenStore.flagsFor("Linux", "ARM64"));

        assertNull(LinuxNoFollowTokenStore.flagsFor("Linux", "mips64"));
        assertNull(LinuxNoFollowTokenStore.flagsFor("Mac OS X", "aarch64"));
        assertNull(LinuxNoFollowTokenStore.flagsFor("Windows 11", "amd64"));
        assertNull(LinuxNoFollowTokenStore.flagsFor(null, "amd64"));
        assertNull(LinuxNoFollowTokenStore.flagsFor("Linux", null));
    }

    @Test
    void linuxNoFollowLiveRoundTripPermsSymlinksOversizedAndZeroLeakedFds(@TempDir Path tempDir)
            throws Exception {
        LinuxNoFollowTokenStore store = LinuxNoFollowTokenStore.defaultInstance();
        assumeTrue(store != null, "Live FFM openat/O_NOFOLLOW store only runs on supported Linux");
        assertNotNull(store);

        Path procFd = Path.of("/proc/self/fd");
        long fdBefore = countOpenFds(procFd);

        Path nestedDir = tempDir.resolve("nested/owner-only");
        Path tokenPath = nestedDir.resolve("restore-token");
        store.saveToken(tokenPath, "tok-live-1");
        assertEquals("tok-live-1", store.loadToken(tokenPath, 2048));
        assertEquals(PosixFilePermissions.fromString("rwx------"),
                Files.getPosixFilePermissions(nestedDir));
        assertEquals(PosixFilePermissions.fromString("rw-------"),
                Files.getPosixFilePermissions(tokenPath));

        store.saveToken(tokenPath, "tok-live-2");
        assertEquals("tok-live-2", store.loadToken(tokenPath, 2048));
        assertNull(store.loadToken(tokenPath, 5));
        assertNull(store.loadToken(nestedDir, 2048));
        assertNull(store.loadToken(tempDir.resolve("no-such-dir/tok"), 2048));

        Path target = tempDir.resolve("real-target");
        Files.writeString(target, "keep-me", StandardCharsets.UTF_8);
        Path leafLink = tempDir.resolve("leaf-link");
        Files.createSymbolicLink(leafLink, target);
        assertThrows(IOException.class, () -> store.saveToken(leafLink, "tok-blocked"));
        assertNull(store.loadToken(leafLink, 2048));
        assertEquals("keep-me", Files.readString(target, StandardCharsets.UTF_8));

        Path danglingLink = tempDir.resolve("dangling-link");
        Files.createSymbolicLink(danglingLink, tempDir.resolve("does-not-exist"));
        assertThrows(IOException.class, () -> store.saveToken(danglingLink, "tok-blocked"));
        assertNull(store.loadToken(danglingLink, 2048));

        Path realParent = tempDir.resolve("real-parent");
        Files.createDirectories(realParent);
        Path realParentToken = realParent.resolve("restore-token");
        Files.writeString(realParentToken, "valid-parent-token", StandardCharsets.UTF_8);
        Path symParent = tempDir.resolve("sym-parent");
        Files.createSymbolicLink(symParent, realParent);
        assertThrows(IOException.class,
                () -> store.saveToken(symParent.resolve("restore-token"), "tok-blocked"));
        assertNull(store.loadToken(symParent.resolve("restore-token"), 2048));
        assertThrows(IOException.class,
                () -> store.saveToken(symParent.resolve("sub/../restore-token"), "tok-blocked"));
        assertThrows(IOException.class,
                () -> store.saveToken(symParent.resolve("new-child/restore-token"), "tok-blocked"));
        assertFalse(Files.exists(realParent.resolve("new-child")));

        assertThrows(IOException.class, () -> store.saveToken(Path.of("/"), "tok-root"));
        assertNull(store.loadToken(Path.of("/"), 2048));
        assertThrows(IllegalArgumentException.class, () -> store.loadToken(tokenPath, -1));
        assertThrows(IllegalArgumentException.class, () -> store.loadToken(tokenPath, Integer.MAX_VALUE));

        for (int i = 0; i < 24; i++) {
            String tok = "tok-loop-" + i;
            store.saveToken(tokenPath, tok);
            assertEquals(tok, store.loadToken(tokenPath, 2048));
        }
        long fdAfter = countOpenFds(procFd);
        if (fdBefore >= 0 && fdAfter >= 0) {
            assertTrue(fdAfter <= fdBefore + 4,
                    "Expected no file descriptor leak across 24 save/load cycles (before="
                            + fdBefore + ", after=" + fdAfter + ")");
        }
    }

    @Test
    void fakePosixOpsCoversRetriesRacesSymlinkToctouAndAllErrorPaths(@TempDir Path tempDir)
            throws Exception {
        LinuxNoFollowTokenStore.LinuxFlags flags = new LinuxNoFollowTokenStore.LinuxFlags(0x10000, 0x20000);
        Path target = tempDir.resolve("a/b/restore-token");

        // 1. Happy save with EINTR + partial writes and mkdirat EEXIST race.
        FakePosixOps saveOps = new FakePosixOps();
        saveOps.missingDirs.add("a");
        saveOps.missingDirs.add("b");
        saveOps.mkdirErrnoByName.put("a", LinuxNoFollowTokenStore.EEXIST);
        saveOps.writePlan.add(-1L); // EINTR
        saveOps.writePlan.add(2L);
        saveOps.writePlan.add(3L);
        new LinuxNoFollowTokenStore(saveOps, flags).saveToken(target, "hello-world");
        assertEquals("hello-world", saveOps.writtenUtf8());
        assertEquals(1, saveOps.renameCount);
        assertEquals(0, saveOps.unlinkCount);
        assertTrue(saveOps.dirFchmodModes.contains(LinuxNoFollowTokenStore.MODE_DIR));
        assertEquals(1, saveOps.dirFchmodModes.size(), "EEXIST race must not fchmod pre-existing dir");
        assertEquals(List.of(LinuxNoFollowTokenStore.MODE_FILE), saveOps.fileFchmodModes);
        assertTrue(saveOps.openFds.isEmpty());

        // 2. Happy load with EINTR + partial reads.
        FakePosixOps loadOps = new FakePosixOps();
        loadOps.readBytes = "  tok-123  ".getBytes(StandardCharsets.UTF_8);
        loadOps.readPlan.add(-1L); // EINTR
        loadOps.readPlan.add(4L);
        loadOps.readPlan.add(3L);
        assertEquals("tok-123", new LinuxNoFollowTokenStore(loadOps, flags).loadToken(target, 32));
        assertTrue(loadOps.openFds.isEmpty());

        // 3. Root open failure (save throws, load returns null).
        FakePosixOps rootFail = new FakePosixOps();
        rootFail.openRootErrno = 13;
        assertThrows(IOException.class, () -> new LinuxNoFollowTokenStore(rootFail, flags).saveToken(target, "tok"));
        assertNull(new LinuxNoFollowTokenStore(rootFail, flags).loadToken(target, 32));
        assertTrue(rootFail.openFds.isEmpty());

        // 4. Ancestor open errors: ELOOP, EACCES, mkdirat EACCES, re-open ELOOP, re-open EIO, dir fchmod fail.
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.openDirErrnoByName.put("a", LinuxNoFollowTokenStore.ELOOP), "symlink directory");
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.openDirErrnoByName.put("a", 13), "errno 13");
        assertSaveFailsAndClosesAll(flags, target, ops -> {
            ops.missingDirs.add("a");
            ops.mkdirErrnoByName.put("a", 13);
        }, "Failed to create");
        assertSaveFailsAndClosesAll(flags, target, ops -> {
            ops.missingDirs.add("a");
            ops.reopenDirErrnoByName.put("a", LinuxNoFollowTokenStore.ELOOP);
        }, "symlink directory");
        assertSaveFailsAndClosesAll(flags, target, ops -> {
            ops.missingDirs.add("a");
            ops.reopenDirErrnoByName.put("a", 5);
        }, "errno 5");
        assertSaveFailsAndClosesAll(flags, target, ops -> {
            ops.missingDirs.add("a");
            ops.failDirFchmod = true;
        }, "0700");

        // 5. Leaf symlink before temp creation, ENOSYS fallback (real link + non-link), ENOENT, existing regular file.
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.leafStatxModes.add(LinuxNoFollowTokenStore.S_IFLNK | 0777), "through symlink");
        Path realFile = tempDir.resolve("real-enosys");
        Files.writeString(realFile, "x", StandardCharsets.UTF_8);
        FakePosixOps enosysRegular = new FakePosixOps();
        enosysRegular.leafStatxErrnos.add(LinuxNoFollowTokenStore.ENOSYS);
        enosysRegular.leafStatxErrnos.add(LinuxNoFollowTokenStore.ENOSYS);
        new LinuxNoFollowTokenStore(enosysRegular, flags).saveToken(realFile, "tok-enosys");
        assertEquals(1, enosysRegular.renameCount);
        assertTrue(enosysRegular.openFds.isEmpty());

        try {
            Path realLink = tempDir.resolve("enosys-link");
            Files.createSymbolicLink(realLink, realFile);
            FakePosixOps enosysLink = new FakePosixOps();
            enosysLink.leafStatxErrnos.add(LinuxNoFollowTokenStore.ENOSYS);
            assertThrows(IOException.class,
                    () -> new LinuxNoFollowTokenStore(enosysLink, flags).saveToken(realLink, "tok-nope"));
            assertTrue(enosysLink.openFds.isEmpty());
        } catch (UnsupportedOperationException | IOException ignored) {
            // Host without symlink support.
        }

        FakePosixOps enosysMissing = new FakePosixOps();
        enosysMissing.leafStatxErrnos.add(LinuxNoFollowTokenStore.EPERM);
        enosysMissing.leafStatxErrnos.add(LinuxNoFollowTokenStore.EPERM);
        new LinuxNoFollowTokenStore(enosysMissing, flags).saveToken(tempDir.resolve("missing-eperm"), "tok-eperm");
        assertEquals(1, enosysMissing.renameCount);
        assertTrue(enosysMissing.openFds.isEmpty());

        FakePosixOps enoentLeaf = new FakePosixOps();
        enoentLeaf.leafStatxErrnos.add(LinuxNoFollowTokenStore.ENOENT);
        enoentLeaf.leafStatxErrnos.add(LinuxNoFollowTokenStore.ENOENT);
        new LinuxNoFollowTokenStore(enoentLeaf, flags).saveToken(target, "tok-new");
        assertEquals(1, enoentLeaf.renameCount);
        assertTrue(enoentLeaf.openFds.isEmpty());

        FakePosixOps existingRegular = new FakePosixOps();
        existingRegular.leafStatxModes.add(LinuxNoFollowTokenStore.S_IFREG | 0600);
        existingRegular.leafStatxModes.add(LinuxNoFollowTokenStore.S_IFREG | 0600);
        new LinuxNoFollowTokenStore(existingRegular, flags).saveToken(target, "tok-overwrite");
        assertEquals(1, existingRegular.renameCount);
        assertTrue(existingRegular.openFds.isEmpty());

        // 6. Temp open fail, fchmod fail, write error, write 0 bytes, close fail, second-check symlink TOCTOU, rename fail.
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.tempOpenErrno = 13, "temp file");
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.failFileFchmod = true, "0600", true);
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.writeErrorErrno = 5, "errno 5", true);
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.writePlan.add(0L), "Short write", true);
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.failTempClose = true, "Failed to close", true);
        assertSaveFailsAndClosesAll(flags, target, ops -> {
            ops.leafStatxModes.add(LinuxNoFollowTokenStore.S_IFREG | 0600);
            ops.leafStatxModes.add(LinuxNoFollowTokenStore.S_IFLNK | 0777);
        }, "through symlink", true);
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.leafStatxErrnos.add(5), "inspect restore_token target");
        assertSaveFailsAndClosesAll(flags, target, ops -> ops.renameErrno = 13, "atomically", true);

        // 7. Load error paths: missing dir, missing leaf, FIFO/non-regular, ENOSYS regular & missing, EPERM, read EIO, oversized.
        FakePosixOps missingDirLoad = new FakePosixOps();
        missingDirLoad.openDirErrnoByName.put("a", LinuxNoFollowTokenStore.ENOENT);
        assertNull(new LinuxNoFollowTokenStore(missingDirLoad, flags).loadToken(target, 32));
        assertTrue(missingDirLoad.openFds.isEmpty());

        FakePosixOps missingLeafLoad = new FakePosixOps();
        missingLeafLoad.leafOpenErrno = LinuxNoFollowTokenStore.ENOENT;
        assertNull(new LinuxNoFollowTokenStore(missingLeafLoad, flags).loadToken(target, 32));
        assertTrue(missingLeafLoad.openFds.isEmpty());

        FakePosixOps fifoLoad = new FakePosixOps();
        fifoLoad.fdStatxMode = 0x1180; // S_IFIFO | 0600
        assertNull(new LinuxNoFollowTokenStore(fifoLoad, flags).loadToken(target, 32));
        assertTrue(fifoLoad.openFds.isEmpty());

        FakePosixOps enosysLoadMissing = new FakePosixOps();
        enosysLoadMissing.fdStatxErrno = LinuxNoFollowTokenStore.ENOSYS;
        assertNull(new LinuxNoFollowTokenStore(enosysLoadMissing, flags).loadToken(target, 32));
        assertTrue(enosysLoadMissing.openFds.isEmpty());

        FakePosixOps enosysLoadReal = new FakePosixOps();
        enosysLoadReal.fdStatxErrno = LinuxNoFollowTokenStore.ENOSYS;
        enosysLoadReal.readBytes = "ok".getBytes(StandardCharsets.UTF_8);
        assertEquals("ok", new LinuxNoFollowTokenStore(enosysLoadReal, flags).loadToken(realFile, 32));
        assertTrue(enosysLoadReal.openFds.isEmpty());

        FakePosixOps epermStatxLoad = new FakePosixOps();
        epermStatxLoad.fdStatxErrno = LinuxNoFollowTokenStore.EPERM;
        epermStatxLoad.readBytes = "ok".getBytes(StandardCharsets.UTF_8);
        assertEquals("ok", new LinuxNoFollowTokenStore(epermStatxLoad, flags).loadToken(realFile, 32));
        assertTrue(epermStatxLoad.openFds.isEmpty());

        FakePosixOps statxIoErrLoad = new FakePosixOps();
        statxIoErrLoad.fdStatxErrno = 5; // EIO -> fail closed
        statxIoErrLoad.readBytes = "ok".getBytes(StandardCharsets.UTF_8);
        assertNull(new LinuxNoFollowTokenStore(statxIoErrLoad, flags).loadToken(realFile, 32));
        assertTrue(statxIoErrLoad.openFds.isEmpty());

        FakePosixOps readErrLoad = new FakePosixOps();
        readErrLoad.readErrorErrno = 5;
        assertNull(new LinuxNoFollowTokenStore(readErrLoad, flags).loadToken(target, 32));
        assertTrue(readErrLoad.openFds.isEmpty());

        FakePosixOps oversizedLoad = new FakePosixOps();
        oversizedLoad.readBytes = "123456".getBytes(StandardCharsets.UTF_8);
        assertNull(new LinuxNoFollowTokenStore(oversizedLoad, flags).loadToken(target, 5));
        assertTrue(oversizedLoad.openFds.isEmpty());
    }

    private static void assertSaveFailsAndClosesAll(
            LinuxNoFollowTokenStore.LinuxFlags flags,
            Path target,
            java.util.function.Consumer<FakePosixOps> setup,
            String expectedMessage) {
        assertSaveFailsAndClosesAll(flags, target, setup, expectedMessage, false);
    }

    private static void assertSaveFailsAndClosesAll(
            LinuxNoFollowTokenStore.LinuxFlags flags,
            Path target,
            java.util.function.Consumer<FakePosixOps> setup,
            String expectedMessage,
            boolean expectUnlink) {
        FakePosixOps ops = new FakePosixOps();
        setup.accept(ops);
        IOException ex = assertThrows(IOException.class,
                () -> new LinuxNoFollowTokenStore(ops, flags).saveToken(target, "secret-token"));
        String msg = ex.getMessage() != null ? ex.getMessage() : "";
        assertTrue(msg.contains(expectedMessage),
                "Expected '" + expectedMessage + "' in '" + msg + "'");
        assertTrue(ops.openFds.isEmpty(), "Expected zero leaked FDs");
        if (expectUnlink) {
            assertEquals(1, ops.unlinkCount, "Expected temp file unlink on failure");
            assertEquals(0, ops.renameCount, "Expected no rename on failure");
        }
    }

    private static long countOpenFds(Path procFd) {
        if (!Files.isDirectory(procFd)) {
            return -1L;
        }
        try (Stream<Path> entries = Files.list(procFd)) {
            return entries.count();
        } catch (IOException ignored) {
            return -1L;
        }
    }

    private static final class FakePosixOps implements LinuxNoFollowTokenStore.PosixOps {
        private final AtomicInteger nextFd = new AtomicInteger(10);
        final Set<Integer> openFds = new HashSet<>();
        final Set<String> missingDirs = new HashSet<>();
        final Map<String, Integer> openDirErrnoByName = new HashMap<>();
        final Map<String, Integer> mkdirErrnoByName = new HashMap<>();
        final Map<String, Integer> reopenDirErrnoByName = new HashMap<>();
        final Deque<Integer> leafStatxModes = new ArrayDeque<>();
        final Deque<Integer> leafStatxErrnos = new ArrayDeque<>();
        final Deque<Long> writePlan = new ArrayDeque<>();
        final Deque<Long> readPlan = new ArrayDeque<>();
        final List<Integer> dirFchmodModes = new ArrayList<>();
        final List<Integer> fileFchmodModes = new ArrayList<>();
        private final Set<Integer> dirFds = new HashSet<>();
        private final java.io.ByteArrayOutputStream written = new java.io.ByteArrayOutputStream();
        byte[] readBytes = new byte[0];
        private int readOffset;
        int openRootErrno;
        int tempOpenErrno;
        int leafOpenErrno;
        int fdStatxMode = LinuxNoFollowTokenStore.S_IFREG | 0600;
        int fdStatxErrno;
        int writeErrorErrno;
        int readErrorErrno;
        int renameErrno;
        int renameCount;
        int unlinkCount;
        boolean failDirFchmod;
        boolean failFileFchmod;
        boolean failTempClose;
        private int tempFd = -1;

        String writtenUtf8() {
            return written.toString(StandardCharsets.UTF_8);
        }

        private int allocFd(boolean isDir) {
            int fd = nextFd.getAndIncrement();
            openFds.add(fd);
            if (isDir) {
                dirFds.add(fd);
            }
            return fd;
        }

        @Override
        public int openat(int dirFd, String name, int flags, int mode, int[] errnoOut) {
            errnoOut[0] = 0;
            if (dirFd == LinuxNoFollowTokenStore.AT_FDCWD && "/".equals(name)) {
                if (openRootErrno != 0) {
                    errnoOut[0] = openRootErrno;
                    return -1;
                }
                return allocFd(true);
            }
            if ((flags & LinuxNoFollowTokenStore.O_CREAT) != 0) {
                if (tempOpenErrno != 0 || mode != LinuxNoFollowTokenStore.MODE_FILE) {
                    errnoOut[0] = tempOpenErrno != 0 ? tempOpenErrno : 22;
                    return -1;
                }
                tempFd = allocFd(false);
                return tempFd;
            }
            if ((flags & LinuxNoFollowTokenStore.O_WRONLY) == 0
                    && (flags & LinuxNoFollowTokenStore.O_NONBLOCK) != 0) {
                if (leafOpenErrno != 0) {
                    errnoOut[0] = leafOpenErrno;
                    return -1;
                }
                return allocFd(false);
            }
            return openDirComponent(name, errnoOut);
        }

        private int openDirComponent(String name, int[] errnoOut) {
            Integer configured = openDirErrnoByName.get(name);
            if (configured != null) {
                errnoOut[0] = configured;
                return -1;
            }
            if (missingDirs.contains(name)) {
                errnoOut[0] = LinuxNoFollowTokenStore.ENOENT;
                return -1;
            }
            Integer reopenErr = reopenDirErrnoByName.get(name);
            if (reopenErr != null) {
                errnoOut[0] = reopenErr;
                return -1;
            }
            return allocFd(true);
        }

        @Override
        public int mkdirat(int dirFd, String name, int mode, int[] errnoOut) {
            errnoOut[0] = 0;
            if (dirFd < 0 || mode != LinuxNoFollowTokenStore.MODE_DIR) {
                errnoOut[0] = 22;
                return -1;
            }
            missingDirs.remove(name);
            Integer err = mkdirErrnoByName.get(name);
            if (err != null) {
                errnoOut[0] = err;
                return -1;
            }
            return 0;
        }

        @Override
        public int fchmod(int fd, int mode, int[] errnoOut) {
            errnoOut[0] = 0;
            if (dirFds.contains(fd)) {
                if (failDirFchmod) {
                    errnoOut[0] = 1;
                    return -1;
                }
                dirFchmodModes.add(mode);
                return 0;
            }
            if (failFileFchmod) {
                errnoOut[0] = 1;
                return -1;
            }
            fileFchmodModes.add(mode);
            return 0;
        }

        @Override
        public long read(int fd, MemorySegment buf, long count, int[] errnoOut) {
            errnoOut[0] = 0;
            if (fd < 0) {
                errnoOut[0] = 9;
                return -1L;
            }
            if (readErrorErrno != 0) {
                errnoOut[0] = readErrorErrno;
                return -1L;
            }
            if (!readPlan.isEmpty()) {
                long planned = readPlan.removeFirst();
                if (planned < 0) {
                    errnoOut[0] = LinuxNoFollowTokenStore.EINTR;
                    return -1L;
                }
                return copyReadBytes(buf, Math.min(count, planned));
            }
            return copyReadBytes(buf, count);
        }

        private long copyReadBytes(MemorySegment buf, long maxCount) {
            int avail = readBytes.length - readOffset;
            if (avail <= 0) {
                return 0L;
            }
            int take = (int) Math.min(avail, maxCount);
            MemorySegment.copy(readBytes, readOffset, buf, ValueLayout.JAVA_BYTE, 0L, take);
            readOffset += take;
            return take;
        }

        @Override
        public long write(int fd, MemorySegment buf, long count, int[] errnoOut) {
            errnoOut[0] = 0;
            if (fd < 0) {
                errnoOut[0] = 9;
                return -1L;
            }
            if (writeErrorErrno != 0) {
                errnoOut[0] = writeErrorErrno;
                return -1L;
            }
            long take = count;
            if (!writePlan.isEmpty()) {
                long planned = writePlan.removeFirst();
                if (planned < 0) {
                    errnoOut[0] = LinuxNoFollowTokenStore.EINTR;
                    return -1L;
                }
                take = Math.min(count, planned);
            }
            if (take > 0) {
                written.writeBytes(buf.asSlice(0L, take).toArray(ValueLayout.JAVA_BYTE));
            }
            return take;
        }

        @Override
        public int renameat(int oldDirFd, String oldName, int newDirFd, String newName, int[] errnoOut) {
            errnoOut[0] = 0;
            if (oldDirFd < 0 || newDirFd < 0 || oldName.isEmpty() || newName.isEmpty()) {
                errnoOut[0] = 22;
                return -1;
            }
            if (renameErrno != 0) {
                errnoOut[0] = renameErrno;
                return -1;
            }
            renameCount++;
            return 0;
        }

        @Override
        public int unlinkat(int dirFd, String name, int flags, int[] errnoOut) {
            errnoOut[0] = 0;
            if (dirFd < 0 || name.isEmpty() || flags != 0) {
                errnoOut[0] = 22;
                return -1;
            }
            unlinkCount++;
            return 0;
        }

        @Override
        public int statxMode(int dirFd, String name, int flags, int[] errnoOut) {
            errnoOut[0] = 0;
            if (flags == LinuxNoFollowTokenStore.AT_EMPTY_PATH && name.isEmpty() && dirFd >= 0) {
                if (fdStatxErrno != 0) {
                    errnoOut[0] = fdStatxErrno;
                    return -1;
                }
                return fdStatxMode;
            }
            if (!leafStatxErrnos.isEmpty()) {
                errnoOut[0] = leafStatxErrnos.removeFirst();
                return -1;
            }
            if (!leafStatxModes.isEmpty()) {
                return leafStatxModes.removeFirst();
            }
            errnoOut[0] = LinuxNoFollowTokenStore.ENOENT;
            return -1;
        }

        @Override
        public int close(int fd) {
            openFds.remove(fd);
            dirFds.remove(fd);
            if (failTempClose && fd == tempFd) {
                return -1;
            }
            return 0;
        }
    }
}
