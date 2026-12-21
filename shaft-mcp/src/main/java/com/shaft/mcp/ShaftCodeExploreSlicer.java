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
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only PageObject / Fluent-API subgraph slicer with a 16,000 character budget.
 */
public final class ShaftCodeExploreSlicer {
    private static final Pattern METHOD = Pattern.compile(
            "(?m)^\\s*(?:public|protected|private)?\\s+[\\w.<>,\\[\\] ?]+\\s+(\\w+)\\s*\\(");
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
        List<Hit> hits;
        try {
            hits = collectHits(root, needle);
        } catch (IOException exception) {
            return "shaft_code_explore: scan failed; returning empty subgraph.";
        }
        hits.sort(Comparator.comparingInt(Hit::score).reversed().thenComparing(hit -> hit.path().toString()));
        return renderPacket(hits, fileCap, charCap);
    }

    private static List<Hit> collectHits(Path root, String needle) throws IOException {
        List<Hit> hits = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                Hit hit = hitFor(file, needle);
                if (hit != null) {
                    hits.add(hit);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return hits;
    }

    private static Hit hitFor(Path file, String needle) {
        Path fileName = file.getFileName();
        if (fileName == null || !fileName.toString().endsWith(".java")) {
            return null;
        }
        String source;
        try {
            source = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            return null;
        }
        int score = score(source, file, needle);
        if (score > 0 || needle.isBlank()) {
            return new Hit(file, source, score);
        }
        return null;
    }

    private static String renderPacket(List<Hit> hits, int fileCap, int charCap) {
        StringBuilder packet = new StringBuilder();
        int files = 0;
        for (Hit hit : hits) {
            if (files >= fileCap || packet.length() >= charCap) {
                break;
            }
            String slice = slice(hit);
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

    private static int score(String source, Path file, String needle) {
        if (needle.isBlank()) {
            return 1;
        }
        Path fileName = file.getFileName();
        String hay = ((fileName == null ? "" : fileName.toString()) + "\n" + source).toLowerCase(Locale.ROOT);
        int score = 0;
        for (String token : Pattern.compile("[^a-z0-9]+").split(needle, -1)) {
            if (!token.isBlank() && hay.contains(token)) {
                score += 2;
            }
        }
        if (hay.contains("page") || hay.contains("by.")) {
            score += 1;
        }
        return score;
    }

    private static String slice(Hit hit) {
        StringBuilder out = new StringBuilder();
        out.append(hit.path().getFileName()).append('\n');
        String[] lines = hit.source().split("\\R", -1);
        Matcher matcher = METHOD.matcher(hit.source());
        int emitted = 0;
        while (matcher.find() && emitted < 12) {
            int line = lineOf(hit.source(), matcher.start());
            out.append(line).append(": ").append(lines[Math.max(0, line - 1)].trim()).append('\n');
            emitted++;
        }
        return out.toString();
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

    private record Hit(Path path, String source, int score) {
    }
}
