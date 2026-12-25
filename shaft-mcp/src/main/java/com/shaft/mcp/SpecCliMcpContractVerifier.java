package com.shaft.mcp;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * SPEC CLI-to-MCP schema drift verifier checking 1:1 parameter names, JSON Schema types,
 * required fields, and {@code readOnlyHint}/{@code destructiveHint} annotations across live
 * Spring AI {@code @Tool}/{@code @McpTool} definitions, {@code META-INF/shaft-mcp/tool-index.json},
 * and {@code META-INF/shaft-cli/command-index.json} (#8612 / #8613).
 */
public final class SpecCliMcpContractVerifier {
    private static final String TOOL_INDEX_RESOURCE = "/META-INF/shaft-mcp/tool-index.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> VALID_MUTABILITY = Set.of(
            "READ_ONLY", "MUTATING_LOCAL", "MUTATING_EXTERNAL", "SHELL_EXEC");

    private SpecCliMcpContractVerifier() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Immutable parity report returned by {@link #verify}.
     *
     * @param passed           true when zero schema or annotation defects were found
     * @param verifiedTools    number of MCP tools validated
     * @param verifiedCommands number of CLI commands validated
     * @param defects          deterministic list of drift defects
     */
    public record VerificationReport(
            boolean passed,
            int verifiedTools,
            int verifiedCommands,
            List<String> defects) {
        /** Defensive copy constructor. */
        public VerificationReport {
            defects = defects == null ? List.of() : List.copyOf(defects);
        }
    }

    /**
     * Verifies parity between live registered tools, bundled {@code tool-index.json}, and
     * {@code command-index.json}.
     *
     * @param liveCallbacks   live Spring {@link ToolCallback} instances
     * @param liveSpecs       live annotation-scanned {@link McpServerFeatures.SyncToolSpecification}s
     * @param commandIndexPath optional path to {@code command-index.json}
     * @return structured parity report
     * @throws IOException when index files cannot be read
     */
    public static VerificationReport verify(
            List<ToolCallback> liveCallbacks,
            List<McpServerFeatures.SyncToolSpecification> liveSpecs,
            @Nullable Path commandIndexPath) throws IOException {
        List<String> defects = new ArrayList<>();
        Map<String, JsonNode> liveSchemas = collectLiveSchemas(liveCallbacks, liveSpecs, defects);
        Map<String, JsonNode> indexedTools = loadToolIndex(defects);
        verifyToolParity(liveSchemas, indexedTools, defects);
        int commandCount = commandIndexPath == null ? 0 : verifyCommandIndex(commandIndexPath, defects);
        return new VerificationReport(defects.isEmpty(), liveSchemas.size(), commandCount, defects);
    }

    /**
     * Validates that a CLI {@code tryCommand} suggestion starts with a real indexed {@code shaft-cli} command.
     *
     * @param tryCommand    suggested recovery command
     * @param validCommands set of valid top-level CLI subcommands
     * @return true when syntactically valid and targeting an indexed subcommand
     */
    public static boolean isValidTryCommand(@Nullable String tryCommand, Set<String> validCommands) {
        if (tryCommand == null || tryCommand.isBlank() || validCommands == null || validCommands.isEmpty()) {
            return false;
        }
        String[] tokens = tryCommand.trim().split("\\s+", -1);
        if (tokens.length < 2) {
            return false;
        }
        String root = tokens[0].toLowerCase(Locale.ROOT);
        if (!"shaft-cli".equals(root) && !"shaft".equals(root)) {
            return false;
        }
        return validCommands.contains(tokens[1].toLowerCase(Locale.ROOT));
    }

    /**
     * Loads valid command names from a {@code command-index.json} file.
     *
     * @param commandIndexPath path to {@code command-index.json}
     * @return set of lowercase command names
     * @throws IOException when the file cannot be read
     */
    public static Set<String> loadCommandNames(Path commandIndexPath) throws IOException {
        JsonNode root = MAPPER.readTree(Files.readString(commandIndexPath, StandardCharsets.UTF_8));
        Set<String> names = new LinkedHashSet<>();
        for (JsonNode cmd : root.path("commands")) {
            String name = cmd.path("name").asText("").trim().toLowerCase(Locale.ROOT);
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return Set.copyOf(names);
    }

    private static Map<String, JsonNode> collectLiveSchemas(
            List<ToolCallback> liveCallbacks,
            List<McpServerFeatures.SyncToolSpecification> liveSpecs,
            List<String> defects) {
        Map<String, JsonNode> schemas = new LinkedHashMap<>();
        for (ToolCallback cb : liveCallbacks) {
            String name = cb.getToolDefinition().name();
            if (schemas.put(name, MAPPER.readTree(cb.getToolDefinition().inputSchema())) != null) {
                defects.add("Duplicate live ToolCallback name: " + name);
            }
        }
        for (McpServerFeatures.SyncToolSpecification spec : liveSpecs) {
            McpSchema.Tool tool = spec.tool();
            JsonNode schema = MAPPER.valueToTree(tool.inputSchema());
            if (schemas.put(tool.name(), schema) != null) {
                defects.add("Duplicate live SyncToolSpecification name: " + tool.name());
            }
        }
        return schemas;
    }

    private static Map<String, JsonNode> loadToolIndex(List<String> defects) throws IOException {
        Map<String, JsonNode> indexed = new LinkedHashMap<>();
        try (InputStream in = SpecCliMcpContractVerifier.class.getResourceAsStream(TOOL_INDEX_RESOURCE)) {
            if (in == null) {
                defects.add("Missing classpath resource: " + TOOL_INDEX_RESOURCE);
                return indexed;
            }
            JsonNode root = MAPPER.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            for (JsonNode tool : root.path("tools")) {
                String name = tool.path("name").asText("");
                if (name.isBlank()) {
                    defects.add("Blank tool name in tool-index.json");
                } else if (indexed.put(name, tool) != null) {
                    defects.add("Duplicate tool in tool-index.json: " + name);
                }
            }
        }
        return indexed;
    }

    private static void verifyToolParity(
            Map<String, JsonNode> liveSchemas,
            Map<String, JsonNode> indexedTools,
            List<String> defects) {
        for (Map.Entry<String, JsonNode> entry : liveSchemas.entrySet()) {
            String toolName = entry.getKey();
            JsonNode indexed = indexedTools.get(toolName);
            if (indexed == null) {
                defects.add("Live tool missing from tool-index.json: " + toolName);
                continue;
            }
            verifyHints(toolName, indexed, defects);
            verifyParameters(toolName, entry.getValue(), indexed.path("params"), defects);
        }
        for (String indexedName : indexedTools.keySet()) {
            if (!liveSchemas.containsKey(indexedName)) {
                defects.add("Indexed tool missing from live registry: " + indexedName);
            }
        }
    }

    private static void verifyHints(String toolName, JsonNode indexed, List<String> defects) {
        String mutability = indexed.path("mutability").asText("");
        if (!VALID_MUTABILITY.contains(mutability)) {
            defects.add(toolName + ": invalid mutability '" + mutability + "'");
        }
        JsonNode ann = indexed.path("annotations");
        if (!ann.isObject() || !ann.path("readOnlyHint").isBoolean() || !ann.path("destructiveHint").isBoolean()) {
            defects.add(toolName + ": missing boolean readOnlyHint or destructiveHint");
            return;
        }
        boolean expectedReadOnly = "READ_ONLY".equals(mutability);
        if (ann.path("readOnlyHint").asBoolean() != expectedReadOnly) {
            defects.add(toolName + ": readOnlyHint diverges from mutability " + mutability);
        }
    }

    private static void verifyParameters(
            String toolName, JsonNode liveSchema, JsonNode indexedParams, List<String> defects) {
        Map<String, String> liveTypes = new LinkedHashMap<>();
        liveSchema.path("properties").properties().forEach(
                e -> liveTypes.put(e.getKey(), e.getValue().path("type").asText("")));
        Set<String> liveRequired = new LinkedHashSet<>();
        liveSchema.path("required").forEach(n -> liveRequired.add(n.asText("")));

        Map<String, String> indexTypes = new LinkedHashMap<>();
        Set<String> indexRequired = new LinkedHashSet<>();
        for (JsonNode p : indexedParams) {
            String pName = p.path("name").asText("");
            if (!pName.isBlank()) {
                indexTypes.put(pName, p.path("type").asText(""));
                if (p.path("required").asBoolean(false)) {
                    indexRequired.add(pName);
                }
            }
        }
        compareParamSets(toolName, liveTypes, indexTypes, liveRequired, indexRequired, defects);
    }

    private static void compareParamSets(
            String toolName,
            Map<String, String> liveTypes,
            Map<String, String> indexTypes,
            Set<String> liveRequired,
            Set<String> indexRequired,
            List<String> defects) {
        if (!liveTypes.keySet().equals(indexTypes.keySet())) {
            defects.add(toolName + ": param names diverge live=" + liveTypes.keySet()
                    + " index=" + indexTypes.keySet());
            return;
        }
        for (Map.Entry<String, String> entry : liveTypes.entrySet()) {
            String param = entry.getKey();
            String liveType = entry.getValue();
            String indexType = indexTypes.getOrDefault(param, "");
            if (!liveType.isBlank() && !indexType.isBlank() && !liveType.equalsIgnoreCase(indexType)) {
                defects.add(toolName + "." + param + ": type mismatch live=" + liveType + " index=" + indexType);
            }
        }
        if (!liveRequired.equals(indexRequired)) {
            defects.add(toolName + ": required fields diverge live=" + liveRequired + " index=" + indexRequired);
        }
    }

    private static int verifyCommandIndex(Path commandIndexPath, List<String> defects) throws IOException {
        if (!Files.isRegularFile(commandIndexPath)) {
            defects.add("Missing command-index.json at " + commandIndexPath);
            return 0;
        }
        JsonNode root = MAPPER.readTree(Files.readString(commandIndexPath, StandardCharsets.UTF_8));
        JsonNode commands = root.path("commands");
        if (!commands.isArray() || commands.isEmpty()) {
            defects.add("command-index.json must define a non-empty commands array");
            return 0;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode cmd : commands) {
            String name = cmd.path("name").asText("").trim();
            String desc = cmd.path("description").asText("").trim();
            if (name.isEmpty() || desc.isEmpty()) {
                defects.add("command-index.json entry missing name or description");
            } else if (!seen.add(name)) {
                defects.add("Duplicate command in command-index.json: " + name);
            }
        }
        return seen.size();
    }
}
