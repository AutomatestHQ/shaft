package com.shaft.mcp;

import com.shaft.capture.desktop.WaylandRemoteDesktopProbe;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Rootless Wayland RemoteDesktop / libei probe and best-effort portal injection.
 * Async portal {@code Request} handles wait for {@code Request.Response} before falling back.
 */
final class WaylandRemoteDesktopInput {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String PORTAL_OBJECT_PATH = "/org/freedesktop/portal/desktop";

    private WaylandRemoteDesktopInput() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Reports whether the RemoteDesktop portal advertises pointer notification.
     *
     * @param runner process runner
     * @param workingDirectory working directory
     * @param environment process environment
     * @return {@code true} when NotifyPointerMotionAbsolute is advertised
     */
    static boolean remoteDesktopAvailable(
            McpProcessRunner runner, Path workingDirectory, Map<String, String> environment) {
        String xml = introspect(runner, workingDirectory, environment);
        return xml.contains("NotifyPointerMotionAbsolute") || xml.contains("NotifyPointerMotion");
    }

    /**
     * Reports whether the RemoteDesktop portal advertises ConnectToEIS.
     *
     * @param runner process runner
     * @param workingDirectory working directory
     * @param environment process environment
     * @return {@code true} when ConnectToEIS is advertised
     */
    static boolean libeiAvailable(
            McpProcessRunner runner, Path workingDirectory, Map<String, String> environment) {
        return introspect(runner, workingDirectory, environment).contains("ConnectToEIS");
    }

    /**
     * Attempts one portal input action. Returns {@code false} when the portal Response is missing or denied.
     *
     * @param runner process runner
     * @param workingDirectory working directory
     * @param environment process environment
     * @param action click, type, or hotkey
     * @param payload action payload
     * @return {@code true} when the portal accepted the action
     */
    static boolean tryInject(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String action,
            Map<String, Object> payload) {
        if (!remoteDesktopAvailable(runner, workingDirectory, environment)) {
            return false;
        }
        String session = createSession(runner, workingDirectory, environment);
        if (session.isBlank()) {
            return false;
        }
        String token = uniqueHandleToken();
        if (!callOk(runner, workingDirectory, environment, List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", PORTAL_OBJECT_PATH,
                "--method", "org.freedesktop.portal.RemoteDesktop.SelectDevices",
                session,
                "{'types': <uint32 3>, 'handle_token': <'" + token + "d'>}"))) {
            return false;
        }
        if (!callOk(runner, workingDirectory, environment, List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", PORTAL_OBJECT_PATH,
                "--method", "org.freedesktop.portal.RemoteDesktop.Start",
                session,
                "",
                "{'handle_token': <'" + token + "s'>}"))) {
            return false;
        }
        return notify(runner, workingDirectory, environment, session, action, payload);
    }

    private static boolean notify(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String session,
            String action,
            Map<String, Object> payload) {
        Map<String, Object> safe = Objects.requireNonNullElse(payload, Map.of());
        if ("click".equals(action)) {
            return click(runner, workingDirectory, environment, session, safe);
        }
        if ("type".equals(action)) {
            return type(runner, workingDirectory, environment, session, safe);
        }
        if ("hotkey".equals(action)) {
            return hotkey(runner, workingDirectory, environment, session, safe);
        }
        return false;
    }

    private static boolean click(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String session,
            Map<String, Object> payload) {
        Object x = payload.get("x");
        Object y = payload.get("y");
        if (Objects.isNull(x) || Objects.isNull(y)) {
            return false;
        }
        String streamId = parsePositiveStreamId(payload.get("streamId"));
        List<String> moveCmd = streamId != null
                ? List.of(
                        "gdbus", "call", "--session",
                        "--dest", "org.freedesktop.portal.Desktop",
                        "--object-path", PORTAL_OBJECT_PATH,
                        "--method", "org.freedesktop.portal.RemoteDesktop.NotifyPointerMotionAbsolute",
                        session,
                        "{}",
                        streamId,
                        String.valueOf(x),
                        String.valueOf(y))
                : List.of(
                        "gdbus", "call", "--session",
                        "--dest", "org.freedesktop.portal.Desktop",
                        "--object-path", PORTAL_OBJECT_PATH,
                        "--method", "org.freedesktop.portal.RemoteDesktop.NotifyPointerMotion",
                        session,
                        "{}",
                        String.valueOf(x),
                        String.valueOf(y));
        boolean moved = callOk(runner, workingDirectory, environment, moveCmd);
        return moved && button(runner, workingDirectory, environment, session, "1")
                && button(runner, workingDirectory, environment, session, "0");
    }

    static @Nullable String parsePositiveStreamId(@Nullable Object raw) {
        if (Objects.isNull(raw)) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        if (!text.matches("\\d+")) {
            return null;
        }
        try {
            long id = Long.parseLong(text);
            return (id > 0L && id <= 0xFFFFFFFFL) ? text : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String uniqueHandleToken() {
        return "shaftrd" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private static boolean button(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String session,
            String state) {
        return callOk(runner, workingDirectory, environment, List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", PORTAL_OBJECT_PATH,
                "--method", "org.freedesktop.portal.RemoteDesktop.NotifyPointerButton",
                session,
                "{}",
                "272",
                state));
    }

    private static boolean type(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String session,
            Map<String, Object> payload) {
        Object text = payload.get("text");
        if (Objects.isNull(text)) {
            return false;
        }
        String value = String.valueOf(text);
        for (int i = 0; i < value.length(); i++) {
            if (!key(runner, workingDirectory, environment, session, value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean hotkey(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String session,
            Map<String, Object> payload) {
        Object keys = payload.get("keys");
        if (Objects.isNull(keys)) {
            return false;
        }
        List<Integer> keysyms = WaylandRemoteDesktopProbe.parseHotkeyKeysyms(String.valueOf(keys));
        if (keysyms.isEmpty()) {
            return false;
        }
        int pressed = 0;
        boolean allPressed = true;
        for (int sym : keysyms) {
            if (!keyState(runner, workingDirectory, environment, session, sym, "1")) {
                allPressed = false;
                break;
            }
            pressed++;
        }
        boolean allReleased = true;
        for (int i = pressed - 1; i >= 0; i--) {
            if (!keyState(runner, workingDirectory, environment, session, keysyms.get(i), "0")) {
                allReleased = false;
            }
        }
        return allPressed && allReleased;
    }

    private static boolean key(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String session,
            int keysym) {
        return keyState(runner, workingDirectory, environment, session, keysym, "1")
                && keyState(runner, workingDirectory, environment, session, keysym, "0");
    }

    private static boolean keyState(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            String session,
            int keysym,
            String state) {
        return callOk(runner, workingDirectory, environment, List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", PORTAL_OBJECT_PATH,
                "--method", "org.freedesktop.portal.RemoteDesktop.NotifyKeyboardKeysym",
                session,
                "{}",
                String.valueOf(keysym),
                state));
    }

    private static String createSession(
            McpProcessRunner runner, Path workingDirectory, Map<String, String> environment) {
        try (WaylandPortalRequestWait.Subscription subscription = WaylandPortalRequestWait.subscribe(
                runner, workingDirectory, environment)) {
            String token = uniqueHandleToken();
            McpProcessRunner.ProcessResult result = run(runner, workingDirectory, environment, List.of(
                    "gdbus", "call", "--session",
                    "--dest", "org.freedesktop.portal.Desktop",
                    "--object-path", PORTAL_OBJECT_PATH,
                    "--method", "org.freedesktop.portal.RemoteDesktop.CreateSession",
                    "{'handle_token': <'" + token + "c'>, 'session_handle_token': <'" + token + "'>}"));
            if (result.exitCode() != 0) {
                return "";
            }
            return WaylandPortalRequestWait.sessionHandle(
                    runner, workingDirectory, environment, result.stdout(), TIMEOUT, subscription).orElse("");
        }
    }

    private static String introspect(
            McpProcessRunner runner, Path workingDirectory, Map<String, String> environment) {
        McpProcessRunner.ProcessResult result = run(runner, workingDirectory, environment, List.of(
                "gdbus", "introspect", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", PORTAL_OBJECT_PATH));
        if (result.exitCode() != 0 || Objects.isNull(result.stdout())) {
            return "";
        }
        return result.stdout();
    }

    private static boolean callOk(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            List<String> command) {
        try (WaylandPortalRequestWait.Subscription subscription = WaylandPortalRequestWait.subscribe(
                runner, workingDirectory, environment)) {
            McpProcessRunner.ProcessResult result = run(runner, workingDirectory, environment, command);
            if (result.exitCode() != 0) {
                return false;
            }
            String stdout = Objects.requireNonNullElse(result.stdout(), "");
            return WaylandPortalRequestWait.callCompleted(
                    runner, workingDirectory, environment, stdout, TIMEOUT, subscription);
        }
    }

    private static McpProcessRunner.ProcessResult run(
            McpProcessRunner runner,
            Path workingDirectory,
            Map<String, String> environment,
            List<String> command) {
        try {
            return runner.run(command, workingDirectory, environment, TIMEOUT);
        } catch (RuntimeException exception) {
            return new McpProcessRunner.ProcessResult(-1, "", exception.getClass().getSimpleName(), false);
        }
    }
}
