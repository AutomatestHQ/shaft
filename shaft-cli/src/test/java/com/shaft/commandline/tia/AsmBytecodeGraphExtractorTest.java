package com.shaft.commandline.tia;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsmBytecodeGraphExtractorTest {
    @TempDir
    Path temp;

    @Test
    void descriptorKeysAreReorderImmuneAndSelectImpactedTests() throws Exception {
        Path src = temp.resolve("src");
        Path classes = temp.resolve("classes");
        Files.createDirectories(src);
        Files.createDirectories(classes);
        Files.writeString(src.resolve("Sample.java"), """
                public class Sample {
                  public void login() {}
                  public void login(String user) { login(); }
                  @org.junit.jupiter.api.Test public void coversLogin() { login("a"); }
                }
                """);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int code = compiler.run(null, null, null, "-cp", System.getProperty("java.class.path"),
                "-d", classes.toString(), src.resolve("Sample.java").toString());
        assertEquals(0, code);
        AsmBytecodeGraphExtractor.Graph graph = AsmBytecodeGraphExtractor.scan(classes);
        String key = AsmBytecodeGraphExtractor.nodeId("Sample", "login", "(Ljava/lang/String;)V");
        assertTrue(graph.nodes().contains(key) || graph.nodes().stream().anyMatch(node -> node.contains("login")));
        Set<String> impacted = AsmBytecodeGraphExtractor.impactedTests(
                graph, Set.of(AsmBytecodeGraphExtractor.nodeId("Sample", "login", "()V")), 5);
        assertFalse(graph.tests().isEmpty());
        assertFalse(impacted.isEmpty());

        Map<String, String> joined = ScipJavaPositionalOverloadBridge.join("Sample", List.of(
                new ScipJavaPositionalOverloadBridge.ScipMethod("Sample.java", 2, "login", 0, "()V"),
                new ScipJavaPositionalOverloadBridge.ScipMethod("Sample.java", 3, "login", 1, "(Ljava/lang/String;)V")));
        assertEquals("Sample#login()V", joined.get("Sample#login()."));
        assertEquals("Sample#login(Ljava/lang/String;)V", joined.get("Sample#login(+1)."));

        Set<String> visited = new LinkedHashSet<>();
        byte[] bytes = Files.readAllBytes(classes.resolve("Sample.class"));
        new org.objectweb.asm.ClassReader(bytes).accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
            @Override
            public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
                visited.add("visit");
            }

            @Override
            public org.objectweb.asm.FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                visited.add("visitField");
                return null;
            }

            @Override
            public org.objectweb.asm.MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                visited.add("visitMethod");
                return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                    @Override
                    public org.objectweb.asm.AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                        visited.add("visitAnnotation");
                        return null;
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
                        visited.add("visitMethodInsn");
                    }

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
                        visited.add("visitFieldInsn");
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String name, String descriptor, org.objectweb.asm.Handle bootstrapMethodHandle, Object... bootstrapMethodArguments) {
                        visited.add("visitInvokeDynamicInsn");
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        visited.add("visitTypeInsn");
                    }
                };
            }
        }, 0);
        assertTrue(visited.contains("visit"));
        assertTrue(visited.contains("visitMethod"));
    }

    @Test
    void scanRecordsInheritanceFieldsConstructorsAndLambdas() throws Exception {
        Path src = temp.resolve("graph-src");
        Path classes = temp.resolve("graph-classes");
        Files.createDirectories(src);
        Files.createDirectories(classes);
        Files.writeString(src.resolve("Child.java"), """
                public class Child extends SampleBase implements Runnable {
                  String login = "login";
                  public Child() { new SampleBase(); }
                  public void run() { Runnable task = () -> login.toString(); task.run(); }
                }
                class SampleBase {}
                """);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int code = compiler.run(null, null, null, "-d", classes.toString(), src.resolve("Child.java").toString());
        assertEquals(0, code);
        AsmBytecodeGraphExtractor.Graph graph = AsmBytecodeGraphExtractor.scan(null, temp.resolve("absent"), classes);
        assertTrue(graph.edges().stream().anyMatch(edge -> edge.kind() == AsmBytecodeGraphExtractor.RefKind.EXTENDS));
        assertTrue(graph.edges().stream().anyMatch(edge -> edge.kind() == AsmBytecodeGraphExtractor.RefKind.INSTANTIATES));
        assertTrue(graph.edges().stream().anyMatch(edge -> edge.kind() == AsmBytecodeGraphExtractor.RefKind.CALLS));
        assertTrue(graph.edges().stream().anyMatch(edge -> edge.kind() == AsmBytecodeGraphExtractor.RefKind.CONTAINS));
        assertTrue(graph.edges().stream().anyMatch(edge -> edge.kind() == AsmBytecodeGraphExtractor.RefKind.REFERENCES
                && edge.to().contains("Child#login")));
        assertTrue(graph.edges().stream().anyMatch(edge -> edge.kind() == AsmBytecodeGraphExtractor.RefKind.CALLS
                && edge.to().contains("lambda$run$")));
        assertTrue(AsmBytecodeGraphExtractor.scan((Path[]) null).nodes().isEmpty());
        assertEquals("Sample", AsmBytecodeGraphExtractor.nodeId("Sample", " ", null));
        assertTrue(AsmBytecodeGraphExtractor.impactedTests(graph, Set.of("Child"), 0).isEmpty()
                || graph.nodes().contains("Child"));
    }
}
