package com.shaft.dashboard.hooks;

import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.HostEnvSupport;
import com.shaft.dashboard.secrets.SecretsStore;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generic YAML-driven HTTP session refresh preflight hook ({@code type: http-session-refresh}).
 * Resolves endpoint URL, property/secret overlays, dot-path JSON fields, and target JSON token
 * files dynamically without hardcoding any client-specific API endpoints or credential keys.
 */
final class HttpSessionRefreshHook implements PreflightHook {

    private static final int MAX_ATTEMPTS = 3;
    private static final String SECRETS_PROPS_REL = "src/main/resources/properties/secrets.properties";
    private static final List<String> CUSTOM_PROPS_PATHS = List.of(
            "src/main/resources/properties/custom.properties",
            "src/test/resources/properties/custom.properties");
    private static final Pattern PROP_PLACEHOLDER = Pattern.compile("\\$\\{prop:([A-Za-z0-9_.-]+)}");

    private final String id;
    private final @Nullable String url;
    private final int timeoutSeconds;
    private final String severity;
    private final Map<String, String> options;
    private final SecretsStore secretsStore;
    private final HttpClient http;

    HttpSessionRefreshHook(
            String id,
            @Nullable String url,
            int timeoutSeconds,
            String severity,
            Map<String, String> options,
            SecretsStore secretsStore) {
        this(id, url, timeoutSeconds, severity, options, secretsStore,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(Math.max(1, timeoutSeconds))).build());
    }

    HttpSessionRefreshHook(
            String id,
            @Nullable String url,
            int timeoutSeconds,
            String severity,
            Map<String, String> options,
            SecretsStore secretsStore,
            HttpClient http) {
        this.id = id;
        this.url = url;
        this.timeoutSeconds = Math.max(1, timeoutSeconds);
        this.severity = severity;
        this.options = options;
        this.secretsStore = secretsStore;
        this.http = http;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public HookResult check(Path repoRoot, Map<String, Object> context) {
        if (Boolean.FALSE.equals(context.get("refreshSessions"))) {
            return new HookResult(id, true, "info", "Session refresh skipped (refreshSessions=false)");
        }
        String currentToken = resolveCurrentToken(repoRoot);
        String resolvedUrl = resolveUrl(repoRoot, currentToken);
        if (resolvedUrl == null || resolvedUrl.isBlank()) {
            return new HookResult(id, false, severity, "Session refresh URL not configured");
        }
        if (hasControlChars(resolvedUrl)) {
            return new HookResult(id, false, severity, "Rejected session refresh URL containing control characters");
        }
        URI uri;
        try {
            uri = URI.create(resolvedUrl.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return new HookResult(id, false, severity, "Rejected non-HTTP session refresh URL");
            }
        } catch (IllegalArgumentException e) {
            return new HookResult(id, false, severity, "Invalid session refresh URL configuration");
        }
        return executeWithRetry(repoRoot, uri, currentToken);
    }

    private @Nullable String resolveUrl(Path repoRoot, String currentToken) {
        String raw = null;
        String propKey = options.get("urlProperty");
        if (propKey != null && !propKey.isBlank()) {
            raw = resolvePropertyWithOverlay(repoRoot, propKey.trim());
        }
        if (raw == null || raw.isBlank()) {
            String urlTemplate = options.get("urlTemplate");
            if (urlTemplate != null && !urlTemplate.isBlank()) {
                raw = urlTemplate;
            } else {
                raw = url;
            }
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return interpolateUrl(repoRoot, raw, currentToken);
    }

    private HookResult executeWithRetry(Path repoRoot, URI uri, String currentToken) {
        String method = options.getOrDefault("method", "POST").toUpperCase(Locale.ROOT);
        String bodyTemplate = interpolateJson(repoRoot, options.getOrDefault("bodyTemplate", "{}"), currentToken);
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json");
        applyMappedHeaders(repoRoot, reqBuilder, options.get("headersFromProperties"), currentToken);
        applyMappedHeaders(repoRoot, reqBuilder, options.get("headersFromSecrets"), currentToken);
        HttpRequest req = "GET".equals(method)
                ? reqBuilder.GET().build()
                : reqBuilder.method(method, HttpRequest.BodyPublishers.ofString(bodyTemplate)).build();

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
                int code = resp.statusCode();
                if (code >= 200 && code < 300) {
                    return processSuccessBody(repoRoot, resp.body());
                }
                if (code == 401 || code == 403) {
                    return new HookResult(id, false, severity,
                            "Session refresh rejected (HTTP " + code
                                    + ") — verify auth credentials/cookie or update expired session token.");
                }
                if (attempt == MAX_ATTEMPTS) {
                    return new HookResult(id, false, severity, "Session refresh returned HTTP " + code);
                }
                Thread.sleep(500L * attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new HookResult(id, false, severity, "Session refresh interrupted");
            } catch (Exception e) {
                if (attempt == MAX_ATTEMPTS) {
                    return new HookResult(id, false, severity,
                            "Session refresh error: " + sanitizeErrorMessage(e, currentToken));
                }
            }
        }
        return new HookResult(id, false, severity, "Session refresh failed");
    }

    private void applyMappedHeaders(
            Path repoRoot, HttpRequest.Builder reqBuilder, @Nullable String rawMap, String currentToken) {
        if (rawMap == null || rawMap.isBlank()) {
            return;
        }
        for (String pair : rawMap.split(",", -1)) {
            applyMappedHeaderPair(repoRoot, reqBuilder, pair, currentToken);
        }
    }

    private void applyMappedHeaderPair(
            Path repoRoot, HttpRequest.Builder reqBuilder, String pair, String currentToken) {
        int eq = pair.indexOf('=');
        if (eq <= 0) {
            return;
        }
        String headerName = pair.substring(0, eq).trim();
        String valueSpec = pair.substring(eq + 1).trim();
        if (headerName.isEmpty() || valueSpec.isEmpty() || hasControlChars(headerName)) {
            return;
        }
        String resolved = resolveHeaderValue(repoRoot, valueSpec, currentToken);
        if (resolved != null && !resolved.isBlank() && !hasControlChars(resolved)) {
            reqBuilder.setHeader(headerName, resolved);
        }
    }

    private @Nullable String resolveHeaderValue(Path repoRoot, String valueSpec, String currentToken) {
        if (valueSpec.contains("${token}") || valueSpec.contains("${prop:")) {
            return interpolate(repoRoot, valueSpec, currentToken);
        }
        return resolvePropertyWithOverlay(repoRoot, valueSpec);
    }

    private HookResult processSuccessBody(Path repoRoot, @Nullable String body) {
        Map<String, Object> parsed = DashboardJson.parseObject(body);
        String activeField = options.get("activeField");
        if (activeField != null && !activeField.isBlank()) {
            Object rawActive = extractDotPath(parsed, activeField.trim());
            if (rawActive != null && !"ACTIVE".equalsIgnoreCase(String.valueOf(rawActive))
                    && !Boolean.TRUE.equals(rawActive)) {
                return new HookResult(id, false, severity,
                        "Session state inactive (" + rawActive + ")");
            }
        }
        String extractField = resolveExtractField();
        String writeField = resolveWriteTargetField(extractField);
        String targetJson = options.get("targetJsonFile");
        Object rawToken = extractDotPath(parsed, extractField);
        if (targetJson != null && !targetJson.isBlank() && rawToken != null && !String.valueOf(rawToken).isBlank()) {
            try {
                updateTargetJson(repoRoot, targetJson.trim(), writeField, String.valueOf(rawToken).trim());
            } catch (Exception e) {
                return new HookResult(id, false, severity, "Could not update session JSON: " + e.getMessage());
            }
        }
        return new HookResult(id, true, "info", "Session refresh OK");
    }

    private String resolveExtractField() {
        String extractPath = options.get("extractPath");
        if (extractPath != null && !extractPath.isBlank()) {
            return extractPath.trim();
        }
        return options.getOrDefault("tokenField", "token").trim();
    }

    private String resolveWriteTargetField(String extractField) {
        String explicit = options.get("writeTargetField");
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        int dot = extractField.lastIndexOf('.');
        String leaf = dot >= 0 ? extractField.substring(dot + 1).trim() : extractField.trim();
        return leaf.isEmpty() ? "token" : leaf;
    }

    /** Extracts a flat key or nested dot-separated field path from a JSON object map. */
    static @Nullable Object extractDotPath(@Nullable Map<String, Object> root, @Nullable String path) {
        if (root == null || path == null || path.isBlank()) {
            return null;
        }
        String trimmed = path.trim();
        if (root.containsKey(trimmed)) {
            return root.get(trimmed);
        }
        String[] segments = trimmed.split("\\.", -1);
        Object current = root;
        for (String seg : segments) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(seg);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private String interpolateUrl(Path repoRoot, String template, String currentToken) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        String encodedToken = java.net.URLEncoder.encode(currentToken, StandardCharsets.UTF_8).replace("+", "%20");
        String replaced = template.replace("${token}", encodedToken);
        Matcher m = PROP_PLACEHOLDER.matcher(replaced);
        if (!m.find()) {
            return replaced;
        }
        StringBuilder sb = new StringBuilder(replaced.length());
        int cursor = 0;
        do {
            sb.append(replaced, cursor, m.start());
            String key = m.group(1);
            String val = resolvePropertyWithOverlay(repoRoot, key);
            if (val != null) {
                boolean isFullUrlPrefix = m.start() == 0
                        && (val.startsWith("http://") || val.startsWith("https://"));
                sb.append(isFullUrlPrefix
                        ? val
                        : java.net.URLEncoder.encode(val, StandardCharsets.UTF_8).replace("+", "%20"));
            }
            cursor = m.end();
        } while (m.find());
        sb.append(replaced, cursor, replaced.length());
        return sb.toString();
    }

    private String interpolateJson(Path repoRoot, String template, String currentToken) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        String escapedToken = escapeJsonValue(currentToken);
        String replaced = template.replace("${token}", escapedToken);
        Matcher m = PROP_PLACEHOLDER.matcher(replaced);
        if (!m.find()) {
            return replaced;
        }
        StringBuilder sb = new StringBuilder(replaced.length());
        int cursor = 0;
        do {
            sb.append(replaced, cursor, m.start());
            String key = m.group(1);
            String val = resolvePropertyWithOverlay(repoRoot, key);
            sb.append(val != null ? escapeJsonValue(val) : "");
            cursor = m.end();
        } while (m.find());
        sb.append(replaced, cursor, replaced.length());
        return sb.toString();
    }

    private static String escapeJsonValue(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private String sanitizeErrorMessage(Exception e, String currentToken) {
        String raw = e.getMessage();
        if (raw == null || raw.isBlank()) {
            return e.getClass().getSimpleName();
        }
        String cleaned = secretsStore.redact(raw);
        if (currentToken != null && currentToken.length() >= 4) {
            cleaned = cleaned.replace(currentToken, "***");
        }
        return cleaned;
    }

    String interpolate(Path repoRoot, String template, String currentToken) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        String replaced = template.replace("${token}", currentToken);
        Matcher m = PROP_PLACEHOLDER.matcher(replaced);
        if (!m.find()) {
            return replaced;
        }
        StringBuilder sb = new StringBuilder(replaced.length());
        int cursor = 0;
        do {
            sb.append(replaced, cursor, m.start());
            String key = m.group(1);
            String val = resolvePropertyWithOverlay(repoRoot, key);
            sb.append(val != null ? val : "");
            cursor = m.end();
        } while (m.find());
        sb.append(replaced, cursor, replaced.length());
        return sb.toString();
    }

    private @Nullable String resolvePropertyWithOverlay(Path repoRoot, String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String trimmedKey = key.trim();
        // 1. secrets.properties takes highest precedence
        String fromSecretsFile = readConfiguredProperty(repoRoot.resolve(SECRETS_PROPS_REL), trimmedKey);
        if (fromSecretsFile != null) {
            return fromSecretsFile;
        }
        // 2. custom.properties (main then test)
        for (String rel : CUSTOM_PROPS_PATHS) {
            String fromCustom = readConfiguredProperty(repoRoot.resolve(rel), trimmedKey);
            if (fromCustom != null) {
                return fromCustom;
            }
        }
        // 3. SecretsStore fallback (covers environment variables)
        return secretsStore.resolveSecret(trimmedKey);
    }

    private String resolveCurrentToken(Path repoRoot) {
        String extractField = resolveExtractField();
        String writeField = resolveWriteTargetField(extractField);
        String fromJson = readTokenFromTargetJson(
                repoRoot, options.get("targetJsonFile"), List.of(writeField, extractField, "sessionId", "token"));
        if (fromJson != null) {
            return fromJson;
        }
        for (String candKey : List.of(writeField, extractField, "token")) {
            String s = secretsStore.resolveSecret(candKey);
            if (s != null && !s.isBlank()) {
                return s.trim();
            }
        }
        return "";
    }

    private static @Nullable String readTokenFromTargetJson(
            Path repoRoot, @Nullable String targetJson, List<String> candidateFields) {
        if (targetJson == null || targetJson.isBlank()) {
            return null;
        }
        try {
            Path target = resolveValidatedTargetJson(repoRoot, targetJson.trim());
            if (!Files.isRegularFile(target)) {
                return null;
            }
            Map<String, Object> existing =
                    DashboardJson.parseObject(Files.readString(target, StandardCharsets.UTF_8));
            return firstConfiguredToken(existing, candidateFields);
        } catch (Exception ignored) {
            // Fall back to secretsStore lookup when targetJsonFile is absent or unreadable.
            return null;
        }
    }

    private static @Nullable String firstConfiguredToken(
            Map<String, Object> existing, List<String> candidateFields) {
        for (String candField : candidateFields) {
            Object v = extractDotPath(existing, candField);
            if (v instanceof String s && isConfiguredValue(s)) {
                return s.trim();
            }
        }
        return null;
    }

    private static @Nullable String readConfiguredProperty(Path file, String key) {
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            return null;
        }
        Properties props = new Properties();
        try (InputStream is = Files.newInputStream(file);
                InputStreamReader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException ignored) {
            return null;
        }
        String val = props.getProperty(key);
        return isConfiguredValue(val) ? val.trim() : null;
    }

    private static boolean isConfiguredValue(@Nullable String val) {
        if (val == null || val.isBlank()) {
            return false;
        }
        String upper = val.trim().toUpperCase(Locale.ROOT);
        return !upper.startsWith("YOUR_") && !upper.contains("PASTE");
    }

    private static boolean hasControlChars(String s) {
        return s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\0') >= 0;
    }

    private static Path resolveValidatedTargetJson(Path repoRoot, String relPath) throws IOException {
        if (isUnsafeRelativeTargetPath(relPath)) {
            throw new SecurityException("Unsafe targetJsonFile path: " + relPath);
        }
        Path normalizedRoot = repoRoot.toAbsolutePath().normalize();
        Path realRoot = Files.exists(normalizedRoot) ? normalizedRoot.toRealPath() : normalizedRoot;
        Path target = realRoot.resolve(relPath).normalize();
        if (!target.startsWith(realRoot) || Files.isSymbolicLink(target)) {
            throw new SecurityException("targetJsonFile escapes repoRoot or is a symlink");
        }
        verifyAncestorWithinRoot(target, realRoot);
        return target;
    }

    private static boolean isUnsafeRelativeTargetPath(String relPath) {
        return relPath.isBlank() || relPath.contains("..") || relPath.contains("\\")
                || hasControlChars(relPath) || Path.of(relPath).isAbsolute();
    }

    private static void verifyAncestorWithinRoot(Path target, Path realRoot) throws IOException {
        // Verify no existing ancestor is a symlink escaping realRoot
        Path ancestor = target.getParent();
        while (ancestor != null && !Files.exists(ancestor)) {
            ancestor = ancestor.getParent();
        }
        if (ancestor != null && !ancestor.toRealPath().startsWith(realRoot)) {
            throw new SecurityException("targetJsonFile parent escapes repoRoot via symlink");
        }
    }

    private static void updateTargetJson(Path repoRoot, String relPath, String field, String token) throws Exception {
        Path target = resolveValidatedTargetJson(repoRoot, relPath);
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Map<String, Object> existing = Files.isRegularFile(target)
                ? DashboardJson.parseObject(Files.readString(target, StandardCharsets.UTF_8))
                : new LinkedHashMap<>();
        existing.put(field, token);
        HostEnvSupport.writeOwnerOnly(target, DashboardJson.pretty(existing) + "\n");
    }
}
