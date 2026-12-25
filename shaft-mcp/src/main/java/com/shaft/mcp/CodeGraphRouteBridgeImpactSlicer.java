package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clean-room polyglot route and mobile-bridge impact slicer for {@code shaft-mcp}.
 *
 * <p>Maps backend routes, React Native or Expo/WebView bridges, SHAFT actions, and tests without
 * compilation. Edges carry provenance weights compatible with {@link CodeExplorePprRanker},
 * slices obey {@code L0}/{@code L1}/{@code L2} budgets at {@code 2.25} chars/token, and design
 * draws from {@code colbymchenry/codegraph} v1.6.7 (MIT, 0 copied lines).
 */
public final class CodeGraphRouteBridgeImpactSlicer {
    /** Conservative characters-per-token calibration ratio. */
    public static final double CHARS_PER_TOKEN = 2.25d;
    /** L0 compact receipt token budget. */
    public static final int L0_MAX_TOKENS = 600;
    /** L1 impact slice token budget. */
    public static final int L1_MAX_TOKENS = 2_200;
    /** L2 deep slice token budget. */
    public static final int L2_MAX_TOKENS = 5_500;
    /** Compact residual anchor receipt ceiling in tokens. */
    public static final int RESIDUAL_RECEIPT_MAX_TOKENS = 40;
    /** Default minimum relevance floor for pruned candidates. */
    public static final double DEFAULT_RELEVANCE_FLOOR = 0.25d;

    private static final int MAX_RECEIPT_CHARS = (int) Math.floor(RESIDUAL_RECEIPT_MAX_TOKENS * CHARS_PER_TOKEN);
    static final int MAX_FILE_BYTES = 1_048_576;
    static final int MAX_SCANNED_FILES = 4_000;
    private static final Set<String> SKIPPED_DIRS = Set.of(
            ".git", "target", "build", "node_modules", "dist", "out", ".gradle", ".idea");
    private static final Set<String> SUPPORTED_EXT = Set.of(".java", ".kt", ".ts", ".tsx", ".js", ".jsx", ".py");
    private static final Pattern SPRING_ROUTE = Pattern.compile(
            "@(?:Get|Post|Put|Delete|Patch|Request)Mapping\\s*\\((?:\\s*\"([^\"\\r\\n]{1,512})\"|[^)\\r\\n]{0,200}?\\b(?:value|path)\\s*=\\s*\"([^\"\\r\\n]{1,512})\")");
    private static final Pattern PY_JS_ROUTE = Pattern.compile(
            "(?:app|router)\\.(?:get|post|put|delete|patch)\\s*\\(\\s*[\"']([^\"'\\r\\n]{1,512})[\"']");
    private static final Pattern BRIDGE_REF = Pattern.compile(
            "NativeModules\\.([A-Za-z0-9_]+)|requireNativeModule\\(\\s*[\"']([^\"'\\r\\n]{1,128})[\"']\\)|(?:@ReactMethod|RCT_EXPORT_METHOD)\\b");
    private static final Pattern SHAFT_ACTION = Pattern.compile("\\b(RestActions|BrowserActions|MobileActions)\\b");
    private static final Pattern DYNAMIC_LOCATOR = Pattern.compile(
            "By\\.(?:xpath|cssSelector|id)\\s*\\([\\s\\S]{0,200}?(?:\\+|String\\.format)");
    private static final Pattern CLASS_DECL = Pattern.compile("\\b(?:class|interface|record|enum)\\s+([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern TEST_METHOD = Pattern.compile("@Test\\b[\\s\\S]{0,120}?\\bvoid\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\(");

    /** Edge provenance tiers with PPR-compatible trust weights. */
    public enum EdgeProvenance {
        EXTRACTED(1.0d), BRIDGE(0.85d), HEURISTIC(0.65d);
        private final double weight;
        EdgeProvenance(double weight) { this.weight = weight; }
        /** Returns the PPR trust weight for this tier. */
        public double weight() { return weight; }
        /** Returns the weaker of two provenance tiers along a multi-hop path. */
        static EdgeProvenance weakest(EdgeProvenance a, EdgeProvenance b) { return a.weight <= b.weight ? a : b; }
    }

    /** Progressive context disclosure tier calibrated at 2.25 chars per token. */
    public enum ContextTier {
        L0(L0_MAX_TOKENS), L1(L1_MAX_TOKENS), L2(L2_MAX_TOKENS);
        private final int maxTokens;
        ContextTier(int maxTokens) { this.maxTokens = maxTokens; }
        /** Returns the maximum token budget. */
        public int maxTokens() { return maxTokens; }
        /** Returns the maximum character budget at 2.25 chars per token. */
        public int maxChars() { return (int) Math.floor(maxTokens * CHARS_PER_TOKEN); }
    }

    /** Completeness indicator emitted alongside every impact graph. */
    public enum GraphCompleteness { COMPLETE, PARTIAL_UNRESOLVED_DYNAMIC_LOCATORS }

    /** Directed provenance-tagged edge between graph nodes. */
    public record ImpactEdge(String from, String to, EdgeProvenance provenance, String relation) {
        /** Validates non-null edge fields. */
        public ImpactEdge {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(provenance, "provenance");
            Objects.requireNonNull(relation, "relation");
        }
    }

    /** Immutable extracted polyglot impact graph with skipped-path diagnostics. */
    public record ImpactGraph(Set<String> nodes, List<ImpactEdge> edges, List<String> skippedPaths, GraphCompleteness completeness) {
        /** Copies collections into immutable snapshots. */
        public ImpactGraph {
            nodes = Set.copyOf(nodes);
            edges = List.copyOf(edges);
            skippedPaths = List.copyOf(skippedPaths);
            Objects.requireNonNull(completeness, "completeness");
        }
    }

    /** Ranked impact hit passing the relevance floor. */
    public record ImpactHit(String nodeId, double score, EdgeProvenance provenance) {
        /** Validates non-null hit fields. */
        public ImpactHit {
            Objects.requireNonNull(nodeId, "nodeId");
            Objects.requireNonNull(provenance, "provenance");
        }
    }

    /** Token-bounded context slice ready for MCP tool responses. */
    public record ContextSlice(ContextTier tier, GraphCompleteness completeness, int estimatedTokens, List<ImpactHit> hits, String body) {
        /** Validates and copies hits into an immutable list. */
        public ContextSlice {
            Objects.requireNonNull(tier, "tier");
            Objects.requireNonNull(completeness, "completeness");
            hits = List.copyOf(hits);
            Objects.requireNonNull(body, "body");
        }
    }

    private CodeGraphRouteBridgeImpactSlicer() { throw new IllegalStateException("Utility class"); }

    /** Estimates conservative token count at 2.25 characters per token. */
    public static int estimateTokens(@Nullable String text) {
        return text == null || text.isEmpty() ? 0 : (int) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }

    /** Builds a single-line residual anchor capped at {@value #RESIDUAL_RECEIPT_MAX_TOKENS} tokens. */
    public static String compactResidualAnchor(
            @Nullable String relativePath, @Nullable String className, @Nullable String methodName,
            int startLine, int endLine, @Nullable String content) {
        String normPath = sanitizeToken(relativePath, "").replace('\\', '/').replaceFirst("^\\./+", "");
        String p = normPath.isEmpty() ? "unknown" : normPath;
        String c = sanitizeToken(className, "Global");
        String m = sanitizeToken(methodName, "symbol");
        int s = Math.max(1, startLine);
        int e = Math.max(s, endLine);
        String suffix = "@L" + s + "-L" + e + "#sha256:" + sha256Hex12(content == null ? "" : content);
        String full = p + "::" + c + "#" + m + suffix;
        if (full.length() <= MAX_RECEIPT_CHARS) return full;
        String tail = "::" + c + "#" + m + suffix;
        if (tail.length() + 4 <= MAX_RECEIPT_CHARS) {
            int keep = MAX_RECEIPT_CHARS - tail.length() - 3;
            return "..." + p.substring(p.length() - keep) + tail;
        }
        String symBudget = clampText(c, 16) + "#" + clampText(m, 16);
        String compactTail = "::" + symBudget + suffix;
        int keep = Math.max(0, MAX_RECEIPT_CHARS - compactTail.length() - 3);
        String compactPath = keep > 0 && p.length() > keep ? "..." + p.substring(p.length() - keep) : clampText(p, Math.max(0, MAX_RECEIPT_CHARS - compactTail.length()));
        String candidate = compactPath + compactTail;
        return candidate.length() <= MAX_RECEIPT_CHARS ? candidate : candidate.substring(candidate.length() - MAX_RECEIPT_CHARS);
    }

    /** Scans a workspace root without following symlinks, exceeding file caps, or escaping root. */
    public static ImpactGraph scanWorkspace(@Nullable Path root) {
        if (root == null || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return new ImpactGraph(Set.of(), List.of(), List.of(), GraphCompleteness.COMPLETE);
        }
        Path realRoot;
        try { realRoot = root.toRealPath(); } catch (IOException ex) {
            return new ImpactGraph(Set.of(), List.of(), List.of("unreadable:<root>"), GraphCompleteness.COMPLETE);
        }
        return CodeGraphSliceRanker.scanTree(root, realRoot);
    }

    /** Produces an order-independent, weakest-link provenance context slice bounded to {@code tier}. */
    public static ContextSlice sliceImpact(
            ImpactGraph graph, @Nullable String query, @Nullable ContextTier tier, double relevanceFloor) {
        return CodeGraphSliceRanker.slice(graph, query, tier, relevanceFloor);
    }

    static String relPath(Path root, Path p) { return root.relativize(p).toString().replace('\\', '/'); }
    static boolean isSkippedDir(String name) { return SKIPPED_DIRS.contains(name); }
    private static String sanitizeToken(@Nullable String raw, String fallback) {
        String cleaned = raw == null ? "" : raw.replaceAll("[\\r\\n\\t\\u0000-\\u001F\\u007F\\u0085\\u2028\\u2029]+", "").trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }
    static String sanitizeNodeId(String raw) { return sanitizeToken(raw, "unknown"); }
    private static String clampText(String s, int max) { return s.length() <= max ? s : s.substring(0, max); }
    static boolean isSupportedSource(String rel) {
        int dot = rel.lastIndexOf('.');
        return dot >= 0 && SUPPORTED_EXT.contains(rel.substring(dot).toLowerCase(Locale.ROOT));
    }

    static @Nullable String readRegularFileSafely(Path realRoot, Path file, String rel, List<String> skipped) {
        try {
            if (!file.toRealPath().startsWith(realRoot)) { skipped.add("escape:" + rel); return null; }
            BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (a.isSymbolicLink() || !a.isRegularFile()) { skipped.add("non-regular:" + rel); return null; }
            if (a.size() > MAX_FILE_BYTES) { skipped.add("oversized:" + rel); return null; }
            try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buf = in.readNBytes(MAX_FILE_BYTES + 1);
                if (buf.length > MAX_FILE_BYTES) { skipped.add("oversized:" + rel); return null; }
                return new String(buf, StandardCharsets.UTF_8);
            }
        } catch (IOException | UnsupportedOperationException ex) { skipped.add("unreadable:" + rel); return null; }
    }

    static void extractFileEdges(
            String rel, String text, Set<String> nodes, Set<ImpactEdge> edges, boolean[] dynamicFound) {
        String safeRel = sanitizeNodeId(rel);
        nodes.add(safeRel);
        if (DYNAMIC_LOCATOR.matcher(text).find()) dynamicFound[0] = true;
        Matcher cls = CLASS_DECL.matcher(text);
        String clsName = cls.find() ? cls.group(1) : "";
        String owner = clsName.isEmpty() ? safeRel : safeRel + "::" + clsName;
        nodes.add(owner);
        if (!owner.equals(safeRel)) edges.add(new ImpactEdge(safeRel, owner, EdgeProvenance.EXTRACTED, "declares"));
        addMatches(SPRING_ROUTE, text, "route:", owner, EdgeProvenance.EXTRACTED, "exposes-route", true, nodes, edges);
        addMatches(PY_JS_ROUTE, text, "route:", owner, EdgeProvenance.EXTRACTED, "exposes-route", true, nodes, edges);
        Matcher b = BRIDGE_REF.matcher(text);
        while (b.find()) {
            String sym = b.group(1) != null ? b.group(1)
                    : b.group(2) != null ? sanitizeToken(b.group(2), "NativeModule") : owner + "#ReactMethod";
            String node = "bridge:" + sym;
            nodes.add(node);
            edges.add(new ImpactEdge(node, owner, EdgeProvenance.BRIDGE, "native-bridge"));
        }
        addMatches(SHAFT_ACTION, text, "shaft:", owner, EdgeProvenance.HEURISTIC, "uses-shaft-action", false, nodes, edges);
        Matcher t = TEST_METHOD.matcher(text);
        while (t.find()) {
            String node = owner + "#" + t.group(1);
            nodes.add(node);
            edges.add(new ImpactEdge(owner, node, EdgeProvenance.EXTRACTED, "verified-by-test"));
        }
    }

    private static void addMatches(
            Pattern pattern, String text, String prefix, String owner, EdgeProvenance prov,
            String relation, boolean incoming, Set<String> nodes, Set<ImpactEdge> edges) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            String raw = m.group(1) != null ? m.group(1) : (m.groupCount() >= 2 ? m.group(2) : null);
            if (raw == null) continue;
            String node = prefix + sanitizeToken(raw, "unknown");
            nodes.add(node);
            edges.add(incoming ? new ImpactEdge(node, owner, prov, relation) : new ImpactEdge(owner, node, prov, relation));
        }
    }

    private static String sha256Hex12(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))).substring(0, 12);
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 unavailable", ex); }
    }
}
