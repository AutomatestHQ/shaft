package com.shaft.commandline.command;

import com.shaft.capture.cli.CaptureCli;
import com.shaft.commandline.runtime.CaptureDelegate;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Unmatched;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

/**
 * Deterministic file-to-code codegen: delegates to the standalone {@code CaptureCli generate}
 * engine (no MCP session, no server -- Decision 6, CLI-first for single-session actions).
 * {@code --session} defaults to the most recently modified recording under
 * {@code target/shaft-capture/recordings} (falling back to legacy {@code ./recordings})
 * when omitted, mirroring {@code capture_generate_replay}'s zero-arg default
 * ({@code CaptureService#resolveSessionPath}) so this also runs with minimal required flags.
 * Every other {@code CaptureCli generate} flag (see {@code CaptureCli}'s usage text) passes
 * through unchanged.
 */
@Command(mixinStandardHelpOptions = true, name = "codegen",
        description = "Generate SHAFT fluent Java (and optional Page Object via --emit-page-object [--pages-package <pkg>]) from a capture recording"
                + " (deterministic, no MCP session; --target is metadata only).")
public final class CodegenCommand implements Callable<Integer> {

    @Unmatched
    private List<String> passthrough = new ArrayList<>();

    @Spec
    private CommandSpec spec;

    private final CaptureDelegate delegate;
    private final Path recordingsDir;

    private static final Path DEFAULT_RECORDINGS_DIR = Path.of("target", "shaft-capture", "recordings");
    private static final Path LEGACY_RECORDINGS_DIR = Path.of("recordings");

    /**
     * Uses the real {@code CaptureCli} engine and {@code target/shaft-capture/recordings}.
     */
    public CodegenCommand() {
        this(CaptureCli::run, DEFAULT_RECORDINGS_DIR);
    }

    /**
     * @param delegate      the capture engine seam
     * @param recordingsDir directory scanned for the newest recording when {@code --session} is omitted
     */
    CodegenCommand(CaptureDelegate delegate, Path recordingsDir) {
        this.delegate = delegate;
        this.recordingsDir = recordingsDir;
    }

    Path recordingsDir() {
        return recordingsDir;
    }

    @Override
    public Integer call() {
        if (passthrough.stream().anyMatch(CodegenCommand::isEcrFlag)) {
            return compileEcrCheck();
        }
        List<String> args = new ArrayList<>();
        args.add("generate");
        args.addAll(passthrough);
        if (passthrough.stream().noneMatch(CodegenCommand::isSessionToken)) {
            Path newest = newestRecording(recordingsDir);
            if (newest == null && DEFAULT_RECORDINGS_DIR.equals(recordingsDir)) {
                newest = newestRecording(LEGACY_RECORDINGS_DIR);
            }
            if (newest == null) {
                PrintWriter err = spec.commandLine().getErr();
                err.println("shaft-cli codegen: no --session given and no recordings found under "
                        + recordingsDir + "; pass --session <path> explicitly.");
                err.flush();
                return 2;
            }
            args.add("--session");
            args.add(newest.toString());
        }
        return delegate.run(args.toArray(new String[0]), List.of());
    }

    private int compileEcrCheck() {
        String ecrPath = optionValue("--ecr");
        boolean outSpecified = hasOption("--out");
        String outDir = optionValue("--out");
        boolean checkOnly = passthrough.contains("--check");
        if (ecrPath.isBlank()) {
            spec.commandLine().getErr().println("shaft-cli codegen --check requires --ecr <trace.json>");
            return 2;
        }
        if (outSpecified && outDir.isBlank()) {
            spec.commandLine().getErr().println("shaft-cli codegen --out requires a directory path");
            return 2;
        }
        try {
            String rawJson = Files.readString(Path.of(ecrPath));
            com.shaft.capture.ecr.EcrTrace trace = com.shaft.capture.ecr.EcrTraceRecorder.fromJson(rawJson);
            com.shaft.capture.ecr.EcrTraceCompiler.Compiled first =
                    com.shaft.capture.ecr.EcrTraceCompiler.compile(trace);
            com.shaft.capture.ecr.EcrTraceCompiler.Compiled second =
                    com.shaft.capture.ecr.EcrTraceCompiler.compile(trace);
            if (com.shaft.capture.ecr.EcrTraceCompiler.drifted(first.bytes(), second.bytes())) {
                spec.commandLine().getErr().println("ECR compile drifted between consecutive runs.");
                return 1;
            }
            if (!outDir.isBlank()) {
                return handleEcrOutput(Path.of(outDir), first, checkOnly);
            }
            spec.commandLine().getOut().println(first.testJava());
            return 0;
        } catch (Exception exception) {
            spec.commandLine().getErr().println("ECR check failed: " + exception.getMessage());
            return 1;
        }
    }

    private int handleEcrOutput(
            Path outputDir,
            com.shaft.capture.ecr.EcrTraceCompiler.Compiled compiled,
            boolean checkOnly) throws IOException {
        Path normalizedOut = outputDir.toAbsolutePath().normalize();
        ensureNoSymlinkAncestors(normalizedOut);
        Path testFile = resolveSafeChild(normalizedOut, "GeneratedEcrTest.java");
        Path pageFile = resolveSafeChild(normalizedOut, "GeneratedEcrPage.java");
        if (checkOnly) {
            verifyRealOutputDir(normalizedOut);
            return checkOnDiskDrift(outputDir, testFile, pageFile, compiled);
        }
        Files.createDirectories(normalizedOut);
        verifyRealOutputDir(normalizedOut);
        ensureNotSymlink(testFile);
        ensureNotSymlink(pageFile);
        Files.writeString(testFile, compiled.testJava());
        Files.writeString(pageFile, compiled.pageObjectJava());
        spec.commandLine().getOut().println(testFile);
        return 0;
    }

    private static void ensureNoSymlinkAncestors(Path normalizedOut) throws IOException {
        Path cursor = normalizedOut;
        while (cursor != null) {
            if (Files.isSymbolicLink(cursor)) {
                throw new IOException("Refusing symlinked path segment in output directory: " + cursor);
            }
            cursor = cursor.getParent();
        }
    }

    private static void verifyRealOutputDir(Path normalizedOut) throws IOException {
        if (Files.exists(normalizedOut, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && !normalizedOut.toRealPath().equals(normalizedOut)) {
            throw new IOException("Refusing output directory whose real path differs (symlink ancestor): " + normalizedOut);
        }
    }

    private int checkOnDiskDrift(
            Path outputDir,
            Path testFile,
            Path pageFile,
            com.shaft.capture.ecr.EcrTraceCompiler.Compiled compiled) throws IOException {
        if (!Files.isRegularFile(testFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(pageFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            spec.commandLine().getErr().println("ECR drift detected: expected generated files missing in " + outputDir);
            return 1;
        }
        com.shaft.capture.ecr.EcrTraceCompiler.Compiled existing =
                new com.shaft.capture.ecr.EcrTraceCompiler.Compiled(
                        Files.readString(testFile),
                        Files.readString(pageFile));
        if (com.shaft.capture.ecr.EcrTraceCompiler.drifted(existing.bytes(), compiled.bytes())) {
            spec.commandLine().getErr().println("ECR drift detected against existing files in " + outputDir);
            return 1;
        }
        spec.commandLine().getOut().println("ECR_UP_TO_DATE");
        return 0;
    }

    private static Path resolveSafeChild(Path normalizedOut, String fileName) throws IOException {
        Path child = normalizedOut.resolve(fileName).normalize();
        if (!child.startsWith(normalizedOut)) {
            throw new IOException("Refusing path outside output directory: " + child);
        }
        ensureNotSymlink(child);
        return child;
    }

    private static void ensureNotSymlink(Path target) throws IOException {
        if (Files.isSymbolicLink(target)) {
            throw new IOException("Refusing symlink target: " + target);
        }
    }

    private boolean hasOption(String flag) {
        String prefix = flag + "=";
        return passthrough.stream().anyMatch(token -> flag.equals(token) || token.startsWith(prefix));
    }

    private static boolean isEcrFlag(String token) {
        return "--check".equals(token) || "--ecr".equals(token) || token.startsWith("--ecr=");
    }

    private String optionValue(String flag) {
        String prefix = flag + "=";
        for (int i = 0; i < passthrough.size(); i++) {
            String token = passthrough.get(i);
            if (token.startsWith(prefix)) {
                return nonFlagValue(token.substring(prefix.length()));
            }
            if (flag.equals(token) && i + 1 < passthrough.size()) {
                return nonFlagValue(passthrough.get(i + 1));
            }
        }
        return "";
    }

    private static String nonFlagValue(String candidate) {
        return candidate.startsWith("-") ? "" : candidate;
    }

    private static boolean isSessionToken(String token) {
        return "--session".equals(token) || token.startsWith("--session=");
    }

    private static Path newestRecording(Path dir) {
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(file -> {
                        Path name = file.getFileName();
                        return name != null && name.toString().endsWith(".json");
                    })
                    .filter(Files::isRegularFile)
                    .max(Comparator.comparing(CodegenCommand::lastModified))
                    .orElse(null);
        } catch (IOException exception) {
            return null;
        }
    }

    private static FileTime lastModified(Path file) {
        try {
            return Files.getLastModifiedTime(file);
        } catch (IOException exception) {
            return FileTime.fromMillis(0);
        }
    }
}
