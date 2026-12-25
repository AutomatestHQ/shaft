package com.shaft.doctor.ai;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Pure-JDK 25 opt-in calibrated zero-token Decisions API failure triage client for
 * {@code shaft-doctor} (#8572).
 *
 * <p>Never makes external network calls unless {@code shaft.doctor.ai.enabled=true} and a valid
 * {@code http}/{@code https} endpoint (without query string, fragment, or userinfo) and header
 * key are supplied. Enforces explicit per-request HTTP timeouts, {@code Redirect.NEVER},
 * {@code 1 MiB} response-body streaming cap, header-only {@code x-goog-api-key} transport,
 * pre-format literal + pattern 7-class error scrubbing, spread-aware confidence abstention
 * ({@code < 0.70} default -&gt; {@link TriageChoice#UNCLASSIFIED_REVIEW_REQUIRED}), and
 * shell-free {@code -protocol_whitelist file} {@code ffmpeg} failure-tail clip windowing for
 * oversized videos ({@code > 25 MiB}).</p>
 */
public final class CalibratedDecisionTriageClient {
    /** Opt-in system property gating external calibrated decision calls (default {@code false}). */
    public static final String AI_ENABLED_PROPERTY = "shaft.doctor.ai.enabled";
    /** Default minimum confidence threshold below which triage abstains deterministically. */
    public static final double DEFAULT_MIN_CONFIDENCE = 0.70d;
    /** Maximum raw failure video size before extracting a bounded failure-tail clip (25 MiB). */
    public static final long MAX_INLINE_VIDEO_BYTES = 25L * 1024L * 1024L;
    /** Hard streaming cap on HTTP response payload bytes (1 MiB). */
    public static final int MAX_RESPONSE_BYTES = 1024 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern GOOGLE_KEY_PATTERN = Pattern.compile("AIza[0-9A-Za-z_-]{10,}+");
    private static final Pattern BEARER_PATTERN = Pattern.compile(
            "(?i)((?:bearer|basic)[ \\t]++)[A-Za-z0-9._~+/=-]++");
    private static final Pattern SECRET_KV_PATTERN = Pattern.compile(
            "(?i)(x-goog-api-key|api[_-]?key|token|password|secret)"
                    + "([\"']?[ \\t]*+[:=][ \\t]*+)(?:\"(?:[^\"\\\\]++|\\\\.)*+\"|'(?:[^'\\\\]++|\\\\.)*+'|[^\\s,;&\"'\\]}]++)");
    private static final Pattern PROTOCOL_PREFIX_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]++:");

    /** Bounded failure-triage classification choices. */
    public enum TriageChoice {
        PRODUCT_DEFECT,
        LOCATOR_DRIFT,
        ENVIRONMENT_TIMING_FLAKE,
        VISUAL_RENDER_SHIFT,
        UNCLASSIFIED_REVIEW_REQUIRED
    }

    /**
     * Explicit opt-in configuration for calibrated decision calls.
     *
     * @param enabled must be {@code true} before any outbound HTTP call is attempted
     * @param endpoint target Decisions API endpoint URI ({@code http}/{@code https}, no query/fragment/userinfo)
     * @param apiKey API key transmitted exclusively via {@code x-goog-api-key} header
     * @param connectTimeout TCP/TLS connect timeout
     * @param requestTimeout explicit per-request read/response timeout
     * @param minConfidence confidence threshold in {@code (0.0, 1.0]} below which abstention triggers
     */
    public record TriageConfig(
            boolean enabled,
            @Nullable URI endpoint,
            @Nullable String apiKey,
            Duration connectTimeout,
            Duration requestTimeout,
            double minConfidence) {

        /** Normalizes timeouts and confidence bounds. */
        public TriageConfig {
            connectTimeout = connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()
                    ? Duration.ofSeconds(5) : connectTimeout;
            requestTimeout = requestTimeout == null || requestTimeout.isNegative() || requestTimeout.isZero()
                    ? Duration.ofSeconds(10) : requestTimeout;
            if (!Double.isFinite(minConfidence) || minConfidence <= 0.0d || minConfidence > 1.0d) {
                minConfidence = DEFAULT_MIN_CONFIDENCE;
            }
        }
    }

    /**
     * Calibrated triage verdict with spread-aware confidence and abstention state.
     *
     * @param choice winning choice or {@link TriageChoice#UNCLASSIFIED_REVIEW_REQUIRED}
     * @param confidence calibrated confidence score in {@code [0.0, 1.0]}
     * @param probabilities normalized per-choice probability map
     * @param abstained {@code true} when below confidence threshold, disabled, or failed
     * @param diagnostic scrubbed non-secret status/error diagnostic
     */
    public record TriageVerdict(
            TriageChoice choice,
            double confidence,
            Map<TriageChoice, Double> probabilities,
            boolean abstained,
            String diagnostic) {

        /** Seals probability map into an immutable copy. */
        public TriageVerdict {
            Objects.requireNonNull(choice, "choice");
            probabilities = probabilities == null ? Map.of() : Map.copyOf(probabilities);
            diagnostic = scrubSecrets(diagnostic);
        }
    }

    /**
     * Deterministic failure-tail clip plan for oversized video attachments.
     *
     * @param trimRequired {@code true} when raw video exceeds {@link #MAX_INLINE_VIDEO_BYTES}
     * @param startSeconds computed start offset {@code max(0.0, totalDurationSeconds - windowSeconds)}
     * @param durationSeconds bounded clip duration
     * @param ffmpegCommand shell-free {@code ProcessBuilder} argv list (empty when no trim required)
     */
    public record FailureTailClipPlan(
            boolean trimRequired,
            double startSeconds,
            double durationSeconds,
            List<String> ffmpegCommand) {

        /** Copies argv list immutably. */
        public FailureTailClipPlan {
            ffmpegCommand = ffmpegCommand == null ? List.of() : List.copyOf(ffmpegCommand);
        }
    }

    private CalibratedDecisionTriageClient() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Builds an opt-in {@link TriageConfig} from standard JVM system properties
     * ({@code shaft.doctor.ai.enabled}, {@code shaft.doctor.ai.endpoint},
     * {@code shaft.doctor.ai.apiKey}, {@code shaft.doctor.ai.minConfidence}).
     *
     * @return configuration defaulting to disabled ({@code enabled = false})
     */
    public static TriageConfig fromSystemProperties() {
        boolean enabled = Boolean.parseBoolean(System.getProperty(AI_ENABLED_PROPERTY, "false"));
        String rawEndpoint = System.getProperty("shaft.doctor.ai.endpoint");
        URI endpoint = parseOptionalUri(rawEndpoint);
        String apiKey = System.getProperty("shaft.doctor.ai.apiKey");
        double minConfidence = parseOptionalDouble(
                System.getProperty("shaft.doctor.ai.minConfidence"), DEFAULT_MIN_CONFIDENCE);
        return new TriageConfig(
                enabled, endpoint, apiKey, Duration.ofSeconds(5), Duration.ofSeconds(10), minConfidence);
    }

    /**
     * Classifies failure evidence using the opt-in Decisions HTTP API with explicit per-call timeout,
     * {@code Redirect.NEVER}, {@code 1 MiB} bounded streaming read, and header-only API key delivery.
     *
     * @param evidenceSummary bounded failure evidence text
     * @param config opt-in triage configuration
     * @return calibrated verdict (abstains cleanly when disabled or on any error)
     */
    public static TriageVerdict classifyHttp(String evidenceSummary, TriageConfig config) {
        if (config == null || !config.enabled()) {
            return abstain("AI_TRIAGE_DISABLED: shaft.doctor.ai.enabled is false");
        }
        URI endpoint = config.endpoint();
        String apiKey = config.apiKey();
        if (endpoint == null || apiKey == null || apiKey.isBlank()) {
            return abstain("CONFIG_ERROR: missing Decisions API endpoint or x-goog-api-key");
        }
        String endpointViolation = validateEndpoint(endpoint);
        if (endpointViolation != null) {
            return abstain(endpointViolation);
        }
        String payload = buildRequestPayload(evidenceSummary);
        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(config.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(config.requestTimeout())
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            String body = readBoundedBody(response.body(), MAX_RESPONSE_BYTES);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return abstain(classifyHttpError(response.statusCode(), scrubLiteral(body, apiKey)));
            }
            return parseDecisionJson(body, config.minConfidence(), apiKey);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return abstain("TIMEOUT_OR_INTERRUPTED: " + scrubLiteral(ex.getMessage(), apiKey));
        } catch (IOException ex) {
            return abstain("NETWORK_OR_TIMEOUT_ERROR: " + scrubLiteral(ex.getMessage(), apiKey));
        } catch (RuntimeException ex) {
            return abstain("CLIENT_ERROR: " + scrubLiteral(ex.getMessage(), apiKey));
        }
    }

    private static @Nullable String validateEndpoint(URI endpoint) {
        String scheme = endpoint.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            return "CONFIG_ERROR: endpoint scheme must be http or https";
        }
        if (endpoint.getHost() == null || endpoint.getHost().isBlank()) {
            return "CONFIG_ERROR: endpoint host is missing";
        }
        if (endpoint.getRawUserInfo() != null) {
            return "CONFIG_ERROR: endpoint must not contain userinfo credentials";
        }
        if (endpoint.getRawQuery() != null) {
            return "CONFIG_ERROR: endpoint must not contain query string parameters (use x-goog-api-key header)";
        }
        if (endpoint.getRawFragment() != null) {
            return "CONFIG_ERROR: endpoint must not contain URI fragments";
        }
        return null;
    }

    private static String readBoundedBody(InputStream stream, int maxBytes) throws IOException {
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int remaining = maxBytes + 1;
            int n;
            while (remaining > 0 && (n = in.read(buf, 0, Math.min(buf.length, remaining))) != -1) {
                out.write(buf, 0, n);
                remaining -= n;
            }
            if (out.size() > maxBytes) {
                throw new IOException("Response body exceeded " + maxBytes + " byte cap");
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    /**
     * Parses a calibrated Decisions API JSON payload ({@code scores} map and optional {@code confidence})
     * and enforces the {@code minConfidence} abstention threshold.
     *
     * @param jsonBody raw JSON response body
     * @param minConfidence confidence threshold in {@code (0.0, 1.0]}
     * @return calibrated {@link TriageVerdict}
     */
    public static TriageVerdict parseDecisionJson(@Nullable String jsonBody, double minConfidence) {
        return parseDecisionJson(jsonBody, minConfidence, null);
    }

    private static TriageVerdict parseDecisionJson(
            @Nullable String jsonBody, double minConfidence, @Nullable String apiKey) {
        if (jsonBody == null || jsonBody.isBlank()) {
            return abstain("PARSE_ERROR: empty Decisions API response");
        }
        try {
            JsonNode root = JSON.readTree(jsonBody);
            Map<TriageChoice, Double> probs = extractProbabilities(root);
            if (probs.isEmpty()) {
                return abstain("PARSE_ERROR: no recognized triage choice probabilities");
            }
            TriageChoice best = TriageChoice.UNCLASSIFIED_REVIEW_REQUIRED;
            double top = -1.0d;
            double second = 0.0d;
            for (Map.Entry<TriageChoice, Double> entry : probs.entrySet()) {
                double score = entry.getValue();
                if (score > top) {
                    second = Math.max(0.0d, top);
                    top = score;
                    best = entry.getKey();
                } else if (score > second) {
                    second = score;
                }
            }
            double spreadConfidence = computeConfidence(root, top, second);
            double threshold = (Double.isFinite(minConfidence) && minConfidence > 0.0d && minConfidence <= 1.0d)
                    ? minConfidence : DEFAULT_MIN_CONFIDENCE;
            if (spreadConfidence < threshold) {
                return new TriageVerdict(
                        TriageChoice.UNCLASSIFIED_REVIEW_REQUIRED,
                        spreadConfidence,
                        probs,
                        true,
                        "ABSTAINED_LOW_CONFIDENCE: " + spreadConfidence + " < " + threshold);
            }
            return new TriageVerdict(best, spreadConfidence, probs, false, "CALIBRATED_OK");
        } catch (RuntimeException ex) {
            return abstain("PARSE_ERROR: " + scrubLiteral(ex.getMessage(), apiKey));
        }
    }

    private static Map<TriageChoice, Double> extractProbabilities(JsonNode root) {
        JsonNode scoresNode = root.has("scores") ? root.get("scores") : root;
        Map<TriageChoice, Double> probs = new EnumMap<>(TriageChoice.class);
        for (TriageChoice choice : TriageChoice.values()) {
            if (choice == TriageChoice.UNCLASSIFIED_REVIEW_REQUIRED) {
                continue;
            }
            JsonNode value = scoresNode.get(choice.name());
            if (value != null && value.isNumber()) {
                double v = value.asDouble();
                if (Double.isFinite(v) && v >= 0.0d && v <= 1.0d) {
                    probs.put(choice, v);
                }
            }
        }
        return probs;
    }

    private static double computeConfidence(JsonNode root, double top, double second) {
        JsonNode explicit = root.get("confidence");
        if (explicit != null && explicit.isNumber()) {
            double c = explicit.asDouble();
            if (Double.isFinite(c) && c >= 0.0d && c <= 1.0d) {
                return c;
            }
        }
        double margin = Math.max(0.0d, top - second);
        return Math.min(1.0d, Math.max(0.0d, 0.5d * top + 0.5d * margin));
    }

    /**
     * Builds the shell-free {@code gemini-api decide} CLI invocation for local operator runs.
     *
     * @param evidenceFile path to bounded evidence JSON file
     * @return immutable argv list
     */
    public static List<String> buildCliCommand(Path evidenceFile) {
        Objects.requireNonNull(evidenceFile, "evidenceFile");
        return List.of(
                "gemini-api", "decide",
                "--stream=false",
                "-o", "json",
                "--jq", ".",
                "--input", safeLocalPath(evidenceFile));
    }

    /**
     * Plans a shell-free {@code ffmpeg} failure-tail clip when a video exceeds {@code 25 MiB},
     * computing {@code start = max(0.0, totalDurationSeconds - windowSeconds)}, rejecting
     * protocol-prefixed paths (for example {@code http:}, {@code concat:}), and pinning
     * {@code -protocol_whitelist file}.
     *
     * @param inputVideo source recording path
     * @param outputClip destination MP4 clip path
     * @param totalDurationSeconds total recording duration from {@code ffprobe}
     * @param windowSeconds requested tail window duration in seconds
     * @param fileBytes raw source video size in bytes
     * @return deterministic clip plan
     */
    public static FailureTailClipPlan planFailureTailClip(
            Path inputVideo,
            Path outputClip,
            double totalDurationSeconds,
            double windowSeconds,
            long fileBytes) {
        String safeIn = safeLocalPath(Objects.requireNonNull(inputVideo, "inputVideo"));
        String safeOut = safeLocalPath(Objects.requireNonNull(outputClip, "outputClip"));
        double safeTotal = (Double.isFinite(totalDurationSeconds) && totalDurationSeconds > 0.0d)
                ? totalDurationSeconds : 0.0d;
        double safeWindow = (Double.isFinite(windowSeconds) && windowSeconds > 0.0d)
                ? windowSeconds : 15.0d;
        double start = Math.max(0.0d, safeTotal - safeWindow);
        double duration = Math.min(safeWindow, safeTotal > 0.0d ? safeTotal : safeWindow);
        if (fileBytes <= MAX_INLINE_VIDEO_BYTES) {
            return new FailureTailClipPlan(false, start, duration, List.of());
        }
        List<String> cmd = List.of(
                "ffmpeg", "-y",
                "-ss", String.format(Locale.ROOT, "%.3f", start),
                "-protocol_whitelist", "file",
                "-i", safeIn,
                "-t", String.format(Locale.ROOT, "%.3f", duration),
                "-pix_fmt", "yuv420p",
                "-movflags", "+faststart",
                safeOut);
        return new FailureTailClipPlan(true, start, duration, cmd);
    }

    private static String safeLocalPath(Path path) {
        String raw = path.toString();
        if (PROTOCOL_PREFIX_PATTERN.matcher(raw).find()) {
            throw new IllegalArgumentException("Protocol-prefixed path rejected: " + raw);
        }
        return path.toAbsolutePath().normalize().toString();
    }

    /**
     * Classifies non-2xx HTTP status codes into 7 bounded error classes while scrubbing secrets.
     *
     * @param statusCode HTTP status code
     * @param rawBody optional response body
     * @return scrubbed bounded diagnostic string
     */
    public static String classifyHttpError(int statusCode, @Nullable String rawBody) {
        String category = switch (statusCode) {
            case 400, 422 -> "BAD_REQUEST";
            case 401 -> "AUTH_UNAUTHORIZED";
            case 403 -> "AUTH_FORBIDDEN";
            case 404 -> "ENDPOINT_NOT_FOUND";
            case 408 -> "REQUEST_TIMEOUT";
            case 429 -> "RATE_LIMITED";
            default -> statusCode >= 500 ? "UPSTREAM_SERVER_ERROR" : "HTTP_ERROR";
        };
        String snippet = scrubSecrets(rawBody);
        if (snippet.length() > 160) {
            snippet = snippet.substring(0, 160);
        }
        return category + " (HTTP " + statusCode + ")" + (snippet.isEmpty() ? "" : ": " + snippet);
    }

    /**
     * Redacts Google API keys ({@code AIza...}), Bearer/Basic tokens, and quoted/unquoted secret key-value fields.
     *
     * @param raw potentially sensitive text
     * @return scrubbed text safe for logs and Allure attachments
     */
    public static String scrubSecrets(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = GOOGLE_KEY_PATTERN.matcher(raw).replaceAll("[REDACTED_KEY]");
        s = BEARER_PATTERN.matcher(s).replaceAll("$1[REDACTED]");
        return SECRET_KV_PATTERN.matcher(s).replaceAll("$1$2[REDACTED]");
    }

    private static String scrubLiteral(@Nullable String text, @Nullable String secret) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String replaced = (secret != null && !secret.isBlank())
                ? text.replace(secret, "[REDACTED_KEY]") : text;
        return scrubSecrets(replaced);
    }

    private static @Nullable URI parseOptionalUri(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return URI.create(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static double parseOptionalDouble(@Nullable String raw, double fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            double parsed = Double.parseDouble(raw.trim());
            return Double.isFinite(parsed) ? parsed : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static String buildRequestPayload(@Nullable String evidenceSummary) {
        String safeSummary = scrubSecrets(evidenceSummary == null ? "" : evidenceSummary);
        if (safeSummary.length() > 4000) {
            safeSummary = safeSummary.substring(0, 4000);
        }
        Map<String, Object> body = Map.of(
                "model", "gemini-decision-2",
                "choices", List.of(
                        TriageChoice.PRODUCT_DEFECT.name(),
                        TriageChoice.LOCATOR_DRIFT.name(),
                        TriageChoice.ENVIRONMENT_TIMING_FLAKE.name(),
                        TriageChoice.VISUAL_RENDER_SHIFT.name()),
                "evidence", safeSummary);
        return JSON.writeValueAsString(body);
    }

    private static TriageVerdict abstain(String diagnostic) {
        return new TriageVerdict(TriageChoice.UNCLASSIFIED_REVIEW_REQUIRED, 0.0d, Map.of(), true, diagnostic);
    }
}
