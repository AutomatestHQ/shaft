package com.shaft.mcp;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Extracts interactive DOM nodes while preserving raw tag, id, and ARIA case.
 */
public final class CasePreservingInteractiveExtractor {
    private CasePreservingInteractiveExtractor() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Extracts interactive nodes while preserving the raw tag case.
     *
     * @param html page HTML
     * @return interactive snapshots with {@code rawTag} and {@code normalizedTag}
     */
    public static List<Map<String, String>> extract(String html) {
        Document document = Jsoup.parse(html == null ? "" : html);
        List<Map<String, String>> out = new ArrayList<>();
        for (Element element : document.select("button, a[href], input, textarea, select, [role], [aria-label], [data-testid]")) {
            Map<String, String> row = new LinkedHashMap<>();
            String rawTag = element.tagName();
            row.put("rawTag", rawTag);
            row.put("normalizedTag", rawTag.toLowerCase(Locale.ROOT));
            row.put("id", element.id());
            row.put("ariaLabel", element.attr("aria-label"));
            row.put("text", element.text());
            out.add(row);
        }
        return out;
    }

    /**
     * Builds a DOM-snapshot warning that keeps raw interactive tag, id, and ARIA case.
     *
     * @param html page HTML
     * @return warning text starting with {@code interactive=}
     */
    public static String snapshotWarning(String html) {
        List<Map<String, String>> rows = extract(html);
        StringBuilder warning = new StringBuilder("interactive=").append(rows.size());
        int limit = Math.min(rows.size(), 32);
        for (int i = 0; i < limit; i++) {
            Map<String, String> row = rows.get(i);
            warning.append(" | ")
                    .append(row.getOrDefault("rawTag", ""))
                    .append('#')
                    .append(row.getOrDefault("id", ""))
                    .append('[')
                    .append(row.getOrDefault("ariaLabel", ""))
                    .append(']');
        }
        return warning.toString();
    }

    /**
     * Structured non-throwing scroll/search miss payload.
     *
     * @param html page HTML
     * @param text target text
     * @return {@code found}/{@code scrolled} flags
     */
    public static Map<String, Object> scrollToText(String html, String text) {
        String haystack = html == null ? "" : html;
        String needle = text == null ? "" : text;
        boolean found = !needle.isBlank() && haystack.contains(needle);
        return Map.of("found", found, "scrolled", found, "query", needle);
    }
}
