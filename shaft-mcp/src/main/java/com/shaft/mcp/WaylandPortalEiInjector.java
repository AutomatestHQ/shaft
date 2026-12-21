package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;
import java.util.Objects;

/**
 * Rootless Wayland input injector with RemoteDesktop/libei -> X11 fallback and 0600 token persistence.
 */
public final class WaylandPortalEiInjector {
    /**
     * Injectable portal/EIS provider.
     */
    public interface EisProvider {
        /**
         * Reports whether a RemoteDesktop portal session can be created.
         *
         * @return {@code true} when a RemoteDesktop portal session can be created
         */
        boolean remoteDesktopAvailable();

        /**
         * Reports whether libei input injection is available.
         *
         * @return {@code true} when libei / ConnectToEIS is available
         */
        boolean libeiAvailable();

        /**
         * Injects one pointer or keyboard action through the portal.
         *
         * @param action pointer or keyboard action
         * @return {@code true} when the event was injected
         */
        boolean inject(String action);
    }

    private final EisProvider provider;
    private final Path tokenPath;

    /**
     * @param provider mockable portal/EIS provider
     * @param tokenPath restore-token path
     */
    public WaylandPortalEiInjector(EisProvider provider, Path tokenPath) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.tokenPath = Objects.requireNonNull(tokenPath, "tokenPath");
    }

    /**
     * Selects the highest available rootless tier. Never requires {@code ydotoold}.
     *
     * @return tier name
     */
    public String selectTier() {
        if (provider.remoteDesktopAvailable() && provider.libeiAvailable()) {
            return "libei";
        }
        if (provider.remoteDesktopAvailable()) {
            return "remote-desktop";
        }
        return "x11";
    }

    /**
     * Injects using the selected tier.
     *
     * @param action action name
     * @return {@code true} on success
     */
    public boolean inject(String action) {
        String tier = selectTier();
        if ("x11".equals(tier)) {
            return provider.inject("x11:" + action);
        }
        return provider.inject(tier + ":" + action);
    }

    /**
     * Persists a restore token with 0600 permissions when POSIX is available.
     *
     * @param token restore token
     */
    public void persistToken(String token) {
        try {
            Path parent = tokenPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(tokenPath, token == null ? "" : token, StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(tokenPath, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystems skip mode bits.
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to persist Wayland restore token", exception);
        }
    }

    /**
     * Reads the persisted Wayland restore token.
     *
     * @return stored token, or empty
     */
    public String readToken() {
        try {
            if (!Files.isRegularFile(tokenPath)) {
                return "";
            }
            return Files.readString(tokenPath, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            return "";
        }
    }

    /**
     * Reports whether Wayland portal injection applies to the given OS.
     *
     * @param osName OS name
     * @return {@code true} on Linux
     */
    public static boolean isLinux(@Nullable String osName) {
        return osName != null && osName.toLowerCase(Locale.ROOT).contains("linux");
    }
}
