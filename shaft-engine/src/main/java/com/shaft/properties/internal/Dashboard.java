package com.shaft.properties.internal;

import org.aeonbits.owner.Config.Sources;
import org.aeonbits.owner.ConfigFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Configuration properties interface for the SHAFT Live Dashboard ({@code dashboard.*}, #8862).
 *
 * <p>Use {@link #set()} to override values programmatically:
 * <pre>{@code
 * SHAFT.Properties.dashboard.set().enabled(true).port(18765);
 * }</pre>
 */
@SuppressWarnings("unused")
@Sources({"system:properties",
        "file:src/main/resources/properties/dashboard.properties",
        "file:src/main/resources/properties/custom.properties",
        "file:src/main/resources/properties/default/custom.properties",
        "classpath:dashboard.properties",
        "classpath:custom.properties"})
public interface Dashboard extends EngineProperties<Dashboard> {
    private static void setProperty(String key, String value) {
        ThreadLocalPropertiesManager.setProperty(key, value);
        Properties.dashboardOverride.set(ConfigFactory.create(
                Dashboard.class,
                ThreadLocalPropertiesManager.getOverrides()));
        EngineProperties.logPropertyUpdate(key, value);
    }

    /** Returns whether the in-process live dashboard cockpit auto-starts during test execution. */
    @Key("dashboard.enabled")
    @DefaultValue("false")
    boolean enabled();

    /** Returns HTTP bind port ({@code 0} picks an ephemeral port written to {@code .shaft-dashboard/live-endpoint.json}). */
    @Key("dashboard.port")
    @DefaultValue("18765")
    int port();

    /** Returns loopback bind address (fail-closed to loopback hosts by default). */
    @Key("dashboard.bind")
    @DefaultValue("127.0.0.1")
    String bind();

    /** Returns whether to open the default browser automatically on local runs (auto-disabled in CI). */
    @Key("dashboard.openBrowser")
    @DefaultValue("true")
    boolean openBrowser();

    /** Returns explicit override allowing browser auto-open even when {@code CI=true}. */
    @Key("dashboard.forceOpenInCi")
    @DefaultValue("false")
    boolean forceOpenInCi();

    /** Returns whether live SSE/NDJSON event streaming is active. */
    @Key("dashboard.liveStream")
    @DefaultValue("true")
    boolean liveStream();

    /** Returns seconds to keep the live cockpit open after run completion ({@code 120} local, {@code 0} CI). */
    @Key("dashboard.keepAliveSeconds")
    @DefaultValue("120")
    int keepAliveSeconds();

    /** Returns maximum bounded LRU runs retained in memory ({@code 1..500}). */
    @Key("dashboard.retentionRuns")
    @DefaultValue("30")
    int retentionRuns();

    /** Returns whether quality gate evaluation runs automatically at end of execution. */
    @Key("dashboard.qualityGateEnabled")
    @DefaultValue("false")
    boolean qualityGateEnabled();

    /** Returns whether hybrid flake quarantine evaluation is active. */
    @Key("dashboard.quarantineEnabled")
    @DefaultValue("false")
    boolean quarantineEnabled();

    /**
     * Resolves an immutable {@link DashboardPropertiesContract} combining current properties with {@code env}.
     *
     * @param env environment variable map (e.g. {@link System#getenv()})
     * @return resolved immutable dashboard contract
     */
    default DashboardPropertiesContract toContract(Map<String, String> env) {
        java.util.Properties mergedSys = new java.util.Properties();
        mergedSys.putAll(System.getProperties());
        java.util.Properties threadOverrides = ThreadLocalPropertiesManager.getOverrides();
        for (String name : threadOverrides.stringPropertyNames()) {
            String val = threadOverrides.getProperty(name);
            if (val != null) {
                mergedSys.setProperty(name, val);
            }
        }
        Map<String, String> fileProps = new LinkedHashMap<>();
        fileProps.put("dashboard.enabled", String.valueOf(enabled()));
        fileProps.put("dashboard.port", String.valueOf(port()));
        fileProps.put("dashboard.bind", bind());
        fileProps.put("dashboard.openBrowser", String.valueOf(openBrowser()));
        fileProps.put("dashboard.forceOpenInCi", String.valueOf(forceOpenInCi()));
        fileProps.put("dashboard.liveStream", String.valueOf(liveStream()));
        fileProps.put("dashboard.retentionRuns", String.valueOf(retentionRuns()));
        fileProps.put("dashboard.qualityGateEnabled", String.valueOf(qualityGateEnabled()));
        fileProps.put("dashboard.quarantineEnabled", String.valueOf(quarantineEnabled()));
        int ka = keepAliveSeconds();
        if (ka != DashboardPropertiesContract.DEFAULT_KEEP_ALIVE_LOCAL
                || threadOverrides.containsKey("dashboard.keepAliveSeconds")) {
            fileProps.put("dashboard.keepAliveSeconds", String.valueOf(ka));
        }
        return DashboardPropertiesContract.resolve(mergedSys, env, fileProps);
    }

    /**
     * Returns a fluent builder for current-thread overrides.
     *
     * @return current-thread property builder
     */
    @Override
    default DashboardPropertyBuilder set() {
        return new DashboardPropertyBuilder();
    }

    /** Fluent current-thread overrides for SHAFT Live Dashboard settings. */
    class DashboardPropertyBuilder implements EngineProperties.SetProperty {
        /** Sets enabled state for the current thread. */
        public DashboardPropertyBuilder enabled(boolean value) {
            setProperty("dashboard.enabled", String.valueOf(value));
            return this;
        }

        /** Sets HTTP bind port in {@code [0, 65535]} for the current thread. */
        public DashboardPropertyBuilder port(int value) {
            setProperty("dashboard.port", String.valueOf(Math.max(0, Math.min(65535, value))));
            return this;
        }

        /** Sets loopback bind host for the current thread. */
        public DashboardPropertyBuilder bind(String value) {
            setProperty("dashboard.bind", value == null || value.isBlank() ? DashboardPropertiesContract.DEFAULT_BIND : value.trim());
            return this;
        }

        /** Sets whether to auto-open browser locally for the current thread. */
        public DashboardPropertyBuilder openBrowser(boolean value) {
            setProperty("dashboard.openBrowser", String.valueOf(value));
            return this;
        }

        /** Sets whether to force browser auto-open in CI for the current thread. */
        public DashboardPropertyBuilder forceOpenInCi(boolean value) {
            setProperty("dashboard.forceOpenInCi", String.valueOf(value));
            return this;
        }

        /** Sets whether live SSE streaming is enabled for the current thread. */
        public DashboardPropertyBuilder liveStream(boolean value) {
            setProperty("dashboard.liveStream", String.valueOf(value));
            return this;
        }

        /** Sets post-run keep-alive duration in seconds for the current thread. */
        public DashboardPropertyBuilder keepAliveSeconds(int value) {
            setProperty("dashboard.keepAliveSeconds", String.valueOf(Math.max(0, value)));
            return this;
        }

        /** Sets bounded LRU retained run count ({@code 1..500}) for the current thread. */
        public DashboardPropertyBuilder retentionRuns(int value) {
            int clamped = Math.max(
                    DashboardPropertiesContract.MIN_RETENTION_RUNS,
                    Math.min(DashboardPropertiesContract.MAX_RETENTION_RUNS, value));
            setProperty("dashboard.retentionRuns", String.valueOf(clamped));
            return this;
        }

        /** Sets whether quality gate evaluation is enabled for the current thread. */
        public DashboardPropertyBuilder qualityGateEnabled(boolean value) {
            setProperty("dashboard.qualityGateEnabled", String.valueOf(value));
            return this;
        }

        /** Sets whether quarantine evaluation is enabled for the current thread. */
        public DashboardPropertyBuilder quarantineEnabled(boolean value) {
            setProperty("dashboard.quarantineEnabled", String.valueOf(value));
            return this;
        }
    }
}
