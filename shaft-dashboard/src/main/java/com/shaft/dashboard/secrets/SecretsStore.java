package com.shaft.dashboard.secrets;

import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.SecretKeyConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.SecretsConfig;
import com.shaft.dashboard.config.ShaftDashboardConfig.SessionFileConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardRunValidator;
import com.shaft.dashboard.internal.HostEnvSupport;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Schema-driven, masked secrets and session-JWT store backed by
 * {@code src/main/resources/properties/secrets.properties} (POSIX {@code 0600}).
 * Never returns raw secret values in HTTP responses or SSE logs.
 */
public final class SecretsStore {

    private static final String SECRETS_REL = "src/main/resources/properties/secrets.properties";
    private static final String MASK = "***";
    private static final long LITERALS_CACHE_TTL_MS = 5_000L;

    /** Three-part JWT token pattern (ReDoS-free linear scan). */
    private static final Pattern JWT_RE = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b");

    /** HTTP Bearer token scheme credentials. */
    private static final Pattern BEARER_SCHEME_RE = Pattern.compile(
            "(?i)\\b(Bearer\\s+)[A-Za-z0-9._~+/=-]{6,}");

    /** HTTP Basic base64 credentials (requires digits/base64 punctuation or mixed internal case so English prose is not masked). */
    private static final Pattern BASIC_SCHEME_RE = Pattern.compile(
            "\\b((?i:Basic)\\s+)(?=[A-Za-z0-9+/=]{8,}(?:\\s|$))(?=[A-Za-z0-9+/]*(?:[0-9+/=]|[a-z][A-Z]))[A-Za-z0-9+/]{8,}={0,2}(?![A-Za-z0-9_])");

    /** Cookie / Set-Cookie headers mask full value including semicolon-delimited cookies. */
    private static final Pattern COOKIE_HEADER_RE = Pattern.compile(
            "(?i)\\b((?:Set-)?Cookie)(\"?\\s*[:=]\\s*[\"']?)([^\\r\\n\"'}]+)");

    /** Sensitive HTTP headers with arbitrary non-newline values. */
    private static final Pattern SENSITIVE_HEADER_RE = Pattern.compile(
            "(?i)\\b((?:Proxy-)?Authorization|X-Api-Key|X-Auth-Token)(\"?\\s*[:=]\\s*[\"']?)([^\\r\\n\"'&;},]+)");

    /** Embedded URL basic-auth credentials ({@code https://user:pass@host}). */
    private static final Pattern URL_CREDENTIAL_RE = Pattern.compile(
            "(https?://[^:@/\\s]{1,120}:)([^@/\\s]{1,256})(@)");

    /** CLI flag with space-separated secret argument ({@code --token <val>}, {@code --password "<val>"}). */
    private static final Pattern CLI_FLAG_SECRET_RE = Pattern.compile(
            "(?i)(--(?:auth-?token|access-?token|refresh-?token|api-?token|session-?token|token"
                    + "|access-?key|api-?key|secret-?key|client-?secret|secret"
                    + "|passphrase|password|passwd|session-?id)\\s+)"
                    + "(?:\"([^\"\\r\\n]+)\"|'([^'\\r\\n]+)'|(?!-)([^\\s\"']+))");

    /** Flat linear-time key-value scanner; key sensitivity is checked in Java to prevent ReDoS. */
    private static final Pattern GENERIC_KV_RE = Pattern.compile(
            "([A-Za-z0-9_.-]{2,80})("
                    + "(?:\\\\\"\\s*:\\s*\\\\\")([^\\\\\"\\r\\n]*)\\\\\""
                    + "|(?:\"\\s*:\\s*\"|\\s*[:=]\\s*\")([^\"\\r\\n]*)\""
                    + "|(?:'\\s*:\\s*'|\\s*[:=]\\s*')([^'\\r\\n]*)'"
                    + "|(\\s*[:=]\\s*)([^\\s\"'&;,}\\\\)]+))");

    private static final Set<String> SENSITIVE_KEY_EXACT = Set.of(
            "token", "auth_token", "authtoken", "access_token", "accesstoken",
            "refresh_token", "refreshtoken", "id_token", "idtoken",
            "session_token", "sessiontoken", "bearer_token", "bearertoken",
            "api_token", "apitoken", "csrf_token", "csrftoken", "jwt",
            "access_key", "accesskey", "api_key", "apikey",
            "secret_key", "secretkey", "private_key", "privatekey",
            "signing_key", "signingkey", "client_secret", "clientsecret",
            "app_secret", "appsecret", "secret",
            "password", "passwd", "passphrase", "pwd",
            "session_id", "sessionid", "jsessionid", "phpsessid",
            "authorization", "proxy_authorization", "x_api_key", "x_auth_token",
            "cookie", "set_cookie", "credential", "credentials");

    private record CachedLiterals(List<String> values, long loadedAtMs, long secretsMtimeMs) {}

    /**
     * Parsed JWT claims metadata (never includes the raw token).
     */
    public record JwtMetadata(long iatEpochSec, long expEpochSec, long remainingMinutes, boolean expired) {}

    private final Path repoRoot;
    private volatile @Nullable CachedLiterals cachedLiterals;

    /** Creates a secrets store rooted at {@code repoRoot}. */
    public SecretsStore(Path repoRoot) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
    }

    /** Returns masked status of all discovered secret keys and session JWT files (zero raw secret values). */
    public Map<String, Object> getMaskedStatus() {
        Path secretsFile = repoRoot.resolve(SECRETS_REL);
        Properties stored = loadPropertiesQuiet(secretsFile);
        Map<String, String> schemaHints = discoverExampleKeys();
        SecretsConfig yamlSecrets = YamlConfigLoader.loadOrDefault(repoRoot).secrets();
        Map<String, SecretKeyConfig> yamlKeyMeta = new LinkedHashMap<>();
        for (SecretKeyConfig kc : yamlSecrets.keys()) {
            yamlKeyMeta.putIfAbsent(kc.key(), kc);
        }

        Set<String> allKeys = new LinkedHashSet<>(yamlKeyMeta.keySet());
        allKeys.addAll(schemaHints.keySet());
        allKeys.addAll(stored.stringPropertyNames());

        List<Map<String, Object>> keyRows = new ArrayList<>();
        for (String key : allKeys) {
            String val = stored.getProperty(key);
            String envVal = System.getenv(key);
            boolean configuredInFile = isConfiguredValue(val);
            boolean configuredInEnv = isConfiguredValue(envVal);
            SecretKeyConfig meta = yamlKeyMeta.get(key);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", key);
            row.put("configured", configuredInFile || configuredInEnv);
            row.put("source", configuredInFile ? "secrets.properties" : (configuredInEnv ? "env" : "unset"));
            row.put("hint", schemaHints.getOrDefault(key, ""));
            row.put("category", meta != null ? meta.category() : "");
            row.put("label", meta != null && !meta.label().isBlank() ? meta.label() : key);
            keyRows.add(row);
        }

        List<Map<String, Object>> sessionTokens = discoverSessionTokens();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("secretsFile", SECRETS_REL);
        out.put("exists", Files.isRegularFile(secretsFile));
        out.put("keys", keyRows);
        out.put("sessionTokens", sessionTokens);
        return out;
    }

    /**
     * Returns all discovered secret key names (from YAML config, {@code secrets.properties},
     * and {@code .example} schemas) without exposing any secret values.
     *
     * @return ordered set of secret key names
     */
    public Set<String> discoverSecretKeys() {
        Properties stored = loadPropertiesQuiet(repoRoot.resolve(SECRETS_REL));
        SecretsConfig yamlSecrets = YamlConfigLoader.loadOrDefault(repoRoot).secrets();
        Set<String> allKeys = new LinkedHashSet<>();
        for (SecretKeyConfig kc : yamlSecrets.keys()) {
            allKeys.add(kc.key());
        }
        allKeys.addAll(discoverExampleKeys().keySet());
        allKeys.addAll(stored.stringPropertyNames());
        return Set.copyOf(allKeys);
    }

    /**
     * Checks whether {@code text} contains any non-trivial literal secret stored in {@code secrets.properties}.
     *
     * @param text text to scan (e.g. an exported CI workflow)
     * @return {@code true} when a stored secret value appears literally
     */
    public boolean containsAnySecretValue(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        Properties stored = loadPropertiesQuiet(repoRoot.resolve(SECRETS_REL));
        for (String name : stored.stringPropertyNames()) {
            String val = stored.getProperty(name);
            if (val != null && val.length() >= 4 && text.contains(val)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Updates or clears keys in {@code secrets.properties} with POSIX {@code 0600} permissions,
     * rejecting control characters ({@code \r}, {@code \n}, {@code \0}) with {@link IllegalArgumentException}.
     *
     * @param updates map of secret key to new value (blank removes/unsets value)
     * @return masked confirmation map (never echoes secret values)
     * @throws IOException if writing fails
     */
    public Map<String, Object> updateSecrets(@Nullable Map<String, Object> updates) throws IOException {
        if (updates == null || updates.isEmpty()) {
            throw new IllegalArgumentException("No secret keys supplied");
        }
        String sessionFile = DashboardJson.str(updates, "sessionFile", "").trim();
        if (!sessionFile.isEmpty()) {
            return updateSessionJson(sessionFile, updates);
        }
        Map<String, Object> rawProps = updates.get("properties") instanceof Map<?, ?> pm
                ? DashboardJson.asObjectMap(pm)
                : updates;
        Map<String, String> validated = validateUpdates(rawProps);
        Path secretsFile = repoRoot.resolve(SECRETS_REL).normalize();
        if (!secretsFile.startsWith(repoRoot)) {
            throw new SecurityException("Secrets path escapes repository root");
        }
        Path parent = secretsFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        if (Files.isSymbolicLink(secretsFile)) {
            throw new SecurityException("Refusing to read or overwrite symlinked secrets.properties");
        }
        List<String> lines = Files.isRegularFile(secretsFile)
                ? new ArrayList<>(Files.readAllLines(secretsFile, StandardCharsets.UTF_8))
                : new ArrayList<>();
        List<String> merged = mergePropertyLines(lines, validated);
        HostEnvSupport.writeOwnerOnly(secretsFile, String.join("\n", merged) + "\n");
        cachedLiterals = null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", true);
        out.put("updatedKeys", new ArrayList<>(validated.keySet()));
        out.put("status", getMaskedStatus());
        return out;
    }

    private Map<String, Object> updateSessionJson(String sessionRel, Map<String, Object> body) throws IOException {
        Path target = resolveSafeSessionJsonPath(sessionRel);
        String field = DashboardJson.str(body, "field", "token").trim();
        if (!DashboardRunValidator.SAFE_TOKEN.matcher(field).matches() || hasControlChars(field)) {
            throw new IllegalArgumentException("Invalid session field name: " + field);
        }
        String rawToken = resolveIncomingSessionToken(body);
        if (hasControlChars(rawToken)) {
            throw new IllegalArgumentException("Session token contains disallowed control characters");
        }
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Map<String, Object> payload = Files.isRegularFile(target)
                ? DashboardJson.parseObject(Files.readString(target, StandardCharsets.UTF_8))
                : new LinkedHashMap<>();
        if (rawToken.isBlank()) {
            payload.remove(field);
        } else {
            payload.put(field, rawToken.trim());
        }
        HostEnvSupport.writeOwnerOnly(target, DashboardJson.pretty(payload) + "\n");
        cachedLiterals = null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", true);
        out.put("sessionFile", resolveRealRepoRoot().relativize(target).toString().replace('\\', '/'));
        out.put("status", getMaskedStatus());
        return out;
    }

    private Path resolveSafeSessionJsonPath(String sessionRel) throws IOException {
        if (hasInvalidSessionPathChars(sessionRel) || !sessionRel.toLowerCase(Locale.ROOT).endsWith(".json")) {
            throw new IllegalArgumentException("Invalid session JSON path: " + sessionRel);
        }
        Path relPath = Path.of(sessionRel);
        if (relPath.isAbsolute()) {
            throw new SecurityException("Absolute session JSON path rejected: " + sessionRel);
        }
        Path realRoot = resolveRealRepoRoot();
        Path target = realRoot.resolve(relPath).normalize();
        if (!target.startsWith(realRoot) || Files.isSymbolicLink(target)) {
            throw new SecurityException("Session JSON path escapes repository or is a symlink");
        }
        String normRel = realRoot.relativize(target).toString().replace('\\', '/');
        if (normRel.startsWith(".shaft-dashboard/") && !isExplicitlyConfiguredSessionFile(normRel)) {
            throw new SecurityException("Refusing to overwrite internal dashboard state file: " + normRel);
        }
        verifySessionTargetWithinRoot(target, realRoot);
        return target;
    }

    private static boolean hasInvalidSessionPathChars(String path) {
        return path.contains("..") || path.contains("\\") || hasControlChars(path);
    }

    private Path resolveRealRepoRoot() throws IOException {
        return Files.exists(repoRoot) ? repoRoot.toRealPath() : repoRoot;
    }

    private static void verifySessionTargetWithinRoot(Path target, Path realRoot) throws IOException {
        Path ancestor = target;
        while (ancestor != null && !Files.exists(ancestor)) {
            ancestor = ancestor.getParent();
        }
        if (ancestor == null || !ancestor.toRealPath().startsWith(realRoot)) {
            throw new SecurityException("Session JSON ancestor escapes repository root via symlink");
        }
        if (Files.exists(target) && !target.toRealPath().startsWith(realRoot)) {
            throw new SecurityException("Session JSON file escapes repository root via symlink");
        }
    }

    private boolean isExplicitlyConfiguredSessionFile(String normRel) {
        for (SessionFileConfig sf : YamlConfigLoader.loadOrDefault(repoRoot).secrets().sessionFiles()) {
            if (normRel.equals(sf.path().trim())) {
                return true;
            }
        }
        return false;
    }

    private static String resolveIncomingSessionToken(Map<String, Object> body) {
        return DashboardJson.str(body, "sessionToken",
                DashboardJson.str(body, "sessionId", DashboardJson.str(body, "token", "")));
    }

    /**
     * Resolves a secret value for internal execution (e.g., {@code CloudProvider}),
     * preferring {@code secrets.properties} and falling back to environment variables.
     *
     * @param key secret property key
     * @return secret value or {@code null} when unconfigured
     */
    public @Nullable String resolveSecret(String key) {
        if (key.isBlank()) {
            return null;
        }
        Properties stored = loadPropertiesQuiet(repoRoot.resolve(SECRETS_REL));
        String fileVal = stored.getProperty(key);
        if (isConfiguredValue(fileVal)) {
            return fileVal;
        }
        String envVal = System.getenv(key);
        return isConfiguredValue(envVal) ? envVal : null;
    }

    private static boolean isConfiguredValue(@Nullable String val) {
        if (val == null || val.isBlank()) {
            return false;
        }
        String upper = val.trim().toUpperCase(Locale.ROOT);
        return !upper.startsWith("YOUR_") && !upper.contains("PASTE");
    }

    /**
     * Redacts configured {@code secrets.properties} values, configured/discovered session-file tokens,
     * and generic credential patterns (auth tokens, access keys, bearer headers, session IDs,
     * passphrases, JWTs, and URL credentials) from {@code text} before emitting logs or diagnostic bundles.
     */
    public String redact(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String out = redactKnownValues(text);
        out = redactGenericPatterns(out);
        return out;
    }

    private String redactKnownValues(String text) {
        List<String> ordered = resolveCachedLiterals();
        if (ordered.isEmpty()) {
            return text;
        }
        String out = text;
        for (String val : ordered) {
            out = out.replace(val, MASK);
        }
        return out;
    }

    private List<String> resolveCachedLiterals() {
        long now = System.currentTimeMillis();
        Path secretsFile = repoRoot.resolve(SECRETS_REL);
        long currentMtime = lastModifiedQuiet(secretsFile);
        CachedLiterals snap = cachedLiterals;
        if (snap != null
                && snap.secretsMtimeMs() == currentMtime
                && (now - snap.loadedAtMs()) < LITERALS_CACHE_TTL_MS) {
            return snap.values();
        }
        Set<String> literals = new LinkedHashSet<>();
        Properties stored = loadPropertiesQuiet(secretsFile);
        for (String name : stored.stringPropertyNames()) {
            String val = stored.getProperty(name);
            if (val != null && val.length() >= 4) {
                literals.add(val);
            }
        }
        collectSessionLiteralValues(literals);
        List<String> ordered = new ArrayList<>(literals);
        ordered.sort(Comparator.comparingInt(String::length).reversed());
        List<String> immutable = List.copyOf(ordered);
        cachedLiterals = new CachedLiterals(immutable, now, currentMtime);
        return immutable;
    }

    private static long lastModifiedQuiet(Path file) {
        try {
            return Files.isRegularFile(file) && !Files.isSymbolicLink(file)
                    ? Files.getLastModifiedTime(file).toMillis()
                    : -1L;
        } catch (IOException e) {
            return -1L;
        }
    }

    private void collectSessionLiteralValues(Set<String> out) {
        SecretsConfig yamlSecrets = YamlConfigLoader.loadOrDefault(repoRoot).secrets();
        Path realRoot = resolveRealRepoRootQuiet();
        if (realRoot != null) {
            for (SessionFileConfig sf : yamlSecrets.sessionFiles()) {
                if (sf.path().isBlank() || hasInvalidSessionPathChars(sf.path())) {
                    continue;
                }
                Path file = resolveConfiguredSessionPath(sf.path(), realRoot);
                if (file != null && Files.isRegularFile(file)) {
                    String field = sf.field().isBlank() ? "token" : sf.field();
                    addSessionLiteralIfSensitive(readSessionFieldQuiet(file, field), out);
                }
            }
        }
        for (Path file : findSessionJsonFiles()) {
            collectSessionLiteralsFromJson(file, out);
        }
    }

    private static void collectSessionLiteralsFromJson(Path file, Set<String> out) {
        try {
            Map<String, Object> parsed = DashboardJson.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            collectSessionLiteralsFromMap(parsed, out);
            Object nestedProps = parsed.get("properties");
            if (nestedProps instanceof Map<?, ?> propsMap) {
                collectSessionLiteralsFromMap(DashboardJson.asObjectMap(propsMap), out);
            }
        } catch (IOException | RuntimeException ignored) {
            // Malformed or unreadable session JSON skipped cleanly.
        }
    }

    private static void collectSessionLiteralsFromMap(Map<String, Object> map, Set<String> out) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (!(entry.getValue() instanceof String s)) {
                continue;
            }
            if (looksLikeJwt(s) || isSensitiveKeyName(entry.getKey())) {
                addSessionLiteralIfSensitive(s, out);
            }
        }
    }

    private static void addSessionLiteralIfSensitive(@Nullable String raw, Set<String> out) {
        if (raw == null) {
            return;
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 8 && isConfiguredValue(trimmed)) {
            out.add(trimmed);
        }
    }

    /** Redacts generic credential patterns (JWTs, Bearer/Basic headers, Cookies, URL passwords, CLI flags, and key-value secrets). */
    static String redactGenericPatterns(String input) {
        String out = JWT_RE.matcher(input).replaceAll(MASK);
        out = URL_CREDENTIAL_RE.matcher(out).replaceAll("$1" + MASK + "$3");
        out = COOKIE_HEADER_RE.matcher(out).replaceAll("$1$2" + MASK);
        out = SENSITIVE_HEADER_RE.matcher(out).replaceAll("$1$2" + MASK);
        out = BEARER_SCHEME_RE.matcher(out).replaceAll("$1" + MASK);
        out = BASIC_SCHEME_RE.matcher(out).replaceAll("$1" + MASK);
        out = redactCliFlagSecrets(out);
        return redactSensitiveKeyValues(out);
    }

    private static String redactCliFlagSecrets(String text) {
        Matcher m = CLI_FLAG_SECRET_RE.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        do {
            String prefix = m.group(1);
            String replacement;
            if (m.group(2) != null) {
                replacement = isSafeNonSecretValue(m.group(2)) ? m.group(0) : prefix + "\"" + MASK + "\"";
            } else if (m.group(3) != null) {
                replacement = isSafeNonSecretValue(m.group(3)) ? m.group(0) : prefix + "'" + MASK + "'";
            } else {
                String bare = m.group(4);
                replacement = (bare == null || isSafeNonSecretValue(bare)) ? m.group(0) : prefix + MASK;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        } while (m.find());
        m.appendTail(sb);
        return sb.toString();
    }

    private static String redactSensitiveKeyValues(String text) {
        Matcher m = GENERIC_KV_RE.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        do {
            String key = m.group(1);
            String replacement = buildRedactedKvReplacement(m, key);
            if (replacement != null) {
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        } while (m.find());
        m.appendTail(sb);
        return sb.toString();
    }

    private static @Nullable String buildRedactedKvReplacement(Matcher m, String key) {
        if (!isSensitiveKeyName(key)) {
            return null;
        }
        for (int groupIdx : new int[]{3, 4, 5}) {
            String quotedVal = m.group(groupIdx);
            if (quotedVal != null) {
                if (isSafeNonSecretValue(quotedVal)) {
                    return null;
                }
                String full = m.group(0);
                int valStart = m.start(groupIdx) - m.start(0);
                int valEnd = m.end(groupIdx) - m.start(0);
                return full.substring(0, valStart) + MASK + full.substring(valEnd);
            }
        }
        String bareSep = m.group(6);
        String bareVal = m.group(7);
        if (bareSep != null && bareVal != null && !isSafeNonSecretValue(bareVal)) {
            return key + bareSep + MASK;
        }
        return null;
    }

    private static boolean isSafeNonSecretValue(String value) {
        String trimmed = value.trim();
        return trimmed.isEmpty()
                || MASK.equals(trimmed)
                || "[REDACTED]".equalsIgnoreCase(trimmed)
                || trimmed.startsWith("${");
    }

    private static boolean isSensitiveKeyName(@Nullable String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return false;
        }
        String orig = stripKeyPrefix(rawKey.trim());
        String normalized = orig.toLowerCase(Locale.ROOT).replace('-', '_');
        return SENSITIVE_KEY_EXACT.contains(normalized) || matchesSensitiveSuffix(orig, normalized);
    }

    private static String stripKeyPrefix(String trimmed) {
        if (trimmed.startsWith("-D") && trimmed.length() > 2) {
            return trimmed.substring(2);
        }
        int start = 0;
        while (start < trimmed.length() && trimmed.charAt(start) == '-') {
            start++;
        }
        return start > 0 ? trimmed.substring(start) : trimmed;
    }

    private static boolean matchesSensitiveSuffix(String orig, String normalized) {
        boolean sameLength = orig.length() == normalized.length();
        for (String sensitive : SENSITIVE_KEY_EXACT) {
            if (normalized.length() > sensitive.length() && normalized.endsWith(sensitive)) {
                int suffixStart = normalized.length() - sensitive.length();
                char prev = normalized.charAt(suffixStart - 1);
                if (prev == '_' || prev == '.') {
                    return true;
                }
                if (sameLength && isCamelBoundary(orig.charAt(suffixStart - 1), orig.charAt(suffixStart))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isCamelBoundary(char prev, char next) {
        return (Character.isLowerCase(prev) || Character.isDigit(prev)) && Character.isUpperCase(next);
    }

    /** Discovers JWT session files and parses {@code exp}/{@code iat} metadata without exposing tokens. */
    public List<Map<String, Object>> discoverSessionTokens() {
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seenFileKeys = new LinkedHashSet<>();
        SecretsConfig yamlSecrets = YamlConfigLoader.loadOrDefault(repoRoot).secrets();
        for (SessionFileConfig sf : yamlSecrets.sessionFiles()) {
            inspectConfiguredSessionFile(sf, out, seenFileKeys);
        }
        List<Path> candidates = findSessionJsonFiles();
        for (Path file : candidates) {
            inspectSessionFile(file, out, seenFileKeys);
        }
        return out;
    }

    private void inspectConfiguredSessionFile(
            SessionFileConfig sf, List<Map<String, Object>> out, Set<String> seenFileKeys) {
        if (sf.path().isBlank() || hasInvalidSessionPathChars(sf.path())) {
            return;
        }
        Path realRoot = resolveRealRepoRootQuiet();
        if (realRoot == null) {
            return;
        }
        Path file = resolveConfiguredSessionPath(sf.path(), realRoot);
        if (file == null) {
            return;
        }
        String rel = realRoot.relativize(file).toString().replace('\\', '/');
        String field = sf.field().isBlank() ? "token" : sf.field();
        seenFileKeys.add(rel + "\0" + field);
        if (!Files.isRegularFile(file)) {
            out.add(buildSessionRow(rel, field, sf.label(), false, null));
            return;
        }
        out.add(buildSessionRow(rel, field, sf.label(), true, readSessionFieldQuiet(file, field)));
    }

    private @Nullable Path resolveRealRepoRootQuiet() {
        try {
            return resolveRealRepoRoot();
        } catch (IOException e) {
            return null;
        }
    }

    private static @Nullable Path resolveConfiguredSessionPath(String rawPath, Path realRoot) {
        Path relPath = Path.of(rawPath);
        if (relPath.isAbsolute()) {
            return null;
        }
        Path file = realRoot.resolve(relPath).normalize();
        if (!file.startsWith(realRoot) || Files.isSymbolicLink(file)) {
            return null;
        }
        try {
            if (Files.exists(file) && !file.toRealPath().startsWith(realRoot)) {
                return null;
            }
        } catch (IOException e) {
            return null;
        }
        return file;
    }

    private static @Nullable String readSessionFieldQuiet(Path file, String field) {
        try {
            Map<String, Object> parsed = DashboardJson.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            Object v = extractFieldValue(parsed, field);
            return v instanceof String s ? s : null;
        } catch (IOException | RuntimeException ignored) {
            // Unreadable or malformed configured session file reported as unconfigured.
            return null;
        }
    }

    private static @Nullable Object extractFieldValue(Map<String, Object> root, String field) {
        if (root.containsKey(field)) {
            return root.get(field);
        }
        Object nestedProps = root.get("properties");
        if (nestedProps instanceof Map<?, ?> propsMap && propsMap.containsKey(field)) {
            return propsMap.get(field);
        }
        if (field.contains(".")) {
            Object cur = root;
            for (String seg : field.split("\\.", -1)) {
                if (!(cur instanceof Map<?, ?> m)) {
                    return null;
                }
                cur = m.get(seg);
                if (cur == null) {
                    return null;
                }
            }
            return cur;
        }
        return null;
    }

    private static Map<String, Object> buildSessionRow(
            String rel, String field, @Nullable String label, boolean exists, @Nullable String rawVal) {
        boolean configured = isConfiguredValue(rawVal);
        JwtMetadata meta = looksLikeJwt(rawVal) ? parseJwtMetadata(rawVal, Instant.now().getEpochSecond()) : null;
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("file", rel);
        row.put("key", field);
        row.put("field", field);
        if (label != null && !label.isBlank()) {
            row.put("label", label);
        }
        row.put("exists", exists);
        row.put("configured", configured);
        if (meta != null) {
            row.put("hasExpClaim", true);
            row.put("iat", meta.iatEpochSec());
            row.put("exp", meta.expEpochSec());
            row.put("remainingMinutes", meta.remainingMinutes());
            row.put("expired", meta.expired());
        } else {
            row.put("hasExpClaim", false);
            row.put("iat", 0L);
            row.put("exp", 0L);
            row.put("remainingMinutes", 0L);
            row.put("expired", !configured);
        }
        return row;
    }

    private void inspectSessionFile(Path file, List<Map<String, Object>> out, Set<String> seenFileKeys) {
        try {
            Map<String, Object> parsed = DashboardJson.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            String rel = repoRoot.relativize(file).toString().replace('\\', '/');
            inspectSessionMap(rel, parsed, out, seenFileKeys);
            Object nestedProps = parsed.get("properties");
            if (nestedProps instanceof Map<?, ?> propsMap) {
                inspectSessionMap(rel, DashboardJson.asObjectMap(propsMap), out, seenFileKeys);
            }
        } catch (IOException | RuntimeException ignored) {
            // Malformed or unreadable session JSON skipped cleanly.
        }
    }

    private static void inspectSessionMap(
            String rel, Map<String, Object> map, List<Map<String, Object>> out, Set<String> seenFileKeys) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (!(entry.getValue() instanceof String s)) {
                continue;
            }
            if (!seenFileKeys.add(rel + "\0" + entry.getKey())) {
                continue;
            }
            String keyLower = entry.getKey().toLowerCase(Locale.ROOT);
            boolean placeholderToken = !isConfiguredValue(s)
                    && (keyLower.contains("token") || keyLower.contains("jwt") || keyLower.contains("session"));
            if (!placeholderToken && !looksLikeJwt(s)) {
                continue;
            }
            JwtMetadata meta = looksLikeJwt(s) ? parseJwtMetadata(s, Instant.now().getEpochSecond()) : null;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("file", rel);
            row.put("key", entry.getKey());
            row.put("field", entry.getKey());
            row.put("exists", true);
            row.put("configured", isConfiguredValue(s));
            if (meta != null) {
                row.put("hasExpClaim", true);
                row.put("iat", meta.iatEpochSec());
                row.put("exp", meta.expEpochSec());
                row.put("remainingMinutes", meta.remainingMinutes());
                row.put("expired", meta.expired());
            } else {
                row.put("hasExpClaim", false);
                row.put("iat", 0L);
                row.put("exp", 0L);
                row.put("remainingMinutes", 0L);
                row.put("expired", placeholderToken);
            }
            out.add(row);
        }
    }

    /** Parses JWT {@code iat} and {@code exp} claims without logging or retaining raw token bytes. */
    public static @Nullable JwtMetadata parseJwtMetadata(@Nullable String jwt, long nowEpochSec) {
        if (!looksLikeJwt(jwt) || jwt == null) {
            return null;
        }
        String[] parts = jwt.trim().split("\\.", -1);
        if (parts.length < 2) {
            return null;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(parts[1]);
            Map<String, Object> claims = DashboardJson.parseObject(new String(decoded, StandardCharsets.UTF_8));
            long exp = DashboardJson.longVal(claims.get("exp"), 0L);
            long iat = DashboardJson.longVal(claims.get("iat"), 0L);
            if (exp <= 0L) {
                return null;
            }
            long remSec = exp - nowEpochSec;
            long remMin = Math.floorDiv(remSec, 60L);
            return new JwtMetadata(iat, exp, remMin, remSec <= 0L);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean looksLikeJwt(@Nullable String s) {
        if (s == null) {
            return false;
        }
        String trimmed = s.trim();
        int first = trimmed.indexOf('.');
        int second = first >= 0 ? trimmed.indexOf('.', first + 1) : -1;
        return first > 0 && second > first + 1 && trimmed.length() > 20;
    }

    private List<Path> findSessionJsonFiles() {
        Set<Path> out = new LinkedHashSet<>();
        for (String dirRel : List.of(".", ".shaft-dashboard", "target", "src/test/resources", "src/test/resources/testDataFiles")) {
            Path dir = ".".equals(dirRel) ? repoRoot : repoRoot.resolve(dirRel);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            int depth = dirRel.endsWith("testDataFiles") ? 2 : 1;
            try (Stream<Path> s = Files.walk(dir, depth)) {
                s.filter(p -> !Files.isSymbolicLink(p) && Files.isRegularFile(p))
                        .filter(p -> {
                            String n = DashboardJson.fileNameOf(p).toLowerCase(Locale.ROOT);
                            return n.endsWith(".json") && (n.contains("session") || n.startsWith("login"));
                        })
                        .sorted()
                        .forEach(out::add);
            } catch (IOException ignored) {
                // Ignore unreadable directory.
            }
        }
        return new ArrayList<>(out);
    }

    private Map<String, String> discoverExampleKeys() {
        Map<String, String> hints = new LinkedHashMap<>();
        for (String rel : List.of(
                "src/main/resources/properties/secrets.properties.example",
                "src/test/resources/properties/secrets.properties.example",
                "src/main/resources/properties/secrets.example.properties")) {
            Path example = repoRoot.resolve(rel);
            if (!Files.isRegularFile(example) || Files.isSymbolicLink(example)) {
                continue;
            }
            Properties p = loadPropertiesQuiet(example);
            for (String key : p.stringPropertyNames()) {
                hints.putIfAbsent(key, rel);
            }
        }
        return hints;
    }

    private static Map<String, String> validateUpdates(Map<String, Object> updates) {
        Map<String, String> clean = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : updates.entrySet()) {
            String key = entry.getKey();
            if (key == null || hasControlChars(key) || !DashboardRunValidator.SAFE_TOKEN.matcher(key.trim()).matches()) {
                throw new IllegalArgumentException("Invalid secret key: " + key);
            }
            String val = entry.getValue() == null ? "" : String.valueOf(entry.getValue());
            if (hasControlChars(val)) {
                throw new IllegalArgumentException(
                        "Secret value for '" + key.trim() + "' contains disallowed control characters");
            }
            clean.put(key.trim(), val);
        }
        return clean;
    }

    private static boolean hasControlChars(String s) {
        return s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\0') >= 0;
    }

    private static List<String> mergePropertyLines(List<String> existing, Map<String, String> updates) {
        Map<String, String> remaining = new LinkedHashMap<>(updates);
        List<String> out = new ArrayList<>(existing.size() + remaining.size());
        for (String line : existing) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                out.add(line);
                continue;
            }
            int sep = findKeySeparator(line);
            if (sep <= 0) {
                out.add(line);
                continue;
            }
            String key = line.substring(0, sep).trim();
            if (remaining.containsKey(key)) {
                String newVal = remaining.remove(key);
                if (newVal != null && !newVal.isEmpty()) {
                    out.add(key + "=" + escapePropertyValue(newVal));
                }
            } else {
                out.add(line);
            }
        }
        for (Map.Entry<String, String> extra : remaining.entrySet()) {
            if (!extra.getValue().isEmpty()) {
                out.add(extra.getKey() + "=" + escapePropertyValue(extra.getValue()));
            }
        }
        return out;
    }

    private static int findKeySeparator(String line) {
        int eq = line.indexOf('=');
        int colon = line.indexOf(':');
        if (eq < 0) {
            return colon;
        }
        if (colon < 0) {
            return eq;
        }
        return Math.min(eq, colon);
    }

    private static String escapePropertyValue(String v) {
        return v.replace("\\", "\\\\");
    }

    private static Properties loadPropertiesQuiet(Path file) {
        Properties props = new Properties();
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            return props;
        }
        try (InputStream is = Files.newInputStream(file)) {
            props.load(new java.io.InputStreamReader(is, StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // Unreadable secrets file returns empty properties.
        }
        return props;
    }
}
