package com.shaft.mcp;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@code gateway} (&lt; 2 KB), {@code core12} (12 tools), {@code SHAFT_MCP_FULL=1} (218 tools),
 * {@code SHAFT_MCP_TOOLS} allowlist + typo fail-fast, {@code SHAFT_MCP_READ_ONLY=1} mutation refusal,
 * and direct {@code tools/call} reachability (#8612 / #8613).
 */
@SpringBootTest(properties = {"spring.ai.mcp.server.enabled=false", "shaft.mcp.toolsets=all"})
class McpToolsetsTieringTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void tieringPresetsFullModeExplicitAllowlistAndReadOnlyGuardWork(@TempDir Path temp) throws Exception {
        Map<String, List<ToolCallback>> grouped = groupedServices();
        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> rawSpecs = context.getBean("toolSpecs", List.class);

        // 1. Default gateway remains 4 tools under 2 KB
        List<ToolCallback> gateway = McpToolsets.exposeCallbacks("", false, null, false, grouped);
        assertEquals(4, gateway.size());
        int gatewayBytes = McpToolsets.compactToolsListBytes(McpToolsets.views(gateway, List.of()));
        assertTrue(gatewayBytes <= 2_048, "gateway bytes exceeded 2048: " + gatewayBytes);

        // 2. core12 preset advertises exactly 12 high-frequency tools
        List<ToolCallback> core12 = McpToolsets.exposeCallbacks("core12", false, null, false, grouped);
        assertEquals(12, core12.size());
        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> core12Specs =
                (List<McpServerFeatures.SyncToolSpecification>) McpToolsets.exposeToolSpecs(
                        "core12", false, null, false, rawSpecs);
        assertTrue(core12Specs.isEmpty());

        // 3. SHAFT_MCP_FULL=1 advertises all 218 non-alias tools (217 callbacks + 1 @McpTool)
        List<ToolCallback> fullCallbacks = McpToolsets.exposeCallbacks("", true, null, false, grouped);
        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> fullSpecs =
                (List<McpServerFeatures.SyncToolSpecification>) McpToolsets.exposeToolSpecs(
                        "", true, null, false, rawSpecs);
        assertEquals(218, fullCallbacks.size() + fullSpecs.size());

        // 4. SHAFT_MCP_TOOLS exact subset & typo fail-fast with closest tool suggestion
        List<ToolCallback> custom = McpToolsets.exposeCallbacks(
                "", false, "file_read, browser_aria_snapshot", false, grouped);
        assertEquals(2, custom.size());
        IllegalArgumentException typo = assertThrows(IllegalArgumentException.class,
                () -> McpToolsets.exposeCallbacks("", false, "file_rea", false, grouped));
        assertTrue(typo.getMessage().contains("didYouMean"), typo.getMessage());

        // 5. SHAFT_MCP_READ_ONLY=1 blocks mutating tools while permitting read-only tools
        List<ToolCallback> roCallbacks = McpToolsets.exposeCallbacks(
                "", false, "file_write,file_read", true, grouped);
        ToolCallback writeCb = roCallbacks.stream()
                .filter(cb -> "file_write".equals(cb.getToolDefinition().name()))
                .findFirst().orElseThrow();
        String refused = writeCb.call("{\"path\":\"blocked.txt\",\"content\":\"x\"}");
        assertTrue(refused.contains("read_only_mutation_refused"), refused);
        assertTrue(refused.contains("\"kind\":\"policy\""), refused);

        // Read-only guard also blocks @McpTool specs when mutating
        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> roSpecs =
                (List<McpServerFeatures.SyncToolSpecification>) McpToolsets.exposeToolSpecs(
                        "", true, null, true, rawSpecs);
        McpSchema.CallToolResult specRefused = roSpecs.getFirst().callHandler()
                .apply(null, new McpSchema.CallToolRequest("capture_generate_replay", Map.of()));
        assertTrue(Boolean.TRUE.equals(specRefused.isError()));

        // 6. Gateway read-only mode refuses mutations & still dispatches read-only tools directly
        TerminalFileMcpService cli = new TerminalFileMcpService(
                McpWorkspacePolicy.of(temp), McpProcessRunner.system());
        GatewayMcpService roGateway = new GatewayMcpService(List.of(cli), () -> true);
        @SuppressWarnings("unchecked")
        Map<String, Object> gwRefused = (Map<String, Object>) roGateway.callTool(
                "file_write", Map.of("path", "nope.txt", "content", "blocked"));
        assertEquals("failed", gwRefused.get("status"));
        assertTrue(String.valueOf(gwRefused.get("error")).contains("read_only_mutation_refused"));

        assertTrue(McpToolsets.isFullModeEnabled("1", null));
        assertTrue(McpToolsets.isReadOnlyModeEnabled(null, "true"));
        assertFalse(McpToolsets.isFullModeEnabled(null, "0"));
        assertTrue(McpToolsets.isToolReadOnly("file_read"));
        assertFalse(McpToolsets.isToolReadOnly("file_write"));
        assertEquals(Set.of("file_read"), McpToolsets.parseExplicitTools("file_read", Set.of("file_read", "file_write")));

        // 7. Exposed shaft_call_tool callback delegates read-only enforcement to inner target
        // under both explicit readOnlyMode=true and -Dshaft.mcp.readOnly=true!
        java.nio.file.Files.writeString(temp.resolve("ro-ok.txt"), "hello-ro", java.nio.charset.StandardCharsets.UTF_8);
        GatewayMcpService exposedGw = new GatewayMcpService(List.of(cli));
        Map<String, List<ToolCallback>> gwGrouped = McpToolsets.groupServices(List.of(exposedGw));
        String prevRoProp = System.getProperty("shaft.mcp.readOnly");
        System.setProperty("shaft.mcp.readOnly", "true");
        try {
            List<ToolCallback> exposedCallbacks = McpToolsets.exposeCallbacks("", gwGrouped);
            ToolCallback callToolCb = exposedCallbacks.stream()
                    .filter(cb -> "shaft_call_tool".equals(cb.getToolDefinition().name()))
                    .findFirst().orElseThrow();
            String readRes = callToolCb.call("{\"name\":\"file_read\",\"arguments\":{\"path\":\"ro-ok.txt\"}}");
            assertTrue(readRes.contains("hello-ro"), "Read-only inner tool must succeed via shaft_call_tool: " + readRes);
            String writeRes = callToolCb.call("{\"name\":\"file_write\",\"arguments\":{\"path\":\"x.txt\",\"content\":\"no\"}}");
            assertTrue(writeRes.contains("read_only_mutation_refused"),
                    "Mutating inner tool must be refused via shaft_call_tool: " + writeRes);
        } finally {
            if (prevRoProp == null) {
                System.clearProperty("shaft.mcp.readOnly");
            } else {
                System.setProperty("shaft.mcp.readOnly", prevRoProp);
            }
        }
    }

    @Test
    void readOnlyGatewayCallbackAndSpringPropertyEnforceInnerToolPolicy(@TempDir Path temp) throws Exception {
        java.nio.file.Files.writeString(temp.resolve("ro-spring.txt"), "spring-ro",
                java.nio.charset.StandardCharsets.UTF_8);
        TerminalFileMcpService cli = new TerminalFileMcpService(
                McpWorkspacePolicy.of(temp), McpProcessRunner.system());
        GatewayMcpService exposedGw = new GatewayMcpService(List.of(cli));
        Map<String, List<ToolCallback>> gwGrouped = McpToolsets.groupServices(List.of(exposedGw));

        List<ToolCallback> exposed = McpToolsets.exposeCallbacks("", "true", gwGrouped);
        ToolCallback callToolCb = exposed.stream()
                .filter(cb -> "shaft_call_tool".equals(cb.getToolDefinition().name()))
                .findFirst().orElseThrow();

        String ok = callToolCb.call("{\"name\":\"file_read\",\"arguments\":{\"path\":\"ro-spring.txt\"}}");
        assertTrue(ok.contains("spring-ro"), ok);

        for (String blockedInput : List.of(
                "{\"name\":\"file_write\",\"arguments\":{\"path\":\"x.txt\",\"content\":\"no\"}}",
                "{malformed-json",
                "{}",
                "{\"name\":123}",
                "{\"name\":\"shaft_call_tool\",\"arguments\":{\"name\":\"file_write\"}}")) {
            String refused = callToolCb.call(blockedInput);
            assertTrue(refused.contains("read_only_mutation_refused"),
                    "Expected refusal for " + blockedInput + " but got: " + refused);
        }

        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> rawSpecs = context.getBean("toolSpecs", List.class);
        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> roSpecs =
                (List<McpServerFeatures.SyncToolSpecification>) McpToolsets.exposeToolSpecs("all", "true", rawSpecs);
        McpSchema.CallToolResult specRefused = roSpecs.getFirst().callHandler()
                .apply(null, new McpSchema.CallToolRequest("capture_generate_replay", Map.of()));
        assertTrue(Boolean.TRUE.equals(specRefused.isError()));

        // Additional McpToolsets helper branches
        assertTrue(McpToolsets.isFullModeEnabled("yes", null));
        assertTrue(McpToolsets.isReadOnlyModeEnabled(null, "yes"));
        assertFalse(McpToolsets.isReadOnlyModeEnabled("  ", ""));
        assertFalse(McpToolsets.isToolReadOnly(null));
        assertFalse(McpToolsets.isToolReadOnly("  "));
        assertFalse(McpToolsets.isToolReadOnly("no_such_tool"));
        assertTrue(McpToolsets.parseExplicitTools(null, Set.of("file_read")).isEmpty());
        assertTrue(McpToolsets.parseExplicitTools("   ", Set.of("file_read")).isEmpty());
        assertEquals(Set.of("file_read", "file_write"),
                McpToolsets.parseExplicitTools("file_read, , file_write", Set.of("file_read", "file_write")));
        assertEquals("[1,2]", McpToolsets.stripSchemaJson("[1,2]"));
        assertFalse(McpToolsets.validGroupNames().isBlank());
        assertFalse(McpToolsets.views(List.of(), rawSpecs).isEmpty());
        assertTrue(McpToolsets.compactToolsListBytes(
                List.of(new McpToolsets.ToolView("t", null, "{}"))) > 0);
        List<Object> nonSpecs = List.of("not-a-spec");
        assertEquals(nonSpecs, McpToolsets.exposeToolSpecs("all", false, null, false, nonSpecs));
        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> explicitSpec =
                (List<McpServerFeatures.SyncToolSpecification>) McpToolsets.exposeToolSpecs(
                        "", false, "capture_generate_replay, ", false, rawSpecs);
        assertEquals(1, explicitSpec.size());
        assertTrue(callToolCb.call(null).contains("read_only_mutation_refused"));
        assertTrue(callToolCb.call("").contains("read_only_mutation_refused"));
        assertTrue(callToolCb.call("[]").contains("read_only_mutation_refused"));
        assertTrue(callToolCb.call("{\"name\":\"   \"}").contains("read_only_mutation_refused"));

        // ReadOnlyGuardedCallback allows read-only tool invocation directly
        Map<String, List<ToolCallback>> cliGrouped = McpToolsets.groupServices(List.of(cli));
        List<ToolCallback> roCli = McpToolsets.exposeCallbacks("", false, "file_read", true, cliGrouped);
        String directRo = roCli.getFirst().call("{\"path\":\"ro-spring.txt\"}");
        assertTrue(directRo.contains("spring-ro"), directRo);
    }

    @Test
    void doctorEnvPreflightReportsThreeStateMediaCapability(@TempDir Path temp) {
        DoctorService available = new DoctorService(
                McpWorkspacePolicy.of(temp), new McpDoctorRemediationService(),
                () -> new com.shaft.ai.local.ManagedLocalAiService().inspect(), k -> null, b -> true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> availChecks = (List<Map<String, Object>>) available.envPreflight("media").get("checks");
        assertEquals(1, availChecks.size());
        assertEquals("available", availChecks.getFirst().get("capabilityState"));

        DoctorService missing = new DoctorService(
                McpWorkspacePolicy.of(temp), new McpDoctorRemediationService(),
                () -> new com.shaft.ai.local.ManagedLocalAiService().inspect(), k -> null, b -> false);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> missChecks = (List<Map<String, Object>>) missing.envPreflight("media").get("checks");
        assertEquals("missing", missChecks.getFirst().get("capabilityState"));

        DoctorService partial = new DoctorService(
                McpWorkspacePolicy.of(temp), new McpDoctorRemediationService(),
                () -> new com.shaft.ai.local.ManagedLocalAiService().inspect(), k -> null, "ffmpeg"::equals);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> partialChecks = (List<Map<String, Object>>) partial.envPreflight("media").get("checks");
        assertEquals("unknown", partialChecks.getFirst().get("capabilityState"));
    }

    private Map<String, List<ToolCallback>> groupedServices() {
        return McpToolsets.groupServices(List.of(
                context.getBean(EngineService.class),
                context.getBean(BrowserService.class),
                context.getBean(ElementService.class),
                context.getBean(MobileService.class),
                context.getBean(CaptureService.class),
                context.getBean(DoctorService.class),
                context.getBean(TraceService.class),
                context.getBean(HealerService.class),
                context.getBean(GuideService.class),
                context.getBean(ShaftProjectService.class),
                context.getBean(TestAutomationService.class),
                context.getBean(CodingPartnerService.class),
                context.getBean(AutobotService.class),
                context.getBean(PlannerService.class),
                context.getBean(InfrastructureMcpService.class),
                context.getBean(DesignService.class),
                context.getBean(ApiMcpService.class),
                context.getBean(DatabaseMcpService.class),
                context.getBean(DesktopMcpService.class),
                context.getBean(TerminalFileMcpService.class),
                context.getBean(PropertiesMcpService.class),
                context.getBean(VisualMcpService.class),
                context.getBean(GatewayMcpService.class)));
    }
}
