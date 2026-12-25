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

        // Null values inside BatchStep arguments, null/oversized/null-element batches, nested secrets & shaft_call_tool
        Map<String, Object> withNull = new java.util.LinkedHashMap<>();
        withNull.put("optional", null);
        withNull.put("nested", Map.of("inner", List.of(Map.of("authHeader", "secret-val"))));
        McpBatchPolicyEnforcer.BatchStep nestedStep = new McpBatchPolicyEnforcer.BatchStep("file_read", withNull);
        assertTrue(nestedStep.arguments().containsKey("optional"));
        Map<String, String> nestedSensitive = McpBatchPolicyEnforcer.summarizeSensitiveParameters(withNull);
        assertTrue(nestedSensitive.containsKey("nested.inner[0].authHeader"), nestedSensitive.toString());

        assertFalse(McpBatchPolicyEnforcer.evaluate(null, Set.of(), false).allowed());
        List<McpBatchPolicyEnforcer.BatchStep> nullElem = new java.util.ArrayList<>();
        nullElem.add(null);
        assertFalse(McpBatchPolicyEnforcer.evaluate(nullElem, Set.of(), false).allowed());
        List<McpBatchPolicyEnforcer.BatchStep> oversized = java.util.Collections.nCopies(
                McpBatchPolicyEnforcer.MAX_BATCH_STEPS + 1, new McpBatchPolicyEnforcer.BatchStep("file_read", Map.of()));
        assertFalse(McpBatchPolicyEnforcer.evaluate(oversized, Set.of(), false).allowed());

        // shaft_call_tool wrapping a mutating inner tool inside a batch is refused unless inner tool is leased
        McpBatchPolicyEnforcer.BatchStep wrappedWrite = new McpBatchPolicyEnforcer.BatchStep(
                "shaft_call_tool", Map.of("name", "file_write", "arguments", Map.of("path", "a.txt")));
        assertFalse(McpBatchPolicyEnforcer.evaluate(List.of(wrappedWrite), Set.of(), false).allowed());
        assertTrue(McpBatchPolicyEnforcer.evaluate(List.of(wrappedWrite), Set.of("file_write"), false).allowed());
        assertFalse(McpBatchPolicyEnforcer.evaluate(List.of(wrappedWrite), Set.of("file_write"), true).allowed());

        // Blank/null/recursive toolName, null args, nested lists, depth cap, null sensitive value, null decision fields
        assertTrue(new McpBatchPolicyEnforcer.BatchStep("file_read", null).arguments().isEmpty());
        assertFalse(McpBatchPolicyEnforcer.evaluate(List.of(
                new McpBatchPolicyEnforcer.BatchStep(null, Map.of()),
                new McpBatchPolicyEnforcer.BatchStep("shaft_call_tool", Map.of("name", "shaft_call_tool")),
                new McpBatchPolicyEnforcer.BatchStep("shaft_call_tool", Map.of("name", 123))),
                null, false).allowed());
        Map<String, Object> deep = new java.util.LinkedHashMap<>();
        deep.put("", "ignored-blank-key");
        deep.put("password", null);
        deep.put("matrix", List.of(List.of(Map.of("secretKey", "abc"))));
        Map<String, Object> cur = deep;
        for (int i = 0; i < 10; i++) {
            Map<String, Object> next = new java.util.LinkedHashMap<>();
            cur.put("lvl" + i, next);
            cur = next;
        }
        cur.put("token", "too-deep");
        Map<String, String> deepSummary = McpBatchPolicyEnforcer.summarizeSensitiveParameters(deep);
        assertEquals("[vault:len=0]", deepSummary.get("password"));
        assertTrue(deepSummary.containsKey("matrix[0][0].secretKey"));
        assertFalse(deepSummary.values().stream().anyMatch(v -> v.contains("too-deep")));
        assertTrue(new McpBatchPolicyEnforcer.StepDryRunSummary(0, "t", true, true, null).sensitiveParameters().isEmpty());
        McpBatchPolicyEnforcer.BatchPolicyDecision nullDecision =
                new McpBatchPolicyEnforcer.BatchPolicyDecision(true, "", null, null);
        assertTrue(nullDecision.deniedSteps().isEmpty());
        assertTrue(nullDecision.dryRunSummary().isEmpty());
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

        // Cover default messages, all signal keywords, HTTP 400/401, newline flattening & 240-char truncation
        assertEquals(AcpErrorMapper.CODE_QUOTA_EXHAUSTED, AcpErrorMapper.map(429, null).code());
        assertEquals(AcpErrorMapper.CODE_QUOTA_EXHAUSTED, AcpErrorMapper.map(0, "quota exceeded").code());
        assertEquals(AcpErrorMapper.CODE_QUOTA_EXHAUSTED, AcpErrorMapper.map(0, "rate limit").code());
        assertEquals(AcpErrorMapper.CODE_QUOTA_EXHAUSTED, AcpErrorMapper.map(0, "rate_limit").code());
        assertEquals(AcpErrorMapper.CODE_QUOTA_EXHAUSTED, AcpErrorMapper.map(0, "too many requests").code());
        assertEquals(AcpErrorMapper.CODE_POLICY_DENIED, AcpErrorMapper.map(401, null).code());
        assertEquals(AcpErrorMapper.CODE_POLICY_DENIED, AcpErrorMapper.map(0, "read_only_mutation_refused").code());
        assertEquals(AcpErrorMapper.CODE_POLICY_DENIED, AcpErrorMapper.map(0, "forbidden").code());
        assertEquals(AcpErrorMapper.CODE_INVALID_PARAMS, AcpErrorMapper.map(400, null).code());
        assertEquals(AcpErrorMapper.CODE_INVALID_PARAMS, AcpErrorMapper.map(0, "invalid param x").code());
        assertEquals(AcpErrorMapper.CODE_INVALID_PARAMS, AcpErrorMapper.map(0, "unknown parameter y").code());
        AcpErrorMapper.AcpError truncated = AcpErrorMapper.map(500, "a\r\n" + "z".repeat(300));
        assertEquals(AcpErrorMapper.CODE_INTERNAL_ERROR, truncated.code());
        assertTrue(truncated.message().endsWith("..."));
        assertFalse(truncated.message().contains("\n"));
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
