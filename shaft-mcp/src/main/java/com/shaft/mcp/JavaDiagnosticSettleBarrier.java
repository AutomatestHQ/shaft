package com.shaft.mcp;

import com.sun.source.util.JavacTask;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * Zero-dependency JDK 25 parse/diagnostic settle barrier executed after agent codegen or heal edits.
 */
public final class JavaDiagnosticSettleBarrier {
    /** Default wall-clock budget for waiting on syntax diagnostics. */
    public static final long DEFAULT_GIVE_UP_MS = 1_000L;
    /** Default quiet settle window. */
    public static final long DEFAULT_SETTLE_MS = 300L;

    /** Result of verifying Java source syntax via {@link ToolProvider#getSystemJavaCompiler()}. */
    public record DiagnosticReport(boolean ok, List<String> errors, long elapsedMs) {
        /** Normalizes diagnostic error lists to immutable copies. */
        public DiagnosticReport {
            errors = errors == null ? List.of() : List.copyOf(errors);
        }
    }

    private JavaDiagnosticSettleBarrier() {
        throw new IllegalStateException("Utility class");
    }

    /** Parses {@code source} in memory and returns structured compiler syntax errors without writing classfiles. */
    public static DiagnosticReport checkSyntax(String className, String source) {
        long start = System.nanoTime();
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return new DiagnosticReport(false, List.of("System JavaCompiler unavailable (JDK required)."), 0L);
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        JavaFileObject unit = new InMemorySource(className, source == null ? "" : source);
        try {
            JavacTask task = (JavacTask) compiler.getTask(
                    null, null, diagnostics, List.of("-proc:none"), null, List.of(unit));
            task.parse();
        } catch (IOException ex) {
            long elapsed = (System.nanoTime() - start) / 1_000_000L;
            return new DiagnosticReport(false, List.of(ex.getMessage() == null ? "Parse failed" : ex.getMessage()), elapsed);
        }
        List<String> errors = diagnostics.getDiagnostics().stream()
                .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .map(d -> "L" + d.getLineNumber() + ":C" + d.getColumnNumber() + " " + d.getMessage(Locale.ROOT))
                .toList();
        long elapsed = (System.nanoTime() - start) / 1_000_000L;
        return new DiagnosticReport(errors.isEmpty(), errors, elapsed);
    }

    private static final class InMemorySource extends SimpleJavaFileObject {
        private final String content;

        private InMemorySource(String className, String content) {
            super(URI.create("string:///" + sanitizeName(className) + Kind.SOURCE.extension), Kind.SOURCE);
            this.content = content;
        }

        private static String sanitizeName(String raw) {
            String safe = (raw == null || raw.isBlank()) ? "Source" : raw.replace('.', '/');
            return safe.replaceAll("[^A-Za-z0-9_/$]", "_");
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return content;
        }
    }
}
