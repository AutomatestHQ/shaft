package com.shaft.mcp;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Reads HUD window identifiers that live desktop capture should exclude.
 */
public final class DesktopHudWindowIds {
    static final String PROPERTY = "shaft.desktop.hudWindowIds";
    static final String ENVIRONMENT = "SHAFT_DESKTOP_HUD_WINDOW_IDS";

    DesktopHudWindowIds() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Returns the configured HUD window identifiers.
     *
     * @return immutable identifier set, empty when none are configured
     */
    public static Set<Long> current() {
        String configured = System.getProperty(PROPERTY, "");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv().getOrDefault(ENVIRONMENT, "");
        }
        return parse(configured);
    }

    /**
     * Parses a comma-separated list of decimal or {@code 0x} window identifiers.
     *
     * @param raw configured identifier list
     * @return parsed identifiers
     */
    static Set<Long> parse(String raw) {
        Set<Long> ids = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        // A non-zero limit keeps Error Prone StringSplitter off this parse.
        for (String part : raw.split(",", -1)) {
            String identifier = part.trim();
            if (identifier.isEmpty()) {
                continue;
            }
            try {
                long value = identifier.toLowerCase(Locale.ROOT).startsWith("0x")
                        ? Long.parseUnsignedLong(identifier.substring(2), 16)
                        : Long.parseLong(identifier);
                if (value != 0L) {
                    ids.add(value);
                }
            } catch (NumberFormatException ignored) {
                // Skip malformed identifiers so one bad token cannot abort capture.
            }
        }
        return Set.copyOf(ids);
    }
}
