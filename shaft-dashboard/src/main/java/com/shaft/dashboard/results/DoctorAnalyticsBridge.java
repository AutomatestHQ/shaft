package com.shaft.dashboard.results;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * Offline failure-intelligence bridge backed by an optional {@link ServiceLoader}-discovered
 * {@link DoctorAnalyticsProvider} (#8874). When {@code shaft-doctor} is on the classpath
 * (such as via {@code shaft-cli}), delegates to full Doctor analytics; in the slim standalone
 * dashboard JAR (&lt; 5 MB), degrades gracefully with a clear UI status indicator and hint.
 */
public final class DoctorAnalyticsBridge {

    /** User-facing guidance surfaced when {@code shaft-doctor} is absent from the runtime classpath. */
    public static final String UNAVAILABLE_HINT =
            "SHAFT Doctor analytics is not bundled in the slim standalone dashboard JAR. "
                    + "Run via `shaft-cli dashboard` or add `io.github.shafthq:shaft-doctor` to the classpath "
                    + "to enable flake detection, error clustering, confirmed labels, and Heal insights.";

    private final Path repoRoot;
    private final @Nullable DoctorAnalyticsProvider provider;

    /** Creates a Doctor/Heal analytics bridge rooted at {@code repoRoot}, discovering providers via {@link ServiceLoader}. */
    public DoctorAnalyticsBridge(Path repoRoot) {
        this(repoRoot, discoverProvider());
    }

    DoctorAnalyticsBridge(Path repoRoot, @Nullable DoctorAnalyticsProvider provider) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.provider = (provider != null && safeIsAvailable(provider)) ? provider : null;
    }

    /** Returns whether a {@code shaft-doctor} {@link DoctorAnalyticsProvider} is active on this classpath. */
    public boolean isDoctorAvailable() {
        return provider != null;
    }

    /**
     * Computes unified failure intelligence for the current workspace or an archived run,
     * or returns a graceful unavailable payload when {@code shaft-doctor} is absent.
     *
     * @param archiveFolder optional archive folder under {@code target/run-archive/}
     * @param window        max newest launches for flake/smart-tag analysis (default 10)
     * @param threshold     minimum pass/fail flips to mark flaky (default 3)
     * @return unified analytics response map
     */
    public Map<String, Object> analyze(@Nullable String archiveFolder, int window, int threshold) {
        if (provider != null) {
            return provider.analyze(repoRoot, archiveFolder, window, threshold);
        }
        return buildUnavailableResponse(archiveFolder, window, threshold);
    }

    /**
     * Persists a user-confirmed Doctor cause category into {@code .shaft/doctor-confirmed-labels.json}.
     */
    public Map<String, Object> confirmLabel(String signature, String causeToken) {
        if (provider == null) {
            throw new IllegalStateException(UNAVAILABLE_HINT);
        }
        return provider.confirmLabel(repoRoot, signature, causeToken);
    }

    /**
     * Adds, removes, or observes a local test mute. Never modifies Maven Surefire excludes.
     */
    public Map<String, Object> updateMute(Map<String, Object> body) {
        if (provider == null) {
            throw new IllegalStateException(UNAVAILABLE_HINT);
        }
        return provider.updateMute(repoRoot, body);
    }

    private static @Nullable DoctorAnalyticsProvider discoverProvider() {
        try {
            var it = ServiceLoader.load(DoctorAnalyticsProvider.class).iterator();
            while (it.hasNext()) {
                try {
                    DoctorAnalyticsProvider candidate = it.next();
                    if (candidate != null && safeIsAvailable(candidate)) {
                        return candidate;
                    }
                } catch (ServiceConfigurationError | LinkageError ignored) {
                    // Ignore optional provider whose backing classes are absent.
                }
            }
        } catch (ServiceConfigurationError | LinkageError ignored) {
            // Fall through to graceful unavailable mode.
        }
        return null;
    }

    private static boolean safeIsAvailable(DoctorAnalyticsProvider candidate) {
        try {
            return candidate.isAvailable();
        } catch (LinkageError | RuntimeException e) {
            return false;
        }
    }

    private static Map<String, Object> buildUnavailableResponse(
            @Nullable String archiveFolder, int window, int threshold) {
        int safeWindow = window <= 0 ? 10 : Math.min(window, 50);
        int safeThreshold = threshold <= 0 ? 3 : threshold;
        String cleanArchive = archiveFolder == null ? "" : archiveFolder.trim();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemaVersion", "1.0");
        out.put("doctorAvailable", false);
        out.put("doctorUnavailableHint", UNAVAILABLE_HINT);
        out.put("source", cleanArchive.isEmpty() ? "current" : cleanArchive);
        out.put("window", safeWindow);
        out.put("threshold", safeThreshold);
        out.put("history", Map.of(
                "empty", true,
                "emptyMessage", UNAVAILABLE_HINT,
                "launchCount", 0,
                "testCount", 0,
                "retryGroupCount", 0,
                "warnings", List.of()));
        out.put("flakes", Map.of("rows", List.of(), "empty", true, "emptyMessage", UNAVAILABLE_HINT));
        out.put("errorClusters", Map.of(
                "clusters", List.of(), "clusterCount", 0, "impactedTestCount", 0,
                "empty", true, "emptyMessage", UNAVAILABLE_HINT));
        out.put("smartTags", Map.of("rows", List.of(), "empty", true, "emptyMessage", UNAVAILABLE_HINT));
        out.put("doctorLabels", Map.of(
                "labels", Map.of(),
                "suggestions", Map.of(),
                "categories", List.of("PRODUCT", "TEST", "ENVIRONMENT", "LOCATOR", "TIMING")));
        out.put("mutes", Map.of("entries", List.of(), "empty", true, "emptyMessage", UNAVAILABLE_HINT));
        out.put("healInsights", Map.of(
                "insights", List.of(), "statusCounts", List.of(), "totalReports", 0,
                "empty", true, "emptyMessage", UNAVAILABLE_HINT, "readOnly", true));
        return out;
    }
}
