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
    private static final Pattern METHOD = Pattern.compile(
            "(?m)^\\s*+(?:public|protected|private)?\\s++[\\w.<>,\\[\\] ?]++\\s++(\\w++)\\s*+\\(");
    private static final Pattern LOCATOR_FIELD = Pattern.compile(
            "(?m)^\\s*+(?:private|protected|public)?\\s*+(?:static\\s++)?(?:final\\s++)?By\\s++(\\w++)\\b");
    private static final Pattern FIXTURE_MARKER = Pattern.compile(
            "(?m)^\\s*+@(?:BeforeEach|BeforeMethod|BeforeAll|BeforeClass)\\b");
    private static final Pattern TEST_MARKER = Pattern.compile(
            "(?m)^\\s*+@(?:Test|ParameterizedTest)\\b");
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^a-z0-9]++");
    private static final int DEFAULT_MAX_CHARS = 16_000;
    private static final int DEFAULT_MAX_FILES = 6;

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
        List<JavaSource> sources = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                Path fileName = file.getFileName();
                if (fileName == null || !fileName.toString().endsWith(".java")) {
                    return FileVisitResult.CONTINUE;
                }
                try {
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    sources.add(new JavaSource(file, fileName.toString(), content));
                } catch (IOException ignored) {
                    // Skip unreadable files.
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return sources;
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
        appendMatches(out, hit.source(), lines, METHOD, 12, "");
        appendDependentTests(out, hit, allSources);
        return out.toString();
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
