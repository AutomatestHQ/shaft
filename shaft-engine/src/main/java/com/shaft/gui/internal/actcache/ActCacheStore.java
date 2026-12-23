package com.shaft.gui.internal.actcache;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local zero-LLM action cache stored under {@code .shaft/act-cache/} with atomic {@code 0600}
 * POSIX writes, TTL expiration, structural-hash keying, and execution-only {@code %secret:key%}
 * substitution so raw secrets are never persisted to disk.
 */
public final class ActCacheStore {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final Pattern SECRET_TOKEN = Pattern.compile("%secret:([A-Za-z0-9_.-]+)%");
    private static final Set<PosixFilePermission> OWNER_RW = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

    private final Path cacheDir;
    private final long defaultTtlSeconds;

    /**
     * One cached verified locator/action template.
     *
     * @param keyHex SHA-256 cache key hex
     * @param urlOrigin origin URL (scheme + host + port)
     * @param intent normalized user intent
     * @param axStructuralHash structural accessibility-tree digest
     * @param locatorStrategy strategy such as {@code css}, {@code role}, or {@code id}
     * @param locatorValue verified locator selector
     * @param actionTemplate action payload template (may reference {@code %secret:key%}, never raw secrets)
     * @param expiresAtEpochSeconds expiration epoch second in UTC
     */
    public record CacheEntry(
            String keyHex,
            String urlOrigin,
            String intent,
            String axStructuralHash,
            String locatorStrategy,
            String locatorValue,
            String actionTemplate,
            long expiresAtEpochSeconds) {
    }

    /**
     * Creates a cache store backed by {@code <rootDir>/.shaft/act-cache}.
     *
     * @param cacheDir target directory (created lazily on write)
     * @param defaultTtlSeconds default entry TTL in seconds (must be positive)
     */
    public ActCacheStore(Path cacheDir, long defaultTtlSeconds) {
        this.cacheDir = Objects.requireNonNull(cacheDir, "cacheDir");
        if (defaultTtlSeconds <= 0) {
            throw new IllegalArgumentException("defaultTtlSeconds must be > 0");
        }
        this.defaultTtlSeconds = defaultTtlSeconds;
    }

    /**
     * Computes the deterministic content-addressed SHA-256 key for an action template.
     *
     * @param urlOrigin origin URL
     * @param intent natural-language action intent
     * @param axStructuralHash structural AXTree hash
     * @return 64-char lowercase hex SHA-256 key
     */
    public static String cacheKey(String urlOrigin, String intent, String axStructuralHash) {
        String normalizedOrigin = safe(urlOrigin).trim().toLowerCase(Locale.ROOT);
        String normalizedIntent = safe(intent).trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        String normalizedAx = safe(axStructuralHash).trim().toLowerCase(Locale.ROOT);
        String material = normalizedOrigin + "\0" + normalizedIntent + "\0" + normalizedAx;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * Writes a verified action entry atomically with owner-only permissions on POSIX filesystems.
     * Rejects entries whose {@code actionTemplate} appears to contain inline secret literals when
     * {@code forbiddenSecretValues} are supplied.
     *
     * @param urlOrigin origin URL
     * @param intent action intent
     * @param axStructuralHash structural AXTree hash
     * @param locatorStrategy verified locator strategy
     * @param locatorValue verified locator selector
     * @param actionTemplate templated action value using {@code %secret:key%} placeholders
     * @param forbiddenSecretValues raw secret values that must never be written to disk
     * @return stored entry
     * @throws IOException when atomic persistence fails
     */
    public CacheEntry put(
            String urlOrigin,
            String intent,
            String axStructuralHash,
            String locatorStrategy,
            String locatorValue,
            String actionTemplate,
            Set<String> forbiddenSecretValues) throws IOException {
        String tpl = safe(actionTemplate);
        for (String raw : forbiddenSecretValues == null ? Set.<String>of() : forbiddenSecretValues) {
            if (raw != null && !raw.isEmpty() && (tpl.contains(raw) || safe(locatorValue).contains(raw))) {
                throw new IllegalArgumentException("Refusing to persist raw secret value in act-cache");
            }
        }
        String key = cacheKey(urlOrigin, intent, axStructuralHash);
        long expires = Instant.now().getEpochSecond() + defaultTtlSeconds;
        CacheEntry entry = new CacheEntry(
                key, safe(urlOrigin), safe(intent), safe(axStructuralHash),
                safe(locatorStrategy), safe(locatorValue), tpl, expires);
        writeAtomically0600(entryPath(key), entry);
        return entry;
    }

    /**
     * Looks up a live (unexpired) entry, removing stale files when expired or corrupt.
     *
     * @param urlOrigin origin URL
     * @param intent action intent
     * @param axStructuralHash structural AXTree hash
     * @return valid entry, or {@code null} on cache miss or expiry
     */
    public @Nullable CacheEntry get(String urlOrigin, String intent, String axStructuralHash) {
        String key = cacheKey(urlOrigin, intent, axStructuralHash);
        Path file = entryPath(key);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            long expires = node.path("expiresAtEpochSeconds").asLong(0L);
            if (expires <= Instant.now().getEpochSecond()) {
                Files.deleteIfExists(file);
                return null;
            }
            return new CacheEntry(
                    node.path("keyHex").asText(key),
                    node.path("urlOrigin").asText(""),
                    node.path("intent").asText(""),
                    node.path("axStructuralHash").asText(""),
                    node.path("locatorStrategy").asText(""),
                    node.path("locatorValue").asText(""),
                    node.path("actionTemplate").asText(""),
                    expires);
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {
                // Best-effort cleanup of corrupt cache entry.
            }
            return null;
        }
    }

    /**
     * Invalidates a cached entry by key components.
     *
     * @param urlOrigin origin URL
     * @param intent action intent
     * @param axStructuralHash structural AXTree hash
     * @throws IOException when file deletion fails
     */
    public void invalidate(String urlOrigin, String intent, String axStructuralHash) throws IOException {
        Files.deleteIfExists(entryPath(cacheKey(urlOrigin, intent, axStructuralHash)));
    }

    /**
     * Expands {@code %secret:key%} placeholders strictly in memory for execution.
     *
     * @param template action template containing optional {@code %secret:key%} tokens
     * @param resolver vault resolver mapping secret keys to runtime values
     * @return materialized runtime string
     * @throws IllegalStateException when a referenced secret key cannot be resolved
     */
    public static String resolveSecretsForExecution(String template, Function<String, @Nullable String> resolver) {
        Matcher matcher = SECRET_TOKEN.matcher(safe(template));
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String secret = resolver.apply(key);
            if (secret == null) {
                throw new IllegalStateException("Missing vault secret for act-cache token: " + key);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(secret));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private Path entryPath(String keyHex) {
        return cacheDir.resolve(keyHex + ".json");
    }

    private void writeAtomically0600(Path target, CacheEntry entry) throws IOException {
        Files.createDirectories(cacheDir);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("keyHex", entry.keyHex());
        payload.put("urlOrigin", entry.urlOrigin());
        payload.put("intent", entry.intent());
        payload.put("axStructuralHash", entry.axStructuralHash());
        payload.put("locatorStrategy", entry.locatorStrategy());
        payload.put("locatorValue", entry.locatorValue());
        payload.put("actionTemplate", entry.actionTemplate());
        payload.put("expiresAtEpochSeconds", entry.expiresAtEpochSeconds());
        String json = MAPPER.writeValueAsString(payload);
        Path tmp = Files.createTempFile(cacheDir, ".act-cache-", ".tmp");
        try {
            try {
                Files.setPosixFilePermissions(tmp, OWNER_RW);
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystem (Windows).
            }
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.setPosixFilePermissions(target, OWNER_RW);
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystem (Windows).
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String safe(@Nullable String value) {
        return value == null ? "" : value;
    }
}
