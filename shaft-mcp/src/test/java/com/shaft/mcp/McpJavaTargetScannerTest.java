package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class McpJavaTargetScannerTest {

    @Test
    void extractsPackageLinearlyWithoutBacktrackingRegex() {
        assertEquals("com.shaft.example", McpJavaTargetScanner.extractPackage("package com.shaft.example;\nclass A {}"));
        assertEquals("a.b_2.$c", McpJavaTargetScanner.extractPackage("  package \t a.b_2.$c ;"));
        assertEquals("real.pkg", McpJavaTargetScanner.extractPackage("mypackage bad;\npackage not valid\npackage real.pkg;"));
        assertEquals("", McpJavaTargetScanner.extractPackage("package no_semicolon\nclass A {}"));
        assertEquals("", McpJavaTargetScanner.extractPackage("package 123invalid;"));
        assertEquals("", McpJavaTargetScanner.extractPackage("class A {}"));
        assertEquals("", McpJavaTargetScanner.extractPackage("packagefoo;"));
        assertEquals("", McpJavaTargetScanner.extractPackage("package a. ;"));
        assertEquals("", McpJavaTargetScanner.extractPackage("package a.b"));
        assertEquals("$a._1", McpJavaTargetScanner.extractPackage("package\u000B\f\r\n $a._1 ;"));
        assertEquals("", McpJavaTargetScanner.extractPackage("package a"));
    }

    @Test
    void scanPopulatesCandidatePackageFromLinearParser(@TempDir Path tempDir) throws Exception {
        Path pkgDir = tempDir.resolve("src/test/java/com/shaft/demo");
        Files.createDirectories(pkgDir);
        Files.writeString(
                pkgDir.resolve("SampleTest.java"),
                "package com.shaft.demo;\nclass SampleTest { SHAFT.GUI.WebDriver driver; @Test void run() {} }\n");
        List<McpJavaTargetScanner.Candidate> candidates = new McpJavaTargetScanner().scan(tempDir, 5);
        assertEquals(1, candidates.size());
        assertEquals("com.shaft.demo", candidates.get(0).packageName());
    }
}
