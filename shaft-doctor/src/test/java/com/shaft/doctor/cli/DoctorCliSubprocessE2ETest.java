package com.shaft.doctor.cli;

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
 * Real child-JVM subprocess E2E tests for {@link DoctorCli} covering Allure failure diagnosis,
 * graceful invalid-argument diagnostics, and zero leaked child processes (#8829).
 */
class DoctorCliSubprocessE2ETest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void analyzesAllureFailureFixtureInRealSubprocessAndWritesArtifacts(@TempDir Path tempDir) throws Exception {
        Path inputDir = Files.createDirectories(tempDir.resolve("allure-results"));
        Files.writeString(inputDir.resolve("timeout-result.json"), """
                {
                  "uuid": "doctor-e2e-1",
                  "historyId": "doctor-e2e-1",
                  "name": "checkoutWaitsForSpinner",
                  "fullName": "com.shaft.sample.CheckoutTest.checkoutWaitsForSpinner",
                  "status": "failed",
                  "start": 100,
                  "stop": 250,
                  "statusDetails": {
                    "message": "TimeoutException: Expected condition failed: waiting for visibility of element",
                    "trace": "org.openqa.selenium.TimeoutException: Timed out after 10 seconds"
                  },
                  "labels": [
                    {"name": "testClass", "value": "com.shaft.sample.CheckoutTest"},
                    {"name": "testMethod", "value": "checkoutWaitsForSpinner"}
                  ]
                }
                """, StandardCharsets.UTF_8);
        Path outputDir = tempDir.resolve("doctor-out");

        SubprocessOutcome outcome = invokeDoctorCli(tempDir,
                "analyze",
                "--input", inputDir.toString(),
                "--allowed-root", tempDir.toString(),
                "--output-dir", outputDir.toString());

        assertEquals(0, outcome.exitCode(), "stderr: " + outcome.stderr() + " stdout: " + outcome.stdout());
        JsonNode summary = JSON.readTree(outcome.stdout().trim());
        assertEquals("TIMING_SYNCHRONIZATION", summary.path("primaryCause").asString());
        assertFalse(summary.path("bundleId").asString().isBlank());
        assertTrue(Files.isRegularFile(Path.of(summary.path("bundlePath").asString())));
        assertTrue(Files.isRegularFile(Path.of(summary.path("jsonReportPath").asString())));
        assertTrue(Files.isRegularFile(Path.of(summary.path("markdownReportPath").asString())));
        assertEquals(0, outcome.remainingDescendants(), "Subprocess must leave zero leaked descendants");
    }

    @Test
    void returnsGracefulDiagnosticOnUnknownSubcommandInRealSubprocess(@TempDir Path tempDir) throws Exception {
        SubprocessOutcome outcome = invokeDoctorCli(tempDir, "nonexistent-command");
        assertEquals(1, outcome.exitCode());
        assertTrue(outcome.stderr().contains("SHAFT Doctor command failed"), outcome.stderr());
        assertTrue(outcome.stderr().contains("Usage:"), outcome.stderr());
        assertEquals(0, outcome.remainingDescendants());
    }

    private static SubprocessOutcome invokeDoctorCli(Path tempDir, String... cliArgs) throws Exception {
        Path argFile = tempDir.resolve("doctor-cli.args");
        String classpath = System.getProperty("java.class.path").replace("\\", "/").replace("\"", "\\\"");
        Files.writeString(
                argFile,
                "-cp" + System.lineSeparator() + "\"" + classpath + "\"" + System.lineSeparator()
                        + DoctorCli.class.getName() + System.lineSeparator(),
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
                throw new AssertionError("DoctorCli subprocess timed out");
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
