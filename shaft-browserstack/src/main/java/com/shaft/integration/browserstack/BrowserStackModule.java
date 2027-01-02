package com.shaft.integration.browserstack;

import com.shaft.driver.internal.DriverFactory.BrowserStackOrphanSessionCleaner;

/**
 * Marks the optional BrowserStack integration module for consumers and generated JavaDocs.
 */
public final class BrowserStackModule {
    private BrowserStackModule() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Cleans up orphaned running BrowserStack sessions matching the configured
     * {@code browserStack.projectName} and {@code browserStack.buildName} when
     * {@code browserStack.cleanupOrphanSessions} is enabled.
     *
     * @param isAppAutomate {@code true} to target App Automate; {@code false} for Automate
     * @return the number of orphaned running sessions terminated
     */
    public static int cleanupOrphanSessionsIfEnabled(boolean isAppAutomate) {
        return BrowserStackOrphanSessionCleaner.cleanupIfEnabled(isAppAutomate);
    }
}
