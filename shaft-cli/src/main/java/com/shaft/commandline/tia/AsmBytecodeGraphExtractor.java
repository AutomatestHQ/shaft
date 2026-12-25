package com.shaft.commandline.tia;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * ASM 9.11.1 canonical JVM-descriptor graph extractor. Node ids are reorder-immune
 * {@code internalClass#member+erasedDescriptor} keys.
 */
public final class AsmBytecodeGraphExtractor {
    /**
     * Graph edge kinds.
     */
    public enum RefKind {
        CALLS, IMPORTS, EXTENDS, CONTAINS, INSTANTIATES, REFERENCES, DECORATES
    }

    /**
     * One directed edge.
     *
     * @param from caller node
     * @param to callee node
     * @param kind edge kind
     */
    public record Edge(String from, String to, RefKind kind) {
    }

    /**
     * Extracted graph.
     *
     * @param nodes node ids
     * @param edges edges
     * @param tests test method node ids
     */
    public record Graph(Set<String> nodes, List<Edge> edges, Set<String> tests) {
        /**
         * Copies graph collections so callers cannot mutate extractor state.
         */
        public Graph {
            nodes = nodes == null ? Set.of() : Set.copyOf(nodes);
            edges = edges == null ? List.of() : List.copyOf(edges);
            tests = tests == null ? Set.of() : Set.copyOf(tests);
        }
    }

    private AsmBytecodeGraphExtractor() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Canonical node id.
     *
     * @param internalClass ASM internal class name
     * @param member member name
     * @param descriptor erased JVM descriptor; empty for classes
     * @return node id
     */
    public static String nodeId(String internalClass, String member, String descriptor) {
        String cls = internalClass == null ? "" : internalClass;
        if (member == null || member.isBlank()) {
            return cls;
        }
        return cls + "#" + member + (descriptor == null ? "" : descriptor);
    }

    /**
     * Scans compiled class directories.
     *
     * @param roots class roots
     * @return graph
     * @throws IOException when a class file cannot be read
     */
    public static Graph scan(Path... roots) throws IOException {
        Set<String> nodes = new LinkedHashSet<>();
        List<Edge> edges = new ArrayList<>();
        Set<String> tests = new LinkedHashSet<>();
        if (roots == null) {
            return new Graph(nodes, edges, tests);
        }
        for (Path root : roots) {
            if (root == null || !Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path classFile : walk.filter(path -> path.toString().endsWith(".class")).toList()) {
                    visit(Files.readAllBytes(classFile), nodes, edges, tests);
                }
            }
        }
        return new Graph(nodes, edges, tests);
    }

    private static void visit(byte[] bytes, Set<String> nodes, List<Edge> edges, Set<String> tests) {
        ClassReader reader = new ClassReader(bytes);
        reader.accept(new GraphScanVisitor(nodes, edges, tests), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    private static final class GraphScanVisitor extends ClassVisitor {
        private final Set<String> nodes;
        private final List<Edge> edges;
        private final Set<String> tests;
        private String owner = "";

        private GraphScanVisitor(Set<String> nodes, List<Edge> edges, Set<String> tests) {
            super(Opcodes.ASM9);
            this.nodes = nodes;
            this.edges = edges;
            this.tests = tests;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            owner = name;
            nodes.add(nodeId(name, "", ""));
            if (superName != null) {
                nodes.add(superName);
                edges.add(new Edge(name, superName, RefKind.EXTENDS));
            }
            if (interfaces != null) {
                for (String iface : interfaces) {
                    nodes.add(iface);
                    edges.add(new Edge(name, iface, RefKind.EXTENDS));
                }
            }
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            String id = nodeId(owner, name, descriptor);
            nodes.add(id);
            edges.add(new Edge(owner, id, RefKind.CONTAINS));
            if (descriptor != null && descriptor.contains("org/openqa/selenium/By")) {
                edges.add(new Edge(id, "org/openqa/selenium/By", RefKind.REFERENCES));
            }
            FieldVisitor visitor = super.visitField(access, name, descriptor, signature, value);
            return visitor == null ? new FieldVisitor(Opcodes.ASM9) { } : visitor;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            String methodId = nodeId(owner, name, descriptor);
            nodes.add(methodId);
            edges.add(new Edge(owner, methodId, RefKind.CONTAINS));
            return new GraphMethodVisitor(methodId, nodes, edges, tests);
        }
    }

    private static final class GraphMethodVisitor extends MethodVisitor {
        private final String methodId;
        private final Set<String> nodes;
        private final List<Edge> edges;
        private final Set<String> tests;

        private GraphMethodVisitor(String methodId, Set<String> nodes, List<Edge> edges, Set<String> tests) {
            super(Opcodes.ASM9);
            this.methodId = methodId;
            this.nodes = nodes;
            this.edges = edges;
            this.tests = tests;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (isTestMarker(descriptor)) {
                edges.add(new Edge(methodId, descriptor, RefKind.DECORATES));
                if (descriptor.contains("Test")) {
                    tests.add(methodId);
                }
            }
            AnnotationVisitor visitor = super.visitAnnotation(descriptor, visible);
            return visitor == null ? new AnnotationVisitor(Opcodes.ASM9) { } : visitor;
        }

        @Override
        public void visitMethodInsn(int opcode, String calleeOwner, String calleeName, String calleeDesc, boolean isInterface) {
            String callee = nodeId(calleeOwner, calleeName, calleeDesc);
            nodes.add(callee);
            edges.add(new Edge(methodId, callee, opcode == Opcodes.INVOKESPECIAL && "<init>".equals(calleeName)
                    ? RefKind.INSTANTIATES : RefKind.CALLS));
        }

        @Override
        public void visitFieldInsn(int opcode, String fieldOwner, String fieldName, String fieldDesc) {
            String fieldNode = nodeId(fieldOwner, fieldName, fieldDesc);
            nodes.add(fieldNode);
            edges.add(new Edge(methodId, fieldNode, RefKind.REFERENCES));
        }

        @Override
        public void visitInvokeDynamicInsn(String indyName, String indyDesc, Handle bootstrapMethodHandle, Object... bootstrapMethodArguments) {
            if (bootstrapMethodHandle != null) {
                String callee = nodeId(bootstrapMethodHandle.getOwner(), bootstrapMethodHandle.getName(),
                        bootstrapMethodHandle.getDesc());
                nodes.add(callee);
                edges.add(new Edge(methodId, callee, RefKind.CALLS));
            }
            if (bootstrapMethodArguments != null) {
                for (Object arg : bootstrapMethodArguments) {
                    if (arg instanceof Handle targetHandle) {
                        String target = nodeId(targetHandle.getOwner(), targetHandle.getName(), targetHandle.getDesc());
                        nodes.add(target);
                        edges.add(new Edge(methodId, target, RefKind.CALLS));
                    }
                }
            }
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            nodes.add(type);
            edges.add(new Edge(methodId, type, RefKind.IMPORTS));
        }

        private static boolean isTestMarker(String descriptor) {
            return descriptor != null && (descriptor.contains("Test") || descriptor.contains("ParameterizedTest")
                    || descriptor.contains("Tag") || descriptor.contains("Step"));
        }
    }

    /**
     * Reverse-caller closure from changed nodes to test methods.
     *
     * @param graph graph
     * @param changed changed node ids
     * @param maxHops hop cap
     * @return impacted test node ids
     */
    public static Set<String> impactedTests(Graph graph, Set<String> changed, int maxHops) {
        Map<String, List<String>> reverse = new LinkedHashMap<>();
        for (Edge edge : graph.edges()) {
            reverse.computeIfAbsent(edge.to(), key -> new ArrayList<>()).add(edge.from());
        }
        Set<String> seen = new LinkedHashSet<>(changed);
        List<String> frontier = new ArrayList<>(changed);
        int hops = Math.max(1, maxHops);
        for (int hop = 0; hop < hops && !frontier.isEmpty(); hop++) {
            List<String> next = new ArrayList<>();
            for (String node : frontier) {
                for (String caller : reverse.getOrDefault(node, List.of())) {
                    if (seen.add(caller)) {
                        next.add(caller);
                    }
                }
            }
            frontier = next;
        }
        Set<String> impacted = new LinkedHashSet<>();
        for (String test : graph.tests()) {
            if (seen.contains(test)) {
                impacted.add(test);
            }
        }
        return impacted;
    }
}
