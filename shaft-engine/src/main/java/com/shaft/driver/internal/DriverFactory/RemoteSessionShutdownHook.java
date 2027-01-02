package com.shaft.driver.internal.DriverFactory;

import com.epam.healenium.SelfHealingDriver;
import com.shaft.tools.io.ReportManager;
import io.appium.java_client.AppiumDriver;
import org.apache.logging.log4j.Level;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WrapsDriver;
import org.openqa.selenium.remote.HttpCommandExecutor;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.remote.service.DriverCommandExecutor;

import javax.annotation.Nullable;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Registers active remote WebDriver/Appium sessions owned by this JVM and issues bounded
 * best-effort {@code DELETE /session/<id>} requests on JVM shutdown so abruptly terminated
 * test runs do not leave orphaned sessions running on remote grids or cloud providers.
 */
final class RemoteSessionShutdownHook {
    static final String SHUTDOWN_HOOK_THREAD_NAME = "shaft-remote-session-shutdown";
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    private static final ConcurrentHashMap<String, RegisteredSession> REGISTERED_SESSIONS = new ConcurrentHashMap<>();
    private static final Map<WebDriver, String> DRIVER_TO_SESSION_ID =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private static final AtomicBoolean HOOK_REGISTERED = new AtomicBoolean(false);

    @Nullable
    private static volatile HttpClient configuredHttpClient;
    private static volatile Duration configuredTimeout = DEFAULT_TIMEOUT;

    record RegisteredSession(String sessionId, URI deleteUri, @Nullable String basicAuthHeader) {
    }

    private record RawSessionInfo(String sessionId, URI hubUri) {
    }

    private RemoteSessionShutdownHook() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Registers an owned remote WebDriver/Appium session for best-effort teardown on JVM shutdown.
     * Local {@link DriverCommandExecutor} drivers and live-attached browser sessions are ignored.
     *
     * @param driver       the WebDriver instance being registered
     * @param targetHubUrl optional configured remote hub URL (preferred when available to preserve auth)
     */
    static void register(@Nullable WebDriver driver, @Nullable String targetHubUrl) {
        if (driver == null || BrowserLiveAttachResolver.isLiveAttached(driver)) {
            return;
        }
        RawSessionInfo info = extractSessionInfo(driver, targetHubUrl);
        if (info == null) {
            return;
        }
        URI deleteUri = buildDeleteSessionUri(info.hubUri(), info.sessionId());
        String basicAuthHeader = extractBasicAuthHeader(info.hubUri());
        REGISTERED_SESSIONS.put(info.sessionId(), new RegisteredSession(info.sessionId(), deleteUri, basicAuthHeader));
        DRIVER_TO_SESSION_ID.put(driver, info.sessionId());
        registerHookIfNeeded();
    }

    /**
     * Unregisters a driver that has been closed or replaced during normal teardown so the
     * shutdown hook will never issue a duplicate {@code DELETE}.
     *
     * @param driver the WebDriver instance being closed or replaced
     */
    static void unregister(@Nullable WebDriver driver) {
        if (driver == null) {
            return;
        }
        String sessionId = DRIVER_TO_SESSION_ID.remove(driver);
        if (sessionId != null) {
            REGISTERED_SESSIONS.remove(sessionId);
            return;
        }
        RawSessionInfo info = extractSessionInfo(driver, null);
        if (info != null) {
            REGISTERED_SESSIONS.remove(info.sessionId());
        }
    }

    /**
     * Executes best-effort bounded {@code DELETE} requests for every still-registered owned session.
     * Safe to invoke during JVM shutdown or directly from unit tests; never throws.
     *
     * @return the number of registered sessions for which a {@code DELETE} succeeded with HTTP 2xx
     */
    static int runShutdownCleanup() {
        List<RegisteredSession> snapshot = drainRegisteredSessions();
        if (snapshot.isEmpty()) {
            return 0;
        }
        Duration timeout = configuredTimeout;
        Duration threeCalls = timeout.multipliedBy(3);
        Duration totalBudget = threeCalls.compareTo(Duration.ofSeconds(15)) < 0
                ? threeCalls
                : Duration.ofSeconds(15);
        long deadlineNanos = System.nanoTime() + totalBudget.toNanos();
        HttpClient client = configuredHttpClient != null
                ? configuredHttpClient
                : createDefaultHttpClient(timeout);
        int deleted = 0;
        for (RegisteredSession session : snapshot) {
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                break;
            }
            Duration perCallTimeout = remainingNanos < timeout.toNanos()
                    ? Duration.ofNanos(Math.max(1_000_000L, remainingNanos))
                    : timeout;
            if (sendDeleteBestEffort(client, session, perCallTimeout)) {
                deleted++;
            }
        }
        return deleted;
    }

    static int registeredCount() {
        return REGISTERED_SESSIONS.size();
    }

    static void configureForTests(@Nullable HttpClient httpClient, @Nullable Duration timeout) {
        configuredHttpClient = httpClient;
        configuredTimeout = timeout != null ? timeout : DEFAULT_TIMEOUT;
    }

    static void resetForTests() {
        REGISTERED_SESSIONS.clear();
        DRIVER_TO_SESSION_ID.clear();
        configuredHttpClient = null;
        configuredTimeout = DEFAULT_TIMEOUT;
    }

    static URI buildDeleteSessionUri(URI baseUri, String sessionId) {
        String encodedId = URLEncoder.encode(sessionId, StandardCharsets.UTF_8).replace("+", "%20");
        String path = baseUri.getPath();
        String normalizedPath = (path == null || path.isBlank()) ? "/" : (path.endsWith("/") ? path : path + "/");
        String host = baseUri.getHost();
        String cleanHost = (host.contains(":") && !host.startsWith("[")) ? "[" + host + "]" : host;
        String authority = baseUri.getPort() != -1 ? cleanHost + ":" + baseUri.getPort() : cleanHost;
        return URI.create(baseUri.getScheme().toLowerCase(Locale.ROOT) + "://" + authority + normalizedPath + "session/" + encodedId);
    }

    @Nullable
    static String extractBasicAuthHeader(URI hubUri) {
        String userInfo = hubUri.getUserInfo();
        if (userInfo == null || userInfo.isEmpty()) {
            return null;
        }
        String encoded = Base64.getEncoder().encodeToString(userInfo.getBytes(StandardCharsets.UTF_8));
        return "Basic " + encoded;
    }

    private static List<RegisteredSession> drainRegisteredSessions() {
        List<RegisteredSession> snapshot = new ArrayList<>();
        for (Map.Entry<String, RegisteredSession> entry : REGISTERED_SESSIONS.entrySet()) {
            if (REGISTERED_SESSIONS.remove(entry.getKey(), entry.getValue())) {
                snapshot.add(entry.getValue());
            }
        }
        DRIVER_TO_SESSION_ID.clear();
        return snapshot;
    }

    private static boolean sendDeleteBestEffort(HttpClient client, RegisteredSession session, Duration timeout) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(session.deleteUri())
                    .timeout(timeout)
                    .DELETE();
            if (session.basicAuthHeader() != null) {
                builder.header("Authorization", session.basicAuthHeader());
            }
            HttpResponse<Void> response = client.send(builder.build(), HttpResponse.BodyHandlers.discarding());
            int status = response.statusCode();
            logSafely("Shutdown cleanup DELETE " + session.deleteUri() + " returned HTTP " + status + ".", Level.DEBUG);
            return status >= 200 && status < 300;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logSafely("Shutdown cleanup interrupted for " + session.deleteUri() + ".", Level.DEBUG);
            return false;
        } catch (Throwable t) {
            logSafely("Shutdown cleanup failed for " + session.deleteUri() + ": " + t.getClass().getSimpleName(), Level.DEBUG);
            return false;
        }
    }

    @Nullable
    private static RawSessionInfo extractSessionInfo(WebDriver driver, @Nullable String targetHubUrl) {
        Object unwrapped = unwrapDriver(driver);
        if (unwrapped instanceof AppiumDriver appium) {
            return fromAppiumDriver(appium, targetHubUrl);
        }
        if (unwrapped instanceof RemoteWebDriver remote) {
            return fromRemoteWebDriver(remote, targetHubUrl);
        }
        return null;
    }

    @Nullable
    private static RawSessionInfo fromRemoteWebDriver(RemoteWebDriver remote, @Nullable String targetHubUrl) {
        if (remote.getCommandExecutor() instanceof DriverCommandExecutor) {
            return null;
        }
        URL executorUrl = remote.getCommandExecutor() instanceof HttpCommandExecutor httpExecutor
                ? httpExecutor.getAddressOfRemoteServer()
                : null;
        URI hubUri = resolveRemoteHttpUri(targetHubUrl, executorUrl);
        if (hubUri == null) {
            return null;
        }
        var rawSessionId = remote.getSessionId();
        String sessionId = rawSessionId != null ? rawSessionId.toString() : null;
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        return new RawSessionInfo(sessionId, hubUri);
    }

    @Nullable
    private static RawSessionInfo fromAppiumDriver(AppiumDriver appium, @Nullable String targetHubUrl) {
        URI hubUri = resolveRemoteHttpUri(targetHubUrl, appium.getRemoteAddress());
        if (hubUri == null) {
            return null;
        }
        var rawSessionId = appium.getSessionId();
        String sessionId = rawSessionId != null ? rawSessionId.toString() : null;
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        return new RawSessionInfo(sessionId, hubUri);
    }

    @Nullable
    private static Object unwrapDriver(WebDriver driver) {
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Object current = driver;
        while (current != null && visited.add(current)) {
            if (current instanceof RemoteWebDriver || current instanceof AppiumDriver) {
                return current;
            }
            if (current instanceof SelfHealingDriver selfHealing) {
                current = selfHealing.getDelegate();
            } else if (current instanceof WrapsDriver wraps) {
                current = wraps.getWrappedDriver();
            } else {
                break;
            }
        }
        return null;
    }

    @Nullable
    private static URI resolveRemoteHttpUri(@Nullable String targetHubUrl, @Nullable URL fallbackUrl) {
        URI preferred = parseHttpUri(targetHubUrl);
        if (preferred != null) {
            return preferred;
        }
        if (fallbackUrl == null) {
            return null;
        }
        return parseHttpUri(fallbackUrl.toString());
    }

    @Nullable
    private static URI parseHttpUri(@Nullable String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = new URI(rawUrl.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank()) {
                return null;
            }
            String lower = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(lower) && !"https".equals(lower)) {
                return null;
            }
            return uri;
        } catch (URISyntaxException ignored) {
            return null;
        }
    }

    private static void registerHookIfNeeded() {
        if (HOOK_REGISTERED.compareAndSet(false, true)) {
            try {
                Runtime.getRuntime().addShutdownHook(new Thread(
                        RemoteSessionShutdownHook::runShutdownCleanup,
                        SHUTDOWN_HOOK_THREAD_NAME));
            } catch (IllegalStateException | SecurityException ignored) {
                HOOK_REGISTERED.set(false);
            }
        }
    }

    private static HttpClient createDefaultHttpClient(Duration timeout) {
        return HttpClient.newBuilder()
                .connectTimeout(timeout)
                .build();
    }

    private static void logSafely(String message, Level level) {
        try {
            ReportManager.logDiscrete(message, level);
        } catch (Throwable ignored) {
            // Never throw during JVM shutdown.
        }
    }
}
