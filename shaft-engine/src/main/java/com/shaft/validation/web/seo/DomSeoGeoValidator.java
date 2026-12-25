package com.shaft.validation.web.seo;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Zero-external-API DOM technical SEO/GEO &amp; rendering-SEO validator (#8597).
 *
 * <p>Audits canonical links, all robots {@code noindex} directives, Jackson-parsed JSON-LD
 * {@code @context}/{@code @type} blocks, OpenGraph metadata parity, and {@code hreflang} links
 * in a single JS pass.</p>
 */
public final class DomSeoGeoValidator {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern BCP47_PATTERN = Pattern.compile("^(?:x-default|[a-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,3})$");

    /**
     * Snapshot collected from a rendered document via {@link #auditScript()}.
     *
     * @param pageUrl current document URL
     * @param canonicalUrl {@code <link rel="canonical" href="...">} value, or {@code null}
     * @param robotsMeta combined {@code <meta name="robots" content="...">} directives, or {@code null}
     * @param jsonLdBlocks raw JSON-LD script blocks
     * @param openGraph map of OpenGraph keys (for example {@code og:title}, {@code og:description})
     * @param hreflangLinks map of {@code hreflang} tag to target URL
     */
    public record SeoSnapshot(
            @Nullable String pageUrl,
            @Nullable String canonicalUrl,
            @Nullable String robotsMeta,
            List<String> jsonLdBlocks,
            Map<String, String> openGraph,
            Map<String, String> hreflangLinks) {
        /** Normalizes nullable collections into immutable copies. */
        public SeoSnapshot {
            jsonLdBlocks = jsonLdBlocks == null ? List.of() : List.copyOf(jsonLdBlocks);
            openGraph = openGraph == null ? Map.of() : Map.copyOf(openGraph);
            hreflangLinks = hreflangLinks == null ? Map.of() : Map.copyOf(hreflangLinks);
        }
    }

    /**
     * Policy thresholds controlling SEO/GEO validation.
     *
     * @param forbidNoIndex reject {@code noindex} in robots meta
     * @param requireCanonical require valid absolute HTTP(S) canonical link
     * @param requireJsonLd require at least one valid JSON-LD block with {@code @context} and {@code @type}
     * @param requireOpenGraph require non-blank {@code og:title} and {@code og:description}
     */
    public record SeoPolicy(
            boolean forbidNoIndex,
            boolean requireCanonical,
            boolean requireJsonLd,
            boolean requireOpenGraph) {
        /** Standard production SEO/GEO policy enabling all checks. */
        public static SeoPolicy strictProduction() {
            return new SeoPolicy(true, true, true, true);
        }
    }

    /**
     * Validation verdict listing every SEO/GEO violation found.
     *
     * @param passed {@code true} when zero violations occurred
     * @param violations ordered diagnostic messages
     */
    public record SeoVerdict(boolean passed, List<String> violations) {
        /** Seals violation list immutably. */
        public SeoVerdict {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    private DomSeoGeoValidator() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Returns the single-pass browser JavaScript extracting SEO/GEO metadata, inspecting all
     * {@code <link rel="canonical">} and {@code <meta name="robots">} elements via
     * {@code querySelectorAll} to catch secondary {@code noindex} or duplicate canonical tags.
     *
     * @return zero-dependency DOM audit script
     */
    public static String auditScript() {
        return "return (function(){var canons=Array.from(document.querySelectorAll('link[rel=\"canonical\"]')).map(function(c){return c.getAttribute('href')||'';});"
                + "var robots=Array.from(document.querySelectorAll('meta[name=\"robots\" i]')).map(function(m){return m.getAttribute('content')||'';}).join(',');"
                + "var ld=Array.from(document.querySelectorAll('script[type=\"application/ld+json\"]')).map(function(s){return s.textContent||'';});"
                + "var og={};document.querySelectorAll('meta[property^=\"og:\"]').forEach(function(m){og[m.getAttribute('property')]=m.getAttribute('content')||'';});"
                + "var hl={};document.querySelectorAll('link[rel=\"alternate\"][hreflang]').forEach(function(l){hl[l.getAttribute('hreflang')]=l.getAttribute('href')||'';});"
                + "return {pageUrl:location.href,canonicalUrl:canons.length===1?canons[0]:null,canonicalCount:canons.length,"
                + "robotsMeta:robots||null,jsonLdBlocks:ld,openGraph:og,hreflangLinks:hl};})();";
    }

    /**
     * Evaluates a captured {@link SeoSnapshot} against {@link SeoPolicy}.
     *
     * @param snapshot extracted DOM SEO snapshot
     * @param policy validation policy
     * @return deterministic {@link SeoVerdict}
     */
    public static SeoVerdict evaluate(@Nullable SeoSnapshot snapshot, @Nullable SeoPolicy policy) {
        if (snapshot == null) {
            return new SeoVerdict(false, List.of("SEO snapshot missing"));
        }
        SeoPolicy eff = policy == null ? SeoPolicy.strictProduction() : policy;
        List<String> violations = new ArrayList<>();
        checkRobotsAndCanonical(snapshot, eff, violations);
        checkJsonLd(snapshot, eff, violations);
        checkOpenGraphAndHreflang(snapshot, eff, violations);
        return new SeoVerdict(violations.isEmpty(), List.copyOf(violations));
    }

    private static void checkRobotsAndCanonical(
            SeoSnapshot snapshot, SeoPolicy policy, List<String> violations) {
        String robots = snapshot.robotsMeta();
        if (policy.forbidNoIndex() && robots != null
                && robots.toLowerCase(Locale.ROOT).contains("noindex")) {
            violations.add("Robots meta contains forbidden directive: noindex");
        }
        if (policy.requireCanonical() && !isValidHttpUrl(snapshot.canonicalUrl())) {
            violations.add("Missing or invalid absolute <link rel=\"canonical\"> URL: " + snapshot.canonicalUrl());
        }
    }

    private static void checkJsonLd(SeoSnapshot snapshot, SeoPolicy policy, List<String> violations) {
        if (policy.requireJsonLd() && snapshot.jsonLdBlocks().isEmpty()) {
            violations.add("Missing <script type=\"application/ld+json\"> structured data");
            return;
        }
        for (int i = 0; i < snapshot.jsonLdBlocks().size(); i++) {
            String block = snapshot.jsonLdBlocks().get(i);
            if (!isValidJsonLdBlock(block)) {
                violations.add("Invalid JSON-LD block #" + (i + 1) + ": requires valid JSON with @context and @type");
            }
        }
    }

    private static boolean isValidJsonLdBlock(@Nullable String block) {
        if (block == null || block.isBlank()) {
            return false;
        }
        try {
            JsonNode root = JSON.readTree(block);
            if (root.isObject()) {
                return hasContextAndType(root);
            }
            if (root.isArray() && !root.isEmpty()) {
                for (JsonNode item : root) {
                    if (!item.isObject() || !hasContextAndType(item)) {
                        return false;
                    }
                }
                return true;
            }
            return false;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static boolean hasContextAndType(JsonNode obj) {
        return isValidJsonLdContext(obj.get("@context")) && isValidJsonLdType(obj.get("@type"));
    }

    private static boolean isValidJsonLdContext(@Nullable JsonNode ctx) {
        if (ctx == null || ctx.isNull()) {
            return false;
        }
        if (ctx.isString()) {
            return !ctx.asString().isBlank();
        }
        return (ctx.isObject() || ctx.isArray()) && !ctx.isEmpty();
    }

    private static boolean isValidJsonLdType(@Nullable JsonNode type) {
        if (type == null || type.isNull()) {
            return false;
        }
        if (type.isString()) {
            return !type.asString().isBlank();
        }
        if (type.isArray() && !type.isEmpty()) {
            for (JsonNode item : type) {
                if (!item.isString() || item.asString().isBlank()) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean isValidHttpUrl(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(raw.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            return scheme != null
                    && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && host != null && !host.isBlank();
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static void checkOpenGraphAndHreflang(
            SeoSnapshot snapshot, SeoPolicy policy, List<String> violations) {
        if (policy.requireOpenGraph()) {
            String ogTitle = snapshot.openGraph().get("og:title");
            String ogDesc = snapshot.openGraph().get("og:description");
            if (ogTitle == null || ogTitle.isBlank()) {
                violations.add("Missing OpenGraph metadata: og:title");
            }
            if (ogDesc == null || ogDesc.isBlank()) {
                violations.add("Missing OpenGraph metadata: og:description");
            }
        }
        for (Map.Entry<String, String> entry : snapshot.hreflangLinks().entrySet()) {
            String lang = entry.getKey();
            String href = entry.getValue();
            if (lang == null || !BCP47_PATTERN.matcher(lang).matches()) {
                violations.add("Invalid hreflang language code: " + lang);
            }
            if (!isValidHttpUrl(href)) {
                violations.add("Invalid or non-absolute hreflang URL for " + lang + ": " + href);
            }
        }
    }
}
