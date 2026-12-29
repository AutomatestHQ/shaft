package com.shaft.mcp;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpToolsetsTest {

    @Test
    void unsetAndBlankDefaultToGatewayWhileAllAndWildcardExposeDomainServices() {
        Map<String, List<String>> grouped = sample();
        assertEquals(List.of("shaft_find_tools"), McpToolsets.filter(null, grouped));
        assertEquals(List.of("shaft_find_tools"), McpToolsets.filter("", grouped));
        assertEquals(List.of("shaft_find_tools"), McpToolsets.filter("   ", grouped));
        assertEquals(List.of("shaft_find_tools"), McpToolsets.filter(" , ", grouped));

        List<String> expectedDomain = List.of(
                "driver_initialize", "browser_navigate", "element_click", "capture_start", "trace_latest");
        assertEquals(expectedDomain, McpToolsets.filter("all", grouped));
        assertEquals(expectedDomain, McpToolsets.filter("  ALL  ", grouped));
        assertEquals(expectedDomain, McpToolsets.filter("*", grouped));
    }

    @Test
    void namedGroupsIncludeRetroAliasAreCaseInsensitiveAndRejectUnknownNames() {
        Map<String, List<String>> grouped = sample();
        assertEquals(List.of("driver_initialize", "browser_navigate", "element_click"),
                McpToolsets.filter(" Browser, element ,engine ", grouped));
        assertEquals(List.of("capture_start"), McpToolsets.filter("heal,capture", grouped));
        assertEquals(List.of("trace_latest"), McpToolsets.filter("retro", grouped));
        assertEquals(List.of("trace_latest"), McpToolsets.filter("TRACE", grouped));

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> McpToolsets.filter("browser,not-a-group", grouped));
        assertTrue(failure.getMessage().contains("not-a-group"), failure.getMessage());
        assertTrue(failure.getMessage().contains("Valid groups:"), failure.getMessage());
        for (String group : List.of(
                "*", "all", "browser", "element", "engine", "capture", "mobile", "design", "trace", "retro",
                "doctor", "infrastructure", "setup", "heal", "healer", "project", "autobot", "guide",
                "planner", "coding-partner", "test-automation", "report",
                "properties", "visual", "gateway", "config")) {
            assertTrue(failure.getMessage().contains(group), failure.getMessage());
        }
    }

    @Test
    void blankPropertyFallsBackToEnvironmentOrGatewayDefault() {
        assertEquals("", McpToolsets.resolve(null, null));
        assertEquals("", McpToolsets.resolve("   ", null));
        assertEquals("browser", McpToolsets.resolve(null, "browser"));
        assertEquals("element", McpToolsets.resolve("element", "browser"));
        assertEquals(List.of("browser_navigate"),
                McpToolsets.filter(McpToolsets.resolve(null, "browser"), sample()));
        assertEquals(List.of("shaft_find_tools"),
                McpToolsets.filter(McpToolsets.resolve("   ", "   "), sample()));
    }

    @Test
    void schemaStripRemovesOnlyTheTopLevelDialectUrl() {
        String stripped = McpToolsets.stripSchemaJson(
                "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\","
                        + "\"additionalProperties\":false,\"properties\":{\"url\":{\"type\":\"string\","
                        + "\"description\":\"page\"}},\"required\":[\"url\"]}");
        assertTrue(stripped.contains("\"additionalProperties\":false"), stripped);
        assertTrue(stripped.contains("\"description\":\"page\""), stripped);
        assertTrue(stripped.contains("\"required\":[\"url\"]"), stripped);
        assertFalse(stripped.contains("$schema"), stripped);
    }

    @Test
    void strippedCallbackReturnsTheDelegateToolMetadata() {
        ToolMetadata directMetadata = ToolMetadata.builder().returnDirect(true).build();
        String rawSchema = "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\"}";
        ToolCallback sourceCallback = new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return DefaultToolDefinition.builder()
                        .name("driver_initialize")
                        .description("start a driver")
                        .inputSchema(rawSchema)
                        .build();
            }

            @Override
            public ToolMetadata getToolMetadata() {
                return directMetadata;
            }

            @Override
            public String call(String toolInput) {
                return toolInput;
            }
        };

        List<ToolCallback> exposed = McpToolsets.exposeCallbacks("engine", Map.of("engine", List.of(sourceCallback)));

        assertEquals(1, exposed.size());
        ToolCallback exposedCallback = exposed.get(0);
        assertSame(directMetadata, exposedCallback.getToolMetadata());
        assertTrue(exposedCallback.getToolMetadata().returnDirect());
        assertFalse(exposedCallback.getToolDefinition().inputSchema().contains("$schema"),
                exposedCallback.getToolDefinition().inputSchema());
        assertTrue(sourceCallback.getToolDefinition().inputSchema().contains("$schema"));
    }

    @Test
    void exposeToolSpecsFiltersStripsSchemaPreservesMetadataAndBuildsViews() {
        List<Object> nonSync = List.of("not-a-spec");
        assertSame(nonSync, McpToolsets.exposeToolSpecs("engine", nonSync));

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        schema.put("type", "object");
        McpSchema.Tool knownTool = McpSchema.Tool.builder("capture_generate_replay", schema)
                .title("Generate Replay")
                .description("replay generation")
                .outputSchema(Map.of("type", "object"))
                .annotations(new McpSchema.ToolAnnotations("Generate Replay", true, false, true, false, false))
                .meta(Map.of("version", "1"))
                .icons(List.of())
                .build();
        McpServerFeatures.SyncToolSpecification knownSpec = McpServerFeatures.SyncToolSpecification.builder()
                .tool(knownTool)
                .callHandler((ex, req) -> {
                    throw new IllegalStateException("unused");
                })
                .build();
        McpServerFeatures.SyncToolSpecification unknownSpec = McpServerFeatures.SyncToolSpecification.builder()
                .tool(McpSchema.Tool.builder("custom_unknown_tool", Map.of("type", "object")).build())
                .callHandler((ex, req) -> {
                    throw new IllegalStateException("unused");
                })
                .build();

        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> captureOnly =
                (List<McpServerFeatures.SyncToolSpecification>) McpToolsets.exposeToolSpecs(
                        "capture", List.of(knownSpec, unknownSpec));
        assertEquals(1, captureOnly.size());
        assertEquals("Generate Replay", captureOnly.get(0).tool().title());
        assertEquals("replay generation", captureOnly.get(0).tool().description());
        assertFalse(captureOnly.get(0).tool().inputSchema().containsKey("$schema"));
        assertTrue(captureOnly.get(0).tool().meta().containsKey("version"));

        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> allExposed =
                (List<McpServerFeatures.SyncToolSpecification>) McpToolsets.exposeToolSpecs(
                        "all", List.of(knownSpec, unknownSpec));
        assertEquals(2, allExposed.size());

        List<McpToolsets.ToolView> views = McpToolsets.views(List.of(), captureOnly);
        assertEquals(1, views.size());
        assertEquals("capture_generate_replay", views.get(0).name());
        assertTrue(McpToolsets.validGroupNames().contains("capture"));
        assertTrue(McpToolsets.registeredServiceTypes().containsKey("capture"));
        assertFalse(McpToolsets.presetDefinitions().isEmpty());
    }

    @Test
    void exposeCallbacksForServicesOnlyReflectsSelectedGroupsOnStartup() {
        List<Class<?>> reflected = new ArrayList<>();
        GatewayMcpService gateway = new GatewayMcpService(List.of());
        EngineService engine = new EngineService();
        List<ToolCallback> exposed = McpToolsets.exposeCallbacksForServices(
                "",
                false,
                null,
                false,
                List.of(engine, gateway),
                service -> {
                    reflected.add(service.getClass());
                    return List.of(stubCallback(service instanceof GatewayMcpService
                            ? "shaft_find_tools"
                            : "driver_initialize"));
                });
        assertEquals(List.of(GatewayMcpService.class), reflected);
        assertEquals(List.of("shaft_find_tools"),
                exposed.stream().map(cb -> cb.getToolDefinition().name()).toList());

        reflected.clear();
        List<ToolCallback> browserOnly = McpToolsets.exposeCallbacksForServices(
                "engine",
                false,
                null,
                false,
                List.of(engine, gateway),
                service -> {
                    reflected.add(service.getClass());
                    return List.of(stubCallback("driver_initialize"));
                });
        assertEquals(List.of(EngineService.class), reflected);
        assertEquals(1, browserOnly.size());

        Function<Object, List<ToolCallback>> record = service -> {
            reflected.add(service.getClass());
            return List.of(stubCallback(service instanceof GatewayMcpService
                    ? "shaft_find_tools"
                    : "driver_initialize"));
        };
        reflected.clear();
        McpToolsets.exposeCallbacksForServices("engine", false, "   ", false, List.of(engine, gateway), record);
        assertEquals(List.of(EngineService.class), reflected);

        reflected.clear();
        McpToolsets.exposeCallbacksForServices(
                "engine", false, "driver_initialize", false, List.of(engine, gateway), record);
        assertEquals(List.of(EngineService.class, GatewayMcpService.class), reflected);

        reflected.clear();
        McpToolsets.exposeCallbacksForServices("", true, null, false, List.of(engine, gateway), record);
        assertEquals(List.of(EngineService.class, GatewayMcpService.class), reflected);

        reflected.clear();
        McpToolsets.exposeCallbacksForServices("engine", true, null, false, List.of(engine, gateway), record);
        assertEquals(List.of(EngineService.class), reflected);

        reflected.clear();
        McpToolsets.exposeCallbacksForServices("core12", false, null, false, List.of(engine, gateway), record);
        assertEquals(List.of(EngineService.class, GatewayMcpService.class), reflected);

        assertFalse(McpToolsets.exposeCallbacksForServices("", "false", List.of(gateway)).isEmpty());
        assertEquals(List.of(), McpToolsets.exposeCallbacksForServices("engine", "true", List.of()));
    }

    @Test
    void exposeCallbacksForServiceSuppliersSkipsUnselectedSuppliers() {
        List<String> invoked = new ArrayList<>();
        GatewayMcpService gateway = new GatewayMcpService(List.of());
        Map<String, java.util.function.Supplier<?>> suppliers = Map.of(
                "engine", () -> {
                    invoked.add("engine");
                    return new EngineService();
                },
                "db", () -> {
                    invoked.add("db");
                    return null;
                },
                "gateway", () -> {
                    invoked.add("gateway");
                    return gateway;
                });

        List<ToolCallback> gwTools = McpToolsets.exposeCallbacksForServiceSuppliers("", "false", suppliers);
        assertEquals(4, gwTools.size());
        assertEquals(List.of("gateway"), invoked);

        invoked.clear();
        List<ToolCallback> dbAndMissing = McpToolsets.exposeCallbacksForServiceSuppliers("db,api", "false", suppliers);
        assertEquals(List.of(), dbAndMissing);
        assertEquals(List.of("db"), invoked);
    }

    private static ToolCallback stubCallback(String name) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return DefaultToolDefinition.builder()
                        .name(name)
                        .description(name)
                        .inputSchema("{\"type\":\"object\"}")
                        .build();
            }

            @Override
            public String call(String toolInput) {
                return "{}";
            }
        };
    }

    private static Map<String, List<String>> sample() {
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        grouped.put("engine", List.of("driver_initialize"));
        grouped.put("browser", List.of("browser_navigate"));
        grouped.put("element", List.of("element_click"));
        grouped.put("capture", List.of("capture_start"));
        grouped.put("trace", List.of("trace_latest"));
        grouped.put("gateway", List.of("shaft_find_tools"));
        return grouped;
    }
}
