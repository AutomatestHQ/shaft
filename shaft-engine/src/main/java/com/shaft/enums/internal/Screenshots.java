package com.shaft.enums.internal;

import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import lombok.Getter;

/**
 * Defines screenshot capture types supported by SHAFT's visual reporting system.
 *
 * <p>The active type is determined at runtime from the
 * {@code visuals.screenshotParams.screenshotType} configuration property.
 */
@Getter
public enum Screenshots {
    ELEMENT, VIEWPORT, FULL;

    private static volatile Supplier<String> typeSupplier =
            () -> System.getProperty("screenshotParams_screenshotType", "fullPage");

    /**
     * Registers the configuration supplier backing {@link #getType()} so this enum package stays
     * decoupled from {@code com.shaft.properties.internal}.
     *
     * @param supplier non-null supplier returning the configured screenshot type string
     */
    public static void registerTypeSupplier(Supplier<String> supplier) {
        typeSupplier = Objects.requireNonNull(supplier, "supplier");
    }

    public static Screenshots getType() {
        String configured = typeSupplier.get();
        if (configured == null) {
            return VIEWPORT;
        }
        switch (configured.toLowerCase(Locale.ROOT)) {
            case "element" -> {
                return ELEMENT;
            }
            case "fullpage", "full", "full page", "fullscreen", "full screen" -> {
                return FULL;
            }
            default -> {
                return VIEWPORT;
            }
        }
    }
}
