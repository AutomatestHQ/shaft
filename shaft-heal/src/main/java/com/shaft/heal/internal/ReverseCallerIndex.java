package com.shaft.heal.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Counts test classes that mention a locator. SHAFT's own heal module is excluded so
 * library tests keep the historical fan-in of one.
 */
final class ReverseCallerIndex {
    private static final int MAX_FILES = 4_000;

    private ReverseCallerIndex() {
        throw new IllegalStateException("Utility class");
    }

    static int impactedTests(String locator) {
        if (locator == null || locator.isBlank() || locator.length() < 3) {
            return 0;
        }
        Path root = scanRoot();
        if (!Files.isDirectory(root)) {
            return 0;
        }
        int seen = 0;
        int hits = 0;
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                if (seen >= MAX_FILES) {
                    break;
                }
                if (!Files.isRegularFile(file) || !isTestArtifact(file)) {
                    continue;
                }
                seen++;
                if (contains(file, locator) || contains(file, needle(locator))) {
                    hits++;
                }
            }
        } catch (IOException ignored) {
            return 0;
        }
        return Math.max(hits, scipIndexHits(root, locator));
    }

    private static int scipIndexHits(Path root, String locator) {
        Path scipIndex = root.resolve(".shaft").resolve("scip.index");
        if (!Files.isRegularFile(scipIndex)) {
            return 0;
        }
        String shortNeedle = needle(locator);
        try (Stream<String> lines = Files.lines(scipIndex, StandardCharsets.UTF_8)) {
            return (int) lines
                    .filter(line -> line.contains(locator) || line.contains(shortNeedle))
                    .count();
        } catch (IOException ignored) {
            return 0;
        }
    }

    private static Path scanRoot() {
        String configured = System.getProperty("shaft.heal.blastRadiusRoot", "");
        if (!configured.isBlank()) {
            return Path.of(configured);
        }
        Path cwd = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        Path cwdName = cwd.getFileName();
        if (cwdName != null && "shaft-heal".equals(cwdName.toString())) {
            return cwd.resolve("missing-blast-radius-root");
        }
        if (Files.isDirectory(cwd.resolve("shaft-heal")) && Files.isDirectory(cwd.resolve("shaft-engine"))) {
            return cwd.resolve("missing-blast-radius-root");
        }
        return cwd;
    }

    private static boolean isTestArtifact(Path file) {
        Path fileName = file.getFileName();
        if (fileName == null) {
            return false;
        }
        String name = fileName.toString();
        String path = file.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        boolean testName = name.endsWith("Test.java") || name.endsWith("Test.class") || name.endsWith("Tests.java");
        return testName && (path.contains("/test/") || path.contains("/test-classes/") || name.endsWith("Test.java"));
    }

    private static String needle(String locator) {
        int split = locator.lastIndexOf(": ");
        if (split < 0 || split + 2 >= locator.length()) {
            return locator;
        }
        String value = locator.substring(split + 2).trim();
        return value.length() < 3 ? locator : value;
    }

    private static boolean contains(Path file, String locator) {
        if (locator == null || locator.isBlank()) {
            return false;
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            String text = new String(bytes, StandardCharsets.ISO_8859_1);
            return text.contains(locator);
        } catch (IOException ignored) {
            return false;
        }
    }
}
