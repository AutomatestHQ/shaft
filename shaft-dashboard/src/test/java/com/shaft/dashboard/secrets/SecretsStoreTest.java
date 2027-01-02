package com.shaft.dashboard.secrets;

import com.shaft.dashboard.internal.DashboardJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretsStoreTest {

    @Test
    void masksSecretsEnforces0600RejectsControlCharsAndInspectsJwtExpiry(@TempDir Path repo) throws Exception {
        Path propsDir = Files.createDirectories(repo.resolve("src/main/resources/properties"));
        Files.writeString(propsDir.resolve("secrets.properties.example"),
                "# BrowserStack key\nBROWSERSTACK_USERNAME=\nBROWSERSTACK_ACCESS_KEY=\n",
                StandardCharsets.UTF_8);

        SecretsStore store = new SecretsStore(repo);
        Map<String, Object> initial = store.getMaskedStatus();
        assertEquals(false, initial.get("exists"));
        assertFalse(((List<?>) initial.get("keys")).isEmpty());

        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(null));
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of("bad key!", "v")));
        assertThrows(IllegalArgumentException.class,
                () -> store.updateSecrets(Map.of("BROWSERSTACK_ACCESS_KEY", "line1\nline2")));
        assertThrows(IllegalArgumentException.class,
                () -> store.updateSecrets(Map.of("BROWSERSTACK_ACCESS_KEY", "line1\rline2")));
        assertThrows(IllegalArgumentException.class,
                () -> store.updateSecrets(Map.of("BROWSERSTACK_ACCESS_KEY", "abc\0def")));

        Map<String, Object> saved = store.updateSecrets(Map.of(
                "BROWSERSTACK_USERNAME", "my-bs-user",
                "BROWSERSTACK_ACCESS_KEY", "very-secret-token-987654"));
        assertEquals(true, saved.get("saved"));
        assertFalse(DashboardJson.stringify(saved).contains("very-secret-token-987654"));

        Path secretsFile = repo.resolve("src/main/resources/properties/secrets.properties");
        assertTrue(Files.isRegularFile(secretsFile));
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(secretsFile);
            assertFalse(perms.contains(PosixFilePermission.GROUP_READ));
            assertFalse(perms.contains(PosixFilePermission.OTHERS_READ));
            assertFalse(perms.contains(PosixFilePermission.OTHERS_WRITE));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem (Windows).
        }

        Map<String, Object> statusAfter = store.getMaskedStatus();
        String jsonAfter = DashboardJson.stringify(statusAfter);
        assertFalse(jsonAfter.contains("very-secret-token-987654"));
        assertFalse(jsonAfter.contains("my-bs-user"));
        assertEquals("***", store.redact("Authorization: Bearer very-secret-token-987654").contains("very-secret-token-987654") ? "FAIL" : "***");
        assertTrue(store.redact("using my-bs-user key").contains("***"));
        assertEquals("very-secret-token-987654", store.resolveSecret("BROWSERSTACK_ACCESS_KEY"));

        // Clear value by setting blank
        store.updateSecrets(Map.of("BROWSERSTACK_ACCESS_KEY", "   "));
        assertNull(store.resolveSecret("BROWSERSTACK_ACCESS_KEY"));

        // Session JWT expiry metadata discovery
        long now = Instant.now().getEpochSecond();
        String jwt = encodeJwt(now - 60, now + 1800);
        Files.writeString(repo.resolve("auth-session.json"),
                "{\"accessToken\":\"" + jwt + "\"}", StandardCharsets.UTF_8);

        List<Map<String, Object>> tokens = store.discoverSessionTokens();
        assertEquals(1, tokens.size());
        assertEquals(false, tokens.getFirst().get("expired"));
        assertTrue(DashboardJson.longVal(tokens.getFirst().get("remainingMinutes"), 0L) >= 20L);
        assertNotNull(SecretsStore.parseJwtMetadata(jwt, now));
        assertNull(SecretsStore.parseJwtMetadata("not-a-jwt", now));
        assertNull(SecretsStore.parseJwtMetadata(null, now));

        // Expired JWT, missing-exp JWT, and malformed session JSON resilience
        Base64.Encoder urlEnc = Base64.getUrlEncoder().withoutPadding();
        String noExpJwt = urlEnc.encodeToString("{}".getBytes(StandardCharsets.UTF_8)) + "."
                + urlEnc.encodeToString("{\"sub\":\"u\"}".getBytes(StandardCharsets.UTF_8)) + ".sig";
        String badB64Jwt = "hdr.%%%.sig-longer-than-twenty";
        assertNull(SecretsStore.parseJwtMetadata(noExpJwt, now));
        assertNull(SecretsStore.parseJwtMetadata(badB64Jwt, now));
        String expiredJwt = encodeJwt(now - 900, now - 60);
        Files.createDirectories(repo.resolve(".shaft-dashboard"));
        Files.writeString(repo.resolve(".shaft-dashboard/bad-session.json"), "{corrupt", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve(".shaft-dashboard/expired-session.json"),
                "{\"token\":\"" + expiredJwt + "\",\"label\":\"plain\"}", StandardCharsets.UTF_8);
        List<Map<String, Object>> allTokens = store.discoverSessionTokens();
        assertEquals(2, allTokens.size());
        assertTrue(allTokens.stream().anyMatch(m -> Boolean.TRUE.equals(m.get("expired"))));

        // Preserves existing keys/comments in secrets.properties & blocks symlink targets
        Files.writeString(secretsFile, "# header\nEXISTING_KEY=keep\nBROWSERSTACK_USERNAME=old\n", StandardCharsets.UTF_8);
        store.updateSecrets(Map.of("BROWSERSTACK_USERNAME", "updated-user"));
        assertEquals("keep", store.resolveSecret("EXISTING_KEY"));
        assertEquals("updated-user", store.resolveSecret("BROWSERSTACK_USERNAME"));

        // 0600 session JSON write under testDataFiles/, placeholder detection, and negative remainingMinutes
        Path dataDir = Files.createDirectories(repo.resolve("src/test/resources/testDataFiles"));
        Files.writeString(dataDir.resolve("login-placeholder.json"),
                "{\"properties\":{\"token\":\"YOUR_PASTE_TOKEN_HERE\"}}", StandardCharsets.UTF_8);
        Map<String, Object> sessRes = store.updateSecrets(Map.of(
                "sessionFile", "src/test/resources/testDataFiles/login.json",
                "sessionToken", jwt));
        assertEquals(true, sessRes.get("saved"));
        assertEquals("src/test/resources/testDataFiles/login.json", sessRes.get("sessionFile"));

        List<Map<String, Object>> afterSession = store.discoverSessionTokens();
        assertTrue(afterSession.stream().anyMatch(m -> String.valueOf(m.get("file")).contains("login.json")
                && Boolean.FALSE.equals(m.get("expired"))));
        assertTrue(afterSession.stream().anyMatch(m -> String.valueOf(m.get("file")).contains("login-placeholder.json")
                && Boolean.TRUE.equals(m.get("expired"))));
        SecretsStore.JwtMetadata expMeta = SecretsStore.parseJwtMetadata(expiredJwt, now);
        assertNotNull(expMeta);
        assertTrue(expMeta.expired());
        assertTrue(expMeta.remainingMinutes() < 0L);
    }

    @Test
    void mergesYamlConfiguredKeysAndSessionFilesWithoutExposingRawSecrets(@TempDir Path repo) throws Exception {
        long now = Instant.now().getEpochSecond();
        String activeJwt = encodeJwt(now - 30, now + 3600);

        Path customDir = Files.createDirectories(repo.resolve("custom/auth"));
        Files.writeString(customDir.resolve("portal.json"),
                "{\"sessionId\":\"" + activeJwt + "\"}", StandardCharsets.UTF_8);

        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                secrets:
                  keys:
                    - key: CUSTOM_API_TOKEN
                      category: integrations
                      label: Custom API Token
                    - key: MAIL_PASS
                      category: smtp
                      label: Mail Password
                  sessionFiles:
                    - path: custom/auth/portal.json
                      label: Portal Session
                      field: sessionId
                    - path: custom/auth/not-yet-created.json
                      label: Pending Admin Session
                      field: adminToken
                """, StandardCharsets.UTF_8);

        SecretsStore store = new SecretsStore(repo);
        store.updateSecrets(Map.of("CUSTOM_API_TOKEN", "raw-super-secret-value-42"));

        Set<String> discoveredKeys = store.discoverSecretKeys();
        assertTrue(discoveredKeys.contains("CUSTOM_API_TOKEN"));
        assertTrue(discoveredKeys.contains("MAIL_PASS"));

        Map<String, Object> status = store.getMaskedStatus();
        String json = DashboardJson.stringify(status);
        assertFalse(json.contains("raw-super-secret-value-42"));
        assertFalse(json.contains(activeJwt));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> keys = (List<Map<String, Object>>) status.get("keys");
        Map<String, Object> apiRow = keys.stream()
                .filter(k -> "CUSTOM_API_TOKEN".equals(k.get("key")))
                .findFirst()
                .orElseThrow();
        assertEquals(true, apiRow.get("configured"));
        assertEquals("integrations", apiRow.get("category"));
        assertEquals("Custom API Token", apiRow.get("label"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sessions = (List<Map<String, Object>>) status.get("sessionTokens");
        Map<String, Object> portalRow = sessions.stream()
                .filter(s -> "custom/auth/portal.json".equals(s.get("file")))
                .findFirst()
                .orElseThrow();
        assertEquals("sessionId", portalRow.get("key"));
        assertEquals("Portal Session", portalRow.get("label"));
        assertEquals(true, portalRow.get("exists"));
        assertEquals(true, portalRow.get("configured"));
        assertEquals(false, portalRow.get("expired"));

        Map<String, Object> pendingRow = sessions.stream()
                .filter(s -> "custom/auth/not-yet-created.json".equals(s.get("file")))
                .findFirst()
                .orElseThrow();
        assertEquals("adminToken", pendingRow.get("key"));
        assertEquals("adminToken", pendingRow.get("field"));
        assertEquals("Portal Session", portalRow.get("label"));
        assertEquals("sessionId", portalRow.get("field"));
        assertEquals("Pending Admin Session", pendingRow.get("label"));
        assertEquals(false, pendingRow.get("exists"));
        assertEquals(false, pendingRow.get("configured"));
        assertEquals(true, pendingRow.get("expired"));

        // Internal .shaft-dashboard/*.json state cannot be overwritten via sessionFile unless explicitly configured
        assertThrows(SecurityException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", ".shaft-dashboard/schedules.json",
                "sessionToken", "injected-token")));
        // Absolute path and symlinked ancestor directory are rejected
        assertThrows(SecurityException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "/tmp/outside-session.json",
                "sessionToken", "injected-token")));
        Path outsideDir = Files.createTempDirectory("shaft-sec-outside-");
        try {
            Path symDir = repo.resolve("sym-auth");
            try {
                Files.createSymbolicLink(symDir, outsideDir);
                assertThrows(SecurityException.class, () -> store.updateSecrets(Map.of(
                        "sessionFile", "sym-auth/escaped.json",
                        "sessionToken", "injected-token")));
            } catch (UnsupportedOperationException | SecurityException ignored) {
                // Symlink creation restricted on some filesystems.
            }
        } finally {
            Files.deleteIfExists(outsideDir);
        }
    }

    private static String encodeJwt(long iat, long exp) {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String hdr = enc.encodeToString("{\"alg\":\"HS256\"}".getBytes(StandardCharsets.UTF_8));
        String pay = enc.encodeToString(("{\"iat\":" + iat + ",\"exp\":" + exp + "}").getBytes(StandardCharsets.UTF_8));
        return hdr + "." + pay + ".sig";
    }

    @Test
    void coversSessionJsonUpdatesClearingValidationAndSecretsMergeEdges(@TempDir Path repo, @TempDir Path outside)
            throws Exception {
        SecretsStore store = new SecretsStore(repo);

        // Empty update rejected; nested "properties" wrapper accepted; containsAnySecretValue / redact / resolveSecret edges
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of()));
        Map<String, Object> nestedSaved = store.updateSecrets(
                Map.of("properties", Map.of("NESTED_SECRET", "val\\with-slash-999")));
        assertEquals(true, nestedSaved.get("saved"));
        assertFalse(store.containsAnySecretValue(null));
        assertFalse(store.containsAnySecretValue(""));
        assertFalse(store.containsAnySecretValue("benign text"));
        assertTrue(store.containsAnySecretValue("leaked val\\with-slash-999 here"));
        assertEquals("", store.redact(null));
        assertEquals("", store.redact(""));
        assertNull(store.resolveSecret(""));
        assertNull(store.resolveSecret("   "));

        // mergePropertyLines with !comment, no-separator line, and colon separator
        Path secretsFile = repo.resolve("src/main/resources/properties/secrets.properties");
        Files.writeString(secretsFile,
                "!bang comment\nNO_SEPARATOR_LINE\nCOLON_KEY:old\nKEEP_KEY=v1\n",
                StandardCharsets.UTF_8);
        store.updateSecrets(Map.of("COLON_KEY", "new\\val", "KEEP_KEY", ""));
        assertEquals("new\\val", store.resolveSecret("COLON_KEY"));
        assertNull(store.resolveSecret("KEEP_KEY"));

        // Session JSON validation guards: invalid field, control chars in token, bad path syntax, non-.json
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "sessions/a.json", "field", "bad field!", "sessionToken", "tok")));
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "sessions/a.json", "field", "bad\nfield", "sessionToken", "tok")));
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "sessions/a.json", "sessionToken", "tok\nline2")));
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "sessions/a.json", "sessionToken", "tok\rline2")));
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "sessions/a.json", "sessionToken", "tok\0null")));
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "../escape.json", "sessionToken", "tok")));
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "sessions\\a.json", "sessionToken", "tok")));
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "sessions/a\nb.json", "sessionToken", "tok")));
        assertThrows(IllegalArgumentException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", "sessions/a.txt", "sessionToken", "tok")));

        // Create session JSON via sessionId, update existing via token, then clear via blank sessionToken
        store.updateSecrets(Map.of(
                "sessionFile", "sessions/auth.json", "field", "sid", "sessionId", "initial-sid-1"));
        Map<String, Object> first = DashboardJson.parseObject(
                Files.readString(repo.resolve("sessions/auth.json"), StandardCharsets.UTF_8));
        assertEquals("initial-sid-1", first.get("sid"));

        store.updateSecrets(Map.of(
                "sessionFile", "sessions/auth.json", "field", "sid", "token", "updated-sid-2"));
        Map<String, Object> second = DashboardJson.parseObject(
                Files.readString(repo.resolve("sessions/auth.json"), StandardCharsets.UTF_8));
        assertEquals("updated-sid-2", second.get("sid"));

        store.updateSecrets(Map.of(
                "sessionFile", "sessions/auth.json", "field", "sid", "sessionToken", "   "));
        Map<String, Object> cleared = DashboardJson.parseObject(
                Files.readString(repo.resolve("sessions/auth.json"), StandardCharsets.UTF_8));
        assertFalse(cleared.containsKey("sid"));

        // Explicitly configured .shaft-dashboard/session.json allowed while unconfigured schedules.json rejected
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                secrets:
                  sessionFiles:
                    - path: .shaft-dashboard/session.json
                      label: Internal Configured Session
                      field: sessionId
                """, StandardCharsets.UTF_8);
        Map<String, Object> allowedInternal = store.updateSecrets(Map.of(
                "sessionFile", ".shaft-dashboard/session.json",
                "field", "sessionId",
                "sessionToken", "explicitly-allowed-tok"));
        assertEquals(true, allowedInternal.get("saved"));
        assertThrows(SecurityException.class, () -> store.updateSecrets(Map.of(
                "sessionFile", ".shaft-dashboard/schedules.json",
                "sessionToken", "blocked-tok")));

        // Symlinked sessionFile and symlinked secrets.properties rejected
        Path extFile = outside.resolve("ext.json");
        Files.writeString(extFile, "{}", StandardCharsets.UTF_8);
        try {
            Path symSession = repo.resolve("sessions/sym.json");
            Files.createSymbolicLink(symSession, extFile);
            assertThrows(SecurityException.class, () -> store.updateSecrets(Map.of(
                    "sessionFile", "sessions/sym.json", "sessionToken", "tok")));

            Files.delete(secretsFile);
            Files.createSymbolicLink(secretsFile, extFile);
            assertThrows(SecurityException.class, () -> store.updateSecrets(Map.of("NEW_KEY", "v")));
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Symlink creation restricted on some filesystems.
        }
    }

    @Test
    void coversConfiguredSessionDotPathsMalformedJsonSymlinksAndEnvFallback(@TempDir Path repo, @TempDir Path outside)
            throws Exception {
        long now = Instant.now().getEpochSecond();
        String activeJwt = encodeJwt(now - 30, now + 1800);

        Path sessDir = Files.createDirectories(repo.resolve("sessions"));
        Files.writeString(sessDir.resolve("nested.json"),
                "{\"auth\":{\"session\":{\"tok\":\"" + activeJwt + "\"}}}", StandardCharsets.UTF_8);
        Files.writeString(sessDir.resolve("props.json"),
                "{\"properties\":{\"propTok\":\"opaque-configured-token\"}}", StandardCharsets.UTF_8);
        Files.writeString(sessDir.resolve("nonmap.json"),
                "{\"auth\":\"not-a-map\"}", StandardCharsets.UTF_8);
        Files.writeString(sessDir.resolve("missing-seg.json"),
                "{\"auth\":{}}", StandardCharsets.UTF_8);
        Files.writeString(sessDir.resolve("empty.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(sessDir.resolve("num.json"), "{\"token\":12345}", StandardCharsets.UTF_8);
        Files.writeString(sessDir.resolve("corrupt.json"), "{corrupt-json", StandardCharsets.UTF_8);

        Path extFile = outside.resolve("ext-sess.json");
        Files.writeString(extFile, "{\"token\":\"" + activeJwt + "\"}", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(sessDir.resolve("sym-file.json"), extFile);
            Files.createSymbolicLink(repo.resolve("sym-dir"), outside);
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Symlink creation restricted on some filesystems.
        }

        // Find a safe environment variable name present in the current process for env-source branch coverage
        String envKey = System.getenv().entrySet().stream()
                .filter(e -> e.getKey().matches("[A-Za-z0-9_.-]+") && e.getValue() != null && !e.getValue().isBlank()
                        && !e.getValue().toUpperCase(java.util.Locale.ROOT).startsWith("YOUR_")
                        && !e.getValue().toUpperCase(java.util.Locale.ROOT).contains("PASTE"))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse("HOME");

        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                secrets:
                  keys:
                    - key: %s
                      category: runtime
                      label: Runtime Env Key
                  sessionFiles:
                    - path: sessions/nested.json
                      label: Nested Dot Path
                      field: auth.session.tok
                    - path: sessions/props.json
                      label: Nested Properties
                      field: propTok
                    - path: sessions/nonmap.json
                      label: NonMap Intermediate
                      field: auth.session.tok
                    - path: sessions/missing-seg.json
                      label: Missing Segment
                      field: auth.missing.tok
                    - path: sessions/empty.json
                      label: Empty Json
                      field: missingField
                    - path: sessions/num.json
                      label: Numeric Field
                      field: token
                    - path: sessions/corrupt.json
                      label: Corrupt Json
                      field: token
                    - path: sessions/sym-file.json
                      label: Symlink File
                      field: token
                    - path: sym-dir/ext-sess.json
                      label: Symlink Dir
                      field: token
                """.formatted(envKey), StandardCharsets.UTF_8);

        // Auto-discovered file with non-string fields, plain strings, and nested properties JWT
        Path dataDir = Files.createDirectories(repo.resolve("src/test/resources/testDataFiles"));
        Files.writeString(dataDir.resolve("login-mixed.json"),
                "{\"count\":42,\"note\":\"plain\",\"token\":\"short\",\"properties\":{\"jwt\":\"" + activeJwt + "\"}}",
                StandardCharsets.UTF_8);

        SecretsStore store = new SecretsStore(repo);
        Map<String, Object> status = store.getMaskedStatus();

        String envVal = System.getenv(envKey);
        if (envVal != null && !envVal.isBlank()) {
            assertNotNull(store.resolveSecret(envKey));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> keyRows = (List<Map<String, Object>>) status.get("keys");
            Map<String, Object> envRow = keyRows.stream()
                    .filter(k -> envKey.equals(k.get("key")))
                    .findFirst()
                    .orElseThrow();
            assertEquals("env", envRow.get("source"));
            assertEquals(true, envRow.get("configured"));
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sessions = (List<Map<String, Object>>) status.get("sessionTokens");
        assertEquals(true, findSession(sessions, "sessions/nested.json").get("configured"));
        assertEquals(false, findSession(sessions, "sessions/nested.json").get("expired"));
        assertEquals(true, findSession(sessions, "sessions/props.json").get("configured"));
        assertEquals(false, findSession(sessions, "sessions/props.json").get("hasExpClaim"));
        assertEquals(false, findSession(sessions, "sessions/props.json").get("expired"));
        assertEquals(false, findSession(sessions, "sessions/nonmap.json").get("configured"));
        assertEquals(false, findSession(sessions, "sessions/missing-seg.json").get("configured"));
        assertEquals(false, findSession(sessions, "sessions/empty.json").get("configured"));
        assertEquals(false, findSession(sessions, "sessions/num.json").get("configured"));
        assertEquals(false, findSession(sessions, "sessions/corrupt.json").get("configured"));
        assertTrue(sessions.stream().noneMatch(s -> "sessions/sym-file.json".equals(s.get("file"))));
        assertTrue(sessions.stream().noneMatch(s -> "sym-dir/ext-sess.json".equals(s.get("file"))));
        assertTrue(sessions.stream().anyMatch(s -> String.valueOf(s.get("file")).contains("login-mixed.json")
                && "jwt".equals(s.get("field"))));

        // looksLikeJwt / parseJwtMetadata edge cases
        assertNull(SecretsStore.parseJwtMetadata("one.dot", now));
        assertNull(SecretsStore.parseJwtMetadata("a.b.c", now));
        assertNull(SecretsStore.parseJwtMetadata(".b.cdefghijklmnopqrstuv", now));
        assertNull(SecretsStore.parseJwtMetadata("abc..defghijklmnopqrstuv", now));
    }

    private static Map<String, Object> findSession(List<Map<String, Object>> sessions, String file) {
        return sessions.stream()
                .filter(s -> file.equals(s.get("file")))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void updateSessionJsonViaSymlinkedRepoRootReturnsCleanRelativePath(@TempDir Path base) throws Exception {
        Path realRepo = Files.createDirectories(base.resolve("private/repo"));
        Path linkRepo = base.resolve("var-repo-link");
        try {
            Files.createSymbolicLink(linkRepo, realRepo);
        } catch (UnsupportedOperationException | SecurityException ignored) {
            return;
        }
        SecretsStore store = new SecretsStore(linkRepo);
        Map<String, Object> res = store.updateSecrets(Map.of(
                "sessionFile", "src/test/resources/testDataFiles/login.json",
                "sessionToken", "symlink-session-token"));
        assertEquals("src/test/resources/testDataFiles/login.json", res.get("sessionFile"));
    }

    @Test
    void redactsGenericCredentialPatternsAndSessionFileTokensWithoutFalsePositives(@TempDir Path repo)
            throws Exception {
        long now = Instant.now().getEpochSecond();
        String sessionToken = "fixture-" + "session-" + "value-99";
        String sessionJwt = encodeJwt(now - 30, now + 1800);
        String synTok = "fixture_" + "tok_" + "12345";
        String synBearer = "fixture_" + "bearer_" + "998877";
        String synBasic = Base64.getEncoder().encodeToString("demo:pass".getBytes(StandardCharsets.UTF_8));
        String synApiKey = "fixture_" + "xkey_" + "5544";
        String synAccessKey = "fixture_" + "akey_" + "77";
        String synSessId = "fixture_" + "sid_" + "44";
        String synPassphrase = "demo " + "phrase " + "alpha";
        String synCliPass = "fixture_" + "clipass_" + "11";
        String synCliKey = "fixture_" + "clikey_" + "22";
        String synUrlPass = "fixture_" + "urlpass_" + "33";
        String synHyphenKey = "fixture_" + "hkey_" + "45";
        String synQuotedCliPass = "demo quoted pass 56";
        String synSingleQuoted = "fixture_" + "sqtok_" + "67";
        String synEscapedJson = "fixture_" + "esctok_" + "78";
        String synCamelKey = "fixture_" + "camel_" + "89";
        String synCookieVal = "fixture_" + "cookie_" + "90";
        Files.writeString(repo.resolve("auth-session.json"),
                "{\"sessionToken\":\"" + sessionToken + "\",\"jwt\":\"" + sessionJwt + "\"}",
                StandardCharsets.UTF_8);

        SecretsStore store = new SecretsStore(repo);
        String logLine = String.join("\n",
                "2027-01-02 Appium started --session-override token=" + synTok,
                "Authorization: Bearer " + synBearer,
                "Proxy-Authorization: Basic " + synBasic,
                "X-Api-Key: " + synApiKey,
                "Cookie: pref=light; sid=" + synCookieVal + "; csrf=abc",
                "{\"accessKey\": \"" + synAccessKey + "\", \"sessionId\": \"" + synSessId
                        + "\", \"passphrase\": \"" + synPassphrase + "\"}",
                "{'access_token': '" + synSingleQuoted + "'}",
                "{\\\"token\\\":\\\"" + synEscapedJson + "\\\"}",
                "browserstackAccessKey=" + synCamelKey + " --api-key=" + synHyphenKey,
                "cmd --password " + synCliPass + " --api-key " + synCliKey + " --password \"" + synQuotedCliPass + "\"",
                "url=https://qauser:" + synUrlPass + "@hub-cloud.browserstack.com/wd/hub",
                "leaked raw session: " + sessionToken,
                "leaked raw jwt: " + sessionJwt,
                "Basic authentication failed on login",
                "safe metadata: tokenExpired=false hasDarkLogo=false keyCode=66",
                "ci template: BROWSERSTACK_ACCESS_KEY=${{ secrets.BROWSERSTACK_ACCESS_KEY }}");

        String redacted = store.redact(logLine);
        assertFalse(redacted.contains(synTok), redacted);
        assertFalse(redacted.contains(synBearer), redacted);
        assertFalse(redacted.contains(synBasic), redacted);
        assertFalse(redacted.contains(synApiKey), redacted);
        assertFalse(redacted.contains(synCookieVal), redacted);
        assertFalse(redacted.contains(synAccessKey), redacted);
        assertFalse(redacted.contains(synSessId), redacted);
        assertFalse(redacted.contains(synPassphrase), redacted);
        assertFalse(redacted.contains(synSingleQuoted), redacted);
        assertFalse(redacted.contains(synEscapedJson), redacted);
        assertFalse(redacted.contains(synCamelKey), redacted);
        assertFalse(redacted.contains(synHyphenKey), redacted);
        assertFalse(redacted.contains(synCliPass), redacted);
        assertFalse(redacted.contains(synCliKey), redacted);
        assertFalse(redacted.contains(synQuotedCliPass), redacted);
        assertFalse(redacted.contains(synUrlPass), redacted);
        assertFalse(redacted.contains(sessionToken), redacted);
        assertFalse(redacted.contains(sessionJwt), redacted);

        // Preserve non-secret diagnostic context, English prose, and CI placeholder expressions
        assertTrue(redacted.contains("--session-override token=***"), redacted);
        assertTrue(redacted.contains("https://qauser:***@hub-cloud.browserstack.com/wd/hub"), redacted);
        assertTrue(redacted.contains("Basic authentication failed on login"), redacted);
        assertTrue(redacted.contains("tokenExpired=false"), redacted);
        assertTrue(redacted.contains("hasDarkLogo=false"), redacted);
        assertTrue(redacted.contains("keyCode=66"), redacted);
        assertTrue(redacted.contains("${{ secrets.BROWSERSTACK_ACCESS_KEY }}"), redacted);

        // Cache invalidates immediately when updateSecrets writes a new literal
        String updatedVal = "fixture_" + "cacheinv_" + "999";
        store.updateSecrets(Map.of("LIVE_SECRET", updatedVal));
        assertFalse(store.redact("line with " + updatedVal).contains(updatedVal));

        // YAML configured sessionFiles + nested properties + single-quoted CLI flags + safe values + dotted/dashD keys
        Path customDir = Files.createDirectories(repo.resolve("custom"));
        String configuredSessVal = "fixture_" + "yaml_sess_" + "555";
        String nestedPropSessVal = "fixture_" + "nested_prop_" + "666";
        Files.writeString(customDir.resolve("cfg-session.json"),
                "{\"customTok\":\"" + configuredSessVal + "\"}", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("login-nested.json"),
                "{\"properties\":{\"token\":\"" + nestedPropSessVal + "\"}}", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("login-bad.json"), "{not-json", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                secrets:
                  sessionFiles:
                    - path: custom/cfg-session.json
                      field: customTok
                    - path: ../escape.json
                      field: token
                """, StandardCharsets.UTF_8);
        String sqCliVal = "fixture_" + "sqcli_" + "77";
        String dashDVal = "fixture_" + "dashd_" + "88";
        String dotVal = "fixture_" + "dot_" + "99";
        SecretsStore freshStore = new SecretsStore(repo);
        String extraLine = String.join("\n",
                "cfg=" + configuredSessVal + " nested=" + nestedPropSessVal,
                "cmd --token '" + sqCliVal + "' --password *** --token ${ENV_TOK}",
                "-Dmobile.token=" + dashDVal + " auth.secret=" + dotVal,
                "{\"token\": \"***\", \"password\": \"${PW}\", \"safe\": \"ok\"}");
        String extraRedacted = freshStore.redact(extraLine);
        assertFalse(extraRedacted.contains(configuredSessVal), extraRedacted);
        assertFalse(extraRedacted.contains(nestedPropSessVal), extraRedacted);
        assertFalse(extraRedacted.contains(sqCliVal), extraRedacted);
        assertFalse(extraRedacted.contains(dashDVal), extraRedacted);
        assertFalse(extraRedacted.contains(dotVal), extraRedacted);
        assertTrue(extraRedacted.contains("--token '***'"), extraRedacted);
        assertTrue(extraRedacted.contains("--token ${ENV_TOK}"), extraRedacted);
        assertTrue(extraRedacted.contains("\"password\": \"${PW}\""), extraRedacted);
        // Second call hits 5s cache with identical secrets.properties mtime
        assertEquals(extraRedacted, freshStore.redact(extraLine));
    }
}
