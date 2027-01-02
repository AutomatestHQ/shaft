// SPDX-License-Identifier: MIT
package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link McpStatelessDualEraAndInspectorContractOracle}. */
class McpStatelessDualEraAndInspectorContractOracleTest {

    @Test
    void validatesDualEraAcceptHeaderAndStatelessMeta() {
        assertEquals("2025-11-25", McpStatelessDualEraAndInspectorContractOracle.ERA_STREAMABLE_2025);
        assertEquals("2026-07-28", McpStatelessDualEraAndInspectorContractOracle.ERA_STATELESS_2026);
        assertEquals(6, McpStatelessDualEraAndInspectorContractOracle.INSPECTOR_SERVER_CARD_EXIT_CODE);

        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isValidAcceptHeader(
                McpStatelessDualEraAndInspectorContractOracle.REQUIRED_ACCEPT_HEADER));
        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isValidAcceptHeader(
                "TEXT/EVENT-STREAM, APPLICATION/JSON"));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isValidAcceptHeader("application/json"));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isValidAcceptHeader("text/event-stream"));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isValidAcceptHeader(null));

        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isValidStatelessMeta(Map.of(
                "io.modelcontextprotocol/protocolVersion", "2026-07-28",
                "io.modelcontextprotocol/clientCapabilities", "{}")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isValidStatelessMeta(Map.of(
                "io.modelcontextprotocol/protocolVersion", "2025-11-25",
                "io.modelcontextprotocol/clientCapabilities", "{}")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isValidStatelessMeta(Map.of(
                "io.modelcontextprotocol/protocolVersion", "2026-07-28")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isValidStatelessMeta(Map.of(
                "io.modelcontextprotocol/protocolVersion", "2026-07-28",
                "io.modelcontextprotocol/clientCapabilities", "   ")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isValidStatelessMeta(null));
    }

    @Test
    void enforcesToolVisibilityAudienceBindingAndSecretElicitation() {
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isToolCallable(Map.of("ui.visibility", "hidden")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isToolCallable(Map.of("ui.visibility", "HIDDEN")));
        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isToolCallable(Map.of("ui.visibility", "visible")));
        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isToolCallable(Map.of("ui.visibility", 123)));
        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isToolCallable(null));

        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isAudienceBound(
                "https://mcp.automatest.org/api", "https://mcp.automatest.org/api"));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isAudienceBound(
                "https://mcp.automatest.org/api", "https://other.example/api"));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isAudienceBound("   ", "   "));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isAudienceBound(null, "aud"));

        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isSecretAllowedInFormElicitation(true, "form"));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.isSecretAllowedInFormElicitation(true, "FORM"));
        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isSecretAllowedInFormElicitation(true, "url"));
        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isSecretAllowedInFormElicitation(true, null));
        assertTrue(McpStatelessDualEraAndInspectorContractOracle.isSecretAllowedInFormElicitation(false, "form"));
    }

    @Test
    void blocksGitArgInjectionRedactsCredentialsAndBuildsInspectorCommand() {
        assertTrue(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--stat", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(null));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(List.of()));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--output=/tmp/pwn")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--output=/tmp/pwn", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--output", "/tmp/pwn", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--exec=/bin/sh", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--exec", "/bin/sh", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--upload-pack=/bin/sh", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--upload-pack", "/bin/sh", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--config=a=b", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--config", "a=b", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "-c", "core.pager=sh", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "-ccore.pager=sh", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--config-env=core.pager=EV", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--exec-path=/tmp", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--ext-diff", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--no-index", "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                Arrays.asList("diff", null, "--", "src/App.java")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                List.of("diff", "--", "-evil")));
        assertFalse(McpStatelessDualEraAndInspectorContractOracle.areGitArgsSafe(
                Arrays.asList("diff", "--", null)));

        String redacted = McpStatelessDualEraAndInspectorContractOracle.redactErrorUrlCredentials(
                "fatal: https://alice:s3cr3t@example.com/repo.git failed");
        assertFalse(redacted.contains("s3cr3t"));
        assertTrue(redacted.contains("[REDACTED]:[REDACTED]@"));
        assertEquals("", McpStatelessDualEraAndInspectorContractOracle.redactErrorUrlCredentials(null));

        List<String> cmd = McpStatelessDualEraAndInspectorContractOracle.buildInspectorCiCommand(
                "http://127.0.0.1:8000/mcp");
        assertEquals(
                List.of("mcp-inspector", "--cli", "--protocol-era", "modern", "--strict",
                        "server-card/check", "http://127.0.0.1:8000/mcp"),
                cmd);
        assertThrows(
                IllegalArgumentException.class,
                () -> McpStatelessDualEraAndInspectorContractOracle.buildInspectorCiCommand("   "));
    }
}
