package com.shaft.mcp;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LineMap;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.Trees;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zero-dependency JDK 25 parse-only dirty-worktree Java symbol range overlay keyed by
 * {@code (mtime, sha256, pomHash)} — zero JDTLS daemon, zero pickle caches (#8571).
 */
public final class JdkDirtyFileSymbolOverlay {
    /** One parsed symbol span in a dirty Java source file. */
    public record SymbolRange(String kind, String name, long startLine, long endLine) {
    }

    private record CacheEntry(long mtimeMillis, String sha256Hex, String pomHash, List<SymbolRange> symbols) {
    }

    private final Map<Path, CacheEntry> cache = new ConcurrentHashMap<>();

    /** Parses {@code javaFile} (using cache when {@code mtime}, SHA-256, and {@code pomHash} match). */
    public List<SymbolRange> symbolsFor(Path javaFile, String pomHash) throws IOException {
        Path normalized = javaFile.toAbsolutePath().normalize();
        long mtime = Files.getLastModifiedTime(normalized).toMillis();
        String source = Files.readString(normalized, StandardCharsets.UTF_8);
        String shaHex = sha256Hex(source);
        String effectivePom = pomHash == null ? "" : pomHash;
        CacheEntry hit = cache.get(normalized);
        if (hit != null && hit.mtimeMillis() == mtime
                && MessageDigest.isEqual(
                        hit.sha256Hex().getBytes(StandardCharsets.UTF_8),
                        shaHex.getBytes(StandardCharsets.UTF_8))
                && hit.pomHash().equals(effectivePom)) {
            return hit.symbols();
        }
        Path namePath = normalized.getFileName();
        String fileName = namePath == null ? "Dirty.java" : namePath.toString();
        List<SymbolRange> parsed = parseSymbols(fileName, source);
        cache.put(normalized, new CacheEntry(mtime, shaHex, effectivePom, parsed));
        return parsed;
    }

    /** Parses Java source text directly using JDK {@code JavacTask.parse()}. */
    public static List<SymbolRange> parseSymbols(String fileName, String source) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return List.of();
        }
        JavaFileObject unit = new MemoryJavaSource(fileName == null ? "Dirty.java" : fileName, source == null ? "" : source);
        List<SymbolRange> out = new ArrayList<>();
        try {
            JavacTask task = (JavacTask) compiler.getTask(
                    null, null, d -> { }, List.of("-proc:none"), null, List.of(unit));
            Trees trees = Trees.instance(task);
            SourcePositions positions = trees.getSourcePositions();
            for (CompilationUnitTree cu : task.parse()) {
                LineMap lines = cu.getLineMap();
                for (Tree decl : cu.getTypeDecls()) {
                    if (decl instanceof ClassTree classTree) {
                        collectType(classTree, cu, positions, lines, out);
                    }
                }
            }
        } catch (IOException ex) {
            return List.of();
        }
        return List.copyOf(out);
    }

    private static void collectType(
            ClassTree classTree, CompilationUnitTree cu,
            SourcePositions positions, LineMap lines, List<SymbolRange> out) {
        recordSpan("class", classTree.getSimpleName().toString(), cu, classTree, positions, lines, out);
        for (Tree member : classTree.getMembers()) {
            if (member instanceof MethodTree method) {
                recordSpan("method", method.getName().toString(), cu, method, positions, lines, out);
            } else if (member instanceof ClassTree nested) {
                collectType(nested, cu, positions, lines, out);
            }
        }
    }

    private static void recordSpan(
            String kind, String name, CompilationUnitTree cu, Tree node,
            SourcePositions positions, LineMap lines, List<SymbolRange> out) {
        long start = positions.getStartPosition(cu, node);
        long end = positions.getEndPosition(cu, node);
        if (start >= 0 && end >= start) {
            out.add(new SymbolRange(kind, name, lines.getLineNumber(start), lines.getLineNumber(end)));
        }
    }

    private static String sha256Hex(String content) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(md.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static final class MemoryJavaSource extends SimpleJavaFileObject {
        private final String content;

        private MemoryJavaSource(String fileName, String content) {
            super(URI.create("string:///" + sanitizeFileName(fileName)), Kind.SOURCE);
            this.content = content;
        }

        private static String sanitizeFileName(String raw) {
            String base = (raw == null || raw.isBlank()) ? "Dirty.java" : raw;
            String safe = base.replaceAll("[^A-Za-z0-9_.-]", "_");
            return safe.endsWith(".java") ? safe : safe + ".java";
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return content;
        }
    }
}
