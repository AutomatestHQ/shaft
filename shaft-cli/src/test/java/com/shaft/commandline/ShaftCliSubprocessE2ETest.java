package com.shaft.commandline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real child-JVM subprocess E2E tests for {@link ShaftCli} exercising command dispatch,
 * setup catalog JSON output, graceful error recovery, and zero leaked child processes (#8829).
 */
class ShaftCliSubprocessE2ETest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void dispatchesVersionSetupCatalogAndDoctorCommandsInRealSubprocess(@TempDir Path tempDir) throws Exception {
        SubprocessOutcome version = invokeShaftCli(tempDir, "--version");
        assertEquals(0, version.exitCode(), version.stderr());
        assertTrue(version.stdout().trim().startsWith("shaft-cli"), version.stdout());
        assertEquals(0, version.remainingDescendants());

        SubprocessOutcome catalog = invokeShaftCli(tempDir, "setup", "catalog", "--json");
        assertEquals(0, catalog.exitCode(), catalog.stderr());
        JsonNode catalogJson = JSON.readTree(catalog.stdout().trim());
        assertTrue(catalogJson.isObject() || catalogJson.isArray(), catalog.stdout());
        assertFalse(catalog.stdout().isBlank());
        assertEquals(0, catalog.remainingDescendants());

        SubprocessOutcome unknownDoctor = invokeShaftCli(tempDir, "doctor", "envv");
        assertEquals(2, unknownDoctor.exitCode(), "Unknown doctor action must exit with usage code 2");
        assertTrue(unknownDoctor.stderr().contains("Did you mean `env`?"), unknownDoctor.stderr());
        assertEquals(0, unknownDoctor.remainingDescendants());

        SubprocessOutcome mobileHelp = invokeShaftCli(tempDir, "mobile", "--help");
        assertEquals(0, mobileHelp.exitCode(), mobileHelp.stderr());
        assertTrue(mobileHelp.stdout().contains("xtool"), mobileHelp.stdout());
        assertEquals(0, mobileHelp.remainingDescendants());
    }

    private static SubprocessOutcome invokeShaftCli(Path tempDir, String... cliArgs) throws Exception {
        Path argFile = tempDir.resolve("shaft-cli-e2e.args");
        String classpath = System.getProperty("java.class.path").replace("\\", "/").replace("\"", "\\\"");
        Files.writeString(
                argFile,
                "-cp" + System.lineSeparator() + "\"" + classpath + "\"" + System.lineSeparator()
                        + ShaftCli.class.getName() + System.lineSeparator(),
                StandardCharsets.UTF_8);
        List<String> command = new ArrayList<>();
        command.add(javaExecutable());
        command.add("@" + argFile);
        command.addAll(List.of(cliArgs));

        Process process = new ProcessBuilder(command).directory(tempDir.toFile()).start();
        CompletableFuture<String> stdoutFuture = readStreamAsync(process.getInputStream());
        CompletableFuture<String> stderrFuture = readStreamAsync(process.getErrorStream());
        List<ProcessHandle> observedDescendants = List.of();
        try {
            boolean finished = process.waitFor(30, TimeUnit.SECONDS);
            observedDescendants = process.toHandle().descendants().toList();
            if (!finished) {
                observedDescendants.forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new AssertionError("ShaftCli subprocess timed out");
            }
        } finally {
            if (process.isAlive()) {
                process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
        String stdout = stdoutFuture.get(5, TimeUnit.SECONDS);
        String stderr = stderrFuture.get(5, TimeUnit.SECONDS);
        long aliveDescendants = observedDescendants.stream().filter(ProcessHandle::isAlive).count()
                + process.toHandle().descendants().filter(ProcessHandle::isAlive).count();
        return new SubprocessOutcome(process.exitValue(), stdout, stderr, aliveDescendants);
    }

    private static CompletableFuture<String> readStreamAsync(InputStream stream) {
        return CompletableFuture.supplyAsync(() -> {
            try (stream) {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                return "";
            }
        });
    }

    private static String javaExecutable() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
    }

    private record SubprocessOutcome(int exitCode, String stdout, String stderr, long remainingDescendants) {
    }
}
