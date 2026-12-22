package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves X11 window bounds through {@code xwininfo}. Headless and non-X11 hosts return no bounds.
 */
public final class X11WindowBoundsLookup implements WindowBoundsLookup {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final Pattern ABS_X = Pattern.compile("Absolute upper-left X:\\s+(-?\\d+)");
    private static final Pattern ABS_Y = Pattern.compile("Absolute upper-left Y:\\s+(-?\\d+)");
    private static final Pattern WIDTH = Pattern.compile("Width:\\s+(\\d+)");
    private static final Pattern HEIGHT = Pattern.compile("Height:\\s+(\\d+)");

    private final CommandRunner runner;
    private final Host host;

    /**
     * Looks up windows through the live process environment and {@code xwininfo}.
     */
    public X11WindowBoundsLookup() {
        this(X11WindowBoundsLookup::runXwininfo, Host.SYSTEM);
    }

    X11WindowBoundsLookup(CommandRunner runner, Host host) {
        this.runner = Objects.requireNonNull(runner, "runner");
        this.host = Objects.requireNonNull(host, "host");
    }

    /**
     * Looks up one X11 window by numeric identifier.
     *
     * @param windowId X11 window identifier
     * @return window bounds, or {@code null} when {@code xwininfo} cannot resolve the window
     */
    @Override
    public @Nullable Rectangle bounds(long windowId) {
        if (windowId == 0L || !x11Available(host)) {
            return null;
        }
        return parse(runner.run(windowId));
    }

    /**
     * Parses {@code xwininfo} output into a rectangle.
     *
     * @param stdout {@code xwininfo} standard output
     * @return parsed bounds, or {@code null} when a required field is missing
     */
    static @Nullable Rectangle parse(@Nullable String stdout) {
        if (stdout == null || stdout.isBlank()) {
            return null;
        }
        Integer x = firstInt(ABS_X, stdout);
        Integer y = firstInt(ABS_Y, stdout);
        Integer width = firstInt(WIDTH, stdout);
        Integer height = firstInt(HEIGHT, stdout);
        if (x == null || y == null || width == null || height == null || width <= 0 || height <= 0) {
            return null;
        }
        return new Rectangle(x, y, width, height);
    }

    static boolean x11Available() {
        return x11Available(Host.SYSTEM);
    }

    static boolean x11Available(Host host) {
        String display = host.getenv("DISPLAY");
        if (display == null || display.isBlank()) {
            return false;
        }
        String session = host.getenv("XDG_SESSION_TYPE");
        if (session != null && "wayland".equalsIgnoreCase(session.trim())) {
            String wayland = host.getenv("WAYLAND_DISPLAY");
            return wayland == null || wayland.isBlank();
        }
        String os = host.osName().toLowerCase(Locale.ROOT);
        return os.contains("linux") || os.contains("unix");
    }

    private static @Nullable Integer firstInt(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static String runXwininfo(long windowId) {
        Process process = null;
        try {
            process = new ProcessBuilder("xwininfo", "-id", Long.toString(windowId))
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return "";
            }
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException | InterruptedException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return "";
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    @FunctionalInterface
    interface CommandRunner {
        String run(long windowId);
    }

    interface Host {
        Host SYSTEM = new Host() {
            @Override
            public String getenv(String key) {
                return System.getenv(key);
            }

            @Override
            public String osName() {
                return System.getProperty("os.name", "");
            }
        };

        String getenv(String key);

        String osName();
    }
}
