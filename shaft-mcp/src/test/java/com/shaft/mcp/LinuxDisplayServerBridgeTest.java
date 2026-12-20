package com.shaft.mcp;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinuxDisplayServerBridgeTest {

    private static McpProcessRunner recordingRunner(List<List<String>> recorded, int exitCode, String stdout) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory, Map<String, String> environment, Duration timeout) {
                recorded.add(command);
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
    void x11FallbackUsesImportAndXdotoolAndFormatsChords(@TempDir Path tempDir) {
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
        assertEquals(List.of("xdotool", "mousemove", "15", "25", "click", "1"), cmds.get(1));
        assertEquals(List.of("xdotool", "type", "--clearmodifiers", "--", "hi"), cmds.get(2));
        assertEquals(List.of("xdotool", "key", "Control_L+Alt_L+c"), cmds.get(3));
        assertTrue(LinuxDisplayServerBridge.isWaylandEnvironment(Map.of("WAYLAND_DISPLAY", "wayland-1")));
        assertFalse(LinuxDisplayServerBridge.isWaylandEnvironment(Map.of("XDG_SESSION_TYPE", "x11")));
    }

    @Test
    void desktopMcpServiceEliminatesStubsAcrossLinuxAndWindows(@TempDir Path tempDir) {
        List<List<String>> cmds = new ArrayList<>();
        McpWorkspacePolicy policy = McpWorkspacePolicy.of(tempDir);
        LinuxDisplayServerBridge x11Bridge = new LinuxDisplayServerBridge(
                recordingRunner(cmds, 0, ""), tempDir, Map.of("XDG_SESSION_TYPE", "x11"), tempDir.resolve("tok"));
        DesktopMcpService service = new DesktopMcpService(
                policy,
                recordingRunner(cmds, 0, ""),
                null,
                x11Bridge,
                () -> List.of(Map.of("title", "Notepad - Live")));

        String prevOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Linux");
            McpSessionRegistry.session("desk-nostub").replaceElementRefs(Map.of(
                    "@e1", new McpSessionContext.ElementRefEntry("@e1", "button", "OK", "", "", "ACCESSIBILITY_ID", "OK"),
                    "@e2", new McpSessionContext.ElementRefEntry("@e2", "button", "Submit", "bounds=10,20,100,40", "", "ACCESSIBILITY_ID", "Submit")),
                    "h", "@e1");

            Map<String, Object> noBounds = service.clickDesktop("@e1", null, null, "desk-nostub");
            assertEquals(false, noBounds.get("clicked"));
            assertEquals("a11y-ref", noBounds.get("mode"));
            assertTrue(String.valueOf(noBounds.get("diagnostic")).contains("no bounding box"));

            Map<String, Object> withBounds = service.clickDesktop("@e2", null, null, "desk-nostub");
            assertEquals(true, withBounds.get("clicked"));
            assertEquals(60, withBounds.get("x"));
            assertEquals(40, withBounds.get("y"));
            assertEquals(List.of("xdotool", "mousemove", "60", "40", "click", "1"), cmds.getLast());

            System.setProperty("os.name", "Windows 11");
            Map<String, Object> winList = service.listWindows("desk-nostub");
            assertEquals(List.of("Notepad - Live"), winList.get("windows"));

            Map<String, Object> winType = service.typeText("a+b'c\n", "desk-nostub");
            assertEquals(true, winType.get("typed"));
            assertEquals("windows-sendkeys", winType.get("backend"));
            assertTrue(cmds.getLast().getLast().contains("a{+}b''c{ENTER}"));
        } finally {
            System.setProperty("os.name", prevOs);
            McpSessionRegistry.closeSession("desk-nostub");
        }
    }

    @Test
    void systemPortalProviderClickIssuesMoveAndLeftClick(@TempDir Path tempDir) {
        List<List<String>> cmds = new ArrayList<>();
        var provider = new LinuxDisplayServerBridge.SystemPortalProvider(
                recordingRunner(cmds, 0, ""), tempDir, Map.of("XDG_SESSION_TYPE", "wayland"));

        assertTrue(provider.sendInput("click", Map.of("x", 42, "y", 84)));
        assertEquals(List.of("ydotool", "mousemove", "--absolute", "-x", "42", "-y", "84"), cmds.get(0));
        assertEquals(List.of("ydotool", "click", "0xC0"), cmds.get(1));
        assertFalse(provider.sendInput("unknown", Map.of()));
    }
}
