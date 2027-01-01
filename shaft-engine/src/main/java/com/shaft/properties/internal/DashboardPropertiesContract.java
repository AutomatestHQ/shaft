package com.shaft.properties.internal;

import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * Immutable typed configuration contract for the SHAFT Live Dashboard.
 * Resolution precedence: -Ddashboard.* system properties -> SHAFT_DASHBOARD_* env -> .properties map -> defaults.
 */
public record DashboardPropertiesContract(
        boolean enabled,
        int port,
        String bind,
        boolean openBrowser,
        boolean forceOpenInCi,
        boolean liveStream,
        int keepAliveSeconds,
        int retentionRuns,
        boolean qualityGateEnabled,
        boolean quarantineEnabled
) {
    /** Default loopback HTTP port for the live cockpit server. */
    public static final int DEFAULT_PORT = 18765;
    /** Default loopback bind host. */
    public static final String DEFAULT_BIND = "127.0.0.1";
    /** Default local post-run keep-alive duration in seconds. */
    public static final int DEFAULT_KEEP_ALIVE_LOCAL = 120;
    /** Default CI post-run keep-alive duration in seconds. */
    public static final int DEFAULT_KEEP_ALIVE_CI = 0;
    /** Default bounded LRU run retention limit. */
    public static final int DEFAULT_RETENTION_RUNS = 30;
    /** Minimum allowed run retention count. */
    public static final int MIN_RETENTION_RUNS = 1;
    /** Maximum allowed run retention count. */
    public static final int MAX_RETENTION_RUNS = 500;

    /** Canonical validating constructor clamping retention and non-negative keep-alive. */
    public DashboardPropertiesContract {
        Objects.requireNonNull(bind, "bind must not be null");
        bind = bind.trim().isEmpty() ? DEFAULT_BIND : bind.trim();
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port out of range [0, 65535]: " + port);
        }
        keepAliveSeconds = Math.max(0, keepAliveSeconds);
        retentionRuns = clamp(retentionRuns, MIN_RETENTION_RUNS, MAX_RETENTION_RUNS);
    }

    /** Returns default local dashboard configuration without system or environment overrides. */
    public static DashboardPropertiesContract defaults() {
        return resolve(new Properties(), Collections.emptyMap(), Collections.emptyMap());
    }

    /**
     * Resolves configuration using precedence: system properties -> environment variables -> file map -> defaults.
     *
     * @param systemProps JVM system properties
     * @param env         process environment variables
     * @param fileProps   parsed {@code dashboard.properties} values
     * @return resolved immutable dashboard contract
     */
    public static DashboardPropertiesContract resolve(
            Properties systemProps,
            Map<String, String> env,
            Map<String, String> fileProps
    ) {
        Properties sys = systemProps == null ? new Properties() : systemProps;
        Map<String, String> envMap = env == null ? Collections.emptyMap() : env;
        Map<String, String> propMap = fileProps == null ? Collections.emptyMap() : fileProps;

        boolean ci = isTruthy(envMap.getOrDefault("CI", ""))
                || isTruthy(envMap.getOrDefault("GITHUB_ACTIONS", ""))
                || isTruthy(sys.getProperty("dashboard.ci", ""));

        boolean enabled = parseBool(
                lookup("dashboard.enabled", "SHAFT_DASHBOARD_ENABLED", sys, envMap, propMap), false);
        int port = parseInt(
                lookup("dashboard.port", "SHAFT_DASHBOARD_PORT", sys, envMap, propMap), DEFAULT_PORT);
        String bind = lookup("dashboard.bind", "SHAFT_DASHBOARD_BIND", sys, envMap, propMap);
        if (bind.isBlank()) {
            bind = DEFAULT_BIND;
        }
        boolean forceOpenInCi = parseBool(
                lookup("dashboard.forceOpenInCi", "SHAFT_DASHBOARD_FORCE_OPEN_IN_CI", sys, envMap, propMap), false);
        boolean openBrowserRaw = parseBool(
                lookup("dashboard.openBrowser", "SHAFT_DASHBOARD_OPEN_BROWSER", sys, envMap, propMap), true);
        boolean openBrowser = ci ? (forceOpenInCi && openBrowserRaw) : openBrowserRaw;
        boolean liveStream = parseBool(
                lookup("dashboard.liveStream", "SHAFT_DASHBOARD_LIVE_STREAM", sys, envMap, propMap), true);
        int keepAliveDefault = ci ? DEFAULT_KEEP_ALIVE_CI : DEFAULT_KEEP_ALIVE_LOCAL;
        int keepAliveSeconds = parseInt(
                lookup("dashboard.keepAliveSeconds", "SHAFT_DASHBOARD_KEEP_ALIVE_SECONDS", sys, envMap, propMap),
                keepAliveDefault);
        int retentionRuns = clamp(
                parseInt(lookup("dashboard.retentionRuns", "SHAFT_DASHBOARD_RETENTION_RUNS", sys, envMap, propMap),
                        DEFAULT_RETENTION_RUNS),
                MIN_RETENTION_RUNS, MAX_RETENTION_RUNS);
        boolean qualityGateEnabled = parseBool(
                lookup("dashboard.qualityGateEnabled", "SHAFT_DASHBOARD_QUALITY_GATE_ENABLED", sys, envMap, propMap),
                false);
        boolean quarantineEnabled = parseBool(
                lookup("dashboard.quarantineEnabled", "SHAFT_DASHBOARD_QUARANTINE_ENABLED", sys, envMap, propMap),
                false);

        return new DashboardPropertiesContract(
                enabled, port, bind, openBrowser, forceOpenInCi, liveStream,
                keepAliveSeconds, retentionRuns, qualityGateEnabled, quarantineEnabled);
    }

    /**
     * Returns whether the browser should auto-open given the current runtime environment.
     *
     * @param env process environment variables
     * @return {@code true} when auto-open is enabled and permitted in the current environment
     */
    public boolean shouldAutoOpenBrowser(Map<String, String> env) {
        if (!openBrowser) {
            return false;
        }
        Map<String, String> envMap = env == null ? Collections.emptyMap() : env;
        boolean ci = isTruthy(envMap.getOrDefault("CI", ""))
                || isTruthy(envMap.getOrDefault("GITHUB_ACTIONS", ""));
        return !ci || forceOpenInCi;
    }

    private static String lookup(
            String sysKey,
            String envKey,
            Properties sys,
            Map<String, String> env,
            Map<String, String> fileProps
    ) {
        String s = sys.getProperty(sysKey);
        if (s != null && !s.isBlank()) {
            return s.trim();
        }
        String e = env.get(envKey);
        if (e != null && !e.isBlank()) {
            return e.trim();
        }
        String f = fileProps.get(sysKey);
        if (f != null && !f.isBlank()) {
            return f.trim();
        }
        return "";
    }

    private static int parseInt(String val, int fallback) {
        if (val == null || val.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static boolean parseBool(String val, boolean fallback) {
        if (val == null || val.isBlank()) {
            return fallback;
        }
        String low = val.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(low) || "1".equals(low) || "yes".equals(low)) {
            return true;
        }
        if ("false".equals(low) || "0".equals(low) || "no".equals(low)) {
            return false;
        }
        return fallback;
    }

    private static boolean isTruthy(String val) {
        return parseBool(val, false);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
