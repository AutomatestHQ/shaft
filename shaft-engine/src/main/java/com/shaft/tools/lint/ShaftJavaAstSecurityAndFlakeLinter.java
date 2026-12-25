package com.shaft.tools.lint;

import com.shaft.tools.lint.internal.ShaftJavaAstRuleScanner;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.Trees;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-JDK 25 {@code jdk.compiler} AST &amp; intra-method taint linter for SHAFT test suites
 * (+0 Maven deps, #8611 / #8613).
 *
 * <p>Detects:
 * <ol>
 *   <li>{@code SHAFT-FLAKE-001}: {@code Thread.sleep(...)} inside {@code @Test}/{@code @Before*} methods</li>
 *   <li>{@code SHAFT-ASSERT-001}: {@code x.equals(x)} or {@code x == x} self-assertion tautologies</li>
 *   <li>{@code SHAFT-DRIVER-001}: raw {@code new ChromeDriver()}/{@code FirefoxDriver}/{@code EdgeDriver}/{@code SafariDriver}/{@code RemoteWebDriver}</li>
 *   <li>{@code SHAFT-DRIVER-002}: {@code static} non-{@code ThreadLocal} {@code WebDriver} fields</li>
 *   <li>{@code SHAFT-SEC-001}: intra-method tainted test inputs flowing into {@code ProcessBuilder}, {@code Runtime.exec}, or raw SQL execution</li>
 * </ol>
 */
public final class ShaftJavaAstSecurityAndFlakeLinter {

    private ShaftJavaAstSecurityAndFlakeLinter() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Immutable lint finding reported by {@link ShaftJavaAstSecurityAndFlakeLinter}.
     *
     * @param ruleId   stable rule code (e.g. {@code SHAFT-FLAKE-001})
     * @param severity {@code ERROR} or {@code WARNING}
     * @param file     logical filename
     * @param line     1-based line number
     * @param message  concise remediation message
     */
    public record LintFinding(String ruleId, String severity, String file, long line, String message) {
    }

    /**
     * Lints an in-memory Java source unit using the JDK 25 system compiler parser.
     *
     * @param fileName   logical source file name (e.g., {@code SampleTest.java})
     * @param sourceCode Java source text
     * @return immutable list of findings
     */
    public static List<LintFinding> lintSource(String fileName, String sourceCode) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("JDK compiler (jdk.compiler) is unavailable.");
        }
        String safeName = fileName == null || fileName.isBlank() ? "Sample.java" : fileName;
        JavaFileObject unit = new InMemoryJavaSource(safeName, sourceCode == null ? "" : sourceCode);
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        JavacTask task = (JavacTask) compiler.getTask(
                null, null, diagnostics, List.of("-proc:none"), null, List.of(unit));
        try {
            Iterable<? extends CompilationUnitTree> trees = task.parse();
            Trees treeUtils = Trees.instance(task);
            SourcePositions positions = treeUtils.getSourcePositions();
            List<LintFinding> findings = new ArrayList<>();
            for (CompilationUnitTree cu : trees) {
                ShaftJavaAstRuleScanner scanner = new ShaftJavaAstRuleScanner(cu, safeName, positions);
                scanner.scan(cu, null);
                findings.addAll(scanner.findings());
            }
            return List.copyOf(findings);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to parse Java source " + safeName, ex);
        }
    }

    /**
     * Lints a Java source file on disk.
     *
     * @param javaFile path to {@code .java} file
     * @return immutable list of findings
     * @throws IOException when the file cannot be read
     */
    public static List<LintFinding> lintFile(Path javaFile) throws IOException {
        Path normalized = javaFile.toAbsolutePath().normalize();
        Path fileNamePath = normalized.getFileName();
        String name = fileNamePath == null ? "Sample.java" : fileNamePath.toString();
        return lintSource(name, Files.readString(normalized, StandardCharsets.UTF_8));
    }

    private static final class InMemoryJavaSource extends SimpleJavaFileObject {
        private final String code;

        private InMemoryJavaSource(String fileName, String code) {
            super(URI.create("string:///" + fileName.replace('\\', '/')), Kind.SOURCE);
            this.code = code;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return code;
        }
    }
}
