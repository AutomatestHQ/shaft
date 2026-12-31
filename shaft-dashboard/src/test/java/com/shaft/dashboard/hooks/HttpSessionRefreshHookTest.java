package com.shaft.dashboard.hooks;

import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.secrets.SecretsStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;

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

    @Test
    @SuppressWarnings("NullAway")
    void coversUrlValidationSkipGetMethodHeaderMappingAndPropertyOverlays(@TempDir Path repo, @TempDir Path outside)
            throws Exception {
        SecretsStore secrets = new SecretsStore(repo);
        assertNull(HttpSessionRefreshHook.extractDotPath(null, "a"));
        assertNull(HttpSessionRefreshHook.extractDotPath(Map.of("a", "b"), null));

        // refreshSessions=false skips cleanly
        HttpSessionRefreshHook skipHook = new HttpSessionRefreshHook(
                "skip-id", "https://example.com/refresh", 5, "warn", Map.of(), secrets);
        assertEquals("skip-id", skipHook.id());
        HookResult skipped = skipHook.check(repo, Map.of("refreshSessions", false));
        assertTrue(skipped.ok());
        assertTrue(skipped.message().contains("skipped"));

        // Blank/null URL, control chars in URL, non-HTTP scheme
        assertFalse(new HttpSessionRefreshHook("u1", null, 5, "error", Map.of(), secrets)
                .check(repo, Map.of()).ok());
        assertFalse(new HttpSessionRefreshHook("u2", "   ", 5, "error", Map.of("urlProperty", "MISSING_URL"), secrets)
                .check(repo, Map.of()).ok());
        assertFalse(new HttpSessionRefreshHook("u3", "http://127.0.0.1/a\nb", 5, "error", Map.of(), secrets)
                .check(repo, Map.of()).ok());
        assertFalse(new HttpSessionRefreshHook("u4", "http://127.0.0.1/a\rb", 5, "error", Map.of(), secrets)
                .check(repo, Map.of()).ok());
        assertFalse(new HttpSessionRefreshHook("u5", "http://127.0.0.1/a\0b", 5, "error", Map.of(), secrets)
                .check(repo, Map.of()).ok());
        HookResult ftpRes = new HttpSessionRefreshHook("u6", "ftp://example.com/refresh", 5, "error", Map.of(), secrets)
                .check(repo, Map.of());
        assertFalse(ftpRes.ok());
        assertTrue(ftpRes.message().contains("non-HTTP"));

        // Test resources custom.properties overlay + placeholder filtering + symlinked main custom.properties skipped
        Path testPropsDir = Files.createDirectories(repo.resolve("src/test/resources/properties"));
        Files.writeString(testPropsDir.resolve("custom.properties"),
                "refresh.endpoint=https://auth.example.com/session\n"
                        + "base.url=https://api.example.com\n"
                        + "mid.url=http://inner.local/p\n"
                        + "hdr.key=hdr-val-1\n"
                        + "hdr.ctrl=bad\\nval\n"
                        + "placeholder.key=YOUR_KEY_HERE\n"
                        + "paste.key=PASTE_TOKEN_HERE\n",
                StandardCharsets.UTF_8);

        Path mainPropsDir = Files.createDirectories(repo.resolve("src/main/resources/properties"));
        Path extProps = outside.resolve("ext.properties");
        Files.writeString(extProps, "hdr.key=escaped-symlink-val\n", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(mainPropsDir.resolve("custom.properties"), extProps);
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Symlink creation restricted on some filesystems.
        }

        AtomicReference<HttpRequest> lastReq = new AtomicReference<>();
        StubHttpClient stub = new StubHttpClient(req -> {
            lastReq.set(req);
            return new StubResponse(200, "{\"active\":true,\"token\":\"tok-get\"}");
        });

        // GET method + urlProperty + header mapping edge cases
        Map<String, String> getOpts = new LinkedHashMap<>();
        getOpts.put("method", "GET");
        getOpts.put("urlProperty", "refresh.endpoint");
        getOpts.put("activeField", "active");
        getOpts.put("headersFromProperties",
                ",noEquals,=emptyName,X-Empty=,X-Bad\nName=hdr.key,X-Null=MISSING_PROP,"
                        + "X-Placeholder=placeholder.key,X-Paste=paste.key,X-Ctrl=hdr.ctrl,"
                        + "X-Bearer=Bearer ${token},X-Prop=pre-${prop:hdr.key}");
        secrets.updateSecrets(Map.of("token", "tok-from-store"));
        HttpSessionRefreshHook getHook = new HttpSessionRefreshHook(
                "get-hook", null, 5, "warn", getOpts, secrets, stub);
        HookResult getRes = getHook.check(repo, Map.of());
        assertTrue(getRes.ok(), getRes.message());
        HttpRequest getReq = Objects.requireNonNull(lastReq.get());
        assertEquals("GET", getReq.method());
        assertEquals("https://auth.example.com/session", getReq.uri().toString());
        assertEquals("Bearer tok-from-store", getReq.headers().firstValue("X-Bearer").orElse(""));
        assertEquals("pre-hdr-val-1", getReq.headers().firstValue("X-Prop").orElse(""));
        assertTrue(getReq.headers().firstValue("X-Ctrl").isEmpty());
        assertTrue(getReq.headers().firstValue("X-Placeholder").isEmpty());

        // urlTemplate with ${prop:base.url} at start (full URL prefix), embedded ${prop:mid.url}, and missing prop
        HttpSessionRefreshHook prefixHook = new HttpSessionRefreshHook(
                "prefix-hook", null, 5, "warn",
                Map.of("urlTemplate", "${prop:base.url}/v1?mid=${prop:mid.url}&miss=${prop:MISSING}"),
                secrets, stub);
        HookResult prefixRes = prefixHook.check(repo, Map.of());
        assertTrue(prefixRes.ok(), prefixRes.message());
        assertTrue(Objects.requireNonNull(lastReq.get()).uri().toString()
                .startsWith("https://api.example.com/v1?mid=http%3A%2F%2F"));

        // Direct interpolate helper coverage
        assertEquals("", getHook.interpolate(repo, null, "t"));
        assertEquals("", getHook.interpolate(repo, "", "t"));
        assertEquals("Bearer t", getHook.interpolate(repo, "Bearer ${token}", "t"));
        assertEquals("hdr-val-1--t", getHook.interpolate(repo, "${prop:hdr.key}-${prop:MISSING}-${token}", "t"));
    }

    @Test
    void coversJsonEscapingRetryRedactionActiveStateAndTargetValidation(@TempDir Path repo, @TempDir Path outside)
            throws Exception {
        SecretsStore secrets = new SecretsStore(repo);
        secrets.updateSecrets(Map.of("API_SECRET", "super-secret-9999", "token", "fallback-store-tok"));

        // Special characters in token cover every escapeJsonValue switch arm: ", \, \b, \f, \n, \r, \t, \u0001
        Path specialJson = Files.createDirectories(repo.resolve("sessions")).resolve("special.json");
        Files.writeString(specialJson,
                "{\"token\":\"a\\\"b\\\\c\\bd\\fe\\nf\\rg\\th\\u0001i\"}", StandardCharsets.UTF_8);

        AtomicReference<String> seenMethod = new AtomicReference<>();
        StubHttpClient okStub = new StubHttpClient(req -> {
            seenMethod.set(req.method());
            return new StubResponse(200, "{\"state\":\"ACTIVE\",\"a\":{\"tok\":\"\"}}");
        });
        HttpSessionRefreshHook escapeHook = new HttpSessionRefreshHook(
                "esc-hook", "https://api.example.com/refresh", 5, "warn",
                Map.of("targetJsonFile", "sessions/special.json",
                        "bodyTemplate", "{\"t\":\"${token}\",\"m\":\"${prop:MISSING}\"}",
                        "activeField", "state",
                        "extractPath", "   ",
                        "tokenField", "a."),
                secrets, okStub);
        HookResult escRes = escapeHook.check(repo, Map.of());
        assertTrue(escRes.ok(), escRes.message());
        assertEquals("POST", seenMethod.get());

        // Empty bodyTemplate + inactive session state
        StubHttpClient inactiveStub = new StubHttpClient(req ->
                new StubResponse(200, "{\"state\":\"EXPIRED\",\"token\":\"new-tok\"}"));
        HttpSessionRefreshHook inactiveHook = new HttpSessionRefreshHook(
                "inactive-hook", "https://api.example.com/refresh", 5, "error",
                Map.of("bodyTemplate", "", "activeField", "state"), secrets, inactiveStub);
        HookResult inactiveRes = inactiveHook.check(repo, Map.of());
        assertFalse(inactiveRes.ok());
        assertTrue(inactiveRes.message().contains("inactive"));

        // Corrupt targetJsonFile + placeholder targetJsonFile fall back to secretsStore
        Files.writeString(repo.resolve("sessions/corrupt.json"), "{not-valid", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("sessions/placeholder.json"),
                "{\"token\":\"YOUR_TOKEN_HERE\"}", StandardCharsets.UTF_8);
        HttpSessionRefreshHook fallbackHook = new HttpSessionRefreshHook(
                "fallback-hook", "https://api.example.com/refresh", 5, "warn",
                Map.of("targetJsonFile", "sessions/corrupt.json"), secrets, okStub);
        assertTrue(fallbackHook.check(repo, Map.of()).ok());
        HttpSessionRefreshHook phHook = new HttpSessionRefreshHook(
                "ph-hook", "https://api.example.com/refresh", 5, "warn",
                Map.of("targetJsonFile", "sessions/placeholder.json"), secrets, okStub);
        assertTrue(phHook.check(repo, Map.of()).ok());

        // IOException retry + sanitizeErrorMessage redacting secret & currentToken
        Files.writeString(repo.resolve("sessions/cur.json"),
                "{\"token\":\"cur-token-7777\"}", StandardCharsets.UTF_8);
        AtomicInteger attempts = new AtomicInteger();
        StubHttpClient errStub = new StubHttpClient(req -> {
            attempts.incrementAndGet();
            throw new IOException("failed with super-secret-9999 and cur-token-7777");
        });
        HookResult errRes = new HttpSessionRefreshHook(
                "err-hook", "https://api.example.com/refresh", 5, "error",
                Map.of("targetJsonFile", "sessions/cur.json"), secrets, errStub)
                .check(repo, Map.of());
        assertFalse(errRes.ok());
        assertEquals(3, attempts.get());
        assertFalse(errRes.message().contains("super-secret-9999"));
        assertFalse(errRes.message().contains("cur-token-7777"));
        assertTrue(errRes.message().contains("***"));

        // Null/blank exception messages & short currentToken (<4 chars)
        StubHttpClient nullMsgStub = new StubHttpClient(req -> {
            throw new IOException();
        });
        HookResult nullMsgRes = new HttpSessionRefreshHook(
                "null-msg", "https://api.example.com/refresh", 5, "error", Map.of(), secrets, nullMsgStub)
                .check(repo, Map.of());
        assertFalse(nullMsgRes.ok());
        assertTrue(nullMsgRes.message().contains("IOException"));

        StubHttpClient blankMsgStub = new StubHttpClient(req -> {
            throw new IOException("   ");
        });
        Files.writeString(repo.resolve("sessions/short.json"), "{\"token\":\"ab\"}", StandardCharsets.UTF_8);
        HookResult blankMsgRes = new HttpSessionRefreshHook(
                "blank-msg", "https://api.example.com/refresh", 5, "error",
                Map.of("targetJsonFile", "sessions/short.json"), secrets, blankMsgStub)
                .check(repo, Map.of());
        assertFalse(blankMsgRes.ok());
        assertTrue(blankMsgRes.message().contains("IOException"));

        StubHttpClient shortTokStub = new StubHttpClient(req -> {
            throw new IOException("connection refused ab");
        });
        HookResult shortTokRes = new HttpSessionRefreshHook(
                "short-tok", "https://api.example.com/refresh", 5, "error",
                Map.of("targetJsonFile", "sessions/short.json"), secrets, shortTokStub)
                .check(repo, Map.of());
        assertFalse(shortTokRes.ok());
        assertTrue(shortTokRes.message().contains("connection refused ab"));

        // InterruptedException handling
        StubHttpClient intStub = new StubHttpClient(req -> {
            throw new InterruptedException("stop");
        });
        HookResult intRes = new HttpSessionRefreshHook(
                "int-hook", "https://api.example.com/refresh", 5, "error", Map.of(), secrets, intStub)
                .check(repo, Map.of());
        assertFalse(intRes.ok());
        assertTrue(intRes.message().contains("interrupted"));
        assertTrue(Thread.interrupted());

        // HTTP 500 exhausts retries and returns status message
        StubHttpClient http500Stub = new StubHttpClient(req -> new StubResponse(500, "err"));
        HookResult r500 = new HttpSessionRefreshHook(
                "h500", "https://api.example.com/refresh", 5, "error", Map.of(), secrets, http500Stub)
                .check(repo, Map.of());
        assertFalse(r500.ok());
        assertTrue(r500.message().contains("HTTP 500"));

        // Target JSON validation: absolute path, backslash, control char, symlinked ancestor, nested dirs
        StubHttpClient tokStub = new StubHttpClient(req -> new StubResponse(200, "{\"token\":\"fresh-123\"}"));
        assertFalse(new HttpSessionRefreshHook("abs", "https://api.example.com/refresh", 5, "error",
                Map.of("targetJsonFile", "/tmp/evil.json"), secrets, tokStub).check(repo, Map.of()).ok());
        assertFalse(new HttpSessionRefreshHook("bs", "https://api.example.com/refresh", 5, "error",
                Map.of("targetJsonFile", "sessions\\evil.json"), secrets, tokStub).check(repo, Map.of()).ok());
        assertFalse(new HttpSessionRefreshHook("ctrl", "https://api.example.com/refresh", 5, "error",
                Map.of("targetJsonFile", "sessions/bad\n.json"), secrets, tokStub).check(repo, Map.of()).ok());

        try {
            Path symDir = repo.resolve("sym-sessions");
            Files.createSymbolicLink(symDir, outside);
            HookResult symAnc = new HttpSessionRefreshHook("sym-anc", "https://api.example.com/refresh", 5, "error",
                    Map.of("targetJsonFile", "sym-sessions/sub/out.json"), secrets, tokStub)
                    .check(repo, Map.of());
            assertFalse(symAnc.ok());
            assertTrue(symAnc.message().contains("symlink"));
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Symlink creation restricted on some filesystems.
        }

        HookResult nestedOk = new HttpSessionRefreshHook("nested", "https://api.example.com/refresh", 5, "error",
                Map.of("targetJsonFile", "sessions/nested/deep/out.json"), secrets, tokStub)
                .check(repo, Map.of());
        assertTrue(nestedOk.ok(), nestedOk.message());
        assertTrue(Files.isRegularFile(repo.resolve("sessions/nested/deep/out.json")));
    }

    @FunctionalInterface
    private interface StubSender {
        HttpResponse<String> send(HttpRequest req) throws IOException, InterruptedException;
    }

    private static final class StubHttpClient extends HttpClient {
        private final StubSender sender;

        private StubHttpClient(StubSender sender) {
            this.sender = sender;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler)
                throws IOException, InterruptedException {
            return (HttpResponse<T>) sender.send(request);
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler,
                HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.empty();
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLParameters sslParameters() {
            return new SSLParameters();
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }
    }

    private record StubResponse(int statusCode, String body) implements HttpResponse<String> {
        @Override
        public HttpRequest request() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<HttpResponse<String>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public HttpHeaders headers() {
            return HttpHeaders.of(Map.of(), (a, b) -> true);
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            return URI.create("https://api.example.com");
        }

        @Override
        public HttpClient.Version version() {
            return HttpClient.Version.HTTP_1_1;
        }
    }
}
