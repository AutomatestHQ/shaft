package com.shaft.commandline.command;

import com.shaft.commandline.tia.AsmBytecodeGraphExtractor;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/**
 * Selective JUnit test selector over the ASM reverse-caller graph.
 */
@Command(mixinStandardHelpOptions = true, name = "test-impact",
        description = "Select impacted JUnit tests from compiled ASM graphs: --since <git-ref> [--max-hops 5] [--format junit-select|maven-Dtest|json].")
public final class TestImpactCommand implements Callable<Integer> {
    private static final Pattern GIT_REF = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/@+-]{0,200}");
    @Option(names = "--classes", description = "Compiled classes directory", defaultValue = "target/classes")
    private Path classes = Path.of("target/classes");

    @Option(names = "--test-classes", description = "Compiled test classes directory", defaultValue = "target/test-classes")
    private Path testClasses = Path.of("target/test-classes");

    @Option(names = "--changed", description = "Changed ASM node id", split = ",")
    private Set<String> changed = new LinkedHashSet<>();

    @Option(names = "--max-hops", defaultValue = "5")
    private int maxHops;

    @Option(names = "--format", defaultValue = "json")
    private String format = "json";

    @Option(names = "--since", description = "Git ref; pom/properties changes fall back to the full module")
    private String since = "";

    @Spec
    private CommandSpec spec = CommandSpec.create();

    @Override
    public Integer call() throws Exception {
        PrintWriter out = spec.commandLine().getOut();
        List<String> sincePaths = List.of();
        if (since != null && !since.isBlank()) {
            if (requiresFullModule(List.of(since))) {
                emitFullModule(out);
                return 0;
            }
            sincePaths = gitChangedPaths(since);
            if (requiresFullModule(sincePaths)) {
                emitFullModule(out);
                return 0;
            }
        }
        AsmBytecodeGraphExtractor.Graph graph = AsmBytecodeGraphExtractor.scan(classes, testClasses);
        Set<String> seeds = new LinkedHashSet<>(changed);
        seeds.addAll(changedClassNodes(sincePaths, graph));
        Set<String> impacted = AsmBytecodeGraphExtractor.impactedTests(graph, seeds, maxHops);
        List<String> selectors = impacted.stream()
                .map(TestImpactCommand::toJunitMethodSelector)
                .distinct()
                .toList();
        if ("maven-Dtest".equals(format)) {
            out.println(String.join(",", selectors));
        } else if ("junit-select".equals(format)) {
            for (String selector : selectors) {
                out.println(selector);
            }
        } else {
            out.println(com.shaft.commandline.util.Json.MAPPER.writeValueAsString(impacted));
        }
        return 0;
    }

    /**
     * Converts a canonical ASM test method node id (such as {@code com/foo/BarTest#baz()V})
     * into a runnable Maven {@code -Dtest} / JUnit 6 method selector ({@code com.foo.BarTest#baz}).
     *
     * @param asmNodeId canonical ASM method node id
     * @return runnable {@code fqcn#method} selector
     */
    public static String toJunitMethodSelector(String asmNodeId) {
        if (asmNodeId == null || asmNodeId.isBlank()) {
            return "";
        }
        int hash = asmNodeId.indexOf('#');
        if (hash < 0) {
            return asmNodeId.replace('/', '.');
        }
        String className = asmNodeId.substring(0, hash).replace('/', '.');
        String memberAndDesc = asmNodeId.substring(hash + 1);
        int paren = memberAndDesc.indexOf('(');
        String methodName = paren >= 0 ? memberAndDesc.substring(0, paren) : memberAndDesc;
        return className + "#" + methodName;
    }

    /**
     * Reports whether a change set must fall back to the full module.
     *
     * @param paths changed repository paths or a since token
     * @return {@code true} when the change set must run the full module
     */
    public static boolean requiresFullModule(List<String> paths) {
        if (paths == null) {
            return false;
        }
        for (String path : paths) {
            if (path == null) {
                continue;
            }
            String normalized = path.replace('\\', '/').toLowerCase(Locale.ROOT);
            if (normalized.contains("pom.xml") || normalized.endsWith(".properties")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Maps changed Java sources onto graph nodes owned by those classes.
     *
     * @param paths changed paths
     * @param graph scanned graph
     * @return changed node ids
     */
    public static Set<String> changedClassNodes(List<String> paths, AsmBytecodeGraphExtractor.Graph graph) {
        Set<String> classes = new LinkedHashSet<>();
        if (paths != null) {
            for (String path : paths) {
                String internal = toInternalClass(path);
                if (!internal.isBlank()) {
                    classes.add(internal);
                }
            }
        }
        Set<String> nodes = new LinkedHashSet<>();
        if (graph == null) {
            return nodes;
        }
        for (String node : graph.nodes()) {
            for (String owner : classes) {
                if (node.equals(owner) || node.startsWith(owner + "#")) {
                    nodes.add(node);
                }
            }
        }
        return nodes;
    }

    static String toInternalClass(String path) {
        if (path == null || !path.endsWith(".java")) {
            return "";
        }
        String normalized = path.replace('\\', '/');
        int marker = normalized.indexOf("/java/");
        String relative = marker >= 0 ? normalized.substring(marker + "/java/".length()) : normalized;
        if (relative.startsWith("src/main/java/")) {
            relative = relative.substring("src/main/java/".length());
        } else if (relative.startsWith("src/test/java/")) {
            relative = relative.substring("src/test/java/".length());
        }
        return relative.substring(0, relative.length() - ".java".length());
    }

    /**
     * Returns a git ref that is safe to pass as a single argv element.
     *
     * @param ref candidate git ref
     * @return the same ref when it matches the allowlist
     */
    static String checkedGitRef(String ref) {
        if (ref == null || ref.contains("..") || !GIT_REF.matcher(ref).matches()) {
            throw new IllegalArgumentException("invalid git ref");
        }
        return ref;
    }

    private static List<String> gitChangedPaths(String ref) throws Exception {
        String safeRef = checkedGitRef(ref);
        Process process = new ProcessBuilder("git", "diff", "--name-only", "--end-of-options", safeRef)
                .redirectErrorStream(true)
                .start();
        List<String> paths = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    paths.add(line.trim());
                }
            }
        }
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IllegalStateException("git diff failed for ref '" + safeRef + "' with exit code " + exitCode);
        }
        return paths;
    }

    private void emitFullModule(PrintWriter out) {
        if ("json".equals(format)) {
            out.println(com.shaft.commandline.util.Json.MAPPER.writeValueAsString("FULL_MODULE"));
        } else {
            out.println("FULL_MODULE");
        }
    }
}
