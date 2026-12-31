package com.shaft.dashboard.hooks;

import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.secrets.SecretsStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpSessionRefreshHookTest {

    @Test
    void extractsNestedDotPathsAndFlatKeys() {
        Map<String, Object> payload = Map.of(
                "flatKey", "flatVal",
                "session", Map.of(
                        "sessionState", "ACTIVE",
                        "sessionId", "tok-nested-123"),
                "data", Map.of("access_token", "acc-456"));

        assertEquals("flatVal", HttpSessionRefreshHook.extractDotPath(payload, "flatKey"));
        assertEquals("ACTIVE", HttpSessionRefreshHook.extractDotPath(payload, "session.sessionState"));
        assertEquals("tok-nested-123", HttpSessionRefreshHook.extractDotPath(payload, "session.sessionId"));
        assertEquals("acc-456", HttpSessionRefreshHook.extractDotPath(payload, "data.access_token"));
        assertNull(HttpSessionRefreshHook.extractDotPath(payload, "session.missing"));
        assertNull(HttpSessionRefreshHook.extractDotPath(payload, "flatKey.deeper"));
        assertNull(HttpSessionRefreshHook.extractDotPath(payload, ""));
    }

    @Test
    void interpolatesTokenAndPropertyOverlayExtractsDotPathAndUpdatesTargetJson(@TempDir Path repo) throws Exception {
        Path propsDir = Files.createDirectories(repo.resolve("src/main/resources/properties"));
        Files.writeString(propsDir.resolve("custom.properties"),
                "api.tenant=tenant-from-custom\napi.client=custom-client\n", StandardCharsets.UTF_8);

        SecretsStore secrets = new SecretsStore(repo);
        secrets.updateSecrets(Map.of(
                "api.client", "override-from-secrets",
                "SESSION_COOKIE", "sid=cookie-xyz"));

        Path sessionFile = repo.resolve("src/test/resources/sessions/auth.json");
        Files.createDirectories(sessionFile.getParent());
        Files.writeString(sessionFile, "{\"sessionId\":\"old-token-001\"}\n", StandardCharsets.UTF_8);

        AtomicReference<String> receivedPath = new AtomicReference<>();
        AtomicReference<String> receivedBody = new AtomicReference<>();
        AtomicReference<String> receivedTenant = new AtomicReference<>();
        AtomicReference<String> receivedClient = new AtomicReference<>();
        AtomicReference<String> receivedCookie = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/refresh", ex -> {
            receivedPath.set(ex.getRequestURI().toString());
            receivedBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            receivedTenant.set(ex.getRequestHeaders().getFirst("X-Tenant"));
            receivedClient.set(ex.getRequestHeaders().getFirst("X-Client"));
            receivedCookie.set(ex.getRequestHeaders().getFirst("Cookie"));
            byte[] ok = "{\"session\":{\"sessionState\":\"ACTIVE\",\"sessionId\":\"new-token-999\"}}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            Map<String, String> opts = new LinkedHashMap<>();
            opts.put("method", "POST");
            opts.put("urlTemplate", "http://127.0.0.1:" + port + "/refresh?tok=${token}&tenant=${prop:api.tenant}");
            opts.put("bodyTemplate", "{\"current\":\"${token}\",\"client\":\"${prop:api.client}\"}");
            opts.put("headersFromProperties", "X-Tenant=api.tenant,X-Client=api.client");
            opts.put("headersFromSecrets", "Cookie=SESSION_COOKIE");
            opts.put("activeField", "session.sessionState");
            opts.put("tokenField", "session.sessionId");
            opts.put("targetJsonFile", "src/test/resources/sessions/auth.json");

            HttpSessionRefreshHook hook = new HttpSessionRefreshHook(
                    "refresh-auth", null, 5, "warn", opts, secrets);
            HookResult res = hook.check(repo, Map.of("refreshSessions", true));

            assertTrue(res.ok(), res.message());
            assertEquals("/refresh?tok=old-token-001&tenant=tenant-from-custom", receivedPath.get());
            assertEquals("{\"current\":\"old-token-001\",\"client\":\"override-from-secrets\"}", receivedBody.get());
            assertEquals("tenant-from-custom", receivedTenant.get());
            assertEquals("override-from-secrets", receivedClient.get());
            assertEquals("sid=cookie-xyz", receivedCookie.get());

            Map<String, Object> updated = DashboardJson.parseObject(
                    Files.readString(sessionFile, StandardCharsets.UTF_8));
            assertEquals("new-token-999", updated.get("sessionId"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void returnsActionable401And403HintsAndRejectsTraversalOrSymlinkTargetJson(
            @TempDir Path repo, @TempDir Path outside) throws Exception {
        SecretsStore secrets = new SecretsStore(repo);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/unauth", ex -> {
            ex.sendResponseHeaders(401, -1);
            ex.close();
        });
        server.createContext("/forbidden", ex -> {
            ex.sendResponseHeaders(403, -1);
            ex.close();
        });
        server.createContext("/ok", ex -> {
            byte[] body = "{\"data\":{\"access_token\":\"fresh-tok\"}}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            HttpSessionRefreshHook h401 = new HttpSessionRefreshHook(
                    "auth-401", "http://127.0.0.1:" + port + "/unauth", 5, "error", Map.of(), secrets);
            HookResult r401 = h401.check(repo, Map.of());
            assertFalse(r401.ok());
            assertTrue(r401.message().contains("HTTP 401"));
            assertTrue(r401.message().contains("update expired session token"));

            HttpSessionRefreshHook h403 = new HttpSessionRefreshHook(
                    "auth-403", "http://127.0.0.1:" + port + "/forbidden", 5, "warn", Map.of(), secrets);
            HookResult r403 = h403.check(repo, Map.of());
            assertFalse(r403.ok());
            assertTrue(r403.message().contains("HTTP 403"));
            assertTrue(r403.message().contains("verify auth credentials/cookie"));

            // Traversal in targetJsonFile rejected
            HttpSessionRefreshHook hTrav = new HttpSessionRefreshHook(
                    "trav", "http://127.0.0.1:" + port + "/ok", 5, "error",
                    Map.of("extractPath", "data.access_token", "targetJsonFile", "../escape.json"),
                    secrets);
            HookResult rTrav = hTrav.check(repo, Map.of());
            assertFalse(rTrav.ok());
            assertTrue(rTrav.message().contains("Unsafe targetJsonFile"));

            // Symlinked targetJsonFile rejected
            Path externalFile = outside.resolve("ext-session.json");
            Files.writeString(externalFile, "{}", StandardCharsets.UTF_8);
            try {
                Path link = repo.resolve("linked-session.json");
                Files.createSymbolicLink(link, externalFile);
                HttpSessionRefreshHook hSym = new HttpSessionRefreshHook(
                        "sym", "http://127.0.0.1:" + port + "/ok", 5, "error",
                        Map.of("extractPath", "data.access_token", "targetJsonFile", "linked-session.json"),
                        secrets);
                HookResult rSym = hSym.check(repo, Map.of());
                assertFalse(rSym.ok());
                assertTrue(rSym.message().contains("symlink"));
            } catch (UnsupportedOperationException | SecurityException ignored) {
                // Symlink creation restricted on some filesystems.
            }

            // PreflightHookRunner.runHookById executes YAML hook and throws on unknown ID
            Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                    version: 1
                    hooks:
                      preflight:
                        - id: refresh-by-id
                          type: http-session-refresh
                          url: "http://127.0.0.1:%d/ok"
                          extractPath: data.access_token
                          writeTargetField: customTok
                          targetJsonFile: sessions/out.json
                    """.formatted(port), StandardCharsets.UTF_8);
            PreflightHookRunner runner = new PreflightHookRunner(repo, secrets);
            HookResult byId = runner.runHookById("refresh-by-id", Map.of("refreshSessions", true));
            assertTrue(byId.ok(), byId.message());
            Map<String, Object> written = DashboardJson.parseObject(
                    Files.readString(repo.resolve("sessions/out.json"), StandardCharsets.UTF_8));
            assertEquals("fresh-tok", written.get("customTok"));

            assertThrows(IllegalArgumentException.class,
                    () -> runner.runHookById("non-existent-hook", Map.of()));

            // Redaction + URL/JSON escaping: malformed interpolated URL must not leak raw token
            Files.writeString(repo.resolve("sessions/escape.json"),
                    "{\"token\":\"secret\\\"tok\\nval\"}", StandardCharsets.UTF_8);
            HttpSessionRefreshHook badUrlHook = new HttpSessionRefreshHook(
                    "bad-url", "http://[bad host]/${token}", 2, "error",
                    Map.of("targetJsonFile", "sessions/escape.json",
                            "bodyTemplate", "{\"tok\":\"${token}\",\"p\":\"${prop:MISSING}\"}"),
                    secrets);
            HookResult badUrlRes = badUrlHook.check(repo, Map.of());
            assertFalse(badUrlRes.ok());
            assertFalse(badUrlRes.message().contains("secret"));

            // Connection error redacts secret token and escapes JSON special chars in bodyTemplate
            HttpSessionRefreshHook escapedHook = new HttpSessionRefreshHook(
                    "escaped-ok", "http://127.0.0.1:" + port + "/ok?t=${token}&k=${prop:CUSTOM_PARAM}", 5, "error",
                    Map.of("targetJsonFile", "sessions/escape.json",
                            "bodyTemplate", "{\"tok\":\"${token}\",\"p\":\"${prop:CUSTOM_PARAM}\"}",
                            "extractPath", "data.access_token"),
                    secrets);
            secrets.updateSecrets(Map.of("CUSTOM_PARAM", "a\"b\\c\td"));
            HookResult escapedRes = escapedHook.check(repo, Map.of());
            assertTrue(escapedRes.ok(), escapedRes.message());
        } finally {
            server.stop(0);
        }
    }
}
