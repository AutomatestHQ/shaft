package com.shaft.dashboard.results;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Map;

/**
 * {@link java.util.ServiceLoader} bridge activating {@link ShaftDoctorAnalyticsDelegate} only when
 * {@code shaft-doctor} classes are present on the runtime classpath (#8874).
 */
public final class ShaftDoctorAnalyticsProvider implements DoctorAnalyticsProvider {

    private static final String DOCTOR_PROBE_CLASS = "com.shaft.doctor.history.AllureHistoryIngestor";

    /** Public no-arg constructor required by {@link java.util.ServiceLoader}. */
    public ShaftDoctorAnalyticsProvider() {
    }

    @Override
    public boolean isAvailable() {
        try {
            Class.forName(DOCTOR_PROBE_CLASS, false, ShaftDoctorAnalyticsProvider.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    @Override
    public Map<String, Object> analyze(
            Path repoRoot, @Nullable String archiveFolder, int window, int threshold) {
        return new ShaftDoctorAnalyticsDelegate(repoRoot).analyze(archiveFolder, window, threshold);
    }

    @Override
    public Map<String, Object> confirmLabel(Path repoRoot, String signature, String causeToken) {
        return new ShaftDoctorAnalyticsDelegate(repoRoot).confirmLabel(signature, causeToken);
    }

    @Override
    public Map<String, Object> updateMute(Path repoRoot, Map<String, Object> body) {
        return new ShaftDoctorAnalyticsDelegate(repoRoot).updateMute(body);
    }
}
