package com.shaft.tools.io.internal.agui;

import com.shaft.properties.internal.Properties;
import com.shaft.properties.internal.ThreadLocalPropertiesManager;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Opt-in, default-off ChaosHub AG-UI 1.0 emitter. Disabled mode allocates no threads or sockets.
 * HTTP failures fail open so user suites never fail because of the sink.
 */
public final class ChaosHubAguiEmitter {
    static final String STREAM_PATH_TEMPLATE = "/api/v1/agui/runs/%s/stream";
    private static final AtomicReference<ExecutorService> EXECUTOR = new AtomicReference<>();
    private static final AtomicReference<HttpClient> CLIENT = new AtomicReference<>();
    private static final Object EXECUTOR_LOCK = new Object();
    private static final Object CLIENT_LOCK = new Object();
    private static final AtomicInteger ALLOCATIONS = new AtomicInteger();
    private static final ThreadLocal<String> RUN_ID = ThreadLocal.withInitial(() -> UUID.randomUUID().toString());

    private ChaosHubAguiEmitter() {
        throw new IllegalStateException("Utility class");
    }

    /** Returns {@code true} only when the opt-in flag is enabled. */
    public static boolean enabled() {
        try {
            return Properties.flags.chaosHubAguiEnabled();
        } catch (RuntimeException ignored) {
            return Boolean.parseBoolean(String.valueOf(
                    ThreadLocalPropertiesManager.getProperty("chaoshub.agui.enabled")));
        }
    }

    /** Visible for tests: number of executor/client allocations since the last reset. */
    static int allocationCount() {
        return ALLOCATIONS.get();
    }

    static void resetForTests() {
        ExecutorService executor = EXECUTOR.getAndSet(null);
        if (executor != null) {
            executor.shutdownNow();
        }
        CLIENT.set(null);
        ALLOCATIONS.set(0);
        RUN_ID.remove();
    }

    public static void runStarted() {
        emit("RUN_STARTED", Map.of("runId", RUN_ID.get()));
    }

    public static void runFinished() {
        emit("RUN_FINISHED", Map.of("runId", RUN_ID.get()));
    }

    public static void stepStarted(String stepName) {
        emit("STEP_STARTED", Map.of("runId", RUN_ID.get(), "stepName", ChaosHubAguiSanitizer.hash(stepName)));
    }

    public static void stepFinished(String stepName) {
        emit("STEP_FINISHED", Map.of("runId", RUN_ID.get(), "stepName", ChaosHubAguiSanitizer.hash(stepName)));
    }

    /**
     * Emits an INV-03 sanitized {@code chaoshub:shaft_autoheal} custom event with default impact metadata.
     *
     * @param sourceLocation caller source site (hashed, never emitted raw)
     * @param originalLocator original locator expression (hashed, never emitted raw)
     * @param healedLocator healed locator expression (hashed, never emitted raw)
     * @param confidence confidence score
     */
    public static void autoHeal(String sourceLocation, String originalLocator, String healedLocator, double confidence) {
        autoHeal(sourceLocation, originalLocator, healedLocator, "self-heal",
                confidence, 0.0d, 0, false, 0L, 1, 1, 1, "asm");
    }

    /**
     * Emits an INV-03 sanitized {@code chaoshub:shaft_autoheal} custom event enriched with blast-radius impact fields.
     *
     * @param sourceLocation caller source site (hashed, never emitted raw)
     * @param originalLocator original locator expression (hashed, never emitted raw)
     * @param healedLocator healed locator expression (hashed, never emitted raw)
     * @param healingStrategy healing strategy label
     * @param confidenceScore final confidence score
     * @param confidenceDelta confidence delta
     * @param retryAttempt retry attempt count
     * @param quarantineCandidate whether the test is a quarantine candidate
     * @param elapsedMs elapsed healing milliseconds
     * @param impactedTestCount reverse-caller fan-in count
     * @param directCallersCount direct caller count
     * @param blastRadiusDepth reverse-closure depth
     * @param graphProvenance graph provenance ({@code asm} or {@code scip})
     */
    public static void autoHeal(
            String sourceLocation,
            String originalLocator,
            String healedLocator,
            String healingStrategy,
            double confidenceScore,
            double confidenceDelta,
            int retryAttempt,
            boolean quarantineCandidate,
            long elapsedMs,
            int impactedTestCount,
            int directCallersCount,
            int blastRadiusDepth,
            String graphProvenance) {
        Map<String, Object> value = ChaosHubAguiSanitizer.autoHealValue(
                RUN_ID.get(),
                Thread.currentThread().getName(),
                sourceLocation,
                originalLocator,
                healedLocator,
                healingStrategy,
                confidenceScore,
                confidenceDelta,
                retryAttempt,
                quarantineCandidate,
                elapsedMs,
                impactedTestCount,
                directCallersCount,
                blastRadiusDepth,
                graphProvenance);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "CUSTOM");
        event.put("name", "chaoshub:shaft_autoheal");
        event.put("value", value);
        emitEvent(event);
    }

    static String toJson(Map<String, ?> event) {
        StringBuilder json = new StringBuilder();
        appendJson(json, event);
        return json.toString();
    }

    private static void emit(String type, Map<String, ?> payload) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", type);
        event.putAll(payload);
        emitEvent(event);
    }

    private static void emitEvent(Map<String, ?> event) {
        if (!enabled()) {
            return;
        }
        String endpoint = endpoint();
        if (endpoint.isBlank()) {
            return;
        }
        String body = toJson(event);
        executor().execute(() -> postFailOpen(endpoint, body));
    }

    private static String endpoint() {
        try {
            String configured = Properties.flags.chaosHubAguiEndpoint();
            return configured == null ? "" : configured.trim();
        } catch (RuntimeException ignored) {
            String fallback = ThreadLocalPropertiesManager.getProperty("chaoshub.agui.endpoint");
            return fallback == null ? "" : fallback.trim();
        }
    }

    private static ExecutorService executor() {
        ExecutorService existing = EXECUTOR.get();
        if (existing != null) {
            return existing;
        }
        synchronized (EXECUTOR_LOCK) {
            ExecutorService created = EXECUTOR.get();
            if (created == null) {
                created = Executors.newSingleThreadExecutor(r -> {
                    Thread thread = new Thread(r, "shaft-agui-emitter");
                    thread.setDaemon(true);
                    return thread;
                });
                EXECUTOR.set(created);
                ALLOCATIONS.incrementAndGet();
            }
            return created;
        }
    }

    private static HttpClient client() {
        HttpClient existing = CLIENT.get();
        if (existing != null) {
            return existing;
        }
        synchronized (CLIENT_LOCK) {
            HttpClient created = CLIENT.get();
            if (created == null) {
                created = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
                CLIENT.set(created);
                ALLOCATIONS.incrementAndGet();
            }
            return created;
        }
    }

    private static void postFailOpen(String endpoint, String body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(2))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            client().send(request, HttpResponse.BodyHandlers.discarding());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException sinkFailure) {
            // Fail-open: sink errors must never fail the user's suite.
            if (sinkFailure.getMessage() == null) {
                return;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void appendJson(StringBuilder json, Object value) {
        if (value == null) {
            json.append("null");
        } else if (value instanceof Map<?, ?> map) {
            json.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                json.append('"').append(escape(String.valueOf(entry.getKey()))).append("\":");
                appendJson(json, entry.getValue());
            }
            json.append('}');
        } else if (value instanceof Boolean || value instanceof Number) {
            json.append(value);
        } else {
            json.append('"').append(escape(String.valueOf(value))).append('"');
        }
    }

    private static String escape(String rawText) {
        StringBuilder out = new StringBuilder(rawText.length());
        for (int i = 0; i < rawText.length(); i++) {
            char ch = rawText.charAt(i);
            switch (ch) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
                    } else {
                        out.append(ch);
                    }
                }
            }
        }
        return out.toString();
    }
}
