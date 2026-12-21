package com.shaft.commandline.tia;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Joins scip-java positional {@code (+N)} overload symbols onto ASM canonical node ids.
 */
public final class ScipJavaPositionalOverloadBridge {
    private ScipJavaPositionalOverloadBridge() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Normalizes nested SCIP type chains to ASM internal names.
     *
     * @param scipType SCIP type such as {@code com/shaft/driver/SHAFT#GUI#WebDriver#}
     * @return ASM internal name
     */
    public static String toAsmInternalName(String scipType) {
        if (scipType == null) {
            return "";
        }
        String trimmed = scipType.endsWith("#") ? scipType.substring(0, scipType.length() - 1) : scipType;
        return trimmed.replace('#', '$');
    }

    /**
     * SCIP method symbol.
     *
     * @param filePath source path
     * @param startLine declaration line
     * @param memberName method name
     * @param positional SCIP positional disambiguator, 0 for {@code ().}
     * @param descriptor erased JVM descriptor used as the join key
     */
    public record ScipMethod(String filePath, int startLine, String memberName, int positional, String descriptor) {
    }

    /**
     * Maps SCIP methods onto ASM ids. Positional indexes are ignored once the descriptor is known.
     *
     * @param ownerInternal ASM owner
     * @param methods SCIP methods for that owner
     * @return SCIP display key to ASM node id
     */
    public static Map<String, String> join(String ownerInternal, List<ScipMethod> methods) {
        Map<String, String> joined = new LinkedHashMap<>();
        List<ScipMethod> ordered = new ArrayList<>(methods == null ? List.of() : methods);
        for (ScipMethod method : ordered) {
            String asm = AsmBytecodeGraphExtractor.nodeId(ownerInternal, method.memberName(), method.descriptor());
            String scip = toAsmInternalName(ownerInternal) + "#" + method.memberName()
                    + (method.positional() <= 0 ? "()." : "(+" + method.positional() + ").");
            joined.put(scip, asm);
        }
        return joined;
    }

    /**
     * Deduplicates merged call edges.
     *
     * @param edges edges
     * @return unique edges
     */
    public static List<AsmBytecodeGraphExtractor.Edge> dedupe(List<AsmBytecodeGraphExtractor.Edge> edges) {
        Map<String, AsmBytecodeGraphExtractor.Edge> unique = new LinkedHashMap<>();
        for (AsmBytecodeGraphExtractor.Edge edge : Objects.requireNonNullElse(edges, List.<AsmBytecodeGraphExtractor.Edge>of())) {
            unique.put(edge.from() + "->" + edge.to() + ":" + edge.kind(), edge);
        }
        return List.copyOf(unique.values());
    }
}
