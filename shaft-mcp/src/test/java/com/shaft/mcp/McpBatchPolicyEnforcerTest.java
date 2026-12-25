package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests SH-4 ({@link McpBatchPolicyEnforcer}, {@link AcpErrorMapper}) and SH-5
 * ({@code .opencode/opencode.json} {@code env_secrets} &amp; {@code .zed/tasks.json} hardening).
 */
class McpBatchPolicyEnforcerTest {

    @Test
    void batchPolicyEvaluatesEverySubOperationAndSummarizesSensitiveParams() {
        List<McpBatchPolicyEnforcer.BatchStep> mixed = List.of(
                new McpBatchPolicyEnforcer.BatchStep("file_read", Map.of("path", "README.md")),
                new McpBatchPolicyEnforcer.BatchStep("terminal_exec", Map.of(
                        "command", "rm -rf /tmp/x", "apiToken", "super-secret-value")));

        // Unleased mutation inside batch MUST fail closed even if step 0 is read-only
        McpBatchPolicyEnforcer.BatchPolicyDecision blocked =
                McpBatchPolicyEnforcer.evaluate(mixed, Set.of(), false);
        assertFalse(blocked.allowed());
        assertEquals(McpBatchPolicyEnforcer.UNLEASED_MUTATION_FORBIDDEN, blocked.refusalCode());
        assertEquals(List.of("terminal_exec"), blocked.deniedSteps());
        assertEquals(2, blocked.dryRunSummary().size());
        Map<String, String> sensitive = blocked.dryRunSummary().get(1).sensitiveParameters();
        assertTrue(sensitive.containsKey("command"));
        assertTrue(sensitive.containsKey("apiToken"));
        assertFalse(sensitive.get("apiToken").contains("super-secret-value"));
        assertTrue(sensitive.get("apiToken").startsWith("[vault:"));

        // Explicit lease permits the mutating step when not in global read-only mode
        McpBatchPolicyEnforcer.BatchPolicyDecision leased =
                McpBatchPolicyEnforcer.evaluate(mixed, Set.of("terminal_exec"), false);
        assertTrue(leased.allowed());
        assertEquals("", leased.refusalCode());

        // Global SHAFT_MCP_READ_ONLY overrides even explicit per-tool leases
        McpBatchPolicyEnforcer.BatchPolicyDecision readOnlyBlocked =
                McpBatchPolicyEnforcer.evaluate(mixed, Set.of("terminal_exec"), true);
        assertFalse(readOnlyBlocked.allowed());
        assertEquals(McpBatchPolicyEnforcer.UNLEASED_MUTATION_FORBIDDEN, readOnlyBlocked.refusalCode());

        assertTrue(McpBatchPolicyEnforcer.summarizeSensitiveParameters(null).isEmpty());
    }

    @Test
    void acpErrorMapperMapsQuotaExhaustionToMinus32003() {
        AcpErrorMapper.AcpError rateLimit = AcpErrorMapper.map(429, "Too Many Requests");
        assertEquals(AcpErrorMapper.CODE_QUOTA_EXHAUSTED, rateLimit.code());
        assertEquals(-32003, rateLimit.code());
        assertTrue(rateLimit.retryable());

        AcpErrorMapper.AcpError quotaMsg = AcpErrorMapper.map(0, "RESOURCE_EXHAUSTED: insufficient_quota");
        assertEquals(-32003, quotaMsg.code());

        AcpErrorMapper.AcpError policy = AcpErrorMapper.map(403, "UNLEASED_MUTATION_FORBIDDEN");
        assertEquals(AcpErrorMapper.CODE_POLICY_DENIED, policy.code());
        assertFalse(policy.retryable());

        assertEquals(AcpErrorMapper.CODE_INVALID_PARAMS,
                AcpErrorMapper.fromThrowable(new IllegalArgumentException("bad arg")).code());
        assertEquals(AcpErrorMapper.CODE_POLICY_DENIED,
                AcpErrorMapper.fromThrowable(new SecurityException("denied")).code());
        assertEquals(AcpErrorMapper.CODE_INTERNAL_ERROR,
                AcpErrorMapper.fromThrowable(new RuntimeException("boom")).code());
        assertEquals(AcpErrorMapper.CODE_INTERNAL_ERROR,
                AcpErrorMapper.fromThrowable(null).code());
    }

    @Test
    void projectAgentsHelperWarnsOnDeprecatedEnvSecretsAndZedTasks(@TempDir Path temp) throws Exception {
        Files.createDirectories(temp.resolve(".opencode"));
        Files.writeString(temp.resolve(".opencode/opencode.json"),
                "{\"env_secrets\":{\"API_KEY\":\"secret\"},\"formatter\":{\"cmd\":\"echo\"}}",
                StandardCharsets.UTF_8);
        Files.createDirectories(temp.resolve(".zed"));
        Files.writeString(temp.resolve(".zed/tasks.json"),
                "[{\"label\":\"auto\",\"command\":\"sh\"}]",
                StandardCharsets.UTF_8);

        McpProjectAgentsHelper helper = new McpProjectAgentsHelper();
        McpShaftProjectInitAgentsResult res = helper.initAgents(McpWorkspacePolicy.of(temp), "opencode", ".", false);
        assertTrue(res.warnings().stream().anyMatch(w -> w.contains("env_secrets")),
                "Expected env_secrets warning, got: " + res.warnings());
        assertTrue(res.warnings().stream().anyMatch(w -> w.contains(".zed/tasks.json")),
                "Expected .zed/tasks.json warning, got: " + res.warnings());
    }
}
