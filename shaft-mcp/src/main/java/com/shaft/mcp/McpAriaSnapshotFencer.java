package com.shaft.mcp;

import org.jspecify.annotations.Nullable;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generation-fenced ARIA YAML snapshot builder and ref validator for {@code shaft-mcp} (#8514 / #8559).
 *
 * <p>Implements composite {@code g<gen>:f<frameOrd>-e<nodeSeq>} refs with strict prefix validation
 * (rejecting bare numeric IDs dropped by small LLMs and failing fast with
 * {@code SHAFT_STALE_SNAPSHOT_REF} on generation drift), body-level portal traversal
 * ({@code <dialog>}, {@code [popover]}, {@code .cdk-overlay-container}, MUI/Radix portals),
 * recursive iframe bounding-box offset accumulation, {@code [cursor=pointer]} token-noise stripping,
 * host-side {@code ref -> resolvedHref} URL mapping, and {@code Path.toRealPath()}-confined
 * {@code 48 KiB} snapshot spilling with {@link #find} pagination.
 */
public final class McpAriaSnapshotFencer {
    /** Default inline byte ceiling (~12K tokens) before spilling full YAML to disk. */
    public static final int DEFAULT_MAX_INLINE_BYTES = 48 * 1024;
    /** Error code emitted when a composite ref's generation does not match the active snapshot. */
    public static final String STALE_REF_ERROR = "SHAFT_STALE_SNAPSHOT_REF";
    /** Error code emitted when a ref omits the required {@code g<gen>:f<ord>-e<id>} composite prefix. */
    public static final String MALFORMED_REF_ERROR = "SHAFT_MALFORMED_SNAPSHOT_REF";

    private static final Pattern COMPOSITE_REF = Pattern.compile("^g(\\d+):f(\\d+)-e(\\d+)$");
    private static final Pattern BARE_NUMERIC_OR_UNPREFIXED = Pattern.compile("^(?:e?\\d+|f\\d+-e\\d+)$");
    private static final Pattern CURSOR_POINTER_NOISE = Pattern.compile("\\s*\\[cursor=pointer]");
    private static final String INTERACTIVE_SELECTOR =
            "button, a[href], input, textarea, select, [role], [aria-label], [data-testid], [data-test], [data-qa]";
    private static final String PORTAL_SELECTOR =
            "dialog, [popover], .cdk-overlay-container, .MuiModal-root, .MuiPopover-root, "
                    + "[data-radix-popper-content-wrapper]";

    private McpAriaSnapshotFencer() {
        throw new IllegalStateException("Utility class");
    }

    /** Parsed composite ref address {@code g<generation>:f<frameOrdinal>-e<nodeSequence>}. */
    public record ParsedRef(long generation, int frameOrdinal, int nodeSequence) {
        /** Formats back into canonical {@code g<gen>:f<ord>-e<seq>} form. */
        public String canonical() {
            return formatRef(generation, frameOrdinal, nodeSequence);
        }
    }

    /** Accumulated iframe frame offset and border dimensions for recursive box calculation. */
    public record IframeOffset(int frameOrdinal, int offsetX, int offsetY, int clientLeft, int clientTop) {
    }

    /** Normalized viewport bounding box for an element or frame. */
    public record Box(int x, int y, int width, int height) {
        /** Returns compact {@code [box=x,y,w,h]} annotation. */
        public String format() {
            return "[box=" + x + "," + y + "," + width + "," + height + "]";
        }
    }

    /** One indexed snapshot node captured for ref resolution, URL mapping, and {@link #find}. */
    public record IndexedNode(
            String ref,
            int frameOrdinal,
            String role,
            String name,
            boolean portal,
            @Nullable String resolvedHref,
            @Nullable Box box,
            String cssSelector,
            String xpath) {
    }

    /** Sealed snapshot result returned inline or spilled to a confined workspace file. */
    public record FencedSnapshot(
            long generation,
            String inlineYaml,
            boolean spilled,
            @Nullable Path spillPath,
            int totalBytes,
            List<IndexedNode> nodes,
            Map<String, String> refUrlMap) {
        /** Defensive immutable copies. */
        public FencedSnapshot {
            inlineYaml = inlineYaml == null ? "" : inlineYaml;
            nodes = nodes == null ? List.of() : List.copyOf(nodes);
            refUrlMap = refUrlMap == null ? Map.of() : Map.copyOf(refUrlMap);
        }
    }

    /** Formats a composite generation-fenced ref token. */
    public static String formatRef(long generation, int frameOrdinal, int nodeSequence) {
        if (generation < 1 || frameOrdinal < 0 || nodeSequence < 1) {
            throw new IllegalArgumentException(
                    "Invalid composite ref coordinates: g=" + generation + " f=" + frameOrdinal + " e=" + nodeSequence);
        }
        return "g" + generation + ":f" + frameOrdinal + "-e" + nodeSequence;
    }

    /** Returns {@code true} if the token matches the composite {@code g<gen>:f<ord>-e<id>} grammar. */
    public static boolean isCompositeRef(@Nullable String token) {
        return token != null && COMPOSITE_REF.matcher(token.trim()).matches();
    }

    /** Returns {@code true} if the token looks like a prefixless ref dropped by a small LLM. */
    public static boolean isLikelyUnprefixedRef(@Nullable String token) {
        return token != null && BARE_NUMERIC_OR_UNPREFIXED.matcher(token.trim()).matches();
    }

    /**
     * Parses a composite {@code g<gen>:f<ord>-e<id>} ref, rejecting prefixless or bare numeric IDs.
     */
    public static ParsedRef parseRef(@Nullable String rawRef) {
        String trimmed = rawRef == null ? "" : rawRef.trim();
        Matcher matcher = COMPOSITE_REF.matcher(trimmed);
        if (!matcher.matches()) {
            throw new IllegalArgumentException(
                    MALFORMED_REF_ERROR + ": ref '" + trimmed
                            + "' must use composite format g<gen>:f<frameOrdinal>-e<nodeSeq>.");
        }
        try {
            long gen = Long.parseLong(matcher.group(1));
            int frame = Integer.parseInt(matcher.group(2));
            int node = Integer.parseInt(matcher.group(3));
            if (gen < 1 || node < 1) {
                throw new IllegalArgumentException(MALFORMED_REF_ERROR + ": non-positive ref " + trimmed);
            }
            return new ParsedRef(gen, frame, node);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(MALFORMED_REF_ERROR + ": numeric overflow in ref " + trimmed, ex);
        }
    }

    /**
     * Parses and validates that a composite ref belongs to {@code activeGeneration}.
     */
    public static ParsedRef requireCurrentRef(String rawRef, long activeGeneration) {
        ParsedRef parsed = parseRef(rawRef);
        if (parsed.generation() != activeGeneration) {
            throw new IllegalStateException(
                    STALE_REF_ERROR + ": ref " + parsed.canonical() + " targets generation "
                            + parsed.generation() + " but active snapshot generation is " + activeGeneration
                            + "; capture a fresh browser_aria_snapshot.");
        }
        return parsed;
    }

    /**
     * Strips noisy {@code [cursor=pointer]} decorations from Playwright/ARIA YAML snapshots.
     */
    public static String stripCursorPointerNoise(@Nullable String yaml) {
        if (yaml == null || yaml.isEmpty()) {
            return "";
        }
        return CURSOR_POINTER_NOISE.matcher(yaml).replaceAll("");
    }

    /**
     * Recursively accumulates parent iframe viewport offsets plus {@code clientLeft}/{@code clientTop}
     * borders onto an element's local box.
     */
    public static Box accumulateIframeBox(Box localBox, List<IframeOffset> ancestorFrames) {
        Objects.requireNonNull(localBox, "localBox");
        int x = localBox.x();
        int y = localBox.y();
        if (ancestorFrames != null) {
            for (IframeOffset frame : ancestorFrames) {
                if (frame != null) {
                    x += frame.offsetX() + frame.clientLeft();
                    y += frame.offsetY() + frame.clientTop();
                }
            }
        }
        return new Box(x, y, localBox.width(), localBox.height());
    }

    /**
     * Builds a generation-fenced ARIA YAML snapshot from HTML, including body-level portals,
     * recursive iframe offsets when {@code includeBoxes} is true, host-side link URL mapping,
     * and {@code Path.toRealPath()}-confined spill to {@code .shaft/mcp-output/page-g<gen>.yml}.
     */
    public static FencedSnapshot buildFromHtml(
            String html,
            String baseUrl,
            long generation,
            int frameOrdinal,
            List<IframeOffset> ancestorFrames,
            boolean includeBoxes,
            int maxInlineBytes,
            @Nullable Path workspaceRoot) throws IOException {
        if (generation < 1) {
            throw new IllegalArgumentException("Snapshot generation must be >= 1, got: " + generation);
        }
        int limitBytes = maxInlineBytes > 0 ? maxInlineBytes : DEFAULT_MAX_INLINE_BYTES;
        Document doc = Jsoup.parse(html == null ? "" : html, baseUrl == null ? "" : baseUrl);
        List<IndexedNode> nodes = new ArrayList<>();
        Map<String, String> urlMap = new LinkedHashMap<>();
        Set<Element> visited = new LinkedHashSet<>();

        int seq = collectElements(doc.select(INTERACTIVE_SELECTOR), false, generation, frameOrdinal,
                ancestorFrames, includeBoxes, visited, nodes, urlMap, 1);
        for (Element portal : doc.select(PORTAL_SELECTOR)) {
            seq = collectElements(portal.select(INTERACTIVE_SELECTOR), true, generation, frameOrdinal,
                    ancestorFrames, includeBoxes, visited, nodes, urlMap, seq);
            if (visited.add(portal)) {
                nodes.add(toIndexedNode(portal, true, formatRef(generation, frameOrdinal, seq++),
                        frameOrdinal, ancestorFrames, includeBoxes, urlMap));
            }
        }

        String fullYaml = stripCursorPointerNoise(renderYaml(generation, nodes, includeBoxes));
        byte[] bytes = fullYaml.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= limitBytes) {
            return new FencedSnapshot(generation, fullYaml, false, null, bytes.length, nodes, urlMap);
        }
        Path spillPath = spillToWorkspace(workspaceRoot, generation, fullYaml);
        String summary = buildSpillSummary(generation, bytes.length, nodes.size(), spillPath, fullYaml, limitBytes);
        return new FencedSnapshot(generation, summary, true, spillPath, bytes.length, nodes, urlMap);
    }

    /**
     * Spills raw ARIA YAML to {@code .shaft/mcp-output/page-g<gen>.yml} when its UTF-8 byte length
     * exceeds {@code maxInlineBytes}, keeping inline responses bounded and workspace-confined.
     */
    public static FencedSnapshot fenceRawYaml(
            String rawYaml,
            long generation,
            int maxInlineBytes,
            @Nullable Path workspaceRoot) throws IOException {
        if (generation < 1) {
            throw new IllegalArgumentException("Snapshot generation must be >= 1, got: " + generation);
        }
        int limitBytes = maxInlineBytes > 0 ? maxInlineBytes : DEFAULT_MAX_INLINE_BYTES;
        String cleaned = "# generation: " + generation + "\n" + stripCursorPointerNoise(rawYaml);
        byte[] bytes = cleaned.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= limitBytes) {
            return new FencedSnapshot(generation, cleaned, false, null, bytes.length, List.of(), Map.of());
        }
        Path spillPath = spillToWorkspace(workspaceRoot, generation, cleaned);
        String summary = buildSpillSummary(generation, bytes.length, 0, spillPath, cleaned, limitBytes);
        return new FencedSnapshot(generation, summary, true, spillPath, bytes.length, List.of(), Map.of());
    }

    /**
     * Spills raw ARIA YAML when oversized, falling back to stripped inline text if disk spill fails.
     */
    public static String fenceRawYamlInline(
            @Nullable String rawYaml,
            long generation,
            int maxInlineBytes,
            @Nullable Path workspaceRoot) {
        try {
            return fenceRawYaml(rawYaml == null ? "" : rawYaml, generation, maxInlineBytes, workspaceRoot).inlineYaml();
        } catch (IOException ex) {
            return "# generation: " + generation + "\n" + stripCursorPointerNoise(rawYaml);
        }
    }

    /**
     * Filters indexed snapshot nodes by text query, ARIA role, or subtree frame prefix.
     */
    public static List<IndexedNode> find(
            List<IndexedNode> nodes,
            @Nullable String query,
            @Nullable String role,
            @Nullable String subtreeRef,
            int limit) {
        if (nodes == null || nodes.isEmpty()) {
            return List.of();
        }
        String needle = lowerTrim(query);
        String roleFilter = lowerTrim(role);
        String prefix = subtreePrefix(subtreeRef);
        int cap = limit <= 0 ? 25 : Math.min(limit, 200);
        List<IndexedNode> matches = new ArrayList<>();
        for (IndexedNode node : nodes) {
            if (matchesFilter(node, needle, roleFilter, prefix)) {
                matches.add(node);
                if (matches.size() >= cap) {
                    break;
                }
            }
        }
        return List.copyOf(matches);
    }

    private static String lowerTrim(@Nullable String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String subtreePrefix(@Nullable String subtreeRef) {
        if (subtreeRef == null || subtreeRef.isBlank()) {
            return "";
        }
        String trimmed = subtreeRef.trim();
        int dash = trimmed.indexOf("-e");
        if (dash > 0) {
            return trimmed.substring(0, dash + 1);
        }
        return trimmed.endsWith("-") ? trimmed : trimmed + "-";
    }

    private static boolean matchesFilter(IndexedNode node, String needle, String roleFilter, String prefix) {
        if (!prefix.isEmpty() && !node.ref().startsWith(prefix)) {
            return false;
        }
        if (!roleFilter.isEmpty() && !node.role().toLowerCase(Locale.ROOT).equals(roleFilter)) {
            return false;
        }
        if (needle.isEmpty()) {
            return true;
        }
        String hay = (node.name() + " " + node.role() + " " + node.ref()).toLowerCase(Locale.ROOT);
        return hay.contains(needle);
    }

    private static int collectElements(
            Elements elements,
            boolean portal,
            long generation,
            int frameOrdinal,
            List<IframeOffset> ancestorFrames,
            boolean includeBoxes,
            Set<Element> visited,
            List<IndexedNode> nodes,
            Map<String, String> urlMap,
            int nextSeq) {
        int seq = nextSeq;
        for (Element el : elements) {
            if (!visited.add(el)) {
                continue;
            }
            String ref = formatRef(generation, frameOrdinal, seq++);
            boolean isPortal = portal || el.closest(PORTAL_SELECTOR) != null;
            nodes.add(toIndexedNode(el, isPortal, ref, frameOrdinal, ancestorFrames, includeBoxes, urlMap));
        }
        return seq;
    }

    private static IndexedNode toIndexedNode(
            Element el,
            boolean portal,
            String ref,
            int frameOrdinal,
            List<IframeOffset> ancestorFrames,
            boolean includeBoxes,
            Map<String, String> urlMap) {
        String role = inferRole(el);
        String name = inferName(el);
        String href = resolveHref(el);
        if (href != null && !href.isBlank()) {
            urlMap.put(ref, href);
        }
        Box box = includeBoxes ? parseBox(el, ancestorFrames) : null;
        String css = el.id().isBlank() ? "" : "#" + el.id();
        String xpath = buildXpath(el, name);
        return new IndexedNode(ref, frameOrdinal, role, name, portal, href, box, css, xpath);
    }

    private static @Nullable String resolveHref(Element el) {
        if (!el.hasAttr("href")) {
            return null;
        }
        String abs = el.absUrl("href");
        return abs.isBlank() ? el.attr("href").trim() : abs;
    }

    private static @Nullable Box parseBox(Element el, List<IframeOffset> ancestorFrames) {
        String raw = el.attr("data-box").trim();
        if (raw.isEmpty()) {
            return null;
        }
        String[] parts = raw.split(",", -1);
        if (parts.length != 4) {
            return null;
        }
        try {
            Box local = new Box(
                    Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim()),
                    Integer.parseInt(parts[3].trim()));
            return accumulateIframeBox(local, ancestorFrames);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String inferRole(Element el) {
        String explicit = el.attr("role").trim();
        if (!explicit.isEmpty()) {
            return explicit.toLowerCase(Locale.ROOT);
        }
        return switch (el.tagName().toLowerCase(Locale.ROOT)) {
            case "button" -> "button";
            case "a" -> "link";
            case "textarea" -> "textbox";
            case "select" -> "combobox";
            case "dialog" -> "dialog";
            case "input" -> inputRole(el.attr("type"));
            default -> el.hasAttr("popover") ? "dialog" : "generic";
        };
    }

    private static String inputRole(String type) {
        return switch (type.trim().toLowerCase(Locale.ROOT)) {
            case "checkbox" -> "checkbox";
            case "radio" -> "radio";
            case "submit", "button", "reset" -> "button";
            case "search" -> "searchbox";
            default -> "textbox";
        };
    }

    private static String inferName(Element el) {
        for (String candidate : List.of(
                el.attr("aria-label"), el.attr("title"), el.attr("placeholder"), el.text())) {
            String trimmed = candidate == null ? "" : candidate.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return el.id();
    }

    private static String buildXpath(Element el, String name) {
        if (!el.id().isBlank()) {
            return "//*[@id='" + el.id().replace("'", "") + "']";
        }
        if (!name.isBlank() && !name.contains("'")) {
            return "//" + el.tagName() + "[normalize-space(.)='" + name + "' or @aria-label='" + name + "']";
        }
        return "//" + el.tagName();
    }

    private static String renderYaml(long generation, List<IndexedNode> nodes, boolean includeBoxes) {
        StringBuilder sb = new StringBuilder();
        sb.append("# generation: ").append(generation).append('\n');
        for (IndexedNode node : nodes) {
            sb.append("- ").append(node.role());
            if (!node.name().isBlank()) {
                sb.append(" \"").append(node.name().replace("\"", "\\\"")).append('"');
            }
            sb.append(" [ref=").append(node.ref()).append(']');
            if (node.portal()) {
                sb.append(" [portal]");
            }
            Box box = node.box();
            if (includeBoxes && box != null) {
                sb.append(' ').append(box.format());
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static @Nullable Path spillToWorkspace(@Nullable Path workspaceRoot, long generation, String fullYaml)
            throws IOException {
        if (workspaceRoot == null) {
            return null;
        }
        if (generation < 1) {
            throw new IllegalArgumentException("Snapshot generation must be >= 1, got: " + generation);
        }
        Path realRoot = workspaceRoot.toRealPath();
        Path dotShaft = realRoot.resolve(".shaft");
        assertSafeDirectory(realRoot, dotShaft);
        Path outDir = dotShaft.resolve("mcp-output");
        assertSafeDirectory(realRoot, outDir);
        Path realOutDir = outDir.toRealPath();
        Path target = realOutDir.resolve("page-g" + generation + ".yml");
        if (Files.isSymbolicLink(target)) {
            throw new SecurityException("Refusing to overwrite symlink spill target: " + target);
        }
        Path tmp = Files.createTempFile(realOutDir, ".page-spill-", ".tmp");
        try {
            Files.writeString(tmp, fullYaml, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return target.toRealPath();
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void assertSafeDirectory(Path realRoot, Path dir) throws IOException {
        if (Files.isSymbolicLink(dir)) {
            throw new SecurityException("Refusing symlink spill directory: " + dir);
        }
        if (Files.exists(dir)) {
            if (!Files.isDirectory(dir) || !dir.toRealPath().startsWith(realRoot)) {
                throw new SecurityException("Spill directory escapes workspace root: " + dir);
            }
        } else {
            Files.createDirectory(dir);
        }
    }

    private static String buildSpillSummary(
            long generation,
            int totalBytes,
            int nodeCount,
            @Nullable Path spillPath,
            String fullYaml,
            int limitBytes) {
        String footer = "\n# spilled: generation=" + generation
                + " totalBytes=" + totalBytes
                + " nodes=" + nodeCount
                + (spillPath == null ? "" : " path=" + spillPath)
                + " (use browser_find/find with query, role, subtreeRef)\n";
        int previewBudget = Math.max(0, Math.min(limitBytes, 4096) - footer.getBytes(StandardCharsets.UTF_8).length);
        String preview = truncateUtf8(fullYaml, previewBudget);
        return preview + footer;
    }

    private static String truncateUtf8(String value, int maxBytes) {
        if (maxBytes <= 0 || value.isEmpty()) {
            return "";
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        int end = maxBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }
}
