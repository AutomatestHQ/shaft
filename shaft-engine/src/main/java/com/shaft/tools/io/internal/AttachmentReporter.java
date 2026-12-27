package com.shaft.tools.io.internal;

import com.epam.reportportal.service.ReportPortal;
import com.google.common.io.Files;
import com.shaft.properties.internal.Properties;
import io.qameta.allure.Allure;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Internal utility class responsible for attaching test artifacts (screenshots, recordings,
 * GIFs, data files, page snapshots, etc.) to the Allure report and optionally to ReportPortal.
 *
 * <p>Attachment routing is driven by the {@code attachmentType} / {@code attachmentName} strings
 * using a {@link java.util.LinkedHashMap} of named handlers registered in the static initialiser.
 * New content types can be supported by adding entries to {@code attachmentHandlers}.
 *
 * <p>This class is not intended for direct use in test code; it is invoked by
 * {@link com.shaft.tools.io.internal.ReportManagerHelper}.
 */
public class AttachmentReporter {
    private static final AttachmentFormat DEFAULT_FORMAT = new AttachmentFormat("text/plain", ".txt");
    private static final LinkedHashMap<String, BiConsumer<String, ByteArrayOutputStream>> attachmentHandlers = new LinkedHashMap<>();
    private static final LinkedHashMap<String, AttachmentFormat> attachmentFormats = new LinkedHashMap<>();
    private static final Set<Path> REPORT_PORTAL_DEFERRED_FILES = ConcurrentHashMap.newKeySet();
    private static final String ALLURE_HTML_FIT_STYLE = """
            <style id="shaft-allure-html-fit">
              html, body {
                width: 100%;
                max-width: 100%;
                min-width: 0;
                overflow-x: hidden;
              }
              body { margin: 0; }
              *, *::before, *::after { box-sizing: border-box; }
              img, video, svg, canvas {
                max-width: 100%;
                height: auto;
              }
              iframe { max-width: 100%; }
              table {
                width: 100%;
                max-width: 100%;
                table-layout: fixed;
                border-collapse: collapse;
              }
              th, td {
                overflow-wrap: anywhere;
                word-break: break-word;
              }
              pre, code {
                max-width: 100%;
                white-space: pre-wrap;
                overflow-wrap: anywhere;
                word-break: break-word;
              }
            </style>
            """;

    /**
     * This is a utility class and cannot be instantiated.
     *
     * @throws IllegalStateException always
     */
    private AttachmentReporter() {
        throw new IllegalStateException("Utility class");
    }

    static {
        attachmentHandlers.put("screenshot", AttachmentReporter::handleScreenshot);
        attachmentHandlers.put("jpeg", AttachmentReporter::handleJpeg);
        attachmentHandlers.put("webp", AttachmentReporter::handleWebp);
        attachmentHandlers.put("recording", AttachmentReporter::handleRecording);
        attachmentHandlers.put("gif", AttachmentReporter::handleGif);
        attachmentHandlers.put("csv", AttachmentReporter::handleCsv);
        attachmentHandlers.put("xml", AttachmentReporter::handleXml);
        attachmentHandlers.put("excel", AttachmentReporter::handleExcel);
        attachmentHandlers.put("docx", AttachmentReporter::handleDocx);
        attachmentHandlers.put("pptx", AttachmentReporter::handlePptx);
        attachmentHandlers.put("json", AttachmentReporter::handleJson);
        attachmentHandlers.put("yaml", AttachmentReporter::handleYaml);
        attachmentHandlers.put("markdown", AttachmentReporter::handleMarkdown);
        attachmentHandlers.put("har", AttachmentReporter::handleHar);
        attachmentHandlers.put("pdf", AttachmentReporter::handlePdf);
        attachmentHandlers.put("properties", AttachmentReporter::handleProperties);
        attachmentHandlers.put("link", AttachmentReporter::handleLink);
        attachmentHandlers.put("engine logs", AttachmentReporter::handleEngineLogs);
        attachmentHandlers.put("page snapshot", AttachmentReporter::handlePageSnapshot);
        attachmentHandlers.put("html", AttachmentReporter::handleHtml);
        attachmentHandlers.put("zip", AttachmentReporter::handleZip);
        attachmentHandlers.put("binary", AttachmentReporter::handleBinary);
        attachmentHandlers.put("default", AttachmentReporter::handleDefault);

        attachmentFormats.put("screenshot", new AttachmentFormat("image/png", ".png"));
        attachmentFormats.put("jpeg", new AttachmentFormat("image/jpeg", ".jpg"));
        attachmentFormats.put("webp", new AttachmentFormat("image/webp", ".webp"));
        attachmentFormats.put("recording", new AttachmentFormat("video/mp4", ".mp4"));
        attachmentFormats.put("gif", new AttachmentFormat("image/gif", ".gif"));
        attachmentFormats.put("csv", new AttachmentFormat("text/csv", ".csv"));
        attachmentFormats.put("xml", new AttachmentFormat("text/xml", ".xml"));
        attachmentFormats.put("excel", new AttachmentFormat("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", ".xlsx"));
        attachmentFormats.put("docx", new AttachmentFormat("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ".docx"));
        attachmentFormats.put("pptx", new AttachmentFormat("application/vnd.openxmlformats-officedocument.presentationml.presentation", ".pptx"));
        attachmentFormats.put("json", new AttachmentFormat("application/json", ".json"));
        attachmentFormats.put("yaml", new AttachmentFormat("application/yaml", ".yaml"));
        attachmentFormats.put("markdown", new AttachmentFormat("text/markdown", ".md"));
        attachmentFormats.put("har", new AttachmentFormat("application/json", ".har"));
        attachmentFormats.put("pdf", new AttachmentFormat("application/pdf", ".pdf"));
        attachmentFormats.put("properties", new AttachmentFormat("text/plain", ".properties"));
        attachmentFormats.put("link", new AttachmentFormat("text/uri-list", ".uri"));
        attachmentFormats.put("engine logs", new AttachmentFormat("text/plain", ".txt"));
        attachmentFormats.put("page snapshot", new AttachmentFormat("multipart/related", ".mhtml"));
        attachmentFormats.put("html", new AttachmentFormat("text/html", ".html"));
        attachmentFormats.put("zip", new AttachmentFormat("application/zip", ".zip"));
        attachmentFormats.put("binary", new AttachmentFormat("application/octet-stream", ".bin"));
        attachmentFormats.put("default", new AttachmentFormat("text/plain", ".txt"));
    }

    private record AttachmentFormat(String contentType, String fileExtension) {
    }

    private static void handleScreenshot(String desc, ByteArrayOutputStream content) {
        attachCompressedImage(desc, "image/png", content, ".png");
    }

    private static void handleJpeg(String desc, ByteArrayOutputStream content) {
        attachCompressedImage(desc, "image/jpeg", content, ".jpg");
    }

    private static void handleWebp(String desc, ByteArrayOutputStream content) {
        attachCompressedImage(desc, "image/webp", content, ".webp");
    }

    private static void attachCompressedImage(String desc, String mime, ByteArrayOutputStream content, String ext) {
        var comp = ReportScreenshotCompressor.compressIfEnabled(content == null ? new byte[0] : content.toByteArray(), mime, ext);
        ByteArrayOutputStream out = new ByteArrayOutputStream(comp.bytes().length);
        out.writeBytes(comp.bytes());
        attachFileBased(desc, comp.contentType(), out, comp.fileExtension());
    }

    private static void handleRecording(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "video/mp4", content, ".mp4");
    }

    private static void handleGif(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "image/gif", content, ".gif");
    }

    private static void handleCsv(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "text/csv", content, ".csv");
    }

    private static void handleXml(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "text/xml", content, ".xml");
    }

    @SuppressWarnings("SpellCheckingInspection")
    private static void handleExcel(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", content, ".xlsx");
    }

    private static void handleDocx(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", content, ".docx");
    }

    private static void handlePptx(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "application/vnd.openxmlformats-officedocument.presentationml.presentation", content, ".pptx");
    }

    private static void handleJson(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "application/json", content, ".json");
    }

    private static void handleYaml(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "application/yaml", content, ".yaml");
    }

    private static void handleMarkdown(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "text/markdown", content, ".md");
    }

    private static void handleHar(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "application/json", content, ".har");
    }

    private static void handlePdf(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "application/pdf", content, ".pdf");
    }

    private static void handleProperties(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "text/plain", content, ".properties");
    }

    private static void handleLink(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "text/uri-list", content, ".uri");
    }

    private static void handleEngineLogs(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "text/plain", content, ".txt");
    }

    private static void handlePageSnapshot(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "multipart/related", content, ".mhtml");
    }

    private static void handleHtml(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "text/html", fitHtmlForAllure(content), ".html");
    }

    private static void handleZip(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "application/zip", content, ".zip");
    }

    private static void handleBinary(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "application/octet-stream", content, ".bin");
    }

    private static void handleDefault(String attachmentDescription, ByteArrayOutputStream content) {
        attachFileBased(attachmentDescription, "text/plain", content, ".txt");
    }

    private static void attachFileBased(String attachmentDescription, String contentType, ByteArrayOutputStream content, String fileExtension) {
        AllureAttachments.add(attachmentDescription, contentType, new ByteArrayInputStream(content.toByteArray()), fileExtension);
        ReportContext.recordAttachment(attachmentDescription, contentType, fileExtension, "", content.size());
        if (TestFrameworkBridge.isReportPortalEnabled()) {
            File file = null;
            try {
                file = File.createTempFile("rp-test", fileExtension);
                Files.write(content.toByteArray(), file);
                ReportPortal.emitLog(attachmentDescription, "INFO", Calendar.getInstance().getTime(), file);
            } catch (Exception e) {
                ReportManagerHelper.logDiscrete(e);
            } finally {
                if (file != null) {
                    if (!file.delete()) {
                        file.deleteOnExit();
                    }
                }
            }
        }
    }

    private static void attachFileBased(String attachmentDescription, AttachmentFormat attachmentFormat, Path contentPath) {
        try (InputStream content = java.nio.file.Files.newInputStream(contentPath)) {
            AllureAttachments.add(attachmentDescription, attachmentFormat.contentType(), content, attachmentFormat.fileExtension());
            ReportContext.recordAttachment(attachmentDescription, attachmentFormat.contentType(),
                    attachmentFormat.fileExtension(), "", java.nio.file.Files.size(contentPath));
            if (TestFrameworkBridge.isReportPortalEnabled()) {
                Path reportPortalCopy = null;
                try {
                    reportPortalCopy = java.nio.file.Files.createTempFile("shaft-reportportal-",
                            attachmentFormat.fileExtension());
                    REPORT_PORTAL_DEFERRED_FILES.add(reportPortalCopy);
                    reportPortalCopy.toFile().deleteOnExit();
                    java.nio.file.Files.copy(contentPath, reportPortalCopy,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    ReportPortal.emitLog(attachmentDescription, "INFO", Calendar.getInstance().getTime(),
                            reportPortalCopy.toFile());
                } catch (Exception exception) {
                    cleanupReportPortalFile(reportPortalCopy);
                    throw exception;
                }
            }
        } catch (Exception e) {
            ReportManagerHelper.logDiscrete(e);
        }
    }

    /** Deletes file-backed copies after ReportPortal's launch-finishing boundary has drained logs. */
    public static void cleanupReportPortalDeferredFiles() {
        for (Path path : java.util.List.copyOf(REPORT_PORTAL_DEFERRED_FILES)) {
            cleanupReportPortalFile(path);
        }
    }

    private static void cleanupReportPortalFile(Path path) {
        if (path == null) {
            return;
        }
        try {
            java.nio.file.Files.deleteIfExists(path);
            REPORT_PORTAL_DEFERRED_FILES.remove(path);
        } catch (Exception exception) {
            path.toFile().deleteOnExit();
            ReportManagerHelper.logDiscrete(exception);
        }
    }

    /**
     * Attaches the given content to the Allure report (and ReportPortal if enabled),
     * automatically selecting the correct MIME type and file extension based on the
     * attachment type and name strings.
     *
     * <p>The {@code attachmentType} string is matched (case-insensitively) against known keywords
     * such as {@code "screenshot"}, {@code "gif"}, {@code "json"}, {@code "xml"}, etc.
     * For unrecognised types the {@code "default"} handler is used, which attaches the raw bytes
     * without a declared MIME type.
     *
     * <p>Example:
     * <pre>{@code
     * AttachmentReporter.attachBasedOnFileType(
     *     "screenshot",
     *     "Home page screenshot",
     *     screenshotOutputStream,
     *     "Screenshot after login"
     * );
     * }</pre>
     *
     * @param attachmentType        a string describing the content category (e.g. {@code "screenshot"},
     *                              {@code "json"}, {@code "page snapshot"})
     * @param attachmentName        the file or data name, also inspected for type inference
     *                              (e.g. {@code "response.xml"})
     * @param attachmentContent     the raw content to attach as a {@link java.io.ByteArrayOutputStream}
     * @param attachmentDescription the human-readable label shown in the Allure report attachment panel
     */
    public static void attachBasedOnFileType(String attachmentType, String attachmentName,
                                             ByteArrayOutputStream attachmentContent, String attachmentDescription) {
        // Get the appropriate handler based on the attachment type, or use the default handler(resilient in case any changes were to be made to getAttachmentCase)
        BiConsumer<String, ByteArrayOutputStream> handler = attachmentHandlers.getOrDefault(getAttachmentCase(attachmentType, attachmentName), AttachmentReporter::handleDefault);
        // Call the handler with the provided parameters
        handler.accept(attachmentDescription, attachmentContent);
    }

    /**
     * Attaches an already materialized file to Allure without copying the whole file into memory first.
     *
     * @param attachmentType        a string describing the content category
     * @param attachmentName        the file or data name, also inspected for type inference
     * @param attachmentContentPath the file to attach
     * @param attachmentDescription the human-readable label shown in the Allure report attachment panel
     */
    public static void attachBasedOnFileType(String attachmentType, String attachmentName,
                                             Path attachmentContentPath, String attachmentDescription) {
        String attachmentCase = getAttachmentCase(attachmentType, attachmentName);
        if ("html".equals(attachmentCase)) {
            try {
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                java.nio.file.Files.copy(attachmentContentPath, content);
                handleHtml(attachmentDescription, content);
            } catch (Exception e) {
                ReportManagerHelper.logDiscrete(e);
            }
            return;
        }
        if (ReportScreenshotCompressor.isCompressibleCase(attachmentCase)
                && Properties.visuals.screenshotParamsCompressBeforeAttach()) {
            try {
                long size = java.nio.file.Files.size(attachmentContentPath);
                if (size >= ReportScreenshotCompressor.MIN_COMPRESS_BYTES && size <= 64L * 1024L * 1024L) {
                    AttachmentFormat fmt = attachmentFormats.get(attachmentCase);
                    ByteArrayOutputStream buf = new ByteArrayOutputStream((int) size);
                    java.nio.file.Files.copy(attachmentContentPath, buf);
                    attachCompressedImage(attachmentDescription, fmt.contentType(), buf, fmt.fileExtension());
                    return;
                }
            } catch (Exception e) {
                ReportManagerHelper.logDiscrete(e);
            }
        }
        AttachmentFormat attachmentFormat = attachmentFormats.getOrDefault(attachmentCase, DEFAULT_FORMAT);
        if (ReportScreenshotCompressor.isCompressibleCase(attachmentCase)) {
            attachmentFormat = sniffImageHeaderFormat(attachmentContentPath, attachmentFormat);
        }
        attachFileBased(attachmentDescription, attachmentFormat, attachmentContentPath);
    }

    private static AttachmentFormat sniffImageHeaderFormat(Path contentPath, AttachmentFormat fallback) {
        try (InputStream in = java.nio.file.Files.newInputStream(contentPath)) {
            byte[] header = in.readNBytes(12);
            String sniffedMime = ReportScreenshotCompressor.sniffImageContentType(header);
            if (sniffedMime != null) {
                return new AttachmentFormat(sniffedMime, ReportScreenshotCompressor.extForMime(sniffedMime));
            }
        } catch (Exception e) {
            ReportManagerHelper.logDiscrete(e);
        }
        return fallback;
    }

    private static ByteArrayOutputStream fitHtmlForAllure(ByteArrayOutputStream content) {
        String html = new String(content.toByteArray(), StandardCharsets.UTF_8);
        if (!html.contains("shaft-allure-html-fit")) {
            html = injectAllureHtmlFitStyle(html);
        }
        ByteArrayOutputStream fitted = new ByteArrayOutputStream();
        fitted.writeBytes(html.getBytes(StandardCharsets.UTF_8));
        return fitted;
    }

    private static String injectAllureHtmlFitStyle(String html) {
        String normalized = html.toLowerCase(Locale.ROOT);
        int headEnd = normalized.indexOf("</head>");
        if (headEnd >= 0) {
            return html.substring(0, headEnd) + ALLURE_HTML_FIT_STYLE + html.substring(headEnd);
        }
        int bodyStart = normalized.indexOf("<body");
        if (bodyStart >= 0) {
            return html.substring(0, bodyStart)
                    + "<head>\n" + ALLURE_HTML_FIT_STYLE + "</head>\n"
                    + html.substring(bodyStart);
        }
        return ALLURE_HTML_FIT_STYLE + html;
    }

    private record AttachmentCaseRule(String label, boolean wordMatch, List<String> terms) {
        boolean matches(String combined) {
            String[] values = terms.toArray(String[]::new);
            return wordMatch ? containsWord(combined, values) : containsAny(combined, values);
        }
    }

    private static final List<AttachmentCaseRule> ATTACHMENT_CASE_RULES = List.of(
            new AttachmentCaseRule("screenshot", false, List.of("screenshot", "png", "image/png", "playwright screenshot")),
            new AttachmentCaseRule("jpeg", false, List.of("jpeg", "jpg", "image/jpeg")),
            new AttachmentCaseRule("webp", false, List.of("webp", "image/webp")),
            new AttachmentCaseRule("gif", false, List.of("gif", "animated gif", "image/gif")),
            new AttachmentCaseRule("recording", false, List.of("recording", "video", "mp4", "video/mp4")),
            new AttachmentCaseRule("har", false, List.of("har", "network.har")),
            new AttachmentCaseRule("json", false, List.of("json", "application/json")),
            new AttachmentCaseRule("xml", false, List.of("xml", "text/xml", "application/xml")),
            new AttachmentCaseRule("csv", false, List.of("csv", "text/csv")),
            new AttachmentCaseRule("yaml", false, List.of("yaml", "yml", "application/yaml")),
            new AttachmentCaseRule("markdown", false, List.of("markdown", "text/markdown")),
            new AttachmentCaseRule("pdf", false, List.of("pdf", "application/pdf")),
            new AttachmentCaseRule("excel", false, List.of("excel", "xlsx")),
            new AttachmentCaseRule("docx", false, List.of("docx")),
            new AttachmentCaseRule("pptx", false, List.of("pptx")),
            new AttachmentCaseRule("html", false, List.of("html", "text/html")),
            new AttachmentCaseRule("page snapshot", false, List.of("page snapshot", "mhtml")),
            new AttachmentCaseRule("link", false, List.of("link", "uri", "text/uri-list")),
            new AttachmentCaseRule("engine logs", false, List.of("engine logs")),
            new AttachmentCaseRule("zip", false, List.of("zip", "trace", "diagnostics", "application/zip")),
            new AttachmentCaseRule("binary", true, List.of("octet-stream", "binary")),
            new AttachmentCaseRule("properties", false, List.of("properties")));

    private static String getAttachmentCase(String attachmentType, String attachmentName) {
        String type = value(attachmentType).toLowerCase(Locale.ROOT);
        String name = value(attachmentName).toLowerCase(Locale.ROOT);
        String extensionCase = caseFromExtension(name);
        if (!extensionCase.isBlank()) {
            return extensionCase;
        }
        String combined = type + " " + name;
        for (AttachmentCaseRule rule : ATTACHMENT_CASE_RULES) {
            if (rule.matches(combined)) return rule.label();
        }
        return "default";
    }

    private static final Map<String, String> EXTENSION_CASES = Map.ofEntries(
            Map.entry(".gif", "gif"),
            Map.entry(".mp4", "recording"),
            Map.entry(".har", "har"),
            Map.entry(".json", "json"),
            Map.entry(".xml", "xml"),
            Map.entry(".csv", "csv"),
            Map.entry(".yaml", "yaml"),
            Map.entry(".yml", "yaml"),
            Map.entry(".md", "markdown"),
            Map.entry(".pdf", "pdf"),
            Map.entry(".xlsx", "excel"),
            Map.entry(".docx", "docx"),
            Map.entry(".pptx", "pptx"),
            Map.entry(".html", "html"),
            Map.entry(".htm", "html"),
            Map.entry(".mhtml", "page snapshot"),
            Map.entry(".uri", "link"),
            Map.entry(".zip", "zip"),
            Map.entry(".properties", "properties"));

    private static String caseFromExtension(String attachmentName) {
        if (ReportScreenshotCompressor.hasScreenshotExtension(attachmentName)) {
            return ReportScreenshotCompressor.caseForImagePath(attachmentName);
        }
        int dot = attachmentName.lastIndexOf('.');
        return dot < 0 ? "" : EXTENSION_CASES.getOrDefault(attachmentName.substring(dot), "");
    }

    private static boolean containsAny(String value, String... tokens) {
        for (String token : tokens) {
            if (value.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Like {@link #containsAny}, but requires each token to appear as a whole word/segment
     * (word-boundary match) rather than as a raw substring, so a user-supplied type/name that
     * merely contains the token inside a larger word (e.g. {@code "unknownBinaryType"} containing
     * {@code "binary"}) does not self-match.
     */
    private static boolean containsWord(String value, String... tokens) {
        for (String token : tokens) {
            if (Pattern.compile("\\b" + Pattern.quote(token) + "\\b").matcher(value).find()) {
                return true;
            }
        }
        return false;
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }

}
