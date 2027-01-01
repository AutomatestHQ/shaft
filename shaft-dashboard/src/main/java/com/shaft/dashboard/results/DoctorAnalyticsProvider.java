package com.shaft.dashboard.results;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Map;

/**
 * Optional {@link java.util.ServiceLoader} SPI for {@code shaft-doctor} failure intelligence (#8874).
 * Allows the slim standalone {@code shaft-dashboard} JAR (&lt; 5 MB) to boot and serve all dashboard
 * features with zero runtime dependency on {@code shaft-doctor} or {@code shaft-engine}, while
 * automatically activating full Doctor analytics whenever {@code shaft-doctor} is on the classpath.
 */
public interface DoctorAnalyticsProvider {

    /**
     * Returns whether this provider's runtime dependencies (e.g. {@code shaft-doctor}) are present.
     *
     * @return {@code true} if the provider can execute analytics requests
     */
    boolean isAvailable();

    /**
     * Computes unified failure intelligence for {@code repoRoot} or an archived run.
     *
     * @param repoRoot      repository root path
     * @param archiveFolder optional archive folder name under {@code target/run-archive/}
     * @param window        max newest launches for flake/smart-tag analysis
     * @param threshold     minimum pass/fail flips to mark flaky
     * @return unified analytics response map
     */
    Map<String, Object> analyze(Path repoRoot, @Nullable String archiveFolder, int window, int threshold);

    /**
     * Persists a user-confirmed Doctor cause category.
     *
     * @param repoRoot   repository root path
     * @param signature  failure cluster signature
     * @param causeToken confirmed cause category token
     * @return confirmation payload
     */
    Map<String, Object> confirmLabel(Path repoRoot, String signature, String causeToken);

    /**
     * Adds, removes, or observes a local test mute.
     *
     * @param repoRoot repository root path
     * @param body     request body map
     * @return updated mute payload
     */
    Map<String, Object> updateMute(Path repoRoot, Map<String, Object> body);
}
