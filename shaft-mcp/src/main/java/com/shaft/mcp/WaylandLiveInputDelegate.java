package com.shaft.mcp;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/**
 * Routes live Wayland clicks, typing, and hotkeys through {@link WaylandPortalEiInjector}.
 */
final class WaylandLiveInputDelegate {
    private WaylandLiveInputDelegate() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Injects one Wayland action through the portal tier selector, then the existing provider.
     *
     * @param portal live portal provider
     * @param tokenPath restore-token path
     * @param action click, type, or hotkey
     * @param payload action payload
     * @return {@code true} when the provider accepted the action
     */
    static boolean inject(
            LinuxDisplayServerBridge.PortalProvider portal,
            Path tokenPath,
            String action,
            Map<String, Object> payload) {
        Objects.requireNonNull(portal, "portal");
        Objects.requireNonNull(tokenPath, "tokenPath");
        String safeAction = action == null ? "" : action;
        Map<String, Object> safePayload = payload == null ? Map.of() : payload;
        WaylandPortalEiInjector injector = new WaylandPortalEiInjector(new WaylandPortalEiInjector.EisProvider() {
            @Override
            public boolean remoteDesktopAvailable() {
                return portal.remoteDesktopAvailable();
            }

            @Override
            public boolean libeiAvailable() {
                return portal.libeiAvailable();
            }

            @Override
            public boolean inject(String taggedAction) {
                return portal.sendInput(safeAction, safePayload);
            }
        }, tokenPath);
        return injector.inject(safeAction);
    }
}
