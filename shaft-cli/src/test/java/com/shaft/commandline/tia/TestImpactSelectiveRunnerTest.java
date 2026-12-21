package com.shaft.commandline.tia;

import com.shaft.commandline.command.TestImpactCommand;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestImpactSelectiveRunnerTest {
    @TempDir
    Path temp;

    @Test
    void changedLoginSelectsOnlyCoveringTestsAndPomFallsBack() throws Exception {
        Path src = temp.resolve("src");
        Path classes = temp.resolve("classes");
        Files.createDirectories(src);
        Files.createDirectories(classes);
        Files.writeString(src.resolve("Sample.java"), """
                public class Sample {
                  public void login() {}
                  public void other() {}
                  @org.junit.jupiter.api.Test public void coversLogin() { login(); }
                  @org.junit.jupiter.api.Test public void coversOther() { other(); }
                }
                """);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int code = compiler.run(null, null, null, "-cp", System.getProperty("java.class.path"),
                "-d", classes.toString(), src.resolve("Sample.java").toString());
        assertEquals(0, code);
        AsmBytecodeGraphExtractor.Graph graph = AsmBytecodeGraphExtractor.scan(classes);
        Set<String> fileNodes = TestImpactCommand.changedClassNodes(List.of("src/main/java/Sample.java"), graph);
        assertTrue(fileNodes.stream().anyMatch(node -> node.contains("login")));
        Set<String> impacted = AsmBytecodeGraphExtractor.impactedTests(
                graph, Set.of(AsmBytecodeGraphExtractor.nodeId("Sample", "login", "()V")), 5);
        assertTrue(impacted.stream().anyMatch(node -> node.contains("coversLogin")));
        assertFalse(impacted.stream().anyMatch(node -> node.contains("coversOther")));
        assertTrue(TestImpactCommand.requiresFullModule(List.of("pom.xml")));

        StringWriter out = new StringWriter();
        int exit = new CommandLine(new TestImpactCommand())
                .setOut(new PrintWriter(out, true))
                .execute("--since", "pom.xml");
        assertEquals(0, exit);
        assertTrue(out.toString().contains("FULL_MODULE"));
    }
}
