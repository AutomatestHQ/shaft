package com.shaft.commandline.command;

import com.shaft.commandline.tia.AsmBytecodeGraphExtractor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestImpactCommandTest {
    @TempDir
    Path temp;

    @Test
    void pomChangesFallBackToFullModule() {
        StringWriter out = new StringWriter();
        int exit = new CommandLine(new TestImpactCommand())
                .setOut(new PrintWriter(out, true))
                .execute("--since", "pom.xml");
        assertEquals(0, exit);
        assertEquals("\"FULL_MODULE\"", out.toString().trim());
        StringWriter plainOut = new StringWriter();
        int plainExit = new CommandLine(new TestImpactCommand())
                .setOut(new PrintWriter(plainOut, true))
                .execute("--since", "pom.xml", "--format", "maven-Dtest");
        assertEquals(0, plainExit);
        assertEquals("FULL_MODULE", plainOut.toString().trim());
        assertTrue(TestImpactCommand.requiresFullModule(List.of("module.properties")));
        assertFalse(TestImpactCommand.requiresFullModule(null));
        assertFalse(TestImpactCommand.requiresFullModule(List.of("Sample.java")));
    }

    @Test
    void changedSourcesSelectCoveringTestsInEachFormat() throws Exception {
        Path src = temp.resolve("src");
        Path classes = temp.resolve("classes");
        Files.createDirectories(src);
        Files.createDirectories(classes);
        Files.writeString(src.resolve("Sample.java"), """
                public class Sample {
                  public void login() {}
                  @org.junit.jupiter.api.Test public void coversLogin() { login(); }
                }
                """);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int code = compiler.run(null, null, null, "-d", classes.toString(), src.resolve("Sample.java").toString());
        assertEquals(0, code);

        String login = AsmBytecodeGraphExtractor.nodeId("Sample", "login", "()V");
        assertEquals("Sample", TestImpactCommand.toInternalClass("src/main/java/Sample.java"));
        assertEquals("com/shaft/Sample", TestImpactCommand.toInternalClass("shaft-cli/src/test/java/com/shaft/Sample.java"));
        assertEquals("", TestImpactCommand.toInternalClass("README.md"));
        assertEquals("HEAD", TestImpactCommand.checkedGitRef("HEAD"));
        assertThrows(IllegalArgumentException.class, () -> TestImpactCommand.checkedGitRef("bad..ref"));

        AsmBytecodeGraphExtractor.Graph graph = AsmBytecodeGraphExtractor.scan(classes);
        Set<String> nodes = TestImpactCommand.changedClassNodes(
                List.of("src\\main\\java\\Sample.java", "notes.txt"), graph);
        assertTrue(nodes.stream().anyMatch(node -> node.contains("login")));
        assertTrue(TestImpactCommand.changedClassNodes(List.of("Sample.java"), null).isEmpty());

        StringWriter json = new StringWriter();
        int jsonExit = new CommandLine(new TestImpactCommand())
                .setOut(new PrintWriter(json, true))
                .execute("--classes", classes.toString(), "--test-classes", classes.toString(),
                        "--changed", login, "--format", "json", "--max-hops", "5");
        assertEquals(0, jsonExit);
        assertTrue(json.toString().trim().startsWith("["));
        assertTrue(json.toString().contains("\"Sample#coversLogin()V\""));

        StringWriter maven = new StringWriter();
        int mavenExit = new CommandLine(new TestImpactCommand())
                .setOut(new PrintWriter(maven, true))
                .execute("--classes", classes.toString(), "--test-classes", temp.resolve("missing").toString(),
                        "--changed", login, "--format", "maven-Dtest");
        assertEquals(0, mavenExit);
        assertEquals("Sample#coversLogin", maven.toString().trim());

        StringWriter junit = new StringWriter();
        int junitExit = new CommandLine(new TestImpactCommand())
                .setOut(new PrintWriter(junit, true))
                .execute("--classes", classes.toString(), "--test-classes", classes.toString(),
                        "--changed", login, "--format", "junit-select");
        assertEquals(0, junitExit);
        assertEquals("Sample#coversLogin", junit.toString().trim());
        assertEquals("com.foo.BarTest#baz", TestImpactCommand.toJunitMethodSelector("com/foo/BarTest#baz()V"));
        assertEquals("com.foo.BarTest", TestImpactCommand.toJunitMethodSelector("com/foo/BarTest"));
        assertEquals("", TestImpactCommand.toJunitMethodSelector(" "));
    }

    @Test
    void sinceHeadScansTheCompiledTreeWhenGitReportsNoModuleFallback() throws Exception {
        Path classes = temp.resolve("classes");
        Files.createDirectories(classes);
        StringWriter out = new StringWriter();
        int exit = new CommandLine(new TestImpactCommand())
                .setOut(new PrintWriter(out, true))
                .execute("--since", "HEAD", "--classes", classes.toString(),
                        "--test-classes", classes.toString(), "--format", "json");
        assertEquals(0, exit);
        assertFalse(out.toString().isBlank());
    }
}
