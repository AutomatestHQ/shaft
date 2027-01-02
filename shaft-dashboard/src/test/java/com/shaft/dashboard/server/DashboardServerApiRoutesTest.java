package com.shaft.dashboard.server;

import com.shaft.dashboard.internal.DashboardJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DashboardServerApiRoutesTest {

    @Test
    void exercisesPhase1AndPhase2GetAndPostApiRoutesEndToEnd(@TempDir Path repo) throws Exception {
        createFakeMavenWrapper(repo);
        Path allure = Files.createDirectories(repo.resolve("allure-results"));
        Files.writeString(allure.resolve("a-result.json"),
                "{\"uuid\":\"a\",\"name\":\"apiTest\",\"fullName\":\"com.example.Api.apiTest\",\"status\":\"passed\",\"start\":10,\"stop\":40}",
                StandardCharsets.UTF_8);
        Files.writeString(allure.resolve("shot.png"), "pngdata", StandardCharsets.UTF_8);
        Files.writeString(allure.resolve("trace.txt"), "trace line 1\n", StandardCharsets.UTF_8);

        Path arch = Files.createDirectories(repo.resolve("target/run-archive/20261214-010000-000-all-web/allure-results"));
        Files.writeString(arch.resolve("a-result.json"),
                "{\"uuid\":\"a\",\"name\":\"apiTest\",\"status\":\"failed\"}", StandardCharsets.UTF_8);

        DashboardServer server = new DashboardServer(repo);
        int port = server.start(0);
        String token = server.getSessionToken();
        HttpClient http = HttpClient.newHttpClient();
        try {
            for (String p : new String[]{"/theme.js", "/styles.css", "/api.js", "/hud.js", "/app.js", "/runner.js", "/results.js", "/pipelines.js"}) {
                assertEquals(200, get(http, port, p).statusCode(), p);
            }
            String dashboardCss = get(http, port, "/styles.css").body().toLowerCase(Locale.ROOT);
            assertDashboardCaliberV21Css(dashboardCss);
            String dashboardHtml = get(http, port, "/").body();
            assertTrue(dashboardHtml.contains("id=\"dashboard-theme-select\"") && dashboardHtml.contains("src=\"/theme.js\""));
            assertTrue(dashboardHtml.contains("id=\"btn-export-allure-zip\""));
            assertTrue(dashboardHtml.contains("id=\"brand-favicon\""));
            assertFalse(dashboardHtml.contains("xmlns=\"http://www.w3.org/2000/svg\""));
            String apiJs = get(http, port, "/api.js").body();
            assertTrue(apiJs.contains("runCaliberAsyncAction"));
            assertEquals(404, get(http, port, "/does-not-exist.js").statusCode());
            assertEquals(400, get(http, port, "/..%2Fsecret.txt").statusCode());
            assertEquals(404, get(http, port, "/api/results/allure-report").statusCode());

            // Core + Phase 1 & 2 GET routes
            assertEquals(200, get(http, port, "/api/health").statusCode());
            assertEquals(200, get(http, port, "/api/config").statusCode());
            assertEquals(404, get(http, port, "/api/brand/logo").statusCode());
            assertEquals(200, get(http, port, "/api/system?fast=1").statusCode());
            assertEquals(200, get(http, port, "/api/catalog").statusCode());
            assertEquals(200, get(http, port, "/api/setup/guide").statusCode());
            assertEquals(200, get(http, port, "/api/runner/resolve-target?platform=ios&target=browserstack").statusCode());
            assertEquals(200, get(http, port, "/api/cloud/apps?provider=browserstack&os=ios").statusCode());
            assertEquals(200, get(http, port, "/api/secrets").statusCode());
            assertEquals(200, get(http, port, "/api/runner/progress").statusCode());
            assertEquals(200, get(http, port, "/api/tasks").statusCode());
            assertEquals(404, get(http, port, "/api/tasks/missing").statusCode());

            // Secrets POST & masked GET never exposes raw value
            HttpResponse<String> secSave = post(http, port, token, "/api/secrets", "{\"MY_API_KEY\":\"secret-xyz-999\"}");
            assertEquals(200, secSave.statusCode());
            assertFalse(secSave.body().contains("secret-xyz-999"));
            assertFalse(get(http, port, "/api/secrets").body().contains("secret-xyz-999"));

            // Matrix preview & start + SSE end wait
            HttpResponse<String> matPrev = post(http, port, token, "/api/runner/matrix/preview",
                    "{\"browsers\":[\"chrome\",\"firefox\"],\"targets\":[\"local\"],\"testScope\":\"all\"}");
            assertEquals(200, matPrev.statusCode());
            assertTrue(matPrev.body().contains("\"legCount\":2"));

            HttpResponse<String> matStart = post(http, port, token, "/api/runner/matrix/start",
                    "{\"browsers\":[\"chrome\"],\"targets\":[\"local\"],\"testScope\":\"all\",\"autoAllure\":false}");
            assertEquals(200, matStart.statusCode());
            String matrixTaskId = String.valueOf(DashboardJson.parseObject(matStart.body()).get("taskId"));

            HttpResponse<InputStream> sseResp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/logs/stream?after=0")).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, sseResp.statusCode());
            try (BufferedReader sseReader = new BufferedReader(
                    new InputStreamReader(sseResp.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = sseReader.readLine()) != null) {
                    if (line.contains(matrixTaskId) && line.contains("\"end\"")) {
                        break;
                    }
                }
            }

            // Results, Diff, Export, Attachment, Allure build & open
            Files.writeString(allure.resolve("shot.png"), "pngdata", StandardCharsets.UTF_8);
            Files.writeString(allure.resolve("trace.txt"), "trace line 1\n", StandardCharsets.UTF_8);
            assertEquals(200, get(http, port, "/api/results?status=all&page=1&pageSize=10").statusCode());
            assertEquals(200, get(http, port, "/api/results/archives").statusCode());
            assertEquals(200, get(http, port, "/api/results/diff?base=20261214-010000-000-all-web&head=current").statusCode());
            assertEquals(400, get(http, port, "/api/results/diff?base=&head=current").statusCode());
            assertEquals(200, get(http, port, "/api/results/export?format=md").statusCode());
            assertEquals(200, get(http, port, "/api/results/export?format=csv").statusCode());
            assertEquals(400, get(http, port, "/api/results/export?format=xml").statusCode());
            assertEquals(200, get(http, port, "/api/results/attachment?file=shot.png").statusCode());
            assertEquals(200, get(http, port, "/api/results/attachment?file=trace.txt").statusCode());
            assertEquals(404, post(http, port, token, "/api/results/open-allure", "{}").statusCode());

            Path allureHtml = Files.createDirectories(repo.resolve("target/allure-report"));
            Files.writeString(allureHtml.resolve("index.html"), "<html>ok</html>", StandardCharsets.UTF_8);
            assertEquals(200, get(http, port, "/api/results/allure-report").statusCode());
            assertEquals(200, post(http, port, token, "/api/results/open-allure", "{}").statusCode());
            HttpResponse<String> buildRes = post(http, port, token, "/api/results/allure-build", "{}");
            assertEquals(200, buildRes.statusCode());
            assertEquals(200, get(http, port, "/api/tasks/" + DashboardJson.parseObject(buildRes.body()).get("taskId")).statusCode());
            assertEquals(200, post(http, port, token, "/api/results/archives/prune", "{\"keep\":10}").statusCode());

            // Batch & runner stop/rerun
            assertEquals(200, post(http, port, token, "/api/runner/batch/preview",
                    "{\"batchItems\":[\"com.example.Smoke\"]}").statusCode());
            assertEquals(200, post(http, port, token, "/api/runner/stop", "{\"taskId\":\"missing\"}").statusCode());
            assertEquals(400, post(http, port, token, "/api/runner/rerun-failed", "{}").statusCode());

            // Full Schedules lifecycle over HTTP
            String pipeBody = "{\"id\":\"api-pipe\",\"name\":\"API Pipe\",\"scheduleType\":\"cron\",\"cronExpression\":\"0 4 * * *\",\"runConfig\":{\"testScope\":\"all\"}}";
            assertEquals(200, post(http, port, token, "/api/schedules", pipeBody).statusCode());
            assertEquals(200, get(http, port, "/api/schedules").statusCode());
            assertEquals(200, get(http, port, "/api/schedules/export-os?id=api-pipe").statusCode());
            assertEquals(200, get(http, port, "/api/schedules/export-ci?id=api-pipe&provider=github").statusCode());
            assertEquals(200, get(http, port, "/api/schedules/export-ci?id=api-pipe&provider=azure").statusCode());
            assertEquals(200, get(http, port, "/api/schedules/export-ci?id=api-pipe&provider=gitlab").statusCode());
            assertEquals(200, get(http, port, "/api/schedules/export-ci?id=api-pipe&provider=jenkins").statusCode());
            assertEquals(400, get(http, port, "/api/schedules/export-ci?id=api-pipe&provider=unknown").statusCode());
            assertEquals(200, get(http, port, "/api/auth/status").statusCode());
            assertEquals(200, get(http, port, "/api/audit?limit=25").statusCode());
            String exportedBundle = get(http, port, "/api/schedules/export-bundle").body();
            assertEquals(200, post(http, port, token, "/api/schedules/import", exportedBundle).statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules/preview", pipeBody).statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules/toggle", "{\"id\":\"api-pipe\",\"enabled\":false}").statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules/clone", "{\"id\":\"api-pipe\"}").statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules/preflight", "{\"id\":\"api-pipe\"}").statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules/scheduler-state", "{\"paused\":true}").statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules/trigger", "{\"id\":\"api-pipe\"}").statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules/dequeue", "{\"id\":\"api-pipe\",\"clearAll\":true}").statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules/clear-history", "{\"id\":\"api-pipe\"}").statusCode());
            assertEquals(400, post(http, port, token, "/api/runner/rerun-failed", "{}").statusCode());
            Path schedReport = Files.createDirectories(repo.resolve("target/scheduled-reports"));
            Files.writeString(schedReport.resolve("api-pipe-latest.md"), "# Digest\nPASSED\n", StandardCharsets.UTF_8);
            assertEquals(200, get(http, port, "/api/schedules/digest?id=api-pipe").statusCode());
            assertEquals(200, get(http, port, "/api/schedules/digest?id=api-pipe&download=1").statusCode());
            assertEquals(200, post(http, port, token, "/api/schedules/delete", "{\"id\":\"api-pipe\"}").statusCode());

            // Method not allowed & fallback busy port & 400/404 checks
            assertEquals(400, post(http, port, token, "/api/setup/action", "{\"action\":\"evil\"}").statusCode());
            assertEquals(404, get(http, port, "/api/unknown").statusCode());
            assertEquals(404, post(http, port, token, "/api/unknown", "{}").statusCode());
            assertEquals(405, http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/health"))
                            .header("X-SHAFT-Token", token).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            DashboardServer fallback = new DashboardServer(repo);
            int fallbackPort = fallback.start(port);
            try {
                assertTrue(fallbackPort > 0 && fallbackPort != port);
            } finally {
                fallback.stop();
            }
            assertTrue(server.getBoundPort() > 0);

            // Static assets, Allure report HTML 404, and ApiRouteSupport query/param helpers
            assertEquals(200, get(http, port, "/").statusCode());
            assertEquals(200, get(http, port, "/app.js").statusCode());
            assertEquals(200, get(http, port, "/pipelines-editor.js").statusCode());
            assertEquals(200, get(http, port, "/styles.css").statusCode());
            assertEquals(404, get(http, port, "/favicon.ico").statusCode());
            assertEquals(404, get(http, port, "/does-not-exist.svg").statusCode());
            assertEquals(404, get(http, port, "/api/reports/allure/latest").statusCode());

            // Parity routes: GET /api/branches, recommendedTargets on /api/system, local-first /api/runner/resolve-target, UTF-8 BOM JSON
            assertEquals(200, get(http, port, "/api/branches?os=android").statusCode());
            HttpResponse<String> sysRes = get(http, port, "/api/system?fast=1");
            assertEquals(200, sysRes.statusCode());
            assertTrue(sysRes.body().contains("recommendedTargets"));
            HttpResponse<String> resolveRes = get(http, port, "/api/runner/resolve-target?platform=web&target=local");
            assertEquals(200, resolveRes.statusCode());
            assertTrue(resolveRes.body().contains("ready"));
            assertEquals("ok", DashboardJson
                    .parseObject("\uFEFF{\"status\":\"ok\"}").get("status"));
            assertTrue(ApiRouteSupport.parseQueryParams(null).isEmpty());
            assertTrue(ApiRouteSupport.parseQueryParams("&&k=").containsKey("k"));
            assertEquals(42, ApiRouteSupport.parseIntParam("not-int", 42));
            assertEquals(99L, ApiRouteSupport.parseLongParam("", 99L));
            assertEquals(77L, ApiRouteSupport.parseLongParam("bad", 77L));

            // Static handler security/method/path checks + openBrowser fail-closed non-http
            assertEquals(405, post(http, port, token, "/index.html", "{}").statusCode());
            assertEquals(400, get(http, port, "/..%2Fetc/passwd").statusCode());
            assertEquals(403, http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/index.html"))
                            .header("Origin", "https://evil.example").GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertFalse(server.openBrowser("ftp://127.0.0.1:" + port));

            // Branded DashboardServer serves /favicon.ico + .png brand logo & rejects invalid/oversized bodies
            Path brandRepo = Files.createDirectories(repo.resolve("brand-repo"));
            createFakeMavenWrapper(brandRepo);
            Path assetsDir = Files.createDirectories(brandRepo.resolve("assets"));
            Files.write(assetsDir.resolve("logo.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G'});
            Files.writeString(brandRepo.resolve("shaft-dashboard.yaml"),
                    "version: 1\nbrand:\n  logo: assets/logo.png\n", StandardCharsets.UTF_8);
            DashboardServer brandSrv = new DashboardServer(brandRepo);
            int brandPort = brandSrv.start(0);
            try {
                HttpResponse<byte[]> fav = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + brandPort + "/favicon.ico"))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, fav.statusCode());
                assertEquals("image/png", fav.headers().firstValue("Content-Type").orElse(""));
            } finally {
                brandSrv.stop();
            }
            assertEquals(400, post(http, port, token, "/api/schedules", "{not-json").statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void servesServicesStatusCatalogPresetsOverviewPanelsAndRunnerPreviewGeneratedXml(@TempDir Path repo)
            throws Exception {
        createFakeMavenWrapper(repo);
        Path suitesDir = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suitesDir.resolve("smoke.xml"), """
                <!DOCTYPE suite SYSTEM "https://testng.org/testng-1.0.dtd">
                <suite name="ApiSmoke">
                  <test name="WebFlow">
                    <parameter name="channel" value="web"/>
                    <classes><class name="com.example.WebFlowTest"/></classes>
                  </test>
                </suite>
                """, StandardCharsets.UTF_8);
        Path docsDir = Files.createDirectories(repo.resolve("docs"));
        Files.writeString(docsDir.resolve("matrix.md"),
                "| Suite | Owner |\n| --- | --- |\n| ApiSmoke | Core |\n", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                services:
                  - id: mock-api
                    label: Mock API
                    tcpPort: 59999
                presets:
                  - id: api-smoke
                    label: API Smoke
                    scope: suite
                    scopeId: src/test/resources/suites/smoke.xml
                    runType: immediate
                overview:
                  docs:
                    - id: suite-matrix
                      title: Suite Matrix
                      path: docs/matrix.md
                      type: markdown-table
                parameters:
                  - key: locale
                    label: Locale
                    type: text
                    default: en
                    injectAs: testParameter
                    propertyName: locale
                """, StandardCharsets.UTF_8);

        DashboardServer server = new DashboardServer(repo);
        int port = server.start(0);
        String token = server.getSessionToken();
        HttpClient http = HttpClient.newHttpClient();
        try {
            HttpResponse<String> svcRes = get(http, port, "/api/services/status");
            assertEquals(200, svcRes.statusCode());
            assertTrue(svcRes.body().contains("\"services\""));
            assertTrue(svcRes.body().contains("mock-api"));

            HttpResponse<String> catRes = get(http, port, "/api/catalog");
            assertEquals(200, catRes.statusCode());
            assertTrue(catRes.body().contains("\"presets\""));
            assertTrue(catRes.body().contains("api-smoke"));
            assertTrue(catRes.body().contains("\"overviewPanels\""));
            assertTrue(catRes.body().contains("Suite Matrix"));

            HttpResponse<String> prevRes = post(http, port, token, "/api/runner/preview",
                    "{\"testScope\":\"suite\",\"scopeId\":\"src/test/resources/suites/smoke.xml\",\"parameters\":{\"locale\":\"ar\"}}");
            assertEquals(200, prevRes.statusCode());
            var prevMap = DashboardJson.parseObject(prevRes.body());
            assertTrue(String.valueOf(prevMap.get("generatedXml")).contains("name=\\\"locale\\\"")
                    || String.valueOf(prevMap.get("generatedXml")).contains("name=\"locale\" value=\"ar\""));
            assertFalse(Files.exists(repo.resolve("target/shaft-dashboard/suites")));
        } finally {
            server.stop();
        }
    }

    @Test
    void servesAllureExportZipCustomThemeJsonDarkLogoAndFaviconOverHttp(@TempDir Path repo) throws Exception {
        createFakeMavenWrapper(repo);

        // 1. Empty workspace returns 404 JSON on /api/results/allure-export and 403 on path traversal
        DashboardServer emptySrv = new DashboardServer(repo);
        int emptyPort = emptySrv.start(0);
        HttpClient http = HttpClient.newHttpClient();
        try {
            HttpResponse<String> missingZip = get(http, emptyPort, "/api/results/allure-export");
            assertEquals(404, missingZip.statusCode());
            assertTrue(missingZip.body().contains("error"));

            HttpResponse<String> traversalZip = get(http, emptyPort, "/api/results/allure-export?archive=..%2F..%2Fetc");
            assertEquals(403, traversalZip.statusCode());
            assertTrue(traversalZip.body().contains("error"));

            assertEquals(404, get(http, emptyPort, "/api/brand/favicon").statusCode());
        } finally {
            emptySrv.stop();
        }

        // 2. Populate multi-file report, archive report, and custom theme JSON (light logo, dark logo, favicon)
        Path reportData = Files.createDirectories(repo.resolve("target/allure-report/data"));
        Files.writeString(repo.resolve("target/allure-report/index.html"), "<html>report</html>", StandardCharsets.UTF_8);
        Files.writeString(reportData.resolve("summary.json"), "{\"total\":3}", StandardCharsets.UTF_8);

        Path archReport = Files.createDirectories(repo.resolve("target/run-archive/20261219-nightly/allure-report"));
        Files.writeString(archReport.resolve("index.html"), "<html>nightly</html>", StandardCharsets.UTF_8);

        Path assets = Files.createDirectories(repo.resolve("assets"));
        byte[] lightPng = new byte[]{(byte) 0x89, 'P', 'N', 'G', 1};
        byte[] darkSvg = "<svg viewBox='0 0 16 16'><rect width='16' height='16'/></svg>".getBytes(StandardCharsets.UTF_8);
        byte[] favIco = new byte[]{0, 0, 1, 0, 1, 0};
        Files.write(assets.resolve("light.png"), lightPng);
        Files.write(assets.resolve("dark.svg"), darkSvg);
        Files.write(assets.resolve("site.ico"), favIco);

        Path themeJson = repo.resolve("theme.json");
        Files.writeString(themeJson, """
                {
                  "accentColor": "#15803D",
                  "accentHoverColor": "#166534",
                  "accentDarkColor": "#4ADE80",
                  "headerStartColor": "#14532D",
                  "headerEndColor": "#15803D",
                  "highlightColor": "#86EFAC",
                  "logo": "assets/light.png",
                  "darkLogo": "assets/dark.svg",
                  "favicon": "assets/site.ico",
                  "title": "Portal QA Dashboard",
                  "subtitle": "Release Engineering",
                  "direction": "rtl",
                  "defaultTheme": "dark"
                }
                """, StandardCharsets.UTF_8);

        // Fail-closed on bad theme JSON
        Path badTheme = repo.resolve("bad-theme.json");
        Files.writeString(badTheme, "{\"accentColor\":\"invalid\"}", StandardCharsets.UTF_8);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DashboardServer(repo, "127.0.0.1", "loopback", null, badTheme));

        DashboardServer srv = new DashboardServer(repo, "127.0.0.1", "loopback", null, themeJson);
        int port = srv.start(0);
        try {
            // /api/config exposes full sanitized brand map
            HttpResponse<String> cfgRes = get(http, port, "/api/config");
            assertEquals(200, cfgRes.statusCode());
            @SuppressWarnings("unchecked")
            var brandMap = (java.util.Map<String, Object>) DashboardJson.parseObject(cfgRes.body()).get("brand");
            assertEquals("#15803D", brandMap.get("accentColor"));
            assertEquals("#4ADE80", brandMap.get("accentDarkColor"));
            assertEquals("Portal QA Dashboard", brandMap.get("title"));
            assertEquals("Release Engineering", brandMap.get("subtitle"));
            assertEquals("rtl", brandMap.get("direction"));
            assertEquals("dark", brandMap.get("defaultTheme"));
            assertEquals(Boolean.TRUE, brandMap.get("hasLogo"));
            assertEquals(Boolean.TRUE, brandMap.get("hasDarkLogo"));
            assertEquals(Boolean.TRUE, brandMap.get("hasFavicon"));
            assertEquals("/api/brand/logo?mode=dark", brandMap.get("darkLogoUrl"));
            assertEquals("/api/brand/favicon", brandMap.get("faviconUrl"));

            // Light logo, dark logo (?mode=dark), /api/brand/favicon, and /favicon.ico
            HttpResponse<byte[]> lightLogo = getBytes(http, port, "/api/brand/logo");
            assertEquals(200, lightLogo.statusCode());
            assertEquals("image/png", lightLogo.headers().firstValue("Content-Type").orElse(""));
            org.junit.jupiter.api.Assertions.assertArrayEquals(lightPng, lightLogo.body());

            HttpResponse<byte[]> darkLogo = getBytes(http, port, "/api/brand/logo?mode=dark");
            assertEquals(200, darkLogo.statusCode());
            assertEquals("image/svg+xml", darkLogo.headers().firstValue("Content-Type").orElse(""));
            org.junit.jupiter.api.Assertions.assertArrayEquals(darkSvg, darkLogo.body());

            HttpResponse<byte[]> apiFav = getBytes(http, port, "/api/brand/favicon");
            assertEquals(200, apiFav.statusCode());
            assertEquals("image/x-icon", apiFav.headers().firstValue("Content-Type").orElse(""));
            org.junit.jupiter.api.Assertions.assertArrayEquals(favIco, apiFav.body());

            HttpResponse<byte[]> rootFav = getBytes(http, port, "/favicon.ico");
            assertEquals(200, rootFav.statusCode());
            assertEquals("image/x-icon", rootFav.headers().firstValue("Content-Type").orElse(""));
            org.junit.jupiter.api.Assertions.assertArrayEquals(favIco, rootFav.body());

            // Valid readable ZIP export for current workspace
            HttpResponse<byte[]> zipRes = getBytes(http, port, "/api/results/allure-export");
            assertEquals(200, zipRes.statusCode());
            assertEquals("application/zip", zipRes.headers().firstValue("Content-Type").orElse(""));
            assertTrue(zipRes.headers().firstValue("Content-Disposition").orElse("")
                    .contains("allure-report-current.zip"));
            java.util.List<String> entries = new java.util.ArrayList<>();
            try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(
                    new java.io.ByteArrayInputStream(zipRes.body()))) {
                java.util.zip.ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    entries.add(ze.getName());
                }
            }
            assertTrue(entries.contains("index.html"));
            assertTrue(entries.contains("data/summary.json"));

            // Valid readable ZIP export for specific archive folder
            HttpResponse<byte[]> archZipRes = getBytes(http, port, "/api/results/allure-export?archive=20261219-nightly");
            assertEquals(200, archZipRes.statusCode());
            assertTrue(archZipRes.headers().firstValue("Content-Disposition").orElse("")
                    .contains("allure-report-20261219-nightly.zip"));
        } finally {
            srv.stop();
        }

        assertTeamViewerAllureExport(http, repo);
        assertLightLogoFallback(http, repo, lightPng);
        assertFailClosedInvalidBrandProperties(repo);
        assertDefaultMissingBrandAssetsAndAllureGenerate(http, repo, themeJson);
    }

    private static void assertDefaultMissingBrandAssetsAndAllureGenerate(
            HttpClient http, Path repo, Path themeJson) throws Exception {
        Path emptyRepo = Files.createDirectories(repo.resolve("empty-sub-repo"));
        DashboardServer emptySrv = new DashboardServer(emptyRepo, "127.0.0.1", "loopback", (Path) null);
        int emptyPort = emptySrv.start(0);
        try {
            assertEquals(404, getBytes(http, emptyPort, "/api/brand/logo?mode=dark").statusCode());
            assertEquals(404, getBytes(http, emptyPort, "/api/brand/favicon").statusCode());
            assertEquals(404, getBytes(http, emptyPort, "/favicon.ico").statusCode());
            assertEquals(404, getBytes(http, emptyPort, "/api/results/allure-export").statusCode());
            assertEquals(403, getBytes(http, emptyPort, "/api/results/allure-export?archive=../bad").statusCode());
        } finally {
            emptySrv.stop();
        }

        // Exercise POST /api/results/allure-build with custom brand.title
        Path resDir = Files.createDirectories(repo.resolve("allure-results"));
        Files.writeString(resDir.resolve("g1-result.json"),
                "{\"uuid\":\"g1\",\"name\":\"genTest\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        DashboardServer genSrv = new DashboardServer(repo, "127.0.0.1", "loopback", null, themeJson);
        int genPort = genSrv.start(0);
        try {
            HttpResponse<String> genRes = post(http, genPort, genSrv.getSessionToken(), "/api/results/allure-build", "{}");
            assertEquals(200, genRes.statusCode());
            Object taskId = DashboardJson.parseObject(genRes.body()).get("taskId");
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (taskId != null && System.nanoTime() < deadline) {
                HttpResponse<String> st = get(http, genPort, "/api/tasks/" + taskId);
                if (st.body().contains("\"passed\"") || st.body().contains("\"failed\"")) {
                    break;
                }
                java.util.concurrent.locks.LockSupport.parkNanos(50_000_000L);
            }
        } finally {
            genSrv.stop();
        }
    }

    private static void assertTeamViewerAllureExport(HttpClient http, Path repo) throws Exception {
        AuthProvider viewerAuth = BearerTokenAuthProvider.fromConfig(java.util.Map.of(
                "tokens", java.util.List.of(java.util.Map.of(
                        "token", "viewer-tok-1", "actor", "qa-viewer", "role", "VIEWER"))));
        DashboardServer teamSrv = new DashboardServer(
                repo, "127.0.0.1", viewerAuth, new com.shaft.dashboard.config.WorkspaceRegistry());
        int teamPort = teamSrv.start(0);
        try {
            HttpResponse<byte[]> unauthZip = getBytes(http, teamPort, "/api/results/allure-export");
            assertEquals(401, unauthZip.statusCode());

            HttpResponse<byte[]> viewerZip = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + teamPort + "/api/results/allure-export"))
                            .header("Authorization", "Bearer viewer-tok-1").GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, viewerZip.statusCode());
            assertEquals("application/zip", viewerZip.headers().firstValue("Content-Type").orElse(""));
        } finally {
            teamSrv.stop();
        }
    }

    private static void assertLightLogoFallback(HttpClient http, Path repo, byte[] lightPng) throws Exception {
        Path fallbackTheme = repo.resolve("fallback-theme.json");
        Files.writeString(fallbackTheme, "{\"logo\":\"assets/light.png\"}", StandardCharsets.UTF_8);
        DashboardServer fbSrv = new DashboardServer(repo, "127.0.0.1", "loopback", null, fallbackTheme);
        int fbPort = fbSrv.start(0);
        try {
            HttpResponse<byte[]> darkFallback = getBytes(http, fbPort, "/api/brand/logo?mode=dark");
            assertEquals(200, darkFallback.statusCode());
            org.junit.jupiter.api.Assertions.assertArrayEquals(lightPng, darkFallback.body());

            HttpResponse<byte[]> favFallback = getBytes(http, fbPort, "/api/brand/favicon");
            assertEquals(200, favFallback.statusCode());
            org.junit.jupiter.api.Assertions.assertArrayEquals(lightPng, favFallback.body());
        } finally {
            fbSrv.stop();
        }
    }

    private static void assertFailClosedInvalidBrandProperties(Path repo) {
        withSystemProperty(com.shaft.dashboard.config.BrandPack.PROP_BRAND_ACCENT, "not-a-hex", () ->
                org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                        new DashboardServer(repo, "127.0.0.1", "loopback", (Path) null)));
        withSystemProperty(com.shaft.dashboard.config.BrandPack.PROP_BRAND_LOGO, "../../etc/passwd", () ->
                org.junit.jupiter.api.Assertions.assertThrows(SecurityException.class, () ->
                        new DashboardServer(repo, "127.0.0.1", "loopback", (Path) null)));
    }

    private static void withSystemProperty(String key, String value, Runnable action) {
        String prev = System.getProperty(key);
        try {
            System.setProperty(key, value);
            action.run();
        } finally {
            if (prev == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, prev);
            }
        }
    }

    private static HttpResponse<byte[]> getBytes(HttpClient http, int port, String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void assertDashboardCaliberV21Css(String dashboardCss) {
        assertTrue(dashboardCss.contains("#00335c"));
        assertTrue(dashboardCss.contains("#005596"));
        assertTrue(dashboardCss.contains("prefers-color-scheme: dark"));
        assertTrue(dashboardCss.contains(":root[data-theme=\"dark\"]"));
        String cssNoComments = dashboardCss.replaceAll("(?s)/\\*.*?\\*/", "");
        var lightRoot = java.util.regex.Pattern.compile("(?s)(?:^|\\n):root\\s*\\{([^}]*)\\}").matcher(cssNoComments);
        assertTrue(lightRoot.find());
        String lightTokens = lightRoot.group(1);
        for (String cssVar : new String[]{
                "--shaft-chrome-bg: #00335c",
                "--shaft-hud-border: #005596",
                "--shaft-interactive-border: var(--shaft-accent)",
                "--shaft-bg: #f8fafc",
                "--shaft-control-border: #64748b",
                "--shaft-focus-ring: #005596",
                "--caliber-font-display:",
                "--caliber-font-text:"}) {
            assertTrue(lightTokens.contains(cssVar), cssVar);
        }
        assertDarkBlockTokens(cssNoComments, "(?s):root:not\\(\\[data-theme=\"light\"\\]\\)\\s*\\{([^}]*)\\}");
        assertDarkBlockTokens(cssNoComments, "(?s):root\\[data-theme=\"dark\"\\]\\s*\\{([^}]*)\\}");
        assertFalse(java.util.regex.Pattern.compile("--shaft-hud-border\\s*:\\s*#334155").matcher(cssNoComments).find());
        assertFalse(java.util.regex.Pattern.compile("(?<![-\\w])border(?:-(?:top|right|bottom|left))?(?:-color)?\\s*:[^;]*(?:var\\(--shaft-(?:accent|cyan)\\)|#005596)").matcher(cssNoComments).find());
        for (String sel : new String[]{"input:focus, select:focus", ".modal-tabs .btn.active", ".preset-chip:hover, .day-pill:hover, .filter-pill:hover", ".day-pill.active, .filter-pill.active"}) {
            assertTrue(java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(sel) + "\\s*\\{[^}]*border-color\\s*:\\s*var\\(--shaft-interactive-border\\)").matcher(cssNoComments).find(), sel);
        }
        assertDashboardMotionAndPartition(dashboardCss, cssNoComments);
    }

    private static void assertDarkBlockTokens(String cssNoComments, String blockRegex) {
        var matcher = java.util.regex.Pattern.compile(blockRegex).matcher(cssNoComments);
        assertTrue(matcher.find(), blockRegex);
        String block = matcher.group(1);
        for (String cssVar : new String[]{
                "--shaft-chrome-bg: #0f172a",
                "--shaft-hud-border: #64748b",
                "--shaft-interactive-border: #64748b",
                "--shaft-control-border: #64748b",
                "--shaft-focus-ring: #cbd5e1",
                "--shaft-link: #38bdf8",
                "--banner-warn-bg: #2d2a1e",
                "--banner-err-bg: #311b22"}) {
            assertTrue(block.contains(cssVar), cssVar);
        }
    }

    private static void assertDashboardMotionAndPartition(String dashboardCss, String cssNoComments) {
        assertTrue(cssNoComments.contains("100svh"));
        assertFalse(cssNoComments.contains("100vh"));
        for (String required : new String[]{
                "tabular-nums slashed-zero",
                ":focus-visible",
                "0ms !important",
                "env(safe-area-inset-bottom)",
                "@media (hover: hover) and (pointer: fine)",
                "@media (max-width: 480px)",
                "caliberconfirmpulse",
                "220ms",
                "caliberopticaliconswap",
                "180ms",
                "calibersharedelementmorph",
                "320ms",
                ".btn.is-pending",
                ".btn.is-confirmed",
                "ibm plex sans",
                "ibm plex mono",
                "scale(0.97)"}) {
            assertTrue(cssNoComments.contains(required), required);
        }
        int mobileIdx = cssNoComments.indexOf("@media (max-width: 480px)");
        String fittsSelectors = ".nav-tab, .btn, .exec-mode-btn, .preset-chip, .day-pill, .filter-pill, .stage-node, .pill-btn, .workspace-select";
        assertTrue(cssNoComments.substring(0, mobileIdx).contains(fittsSelectors + " { min-height: 40px; }"));
        assertTrue(cssNoComments.substring(mobileIdx).contains(fittsSelectors + " { min-width: 44px; min-height: 44px; }"));
        for (String banned : new String[]{
                "#c4162a", "#526378", "#e11d48", "#06080d", "#10141c", "#161c28", "#f2f7ff",
                "#ff3b4d", "#2f7dff", "#61d4ff", "#1b5fd6", "#0a6fbf", "#0060a8", "#006ec0",
                "#0162ab", "#00e5ff", "#474747", "#484848", "#083344", "#06b6d4", "#0b1220",
                "#07111f", "#102a31", "#00263f", "#af0505", "#ffb547", "#ffc46b", "#7fd8c4",
                "#4cc2ff", "#8cc8ff", "#7cc4fa", "#f5fdff", "#dff5f4", "#0ea5e9", "#14b8a6",
                "#00447a", "#b3dcff", "#d9eeff", "#0891b2", "#22d3ee"}) {
            assertFalse(dashboardCss.contains(banned), banned);
        }
    }

    private static void createFakeMavenWrapper(Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        String posixScript = String.join("\n",
                "#!/bin/sh",
                "mkdir -p allure-results",
                "printf '{\"uuid\":\"r1\",\"name\":\"sample\",\"status\":\"passed\"}' > allure-results/r1-result.json",
                "echo 'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0'",
                "exit 0");
        Path mvnw = repo.resolve("mvnw");
        Files.writeString(mvnw, posixScript + "\n", StandardCharsets.UTF_8);
        mvnw.toFile().setExecutable(true);
        String winScript = String.join("\r\n",
                "@echo off",
                "if not exist allure-results mkdir allure-results",
                "echo {\"uuid\":\"r1\",\"name\":\"sample\",\"status\":\"passed\"} > allure-results\\r1-result.json",
                "echo Tests run: 1, Failures: 0, Errors: 0, Skipped: 0",
                "exit /b 0");
        Files.writeString(repo.resolve("mvnw.cmd"), winScript + "\r\n", StandardCharsets.UTF_8);
    }

    private static HttpResponse<String> get(HttpClient http, int port, String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient http, int port, String token, String path, String body)
            throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("X-SHAFT-Token", token)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void runnerPreviewRejectsInjectionCharsDefaultsDeclaredPlatformAndServesUiFixes(@TempDir Path repo)
            throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path assets = Files.createDirectories(repo.resolve("assets"));
        Files.writeString(assets.resolve("light.svg"), "<svg/>", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                project:
                  name: MobileOnly
                  platforms: [android, ios]
                brand:
                  logo: assets/light.svg
                  defaultTheme: light
                  lockTheme: true
                  allowedThemes: [light]
                """, StandardCharsets.UTF_8);

        DashboardServer server = new DashboardServer(repo);
        int port = server.start(0);
        HttpClient http = HttpClient.newHttpClient();
        try {
            // #8980: omitted targetPlatform defaults to first declared platform (android)
            HttpResponse<String> defaultPlat = post(http, port, server.getSessionToken(),
                    "/api/runner/preview", "{\"testScope\":\"all\"}");
            assertEquals(200, defaultPlat.statusCode());
            assertEquals("android", DashboardJson.parseObject(defaultPlat.body()).get("targetPlatform"));

            // #8984: injection characters in branch, emulatorAvd, cloudAppUrl, simDevice, simOs, mobileUdid -> HTTP 400
            for (String payload : new String[]{
                    "{\"testScope\":\"all\",\"branch\":\"main;id\"}",
                    "{\"testScope\":\"all\",\"branch\":\"-flag\"}",
                    "{\"testScope\":\"all\",\"emulatorAvd\":\"avd`id`\"}",
                    "{\"testScope\":\"all\",\"emulatorAvd\":\"-flag\"}",
                    "{\"testScope\":\"all\",\"cloudAppUrl\":\"bs://abc;whoami\"}",
                    "{\"testScope\":\"all\",\"simDevice\":\"iPhone;id\"}",
                    "{\"testScope\":\"all\",\"simDevice\":\"-flag\"}",
                    "{\"testScope\":\"all\",\"simOs\":\"18.2;id\"}",
                    "{\"testScope\":\"all\",\"cloudDevice\":\"Pixel;id\"}",
                    "{\"testScope\":\"all\",\"cloudOsVersion\":\"14;id\"}",
                    "{\"testScope\":\"all\",\"mobileUdid\":\"-unsafe\"}",
                    "{\"testScope\":\"all\",\"siblingRepo\":\"repo;id\"}"
            }) {
                HttpResponse<String> rejected = post(http, port, server.getSessionToken(),
                        "/api/runner/preview", payload);
                assertEquals(400, rejected.statusCode(), "Expected HTTP 400 for payload: " + payload);
                assertTrue(rejected.body().contains("error"), rejected.body());
            }

            // #8978: /api/config exposes lockTheme, allowedThemes, and null darkLogoUrl when hasDarkLogo is false
            HttpResponse<String> cfgRes = get(http, port, "/api/config");
            assertEquals(200, cfgRes.statusCode());
            @SuppressWarnings("unchecked")
            var brandMap = (java.util.Map<String, Object>) DashboardJson.parseObject(cfgRes.body()).get("brand");
            assertEquals(Boolean.FALSE, brandMap.get("hasDarkLogo"));
            org.junit.jupiter.api.Assertions.assertNull(brandMap.get("darkLogoUrl"));
            assertEquals(Boolean.TRUE, brandMap.get("lockTheme"));
            assertEquals(java.util.List.of("light"), brandMap.get("allowedThemes"));

            // #8976, #8977, #8979, #8980, #8983: served web assets contain expected fixes
            String css = get(http, port, "/styles.css").body();
            assertTrue(css.contains("--banner-warn-bg:"));
            assertFalse(css.contains(".data-table th, .data-table td { overflow-wrap: anywhere; }"));
            assertTrue(css.contains(".overview-doc-table"));

            String appJs = get(http, port, "/app.js").body();
            assertTrue(appJs.contains("renderInlineMarkdown"));
            assertTrue(appJs.contains("configurePolicy"));

            String themeJs = get(http, port, "/theme.js").body();
            assertTrue(themeJs.contains("configurePolicy"));

            String pipelinesJs = get(http, port, "/pipelines.js").body();
            assertTrue(pipelinesJs.contains("class=\"kpi-card\""));
            assertTrue(pipelinesJs.contains("class=\"kpi-value\""));
            assertFalse(pipelinesJs.contains("class=\"kpi-val\""));

            String runnerJs = get(http, port, "/runner.js").body();
            assertTrue(runnerJs.contains("initPlatformPicker"));
            assertTrue(runnerJs.contains("'run-verbose-mobile-logs'"));
        } finally {
            server.stop();
        }
    }
}
