package com.shaft.dashboard.reporting;

import com.shaft.dashboard.config.BrandPack;
import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.tools.io.AllureBatchReportHelper;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Wraps {@link AllureBatchReportHelper#generateFromDirs(List, Path, boolean)} and applies optional
 * {@link BrandPack} styling ({@code brand.logo}, {@code brand.allureCss}, accent color, and report title)
 * into a self-contained single-file HTML report under {@code target/allure-report/}.
 */
public final class AllureBrander {

    /** Maximum size (15 MB) for zipped single-file Allure email attachments. */
    public static final long MAX_ZIP_BYTES = 15L * 1024L * 1024L;
    /** Maximum size (50 MB) for one-click HTTP Allure report archive downloads. */
    public static final long MAX_EXPORT_ZIP_BYTES = 50L * 1024L * 1024L;
    private static final long MAX_BRAND_CSS_BYTES = 512L * 1024L;
    private static final long MAX_BRAND_LOGO_BYTES = 2L * 1024L * 1024L;

    /** Result of generating and branding a single-file Allure report. */
    public record BrandedReport(
            Path reportFile,
            int mergedResultFiles,
            boolean branded,
            String title,
            long sizeBytes) {}

    private final Path repoRoot;

    /** Creates an Allure brander rooted at {@code repoRoot}. */
    public AllureBrander(Path repoRoot) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
    }

    /**
     * Generates a consolidated single-file Allure HTML report under {@code target/allure-report/}
     * and applies branding from {@code shaft-dashboard.yaml}.
     */
    public BrandedReport generateAndBrand(List<Path> resultDirs, @Nullable String reportTitle) throws IOException {
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repoRoot);
        String title = (reportTitle == null || reportTitle.isBlank())
                ? cfg.projectName() + " — Allure Report"
                : reportTitle.trim();
        return generateAndBrand(resultDirs, cfg.brand(), title, null);
    }

    /**
     * Generates a consolidated single-file Allure HTML report and applies the supplied {@link BrandPack}.
     * Optional {@code customGenerator} allows deterministic testing without invoking the external Allure CLI.
     */
    public BrandedReport generateAndBrand(
            List<Path> resultDirs,
            @Nullable BrandPack brand,
            @Nullable String reportTitle,
            @Nullable Function<Path, Path> customGenerator) throws IOException {
        Objects.requireNonNull(resultDirs, "resultDirs");
        Path outputDir = repoRoot.resolve("target/allure-report").normalize();
        Files.createDirectories(outputDir);
        AllureBatchReportHelper.BatchReportResult batch = customGenerator != null
                ? AllureBatchReportHelper.generateFromDirs(resultDirs, outputDir, customGenerator)
                : AllureBatchReportHelper.generateFromDirs(resultDirs, outputDir, true);
        Path reportFile = batch.reportFile();
        if (reportFile == null || !Files.isRegularFile(reportFile)) {
            throw new IllegalStateException("Allure report file was not generated");
        }
        String effectiveTitle = (reportTitle == null || reportTitle.isBlank())
                ? "SHAFT Allure Report"
                : reportTitle.trim();
        boolean branded = applyBranding(reportFile, brand, effectiveTitle);
        return new BrandedReport(
                reportFile,
                batch.mergedResultFiles(),
                branded,
                effectiveTitle,
                Files.size(reportFile));
    }

    /**
     * Applies {@link BrandPack} styling, title, custom CSS, and inline base64 logo directly into
     * a single-file Allure HTML report.
     */
    public boolean applyBranding(
            Path htmlFile, @Nullable BrandPack brand, @Nullable String reportTitle) throws IOException {
        if (!Files.isRegularFile(htmlFile) || Files.isSymbolicLink(htmlFile)) {
            throw new IllegalArgumentException("Invalid Allure HTML report path: " + htmlFile);
        }
        String html = Files.readString(htmlFile, StandardCharsets.UTF_8);
        BrandPack effectiveBrand = brand != null ? brand : BrandPack.defaults();
        String safeTitle = escapeHtml((reportTitle == null || reportTitle.isBlank())
                ? "SHAFT Allure Report"
                : reportTitle.trim());

        String updated = stripExistingBranding(html);
        updated = replaceTitle(updated, safeTitle);
        String logoDataUri = encodeBrandLogoDataUri(effectiveBrand);
        String logoPattern = effectiveBrand.allureLogoFilePattern();
        if (logoPattern != null && !logoPattern.isBlank() && logoDataUri != null) {
            updated = replaceAllureLogoReferences(updated, logoPattern, logoDataUri);
        }
        String styleBlock = buildBrandStyleBlock(effectiveBrand);
        String bannerBlock = buildBrandBanner(effectiveBrand, safeTitle, logoDataUri);

        updated = injectBeforeTag(updated, "</head>", styleBlock);
        updated = injectAfterBodyOpen(updated, bannerBlock);

        Files.writeString(htmlFile, updated, StandardCharsets.UTF_8);
        return true;
    }

    private static String stripExistingBranding(String html) {
        String cleaned = html.replaceAll("(?is)\\s*<style id=\"shaft-brand-css\">.*?</style>\\s*", "\n");
        return cleaned.replaceAll("(?is)<div id=\"shaft-brand-banner\">.*?</div>\\s*", "");
    }

    /**
     * Zips a single-file Allure HTML report and enforces {@code maxZipBytes} (default {@link #MAX_ZIP_BYTES}).
     */
    public Path zipReport(Path htmlFile, Path zipOut, long maxZipBytes) throws IOException {
        if (!Files.isRegularFile(htmlFile) || Files.isSymbolicLink(htmlFile)) {
            throw new IllegalArgumentException("Cannot zip missing or symlinked report file: " + htmlFile);
        }
        Path parent = zipOut.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String entryName = DashboardJson.fileNameOf(htmlFile);
        if (entryName.isBlank()) {
            entryName = "allure-report.html";
        }
        try (OutputStream fos = Files.newOutputStream(zipOut);
                ZipOutputStream zos = new ZipOutputStream(fos, StandardCharsets.UTF_8);
                InputStream in = Files.newInputStream(htmlFile)) {
            zos.setLevel(Deflater.BEST_COMPRESSION);
            zos.putNextEntry(new ZipEntry(entryName));
            in.transferTo(zos);
            zos.closeEntry();
        }
        long zipSize = Files.size(zipOut);
        if (zipSize > maxZipBytes) {
            Files.deleteIfExists(zipOut);
            throw new IllegalArgumentException(
                    "Branded Allure report zip (" + (zipSize / (1024 * 1024))
                            + " MB) exceeds the " + (maxZipBytes / (1024 * 1024)) + " MB attachment limit");
        }
        return zipOut;
    }

    /**
     * Streams a validated Allure report archive ZIP (single-file HTML or multi-file {@code allure-report}
     * directory) for either the current workspace or a specific {@code target/run-archive/<archiveFolder>}.
     * Auto-builds a branded single-file report from {@code allure-results} when no generated report exists yet.
     *
     * @param repoRoot      repository root directory
     * @param archiveFolder optional run-archive folder name (blank/null for current workspace)
     * @param out           destination stream receiving ZIP bytes
     * @param maxZipBytes   maximum permitted ZIP byte length
     * @return total ZIP bytes written
     * @throws IOException if no report/results exist ({@link NoSuchFileException}) or IO fails
     */
    public static long writeReportArchiveZip(
            Path repoRoot, @Nullable String archiveFolder, OutputStream out, long maxZipBytes) throws IOException {
        return writeReportArchiveZip(repoRoot, archiveFolder, out, maxZipBytes, null);
    }

    /**
     * Streams a safe, canonicalized ZIP archive of the current or archived Allure report, applying any explicit
     * {@code themeConfigPath} branding when auto-building a report from {@code allure-results}.
     */
    public static long writeReportArchiveZip(
            Path repoRoot,
            @Nullable String archiveFolder,
            OutputStream out,
            long maxZipBytes,
            @Nullable Path themeConfigPath)
            throws IOException {
        Objects.requireNonNull(repoRoot, "repoRoot");
        Objects.requireNonNull(out, "out");
        if (maxZipBytes <= 0L) {
            throw new IllegalArgumentException("maxZipBytes must be positive: " + maxZipBytes);
        }
        Path realRoot = repoRoot.toAbsolutePath().normalize().toRealPath();
        Path scopeBase = resolveArchiveScopeBase(realRoot, archiveFolder);
        Path tempBuildDir = null;
        Path tempZip = null;
        try {
            Path reportDir = findExistingReportDir(scopeBase, realRoot, archiveFolder != null && !archiveFolder.isBlank());
            if (reportDir == null) {
                Path resultsDir = findPopulatedResultsDir(scopeBase, realRoot, archiveFolder != null && !archiveFolder.isBlank());
                if (resultsDir == null) {
                    throw new NoSuchFileException(archiveFolder == null || archiveFolder.isBlank()
                            ? "No Allure report or allure-results found in workspace"
                            : "No Allure report or allure-results found in archive: " + archiveFolder);
                }
                tempBuildDir = Files.createTempDirectory("shaft-allure-export-");
                reportDir = buildTempBrandedReport(realRoot, resultsDir, tempBuildDir, themeConfigPath);
            }
            tempZip = Files.createTempFile("shaft-allure-zip-", ".zip");
            long zipBytes = zipValidatedDirectory(reportDir, tempZip, maxZipBytes);
            try (InputStream in = Files.newInputStream(tempZip)) {
                in.transferTo(out);
            }
            return zipBytes;
        } finally {
            if (tempZip != null) {
                Files.deleteIfExists(tempZip);
            }
            if (tempBuildDir != null) {
                deleteRecursivelyQuietly(tempBuildDir);
            }
        }
    }

    private static Path resolveArchiveScopeBase(Path realRoot, @Nullable String archiveFolder) throws IOException {
        if (archiveFolder == null || archiveFolder.isBlank()) {
            return realRoot;
        }
        String clean = validateArchiveFolderName(archiveFolder);
        Path realArchivesRoot = resolveRunArchivesRoot(realRoot, clean);
        Path candidate = realArchivesRoot.resolve(clean).normalize();
        if (!candidate.startsWith(realArchivesRoot)) {
            throw new SecurityException("Archive folder escapes run-archive root: " + clean);
        }
        if (!Files.exists(candidate)) {
            throw new NoSuchFileException("Archive not found: " + clean);
        }
        if (Files.isSymbolicLink(candidate)) {
            throw new SecurityException("Symlinked archive directory rejected: " + clean);
        }
        Path realArchive = candidate.toRealPath();
        if (!realArchive.startsWith(realArchivesRoot) || !Files.isDirectory(realArchive)) {
            throw new SecurityException("Archive directory escapes run-archive root: " + clean);
        }
        return realArchive;
    }

    private static String validateArchiveFolderName(String archiveFolder) {
        String clean = archiveFolder.trim();
        if (clean.indexOf('\0') >= 0
                || clean.contains("/")
                || clean.contains("\\")
                || clean.contains("..")
                || ".".equals(clean)) {
            throw new SecurityException("Rejected unsafe archive folder name: " + clean);
        }
        return clean;
    }

    private static Path resolveRunArchivesRoot(Path realRoot, String clean) throws IOException {
        Path archivesRoot = realRoot.resolve("target/run-archive").normalize();
        if (!archivesRoot.startsWith(realRoot)) {
            throw new SecurityException("Archive base escapes repository root");
        }
        if (Files.isSymbolicLink(archivesRoot)) {
            throw new SecurityException("Symlinked run-archive root rejected");
        }
        if (!Files.isDirectory(archivesRoot)) {
            throw new NoSuchFileException("Archive not found: " + clean);
        }
        Path realArchivesRoot = archivesRoot.toRealPath();
        if (!realArchivesRoot.startsWith(realRoot)) {
            throw new SecurityException("Archive base escapes repository root");
        }
        return realArchivesRoot;
    }

    private static @Nullable Path findExistingReportDir(Path scopeBase, Path realRoot, boolean isArchive)
            throws IOException {
        List<Path> candidates = isArchive
                ? List.of(scopeBase.resolve("allure-report"), scopeBase.resolve("allure-report-single"))
                : List.of(
                        scopeBase.resolve("target/allure-report"),
                        scopeBase.resolve("target/allure-report-single"),
                        scopeBase.resolve("allure-report"));
        for (Path cand : candidates) {
            Path norm = cand.normalize();
            if (!norm.startsWith(scopeBase)) {
                throw new SecurityException("Allure report path escapes scope base");
            }
            if (!Files.exists(norm)) {
                continue;
            }
            if (Files.isSymbolicLink(norm)) {
                throw new SecurityException("Symlinked Allure report directory rejected: " + norm.getFileName());
            }
            Path realDir = norm.toRealPath();
            if (!realDir.startsWith(realRoot) || !realDir.startsWith(scopeBase)) {
                throw new SecurityException("Allure report directory escapes repository root");
            }
            if (Files.isDirectory(realDir) && hasRegularFiles(realDir)) {
                return realDir;
            }
        }
        return null;
    }

    private static @Nullable Path findPopulatedResultsDir(Path scopeBase, Path realRoot, boolean isArchive)
            throws IOException {
        List<Path> candidates = isArchive
                ? List.of(scopeBase.resolve("allure-results"))
                : List.of(scopeBase.resolve("target/allure-results"), scopeBase.resolve("allure-results"));
        for (Path cand : candidates) {
            Path norm = cand.normalize();
            if (!norm.startsWith(scopeBase)) {
                throw new SecurityException("Allure results path escapes scope base");
            }
            if (!Files.exists(norm)) {
                continue;
            }
            if (Files.isSymbolicLink(norm)) {
                throw new SecurityException("Symlinked allure-results directory rejected");
            }
            Path realDir = norm.toRealPath();
            if (!realDir.startsWith(realRoot) || !realDir.startsWith(scopeBase)) {
                throw new SecurityException("Allure results directory escapes repository root");
            }
            if (Files.isDirectory(realDir) && hasRegularFiles(realDir)) {
                return realDir;
            }
        }
        return null;
    }

    private static boolean hasRegularFiles(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.anyMatch(p -> !p.equals(dir) && !Files.isSymbolicLink(p) && Files.isRegularFile(p));
        }
    }

    private static Path buildTempBrandedReport(
            Path realRoot, Path resultsDir, Path tempBuildDir, @Nullable Path themeConfigPath) throws IOException {
        AllureBatchReportHelper.BatchReportResult batch =
                AllureBatchReportHelper.generateFromDirs(List.of(resultsDir), tempBuildDir, true);
        Path reportFile = batch.reportFile();
        if (reportFile == null || !Files.isRegularFile(reportFile)) {
            throw new NoSuchFileException("Unable to generate Allure report from allure-results");
        }
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(realRoot, themeConfigPath);
        String title = cfg.brand().title() != null
                ? cfg.brand().title() + " — Allure Report"
                : cfg.projectName() + " — Allure Report";
        new AllureBrander(realRoot).applyBranding(reportFile, cfg.brand(), title);
        return tempBuildDir.toRealPath();
    }

    private static long zipValidatedDirectory(Path sourceDir, Path zipOut, long maxZipBytes) throws IOException {
        Path realBase = sourceDir.toRealPath();
        int fileCount = 0;
        try (OutputStream rawFos = Files.newOutputStream(zipOut);
                OutputStream fos = boundedOutputStream(rawFos, maxZipBytes);
                ZipOutputStream zos = new ZipOutputStream(fos, StandardCharsets.UTF_8);
                Stream<Path> walk = Files.walk(realBase)) {
            zos.setLevel(Deflater.BEST_COMPRESSION);
            List<Path> sorted = walk.sorted().toList();
            for (Path p : sorted) {
                if (p.equals(realBase)) {
                    continue;
                }
                if (Files.isSymbolicLink(p)) {
                    throw new SecurityException("Symlink rejected inside Allure report: " + p.getFileName());
                }
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                Path realFile = p.toRealPath();
                if (!realFile.startsWith(realBase)) {
                    throw new SecurityException("Allure report file escapes report base: " + p.getFileName());
                }
                String entryName = normalizeZipEntryPath(realBase.relativize(realFile));
                zos.putNextEntry(new ZipEntry(entryName));
                try (InputStream in = Files.newInputStream(realFile)) {
                    in.transferTo(zos);
                }
                zos.closeEntry();
                fileCount++;
            }
        } catch (IllegalArgumentException e) {
            Files.deleteIfExists(zipOut);
            throw e;
        }
        if (fileCount == 0) {
            Files.deleteIfExists(zipOut);
            throw new NoSuchFileException("Allure report directory contains no regular files");
        }
        long zipSize = Files.size(zipOut);
        if (zipSize > maxZipBytes) {
            Files.deleteIfExists(zipOut);
            throw new IllegalArgumentException(
                    "Allure report zip (" + zipSize + " bytes) exceeds the " + maxZipBytes + " byte limit");
        }
        return zipSize;
    }

    private static OutputStream boundedOutputStream(OutputStream delegate, long maxBytes) {
        return new OutputStream() {
            private long written;

            @Override
            public void write(int b) throws IOException {
                checkCapacity(1);
                delegate.write(b);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                checkCapacity(len);
                delegate.write(b, off, len);
            }

            @Override
            public void flush() throws IOException {
                delegate.flush();
            }

            @Override
            public void close() throws IOException {
                delegate.close();
            }

            private void checkCapacity(long add) {
                written += add;
                if (written > maxBytes) {
                    throw new IllegalArgumentException(
                            "Allure report zip exceeds the " + maxBytes + " byte limit");
                }
            }
        };
    }

    private static String normalizeZipEntryPath(Path relativePath) {
        String rel = relativePath.toString().replace('\\', '/');
        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        if (rel.isEmpty() || "..".equals(rel) || rel.startsWith("../") || rel.contains("/../") || rel.endsWith("/..")) {
            throw new SecurityException("Invalid normalized ZIP entry path: " + rel);
        }
        return rel;
    }

    private static void deleteRecursivelyQuietly(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort cleanup of temp directory.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup of temp directory.
        }
    }

    private String buildBrandStyleBlock(BrandPack brand) throws IOException {
        String customCss = "";
        Path cssPath = brand.allureCssPath();
        if (cssPath != null && Files.isRegularFile(cssPath) && !Files.isSymbolicLink(cssPath)
                && Files.size(cssPath) <= MAX_BRAND_CSS_BYTES) {
            customCss = Files.readString(cssPath, StandardCharsets.UTF_8)
                    .replaceAll("(?i)</style", "<\\\\/style") + "\n";
        }
        String accent = brand.accentColor();
        String lightBannerBg = brand.headerStartColor() != null ? brand.headerStartColor() : "#00335C";
        String darkBannerBg = brand.darkHeaderStartColor() != null ? brand.darkHeaderStartColor() : "#0F172A";
        String template = "\n<style id=\"shaft-brand-css\">\n"
                + ":root { --shaft-brand-accent: __ACCENT__; --shaft-brand-link: #005596; }\n"
                + "#shaft-brand-banner { box-sizing:border-box; display:flex; align-items:center; flex-wrap:wrap; "
                + "gap:12px; max-width:100%; padding:10px 18px; "
                + "background:__BANNER_BG__; color:#FFFFFF; border-bottom:3px solid __ACCENT__; "
                + "font-family:'Caliber Text','IBM Plex Sans','Lato','Inter',-apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif; "
                + "font-synthesis:none; font-size:14px; font-weight:600; }\n"
                + "@media (prefers-color-scheme: dark) { :root:not([data-theme=\"light\"]) { --shaft-brand-link:#38BDF8; } "
                + ":root:not([data-theme=\"light\"]) #shaft-brand-banner { "
                + "background:__DARK_BANNER_BG__; border-bottom-color:#64748B; } }\n"
                + ":root[data-theme=\"dark\"] { --shaft-brand-link:#38BDF8; }\n"
                + ":root[data-theme=\"dark\"] #shaft-brand-banner { background:__DARK_BANNER_BG__; border-bottom-color:#64748B; }\n"
                + "#shaft-brand-banner img { height:28px; width:auto; border-radius:4px; "
                + "background:#FFFFFF; padding:2px; }\n"
                + "#shaft-brand-banner span { min-width:0; overflow-wrap:anywhere; }\n"
                + "@keyframes caliberConfirmPulse { 0% { transform:scale(0.97); opacity:0.85; } "
                + "60% { transform:scale(1.02); opacity:1; } 100% { transform:scale(1); opacity:1; } }\n"
                + "@keyframes caliberOpticalIconSwap { 0% { opacity:0; transform:scale(0.9); } "
                + "100% { opacity:1; transform:scale(1); } }\n"
                + ".caliber-confirm-pulse { animation:caliberConfirmPulse 220ms cubic-bezier(0.22,1,0.36,1) both; }\n"
                + ".caliber-optical-icon-swap { animation:caliberOpticalIconSwap 180ms cubic-bezier(0.22,1,0.36,1) both; }\n"
                + "@media (prefers-reduced-motion: reduce) { #shaft-brand-banner, #shaft-brand-banner *, "
                + ".caliber-confirm-pulse, .caliber-optical-icon-swap { animation-duration:0ms !important; "
                + "animation-iteration-count:1 !important; transition-duration:0ms !important; } }\n"
                + "__CUSTOM_CSS__"
                + "</style>\n";
        return template
                .replace("__ACCENT__", accent)
                .replace("__BANNER_BG__", lightBannerBg)
                .replace("__DARK_BANNER_BG__", darkBannerBg)
                .replace("__CUSTOM_CSS__", customCss);
    }

    private static @Nullable String encodeBrandLogoDataUri(BrandPack brand) throws IOException {
        Path logo = brand.logoPath();
        String mime = brand.logoMimeType();
        if (logo != null && mime != null && Files.isRegularFile(logo) && !Files.isSymbolicLink(logo)
                && Files.size(logo) <= MAX_BRAND_LOGO_BYTES) {
            String b64 = Base64.getEncoder().encodeToString(Files.readAllBytes(logo));
            return "data:" + mime + ";base64," + b64;
        }
        return null;
    }

    private String buildBrandBanner(BrandPack brand, String safeTitle, @Nullable String logoDataUri) {
        String logoTag = logoDataUri != null
                ? "<img src=\"" + logoDataUri + "\" alt=\"Brand Logo\">"
                : "";
        return "<div id=\"shaft-brand-banner\">__LOGO__<span>__TITLE__</span></div>"
                .replace("__LOGO__", logoTag)
                .replace("__TITLE__", safeTitle);
    }

    static String replaceAllureLogoReferences(String html, String patternText, String dataUri) {
        String trimmed = patternText.trim();
        if (trimmed.isEmpty() || trimmed.length() > 160) {
            return html;
        }
        Pattern compiled;
        try {
            compiled = Pattern.compile(trimmed);
        } catch (PatternSyntaxException e) {
            compiled = Pattern.compile(Pattern.quote(trimmed));
        }
        Matcher matcher = compiled.matcher(html);
        if (!matcher.find()) {
            return html;
        }
        StringBuilder out = new StringBuilder(html.length() + dataUri.length());
        int cursor = 0;
        do {
            int matchStart = matcher.start();
            int matchEnd = matcher.end();
            if (matchEnd <= matchStart) {
                continue;
            }
            int replaceStart = expandRelativePathPrefix(html, matchStart, cursor);
            if (replaceStart < cursor) {
                replaceStart = matchStart;
            }
            out.append(html, cursor, replaceStart).append(dataUri);
            cursor = matchEnd;
        } while (matcher.find());
        out.append(html, cursor, html.length());
        return out.toString();
    }

    private static int expandRelativePathPrefix(String html, int matchStart, int minIndex) {
        int i = matchStart;
        while (i > minIndex && isRelativePathChar(html.charAt(i - 1))) {
            i--;
        }
        if (i == matchStart) {
            return matchStart;
        }
        if (html.charAt(matchStart - 1) != '/') {
            return matchStart;
        }
        if (i > minIndex) {
            char before = html.charAt(i - 1);
            if (before != '"' && before != '\'' && before != '(' && before != '=') {
                return matchStart;
            }
        }
        return i;
    }

    private static boolean isRelativePathChar(char c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == '.' || c == '/';
    }

    private static String replaceTitle(String html, String safeTitle) {
        String lower = html.toLowerCase(Locale.ROOT);
        int start = lower.indexOf("<title>");
        int end = lower.indexOf("</title>");
        if (start >= 0 && end > start) {
            return html.substring(0, start + "<title>".length()) + safeTitle + html.substring(end);
        }
        return injectBeforeTag(html, "</head>", "<title>" + safeTitle + "</title>");
    }

    private static String injectBeforeTag(String html, String tag, String snippet) {
        String lower = html.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf(tag.toLowerCase(Locale.ROOT));
        if (idx >= 0) {
            return html.substring(0, idx) + snippet + html.substring(idx);
        }
        return snippet + html;
    }

    private static String injectAfterBodyOpen(String html, String snippet) {
        String lower = html.toLowerCase(Locale.ROOT);
        int bodyIdx = lower.indexOf("<body");
        if (bodyIdx >= 0) {
            int close = html.indexOf('>', bodyIdx);
            if (close >= 0) {
                return html.substring(0, close + 1) + snippet + html.substring(close + 1);
            }
        }
        return html + snippet;
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
