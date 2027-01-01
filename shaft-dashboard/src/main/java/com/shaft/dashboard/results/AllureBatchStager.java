package com.shaft.dashboard.results;

import com.shaft.dashboard.internal.DashboardJson;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Zero-engine-dependency batch stager for Allure results (#8874). Safely copies non-symlink files
 * from one or more {@code allure-results} directories into a temporary staging folder and invokes
 * either a supplied generator function, a {@link ServiceLoader}-discovered {@link AllureReportGenerator},
 * or the local {@code allure} CLI executable.
 */
public final class AllureBatchStager {

    private static final long CLI_TIMEOUT_SECONDS = 120L;
    private static final int MAX_CLI_OUTPUT_BYTES = 32 * 1024;

    /** Result of staging and generating a consolidated Allure HTML report. */
    public record BatchReportResult(Path reportFile, int mergedResultFiles, int skippedSymlinks) {}

    private AllureBatchStager() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Stages all regular non-symlink files from {@code resultDirs} and generates an Allure report
     * using {@code customGenerator} when supplied, or the default SPI / CLI generator otherwise.
     */
    public static BatchReportResult generateFromDirs(
            List<Path> resultDirs,
            Path outputDirectory,
            boolean singleFile,
            @Nullable Function<Path, Path> customGenerator) throws IOException {
        Objects.requireNonNull(resultDirs, "resultDirs");
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Path normalizedOut = outputDirectory.toAbsolutePath().normalize();
        Files.createDirectories(normalizedOut);

        Path stagingDir = Files.createTempDirectory("shaft-dashboard-allure-stage-");
        try {
            int[] counts = stageResultDirectories(resultDirs, stagingDir);
            if (counts[0] == 0) {
                throw new IllegalStateException("No Allure result files found in supplied directories");
            }
            Path reportFile = invokeGenerator(stagingDir, normalizedOut, singleFile, customGenerator);
            if (reportFile == null || !Files.isRegularFile(reportFile)) {
                throw new IllegalStateException("Allure report file was not generated");
            }
            Path finalReport = copyIntoOutputIfNeeded(reportFile, normalizedOut);
            return new BatchReportResult(finalReport, counts[0], counts[1]);
        } finally {
            deleteQuietly(stagingDir);
        }
    }

    private static int[] stageResultDirectories(List<Path> resultDirs, Path stagingDir) throws IOException {
        int merged = 0;
        int skippedSymlinks = 0;
        int dirIdx = 0;
        for (Path dir : resultDirs) {
            dirIdx++;
            if (dir == null || Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            Path normalizedDir = dir.toAbsolutePath().normalize();
            try (Stream<Path> stream = Files.list(normalizedDir)) {
                List<Path> entries = stream.sorted(Comparator.comparing(DashboardJson::fileNameOf)).toList();
                for (Path entry : entries) {
                    if (Files.isSymbolicLink(entry)) {
                        skippedSymlinks++;
                        continue;
                    }
                    if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    String name = DashboardJson.fileNameOf(entry);
                    Path dest = stagingDir.resolve(name);
                    int collisionSeq = 0;
                    while (Files.exists(dest)) {
                        collisionSeq++;
                        dest = stagingDir.resolve("s" + dirIdx + "_" + collisionSeq + "_" + name);
                    }
                    Files.copy(entry, dest, StandardCopyOption.REPLACE_EXISTING);
                    merged++;
                }
            }
        }
        return new int[]{merged, skippedSymlinks};
    }

    private static @Nullable Path invokeGenerator(
            Path stagingDir,
            Path outputDir,
            boolean singleFile,
            @Nullable Function<Path, Path> customGenerator) throws IOException {
        if (customGenerator != null) {
            return customGenerator.apply(stagingDir);
        }
        AllureReportGenerator spi = discoverSpiGenerator();
        if (spi != null) {
            return spi.generate(stagingDir, outputDir, singleFile);
        }
        return invokeAllureCli(stagingDir, outputDir, singleFile);
    }

    private static @Nullable AllureReportGenerator discoverSpiGenerator() {
        AllureReportGenerator best = null;
        try {
            var it = ServiceLoader.load(AllureReportGenerator.class).iterator();
            while (it.hasNext()) {
                try {
                    AllureReportGenerator candidate = it.next();
                    if (candidate != null && candidate.isAvailable()
                            && (best == null || candidate.priority() > best.priority())) {
                        best = candidate;
                    }
                } catch (ServiceConfigurationError | LinkageError ignored) {
                    // Ignore optional SPI provider whose runtime classes are absent.
                }
            }
        } catch (ServiceConfigurationError | LinkageError ignored) {
            // Fall back to CLI invocation.
        }
        return best;
    }

    private static Path invokeAllureCli(Path stagingDir, Path outputDir, boolean singleFile) throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return invokeAllureCli(windows ? "allure.bat" : "allure", stagingDir, outputDir, singleFile);
    }

    static Path invokeAllureCli(String exe, Path stagingDir, Path outputDir, boolean singleFile) throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> cmd = new ArrayList<>();
        cmd.add(exe);
        cmd.add("generate");
        cmd.add(stagingDir.toString());
        cmd.add("--clean");
        if (singleFile) {
            cmd.add("--single-file");
        }
        cmd.add("-o");
        cmd.add(outputDir.toString());

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.redirectInput(ProcessBuilder.Redirect.from(new File(windows ? "NUL" : "/dev/null")));
        Process proc = pb.start();
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        Thread drain = new Thread(() -> drainBounded(proc.getInputStream(), captured), "shaft-allure-cli-drain");
        drain.setDaemon(true);
        drain.start();
        try {
            boolean finished = proc.waitFor(CLI_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                proc.waitFor(5L, TimeUnit.SECONDS);
                drain.join(2_000L);
                throw new IOException("Allure CLI timed out after " + CLI_TIMEOUT_SECONDS + "s");
            }
            drain.join(2_000L);
            if (proc.exitValue() != 0) {
                String output = captured.toString(StandardCharsets.UTF_8).trim();
                throw new IOException("Allure CLI exited with code " + proc.exitValue() + ": " + output);
            }
        } catch (InterruptedException e) {
            proc.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while running Allure CLI", e);
        }
        return outputDir.resolve("index.html");
    }

    private static void drainBounded(InputStream in, ByteArrayOutputStream out) {
        byte[] buf = new byte[4096];
        int kept = 0;
        try {
            int n;
            while ((n = in.read(buf)) != -1) {
                if (kept < MAX_CLI_OUTPUT_BYTES) {
                    int toWrite = Math.min(n, MAX_CLI_OUTPUT_BYTES - kept);
                    out.write(buf, 0, toWrite);
                    kept += toWrite;
                }
            }
        } catch (IOException ignored) {
            // Stream closed on process termination.
        }
    }

    private static Path copyIntoOutputIfNeeded(Path reportFile, Path outputDir) throws IOException {
        Path normalized = reportFile.toAbsolutePath().normalize();
        if (normalized.startsWith(outputDir)) {
            return normalized;
        }
        Path dest = outputDir.resolve("index.html");
        Files.copy(normalized, dest, StandardCopyOption.REPLACE_EXISTING);
        return dest;
    }

    private static void deleteQuietly(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }
}
