package com.shaft.gui.internal.reader;

import org.jspecify.annotations.Nullable;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clean-room Jsoup and BiDi rendered-book, Shadow-DOM, and TeX Markdown extractor (+0 Maven deps, #8623).
 */
public final class RenderedBookExtractor {
    /** Source tier from which a Table-of-Contents entry was discovered. */
    public enum TocSource {
        LLMS_TXT,
        SITEMAP_XML,
        NAVIGATION,
        ARTICLE_LIST
    }

    /**
     * One discovered same-origin Table-of-Contents entry.
     *
     * @param url absolute canonical URL without fragment
     * @param title human-readable title
     * @param source discovery tier
     */
    public record TocEntry(String url, String title, TocSource source) {
    }

    /**
     * One code-safe, heading-scoped RAG Markdown chunk.
     *
     * @param breadcrumb heading path separated by {@code " > "}
     * @param text chunk Markdown payload
     */
    public record Chunk(String breadcrumb, String text) {
    }

    /**
     * Shadow-DOM and {@code <slot>} flattener executed in BiDi prior to HTML capture.
     * Recurses light-DOM children when {@code !n.shadowRoot}, escapes text and attribute values,
     * handles HTML void elements, strips shadow {@code <style>}/{@code <link rel="stylesheet">},
     * caps recursion depth at 64, and guards cycles via {@code WeakSet}.
     */
    public static final String SHADOW_DOM_FLATTEN_JS =
            "(() => { const V = new Set(['area','base','br','col','embed','hr','img','input','link','meta','param','source','track','wbr']); "
                    + "const esc = (v) => String(v || '').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;'); "
                    + "const escA = (v) => esc(v).replace(/\"/g,'&quot;'); "
                    + "const seen = new WeakSet(); "
                    + "const s = (n, d) => { if (!n || d > 64) return ''; if (n.nodeType === 3) return esc(n.nodeValue); "
                    + "if (n.nodeType !== 1 || seen.has(n)) return ''; seen.add(n); const t = n.localName; "
                    + "if (t === 'slot' && n.assignedNodes) { const a = n.assignedNodes({flatten:true}); "
                    + "return (a.length ? a : [...n.childNodes]).map(c => s(c, d + 1)).join(''); } "
                    + "const attrs = [...(n.attributes || [])].map(a => ` ${a.name}=\"${escA(a.value)}\"`).join(''); "
                    + "if (V.has(t) && !n.shadowRoot) return `<${t}${attrs}>`; "
                    + "if (t === 'script' && !n.shadowRoot) { const raw = [...n.childNodes].filter(c => c.nodeType === 3).map(c => String(c.nodeValue || '')).join('').replace(/<\\/script/gi, '<\\\\/script'); return `<${t}${attrs}>${raw}</${t}>`; } "
                    + "const src = n.shadowRoot ? [...n.shadowRoot.childNodes].filter(c => !(c.nodeType === 1 && (c.localName === 'style' "
                    + "|| (c.localName === 'link' && c.rel === 'stylesheet')))) : [...n.childNodes]; "
                    + "return `<${t}${attrs}>${src.map(c => s(c, d + 1)).join('')}</${t}>`; }; "
                    + "return s(document.documentElement, 0); })()";

    private static final Pattern TOC = Pattern.compile("toc|contents|sidebar|docs|guide|chapter", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHROME = Pattern.compile("header|footer|cookie|social|login|breadcrumb", Pattern.CASE_INSENSITIVE);
    private static final Pattern MARKDOWN_LINK = Pattern.compile("\\[([^\\]]+)]\\(([^)\\s]+)\\)");
    private static final Pattern SITEMAP_LOC = Pattern.compile("<loc>[ \\t\\r\\n]*+([^<]++)</loc>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE_LANG = Pattern.compile("language-([\\w+-]+)");
    private static final Pattern IPV4_LITERAL = Pattern.compile("\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}");
    private static final Pattern NUMERIC_OR_HEX_HOST = Pattern.compile("^(?:\\d+|0x[0-9a-f]+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HORIZONTAL_SPACE = Pattern.compile("[ \\t]++");
    private static final Pattern MULTI_NEWLINE = Pattern.compile("\\n{3,}");
    private static final int MAX_SCAN_CONTAINERS = 512;

    private RenderedBookExtractor() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Verifies {@code candidateUrl} resolves to the exact same public HTTP(S) origin as {@code baseUrl},
     * rejecting loopback, RFC-1918, CGNAT, link-local, ULA, multicast, {@code localhost}, {@code .local},
     * {@code .internal}, obfuscated numeric/octal/hex IPs, and userinfo URLs.
     *
     * @param baseUrl base page URL
     * @param candidateUrl relative or absolute candidate URL
     * @return {@code true} when safe and same-origin
     */
    public static boolean isSafeSameOrigin(@Nullable String baseUrl, @Nullable String candidateUrl) {
        if (baseUrl == null || candidateUrl == null || baseUrl.isBlank() || candidateUrl.isBlank()) {
            return false;
        }
        try {
            URI base = URI.create(baseUrl.trim());
            URI candidate = base.resolve(candidateUrl.trim());
            return isSameHttpOrigin(base, candidate) && isPublicHost(hostOf(candidate));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean isSameHttpOrigin(URI base, URI candidate) {
        String scheme = candidate.getScheme() == null ? "" : candidate.getScheme().toLowerCase(Locale.ROOT);
        if ((!"http".equals(scheme) && !"https".equals(scheme)) || candidate.getUserInfo() != null) {
            return false;
        }
        return scheme.equalsIgnoreCase(base.getScheme())
                && hostOf(base).equals(hostOf(candidate))
                && portOf(base) == portOf(candidate);
    }

    private static boolean isPublicHost(String rawHost) {
        String host = stripTrailingDots(rawHost);
        if (isReservedHostName(host) || isObfuscatedNumericHost(host)) {
            return false;
        }
        if (IPV4_LITERAL.matcher(host).matches() || host.contains(":")) {
            return isPublicIpLiteral(host);
        }
        return true;
    }

    private static boolean isReservedHostName(String host) {
        return host.isEmpty()
                || "localhost".equals(host)
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal");
    }

    private static boolean isObfuscatedNumericHost(String host) {
        if (NUMERIC_OR_HEX_HOST.matcher(host).matches()) {
            return true;
        }
        if (host.indexOf('.') < 0 || host.indexOf(':') >= 0) {
            return false;
        }
        String[] parts = host.split("\\.", -1);
        boolean hasObfuscation = false;
        for (String part : parts) {
            if (!NUMERIC_OR_HEX_HOST.matcher(part).matches()) {
                return false;
            }
            if (isObfuscatedNumericLabel(part)) {
                hasObfuscation = true;
            }
        }
        return hasObfuscation || parts.length != 4;
    }

    private static boolean isObfuscatedNumericLabel(String part) {
        return (part.length() > 1 && part.charAt(0) == '0')
                || part.startsWith("0x")
                || part.startsWith("0X");
    }

    private static boolean isPublicIpLiteral(String host) {
        try {
            InetAddress addr = InetAddress.getByName(host);
            byte[] raw = addr.getAddress();
            if (host.contains(":") && raw.length == 4) {
                return false;
            }
            if (addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress()
                    || addr.isAnyLocalAddress() || addr.isMulticastAddress()) {
                return false;
            }
            return !isPrivateOrSpecialRange(raw);
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    private static boolean isPrivateOrSpecialRange(byte[] bytes) {
        if (bytes.length == 4) {
            return isPrivateOrSpecialIpv4(bytes);
        }
        return bytes.length == 16 && isPrivateOrSpecialIpv6(bytes);
    }

    private static boolean isPrivateOrSpecialIpv4(byte[] bytes) {
        int b0 = bytes[0] & 0xFF;
        int b1 = bytes[1] & 0xFF;
        int b2 = bytes[2] & 0xFF;
        return b0 == 0
                || (b0 == 100 && (b1 & 0xC0) == 64)
                || (b0 == 192 && b1 == 0 && b2 == 0)
                || (b0 == 198 && (b1 == 18 || b1 == 19))
                || (b0 & 0xF0) == 0xF0;
    }

    private static boolean isPrivateOrSpecialIpv6(byte[] b) {
        return (b[0] & 0xFE) == 0xFC || isNat64WellKnownPrefix(b) || isIpv4TranslatedPrefix(b);
    }

    private static boolean isIpv4TranslatedPrefix(byte[] b) {
        if ((b[8] & 0xFF) != 0xFF || (b[9] & 0xFF) != 0xFF || b[10] != 0 || b[11] != 0) {
            return false;
        }
        for (int i = 0; i < 8; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNat64WellKnownPrefix(byte[] b) {
        if ((b[0] & 0xFF) != 0x00 || (b[1] & 0xFF) != 0x64
                || (b[2] & 0xFF) != 0xFF || (b[3] & 0xFF) != 0x9B) {
            return false;
        }
        for (int i = 4; i < 12; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static String stripTrailingDots(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '.') {
            end--;
        }
        return end == value.length() ? value : value.substring(0, end);
    }

    private static String hostOf(URI uri) {
        String raw = uri.getHost();
        if (raw == null) {
            return "";
        }
        String stripped = raw.startsWith("[") && raw.endsWith("]") ? raw.substring(1, raw.length() - 1) : raw;
        return stripTrailingDots(stripped.toLowerCase(Locale.ROOT));
    }

    private static int portOf(URI uri) {
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /**
     * Runs the 4-tier Table-of-Contents detector: {@code LLMS_TXT} -&gt; {@code SITEMAP_XML} -&gt;
     * 80%-wrapper-suppressed {@code NAVIGATION} -&gt; {@code ARTICLE_LIST}.
     *
     * @param baseUrl root page URL
     * @param html rendered HTML (optional)
     * @param sitemapXml sitemap XML payload (optional)
     * @param llmsTxt llms.txt payload (optional)
     * @return ordered list of same-origin ToC entries
     */
    public static List<TocEntry> discoverToc(
            String baseUrl,
            @Nullable String html,
            @Nullable String sitemapXml,
            @Nullable String llmsTxt) {
        List<TocEntry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (collectFromLlmsTxt(baseUrl, llmsTxt, seen, out) || collectFromSitemap(baseUrl, sitemapXml, seen, out)) {
            return List.copyOf(out);
        }
        Document doc = Jsoup.parse(html == null ? "" : html, baseUrl);
        Element best = findBestNavigationContainer(doc);
        TocSource source = best != null ? TocSource.NAVIGATION : TocSource.ARTICLE_LIST;
        for (Element anchor : (best != null ? best : doc).select("a[href]")) {
            addEntry(baseUrl, anchor.attr("href"), anchor.text(), source, seen, out);
        }
        return List.copyOf(out);
    }

    private static boolean collectFromLlmsTxt(
            String baseUrl, @Nullable String llmsTxt, Set<String> seen, List<TocEntry> out) {
        if (llmsTxt == null || llmsTxt.isBlank()) {
            return false;
        }
        Matcher matcher = MARKDOWN_LINK.matcher(llmsTxt);
        while (matcher.find()) {
            addEntry(baseUrl, matcher.group(2), matcher.group(1), TocSource.LLMS_TXT, seen, out);
        }
        return !out.isEmpty();
    }

    private static boolean collectFromSitemap(
            String baseUrl, @Nullable String sitemapXml, Set<String> seen, List<TocEntry> out) {
        if (sitemapXml == null || sitemapXml.isBlank()) {
            return false;
        }
        Matcher matcher = SITEMAP_LOC.matcher(sitemapXml);
        while (matcher.find()) {
            addEntry(baseUrl, matcher.group(1).trim(), "", TocSource.SITEMAP_XML, seen, out);
        }
        return !out.isEmpty();
    }

    private static @Nullable Element findBestNavigationContainer(Document doc) {
        Element best = null;
        double bestScore = 0.0;
        int bestSize = Integer.MAX_VALUE;
        int scanned = 0;
        for (Element el : doc.select("nav,aside,div,section,ul")) {
            if (++scanned > MAX_SCAN_CONTAINERS) {
                break;
            }
            int links = el.getElementsByTag("a").size();
            if (links == 0) {
                continue;
            }
            double score = scoreNavCandidate(el, links);
            int nodeCount = el.getAllElements().size();
            if (score > bestScore || (best != null && nodeCount < bestSize && score * 10.0 >= bestScore * 8.0)) {
                best = el;
                bestScore = score;
                bestSize = nodeCount;
            }
        }
        return best;
    }

    private static double scoreNavCandidate(Element el, int links) {
        String attrs = el.tagName() + " " + el.className() + " " + el.id() + " " + el.attr("role");
        double tocBoost = TOC.matcher(attrs).find() ? 1.5 : 1.0;
        double chromePenalty = CHROME.matcher(attrs).find() ? 0.3 : 1.0;
        return links * tocBoost * chromePenalty;
    }

    private static void addEntry(
            String base, String rawUrl, @Nullable String rawTitle,
            TocSource src, Set<String> seen, List<TocEntry> out) {
        if (!isSafeSameOrigin(base, rawUrl)) {
            return;
        }
        String resolved = URI.create(base).resolve(rawUrl.trim()).toString();
        int hashIdx = resolved.indexOf('#');
        String abs = hashIdx >= 0 ? resolved.substring(0, hashIdx) : resolved;
        if (!seen.add(abs)) {
            return;
        }
        out.add(new TocEntry(abs, resolveTitle(abs, rawTitle), src));
    }

    private static String resolveTitle(String absUrl, @Nullable String rawTitle) {
        String title = rawTitle == null ? "" : rawTitle.trim();
        if (!title.isEmpty() && !"here".equalsIgnoreCase(title) && !"link".equalsIgnoreCase(title)) {
            return title;
        }
        String slug = slugFromPath(URI.create(absUrl).getPath());
        return slug.isEmpty() ? "Home" : Character.toUpperCase(slug.charAt(0)) + slug.substring(1);
    }

    private static String slugFromPath(@Nullable String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        String trimmed = stripTrailingSlashes(path);
        int slash = trimmed.lastIndexOf('/');
        String slug = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        int dot = slug.lastIndexOf('.');
        if (dot > 0) {
            slug = slug.substring(0, dot);
        }
        return slug.replace('-', ' ').replace('_', ' ').trim();
    }

    private static String stripTrailingSlashes(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    /**
     * Converts rendered HTML into clean Markdown, unwrapping {@code <noscript> img}, normalizing
     * KaTeX/MathJax/{@code script[type^=math/tex]} TeX formulas, and rewriting internal anchors via {@code slugMap}.
     *
     * @param html rendered HTML document
     * @param pageUrl canonical page URL
     * @param slugMap optional map of absolute URL -&gt; document slug for cross-page anchor rewriting
     * @return clean Markdown string
     */
    public static String toCleanMarkdown(
            @Nullable String html, String pageUrl, @Nullable Map<String, String> slugMap) {
        Document doc = Jsoup.parse(html == null ? "" : html, pageUrl);
        doc.select("noscript img").forEach(img -> {
            Element parent = img.parent();
            if (parent != null) {
                parent.before(img.clone());
            }
        });
        normalizeMathDom(doc);
        doc.select("script,style,nav,footer,header,aside,noscript,.MathJax_Preview").remove();
        Element root = selectMainContent(doc);
        StringBuilder out = new StringBuilder();
        renderNode(root, pageUrl, slugMap == null ? Map.of() : slugMap, out);
        return MULTI_NEWLINE.matcher(out.toString()).replaceAll("\n\n").trim();
    }

    private static void normalizeMathDom(Document doc) {
        for (Element script : doc.select("script[type^=math/tex]")) {
            boolean display = script.attr("type").toLowerCase(Locale.ROOT).contains("mode=display");
            String tex = script.data().trim();
            if (!tex.isEmpty()) {
                script.before(new TextNode(display ? "\n$$" + tex + "$$\n" : "$" + tex + "$"));
            }
            script.remove();
        }
        for (Element math : doc.select("mjx-container, .katex, math")) {
            String tex = extractTexSource(math);
            if (tex.isEmpty()) {
                continue;
            }
            Element parent = math.parent();
            boolean display = "true".equalsIgnoreCase(math.attr("display"))
                    || "block".equalsIgnoreCase(math.attr("display"))
                    || (parent != null && parent.hasClass("katex-display"));
            math.replaceWith(new TextNode(display ? "\n$$" + tex + "$$\n" : "$" + tex + "$"));
        }
    }

    private static String extractTexSource(Element math) {
        Element mjx = math.selectFirst("mjx-math[data-latex]");
        if (mjx != null) {
            return mjx.attr("data-latex").trim();
        }
        Element ann = math.selectFirst("annotation[encoding=application/x-tex]");
        if (ann != null) {
            return ann.wholeText().trim();
        }
        return math.attr("alttext").trim();
    }

    private static Element selectMainContent(Document doc) {
        Element root = doc.body();
        double bestScore = -1.0;
        int scanned = 0;
        for (Element candidate : doc.select("article,main,section,div")) {
            if (++scanned > MAX_SCAN_CONTAINERS) {
                break;
            }
            if (candidate.hasClass("mermaid") || candidate.hasClass("callout")) {
                continue;
            }
            String text = candidate.text().trim();
            if (text.isEmpty()) {
                continue;
            }
            int commas = countCommas(text);
            int anchorChars = 0;
            for (Element link : candidate.getElementsByTag("a")) {
                anchorChars += link.text().length();
            }
            double linkDensity = Math.min(1.0, (double) anchorChars / text.length());
            double score = (1.0 + commas + Math.min(text.length() / 100.0, 3.0)) * (1.0 - linkDensity);
            if (score > bestScore) {
                bestScore = score;
                root = candidate;
            }
        }
        return root;
    }

    private static int countCommas(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == ',') {
                count++;
            }
        }
        return count;
    }

    private static void renderNode(Node node, String pageUrl, Map<String, String> slugMap, StringBuilder out) {
        if (node instanceof TextNode textNode) {
            out.append(HORIZONTAL_SPACE.matcher(textNode.getWholeText()).replaceAll(" "));
            return;
        }
        if (!(node instanceof Element el)) {
            return;
        }
        String tag = el.tagName().toLowerCase(Locale.ROOT);
        if (el.hasClass("mermaid")) {
            out.append("\n```mermaid\n").append(el.wholeText().trim()).append("\n```\n");
        } else if ("pre".equals(tag)) {
            renderCodeBlock(el, out);
        } else if (tag.length() == 2 && tag.charAt(0) == 'h' && tag.charAt(1) >= '1' && tag.charAt(1) <= '6') {
            out.append('\n').append("#".repeat(tag.charAt(1) - '0')).append(' ').append(el.text().trim()).append('\n');
        } else if ("table".equals(tag)) {
            renderTable(el, out);
        } else if ("blockquote".equals(tag) || el.hasClass("callout")) {
            out.append("\n> ").append(el.text().trim().replace("\n", "\n> ")).append('\n');
        } else if ("a".equals(tag)) {
            renderLink(el, pageUrl, slugMap, out);
        } else if ("li".equals(tag)) {
            out.append("\n- ").append(el.text().trim());
        } else {
            renderContainer(el, tag, pageUrl, slugMap, out);
        }
    }

    private static void renderCodeBlock(Element pre, StringBuilder out) {
        Element code = pre.selectFirst("code");
        Matcher lang = CODE_LANG.matcher(code != null ? code.className() : pre.className());
        out.append("\n```").append(lang.find() ? lang.group(1) : "").append('\n')
                .append((code != null ? code : pre).wholeText().strip()).append("\n```\n");
    }

    private static void renderTable(Element table, StringBuilder out) {
        List<List<String>> rows = new ArrayList<>();
        for (Element tr : table.select("tr")) {
            List<String> cells = tr.select("th,td").eachText();
            if (!cells.isEmpty()) {
                rows.add(cells);
            }
        }
        if (rows.isEmpty()) {
            return;
        }
        int width = rows.getFirst().size();
        out.append("\n| ").append(String.join(" | ", rows.getFirst())).append(" |\n| ")
                .append(String.join(" | ", Collections.nCopies(width, "---"))).append(" |\n");
        for (int i = 1; i < rows.size(); i++) {
            List<String> row = new ArrayList<>(rows.get(i));
            while (row.size() < width) {
                row.add("");
            }
            out.append("| ").append(String.join(" | ", row.subList(0, width))).append(" |\n");
        }
    }

    private static void renderLink(Element anchor, String pageUrl, Map<String, String> slugMap, StringBuilder out) {
        String href = anchor.attr("href").trim();
        String label = anchor.text().trim();
        if (isUnsafeLinkScheme(href)) {
            out.append('[').append(label).append("](#)");
            return;
        }
        String resolved = resolveHrefSafely(pageUrl, href);
        int hashIdx = resolved.indexOf('#');
        String basePart = hashIdx >= 0 ? resolved.substring(0, hashIdx) : resolved;
        String fragPart = hashIdx >= 0 ? resolved.substring(hashIdx + 1) : "";
        out.append('[').append(label);
        if (slugMap.containsKey(basePart)) {
            out.append("](#").append(slugMap.get(basePart));
            if (!fragPart.isEmpty()) {
                out.append('-').append(fragPart);
            }
            out.append(')');
        } else {
            out.append("](").append(href).append(')');
        }
    }

    private static boolean isUnsafeLinkScheme(String href) {
        String compact = href.replaceAll("[\\s\\u0000-\\u001F]+", "").toLowerCase(Locale.ROOT);
        return compact.startsWith("javascript:") || compact.startsWith("data:") || compact.startsWith("vbscript:");
    }

    private static String resolveHrefSafely(String pageUrl, String href) {
        try {
            return URI.create(pageUrl).resolve(href.isEmpty() ? pageUrl : href).toString();
        } catch (IllegalArgumentException ex) {
            return href;
        }
    }

    private static void renderContainer(
            Element el, String tag, String pageUrl, Map<String, String> slugMap, StringBuilder out) {
        if ("p".equals(tag)) {
            out.append("\n\n");
        }
        for (Node child : el.childNodes()) {
            renderNode(child, pageUrl, slugMap, out);
        }
        if ("p".equals(tag)) {
            out.append("\n\n");
        }
    }

    /**
     * Splits Markdown into heading-scoped, code-fence-safe, TeX-safe, and table-header-repeating RAG chunks.
     *
     * @param markdown Markdown document
     * @param maxTokens approximate maximum tokens per chunk (4 chars ~= 1 token)
     * @param overlapTokens approximate overlap tokens between consecutive prose chunks
     * @return ordered list of chunks
     */
    public static List<Chunk> chunkForRag(@Nullable String markdown, int maxTokens, int overlapTokens) {
        int limit = Math.max(1, maxTokens);
        List<Chunk> out = new ArrayList<>();
        List<String> headings = new ArrayList<>();
        List<String> buffer = new ArrayList<>();
        int[] bufTokens = {0};
        String[] tail = {""};
        for (String rawBlock : splitBlocksLinear(markdown == null ? "" : markdown)) {
            String block = rawBlock.strip();
            if (block.isEmpty()) {
                continue;
            }
            updateHeadings(block, headings);
            appendBlock(block, limit, overlapTokens, headings, buffer, bufTokens, tail, out);
        }
        flush(out, headings, buffer, false, overlapTokens, tail[0]);
        return List.copyOf(out);
    }

    private static List<String> splitBlocksLinear(String md) {
        List<String> blocks = new ArrayList<>();
        int len = md.length();
        int i = 0;
        int textStart = 0;
        while (i < len) {
            boolean atLineStart = i == 0 || md.charAt(i - 1) == '\n';
            if (atLineStart && (md.startsWith("```", i) || md.startsWith("$$", i))) {
                String delim = md.startsWith("```", i) ? "```" : "$$";
                if (i > textStart) {
                    blocks.add(md.substring(textStart, i));
                }
                int close = md.indexOf(delim, i + delim.length());
                int end = close >= 0 ? close + delim.length() : len;
                blocks.add(md.substring(i, end));
                i = end;
                textStart = i;
            } else if (md.startsWith("\n\n", i)) {
                if (i > textStart) {
                    blocks.add(md.substring(textStart, i));
                }
                while (i < len && md.charAt(i) == '\n') {
                    i++;
                }
                textStart = i;
            } else {
                i++;
            }
        }
        if (textStart < len) {
            blocks.add(md.substring(textStart));
        }
        return blocks;
    }

    private static void updateHeadings(String block, List<String> headings) {
        if (!block.startsWith("#")) {
            return;
        }
        int level = 0;
        while (level < block.length() && block.charAt(level) == '#') {
            level++;
        }
        if (level < 1 || level > 6 || level >= block.length() || block.charAt(level) != ' ') {
            return;
        }
        while (headings.size() >= level) {
            headings.removeLast();
        }
        String headingLine = block.substring(level).trim();
        int nl = headingLine.indexOf('\n');
        headings.add(nl >= 0 ? headingLine.substring(0, nl).trim() : headingLine);
    }

    private static void appendBlock(
            String block, int maxTokens, int overlapTokens,
            List<String> headings, List<String> buffer, int[] bufTokens, String[] tail, List<Chunk> out) {
        int blockTokens = estimateTokens(block);
        if (block.startsWith("```") || block.startsWith("$$")) {
            if (!buffer.isEmpty()) {
                flush(out, headings, buffer, false, overlapTokens, tail[0]);
            }
            buffer.clear();
            bufTokens[0] = 0;
            buffer.add(block);
            flush(out, headings, buffer, false, overlapTokens, "");
            buffer.clear();
            tail[0] = "";
            return;
        }
        String[] lines = block.split("\n", -1);
        if (lines.length > 2 && lines[0].startsWith("|") && lines[1].contains("---") && blockTokens > maxTokens) {
            flush(out, headings, buffer, false, overlapTokens, tail[0]);
            buffer.clear();
            bufTokens[0] = 0;
            tail[0] = "";
            emitSplitTable(lines, maxTokens, headings, out);
            return;
        }
        if (!buffer.isEmpty() && bufTokens[0] + blockTokens > maxTokens) {
            String keep = flush(out, headings, buffer, true, overlapTokens, tail[0]);
            buffer.clear();
            bufTokens[0] = 0;
            if (!keep.isEmpty()) {
                buffer.add(keep);
                bufTokens[0] = estimateTokens(keep);
            }
        }
        buffer.add(block);
        bufTokens[0] += blockTokens;
        tail[0] = block;
    }

    private static void emitSplitTable(String[] lines, int maxTokens, List<String> headings, List<Chunk> out) {
        String header = lines[0] + "\n" + lines[1];
        String breadcrumb = String.join(" > ", headings);
        StringBuilder current = new StringBuilder(header);
        for (int i = 2; i < lines.length; i++) {
            if (estimateTokens(current + "\n" + lines[i]) > maxTokens && current.length() > header.length()) {
                out.add(new Chunk(breadcrumb, current.toString()));
                current = new StringBuilder(header);
            }
            current.append('\n').append(lines[i]);
        }
        if (current.length() > header.length()) {
            out.add(new Chunk(breadcrumb, current.toString()));
        }
    }

    private static String flush(
            List<Chunk> out, List<String> headings, List<String> buffer,
            boolean includeOverlap, int overlapTokens, String tail) {
        if (!buffer.isEmpty()) {
            out.add(new Chunk(String.join(" > ", headings), String.join("\n\n", buffer).strip()));
        }
        if (!includeOverlap || overlapTokens <= 0 || tail.isEmpty()
                || tail.startsWith("```") || tail.startsWith("$$")) {
            return "";
        }
        String[] words = tail.split("\\s+", -1);
        int keep = Math.min(words.length, Math.max(1, overlapTokens / 2));
        return String.join(" ", Arrays.copyOfRange(words, words.length - keep, words.length));
    }

    private static int estimateTokens(String text) {
        return text.isEmpty() ? 0 : Math.max(1, (text.length() + 3) / 4);
    }
}
