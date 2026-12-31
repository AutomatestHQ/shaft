package com.shaft.dashboard.reporting;

import com.shaft.dashboard.config.BrandPack;
import com.shaft.dashboard.secrets.SecretsStore;
import com.sun.net.httpserver.HttpServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AllureBranderAndMailerTest {

    @Test
    void brandsAllureSingleFileHtmlAndZipsWithinLimit(@TempDir Path repo, @TempDir Path work) throws Exception {
        Path allureDir = Files.createDirectories(repo.resolve("allure-results"));
        Files.writeString(allureDir.resolve("1-result.json"),
                "{\"uuid\":\"1\",\"name\":\"smoke\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        Path assets = Files.createDirectories(repo.resolve("assets"));
        Files.writeString(assets.resolve("logo.svg"), "<svg><circle r='5'/></svg>", StandardCharsets.UTF_8);
        Files.writeString(assets.resolve("custom.css"), "body { border-top: 2px solid #0891B2; }", StandardCharsets.UTF_8);

        String fixtureHtml = loadFixtureHtml();
        BrandPack brand = new BrandPack("#0EA5E9", assets.resolve("logo.svg"), "image/svg+xml", assets.resolve("custom.css"));
        AllureBrander brander = new AllureBrander(repo);
        AllureBrander.BrandedReport branded = brander.generateAndBrand(
                List.of(allureDir),
                brand,
                "Acme Branded Suite",
                staged -> {
                    try {
                        Path parent = Objects.requireNonNull(staged.getParent());
                        Path html = parent.resolve("index.html");
                        Files.writeString(html, fixtureHtml, StandardCharsets.UTF_8);
                        return html;
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                });

        String html = Files.readString(branded.reportFile(), StandardCharsets.UTF_8);
        assertTrue(branded.branded());
        assertTrue(html.contains("<title>Acme Branded Suite</title>"));
        assertTrue(html.contains("data:image/svg+xml;base64,"));
        assertTrue(html.contains("#0EA5E9"));
        assertTrue(html.contains("border-top: 2px solid #0891B2"));
        assertTrue(html.contains("'Caliber Text'") && html.contains("box-sizing:border-box"));
        assertTrue(html.contains("flex-wrap:wrap") && html.contains("max-width:100%"));
        assertTrue(html.contains("#shaft-brand-banner span { min-width:0; overflow-wrap:anywhere; }"));
        assertTrue(html.contains("prefers-color-scheme: dark") && html.contains("[data-theme=\"dark\"]"));
        assertTrue(html.contains("background:#0F172A; border-bottom-color:#64748B;"));
        assertTrue(html.contains("'IBM Plex Sans'") && html.contains("--shaft-brand-link:#38BDF8;"));
        assertTrue(html.contains("caliberConfirmPulse") && html.contains("caliberOpticalIconSwap"));
        assertTrue(html.contains("prefers-reduced-motion: reduce") && html.contains("0ms !important"));
        String lowerHtml = html.toLowerCase(java.util.Locale.ROOT);
        for (String banned : new String[]{
                "#c4162a", "#526378", "#e11d48", "#06080d", "#10141c", "#161c28", "#f2f7ff",
                "#ff3b4d", "#2f7dff", "#61d4ff", "#1b5fd6", "#0a6fbf", "#0060a8", "#006ec0",
                "#0162ab", "#00e5ff", "#474747", "#484848", "#083344", "#06b6d4", "#0b1220",
                "#07111f", "#102a31", "#00263f", "#af0505", "#ffb547", "#ffc46b", "#7fd8c4",
                "#4cc2ff", "#8cc8ff", "#7cc4fa", "#f5fdff", "#dff5f4", "#14b8a6",
                "#00447a", "#b3dcff", "#d9eeff"}) {
            assertFalse(lowerHtml.contains(banned), "Branded Allure HTML must not contain banned hex " + banned);
        }

        Path zipPath = brander.zipReport(branded.reportFile(), work.resolve("report.zip"), AllureBrander.MAX_ZIP_BYTES);
        assertTrue(Files.isRegularFile(zipPath));
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zipPath))) {
            ZipEntry entry = Objects.requireNonNull(zis.getNextEntry());
            assertEquals("index.html", entry.getName());
        }
        assertThrows(IllegalArgumentException.class,
                () -> brander.zipReport(branded.reportFile(), work.resolve("tiny.zip"), 10L));
    }

    @Test
    void deliversStarttlsMimeZipOverLoopbackMockSmtpAndRejectsCrlf(@TempDir Path repo, @TempDir Path certDir)
            throws Exception {
        Path allure = Files.createDirectories(repo.resolve("allure-results"));
        Files.writeString(allure.resolve("1-result.json"),
                "{\"uuid\":\"1\",\"name\":\"checkout\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        Path reportDir = Files.createDirectories(repo.resolve("target/allure-report"));
        Files.writeString(reportDir.resolve("index.html"), loadFixtureHtml(), StandardCharsets.UTF_8);

        SecretsStore secrets = new SecretsStore(repo);
        ReportMailer unconfiguredMailer = new ReportMailer(repo, secrets);
        assertFalse(Boolean.TRUE.equals(unconfiguredMailer.getSmtpStatus().get("configured")));

        // Dry run & unconfigured mailto: fallback
        Map<String, Object> fallback = unconfiguredMailer.sendOrPreview(Map.of(
                "to", "qa@example.com",
                "subject", "Nightly Run",
                "note", "Please review.",
                "dryRun", false));
        assertFalse(Boolean.TRUE.equals(fallback.get("sent")));
        assertEquals("mailto", fallback.get("fallback"));
        assertTrue(String.valueOf(fallback.get("mailtoUrl")).startsWith("mailto:qa@example.com?subject="));
        assertTrue(Boolean.TRUE.equals(fallback.get("attachmentIncluded")));

        // CRLF header injection rejection
        assertThrows(IllegalArgumentException.class, () -> unconfiguredMailer.sendOrPreview(Map.of(
                "to", "qa@example.com\r\nBcc: evil@attacker.com", "dryRun", true)));
        assertThrows(IllegalArgumentException.class, () -> unconfiguredMailer.sendOrPreview(Map.of(
                "to", "qa@example.com", "subject", "Hi\nBcc: evil@attacker.com", "dryRun", true)));

        SSLContext sslContext = createLoopbackTlsContext(certDir);
        // Start loopback mock-SMTP server with plain AUTH LOGIN + no attachment branch
        try (MockSmtpServer plainSmtp = new MockSmtpServer(sslContext, false, "250 AUTH LOGIN")) {
            secrets.updateSecrets(Map.of(
                    "SHAFT_SMTP_HOST", "127.0.0.1",
                    "SHAFT_SMTP_PORT", String.valueOf(plainSmtp.port()),
                    "SHAFT_SMTP_TLS", "none",
                    "SHAFT_SMTP_USER", "login-bot@example.com",
                    "SHAFT_SMTP_PASSWORD", "login-pass-999",
                    "SHAFT_SMTP_FROM", "login-bot@example.com"));
            ReportMailer loginMailer = new ReportMailer(repo, secrets, sslContext.getSocketFactory());
            Map<String, Object> plainSent = loginMailer.sendOrPreview(Map.of(
                    "to", "qa@example.com",
                    "subject", "Plain AUTH LOGIN",
                    "attachAllureZip", false,
                    "dryRun", false));
            assertTrue(Boolean.TRUE.equals(plainSent.get("sent")));
            assertTrue(plainSmtp.commands().contains("AUTH LOGIN"));
        }

        // Start loopback mock-SMTP server with real STARTTLS
        try (MockSmtpServer smtp = new MockSmtpServer(sslContext, true)) {
            secrets.updateSecrets(Map.of(
                    "SHAFT_SMTP_HOST", "127.0.0.1",
                    "SHAFT_SMTP_PORT", String.valueOf(smtp.port()),
                    "SHAFT_SMTP_TLS", "starttls",
                    "SHAFT_SMTP_USER", "ci-bot@example.com",
                    "SHAFT_SMTP_PASSWORD", "super-secret-smtp-pass",
                    "SHAFT_SMTP_FROM", "ci-bot@example.com"));

            ReportMailer tlsMailer = new ReportMailer(repo, secrets, sslContext.getSocketFactory());
            Map<String, Object> sent = tlsMailer.sendOrPreview(Map.of(
                    "to", "lead@example.com",
                    "subject", "Branded Allure Summary",
                    "note", "Automated Phase 3 test",
                    "attachAllureZip", true,
                    "dryRun", false));

            assertTrue(Boolean.TRUE.equals(sent.get("sent")));
            assertEquals("starttls", sent.get("tlsMode"));
            assertTrue(Boolean.TRUE.equals(sent.get("attachmentIncluded")));
            assertFalse(sent.toString().contains("super-secret-smtp-pass"));

            List<String> transcript = smtp.commands();
            assertTrue(transcript.stream().anyMatch(c -> c.startsWith("EHLO")));
            assertTrue(transcript.contains("STARTTLS"));
            assertTrue(transcript.stream().anyMatch(c -> c.startsWith("AUTH PLAIN ")));
            assertTrue(transcript.contains("MAIL FROM:<ci-bot@example.com>"));
            assertTrue(transcript.contains("RCPT TO:<lead@example.com>"));
            assertTrue(smtp.receivedData().contains("application/zip; name=\"allure-report.zip\""));
            assertTrue(smtp.receivedData().contains("Subject: Branded Allure Summary"));
            assertEquals(20_000, ReportMailer.SOCKET_TIMEOUT_MS);
        }

        // Recipient & SMTP config validation edge cases (invalid email, blank/comma-only, bad port, ssl fallback)
        assertThrows(IllegalArgumentException.class, () -> ReportMailer.parseAndValidateRecipients("   "));
        assertThrows(IllegalArgumentException.class, () -> ReportMailer.parseAndValidateRecipients(" , , "));
        assertThrows(IllegalArgumentException.class, () -> ReportMailer.parseAndValidateRecipients("bad-email"));
        assertThrows(IllegalArgumentException.class, () -> ReportMailer.parseAndValidateRecipients("a@@b.com"));
        assertThrows(IllegalArgumentException.class, () -> ReportMailer.parseAndValidateRecipients("a <a@b.com>"));
        secrets.updateSecrets(Map.of(
                "SHAFT_SMTP_HOST", "127.0.0.1",
                "SHAFT_SMTP_PORT", "bad-port",
                "SHAFT_SMTP_FROM", ""));
        assertThrows(IllegalArgumentException.class, () -> new ReportMailer(repo, secrets).getSmtpStatus());
        secrets.updateSecrets(Map.of(
                "SHAFT_SMTP_PORT", "465",
                "SHAFT_SMTP_TLS", "",
                "SHAFT_SMTP_USER", "bot@example.com"));
        Map<String, Object> ssl465 = new ReportMailer(repo, secrets).getSmtpStatus();
        assertEquals("ssl", ssl465.get("tlsMode"));
        assertEquals("bot@example.com", ssl465.get("from"));
        secrets.updateSecrets(Map.of("SHAFT_SMTP_PORT", "25", "SHAFT_SMTP_TLS", ""));
        assertEquals("plain", new ReportMailer(repo, secrets).getSmtpStatus().get("tlsMode"));
    }

    @Test
    void sendsWebhookPayloadsMasksSecretsAndRespectsFailureOnly(@TempDir Path repo) throws Exception {
        Path allure = Files.createDirectories(repo.resolve("allure-results"));
        Files.writeString(allure.resolve("1-result.json"),
                "{\"uuid\":\"1\",\"name\":\"ok\",\"status\":\"passed\"}", StandardCharsets.UTF_8);

        List<String> bodies = new CopyOnWriteArrayList<>();
        HttpServer hookServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        hookServer.createContext("/services/T00/B00/SECRET_TOKEN_XYZ", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] ok = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(ok);
            }
        });
        hookServer.start();
        try {
            int port = hookServer.getAddress().getPort();
            String url = "http://127.0.0.1:" + port + "/services/T00/B00/SECRET_TOKEN_XYZ";
            SecretsStore secrets = new SecretsStore(repo);
            WebhookNotifier notifier = new WebhookNotifier(repo, secrets);

            // failureOnly skips when all tests pass
            Map<String, Object> skipped = notifier.sendTestNotification(Map.of(
                    "url", url, "provider", "slack", "failureOnly", true));
            assertFalse(Boolean.TRUE.equals(skipped.get("sent")));
            assertTrue(Boolean.TRUE.equals(skipped.get("skipped")));
            assertFalse(String.valueOf(skipped.get("maskedUrl")).contains("SECRET_TOKEN_XYZ"));

            // Send live Slack notification
            Map<String, Object> sent = notifier.sendTestNotification(Map.of(
                    "url", url, "provider", "slack", "failureOnly", false));
            assertTrue(Boolean.TRUE.equals(sent.get("sent")));
            assertEquals(200, sent.get("statusCode"));
            assertFalse(String.valueOf(sent.get("maskedUrl")).contains("SECRET_TOKEN_XYZ"));
            assertEquals(1, bodies.size());
            assertTrue(bodies.getFirst().contains("\"blocks\""));

            // Dry run formatting for Teams, Discord, JSON
            assertTrue(notifier.sendTestNotification(Map.of("url", url, "provider", "teams", "dryRun", true))
                    .toString().contains("MessageCard"));
            assertTrue(notifier.sendTestNotification(Map.of("url", url, "provider", "discord", "dryRun", true))
                    .toString().contains("embeds"));
            assertTrue(notifier.sendTestNotification(Map.of("url", url, "provider", "json", "dryRun", true))
                    .toString().contains("PASSED"));

            // Resolve webhook URL from SecretsStore + failureOnly triggers when test fails
            Files.writeString(allure.resolve("2-result.json"),
                    "{\"uuid\":\"2\",\"name\":\"fail\",\"status\":\"failed\"}", StandardCharsets.UTF_8);
            secrets.updateSecrets(Map.of("SHAFT_WEBHOOK_URL", url));
            Map<String, Object> onFail = notifier.sendTestNotification(Map.of("failureOnly", true));
            assertTrue(Boolean.TRUE.equals(onFail.get("sent")));

            // Provider detection & URL validation branches
            assertEquals("slack", WebhookNotifier.detectProvider(URI.create("https://hooks.slack.com/services/a/b/c")));
            assertEquals("discord", WebhookNotifier.detectProvider(URI.create("https://discord.com/api/webhooks/1/2")));
            assertEquals("teams", WebhookNotifier.detectProvider(URI.create("https://org.webhook.office.com/webhookb2/x")));
            assertEquals("json", WebhookNotifier.detectProvider(URI.create("https://ci.example.com/hook")));
            assertThrows(IllegalArgumentException.class,
                    () -> WebhookNotifier.validateWebhookUri("ftp://invalid.example.com/hook"));
            assertThrows(IllegalArgumentException.class,
                    () -> WebhookNotifier.validateWebhookUri("https://ex.com/\nhook"));
            assertThrows(IllegalArgumentException.class,
                    () -> notifier.sendTestNotification(Map.of("url", url, "provider", "pagerduty")));
        } finally {
            hookServer.stop(0);
        }
    }

    @Test
    void allureBranderIsIdempotentAndReportMailerHandlesMalformedCodesAndArchiveSize(@TempDir Path temp) throws Exception {
        // 1. Idempotent AllureBrander re-branding
        Path html = temp.resolve("allure.html");
        Files.writeString(html, loadFixtureHtml(), StandardCharsets.UTF_8);
        BrandPack brand = new BrandPack("#123456", null, null, null);
        AllureBrander brander = new AllureBrander(temp);
        assertTrue(brander.applyBranding(html, brand, "IdemProj Report"));
        assertTrue(brander.applyBranding(html, brand, "IdemProj Report"));
        String branded = Files.readString(html, StandardCharsets.UTF_8);
        assertEquals(1, branded.split("id=\"shaft-brand-css\"", -1).length - 1);
        assertEquals(1, branded.split("id=\"shaft-brand-banner\"", -1).length - 1);

        // 2. Archive report email with summary.html + RFC-2047 subject + numeric counts
        Path repo = Files.createDirectories(temp.resolve("mail-repo"));
        Path archDir = Files.createDirectories(repo.resolve("target/run-archive/20261216-010000-smoke"));
        Files.writeString(Files.createDirectories(archDir.resolve("allure-results")).resolve("1-result.json"),
                "{\"uuid\":\"1\",\"name\":\"T1\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        Files.createDirectories(archDir.resolve("allure-report"));
        Files.writeString(archDir.resolve("allure-report/index.html"), "<html><body>OK</body></html>", StandardCharsets.UTF_8);

        SecretsStore secrets = new SecretsStore(repo);
        ReportMailer mailer = new ReportMailer(repo, secrets);
        try (MockSmtpServer smtp = new MockSmtpServer(createLoopbackTlsContext(temp), false)) {
            secrets.updateSecrets(Map.of(
                    "SMTP_HOST", "127.0.0.1",
                    "SMTP_PORT", String.valueOf(smtp.port()),
                    "SMTP_TLS", "none",
                    "SMTP_FROM", "bot@example.com"));
            Map<String, Object> sent = mailer.sendOrPreview(Map.of(
                    "to", "qa@example.com",
                    "archive", "20261216-010000-smoke",
                    "subject", "QA Report — Run #1",
                    "attachAllureZip", true));
            assertEquals(true, sent.get("sent"));
            assertEquals(true, sent.get("attachmentIncluded"));
            assertEquals(1, sent.get("totalTests"));
            assertTrue(smtp.receivedData().contains("=?UTF-8?B?"));
            assertTrue(smtp.receivedData().contains("text/html; charset=UTF-8"));
        }

        // 3. Oversized >15MB HTML report is gracefully omitted with attachNote
        Path bigReport = Files.createDirectories(repo.resolve("target/allure-report-single"));
        try (OutputStream os = Files.newOutputStream(bigReport.resolve("index.html"))) {
            byte[] block = new byte[1024 * 1024];
            java.util.Random rng = new java.util.Random(42L);
            for (int i = 0; i < 16; i++) {
                rng.nextBytes(block);
                os.write(block);
            }
        }
        Map<String, Object> bigDry = mailer.sendOrPreview(Map.of(
                "to", "qa@example.com",
                "dryRun", true,
                "attachAllureZip", true));
        assertEquals(false, bigDry.get("attachmentIncluded"));
        assertFalse(String.valueOf(bigDry.getOrDefault("attachNote", "")).isBlank());

        // 4. Malformed non-numeric SMTP greeting throws IOException (not NumberFormatException)
        try (ServerSocket badSmtp = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread accept = new Thread(() -> {
                try (Socket c = badSmtp.accept()) {
                    c.getOutputStream().write("NOT_A_CODE broken\r\n".getBytes(StandardCharsets.US_ASCII));
                } catch (IOException ignored) {
                    // Closed.
                }
            });
            accept.start();
            secrets.updateSecrets(Map.of(
                    "SMTP_HOST", "127.0.0.1",
                    "SMTP_PORT", String.valueOf(badSmtp.getLocalPort()),
                    "SMTP_TLS", "none",
                    "SMTP_FROM", "bot@example.com"));
            assertThrows(IOException.class, () -> mailer.sendOrPreview(Map.of("to", "qa@example.com")));
        }
    }

    @Test
    void writeReportArchiveZipSupportsMultiFileArchiveAutoBuildAndRejectsUnsafePaths(
            @TempDir Path repo, @TempDir Path outside) throws Exception {
        // 1. Empty workspace throws NoSuchFileException
        java.io.ByteArrayOutputStream emptyOut = new java.io.ByteArrayOutputStream();
        assertThrows(java.nio.file.NoSuchFileException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, null, emptyOut, AllureBrander.MAX_EXPORT_ZIP_BYTES));

        // 2. Path traversal in archive folder rejected fail-closed with SecurityException
        assertThrows(SecurityException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, "../escape", emptyOut, AllureBrander.MAX_EXPORT_ZIP_BYTES));
        assertThrows(SecurityException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, "sub/dir", emptyOut, AllureBrander.MAX_EXPORT_ZIP_BYTES));

        // 3. Auto-build branded report from allure-results when no report dir exists yet
        Path resultsDir = Files.createDirectories(repo.resolve("allure-results"));
        Files.writeString(resultsDir.resolve("1-result.json"),
                "{\"uuid\":\"1\",\"name\":\"autoBuildTest\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream autoOut = new java.io.ByteArrayOutputStream();
        long autoBytes = AllureBrander.writeReportArchiveZip(repo, null, autoOut, AllureBrander.MAX_EXPORT_ZIP_BYTES);
        assertTrue(autoBytes > 0);
        assertEquals(autoBytes, autoOut.size());
        List<String> autoEntries = readZipEntryNames(autoOut.toByteArray());
        assertTrue(autoEntries.stream().anyMatch(n -> n.endsWith(".html")));

        // 4. Multi-file target/allure-report directory zipped with normalized '/' paths
        Path multiDir = Files.createDirectories(repo.resolve("target/allure-report/data"));
        Files.writeString(repo.resolve("target/allure-report/index.html"), "<html>multi</html>", StandardCharsets.UTF_8);
        Files.writeString(multiDir.resolve("suites.json"), "{\"name\":\"suites\"}", StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream multiOut = new java.io.ByteArrayOutputStream();
        long multiBytes = AllureBrander.writeReportArchiveZip(repo, null, multiOut, AllureBrander.MAX_EXPORT_ZIP_BYTES);
        assertTrue(multiBytes > 0);
        List<String> multiEntries = readZipEntryNames(multiOut.toByteArray());
        assertTrue(multiEntries.contains("index.html"));
        assertTrue(multiEntries.contains("data/suites.json"));
        assertTrue(multiEntries.stream().noneMatch(n -> n.contains("\\") || n.startsWith("/")));

        // 5. Enforces maxZipBytes limit
        assertThrows(IllegalArgumentException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, null, new java.io.ByteArrayOutputStream(), 10L));

        // 6. Specific run-archive folder export
        Path archReport = Files.createDirectories(repo.resolve("target/run-archive/20261218-smoke/allure-report"));
        Files.writeString(archReport.resolve("index.html"), "<html>archived</html>", StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream archOut = new java.io.ByteArrayOutputStream();
        AllureBrander.writeReportArchiveZip(repo, "20261218-smoke", archOut, AllureBrander.MAX_EXPORT_ZIP_BYTES);
        assertEquals(List.of("index.html"), readZipEntryNames(archOut.toByteArray()));

        // 7. Rejects symlinks inside report directory
        Path outsideSecret = outside.resolve("secret.txt");
        Files.writeString(outsideSecret, "top-secret", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(repo.resolve("target/allure-report/leak.txt"), outsideSecret);
            assertThrows(SecurityException.class,
                    () -> AllureBrander.writeReportArchiveZip(
                            repo, null, new java.io.ByteArrayOutputStream(), AllureBrander.MAX_EXPORT_ZIP_BYTES));
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Symlink creation restricted on some filesystems.
        }
    }

    @Test
    void writeReportArchiveZipCoversValidationSymlinksAndArchiveAutoBuild(
            @TempDir Path repo, @TempDir Path outside) throws Exception {
        java.io.ByteArrayOutputStream sink = new java.io.ByteArrayOutputStream();
        assertThrows(IllegalArgumentException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, null, sink, 0L));
        assertThrows(SecurityException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, ".", sink, 1024L));
        assertThrows(SecurityException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, "bad\\slash", sink, 1024L));
        assertThrows(SecurityException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, "bad\0nul", sink, 1024L));
        assertThrows(java.nio.file.NoSuchFileException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, "missing-archive", sink, 1024L));

        Path archRoot = Files.createDirectories(repo.resolve("target/run-archive"));
        assertThrows(java.nio.file.NoSuchFileException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, "does-not-exist", sink, 1024L));

        Path emptyArch = Files.createDirectories(archRoot.resolve("empty-run"));
        assertThrows(java.nio.file.NoSuchFileException.class,
                () -> AllureBrander.writeReportArchiveZip(repo, emptyArch.getFileName().toString(), sink, 1024L));

        // Archive auto-build from allure-results with custom themeConfigPath title
        Path archResults = Files.createDirectories(archRoot.resolve("auto-run/allure-results"));
        Files.writeString(archResults.resolve("1-result.json"),
                "{\"uuid\":\"1\",\"name\":\"archAuto\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        Path themeJson = repo.resolve("brand-theme.json");
        Files.writeString(themeJson, "{\"title\":\"Custom Portal\",\"accentColor\":\"#15803D\"}", StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream archAutoOut = new java.io.ByteArrayOutputStream();
        long archBytes = AllureBrander.writeReportArchiveZip(
                repo, "auto-run", archAutoOut, AllureBrander.MAX_EXPORT_ZIP_BYTES, themeJson);
        assertTrue(archBytes > 0);
        assertTrue(readZipEntryNames(archAutoOut.toByteArray()).stream().anyMatch(n -> n.endsWith(".html")));

        assertSymlinkGuardsInZipExport(repo, outside);
    }

    @Test
    void appliesDarkHeaderColorReplacesAllureLogoPatternAndFallsBackToMailProperties(@TempDir Path repo)
            throws Exception {
        Path assets = Files.createDirectories(repo.resolve("assets"));
        Files.writeString(assets.resolve("brand-mark.svg"), "<svg><rect width='4' height='4'/></svg>", StandardCharsets.UTF_8);

        Path html = repo.resolve("custom-allure.html");
        String fixtureWithLogos = loadFixtureHtml().replace("</body>",
                "<img src=\"plugins/custom-logo/legacy-logo.png\">"
                        + "<div style=\"background:url('assets/legacy-logo.png')\"></div></body>");
        Files.writeString(html, fixtureWithLogos, StandardCharsets.UTF_8);

        BrandPack brand = new BrandPack(
                "#005596", assets.resolve("brand-mark.svg"), "image/svg+xml", null,
                null, null, "#00335C", "#005596", null,
                null, null, null, null,
                "Portal", "Suite", "ltr", "dark",
                "#112233", "#223344", "EYEBROW", "Hero", "Sub", "legacy-logo\\.png");

        AllureBrander brander = new AllureBrander(repo);
        assertTrue(brander.applyBranding(html, brand, "Branded Report"));
        String out = Files.readString(html, StandardCharsets.UTF_8);
        assertTrue(out.contains("background:#112233; border-bottom-color:#64748B;"));
        assertFalse(out.contains("plugins/custom-logo/legacy-logo.png"));
        assertFalse(out.contains("assets/legacy-logo.png"));
        assertTrue(out.contains("src=\"data:image/svg+xml;base64,"));
        assertTrue(out.contains("url('data:image/svg+xml;base64,"));

        // Invalid regex in allureLogoFilePattern safely falls back to literal replacement
        String literalReplaced = AllureBrander.replaceAllureLogoReferences(
                "<img src=\"[broken-logo.png\">", "[broken-logo.png", "data:image/png;base64,AAAA");
        assertEquals("<img src=\"data:image/png;base64,AAAA\">", literalReplaced);

        // mail.smtp.* / mail.from / mail.to fallback keys & default recipient
        SecretsStore secrets = new SecretsStore(repo);
        secrets.updateSecrets(Map.of(
                "mail.smtp.host", "smtp.internal.example",
                "mail.smtp.port", "587",
                "mail.smtp.user", "qa-mailer@example.com",
                "mail.smtp.password", "secret-mail-pw",
                "mail.from", "noreply@example.com",
                "mail.to", "team@example.com,lead@example.com"));
        ReportMailer mailer = new ReportMailer(repo, secrets);
        Map<String, Object> smtpStatus = mailer.getSmtpStatus();
        assertEquals(true, smtpStatus.get("configured"));
        assertEquals("smtp.internal.example", smtpStatus.get("host"));
        assertEquals("noreply@example.com", smtpStatus.get("from"));
        assertEquals("team@example.com,lead@example.com", smtpStatus.get("defaultTo"));
        assertEquals(true, smtpStatus.get("hasAuth"));

        // Omitting 'to' defaults cleanly from mail.to
        Map<String, Object> preview = mailer.sendOrPreview(Map.of("dryRun", true, "attachAllureZip", false));
        assertEquals(List.of("team@example.com", "lead@example.com"), preview.get("to"));
        assertFalse(preview.toString().contains("secret-mail-pw"));
    }

    @Test
    void coversAllureLogoReferenceEdgeCasesBlankAndNoLogoBrandPacks(@TempDir Path repo) throws Exception {
        String dataUri = "data:image/png;base64,AAAA";
        String sample = "<img src=\"./Assets_09-v1/logo.png\">";

        // Blank and oversized (>160 chars) patterns return input unchanged
        assertEquals(sample, AllureBrander.replaceAllureLogoReferences(sample, "   ", dataUri));
        assertEquals(sample, AllureBrander.replaceAllureLogoReferences(sample, "a".repeat(161), dataUri));

        // Non-matching pattern returns input unchanged
        assertEquals(sample, AllureBrander.replaceAllureLogoReferences(sample, "absent\\.png", dataUri));

        // Zero-width match branch skipped while real match replaces full relative path prefix
        assertEquals("<img src=\"" + dataUri + "\">",
                AllureBrander.replaceAllureLogoReferences(sample, "(?=Assets)|logo\\.png", dataUri));

        // Prefix starting at index 0 (i == minIndex)
        assertEquals(dataUri, AllureBrander.replaceAllureLogoReferences("./logo.png", "logo\\.png", dataUri));

        // Preceded by '(' and '=' expands relative prefix; preceded by space or non-slash keeps prefix
        String multi = "url(assets/logo.png) src=img/logo.png See assets/logo.png <img src=\"my_logo.png\">";
        String replaced = AllureBrander.replaceAllureLogoReferences(multi, "logo\\.png", dataUri);
        assertEquals(
                "url(" + dataUri + ") src=" + dataUri + " See assets/" + dataUri + " <img src=\"my_" + dataUri + "\">",
                replaced);

        // applyBranding with blank logoPattern + valid logo, and non-blank logoPattern + null logo, plus null darkHeaderStartColor
        Path assets = Files.createDirectories(repo.resolve("assets"));
        Path logoFile = assets.resolve("mark.svg");
        Files.writeString(logoFile, "<svg><circle r='2'/></svg>", StandardCharsets.UTF_8);

        Path htmlBlankPat = repo.resolve("blank-pat.html");
        String bodyWithLogo = loadFixtureHtml().replace("</body>", "<img src=\"assets/legacy.png\"></body>");
        Files.writeString(htmlBlankPat, bodyWithLogo, StandardCharsets.UTF_8);
        BrandPack blankPatternBrand = new BrandPack(
                "#005596", logoFile, "image/svg+xml", null,
                null, null, null, null, null,
                null, null, null, null,
                "Portal", null, "ltr", "light",
                null, null, null, null, null, "   ");
        AllureBrander brander = new AllureBrander(repo);
        assertTrue(brander.applyBranding(htmlBlankPat, blankPatternBrand, "Blank Pattern Report"));
        String blankPatOut = Files.readString(htmlBlankPat, StandardCharsets.UTF_8);
        assertTrue(blankPatOut.contains("assets/legacy.png"));
        assertTrue(blankPatOut.contains("background:#0F172A;"));

        Path htmlNoLogo = repo.resolve("no-logo.html");
        Files.writeString(htmlNoLogo, bodyWithLogo, StandardCharsets.UTF_8);
        BrandPack noLogoBrand = new BrandPack(
                "#005596", null, null, null,
                null, null, "#00335C", null, null,
                null, null, null, null,
                "Portal", null, "ltr", "dark",
                "#112233", null, null, null, null, "legacy\\.png");
        assertTrue(brander.applyBranding(htmlNoLogo, noLogoBrand, "No Logo Report"));
        String noLogoOut = Files.readString(htmlNoLogo, StandardCharsets.UTF_8);
        assertTrue(noLogoOut.contains("assets/legacy.png"));
        assertTrue(noLogoOut.contains("background:#112233;"));
    }

    private static void assertSymlinkGuardsInZipExport(Path repo, Path outside) throws Exception {
        Path extDir = Files.createDirectories(outside.resolve("ext-dir"));
        Files.writeString(extDir.resolve("index.html"), "<html/>", StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream sink = new java.io.ByteArrayOutputStream();
        try {
            Path archRoot = repo.resolve("target/run-archive");
            Path symArch = archRoot.resolve("sym-run");
            Files.createSymbolicLink(symArch, extDir);
            assertThrows(SecurityException.class,
                    () -> AllureBrander.writeReportArchiveZip(repo, "sym-run", sink, 4096L));

            Path symRepRepo = Files.createDirectories(outside.resolve("sym-rep-repo"));
            Files.createDirectories(symRepRepo.resolve("target"));
            Files.createSymbolicLink(symRepRepo.resolve("target/allure-report"), extDir);
            assertThrows(SecurityException.class,
                    () -> AllureBrander.writeReportArchiveZip(symRepRepo, null, sink, 4096L));

            Path symResRepo = Files.createDirectories(outside.resolve("sym-res-repo"));
            Files.createSymbolicLink(symResRepo.resolve("allure-results"), extDir);
            assertThrows(SecurityException.class,
                    () -> AllureBrander.writeReportArchiveZip(symResRepo, null, sink, 4096L));

            Path symRootRepo = Files.createDirectories(outside.resolve("sym-root-repo"));
            Files.createDirectories(symRootRepo.resolve("target"));
            Files.createSymbolicLink(symRootRepo.resolve("target/run-archive"), extDir);
            assertThrows(SecurityException.class,
                    () -> AllureBrander.writeReportArchiveZip(symRootRepo, "any", sink, 4096L));
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Symlink creation restricted on some filesystems.
        }
    }

    private static List<String> readZipEntryNames(byte[] zipBytes) throws IOException {
        List<String> names = new java.util.ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                names.add(e.getName());
            }
        }
        return names;
    }

    private static String loadFixtureHtml() throws IOException {
        try (InputStream is = AllureBranderAndMailerTest.class.getResourceAsStream("/fixtures/sample-allure.html")) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static SSLContext createLoopbackTlsContext(Path dir) throws Exception {
        Path ksPath = dir.resolve("mock-smtp.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process proc = new ProcessBuilder(
                keytool, "-genkeypair",
                "-alias", "mocksmtp",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-validity", "2",
                "-keystore", ksPath.toString(),
                "-storetype", "PKCS12",
                "-storepass", "changeit",
                "-keypass", "changeit",
                "-dname", "CN=127.0.0.1, OU=Test, O=SHAFT, L=Test, ST=Test, C=US")
                .redirectErrorStream(true)
                .start();
        String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, proc.waitFor(), "keytool failed: " + out);

        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream is = Files.newInputStream(ksPath)) {
            ks.load(is, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "changeit".toCharArray());
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return ctx;
    }

    private static final class MockSmtpServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final SSLContext sslContext;
        private final boolean advertiseStartTls;
        private final String authBanner;
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final Future<?> acceptFuture;
        private final List<String> commands = new CopyOnWriteArrayList<>();
        private volatile String receivedData = "";

        MockSmtpServer(SSLContext sslContext, boolean advertiseStartTls) throws IOException {
            this(sslContext, advertiseStartTls, "250 AUTH PLAIN LOGIN");
        }

        MockSmtpServer(SSLContext sslContext, boolean advertiseStartTls, String authBanner) throws IOException {
            this.sslContext = sslContext;
            this.advertiseStartTls = advertiseStartTls;
            this.authBanner = authBanner;
            this.serverSocket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
            this.acceptFuture = this.executor.submit(this::acceptLoop);
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        List<String> commands() {
            return commands;
        }

        String receivedData() {
            return receivedData;
        }

        private void acceptLoop() {
            try (Socket client = serverSocket.accept()) {
                handleClient(client);
            } catch (IOException ignored) {
                // Closed on shutdown.
            }
        }

        private void handleClient(Socket rawSocket) throws IOException {
            Socket socket = rawSocket;
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            BufferedOutputStream out = new BufferedOutputStream(socket.getOutputStream());
            writeLine(out, "220 localhost MockSMTP ready");
            while (true) {
                String line = readLine(in);
                if (line == null) {
                    break;
                }
                commands.add(line);
                if (line.startsWith("EHLO")) {
                    writeLine(out, "250-localhost Hello");
                    if (advertiseStartTls && !(socket instanceof SSLSocket)) {
                        writeLine(out, "250-STARTTLS");
                    }
                    writeLine(out, authBanner);
                } else if ("AUTH LOGIN".equalsIgnoreCase(line)) {
                    writeLine(out, "334 VXNlcm5hbWU6");
                    readLine(in);
                    writeLine(out, "334 UGFzc3dvcmQ6");
                    readLine(in);
                    writeLine(out, "235 Authentication successful");
                } else if ("STARTTLS".equalsIgnoreCase(line)) {
                    writeLine(out, "220 Ready to start TLS");
                    SSLSocketFactory sf = sslContext.getSocketFactory();
                    SSLSocket ssl = (SSLSocket) sf.createSocket(socket, null, socket.getPort(), true);
                    ssl.setUseClientMode(false);
                    ssl.startHandshake();
                    socket = ssl;
                    in = new BufferedInputStream(socket.getInputStream());
                    out = new BufferedOutputStream(socket.getOutputStream());
                } else if (line.startsWith("AUTH PLAIN ")) {
                    writeLine(out, "235 Authentication successful");
                } else if (line.startsWith("MAIL FROM:") || line.startsWith("RCPT TO:")) {
                    writeLine(out, "250 OK");
                } else if ("DATA".equalsIgnoreCase(line)) {
                    writeLine(out, "354 End data with <CR><LF>.<CR><LF>");
                    StringBuilder data = new StringBuilder();
                    String dLine;
                    while ((dLine = readLine(in)) != null && !".".equals(dLine)) {
                        data.append(dLine).append('\n');
                    }
                    receivedData = data.toString();
                    writeLine(out, "250 Message accepted");
                } else if ("QUIT".equalsIgnoreCase(line)) {
                    writeLine(out, "221 Bye");
                    break;
                } else {
                    writeLine(out, "250 OK");
                }
            }
        }

        private static void writeLine(OutputStream out, String line) throws IOException {
            out.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }

        private static @Nullable String readLine(InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') break;
                if (b != '\r') sb.append((char) b);
            }
            return (b == -1 && sb.isEmpty()) ? null : sb.toString();
        }

        @Override
        public void close() throws IOException {
            acceptFuture.cancel(true);
            serverSocket.close();
            executor.shutdownNow();
        }
    }
}
