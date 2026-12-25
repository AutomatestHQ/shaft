package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rootless Wayland {@code xdg-desktop-portal} RemoteDesktop + {@code libei} probe and input
 * injector (zero {@code sudo}, zero {@code ydotoold}).
 */
public final class WaylandRemoteDesktopProbe {
    private static final Pattern SESSION_PATH = Pattern.compile("(/org/freedesktop/portal/desktop/session/[A-Za-z0-9_/-]+)");
    private static final Map<String, Integer> SPECIAL_KEYSYMS = Map.ofEntries(
            Map.entry("ctrl", 0xffe3),
            Map.entry("control", 0xffe3),
            Map.entry("shift", 0xffe1),
            Map.entry("alt", 0xffe9),
            Map.entry("meta", 0xffeb),
            Map.entry("super", 0xffeb),
            Map.entry("enter", 0xff0d),
            Map.entry("return", 0xff0d),
            Map.entry("tab", 0xff09),
            Map.entry("escape", 0xff1b),
            Map.entry("esc", 0xff1b),
            Map.entry("space", 0x0020),
            Map.entry("backspace", 0xff08));

    /** Minimal command execution seam for deterministic unit testing. */
    @FunctionalInterface
    public interface CommandRunner {
        /**
         * Executes a command and returns its exit code and stdout.
         *
         * @param command argv command list
         * @return execution outcome
         */
        CommandOutcome run(List<String> command);
    }

    /**
     * Command execution result.
     *
     * @param exitCode process exit code ({@code -1} on launch failure/timeout)
     * @param stdout captured stdout
     */
    public record CommandOutcome(int exitCode, String stdout) {
    }

    /**
     * Structured rootless Wayland input proof transcript.
     *
     * @param libeiLoaded whether {@code libei.so.1} resolved {@code ei_new_sender} and {@code ei_unref}
     * @param remoteDesktopPortalAvailable whether RemoteDesktop portal advertises pointer/keyboard methods
     * @param connectToEisAdvertised whether RemoteDesktop portal advertises {@code ConnectToEIS}
     * @param ydotooldUsed always {@code false} (rootless policy invariant)
     * @param sudoUsed always {@code false} (rootless policy invariant)
     * @param clickOk whether click injection succeeded
     * @param typeOk whether text typing injection succeeded
     * @param hotkeyOk whether hotkey chord injection succeeded
     * @param diagnostic honest diagnostic when live injection is unavailable
     */
    public record ProofTranscript(
            boolean libeiLoaded,
            boolean remoteDesktopPortalAvailable,
            boolean connectToEisAdvertised,
            boolean ydotooldUsed,
            boolean sudoUsed,
            boolean clickOk,
            boolean typeOk,
            boolean hotkeyOk,
            String diagnostic) {
        /**
         * Converts this transcript into a JSON-serializable map.
         *
         * @return transcript map with snake_case keys
         */
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("libei_loaded", libeiLoaded);
            map.put("remote_desktop_portal_available", remoteDesktopPortalAvailable);
            map.put("connect_to_eis_advertised", connectToEisAdvertised);
            map.put("ydotoold_used", ydotooldUsed);
            map.put("sudo_used", sudoUsed);
            map.put("click_ok", clickOk);
            map.put("type_ok", typeOk);
            map.put("hotkey_ok", hotkeyOk);
            map.put("diagnostic", diagnostic);
            return map;
        }
    }

    private WaylandRemoteDesktopProbe() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Probes whether {@code libei.so.1} is loadable in-process via JDK 25 FFM without root privileges.
     *
     * @return {@code true} when {@code ei_new_sender} and {@code ei_unref} resolve cleanly
     */
    public static boolean isLibeiLibraryAvailable() {
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup libei = SymbolLookup.libraryLookup("libei.so.1", arena);
            return libei.find("ei_new_sender").isPresent() && libei.find("ei_unref").isPresent();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Runs the rootless Wayland RemoteDesktop + libei click/type/hotkey verification sequence.
     *
     * @return structured proof transcript
     */
    public static ProofTranscript runLiveProof() {
        return runProof(WaylandRemoteDesktopProbe::runProcess, isLibeiLibraryAvailable(), 120, 90, "ok", "ctrl+a");
    }

    /**
     * Executes the rootless RemoteDesktop click/type/hotkey sequence through an injected runner.
     *
     * @param runner D-Bus command runner
     * @param libeiLoaded whether {@code libei.so.1} loaded
     * @param x click X coordinate
     * @param y click Y coordinate
     * @param text text to type
     * @param hotkey hotkey chord (e.g. {@code "ctrl+a"})
     * @return structured proof transcript
     */
    public static ProofTranscript runProof(
            CommandRunner runner,
            boolean libeiLoaded,
            int x,
            int y,
            String text,
            String hotkey) {
        Objects.requireNonNull(runner, "runner");
        CommandOutcome introspect = runner.run(List.of(
                "gdbus", "introspect", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", "/org/freedesktop/portal/desktop"));
        String xml = introspect.exitCode() == 0 && introspect.stdout() != null ? introspect.stdout() : "";
        boolean portalOk = xml.contains("NotifyPointerMotionAbsolute") && xml.contains("NotifyKeyboardKeysym");
        boolean eisOk = xml.contains("ConnectToEIS");
        if (!portalOk) {
            return new ProofTranscript(libeiLoaded, false, eisOk, false, false, false, false, false,
                    "org.freedesktop.portal.RemoteDesktop is unavailable on this session bus.");
        }
        String session = startSession(runner);
        if (session == null) {
            return new ProofTranscript(libeiLoaded, true, eisOk, false, false, false, false, false,
                    "RemoteDesktop portal CreateSession/SelectDevices/Start did not yield an active session.");
        }
        boolean clickOk = injectClick(runner, session, x, y);
        boolean typeOk = injectType(runner, session, text);
        boolean hotkeyOk = injectHotkey(runner, session, hotkey);
        String diag = (clickOk && typeOk && hotkeyOk) ? "" : "One or more RemoteDesktop portal input calls were rejected.";
        return new ProofTranscript(libeiLoaded, true, eisOk, false, false, clickOk, typeOk, hotkeyOk, diag);
    }

    static @Nullable String startSession(CommandRunner runner) {
        CommandOutcome created = runner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", "/org/freedesktop/portal/desktop",
                "--method", "org.freedesktop.portal.RemoteDesktop.CreateSession",
                "{'handle_token': <'shaftrdcreate'>, 'session_handle_token': <'shaftrdsess'>}"));
        String session = extractSessionPath(created);
        if (session == null) {
            return null;
        }
        CommandOutcome selected = runner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", session,
                "--method", "org.freedesktop.portal.RemoteDesktop.SelectDevices",
                "{'types': <uint32 3>, 'handle_token': <'shaftrdsel'>}"));
        if (selected.exitCode() != 0) {
            return null;
        }
        CommandOutcome started = runner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", session,
                "--method", "org.freedesktop.portal.RemoteDesktop.Start",
                "",
                "{'handle_token': <'shaftrdstart'>}"));
        return started.exitCode() == 0 ? session : null;
    }

    static boolean injectClick(CommandRunner runner, String session, int x, int y) {
        boolean moved = runner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", session,
                "--method", "org.freedesktop.portal.RemoteDesktop.NotifyPointerMotionAbsolute",
                "{}", "/org/freedesktop/portal/desktop/session/stream",
                Integer.toString(x), Integer.toString(y))).exitCode() == 0;
        return moved && notifyButton(runner, session, "1") && notifyButton(runner, session, "0");
    }

    static boolean injectType(CommandRunner runner, String session, @Nullable String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            int keysym = text.charAt(i);
            if (!notifyKeysym(runner, session, keysym, "1") || !notifyKeysym(runner, session, keysym, "0")) {
                return false;
            }
        }
        return true;
    }

    static boolean injectHotkey(CommandRunner runner, String session, @Nullable String chord) {
        List<Integer> keysyms = parseHotkeyKeysyms(chord);
        if (keysyms.isEmpty()) {
            return false;
        }
        for (int sym : keysyms) {
            if (!notifyKeysym(runner, session, sym, "1")) {
                return false;
            }
        }
        for (int i = keysyms.size() - 1; i >= 0; i--) {
            if (!notifyKeysym(runner, session, keysyms.get(i), "0")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Parses a hotkey chord such as {@code "ctrl+shift+a"} into X11 keysyms.
     *
     * @param chord plus-delimited key chord
     * @return ordered keysym list, or empty when invalid
     */
    public static List<Integer> parseHotkeyKeysyms(@Nullable String chord) {
        if (chord == null || chord.isBlank()) {
            return List.of();
        }
        String[] parts = chord.split("\\+", -1);
        List<Integer> result = new ArrayList<>(parts.length);
        for (String raw : parts) {
            String token = raw.trim().toLowerCase(Locale.ROOT);
            if (token.isEmpty()) {
                return List.of();
            }
            Integer special = SPECIAL_KEYSYMS.get(token);
            if (special != null) {
                result.add(special);
            } else if (token.length() == 1 && token.charAt(0) >= 0x20 && token.charAt(0) <= 0x7E) {
                result.add((int) token.charAt(0));
            } else {
                return List.of();
            }
        }
        return List.copyOf(result);
    }

    static @Nullable String extractSessionPath(CommandOutcome outcome) {
        if (outcome.exitCode() != 0 || outcome.stdout() == null) {
            return null;
        }
        Matcher m = SESSION_PATH.matcher(outcome.stdout());
        return m.find() ? m.group(1) : null;
    }

    private static boolean notifyButton(CommandRunner runner, String session, String state) {
        return runner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", session,
                "--method", "org.freedesktop.portal.RemoteDesktop.NotifyPointerButton",
                "{}", "272", state)).exitCode() == 0;
    }

    private static boolean notifyKeysym(CommandRunner runner, String session, int keysym, String state) {
        return runner.run(List.of(
                "gdbus", "call", "--session",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", session,
                "--method", "org.freedesktop.portal.RemoteDesktop.NotifyKeyboardKeysym",
                "{}", Integer.toString(keysym), state)).exitCode() == 0;
    }

    private static CommandOutcome runProcess(List<String> command) {
        try {
            Process proc = new ProcessBuilder(command).redirectErrorStream(false).start();
            byte[] out = proc.getInputStream().readAllBytes();
            if (!proc.waitFor(4, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return new CommandOutcome(-1, "");
            }
            return new CommandOutcome(proc.exitValue(), new String(out, StandardCharsets.UTF_8));
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new CommandOutcome(-1, "");
        }
    }
}
