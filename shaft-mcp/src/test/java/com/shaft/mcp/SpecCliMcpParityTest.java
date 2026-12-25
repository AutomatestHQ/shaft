package com.shaft.mcp;

import io.modelcontextprotocol.server.McpServerFeatures;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC CLI-to-MCP parity contract gate (#8612 / #8613): verifies 1:1 parameter names, JSON Schema
 * types, required lists, and {@code readOnlyHint}/{@code destructiveHint} across live Spring
 * {@code @Tool}/{@code @McpTool} definitions, {@code tool-index.json}, and {@code command-index.json},
 * plus parser validation of CLI {@code tryCommand} recovery strings.
 */
@SpringBootTest(properties = {"spring.ai.mcp.server.enabled=false", "shaft.mcp.toolsets=all"})
class SpecCliMcpParityTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private GatewayMcpService gatewayMcpService;

    @Test
    void liveToolsMatchToolIndexAndCommandIndexWithoutDrift() throws Exception {
        @SuppressWarnings("unchecked")
        List<ToolCallback> domainCallbacks = context.getBean("shaftTools", List.class);
        List<ToolCallback> allCallbacks = new ArrayList<>(domainCallbacks);
        allCallbacks.addAll(List.of(ToolCallbacks.from(gatewayMcpService)));

        @SuppressWarnings("unchecked")
        List<McpServerFeatures.SyncToolSpecification> specs = context.getBean("toolSpecs", List.class);

        Path commandIndex = resolveCommandIndex();
        SpecCliMcpContractVerifier.VerificationReport report =
                SpecCliMcpContractVerifier.verify(allCallbacks, specs, commandIndex);

        assertTrue(report.passed(), "SPEC CLI-to-MCP drift detected: " + report.defects());
        assertEquals(218, report.verifiedTools());
        assertTrue(report.verifiedCommands() >= 31, "Expected >= 31 CLI commands, got " + report.verifiedCommands());

        Set<String> commands = SpecCliMcpContractVerifier.loadCommandNames(commandIndex);
        assertTrue(commands.contains("skills"));
        assertTrue(commands.contains("triage"));
        assertTrue(SpecCliMcpContractVerifier.isValidTryCommand("shaft-cli tools describe file_read", commands));
        assertTrue(SpecCliMcpContractVerifier.isValidTryCommand("shaft-cli triage --max-clusters 10", commands));
        assertTrue(SpecCliMcpContractVerifier.isValidTryCommand("shaft-cli triage review --run target", commands));
        assertTrue(SpecCliMcpContractVerifier.isValidTryCommand("shaft skills check --json", commands));
        assertFalse(SpecCliMcpContractVerifier.isValidTryCommand("shaft-cli nonexistent-subcommand", commands));
        assertFalse(SpecCliMcpContractVerifier.isValidTryCommand("unknown-bin tools", commands));
        assertFalse(SpecCliMcpContractVerifier.isValidTryCommand("shaft-cli", commands));
        assertFalse(SpecCliMcpContractVerifier.isValidTryCommand("", commands));
        assertFalse(SpecCliMcpContractVerifier.isValidTryCommand(null, commands));
        assertFalse(SpecCliMcpContractVerifier.isValidTryCommand("shaft-cli triage", Set.of()));

        // Exercise drift/error detection paths in SpecCliMcpContractVerifier
        Path tmpDir = Files.createTempDirectory("spec-parity-");
        try {
            Path missingCmd = tmpDir.resolve("missing.json");
            SpecCliMcpContractVerifier.VerificationReport missingReport =
                    SpecCliMcpContractVerifier.verify(List.of(), List.of(), missingCmd);
            assertFalse(missingReport.passed());

            Path badCmd = Files.writeString(tmpDir.resolve("bad-cmd.json"),
                    "{\"commands\":[{\"name\":\"dup\",\"description\":\"a\"},{\"name\":\"dup\",\"description\":\"b\"},{\"name\":\"\",\"description\":\"\"}]}");
            SpecCliMcpContractVerifier.VerificationReport dupCmdReport =
                    SpecCliMcpContractVerifier.verify(allCallbacks, specs, badCmd);
            assertFalse(dupCmdReport.passed());
            assertTrue(dupCmdReport.defects().stream().anyMatch(d -> d.contains("Duplicate command")));

            Path emptyCmd = Files.writeString(tmpDir.resolve("empty-cmd.json"), "{\"commands\":[]}");
            assertFalse(SpecCliMcpContractVerifier.verify(allCallbacks, specs, emptyCmd).passed());

            // Mismatched live tool callback (extra tool + mismatched param types/required)
            ToolCallback fakeTool = new ToolCallback() {
                @Override
                public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
                    return org.springframework.ai.tool.definition.DefaultToolDefinition.builder()
                            .name("file_read")
                            .description("bad")
                            .inputSchema("{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"integer\"}},\"required\":[]}")
                            .build();
                }

                @Override
                public String call(String toolInput) {
                    return "{}";
                }
            };
            ToolCallback ghostTool = new ToolCallback() {
                @Override
                public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
                    return org.springframework.ai.tool.definition.DefaultToolDefinition.builder()
                            .name("ghost_unindexed_tool")
                            .description("ghost")
                            .inputSchema("{\"type\":\"object\",\"properties\":{}}")
                            .build();
                }

                @Override
                public String call(String toolInput) {
                    return "{}";
                }
            };
            SpecCliMcpContractVerifier.VerificationReport mismatch =
                    SpecCliMcpContractVerifier.verify(List.of(fakeTool, fakeTool, ghostTool), List.of(), null);
            assertFalse(mismatch.passed());
            assertTrue(mismatch.defects().stream().anyMatch(d -> d.contains("Duplicate live ToolCallback")));
            assertTrue(mismatch.defects().stream().anyMatch(d -> d.contains("Live tool missing from tool-index.json")));

            // Additional drift branches: param name divergence, duplicate SyncToolSpecification, null defects/commands
            assertTrue(new SpecCliMcpContractVerifier.VerificationReport(true, 0, 0, null).defects().isEmpty());
            assertFalse(SpecCliMcpContractVerifier.isValidTryCommand("shaft-cli triage", null));
            ToolCallback badParamsTool = new ToolCallback() {
                @Override
                public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
                    return org.springframework.ai.tool.definition.DefaultToolDefinition.builder()
                            .name("file_read")
                            .description("bad-params")
                            .inputSchema("{\"type\":\"object\",\"properties\":{\"wrongParam\":{\"type\":\"string\"}}}")
                            .build();
                }

                @Override
                public String call(String toolInput) {
                    return "{}";
                }
            };
            SpecCliMcpContractVerifier.VerificationReport paramDrift =
                    SpecCliMcpContractVerifier.verify(List.of(badParamsTool), List.of(specs.getFirst(), specs.getFirst()), null);
            assertFalse(paramDrift.passed());
            assertTrue(paramDrift.defects().stream().anyMatch(d -> d.contains("param names diverge")));
            assertTrue(paramDrift.defects().stream().anyMatch(d -> d.contains("Duplicate live SyncToolSpecification")));
        } finally {
            Files.deleteIfExists(tmpDir.resolve("bad-cmd.json"));
            Files.deleteIfExists(tmpDir.resolve("empty-cmd.json"));
            Files.deleteIfExists(tmpDir);
        }
    }

    private static Path resolveCommandIndex() {
        Path fromModule = Path.of("..", "shaft-cli", "src", "main", "resources",
                "META-INF", "shaft-cli", "command-index.json").normalize();
        if (Files.isRegularFile(fromModule)) {
            return fromModule;
        }
        return Path.of("shaft-cli", "src", "main", "resources",
                "META-INF", "shaft-cli", "command-index.json").normalize();
    }
}
