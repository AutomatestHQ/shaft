package com.shaft.driver.internal.DriverFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shaft.properties.internal.Properties;
import com.shaft.tools.io.ReportManager;
import org.apache.logging.log4j.Level;

import javax.annotation.Nullable;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Opt-in, fail-closed cleaner that terminates orphaned running BrowserStack sessions belonging
 * strictly to the configured {@code browserStack.projectName} and {@code browserStack.buildName}.
 * Disabled by default ({@code browserStack.cleanupOrphanSessions=false}).
 */
public final class BrowserStackOrphanSessionCleaner {
    /** Default BrowserStack REST API base URL. */
    public static final String DEFAULT_API_BASE_URL = "https://api-cloud.browserstack.com";
    /** Default bounded connect and request timeout per REST call. */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[A-Za-z0-9_-]{1,128}$");

    private BrowserStackOrphanSessionCleaner() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Runs orphan cleanup when {@code browserStack.cleanupOrphanSessions} is {@code true}.
     * Uses explicit {@code browserStack.projectName} and {@code browserStack.buildName} values
     * (never auto-generated fallbacks) and fails closed if either is blank.
     *
     * @param isAppAutomate {@code true} to target App Automate; {@code false} for Automate
     * @return the number of orphaned running sessions terminated
     */
    public static int cleanupIfEnabled(boolean isAppAutomate) {
        if (!Properties.browserStack.cleanupOrphanSessions()) {
            return 0;
        }
        return cleanupOrphanSessions(
                DEFAULT_API_BASE_URL,
                createDefaultHttpClient(DEFAULT_TIMEOUT),
                DEFAULT_TIMEOUT,
                isAppAutomate,
                Properties.browserStack.userName(),
                Properties.browserStack.accessKey(),
                Properties.browserStack.projectName(),
                Properties.browserStack.buildName());
    }

    /**
     * Cleans up running BrowserStack sessions matching BOTH {@code projectName} and {@code buildName}.
     * Never throws; network, auth, or parsing errors are logged as warnings and stop cleanup safely.
     *
     * @param apiBaseUrl    BrowserStack REST API base URL
     * @param httpClient    HTTP client used to execute API requests
     * @param timeout       per-request timeout
     * @param isAppAutomate {@code true} for App Automate ({@code app-automate}); {@code false} for Automate ({@code automate})
     * @param userName      BrowserStack username
     * @param accessKey     BrowserStack access key (never logged)
     * @param projectName   exact BrowserStack project name (required, non-blank)
     * @param buildName     exact BrowserStack build name (required, non-blank)
     * @return the number of orphaned running sessions terminated with HTTP 2xx
     */
    public static int cleanupOrphanSessions(
            @Nullable String apiBaseUrl,
            @Nullable HttpClient httpClient,
            @Nullable Duration timeout,
            boolean isAppAutomate,
            @Nullable String userName,
            @Nullable String accessKey,
            @Nullable String projectName,
            @Nullable String buildName) {
        CleanupScope scope = resolveScope(apiBaseUrl, httpClient, userName, accessKey, projectName, buildName);
        if (scope == null) {
            return 0;
        }
        Duration effectiveTimeout = timeout != null ? timeout : DEFAULT_TIMEOUT;
        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        String base = stripTrailingSlashes(scope.apiBaseUrl().trim());
        String product = isAppAutomate ? "app-automate" : "automate";
        String authHeader = buildBasicAuthHeader(scope.userName(), scope.accessKey());

        List<String> buildIds = findMatchingRunningBuildIds(
                scope.httpClient(), effectiveTimeout, base, product, authHeader, scope.projectName(), scope.buildName());
        int deleted = 0;
        for (String buildId : buildIds) {
            if (System.nanoTime() >= deadlineNanos) {
                break;
            }
            deleted += cleanupBuildSessions(
                    scope.httpClient(), effectiveTimeout, deadlineNanos, base, product, authHeader, buildId,
                    scope.projectName(), scope.buildName());
        }
        if (deleted > 0) {
            ReportManager.logDiscrete("Cleaned up " + deleted + " orphaned BrowserStack " + product
                    + " session(s) for project '" + scope.projectName() + "', build '" + scope.buildName() + "'.", Level.INFO);
        }
        return deleted;
    }

    @Nullable
    private static CleanupScope resolveScope(
            @Nullable String apiBaseUrl,
            @Nullable HttpClient httpClient,
            @Nullable String userName,
            @Nullable String accessKey,
            @Nullable String projectName,
            @Nullable String buildName) {
        if (projectName == null || projectName.isBlank() || buildName == null || buildName.isBlank()) {
            ReportManager.logDiscrete(
                    "Skipping BrowserStack orphan session cleanup: both browserStack.projectName and "
                            + "browserStack.buildName must be non-blank.", Level.WARN);
            return null;
        }
        if (userName == null || userName.isBlank() || accessKey == null || accessKey.isBlank()) {
            ReportManager.logDiscrete(
                    "Skipping BrowserStack orphan session cleanup: BrowserStack credentials are blank.", Level.WARN);
            return null;
        }
        if (apiBaseUrl == null || apiBaseUrl.isBlank() || httpClient == null) {
            ReportManager.logDiscrete(
                    "Skipping BrowserStack orphan session cleanup: invalid API base URL or HTTP client.", Level.WARN);
            return null;
        }
        return new CleanupScope(apiBaseUrl, httpClient, userName, accessKey, projectName, buildName);
    }

    private static List<String> findMatchingRunningBuildIds(
            HttpClient client,
            Duration timeout,
            String base,
            String product,
            String authHeader,
            String projectName,
            String buildName) {
        URI buildsUri = URI.create(base + "/" + product + "/builds.json?status=running");
        String body = sendGet(client, buildsUri, authHeader, timeout);
        if (body == null) {
            return List.of();
        }
        return extractMatchingBuildIds(body, projectName, buildName);
    }

    private static int cleanupBuildSessions(
            HttpClient client,
            Duration timeout,
            long deadlineNanos,
            String base,
            String product,
            String authHeader,
            String buildId,
            String projectName,
            String buildName) {
        if (!isSafePathSegment(buildId)) {
            return 0;
        }
        Duration getTimeout = boundedTimeout(timeout, deadlineNanos);
        if (getTimeout == null) {
            return 0;
        }
        URI sessionsUri = URI.create(base + "/" + product + "/builds/" + encodeSegment(buildId) + "/sessions.json?status=running");
        String body = sendGet(client, sessionsUri, authHeader, getTimeout);
        if (body == null) {
            return 0;
        }
        return deleteMatchingSessions(client, timeout, deadlineNanos, base, product, authHeader,
                extractMatchingRunningSessionIds(body, projectName, buildName));
    }

    private static int deleteMatchingSessions(
            HttpClient client,
            Duration timeout,
            long deadlineNanos,
            String base,
            String product,
            String authHeader,
            List<String> sessionIds) {
        int deleted = 0;
        for (String sessionId : sessionIds) {
            if (!isSafePathSegment(sessionId)) {
                continue;
            }
            Duration delTimeout = boundedTimeout(timeout, deadlineNanos);
            if (delTimeout == null) {
                break;
            }
            URI deleteUri = URI.create(base + "/" + product + "/sessions/" + encodeSegment(sessionId) + ".json");
            if (sendDelete(client, deleteUri, authHeader, delTimeout)) {
                deleted++;
            }
        }
        return deleted;
    }

    @Nullable
    private static Duration boundedTimeout(Duration timeout, long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0L) {
            return null;
        }
        return remaining < timeout.toNanos()
                ? Duration.ofNanos(Math.max(1_000_000L, remaining))
                : timeout;
    }

    static List<String> extractMatchingBuildIds(String buildsJson, String projectName, String buildName) {
        JsonNode root = parseJsonArray(buildsJson, "builds");
        if (root == null) {
            return List.of();
        }
        List<String> matching = new ArrayList<>();
        for (JsonNode entry : root) {
            JsonNode build = entry.has("automation_build") ? entry.path("automation_build") : entry;
            if (matchesBuildScope(build, projectName, buildName)) {
                String buildId = readId(build);
                if (!buildId.isBlank()) {
                    matching.add(buildId);
                }
            }
        }
        return matching;
    }

    static List<String> extractMatchingRunningSessionIds(String sessionsJson, String projectName, String buildName) {
        JsonNode root = parseJsonArray(sessionsJson, "sessions");
        if (root == null) {
            return List.of();
        }
        List<String> matching = new ArrayList<>();
        for (JsonNode entry : root) {
            JsonNode session = entry.has("automation_session") ? entry.path("automation_session") : entry;
            if (matchesRunningSessionScope(session, projectName, buildName)) {
                String sessionId = readId(session);
                if (!sessionId.isBlank()) {
                    matching.add(sessionId);
                }
            }
        }
        return matching;
    }

    private static boolean matchesBuildScope(JsonNode build, String projectName, String buildName) {
        String entryProject = build.path("project_name").asText("");
        String entryBuild = build.path("name").asText("");
        String status = build.path("status").asText("");
        boolean statusOk = status.isBlank() || "running".equalsIgnoreCase(status);
        return statusOk && projectName.equals(entryProject) && buildName.equals(entryBuild);
    }

    private static boolean matchesRunningSessionScope(JsonNode session, String projectName, String buildName) {
        if (!"running".equalsIgnoreCase(session.path("status").asText(""))) {
            return false;
        }
        String sessionProject = session.path("project_name").asText("");
        if (!sessionProject.isBlank() && !projectName.equals(sessionProject)) {
            return false;
        }
        String sessionBuild = session.path("build_name").asText("");
        return sessionBuild.isBlank() || buildName.equals(sessionBuild);
    }

    private static String readId(JsonNode node) {
        String hashedId = node.path("hashed_id").asText("");
        if (!hashedId.isBlank()) {
            return hashedId;
        }
        return node.path("id").asText("");
    }

    @Nullable
    private static JsonNode parseJsonArray(@Nullable String json, String label) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode root = JSON.readTree(json);
            return root.isArray() ? root : null;
        } catch (IOException e) {
            ReportManager.logDiscrete(
                    "Could not parse BrowserStack " + label + " JSON during orphan cleanup: " + e.getMessage(),
                    Level.WARN);
            return null;
        }
    }

    @Nullable
    private static String sendGet(HttpClient client, URI uri, String authHeader, Duration timeout) {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Authorization", authHeader)
                .GET()
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                ReportManager.logDiscrete(
                        "BrowserStack orphan cleanup GET " + uri.getPath() + " returned HTTP " + status + ".",
                        Level.WARN);
                return null;
            }
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ReportManager.logDiscrete("BrowserStack orphan cleanup GET interrupted for " + uri.getPath() + ".", Level.WARN);
            return null;
        } catch (IOException | RuntimeException e) {
            ReportManager.logDiscrete(
                    "BrowserStack orphan cleanup GET failed for " + uri.getPath() + ": " + e.getClass().getSimpleName(),
                    Level.WARN);
            return null;
        }
    }

    private static boolean sendDelete(HttpClient client, URI uri, String authHeader, Duration timeout) {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Authorization", authHeader)
                .DELETE()
                .build();
        try {
            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                ReportManager.logDiscrete(
                        "BrowserStack orphan cleanup DELETE " + uri.getPath() + " returned HTTP " + status + ".",
                        Level.WARN);
                return false;
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ReportManager.logDiscrete("BrowserStack orphan cleanup DELETE interrupted for " + uri.getPath() + ".", Level.WARN);
            return false;
        } catch (IOException | RuntimeException e) {
            ReportManager.logDiscrete(
                    "BrowserStack orphan cleanup DELETE failed for " + uri.getPath() + ": " + e.getClass().getSimpleName(),
                    Level.WARN);
            return false;
        }
    }

    private static String buildBasicAuthHeader(String userName, String accessKey) {
        String token = Base64.getEncoder().encodeToString((userName + ":" + accessKey).getBytes(StandardCharsets.UTF_8));
        return "Basic " + token;
    }

    private static boolean isSafePathSegment(@Nullable String value) {
        return value != null && SAFE_SEGMENT.matcher(value).matches();
    }

    private static String encodeSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String stripTrailingSlashes(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }

    private static HttpClient createDefaultHttpClient(Duration timeout) {
        return HttpClient.newBuilder()
                .connectTimeout(timeout)
                .build();
    }

    private record CleanupScope(
            String apiBaseUrl,
            HttpClient httpClient,
            String userName,
            String accessKey,
            String projectName,
            String buildName) {
    }
}
