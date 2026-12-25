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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only PageObject / Fluent-API subgraph slicer with a 16,000 character budget.
 */
public final class ShaftCodeExploreSlicer {
    private static final Pattern LOCATOR_FIELD = Pattern.compile(
            "(?m)^\\s*+(?:private|protected|public)?\\s*+(?:static\\s++)?(?:final\\s++)?By\\s++(\\w++)\\b");
    private static final Pattern FIXTURE_MARKER = Pattern.compile(
            "(?m)^\\s*+@(?:BeforeEach|BeforeMethod|BeforeAll|BeforeClass)\\b");
    private static final Pattern TEST_MARKER = Pattern.compile(
            "(?m)^\\s*+@(?:Test|ParameterizedTest)\\b");
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^a-z0-9]++");
    private static final Set<String> NON_METHOD_KEYWORDS = Set.of(
            "if", "for", "while", "switch", "catch", "return", "new", "throw", "class", "interface", "record", "enum");
    private static final Set<String> MODIFIERS = Set.of(
            "public", "protected", "private", "static", "final", "synchronized", "default", "abstract");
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
        List<Hit> hits = new ArrayList<>();
        for (JavaSource entry : allSources) {
            int score = score(entry.content(), entry.fileName(), needle);
            if (score > 0 || needle.isBlank()) {
                hits.add(new Hit(entry.file(), entry.fileName(), entry.content(), score));
            }
        }
        hits.sort(Comparator.comparingInt(Hit::score).reversed().thenComparing(hit -> hit.path().toString()));
        return hits;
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

    private static int score(String source, String fileName, String needle) {
        if (needle.isBlank()) {
            return 1;
        }
        String hay = (fileName + "\n" + source).toLowerCase(Locale.ROOT);
        int score = 0;
        for (String token : TOKEN_SPLIT.split(needle, -1)) {
            if (!token.isBlank() && hay.contains(token)) {
                score += 2;
            }
        }
        if (score > 0 && (hay.contains("page") || hay.contains("by.") || hay.contains("verifythat"))) {
            score += 1;
        }
        return score;
    }

    private static String slice(Hit hit, List<JavaSource> allSources) {
        StringBuilder out = new StringBuilder();
        out.append(hit.fileName()).append('\n');
        String[] lines = hit.source().split("\\R", -1);
        appendMatches(out, hit.source(), lines, LOCATOR_FIELD, 6, "locator");
        appendMatches(out, hit.source(), lines, FIXTURE_MARKER, 4, "fixture");
        appendMethods(out, lines, 12);
        appendDependentTests(out, hit, allSources);
        return out.toString();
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
        int paren = trimmed.indexOf('(');
        if (paren <= 0) {
            return false;
        }
        String header = stripLeadingAnnotations(trimmed.substring(0, paren)).trim();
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

    private static void appendMatches(
            StringBuilder out,
            String source,
            String[] lines,
            Pattern pattern,
            int maxMatches,
            String label) {
        Matcher matcher = pattern.matcher(source);
        int emitted = 0;
        while (matcher.find() && emitted < maxMatches) {
            int line = lineOf(source, matcher.start());
            out.append(line).append(": ");
            if (!label.isEmpty()) {
                out.append('[').append(label).append("] ");
            }
            out.append(lines[Math.max(0, line - 1)].trim()).append('\n');
            emitted++;
        }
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
            if (candidate.content().contains(simpleType) && TEST_MARKER.matcher(candidate.content()).find()) {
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

    private static int lineOf(String source, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < source.length(); i++) {
            if (source.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private record JavaSource(Path file, String fileName, String content) {
    }

    private record Hit(Path path, String fileName, String source, int score) {
    }
}
