package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Rootless Wayland {@code xdg-desktop-portal} RemoteDesktop + {@code libei} probe and input
 * injector over a single persistent D-Bus Unix-socket connection (zero {@code sudo}, zero {@code ydotoold}).
 */
public final class WaylandRemoteDesktopProbe {
    private static final int BTN_LEFT = 272;
    private static final Map<String, Integer> SPECIAL_KEYSYMS = Map.ofEntries(
            Map.entry("ctrl", 0xffe3),
            Map.entry("control", 0xffe3),
            Map.entry("shift", 0xffe1),
            Map.entry("alt", 0xffe9),
            Map.entry("meta", 0xffeb),
            Map.entry("super", 0xffeb),
            Map.entry("win", 0xffeb),
            Map.entry("cmd", 0xffeb),
            Map.entry("enter", 0xff0d),
            Map.entry("return", 0xff0d),
            Map.entry("tab", 0xff09),
            Map.entry("escape", 0xff1b),
            Map.entry("esc", 0xff1b),
            Map.entry("space", 0x0020),
            Map.entry("backspace", 0xff08),
            Map.entry("bs", 0xff08),
            Map.entry("delete", 0xffff),
            Map.entry("del", 0xffff),
            Map.entry("insert", 0xff63),
            Map.entry("ins", 0xff63),
            Map.entry("home", 0xff50),
            Map.entry("left", 0xff51),
            Map.entry("up", 0xff52),
            Map.entry("right", 0xff53),
            Map.entry("down", 0xff54),
            Map.entry("pageup", 0xff55),
            Map.entry("page_up", 0xff55),
            Map.entry("pgup", 0xff55),
            Map.entry("pagedown", 0xff56),
            Map.entry("page_down", 0xff56),
            Map.entry("pgdn", 0xff56),
            Map.entry("end", 0xff57),
            Map.entry("f1", 0xffbe),
            Map.entry("f2", 0xffbf),
            Map.entry("f3", 0xffc0),
            Map.entry("f4", 0xffc1),
            Map.entry("f5", 0xffc2),
            Map.entry("f6", 0xffc3),
            Map.entry("f7", 0xffc4),
            Map.entry("f8", 0xffc5),
            Map.entry("f9", 0xffc6),
            Map.entry("f10", 0xffc7),
            Map.entry("f11", 0xffc8),
            Map.entry("f12", 0xffc9));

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
     * Runs the rootless Wayland RemoteDesktop + libei click/type/hotkey verification sequence on a
     * single persistent D-Bus session-bus connection.
     *
     * @return structured proof transcript
     */
    public static ProofTranscript runLiveProof() {
        boolean libeiLoaded = isLibeiLibraryAvailable();
        try (PortalDbusClient dbus = PortalDbusClient.connectDefault()) {
            if (dbus == null) {
                return new ProofTranscript(libeiLoaded, false, false, false, false, false, false, false,
                        "Session D-Bus Unix socket is unavailable on this host.");
            }
            return runProof(dbus, libeiLoaded, 120.0, 90.0, "ok", "ctrl+a");
        } catch (IOException ex) {
            return new ProofTranscript(libeiLoaded, false, false, false, false, false, false, false,
                    "D-Bus RemoteDesktop handshake failed: " + ex.getMessage());
        }
    }

    static ProofTranscript runProof(
            PortalDbusClient dbus,
            boolean libeiLoaded,
            double x,
            double y,
            String text,
            String hotkey) throws IOException {
        Objects.requireNonNull(dbus, "dbus");
        String xml = dbus.introspectPortal();
        boolean portalOk = xml.contains("NotifyPointerMotionAbsolute") && xml.contains("NotifyKeyboardKeysym");
        boolean eisOk = xml.contains("ConnectToEIS");
        if (!portalOk) {
            return new ProofTranscript(libeiLoaded, false, eisOk, false, false, false, false, false,
                    "org.freedesktop.portal.RemoteDesktop is unavailable on this session bus.");
        }
        ActiveSession session = startSession(dbus);
        if (session == null) {
            return new ProofTranscript(libeiLoaded, true, eisOk, false, false, false, false, false,
                    "RemoteDesktop portal CreateSession/SelectDevices/Start did not yield an active session.");
        }
        boolean clickOk = injectClick(dbus, session.handle(), session.streamNodeId(), x, y);
        boolean typeOk = injectType(dbus, session.handle(), text);
        boolean hotkeyOk = injectHotkey(dbus, session.handle(), hotkey);
        String diag = (clickOk && typeOk && hotkeyOk)
                ? "" : "One or more RemoteDesktop portal input calls were rejected.";
        return new ProofTranscript(libeiLoaded, true, eisOk, false, false, clickOk, typeOk, hotkeyOk, diag);
    }

    private record ActiveSession(String handle, @Nullable Integer streamNodeId) {
    }

    private static @Nullable ActiveSession startSession(PortalDbusClient dbus) throws IOException {
        String token = "shaftrd" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Map<String, PortalDbusClient.Variant> createOpts = new LinkedHashMap<>();
        createOpts.put("handle_token", PortalDbusClient.Variant.str(token + "c"));
        createOpts.put("session_handle_token", PortalDbusClient.Variant.str(token));
        PortalDbusClient.PortalResponse created = dbus.callPortalRequest(
                PortalDbusClient.REMOTEDESKTOP_IFACE, "CreateSession", "a{sv}",
                PortalDbusClient.encodeDict(createOpts));
        String session = created.sessionHandle();
        if (created.code() != 0 || session == null) {
            return null;
        }
        Map<String, PortalDbusClient.Variant> deviceOpts = new LinkedHashMap<>();
        deviceOpts.put("handle_token", PortalDbusClient.Variant.str(token + "d"));
        deviceOpts.put("types", PortalDbusClient.Variant.uint32(3));
        PortalDbusClient.PortalResponse selected = dbus.callPortalRequest(
                PortalDbusClient.REMOTEDESKTOP_IFACE, "SelectDevices", "oa{sv}",
                PortalDbusClient.encodeObjectAndDict(session, deviceOpts));
        if (selected.code() != 0) {
            return null;
        }
        // Attach a ScreenCast source before Start so NotifyPointerMotionAbsolute receives a real PipeWire stream ID.
        Map<String, PortalDbusClient.Variant> sourceOpts = new LinkedHashMap<>();
        sourceOpts.put("handle_token", PortalDbusClient.Variant.str(token + "src"));
        sourceOpts.put("types", PortalDbusClient.Variant.uint32(1));
        dbus.callPortalRequest(
                PortalDbusClient.SCREENCAST_IFACE, "SelectSources", "oa{sv}",
                PortalDbusClient.encodeObjectAndDict(session, sourceOpts));
        PortalDbusClient.PortalResponse started = dbus.callPortalRequest(
                PortalDbusClient.REMOTEDESKTOP_IFACE, "Start", "osa{sv}",
                PortalDbusClient.encodeStartArgs(session, "",
                        Map.of("handle_token", PortalDbusClient.Variant.str(token + "s"))));
        if (started.code() != 0) {
            return null;
        }
        return new ActiveSession(session, started.streamNodeId());
    }

    static boolean injectClick(
            PortalDbusClient dbus, String session, @Nullable Integer streamNodeId, double x, double y)
            throws IOException {
        boolean moved;
        if (streamNodeId != null && streamNodeId > 0) {
            moved = dbus.callPortalVoid(
                    PortalDbusClient.REMOTEDESKTOP_IFACE, "NotifyPointerMotionAbsolute", "oa{sv}udd",
                    PortalDbusClient.encodePointerMotionAbs(session, streamNodeId, x, y));
        } else {
            moved = dbus.callPortalVoid(
                    PortalDbusClient.REMOTEDESKTOP_IFACE, "NotifyPointerMotion", "oa{sv}dd",
                    PortalDbusClient.encodePointerMotionRel(session, x, y));
        }
        return moved && notifyButton(dbus, session, 1) && notifyButton(dbus, session, 0);
    }

    static boolean injectType(PortalDbusClient dbus, String session, @Nullable String text) throws IOException {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            int keysym = text.charAt(i);
            if (!notifyKeysym(dbus, session, keysym, 1) || !notifyKeysym(dbus, session, keysym, 0)) {
                return false;
            }
        }
        return true;
    }

    static boolean injectHotkey(PortalDbusClient dbus, String session, @Nullable String chord) throws IOException {
        List<Integer> keysyms = parseHotkeyKeysyms(chord);
        if (keysyms.isEmpty()) {
            return false;
        }
        for (int sym : keysyms) {
            if (!notifyKeysym(dbus, session, sym, 1)) {
                return false;
            }
        }
        for (int i = keysyms.size() - 1; i >= 0; i--) {
            if (!notifyKeysym(dbus, session, keysyms.get(i), 0)) {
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

    private static boolean notifyButton(PortalDbusClient dbus, String session, int state) throws IOException {
        return dbus.callPortalVoid(
                PortalDbusClient.REMOTEDESKTOP_IFACE, "NotifyPointerButton", "oa{sv}iu",
                PortalDbusClient.encodeIntUintAction(session, BTN_LEFT, state));
    }

    private static boolean notifyKeysym(PortalDbusClient dbus, String session, int keysym, int state)
            throws IOException {
        return dbus.callPortalVoid(
                PortalDbusClient.REMOTEDESKTOP_IFACE, "NotifyKeyboardKeysym", "oa{sv}iu",
                PortalDbusClient.encodeIntUintAction(session, keysym, state));
    }
}
