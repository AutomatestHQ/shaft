package com.shaft.validation.security;

import com.sun.net.httpserver.HttpServer;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Unit tests for SHAFT PoC-verified DAST E2E probes and SARIF 2.1.0 redaction (#8611 / #8613).
 */
public class BolaRoleMatrixProbeTest {

    @Test
    public void bolaHeadersCanaryProbesAndSarifRedactionWorkOnLoopback() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        try {
            server.createContext("/api/orders/vuln", ex -> {
                byte[] body = "{\"owner\":\"alice\",\"ssn\":\"CANARY-ALICE-99\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Set-Cookie", "sid=secret123; Path=/");
                ex.getResponseHeaders().add("Access-Control-Allow-Origin", "https://canary-origin.invalid");
                ex.getResponseHeaders().add("Access-Control-Allow-Credentials", "true");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            server.createContext("/api/orders/safe", ex -> {
                String auth = ex.getRequestHeaders().getFirst("Authorization");
                int code = "Bearer owner-tok".equals(auth) ? 200 : 403;
                byte[] body = (code == 200 ? "CANARY-ALICE-99" : "forbidden").getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("X-Content-Type-Options", "nosniff");
                ex.getResponseHeaders().add("X-Frame-Options", "DENY");
                ex.getResponseHeaders().add("Content-Security-Policy", "default-src 'self'");
                ex.getResponseHeaders().add("Set-Cookie", "sid=ok; HttpOnly; Secure; SameSite=Strict");
                ex.sendResponseHeaders(code, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            server.createContext("/search", ex -> {
                String query = ex.getRequestURI().getRawQuery();
                String decoded = java.net.URLDecoder.decode(query == null ? "" : query, StandardCharsets.UTF_8);
                byte[] body = ("<html><body>" + decoded + "</body></html>").getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "text/html");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            server.createContext("/redirect", ex -> {
                ex.getResponseHeaders().add("Location", "https://canary-redirect.invalid/path");
                ex.sendResponseHeaders(302, -1);
                ex.close();
            });
            server.start();

            int port = server.getAddress().getPort();
            HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

            // 1. Fail-closed host allowlist enforcement
            Assert.assertThrows(SecurityException.class, () -> BolaRoleMatrixProbe.verifyCrossTenantReadBlocked(
                    client, URI.create("https://external.example.com/api/1"), Set.of(), "a", "b", "canary"));
            Assert.assertThrows(SecurityException.class, () -> DastTargetGuard.assertAllowedTarget(
                    URI.create("http://0127.0.0.1/api"), Set.of()));
            Assert.assertThrows(SecurityException.class, () -> DastTargetGuard.assertAllowedTarget(
                    URI.create("file:///etc/passwd"), Set.of()));
            Assert.assertThrows(SecurityException.class, () -> DastTargetGuard.assertAllowedTarget(
                    URI.create("http://127.0.0.1:0/api"), Set.of()));
            Assert.assertThrows(SecurityException.class, () -> DastTargetGuard.assertAllowedTarget(
                    URI.create("http://999.0.0.1/api"), Set.of()));
            Assert.assertThrows(SecurityException.class, () -> DastTargetGuard.assertAllowedTarget(
                    URI.create("http://1.2.3/api"), Set.of()));
            Assert.assertThrows(SecurityException.class, () -> DastTargetGuard.assertAllowedTarget(
                    URI.create("http://user:pass@127.0.0.1/api"), Set.of()));
            Assert.assertThrows(SecurityException.class, () -> DastTargetGuard.assertAllowedTarget(
                    URI.create("http://9999.0.0.1/api"), Set.of()));
            Assert.assertThrows(SecurityException.class, () -> DastTargetGuard.assertSafeClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()));
            Assert.assertThrows(SecurityException.class, () -> DastTargetGuard.assertSafeClient(null));
            Assert.assertFalse(SecurityHeadersAndCookieProbe.cookieAttributesSecure("a=httponly_samesite=lax", false));
            Assert.assertFalse(SecurityHeadersAndCookieProbe.cookieAttributesSecure("a=1; HttpOnly; SameSite=Lax", true));
            Assert.assertFalse(SecurityHeadersAndCookieProbe.cookieAttributesSecure("a=1; HttpOnly; SameSite=None", false));
            Assert.assertTrue(SecurityHeadersAndCookieProbe.cookieAttributesSecure("a=1; HttpOnly; Secure; SameSite=None", true));
            Assert.assertEquals(
                    ReflectedCanarySinkProbe.appendQueryParam(URI.create("http://127.0.0.1/p#frag"), "q", "1").toString(),
                    "http://127.0.0.1/p?q=1#frag");
            Assert.assertFalse(Sarif210Exporter.redactSecrets("{\"token\": \"my-secret\"}").contains("my-secret"));
            PocReceipt badBaseline = BolaRoleMatrixProbe.verifyCrossTenantReadBlocked(
                    client, URI.create("http://127.0.0.1:" + port + "/api/orders/safe"),
                    Set.of(), "wrong-owner", "challenger-tok", "CANARY-ALICE-99");
            Assert.assertFalse(badBaseline.confirmedVulnerable());
            Assert.assertTrue(badBaseline.redactedEvidence().contains("owner_baseline_not_2xx"));
            DastTargetGuard.assertAllowedTarget(URI.create("https://staging.example.test/api"), Set.of("staging.example.test"));
            System.setProperty(DastTargetGuard.ALLOWED_HOSTS_PROPERTY, "prop.example.test");
            try {
                DastTargetGuard.assertAllowedTarget(URI.create("https://prop.example.test/api"), null);
            } finally {
                System.clearProperty(DastTargetGuard.ALLOWED_HOSTS_PROPERTY);
            }

            // 2. BOLA vulnerable vs properly protected endpoints
            PocReceipt vulnBola = BolaRoleMatrixProbe.verifyCrossTenantReadBlocked(
                    client, URI.create("http://127.0.0.1:" + port + "/api/orders/vuln"),
                    Set.of(), "owner-tok", "challenger-tok", "CANARY-ALICE-99");
            Assert.assertTrue(vulnBola.confirmedVulnerable());
            Assert.assertEquals(vulnBola.cweId(), "CWE-639");
            Assert.assertFalse(vulnBola.redactedEvidence().contains("owner-tok"));

            PocReceipt safeBola = BolaRoleMatrixProbe.verifyCrossTenantReadBlocked(
                    client, URI.create("http://127.0.0.1:" + port + "/api/orders/safe"),
                    Set.of(), "owner-tok", "challenger-tok", "CANARY-ALICE-99");
            Assert.assertFalse(safeBola.confirmedVulnerable());
            Assert.assertEquals(safeBola.challengerStatus(), 403);

            // 3. Headers, cookies, and CORS reflection
            List<PocReceipt> vulnHdrs = SecurityHeadersAndCookieProbe.inspect(
                    client, URI.create("http://127.0.0.1:" + port + "/api/orders/vuln"), Set.of());
            Assert.assertEquals(vulnHdrs.stream().filter(PocReceipt::confirmedVulnerable).count(), 3L);

            List<PocReceipt> safeHdrs = SecurityHeadersAndCookieProbe.inspect(
                    client, URI.create("http://127.0.0.1:" + port + "/api/orders/safe"), Set.of());
            Assert.assertEquals(safeHdrs.stream().filter(PocReceipt::confirmedVulnerable).count(), 0L);

            // 4. Reflected canary XSS & open redirect
            PocReceipt xss = ReflectedCanarySinkProbe.verifyReflectedCanaryEscaped(
                    client, URI.create("http://127.0.0.1:" + port + "/search"), Set.of(), "q");
            Assert.assertTrue(xss.confirmedVulnerable());

            PocReceipt redir = ReflectedCanarySinkProbe.verifyOpenRedirectBlocked(
                    client, URI.create("http://127.0.0.1:" + port + "/redirect"), Set.of(), "next");
            Assert.assertTrue(redir.confirmedVulnerable());

            // 5. SARIF 2.1.0 export with mandatory [vault] redaction
            PocReceipt leakyMsg = new PocReceipt("R1", "CWE-200", "GET", "/x", 200, 200, true,
                    "Authorization: Bearer topsecret123 password=hunter2");
            Path sarifOut = Files.createTempDirectory("shaft-sarif-").resolve("security-findings.sarif");
            try {
                Sarif210Exporter.writeSarif(List.of(vulnBola, safeBola, leakyMsg), sarifOut);
                String sarif = Files.readString(sarifOut, StandardCharsets.UTF_8);
                Assert.assertTrue(sarif.contains("\"version\": \"2.1.0\""));
                Assert.assertTrue(Sarif210Exporter.toSarifJson(List.of(vulnBola)).contains("SHAFT-DAST-BOLA-001"));
                Assert.assertTrue(sarif.contains("[vault]"));
                Assert.assertFalse(sarif.contains("topsecret123"));
                Assert.assertFalse(sarif.contains("hunter2"));
                Assert.assertEquals(Sarif210Exporter.redactSecrets("token=abc123"), "token=[vault]");
            } finally {
                Files.deleteIfExists(sarifOut);
                Files.deleteIfExists(sarifOut.getParent());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void validatesCookieSameSiteParsingAndSarifEscapedSecrets() {
        Assert.assertFalse(SecurityHeadersAndCookieProbe.cookieAttributesSecure(
                "a=1; HttpOnly; SameSite=\"None\"; Secure", true));
        Assert.assertFalse(SecurityHeadersAndCookieProbe.cookieAttributesSecure(
                "a=1; HttpOnly; SameSite=Bogus", false));
        Assert.assertFalse(SecurityHeadersAndCookieProbe.cookieAttributesSecure(
                "a=1; HttpOnly; SameSite = None", false));
        Assert.assertTrue(SecurityHeadersAndCookieProbe.cookieAttributesSecure(
                "a=1; HttpOnly; SameSite = Lax", false));
        Assert.assertTrue(SecurityHeadersAndCookieProbe.cookieAttributesSecure(
                "a=1; HttpOnly; Secure; SameSite = None", true));

        String escapedDouble = Sarif210Exporter.redactSecrets("\\\"token\\\":\\\"a\\\\\\\"b\\\"");
        Assert.assertFalse(escapedDouble.contains("a\\\\\\\"b"), escapedDouble);
        Assert.assertTrue(escapedDouble.contains("[vault]"), escapedDouble);

        String escapedSingle = Sarif210Exporter.redactSecrets("'secret':'x\\'y'");
        Assert.assertFalse(escapedSingle.contains("x\\'y"), escapedSingle);
        Assert.assertTrue(escapedSingle.contains("[vault]"), escapedSingle);

        PocReceipt ctrlReceipt = new PocReceipt("R2", "CWE-200", "GET", "/ctrl", 200, 200, true,
                "col1\tcol2\u0007bell");
        String json = Sarif210Exporter.toSarifJson(List.of(ctrlReceipt));
        Assert.assertTrue(json.contains("col1\\tcol2\\u0007bell"), json);
    }

    @Test
    public void coversDastGuardRedactionAndSafeProbeBranches() throws Exception {
        Assert.assertEquals(Sarif210Exporter.redactSecrets(null), "");
        Assert.assertEquals(Sarif210Exporter.redactSecrets(""), "");
        Assert.assertEquals(Sarif210Exporter.redactSecrets("clean text"), "clean text");
        Assert.assertEquals(Sarif210Exporter.redactSecrets("token=}"), "token=}");
        Assert.assertEquals(Sarif210Exporter.redactSecrets("token="), "token=");
        Assert.assertFalse(Sarif210Exporter.redactSecrets("\"token\":\"a\\\"b\"").contains("a\\\"b"));
        Assert.assertFalse(Sarif210Exporter.redactSecrets("\"token\":\"unterminated").contains("unterminated"));
        Assert.assertFalse(Sarif210Exporter.redactSecrets("\\\"token\\\":\\\"a\\\\\\\\\\\"").contains("a\\\\"));
        Assert.assertFalse(Sarif210Exporter.redactSecrets("\\\"token\\\":\\\"unterminated").contains("unterminated"));
        Assert.assertFalse(Sarif210Exporter.redactSecrets("password=val1, token=val2; secret='s1'").contains("val2"));
        Assert.assertTrue(Sarif210Exporter.toSarifJson(null).contains("\"results\": []"));
        Assert.assertTrue(Sarif210Exporter.toSarifJson(List.of()).contains("\"results\": []"));
        PocReceipt escaped = new PocReceipt("R3", "CWE-200", "GET", "/a\\b\"c\nd\re", 200, 200, true, "m\\n\"\r\n");
        String sarifEscaped = Sarif210Exporter.toSarifJson(List.of(escaped));
        Assert.assertTrue(sarifEscaped.contains("\\r\\n"));

        Path tmpDir = Files.createTempDirectory("shaft-sarif-edge-");
        try {
            Path nestedOut = tmpDir.resolve("nested/sub/out.sarif");
            Sarif210Exporter.writeSarif(List.of(escaped), nestedOut);
            Assert.assertTrue(Files.isRegularFile(nestedOut));
            try {
                Path symFile = Files.createSymbolicLink(tmpDir.resolve("link.sarif"), nestedOut);
                Assert.assertThrows(java.io.IOException.class, () -> Sarif210Exporter.writeSarif(List.of(), symFile));
                Path symDir = Files.createSymbolicLink(tmpDir.resolve("link-dir"), nestedOut.getParent());
                Assert.assertThrows(java.io.IOException.class,
                        () -> Sarif210Exporter.writeSarif(List.of(), symDir.resolve("x.sarif")));
            } catch (UnsupportedOperationException ignored) {
                // Skip symlink checks on filesystems without symlink support
            }
        } finally {
            try (var walk = Files.walk(tmpDir)) {
                for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }

        Assert.assertThrows(SecurityException.class,
                () -> DastTargetGuard.assertAllowedTarget(URI.create("http:///no-host"), Set.of()));
        Assert.assertThrows(SecurityException.class,
                () -> DastTargetGuard.assertAllowedTarget(URI.create("http://127..0.1/a"), Set.of()));
        Set<String> withBlank = new java.util.LinkedHashSet<>();
        withBlank.add("   ");
        withBlank.add("ok.example.test");
        DastTargetGuard.assertAllowedTarget(URI.create("https://ok.example.test/p"), withBlank);

        HttpServer server = HttpServer.create(new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        try {
            server.createContext("/safe-json", ex -> {
                byte[] body = "{\"q\":\"shaftCanary9x7\\\"<>\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            server.createContext("/safe-redir", ex -> {
                ex.getResponseHeaders().add("Location", "/home");
                ex.sendResponseHeaders(302, -1);
                ex.close();
            });
            server.createContext("/same-status-no-canary", ex -> {
                String auth = ex.getRequestHeaders().getFirst("Authorization");
                byte[] body = ("Bearer owner".equals(auth) ? "CANARY-1" : "other-data").getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            server.start();

            int port = server.getAddress().getPort();
            HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
            Assert.assertFalse(ReflectedCanarySinkProbe.verifyReflectedCanaryEscaped(
                    client, URI.create("http://127.0.0.1:" + port + "/safe-json?existing=1"), Set.of(), null)
                    .confirmedVulnerable());
            Assert.assertFalse(ReflectedCanarySinkProbe.verifyOpenRedirectBlocked(
                    client, URI.create("http://127.0.0.1:" + port + "/safe-redir"), Set.of(), "next")
                    .confirmedVulnerable());
            Assert.assertFalse(BolaRoleMatrixProbe.verifyCrossTenantReadBlocked(
                    client, URI.create("http://127.0.0.1:" + port + "/same-status-no-canary"),
                    Set.of(), "owner", "", "CANARY-1").confirmedVulnerable());
            Assert.assertFalse(SecurityHeadersAndCookieProbe.cookieAttributesSecure("a=1; HttpOnly; SameSite", false));
        } finally {
            server.stop(0);
        }
    }
}
