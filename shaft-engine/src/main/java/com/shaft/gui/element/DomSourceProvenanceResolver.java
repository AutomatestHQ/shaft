package com.shaft.gui.element;

import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only DOM-to-source AST provenance resolver with pure-JDK Source Map v3 VLQ mapping
 * for Allure failure attachments, OculiX 4.0 self-healing telemetry, and {@code shaft-mcp}
 * observation payloads (#8611 / #8613).
 */
public final class DomSourceProvenanceResolver {
    private static final String BASE64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    private static final long MAX_SOURCE_MAP_BYTES = 16L * 1024L * 1024L;
    private static final Pattern MAPPINGS_RE = Pattern.compile("\"mappings\"\\s*:\\s*\"([^\"]*)\"");

    private DomSourceProvenanceResolver() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Executes the read-only provenance JS probe against {@code element} via {@link JavascriptExecutor}.
     * Never throws on unsupported drivers or transient script errors.
     *
     * @param driver  active WebDriver (must implement {@link JavascriptExecutor})
     * @param element target WebElement
     * @return resolved source provenance when available
     */
    public static Optional<DomSourceProvenance> resolve(WebDriver driver, WebElement element) {
        if (!(driver instanceof JavascriptExecutor js) || element == null) {
            return Optional.empty();
        }
        try {
            Object raw = js.executeScript("return " + DomSourceProvenance.READ_ONLY_PROVENANCE_JS, element);
            return DomSourceProvenance.fromJsMap(raw);
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    /**
     * Resolves a minified bundle position through a local Source Map v3 {@code .map} file when present
     * (rejecting symlinks, non-regular files, and files exceeding 16 MiB).
     *
     * @param provenance    initial provenance (e.g. from React Fiber or data-oid)
     * @param sourceMapFile local {@code .map} file path
     * @return remapped provenance if a matching VLQ segment was found, otherwise the original
     */
    public static DomSourceProvenance resolveWithSourceMap(DomSourceProvenance provenance, Path sourceMapFile) {
        if (provenance == null || sourceMapFile == null
                || Files.isSymbolicLink(sourceMapFile)
                || provenance.lineNumber() <= 0) {
            return provenance;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(
                    sourceMapFile, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.size() > MAX_SOURCE_MAP_BYTES) {
                return provenance;
            }
            String json = Files.readString(sourceMapFile, StandardCharsets.UTF_8);
            return lookupSourceMapPosition(provenance, json).orElse(provenance);
        } catch (IOException ignored) {
            return provenance;
        }
    }

    /**
     * Renders a compact JSON payload suitable for Allure failure attachments or MCP observations.
     *
     * @param provenance resolved provenance record
     * @return single-object JSON string
     */
    public static String toAttachmentJson(DomSourceProvenance provenance) {
        return "{\"filePath\":\"" + escapeJson(provenance.filePath())
                + "\",\"lineNumber\":" + provenance.lineNumber()
                + ",\"columnNumber\":" + provenance.columnNumber()
                + ",\"componentName\":\"" + escapeJson(provenance.componentName())
                + "\",\"sourceKind\":\"" + escapeJson(provenance.sourceKind())
                + "\",\"location\":\"" + escapeJson(provenance.locationLabel()) + "\"}";
    }

    static Optional<DomSourceProvenance> lookupSourceMapPosition(DomSourceProvenance prov, String mapJson) {
        List<String> sources = extractSources(mapJson);
        Matcher mappingsMatch = MAPPINGS_RE.matcher(mapJson);
        if (sources.isEmpty() || !mappingsMatch.find()) {
            return Optional.empty();
        }
        String mappings = mappingsMatch.group(1);
        int targetLineZero = prov.lineNumber() - 1;
        int targetColZero = Math.max(0, prov.columnNumber() - 1);
        return scanVlqMappings(mappings, sources, targetLineZero, targetColZero, prov);
    }

    private static Optional<DomSourceProvenance> scanVlqMappings(
            String mappings, List<String> sources, int targetLine, int targetCol, DomSourceProvenance prov) {
        int genLine = 0;
        int srcIdx = 0;
        int origLine = 0;
        int origCol = 0;
        DomSourceProvenance bestMatch = null;
        int bestGenCol = -1;
        for (String lineSpec : mappings.split(";", -1)) {
            int genCol = 0;
            for (String segment : lineSpec.split(",", -1)) {
                if (segment.isEmpty()) {
                    continue;
                }
                int[] fields = decodeVlqSegment(segment);
                if (fields.length == 0) {
                    continue;
                }
                genCol += fields[0];
                if (fields.length >= 4) {
                    srcIdx += fields[1];
                    origLine += fields[2];
                    origCol += fields[3];
                    if (genLine == targetLine && genCol <= targetCol && genCol >= bestGenCol
                            && srcIdx >= 0 && srcIdx < sources.size()) {
                        bestGenCol = genCol;
                        bestMatch = new DomSourceProvenance(
                                sources.get(srcIdx), origLine + 1, origCol + 1,
                                prov.componentName(), prov.sourceKind());
                    }
                }
            }
            if (genLine == targetLine) {
                break;
            }
            genLine++;
        }
        return Optional.ofNullable(bestMatch);
    }

    /**
     * Quote-aware linear JSON string-array scanner for {@code "sources":[...]} so paths containing
     * brackets (e.g. Next.js {@code app/users/[id]/page.tsx}) are parsed verbatim and earlier
     * literal occurrences of {@code "sources"} inside strings are skipped.
     */
    static List<String> extractSources(String mapJson) {
        int bracket = findSourcesArrayStart(mapJson);
        if (bracket < 0) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        int i = bracket + 1;
        while (i < mapJson.length()) {
            char c = mapJson.charAt(i);
            if (c == ']') {
                break;
            }
            if (c == '"') {
                StringBuilder item = new StringBuilder();
                i = readQuotedJsonString(mapJson, i + 1, item);
                if (i < 0) {
                    return List.of();
                }
                out.add(item.toString());
            } else {
                i++;
            }
        }
        return out;
    }

    private static int findSourcesArrayStart(String mapJson) {
        String key = "\"sources\"";
        int searchFrom = 0;
        while (searchFrom < mapJson.length()) {
            int keyIdx = mapJson.indexOf(key, searchFrom);
            if (keyIdx < 0) {
                return -1;
            }
            if (!isEscapedQuote(mapJson, keyIdx)) {
                int pos = skipWhitespace(mapJson, keyIdx + key.length());
                if (pos < mapJson.length() && mapJson.charAt(pos) == ':') {
                    pos = skipWhitespace(mapJson, pos + 1);
                    if (pos < mapJson.length() && mapJson.charAt(pos) == '[') {
                        return pos;
                    }
                }
            }
            searchFrom = keyIdx + key.length();
        }
        return -1;
    }

    private static boolean isEscapedQuote(String src, int quoteIdx) {
        int backslashes = 0;
        for (int i = quoteIdx - 1; i >= 0 && src.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return (backslashes & 1) == 1;
    }

    private static int skipWhitespace(String src, int idx) {
        int i = idx;
        while (i < src.length() && Character.isWhitespace(src.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int readQuotedJsonString(String src, int start, StringBuilder out) {
        int i = start;
        while (i < src.length()) {
            char ch = src.charAt(i++);
            if (ch == '"') {
                return i;
            }
            if (ch == '\\' && i < src.length()) {
                char esc = src.charAt(i++);
                out.append(unescapeChar(esc));
            } else {
                out.append(ch);
            }
        }
        return -1;
    }

    private static char unescapeChar(char esc) {
        return switch (esc) {
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            case '"' -> '"';
            case '\\' -> '\\';
            case '/' -> '/';
            default -> esc;
        };
    }

    static int[] decodeVlqSegment(String segment) {
        List<Integer> values = new ArrayList<>(5);
        int i = 0;
        while (i < segment.length()) {
            int result = 0;
            int shift = 0;
            boolean continuation;
            do {
                if (i >= segment.length()) {
                    return new int[0];
                }
                int digit = BASE64_CHARS.indexOf(segment.charAt(i++));
                if (digit < 0) {
                    return new int[0];
                }
                continuation = (digit & 32) != 0;
                result += (digit & 31) << shift;
                shift += 5;
            } while (continuation && shift < 30);
            if (continuation) {
                return new int[0];
            }
            int signed = (result & 1) == 1 ? -(result >> 1) : (result >> 1);
            values.add(signed);
        }
        return values.stream().mapToInt(Integer::intValue).toArray();
    }

    private static String escapeJson(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
