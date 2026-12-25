package com.shaft.mcp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Read-only PageObject / Fluent-API subgraph slicer with a 16,000 character budget.
 */
public final class ShaftCodeExploreSlicer {
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^a-z0-9]++");
    private static final Set<String> NON_METHOD_KEYWORDS = Set.of(
            "if", "for", "while", "switch", "catch", "return", "new", "throw", "class", "interface", "record", "enum");
    private static final Set<String> MODIFIERS = Set.of(
            "public", "protected", "private", "static", "final", "synchronized", "default", "abstract");
    private static final Set<String> FIELD_MODIFIERS = Set.of("private", "protected", "public", "static", "final");
    private static final List<String> FIXTURE_ANNOTATIONS = List.of(
            "@BeforeEach", "@BeforeMethod", "@BeforeAll", "@BeforeClass");
    private static final List<String> TEST_ANNOTATIONS = List.of("@Test", "@ParameterizedTest");
    private static final Set<String> SKIPPED_DIRS = Set.of(
            ".git", "target", "node_modules", ".gradle", ".idea", "build");
    private static final int DEFAULT_MAX_CHARS = 16_000;
    private static final int DEFAULT_MAX_FILES = 6;
    private static final int MAX_SCANNED_FILES = 4_000;
    private static final long MAX_FILE_BYTES = 256L * 1024L;

    private ShaftCodeExploreSlicer() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Explores a project tree for authoring context.
     *
     * @param root project root
     * @param query intent, screen, or URL fragment
     * @param maxFiles maximum files to include
     * @param maxChars character budget
     * @return sliced packet
     */
    public static String explore(Path root, String query, int maxFiles, int maxChars) {
        int fileCap = maxFiles <= 0 ? DEFAULT_MAX_FILES : maxFiles;
        int charCap = maxChars <= 0 ? DEFAULT_MAX_CHARS : Math.min(maxChars, DEFAULT_MAX_CHARS);
        if (root == null || !Files.isDirectory(root)) {
            return "shaft_code_explore: project is uncompiled or missing; no subgraph available.";
        }
        String needle = query == null ? "" : query.toLowerCase(Locale.ROOT);
        List<JavaSource> allSources;
        try {
            allSources = collectSources(root);
        } catch (IOException exception) {
            return "shaft_code_explore: scan failed; returning empty subgraph.";
        }
        List<Hit> hits = rankHits(allSources, needle);
        return renderPacket(hits, allSources, fileCap, charCap);
    }

    private static List<JavaSource> collectSources(Path root) throws IOException {
        Path realRoot = root.toRealPath();
        List<JavaSource> sources = new ArrayList<>();
        Files.walkFileTree(realRoot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (attrs.isSymbolicLink()) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                Path dirName = dir.getFileName();
                if (!dir.equals(realRoot) && dirName != null && SKIPPED_DIRS.contains(dirName.toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (sources.size() >= MAX_SCANNED_FILES) {
                    return FileVisitResult.TERMINATE;
                }
                JavaSource loaded = readSafeJavaSource(realRoot, file, attrs);
                if (loaded != null) {
                    sources.add(loaded);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return sources;
    }

    private static @org.jspecify.annotations.Nullable JavaSource readSafeJavaSource(
            Path realRoot, Path file, BasicFileAttributes attrs) {
        Path fileName = file.getFileName();
        if (attrs.isSymbolicLink()
                || !attrs.isRegularFile()
                || attrs.size() > MAX_FILE_BYTES
                || fileName == null
                || !fileName.toString().endsWith(".java")) {
            return null;
        }
        try {
            Path resolved = file.toRealPath();
            if (!resolved.startsWith(realRoot)) {
                return null;
            }
            String content = Files.readString(resolved, StandardCharsets.UTF_8);
            return new JavaSource(resolved, fileName.toString(), content);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static List<Hit> rankHits(List<JavaSource> allSources, String needle) {
        List<String> queryTokens = extractQueryTokens(needle);
        List<JavaSource> candidates = new ArrayList<>();
        Map<String, Integer> lexicalScores = new HashMap<>();
        for (JavaSource entry : allSources) {
            int lex = score(entry.content(), entry.fileName(), queryTokens);
            if (lex > 0 || queryTokens.isEmpty()) {
                candidates.add(entry);
                lexicalScores.put(entry.file().toString(), lex);
            }
        }
        if (candidates.size() <= 1) {
            List<Hit> single = new ArrayList<>(candidates.size());
            for (JavaSource entry : candidates) {
                int lex = lexicalScores.getOrDefault(entry.file().toString(), 1);
                single.add(new Hit(entry.file(), entry.fileName(), entry.content(), lex * 10));
            }
            return single;
        }
        return rankWithPpr(candidates, lexicalScores);
    }

    private static List<Hit> rankWithPpr(List<JavaSource> candidates, Map<String, Integer> lexicalScores) {
        candidates.sort(Comparator
                .comparingInt((JavaSource s) -> lexicalScores.getOrDefault(s.file().toString(), 0))
                .reversed()
                .thenComparing(s -> s.file().toString()));
        List<JavaSource> pprScope = candidates.size() <= 128 ? candidates : candidates.subList(0, 128);
        List<String> nodeIds = new ArrayList<>(pprScope.size());
        Map<String, Double> seeds = new LinkedHashMap<>(pprScope.size() * 2);
        for (JavaSource entry : pprScope) {
            String id = entry.file().toString();
            nodeIds.add(id);
            int lex = lexicalScores.getOrDefault(id, 0);
            if (lex > 0) {
                seeds.put(id, (double) lex);
            }
        }
        Map<String, List<CodeExplorePprRanker.WeightedEdge>> adjacency = buildReferenceGraph(pprScope);
        Map<String, Double> pprScores = new HashMap<>(pprScope.size() * 2);
        for (CodeExplorePprRanker.RankedNode rn :
                CodeExplorePprRanker.rankPersonalizedPageRank(nodeIds, adjacency, seeds, 0.85d, 10)) {
            pprScores.put(rn.nodeId(), rn.score());
        }
        List<Hit> hits = new ArrayList<>(candidates.size());
        for (JavaSource entry : candidates) {
            String id = entry.file().toString();
            int lex = lexicalScores.getOrDefault(id, 0);
            int pprBoost = (int) Math.round(pprScores.getOrDefault(id, 0.0d) * 10.0d);
            hits.add(new Hit(entry.file(), entry.fileName(), entry.content(), lex * 10 + pprBoost));
        }
        hits.sort(Comparator.comparingInt(Hit::score).reversed().thenComparing(hit -> hit.path().toString()));
        return hits;
    }

    private static List<String> extractQueryTokens(String needle) {
        if (needle.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        for (String token : TOKEN_SPLIT.split(needle, -1)) {
            if (!token.isBlank()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static Map<String, List<CodeExplorePprRanker.WeightedEdge>> buildReferenceGraph(List<JavaSource> allSources) {
        Map<String, List<String>> symbolToFiles = new HashMap<>(allSources.size() * 2);
        for (JavaSource target : allSources) {
            String simple = stripJavaSuffix(target.fileName());
            if (!simple.isBlank()) {
                symbolToFiles.computeIfAbsent(simple, k -> new ArrayList<>(1)).add(target.file().toString());
            }
        }
        Map<String, List<CodeExplorePprRanker.WeightedEdge>> graph = new HashMap<>(allSources.size() * 2);
        for (JavaSource src : allSources) {
            String srcId = src.file().toString();
            List<CodeExplorePprRanker.WeightedEdge> edges = scanIdentifierEdges(src.content(), srcId, symbolToFiles);
            if (!edges.isEmpty()) {
                graph.put(srcId, edges);
            }
        }
        return graph;
    }

    private static List<CodeExplorePprRanker.WeightedEdge> scanIdentifierEdges(
            String content, String srcId, Map<String, List<String>> symbolToFiles) {
        Set<String> seenTargets = new LinkedHashSet<>();
        int len = content.length();
        int i = 0;
        while (i < len) {
            if (!Character.isJavaIdentifierStart(content.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            i++;
            while (i < len && Character.isJavaIdentifierPart(content.charAt(i))) {
                i++;
            }
            List<String> targets = symbolToFiles.get(content.substring(start, i));
            if (targets != null) {
                for (String targetId : targets) {
                    if (!srcId.equals(targetId)) {
                        seenTargets.add(targetId);
                    }
                }
            }
        }
        if (seenTargets.isEmpty()) {
            return List.of();
        }
        List<CodeExplorePprRanker.WeightedEdge> edges = new ArrayList<>(seenTargets.size());
        for (String targetId : seenTargets) {
            edges.add(new CodeExplorePprRanker.WeightedEdge(targetId, CodeExplorePprRanker.WEIGHT_DIRTY_OVERLAY));
        }
        return edges;
    }

    private static String stripJavaSuffix(String fileName) {
        return fileName.endsWith(".java") ? fileName.substring(0, fileName.length() - ".java".length()) : fileName;
    }

    private static String renderPacket(List<Hit> hits, List<JavaSource> allSources, int fileCap, int charCap) {
        StringBuilder packet = new StringBuilder();
        int files = 0;
        for (Hit hit : hits) {
            if (files >= fileCap || packet.length() >= charCap) {
                break;
            }
            String slice = slice(hit, allSources);
            if (packet.length() + slice.length() > charCap) {
                slice = slice.substring(0, Math.max(0, charCap - packet.length()));
            }
            packet.append(slice);
            files++;
        }
        if (packet.isEmpty()) {
            return "shaft_code_explore: no matching PageObject or Fluent API symbols.";
        }
        return packet.toString();
    }

    private static int score(String source, String fileName, List<String> queryTokens) {
        if (queryTokens.isEmpty()) {
            return 1;
        }
        int score = 0;
        for (String token : queryTokens) {
            if (containsIgnoreCase(fileName, token) || containsIgnoreCase(source, token)) {
                score += 2;
            }
        }
        if (score > 0 && (containsIgnoreCase(fileName, "page")
                || containsIgnoreCase(source, "by.")
                || containsIgnoreCase(source, "verifythat"))) {
            score += 1;
        }
        return score;
    }

    private static boolean containsIgnoreCase(String haystack, String lowerNeedle) {
        int nLen = lowerNeedle.length();
        int max = haystack.length() - nLen;
        if (nLen == 0) {
            return true;
        }
        char first = lowerNeedle.charAt(0);
        for (int i = 0; i <= max; i++) {
            if (Character.toLowerCase(haystack.charAt(i)) == first && matchesAt(haystack, i, lowerNeedle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAt(String haystack, int offset, String lowerNeedle) {
        for (int j = 1; j < lowerNeedle.length(); j++) {
            if (Character.toLowerCase(haystack.charAt(offset + j)) != lowerNeedle.charAt(j)) {
                return false;
            }
        }
        return true;
    }

    private static String slice(Hit hit, List<JavaSource> allSources) {
        StringBuilder out = new StringBuilder();
        String pkg = CodeExplorePprRanker.extractPackageName(hit.source());
        String cls = stripJavaSuffix(hit.fileName());
        Path parent = hit.path().getParent();
        Path parentName = parent != null ? parent.getFileName() : null;
        String mod = parentName != null ? parentName.toString() : "root";
        out.append(CodeExplorePprRanker.formatCastHeader(mod, pkg, cls, null))
                .append(' ').append(hit.fileName()).append('\n');
        String[] lines = hit.source().split("\\R", -1);
        appendLabeledLines(out, lines, ShaftCodeExploreSlicer::isLocatorFieldLine, 6, "locator");
        appendLabeledLines(out, lines, ShaftCodeExploreSlicer::isFixtureMarkerLine, 4, "fixture");
        appendAstOverlayOrMethods(out, hit, lines, 12);
        appendDependentTests(out, hit, allSources);
        return out.toString();
    }

    private static void appendAstOverlayOrMethods(StringBuilder out, Hit hit, String[] lines, int maxMatches) {
        if (lines.length > 4_000) {
            appendMethods(out, lines, maxMatches);
            return;
        }
        List<JdkDirtyFileSymbolOverlay.SymbolRange> astSymbols =
                JdkDirtyFileSymbolOverlay.parseSymbols(hit.fileName(), hit.source());
        int emitted = 0;
        for (JdkDirtyFileSymbolOverlay.SymbolRange sym : astSymbols) {
            if (!"method".equals(sym.kind())) {
                continue;
            }
            int lineIdx = (int) Math.max(0L, Math.min(lines.length - 1L, sym.startLine() - 1L));
            String header = lines.length > 0 ? lines[lineIdx].trim() : sym.name();
            out.append(sym.startLine()).append('-').append(sym.endLine())
                    .append(": ").append(header).append('\n');
            emitted++;
            if (emitted >= maxMatches) {
                break;
            }
        }
        if (emitted == 0) {
            appendMethods(out, lines, maxMatches);
        }
    }

    private static void appendMethods(StringBuilder out, String[] lines, int maxMatches) {
        int emitted = 0;
        for (int i = 0; i < lines.length && emitted < maxMatches; i++) {
            String trimmed = lines[i].trim();
            if (isMethodDeclarationLine(trimmed)) {
                out.append(i + 1).append(": ").append(trimmed).append('\n');
                emitted++;
            }
        }
    }

    private static boolean isMethodDeclarationLine(String trimmed) {
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("*")) {
            return false;
        }
        String cleaned = stripLeadingAnnotations(trimmed).trim();
        int paren = cleaned.indexOf('(');
        if (paren <= 0) {
            return false;
        }
        String header = cleaned.substring(0, paren).trim();
        int lastSpace = header.lastIndexOf(' ');
        if (lastSpace <= 0) {
            return false;
        }
        String name = header.substring(lastSpace + 1).trim();
        String beforeName = header.substring(0, lastSpace).trim();
        return isJavaIdentifier(name)
                && !NON_METHOD_KEYWORDS.contains(name)
                && hasReturnTypeToken(beforeName);
    }

    private static String stripLeadingAnnotations(String text) {
        int pos = 0;
        int len = text.length();
        while (pos < len) {
            pos = skipWhitespace(text, pos, len);
            if (pos >= len || text.charAt(pos) != '@') {
                break;
            }
            pos = skipAnnotation(text, pos, len);
            if (pos < 0) {
                return "";
            }
        }
        return text.substring(pos);
    }

    private static int skipWhitespace(String text, int pos, int len) {
        int idx = pos;
        while (idx < len && Character.isWhitespace(text.charAt(idx))) {
            idx++;
        }
        return idx;
    }

    private static int skipAnnotation(String text, int startAt, int len) {
        int idx = startAt + 1;
        while (idx < len && (Character.isJavaIdentifierPart(text.charAt(idx)) || text.charAt(idx) == '.')) {
            idx++;
        }
        if (idx < len && text.charAt(idx) == '(') {
            int close = text.indexOf(')', idx + 1);
            return close < 0 ? -1 : close + 1;
        }
        return idx;
    }

    private static boolean hasReturnTypeToken(String beforeName) {
        if (beforeName.isEmpty()) {
            return false;
        }
        String[] tokens = beforeName.split("\\s++", -1);
        String lastToken = tokens[tokens.length - 1];
        return !lastToken.isEmpty()
                && !MODIFIERS.contains(lastToken)
                && !NON_METHOD_KEYWORDS.contains(lastToken)
                && !lastToken.endsWith("=");
    }

    private static boolean isJavaIdentifier(String candidate) {
        if (candidate.isEmpty() || !Character.isJavaIdentifierStart(candidate.charAt(0))) {
            return false;
        }
        for (int i = 1; i < candidate.length(); i++) {
            if (!Character.isJavaIdentifierPart(candidate.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static void appendLabeledLines(
            StringBuilder out,
            String[] lines,
            Predicate<String> matcher,
            int maxMatches,
            String label) {
        int emitted = 0;
        for (int i = 0; i < lines.length && emitted < maxMatches; i++) {
            String trimmed = lines[i].trim();
            if (matcher.test(trimmed)) {
                out.append(i + 1).append(": [").append(label).append("] ").append(trimmed).append('\n');
                emitted++;
            }
        }
    }

    private static boolean isLocatorFieldLine(String trimmed) {
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("*")) {
            return false;
        }
        String[] tokens = trimmed.split("[ \\t]++", -1);
        int idx = 0;
        while (idx < tokens.length && FIELD_MODIFIERS.contains(tokens[idx])) {
            idx++;
        }
        return idx + 1 < tokens.length && "By".equals(tokens[idx]) && isJavaIdentifier(tokens[idx + 1]);
    }

    private static boolean isFixtureMarkerLine(String trimmed) {
        return startsWithAnyAnnotation(trimmed, FIXTURE_ANNOTATIONS);
    }

    private static boolean containsTestMarker(String source) {
        int start = 0;
        int len = source.length();
        while (start <= len) {
            int end = source.indexOf('\n', start);
            String line = (end < 0 ? source.substring(start) : source.substring(start, end)).trim();
            if (startsWithAnyAnnotation(line, TEST_ANNOTATIONS)) {
                return true;
            }
            if (end < 0) {
                break;
            }
            start = end + 1;
        }
        return false;
    }

    private static boolean startsWithAnyAnnotation(String trimmed, List<String> annotations) {
        for (String annotation : annotations) {
            if (trimmed.startsWith(annotation)
                    && (trimmed.length() == annotation.length()
                            || !Character.isJavaIdentifierPart(trimmed.charAt(annotation.length())))) {
                return true;
            }
        }
        return false;
    }

    private static void appendDependentTests(StringBuilder out, Hit hit, List<JavaSource> allSources) {
        String simpleType = hit.fileName().endsWith(".java")
                ? hit.fileName().substring(0, hit.fileName().length() - ".java".length())
                : hit.fileName();
        if (simpleType.isBlank()) {
            return;
        }
        Set<String> tests = new LinkedHashSet<>();
        for (JavaSource candidate : allSources) {
            if (candidate.file().equals(hit.path())) {
                continue;
            }
            if (candidate.content().contains(simpleType) && containsTestMarker(candidate.content())) {
                tests.add(candidate.fileName());
                if (tests.size() >= 6) {
                    break;
                }
            }
        }
        if (!tests.isEmpty()) {
            out.append("  dependentTests: ").append(String.join(", ", tests)).append('\n');
        }
    }

    private record JavaSource(Path file, String fileName, String content) {
    }

    private record Hit(Path path, String fileName, String source, int score) {
    }
}
