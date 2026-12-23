package com.shaft.gui.internal.actcache;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Set;

public class ActCacheStoreTest {
    @Test
    public void persistsTemplatedEntryWithoutRawSecretsAndResolvesAtExecution() throws Exception {
        Path dir = Files.createTempDirectory("shaft-act-cache");
        ActCacheStore store = new ActCacheStore(dir, 300);

        String secret = "fake-value";
        Assert.expectThrows(IllegalArgumentException.class, () -> store.put(
                "https://app.example.com", "fill api key", "ax123", "css", "#key", secret, Set.of(secret)));

        ActCacheStore.CacheEntry saved = store.put(
                "https://app.example.com", "Fill   API Key", "ax123", "css", "#key",
                "%secret:API_KEY%", Set.of(secret));
        Path entryFile = dir.resolve(saved.keyHex() + ".json");
        Assert.assertTrue(Files.isRegularFile(entryFile));
        Assert.assertFalse(Files.readString(entryFile).contains(secret));

        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(entryFile);
            Assert.assertEquals(perms, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem.
        }

        ActCacheStore.CacheEntry hit = store.get("https://APP.example.com", "fill api key", "AX123");
        Assert.assertNotNull(hit);
        Map<String, String> vault = Map.of("API_KEY", secret);
        Assert.assertEquals(
                ActCacheStore.resolveSecretsForExecution(java.util.Objects.requireNonNull(hit).actionTemplate(), vault::get),
                secret);
        Assert.expectThrows(IllegalStateException.class,
                () -> ActCacheStore.resolveSecretsForExecution("%secret:MISSING%", vault::get));

        store.invalidate("https://app.example.com", "fill api key", "ax123");
        Assert.assertNull(store.get("https://app.example.com", "fill api key", "ax123"));
        store.invalidate("https://app.example.com", "never-stored", "ax0");
    }

    @Test
    public void coversValidationExpiryCorruptionAndPlainTemplates() throws Exception {
        Path dir = Files.createTempDirectory("shaft-act-cache-edge");
        Assert.expectThrows(IllegalArgumentException.class, () -> new ActCacheStore(dir, 0));
        ActCacheStore store = new ActCacheStore(dir, 60);
        String raw = "fake-value";
        Assert.expectThrows(IllegalArgumentException.class, () -> store.put(
                "https://app.example.com", "fill", "ax1", "css", "#" + raw, "ok", Set.of(raw)));
        ActCacheStore.CacheEntry saved = store.put(
                "https://app.example.com", "click", "ax2", "css", "#btn", "plain-text", null);
        Assert.assertEquals(ActCacheStore.resolveSecretsForExecution("plain-text", k -> null), "plain-text");

        Path entry = dir.resolve(saved.keyHex() + ".json");
        Files.writeString(entry, "{\"expiresAtEpochSeconds\":1}");
        Assert.assertNull(store.get("https://app.example.com", "click", "ax2"));
        Assert.assertFalse(Files.exists(entry));

        ActCacheStore.CacheEntry corrupt = store.put(
                "https://app.example.com", "bad", "ax3", "css", "#x", "v", Set.of());
        Files.writeString(dir.resolve(corrupt.keyHex() + ".json"), "{not-json");
        Assert.assertNull(store.get("https://app.example.com", "bad", "ax3"));

        Assert.assertNotNull(store.put("https://app.example.com", "null-loc", "ax4", "css", null, "v", Set.of("")));
    }
}
