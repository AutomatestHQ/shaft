package com.shaft.dashboard.results;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AllureBatchStagerTest {

    @Test
    void stagesMultipleDirsHandlesCollisionsSymlinksAndCustomGenerator(@TempDir Path temp) throws Exception {
        Path dir1 = Files.createDirectories(temp.resolve("r1"));
        Path dir2 = Files.createDirectories(temp.resolve("r2"));
        Files.createDirectories(dir1.resolve("nested-subdir"));
        Files.writeString(dir1.resolve("a-result.json"), "{\"uuid\":\"1\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        Files.writeString(dir2.resolve("a-result.json"), "{\"uuid\":\"2\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        Files.writeString(dir2.resolve("b-result.json"), "{\"uuid\":\"3\",\"status\":\"passed\"}", StandardCharsets.UTF_8);

        Path secretTarget = Files.writeString(temp.resolve("secret.txt"), "top-secret", StandardCharsets.UTF_8);
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(dir1.resolve("escape-link.json"), secretTarget);
            symlinkCreated = true;
        } catch (UnsupportedOperationException | IOException ignored) {
            // Symlink creation may be restricted on some OS setups.
        }

        // Empty/missing directories fail cleanly
        Path outDir = temp.resolve("out");
        assertThrows(IllegalStateException.class, () -> AllureBatchStager.generateFromDirs(
                Arrays.asList(null, temp.resolve("missing")), outDir, true, staging -> null));

        // Custom generator returning null or missing path throws IllegalStateException
        assertThrows(IllegalStateException.class, () -> AllureBatchStager.generateFromDirs(
                List.of(dir1), outDir, true, staging -> null));
        assertThrows(IllegalStateException.class, () -> AllureBatchStager.generateFromDirs(
                List.of(dir1), outDir, true, staging -> temp.resolve("does-not-exist.html")));

        // Custom generator writing outside outputDir gets copied into outputDir/index.html
        Path externalReport = Files.writeString(temp.resolve("external-report.html"), "<html>ok</html>", StandardCharsets.UTF_8);
        AllureBatchStager.BatchReportResult externalRes = AllureBatchStager.generateFromDirs(
                Arrays.asList(null, temp.resolve("missing"), dir1, dir2),
                outDir,
                true,
                staging -> {
                    try (var files = Files.list(staging)) {
                        assertEquals(3L, files.count(), "Colliding filenames must be deduplicated");
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                    return externalReport;
                });
        assertEquals(3, externalRes.mergedResultFiles());
        assertEquals(symlinkCreated ? 1 : 0, externalRes.skippedSymlinks());
        assertEquals(outDir.resolve("index.html").toAbsolutePath().normalize(), externalRes.reportFile());
        assertTrue(Files.isRegularFile(externalRes.reportFile()));

        // Custom generator writing directly inside outputDir returns normalized file without re-copy
        Path insideReport = Files.writeString(outDir.resolve("direct.html"), "<html>direct</html>", StandardCharsets.UTF_8);
        AllureBatchStager.BatchReportResult insideRes = AllureBatchStager.generateFromDirs(
                List.of(dir1), outDir, false, staging -> insideReport);
        assertEquals(insideReport.toAbsolutePath().normalize(), insideRes.reportFile());
    }

    @Test
    void invokesAllureCliSuccessFailureAndBoundedDrain(@TempDir Path temp) throws Exception {
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            return;
        }
        Path staging = Files.createDirectories(temp.resolve("staging"));
        Files.writeString(staging.resolve("1-result.json"), "{\"uuid\":\"1\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        Path outDir = Files.createDirectories(temp.resolve("cli-out"));

        Path okScript = temp.resolve("fake-allure-ok.sh");
        Files.writeString(okScript, """
                #!/bin/sh
                out=""
                while [ $# -gt 0 ]; do
                  if [ "$1" = "-o" ]; then out="$2"; shift; fi
                  shift
                done
                mkdir -p "$out"
                printf '<html>ok</html>' > "$out/index.html"
                exit 0
                """, StandardCharsets.UTF_8);
        okScript.toFile().setExecutable(true);

        Path generated = AllureBatchStager.invokeAllureCli(okScript.toString(), staging, outDir, true);
        assertEquals(outDir.resolve("index.html"), generated);
        assertTrue(Files.isRegularFile(generated));

        Path generatedMulti = AllureBatchStager.invokeAllureCli(okScript.toString(), staging, outDir, false);
        assertTrue(Files.isRegularFile(generatedMulti));

        Path failScript = temp.resolve("fake-allure-fail.sh");
        Files.writeString(failScript, """
                #!/bin/sh
                i=0
                while [ $i -lt 200 ]; do
                  printf '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\\n'
                  i=$((i + 1))
                done
                exit 2
                """, StandardCharsets.UTF_8);
        failScript.toFile().setExecutable(true);

        IOException ex = assertThrows(IOException.class,
                () -> AllureBatchStager.invokeAllureCli(failScript.toString(), staging, outDir, true));
        assertTrue(ex.getMessage().contains("exited with code 2"));
    }

    @Test
    void coversReflectiveAllureGeneratorAndDoctorUnavailableEdgeBranches(@TempDir Path temp) throws Exception {
        ShaftReflectiveAllureReportGenerator gen = new ShaftReflectiveAllureReportGenerator();
        assertTrue(gen.isAvailable());
        assertEquals(0, gen.priority());

        Path staged = Files.createDirectories(temp.resolve("staged"));
        Files.writeString(staged.resolve("1-result.json"),
                "{\"uuid\":\"1\",\"name\":\"reflective\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        Path outDir = temp.resolve("reflective-out");
        Path html = gen.generate(staged, outDir, true);
        assertTrue(Files.isRegularFile(html));

        // Failing provider isAvailable() falls back gracefully to unavailable mode
        DoctorAnalyticsProvider brokenProvider = new DoctorAnalyticsProvider() {
            @Override
            public boolean isAvailable() {
                throw new RuntimeException("simulated linkage problem");
            }

            @Override
            public Map<String, Object> analyze(Path repoRoot, String archiveFolder, int window, int threshold) {
                return Map.of();
            }

            @Override
            public Map<String, Object> confirmLabel(Path repoRoot, String signature, String causeToken) {
                return Map.of();
            }

            @Override
            public Map<String, Object> updateMute(Path repoRoot, Map<String, Object> body) {
                return Map.of();
            }
        };
        DoctorAnalyticsBridge bridge = new DoctorAnalyticsBridge(temp, brokenProvider);
        assertFalse(bridge.isDoctorAvailable());
        Map<String, Object> unavailable = bridge.analyze("  20261214-run  ", -1, 0);
        assertEquals("20261214-run", unavailable.get("source"));
        assertEquals(10, unavailable.get("window"));
        assertEquals(3, unavailable.get("threshold"));
    }
}
