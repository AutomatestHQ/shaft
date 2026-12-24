package com.shaft.doctor.shard;

import com.shaft.doctor.model.ExecutionIntelligence;
import com.shaft.tools.internal.support.ReportHtmlTheme;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

/**
 * Merges N per-shard blobs (raw Allure results + optional traces + optional doctor
 * {@code ExecutionIntelligence}) produced by independent {@code -Dshaft.shard=N/M} runs into one
 * Allure result set plus a timeline "speedboard" HTML and a cross-shard flaky-clustering summary.
 *
 * <p>Merging raw Allure results is simple file union: every {@code *-result.json}/
 * {@code *-container.json}/attachment file is already independently UUID-named by the Allure
 * writer, so shards never collide on filename and the merge is a plain copy, not a JSON-level
 * merge. Flaky clustering groups merged results by {@code fullName} and flags any test observed
 * with both a passed and a failed/broken outcome across the merged set -- Playwright's
 * {@code merge-reports} has no equivalent failure intelligence.
 */
public final class ShardMerger {
    private static final ObjectMapper JSON = new JsonMapper();

    private ShardMerger() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Merges the given shard blob directories into {@code outputDirectory}.
     *
     * @param shardRoots shard blob root directories, in merge order
     * @param outputDirectory destination directory; created if absent
     * @return merge outcome (paths, counts, flaky clusters, warnings)
     */
    public static MergedReport merge(List<Path> shardRoots, Path outputDirectory) {
        Path output = outputDirectory.toAbsolutePath().normalize();
        Path mergedAllureResults = output.resolve("allure-results");
        Path mergedTraces = output.resolve("shaft-traces");
        List<String> warnings = new ArrayList<>();
        List<AllureResultSummary> allResults = new ArrayList<>();
        List<ShardIntelligence> shardIntelligence = new ArrayList<>();

        try {
            Files.createDirectories(mergedAllureResults);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not create merged Allure results directory.", exception);
        }

        int shardCount = 0;
        for (Path shardRoot : shardRoots) {
            ShardBlob blob = ShardBlob.of(shardRoot);
            if (!Files.isDirectory(blob.root())) {
                warnings.add("Shard blob does not exist, skipped: " + blob.root());
                continue;
            }
            shardCount++;
            Path rootFileName = blob.root().getFileName();
            String shardId = rootFileName == null ? blob.root().toString() : rootFileName.toString();
            allResults.addAll(copyAllureResults(blob, shardId, mergedAllureResults, warnings));
            copyTraces(blob, shardId, mergedTraces, warnings);
            readShardIntelligence(blob, shardId, warnings).ifPresent(shardIntelligence::add);
        }

        Map<String, List<AllureResultSummary>> byFullName = new LinkedHashMap<>();
        for (AllureResultSummary result : allResults) {
            byFullName.computeIfAbsent(result.fullName(), key -> new ArrayList<>()).add(result);
        }
        List<FlakyCluster> flakyClusters = flakyClusters(byFullName);
        Path speedboard = output.resolve("speedboard.html");
        writeSpeedboard(speedboard, allResults, flakyClusters, shardCount, shardIntelligence);

        return new MergedReport(mergedAllureResults, speedboard, shardCount, allResults.size(),
                flakyClusters, List.copyOf(shardIntelligence), List.copyOf(warnings));
    }

    /**
     * Copies a shard's {@code shaft-traces} directory (if present) through untouched into
     * {@code <output>/shaft-traces/<shardId>/}, namespaced by shard id since two shards may
     * otherwise persist traces for differently-numbered attempts of the same test id.
     */
    private static void copyTraces(ShardBlob blob, String shardId, Path mergedTraces, List<String> warnings) {
        if (!Files.isDirectory(blob.traces())) {
            return;
        }
        Path destination = mergedTraces.resolve(shardId);
        try (Stream<Path> paths = Files.walk(blob.traces())) {
            for (Path source : paths.toList()) {
                Path target = destination.resolve(blob.traces().relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Path parent = target.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException exception) {
            warnings.add("Could not copy shaft-traces for shard " + shardId + ": " + exception.getMessage());
        }
    }

    /**
     * Reads and reduces a shard's optional {@code execution-intelligence.json} (produced by an
     * out-of-band {@code shaft-doctor analyze} run against that shard's Allure results) into a
     * {@link ShardIntelligence} digest for cross-shard doctor-triage aggregation. A shard without
     * one, or with an unreadable one, is skipped with a warning rather than failing the merge.
     */
    private static java.util.Optional<ShardIntelligence> readShardIntelligence(
            ShardBlob blob, String shardId, List<String> warnings) {
        if (!Files.isRegularFile(blob.executionIntelligence())) {
            return java.util.Optional.empty();
        }
        try {
            ExecutionIntelligence intelligence = JSON.readValue(
                    Files.readString(blob.executionIntelligence(), StandardCharsets.UTF_8), ExecutionIntelligence.class);
            return java.util.Optional.of(new ShardIntelligence(
                    shardId,
                    intelligence.primaryCause() == null ? "UNKNOWN" : intelligence.primaryCause().name(),
                    intelligence.confidence() == null ? "UNKNOWN" : intelligence.confidence().name(),
                    intelligence.failingAttempts(),
                    intelligence.hiddenRetryFailures(),
                    intelligence.recurringFailures(),
                    intelligence.summary()));
        } catch (IOException | RuntimeException malformed) {
            warnings.add("Could not read execution-intelligence.json for shard " + shardId + ": " + malformed.getMessage());
            return java.util.Optional.empty();
        }
    }

    private static List<AllureResultSummary> copyAllureResults(
            ShardBlob blob, String shardId, Path mergedAllureResults, List<String> warnings) {
        List<AllureResultSummary> summaries = new ArrayList<>();
        if (!Files.isDirectory(blob.allureResults())) {
            warnings.add("Shard " + shardId + " has no allure-results directory.");
            return summaries;
        }
        try (Stream<Path> files = Files.list(blob.allureResults())) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                copyIntoMerged(file, mergedAllureResults, shardId, warnings);
                Path fileName = file.getFileName();
                if (fileName != null && fileName.toString().endsWith("-result.json")) {
                    readResultSummary(file, shardId).ifPresent(summaries::add);
                }
            }
        } catch (IOException exception) {
            warnings.add("Could not list allure-results for shard " + shardId + ": " + exception.getMessage());
        }
        return summaries;
    }

    private static void copyIntoMerged(Path file, Path mergedAllureResults, String shardId, List<String> warnings) {
        try {
            Path destination = mergedAllureResults.resolve(file.getFileName());
            Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException exception) {
            warnings.add("Could not copy " + file.getFileName() + " from shard " + shardId + ": " + exception.getMessage());
        }
    }

    private static java.util.Optional<AllureResultSummary> readResultSummary(Path file, String shardId) {
        try {
            JsonNode root = JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
            Path fileName = file.getFileName();
            String fallbackName = fileName == null ? file.toString() : fileName.toString();
            String fullName = textOr(root, "fullName", textOr(root, "name", fallbackName));
            String status = textOr(root, "status", "unknown").toLowerCase(Locale.ROOT);
            long start = root.path("start").asLong(0L);
            long stop = root.path("stop").asLong(0L);
            long durationMs = Math.max(0L, stop - start);
            return java.util.Optional.of(new AllureResultSummary(fullName, status, durationMs, shardId));
        } catch (IOException | RuntimeException malformed) {
            return java.util.Optional.empty();
        }
    }

    private static String textOr(JsonNode node, String field, String fallback) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() || value.asText().isBlank() ? fallback : value.asText();
    }

    private static List<FlakyCluster> flakyClusters(Map<String, List<AllureResultSummary>> byFullName) {
        List<FlakyCluster> clusters = new ArrayList<>();
        byFullName.forEach((fullName, results) -> {
            int passed = (int) results.stream().filter(r -> "passed".equals(r.status())).count();
            int failed = (int) results.stream().filter(r -> "failed".equals(r.status()) || "broken".equals(r.status())).count();
            if (passed > 0 && failed > 0) {
                List<String> shardIds = results.stream().map(AllureResultSummary::shardId).distinct().toList();
                clusters.add(new FlakyCluster(fullName, passed, failed, shardIds));
            }
        });
        clusters.sort((a, b) -> Integer.compare(b.failedCount(), a.failedCount()));
        return List.copyOf(clusters);
    }

    private static final String SPEEDBOARD_STYLE =
            "body{margin:24px}table{border-collapse:collapse;width:100%;margin:12px 0}"
                    + "th,td{border:1px solid var(--shaft-border);padding:6px 10px;text-align:left}"
                    + "th{background:var(--shaft-surface)}"
                    + "tr.flaky{background:color-mix(in srgb, var(--shaft-warn) 20%, transparent)}"
                    + ".failed{color:var(--shaft-fail)}.passed{color:var(--shaft-pass)}";

    private static void writeSpeedboard(
            Path destination, List<AllureResultSummary> results, List<FlakyCluster> flakyClusters, int shardCount,
            List<ShardIntelligence> shardIntelligence) {
        List<AllureResultSummary> slowestFirst = new ArrayList<>(results);
        slowestFirst.sort((a, b) -> Long.compare(b.durationMs(), a.durationMs()));

        String html = renderSpeedboardHtml(slowestFirst, flakyClusters, shardCount, shardIntelligence);
        try {
            Path parent = destination.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(destination, html, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not write speedboard HTML.", exception);
        }
    }

    private static String renderSpeedboardHtml(
            List<AllureResultSummary> slowestFirst,
            List<FlakyCluster> flakyClusters,
            int shardCount,
            List<ShardIntelligence> shardIntelligence) {
        StringWriter out = new StringWriter();
        out.write("<!doctype html>\n");
        try {
            XMLStreamWriter xml = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(out);
            try {
                xml.writeStartElement("html");
                xml.writeAttribute("lang", "en");
                writeSpeedboardHead(xml, out);
                xml.writeStartElement("body");
                writeTextElement(xml, "h1", "SHAFT Merged Report Speedboard");
                writeTextElement(xml, "p", "Shards merged: " + shardCount
                        + " \u00B7 Total results: " + slowestFirst.size()
                        + " \u00B7 Flaky clusters: " + flakyClusters.size());
                writeDoctorTriageSection(xml, shardIntelligence);
                writeFlakyClustersSection(xml, flakyClusters);
                writeSlowestTestsSection(xml, slowestFirst);
                xml.writeEndElement();
                xml.writeEndElement();
                xml.flush();
            } finally {
                xml.close();
            }
        } catch (XMLStreamException exception) {
            throw new IllegalStateException("Could not render speedboard HTML.", exception);
        }
        out.write('\n');
        return out.toString();
    }

    private static void writeSpeedboardHead(XMLStreamWriter xml, StringWriter out) throws XMLStreamException {
        xml.writeStartElement("head");
        xml.writeEmptyElement("meta");
        xml.writeAttribute("charset", "utf-8");
        writeTextElement(xml, "title", "SHAFT Merged Report Speedboard");
        // Converge the Doctor speedboard onto the shared SHAFT report theme (issue #3534):
        // ReportHtmlTheme.style() supplies the canonical, theme-aware palette, and the
        // speedboard-specific layout below draws its colors from that palette (border,
        // surface, pass/fail/warn) instead of the former hardcoded off-palette hexes.
        xml.writeStartElement("style");
        xml.writeCharacters("");
        xml.flush();
        out.write(ReportHtmlTheme.style());
        out.write(SPEEDBOARD_STYLE);
        xml.writeEndElement();
        xml.writeEndElement();
    }

    private static void writeDoctorTriageSection(XMLStreamWriter xml, List<ShardIntelligence> shardIntelligence)
            throws XMLStreamException {
        writeTextElement(xml, "h2", "Doctor triage across shards");
        if (shardIntelligence.isEmpty()) {
            writeTextElement(xml, "p", "No per-shard execution-intelligence.json was available.");
            return;
        }
        xml.writeStartElement("table");
        writeHeaderRow(xml, "Shard", "Primary Cause", "Confidence",
                "Failing Attempts", "Hidden Retry Failures", "Recurring Failures", "Summary");
        for (ShardIntelligence intelligence : shardIntelligence) {
            xml.writeStartElement("tr");
            writeTextElement(xml, "td", intelligence.shardId());
            writeTextElement(xml, "td", intelligence.primaryCause());
            writeTextElement(xml, "td", intelligence.confidence());
            writeTextElement(xml, "td", Integer.toString(intelligence.failingAttempts()));
            writeTextElement(xml, "td", Integer.toString(intelligence.hiddenRetryFailures()));
            writeTextElement(xml, "td", Integer.toString(intelligence.recurringFailures()));
            writeTextElement(xml, "td", intelligence.summary());
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }

    private static void writeFlakyClustersSection(XMLStreamWriter xml, List<FlakyCluster> flakyClusters)
            throws XMLStreamException {
        writeTextElement(xml, "h2", "Flaky clusters (inconsistent pass/fail across shards)");
        if (flakyClusters.isEmpty()) {
            writeTextElement(xml, "p", "No flaky clusters detected.");
            return;
        }
        xml.writeStartElement("table");
        writeHeaderRow(xml, "Test", "Passed", "Failed", "Shards");
        for (FlakyCluster cluster : flakyClusters) {
            xml.writeStartElement("tr");
            xml.writeAttribute("class", "flaky");
            writeTextElement(xml, "td", cluster.fullName());
            writeTextElement(xml, "td", Integer.toString(cluster.passedCount()));
            writeTextElement(xml, "td", Integer.toString(cluster.failedCount()));
            writeTextElement(xml, "td", String.join(", ", cluster.shardIds()));
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }

    private static void writeSlowestTestsSection(XMLStreamWriter xml, List<AllureResultSummary> slowestFirst)
            throws XMLStreamException {
        writeTextElement(xml, "h2", "Slowest tests");
        xml.writeStartElement("table");
        writeHeaderRow(xml, "Test", "Duration (ms)", "Status", "Shard");
        for (AllureResultSummary result : slowestFirst) {
            String statusClass = "failed".equals(result.status()) || "broken".equals(result.status())
                    ? "failed" : "passed";
            xml.writeStartElement("tr");
            writeTextElement(xml, "td", result.fullName());
            writeTextElement(xml, "td", Long.toString(result.durationMs()));
            xml.writeStartElement("td");
            xml.writeAttribute("class", statusClass);
            xml.writeCharacters(result.status());
            xml.writeEndElement();
            writeTextElement(xml, "td", result.shardId());
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }

    private static void writeHeaderRow(XMLStreamWriter xml, String... headers) throws XMLStreamException {
        xml.writeStartElement("tr");
        for (String header : headers) {
            writeTextElement(xml, "th", header);
        }
        xml.writeEndElement();
    }

    private static void writeTextElement(XMLStreamWriter xml, String tag, String text) throws XMLStreamException {
        xml.writeStartElement(tag);
        xml.writeCharacters(text);
        xml.writeEndElement();
    }

    private record AllureResultSummary(String fullName, String status, long durationMs, String shardId) {
    }
}
