package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract gate verifying {@code META-INF/shaft-mcp/tool-index.json} schema v1.1 carries
 * valid {@code mutability} classifications and MCP tool hint annotations for every tool.
 */
class ToolIndexContractTest {
    private static final Set<String> VALID_MUTABILITY = Set.of(
            "READ_ONLY", "MUTATING_LOCAL", "MUTATING_EXTERNAL", "SHELL_EXEC");
    private static final Set<String> REQUIRED_HINTS = Set.of(
            "readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint");

    @Test
    void everyToolCarriesValidV11MutabilityAndMcpAnnotations() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (InputStream in = getClass().getResourceAsStream("/META-INF/shaft-mcp/tool-index.json")) {
            assertNotNull(in, "tool-index.json must be packaged on classpath");
            JsonNode root = mapper.readTree(in);
            assertEquals("1.1", root.path("schemaVersion").asString());
            JsonNode tools = root.path("tools");
            assertTrue(tools.isArray() && tools.size() >= 214,
                    "Expected >= 214 tools after visual and SSH additions, got " + tools.size());

            Map<String, JsonNode> byName = new java.util.LinkedHashMap<>();
            for (JsonNode tool : tools) {
                String name = tool.path("name").asString();
                assertFalse(name.isBlank(), "Tool name must not be blank");
                String mutability = tool.path("mutability").asString("");
                assertTrue(VALID_MUTABILITY.contains(mutability),
                        "Tool " + name + " has invalid mutability: " + mutability);
                JsonNode annotations = tool.path("annotations");
                assertTrue(annotations.isObject(), "Tool " + name + " missing annotations object");
                for (String hint : REQUIRED_HINTS) {
                    assertTrue(annotations.has(hint) && annotations.get(hint).isBoolean(),
                            "Tool " + name + " missing boolean annotation: " + hint);
                }
                if ("READ_ONLY".equals(mutability)) {
                    assertTrue(annotations.get("readOnlyHint").asBoolean(),
                            "READ_ONLY tool must set readOnlyHint=true: " + name);
                } else {
                    assertFalse(annotations.get("readOnlyHint").asBoolean(),
                            mutability + " tool must set readOnlyHint=false: " + name);
                }
                byName.put(name, tool);
            }

            assertEquals("READ_ONLY", byName.get("browser_aria_snapshot").path("mutability").asString());
            assertEquals("MUTATING_LOCAL", byName.get("desktop_visual_action").path("mutability").asString());
            assertEquals("MUTATING_EXTERNAL", byName.get("api_request").path("mutability").asString());
            assertEquals("SHELL_EXEC", byName.get("terminal_exec").path("mutability").asString());
            assertEquals("SHELL_EXEC", byName.get("ssh_exec").path("mutability").asString());
        }
    }
}
