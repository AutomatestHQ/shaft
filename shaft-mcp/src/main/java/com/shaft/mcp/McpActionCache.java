package com.shaft.mcp;

import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local, Git-versionable zero-LLM CI replay cache stored at {@code .shaft/act-cache/<suite>.json}
 * (#8514 / #8559).
 *
 * <p>Keys actions on {@code (normalizedUrlWithoutAnalyticsParams, actionVerb, canonicalInstructionHash,
 * scopeSelectorHash)}, stores verified {@link ShaftLocatorChain} JSON plus generated SHAFT Java code,
 * enforces {@code CacheStatus.DISABLED} whenever any {@code %SECRET_KEY%} or {@code %secret:key%}
 * placeholder is bound, enforces {@code Path.toRealPath()} symlink confinement, and supports
 * execution-only secret substitution without persisting or logging secret bytes.
 */
public final class McpActionCache {
    /** Cache lookup / replay outcome. */
    public enum CacheStatus {
        HIT,
        MISS,
        MISS_STALE_SELECTOR,
        DISABLED
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern SECRET_PLACEHOLDER =
            Pattern.compile("%(?:secret:([A-Za-z_][A-Za-z0-9_.-]*)|([A-Z_][A-Z0-9_]{2,}))%");
    private static final Pattern SAFE_SUITE = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Set<String> ANALYTICS_PARAMS = Set.of(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id",
            "fbclid", "gclid", "dclid", "msclkid", "mc_cid", "mc_eid", "_ga", "_gl");

    private final Object ioLock = new Object();
    private final Path workspaceRoot;
    private final Path suiteFile;
    private final int confirmationThreshold;

    /** One cached verified locator chain entry persisted inside {@code .shaft/act-cache/<suite>.json}. */
    public record CacheEntry(
            String key,
            String normalizedUrl,
            String actionVerb,
            String instructionHash,
            String scopeHash,
            String locatorChainJson,
            String shaftJavaCode,
            int confirmationCount,
            String domSignatureHash) {
    }

    /** Result of a cache lookup or CI replay check. */
    public record LookupResult(
            CacheStatus status,
            @Nullable CacheEntry entry,
            String javaCodeMarkdown,
            int llmCallsUsed) {
    }

    /**
     * Opens a local suite cache at {@code <workspaceRoot>/.shaft/act-cache/<suite>.json}.
     */
    public McpActionCache(Path workspaceRoot, String suiteName, int confirmationThreshold) {
        this.workspaceRoot = Objects.requireNonNull(workspaceRoot, "workspaceRoot").toAbsolutePath().normalize();
        String safeSuite = suiteName == null ? "default" : suiteName.trim();
        if (!SAFE_SUITE.matcher(safeSuite).matches() || safeSuite.contains("..")) {
            throw new IllegalArgumentException("Invalid act-cache suite name: " + suiteName);
        }
        if (confirmationThreshold < 1) {
            throw new IllegalArgumentException("confirmationThreshold must be >= 1");
        }
        this.suiteFile = this.workspaceRoot.resolve(".shaft").resolve("act-cache").resolve(safeSuite + ".json");
        this.confirmationThreshold = confirmationThreshold;
    }

    /** Returns the resolved suite cache file path. */
    public Path suiteFile() {
        return suiteFile;
    }

    /** Returns {@code true} when {@code text} references any {@code %SECRET_KEY%} or {@code %secret:key%} token. */
    public static boolean containsSecretPlaceholder(@Nullable String text) {
        return text != null && SECRET_PLACEHOLDER.matcher(text).find();
    }

    /**
     * Resolves {@code %SECRET_KEY%} / {@code %secret:key%} tokens strictly at execution time.
     *
     * @throws IllegalStateException when a referenced secret cannot be resolved
     */
    public static String resolveSecretsForExecution(
            @Nullable String input, Function<String, @Nullable String> resolver) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        Matcher matcher = SECRET_PLACEHOLDER.matcher(input);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            String secret = resolver.apply(key);
            if (secret == null) {
                throw new IllegalStateException("Unresolved execution-only secret token: " + key);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(secret));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** Strips tracking/analytics query params, omits userinfo/fragment, and redacts sensitive params. */
    public static String normalizeUrl(@Nullable String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        String trimmed = rawUrl.trim();
        try {
            URI uri = URI.create(trimmed);
            StringBuilder out = new StringBuilder();
            appendNormalizedOrigin(out, uri);
            String path = uri.getRawPath();
            out.append(path == null || path.isEmpty() ? "/" : path);
            String filteredQuery = filterAnalyticsQuery(uri.getRawQuery());
            if (!filteredQuery.isEmpty()) {
                out.append('?').append(filteredQuery);
            }
            return McpBrowserSecurityGuard.redactUrlParams(out.toString());
        } catch (IllegalArgumentException ex) {
            return McpBrowserSecurityGuard.redactUrlParams(trimmed);
        }
    }

    private static void appendNormalizedOrigin(StringBuilder out, URI uri) {
        String scheme = uri.getScheme();
        if (scheme == null || scheme.isEmpty()) {
            return;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        out.append(scheme.toLowerCase(Locale.ROOT)).append("://").append(host);
        if (uri.getPort() > 0) {
            out.append(':').append(uri.getPort());
        }
    }

    /** Computes deterministic SHA-256 cache key for an action. */
    public static String cacheKey(
            String rawUrl, String actionVerb, String instruction, @Nullable String scopeSelector) {
        String normalizedUrl = normalizeUrl(rawUrl);
        String verb = safe(actionVerb).trim().toLowerCase(Locale.ROOT);
        String instrHash = sha256(safe(instruction).trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
        String scopeHash = sha256(safe(scopeSelector).trim());
        return sha256(normalizedUrl + "\0" + verb + "\0" + instrHash + "\0" + scopeHash);
    }

    /**
     * Looks up a cached action. Returns {@link CacheStatus#DISABLED} whenever any argument carries a
     * secret placeholder; returns {@link CacheStatus#HIT} with {@code llmCallsUsed=0} when confirmed.
     */
    public LookupResult lookup(
            String rawUrl,
            String actionVerb,
            String instruction,
            @Nullable String scopeSelector,
            @Nullable String inputValue) {
        if (hasAnySecret(rawUrl, instruction, scopeSelector, inputValue)) {
            return new LookupResult(CacheStatus.DISABLED, null, "", 0);
        }
        String key = cacheKey(rawUrl, actionVerb, instruction, scopeSelector);
        CacheEntry entry;
        synchronized (ioLock) {
            entry = readAll().get(key);
        }
        if (entry == null || entry.confirmationCount() < confirmationThreshold) {
            return new LookupResult(CacheStatus.MISS, entry, "", 0);
        }
        return new LookupResult(CacheStatus.HIT, entry, formatCodeMarkdown(entry.shaftJavaCode()), 0);
    }

    /**
     * Persists or updates a verified {@link ShaftLocatorChain} entry atomically unless secrets are bound.
     */
    public LookupResult recordVerified(
            String rawUrl,
            String actionVerb,
            String instruction,
            @Nullable String scopeSelector,
            @Nullable String inputValue,
            String locatorChainJson,
            String domSignatureHash) throws IOException {
        if (hasAnySecret(rawUrl, instruction, scopeSelector, inputValue, locatorChainJson)) {
            return new LookupResult(CacheStatus.DISABLED, null, "", 0);
        }
        String shaftJavaCode = ShaftLocatorChain.code(locatorChainJson);
        String normalizedUrl = normalizeUrl(rawUrl);
        String verb = safe(actionVerb).trim().toLowerCase(Locale.ROOT);
        String instrHash = sha256(safe(instruction).trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
        String scopeHash = sha256(safe(scopeSelector).trim());
        String key = cacheKey(rawUrl, actionVerb, instruction, scopeSelector);

        synchronized (ioLock) {
            Map<String, CacheEntry> entries = new LinkedHashMap<>(readAll());
            CacheEntry previous = entries.get(key);
            int confirmations = (previous != null && previous.locatorChainJson().equals(locatorChainJson))
                    ? previous.confirmationCount() + 1
                    : 1;
            CacheEntry updated = new CacheEntry(
                    key, normalizedUrl, verb, instrHash, scopeHash,
                    locatorChainJson, shaftJavaCode, confirmations, safe(domSignatureHash));
            entries.put(key, updated);
            writeAllAtomically(entries);
            CacheStatus status = confirmations >= confirmationThreshold ? CacheStatus.HIT : CacheStatus.MISS;
            return new LookupResult(status, updated, formatCodeMarkdown(shaftJavaCode), 0);
        }
    }

    /**
     * Marks a cached entry stale after a selector failure and atomically records the healed chain.
     */
    public LookupResult healStaleEntry(
            String rawUrl,
            String actionVerb,
            String instruction,
            @Nullable String scopeSelector,
            String healedLocatorChainJson,
            String domSignatureHash) throws IOException {
        if (hasAnySecret(rawUrl, instruction, scopeSelector, healedLocatorChainJson)) {
            return new LookupResult(CacheStatus.DISABLED, null, "", 0);
        }
        String shaftJavaCode = ShaftLocatorChain.code(healedLocatorChainJson);
        String normalizedUrl = normalizeUrl(rawUrl);
        String verb = safe(actionVerb).trim().toLowerCase(Locale.ROOT);
        String instrHash = sha256(safe(instruction).trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
        String scopeHash = sha256(safe(scopeSelector).trim());
        String key = cacheKey(rawUrl, actionVerb, instruction, scopeSelector);

        synchronized (ioLock) {
            Map<String, CacheEntry> entries = new LinkedHashMap<>(readAll());
            CacheEntry healed = new CacheEntry(
                    key, normalizedUrl, verb, instrHash, scopeHash,
                    healedLocatorChainJson, shaftJavaCode, confirmationThreshold, safe(domSignatureHash));
            entries.put(key, healed);
            writeAllAtomically(entries);
            return new LookupResult(CacheStatus.MISS_STALE_SELECTOR, healed, formatCodeMarkdown(shaftJavaCode), 1);
        }
    }

    private static boolean hasAnySecret(@Nullable String... values) {
        for (String value : values) {
            if (containsSecretPlaceholder(value)) {
                return true;
            }
        }
        return false;
    }

    private static String formatCodeMarkdown(String javaCode) {
        return "### Ran SHAFT Java code\n```java\n" + javaCode + "\n```";
    }

    private static String filterAnalyticsQuery(@Nullable String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return "";
        }
        List<String> kept = new ArrayList<>();
        for (String pair : rawQuery.split("&", -1)) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = (eq >= 0 ? pair.substring(0, eq) : pair).trim().toLowerCase(Locale.ROOT);
            if (!ANALYTICS_PARAMS.contains(key)) {
                kept.add(pair);
            }
        }
        kept.sort(String::compareTo);
        return String.join("&", kept);
    }

    private Path verifyConfinedCacheDir(boolean createIfMissing) throws IOException {
        Path realRoot = workspaceRoot.toRealPath();
        Path dotShaft = realRoot.resolve(".shaft");
        assertSafeDirectory(realRoot, dotShaft, createIfMissing);
        Path cacheDir = dotShaft.resolve("act-cache");
        assertSafeDirectory(realRoot, cacheDir, createIfMissing);
        if (Files.isSymbolicLink(suiteFile)) {
            throw new SecurityException("Refusing symlink act-cache suite file: " + suiteFile);
        }
        return cacheDir;
    }

    private static void assertSafeDirectory(Path realRoot, Path dir, boolean createIfMissing) throws IOException {
        if (Files.isSymbolicLink(dir)) {
            throw new SecurityException("Refusing symlink act-cache directory: " + dir);
        }
        if (Files.exists(dir)) {
            if (!Files.isDirectory(dir) || !dir.toRealPath().startsWith(realRoot)) {
                throw new SecurityException("Act-cache directory escapes workspace root: " + dir);
            }
        } else if (createIfMissing) {
            Files.createDirectory(dir);
        }
    }

    private Map<String, CacheEntry> readAll() {
        try {
            if (Files.isSymbolicLink(suiteFile)) {
                throw new SecurityException("Refusing symlink act-cache suite file: " + suiteFile);
            }
            if (!Files.isRegularFile(suiteFile)) {
                return Map.of();
            }
            verifyConfinedCacheDir(false);
            String raw = Files.readString(suiteFile, StandardCharsets.UTF_8);
            if (raw.isBlank()) {
                return Map.of();
            }
            Map<String, CacheEntry> parsed = MAPPER.readValue(raw, new TypeReference<Map<String, CacheEntry>>() {
            });
            return parsed == null ? Map.of() : parsed;
        } catch (SecurityException sec) {
            throw sec;
        } catch (IOException | RuntimeException ex) {
            return Map.of();
        }
    }

    private void writeAllAtomically(Map<String, CacheEntry> entries) throws IOException {
        Path parent = verifyConfinedCacheDir(true);
        Path target = parent.resolve(Objects.requireNonNull(suiteFile.getFileName(), "suiteFile name"));
        String json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(entries);
        Path tmp = Files.createTempFile(parent, ".act-cache-", ".tmp");
        try {
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String safe(@Nullable String value) {
        return value == null ? "" : value;
    }
}
