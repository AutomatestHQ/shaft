package com.shaft.dashboard.runner;

import com.shaft.dashboard.secrets.SecretsStore;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tracks owned cloud session IDs parsed from streamed run logs and terminates strictly those
 * owned sessions when a Dashboard cloud run is stopped (never listing or killing unrelated runs).
 */
final class CloudSessionLifecycle {

    static final String DEFAULT_API_BASE_URL = "https://api-cloud.browserstack.com";
    private static final int MAX_OWNED_SESSIONS = 64;

    private static final Pattern SAFE_SESSION_ID = Pattern.compile("^[A-Za-z0-9_-]{8,128}$");
    private static final Pattern BS_SESSION_URL = Pattern.compile(
            "(?:app-automate|automate)\\.browserstack\\.com/(?:[A-Za-z0-9_./-]{0,160}/)?sessions/([A-Za-z0-9_-]{8,128})");
    private static final Pattern EXPLICIT_SESSION_ID = Pattern.compile(
            "(?i)(?:session\\s+id\\s*(?:is|:|=)|\\bsessionId\\s*=|\\bsession_id\\s*=)\\s*[\"']?([A-Za-z0-9_-]{8,128})");
    private static final Pattern REMOTE_WEBDRIVER_ID = Pattern.compile(
            "RemoteWebDriver[^\\r\\n()]{0,120}\\(([A-Za-z0-9_-]{8,128})\\)");

    private static final List<Pattern> SESSION_PATTERNS = List.of(
            BS_SESSION_URL, EXPLICIT_SESSION_ID, REMOTE_WEBDRIVER_ID);

    private static final List<String> BS_USERNAME_KEYS = List.of(
            "browserStack.userName", "browserStack.username", "BROWSERSTACK_USERNAME");
    private static final List<String> BS_ACCESS_KEY_KEYS = List.of(
            "browserStack.accessKey", "BROWSERSTACK_ACCESS_KEY");

    private enum StopOutcome {
        TERMINATED, FAILED, INTERRUPTED
    }

    private final @Nullable SecretsStore secretsStore;
    private final String apiBaseUrl;
    private final HttpClient http;

    CloudSessionLifecycle(@Nullable SecretsStore secretsStore) {
        this(secretsStore, DEFAULT_API_BASE_URL,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
    }

    CloudSessionLifecycle(@Nullable SecretsStore secretsStore, String apiBaseUrl, HttpClient http) {
        this.secretsStore = secretsStore;
        this.apiBaseUrl = stripTrailingSlash(apiBaseUrl);
        this.http = http;
    }

    /** Extracts allowlisted remote session IDs from a single streamed log line. */
    static Set<String> extractSessionIds(@Nullable String line) {
        if (line == null || line.isBlank()) {
            return Set.of();
        }
        Set<String> found = new LinkedHashSet<>();
        captureSessionIds(line, found);
        return found.isEmpty() ? Set.of() : Set.copyOf(found);
    }

    /** Appends any allowlisted remote session IDs found in {@code line} into {@code sink}. */
    static void captureSessionIds(@Nullable String line, Set<String> sink) {
        if (line == null || line.isBlank() || sink.size() >= MAX_OWNED_SESSIONS) {
            return;
        }
        for (Pattern pattern : SESSION_PATTERNS) {
            Matcher matcher = pattern.matcher(line);
            while (matcher.find() && sink.size() < MAX_OWNED_SESSIONS) {
                String candidate = matcher.group(1);
                if (candidate != null && SAFE_SESSION_ID.matcher(candidate).matches()) {
                    sink.add(candidate);
                }
            }
        }
    }

    /**
     * Terminates strictly the {@code ownedSessionIds} captured from the stopped cloud run.
     *
     * @return count of owned sessions successfully terminated (HTTP 2xx or already 404)
     */
    int terminateOwnedCloudSessions(
            String target,
            String platform,
            Set<String> ownedSessionIds,
            Consumer<String> log) {
        String normTarget = target.trim().toLowerCase(Locale.ROOT);
        if (!"browserstack".equals(normTarget) || ownedSessionIds.isEmpty()) {
            return 0;
        }
        String user = resolveCredential(BS_USERNAME_KEYS);
        String key = resolveCredential(BS_ACCESS_KEY_KEYS);
        if (user == null || key == null) {
            log.accept("[cloud] BrowserStack credentials unavailable — skipped stopping owned session(s).");
            return 0;
        }
        String endpointPrefix = resolveBrowserStackSessionsPath(platform);
        String authHeader = "Basic " + Base64.getEncoder()
                .encodeToString((user + ":" + key).getBytes(StandardCharsets.UTF_8));
        int terminated = 0;
        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        // Stopped task threads are interrupted by stopTask(); temporarily clear interrupt status
        // so the bounded cleanup DELETE requests can complete, then restore it in finally.
        boolean wasInterrupted = Thread.interrupted();
        try {
            for (String id : ownedSessionIds) {
                if (!SAFE_SESSION_ID.matcher(id).matches()) {
                    continue;
                }
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    log.accept("[cloud] Reached 15s total cleanup budget while stopping owned BrowserStack sessions.");
                    break;
                }
                Duration perCallTimeout = Duration.ofNanos(
                        Math.min(Duration.ofSeconds(5).toNanos(), Math.max(1_000_000L, remainingNanos)));
                StopOutcome outcome = deleteBrowserStackSession(endpointPrefix, id, authHeader, perCallTimeout, log);
                if (outcome == StopOutcome.INTERRUPTED) {
                    wasInterrupted = true;
                    break;
                }
                if (outcome == StopOutcome.TERMINATED) {
                    terminated++;
                }
            }
        } finally {
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return terminated;
    }

    private static String resolveBrowserStackSessionsPath(String platform) {
        String normPlatform = platform.trim().toLowerCase(Locale.ROOT);
        return ("android".equals(normPlatform) || "ios".equals(normPlatform))
                ? "/app-automate/sessions/"
                : "/automate/sessions/";
    }

    private StopOutcome deleteBrowserStackSession(
            String endpointPrefix, String sessionId, String authHeader, Duration timeout, Consumer<String> log) {
        URI uri = URI.create(apiBaseUrl + endpointPrefix + sessionId + ".json");
        try {
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .header("Authorization", authHeader)
                    .timeout(timeout)
                    .DELETE()
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            int status = resp.statusCode();
            if ((status >= 200 && status < 300) || status == 404) {
                log.accept("[cloud] Terminated owned BrowserStack session " + sessionId + " (HTTP " + status + ").");
                return StopOutcome.TERMINATED;
            }
            log.accept("[cloud] BrowserStack session stop returned HTTP " + status + " for " + sessionId + ".");
            return StopOutcome.FAILED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return StopOutcome.INTERRUPTED;
        } catch (IOException | RuntimeException e) {
            log.accept("[cloud] Failed to terminate owned BrowserStack session " + sessionId + ": " + e.getMessage());
            return StopOutcome.FAILED;
        }
    }

    private @Nullable String resolveCredential(List<String> keys) {
        for (String k : keys) {
            String value = secretsStore != null ? secretsStore.resolveSecret(k) : System.getenv(k);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
