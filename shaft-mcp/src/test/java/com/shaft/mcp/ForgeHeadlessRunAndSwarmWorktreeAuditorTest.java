package com.shaft.mcp;

import com.shaft.mcp.ForgeHeadlessRunAndSwarmWorktreeAuditor.ArtifactSnapshot;
import com.shaft.mcp.ForgeHeadlessRunAndSwarmWorktreeAuditor.AuditResult;
import com.shaft.mcp.ForgeHeadlessRunAndSwarmWorktreeAuditor.HeadlessRunConfig;
import com.shaft.mcp.ForgeHeadlessRunAndSwarmWorktreeAuditor.SigintReceipt;
import com.shaft.mcp.ForgeHeadlessRunAndSwarmWorktreeAuditor.SwarmWorkerSpec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeHeadlessRunAndSwarmWorktreeAuditorTest {

    @Test
    void headlessRunBoundsAndPromptStrip() {
        AuditResult bad = ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(true, false, 0, 0, 0.0, List.of("*"), "run --yes", true));
        assertFalse(bad.pass());
        assertEquals(
                List.of(
                        "UNSAFE_AUTO_APPROVE",
                        "UNBOUNDED_FILES",
                        "UNBOUNDED_ITERATIONS",
                        "UNBOUNDED_BUDGET",
                        "UNBOUNDED_PATHS",
                        "PROMPT_FLAG_STRIP"),
                bad.findings());

        AuditResult mixedUnbounded = ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(true, true, 5, 10, 2.5, List.of("src/test/", "*"), "run --yes=true", true));
        assertEquals(List.of("UNBOUNDED_PATHS", "PROMPT_FLAG_STRIP"), mixedUnbounded.findings());

        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(true, true, 2, 3, Double.POSITIVE_INFINITY, List.of("../etc"), "run -y", true)).pass());
        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(true, true, 2, 3, Double.NaN, List.of("C:/Windows"), "run \"--auto-approve\"", true)).pass());
        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(true, true, 2, 3, 1.0, Arrays.asList(null, "src/test/"), "run -c", true)).pass());
        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(true, true, 2, 3, 1.0, List.of(), "verify", false)).pass());
        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(true, true, 2, 3, 1.0, List.of("src/../other"), "verify", false)).pass());
        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(true, true, 2, 3, 1.0, List.of("src/test/\0"), "verify", false)).pass());

        assertTrue(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(true, true, 5, 10, 2.5, List.of("src/test/"), "verify", false)).pass());
        assertTrue(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditHeadlessRun(
                new HeadlessRunConfig(false, false, 0, 0, 0.0, null, null, true)).pass());
    }

    @Test
    void artifactDriftNormalizesPathsAndBlocksSecretsAndMedia() {
        ArtifactSnapshot before = new ArtifactSnapshot(Map.of("./a.json", "h1", "b.json", "h2"), Set.of());
        ArtifactSnapshot after = new ArtifactSnapshot(
                Map.of("a.json", "h9", "sub/../new.tmp", "h3"),
                Set.of(".env.local", "sub/.env ", "c.mp4", "keys/id_rsa"));
        AuditResult bad = ForgeHeadlessRunAndSwarmWorktreeAuditor.auditArtifactDrift(
                before, after, Set.of(), Set.of());
        assertFalse(bad.pass());
        assertEquals(
                List.of(
                        "MODIFIED_DRIFT:a.json",
                        "UNTRACKED_DRIFT:new.tmp",
                        "DELETED_DRIFT:b.json",
                        "FORBIDDEN_GIT_ARCHIVE:.env.local",
                        "FORBIDDEN_GIT_ARCHIVE:c.mp4",
                        "FORBIDDEN_GIT_ARCHIVE:keys/id_rsa",
                        "FORBIDDEN_GIT_ARCHIVE:sub/.env"),
                bad.findings());

        assertTrue(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditArtifactDrift(
                before,
                new ArtifactSnapshot(Map.of("a.json", "h9", "new.tmp", "h3"), Set.of("ok.json")),
                Set.of("a.json", "b.json"),
                Set.of("./new.tmp")).pass());

        Map<String, String> nullKeyMap = new HashMap<>();
        nullKeyMap.put(null, "h1");
        assertThrows(IllegalArgumentException.class, () -> new ArtifactSnapshot(nullKeyMap, Set.of()));
        Set<String> nullPathSet = new HashSet<>();
        nullPathSet.add(null);
        assertThrows(IllegalArgumentException.class, () -> new ArtifactSnapshot(Map.of(), nullPathSet));

        ArtifactSnapshot dupNorm = new ArtifactSnapshot(Map.of("a.json", "h1", "./a.json", "h9"), Set.of());
        assertThrows(IllegalArgumentException.class, () ->
                ForgeHeadlessRunAndSwarmWorktreeAuditor.auditArtifactDrift(before, dupNorm, Set.of(), Set.of()));

        AuditResult dedupArchives = ForgeHeadlessRunAndSwarmWorktreeAuditor.auditArtifactDrift(
                new ArtifactSnapshot(Map.of(), Set.of("sub/.env ", "./z.mp4")),
                new ArtifactSnapshot(Map.of(), Set.of("sub/.env", "a.mp4")),
                Set.of(),
                Set.of());
        assertEquals(
                List.of(
                        "FORBIDDEN_GIT_ARCHIVE:a.mp4",
                        "FORBIDDEN_GIT_ARCHIVE:sub/.env",
                        "FORBIDDEN_GIT_ARCHIVE:z.mp4"),
                dedupArchives.findings());
        assertThrows(UnsupportedOperationException.class, () -> before.fileHashes().put("x", "y"));
        assertThrows(UnsupportedOperationException.class, () -> after.archivedToGitIndex().add("x"));
    }

    @Test
    void swarmIsolationNormalizesProfilesAndHandlesInvalidWorkers() {
        assertEquals(List.of("EMPTY_SWARM"),
                ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSwarmWorktrees(List.of()).findings());

        List<SwarmWorkerSpec> specs = Arrays.asList(
                new SwarmWorkerSpec("w1", "refs/heads/forge-task-1", 9222, "/tmp/p1/", true, true),
                new SwarmWorkerSpec("w2", "wt-a", 9222, "/tmp/a/../p1", false, false),
                new SwarmWorkerSpec("w3", "wt-a", 9223, "/tmp/p3", false, false),
                new SwarmWorkerSpec("w4", "refs/heads/", 70000, "", false, false),
                new SwarmWorkerSpec("w1", "wt-b", 1, "/tmp/p4", false, false),
                new SwarmWorkerSpec(" ", "wt-c", 65535, "/tmp/p5", false, false),
                null);
        AuditResult bad = ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSwarmWorktrees(specs);
        assertFalse(bad.pass());
        assertEquals(
                List.of(
                        "HARDCODED_BRANCH:w1",
                        "MKDTEMP_FALLBACK:w1",
                        "FORCED_AUTO_APPROVE:w1",
                        "DUPLICATE_PORT:w2",
                        "DUPLICATE_PROFILE:w2",
                        "DUPLICATE_BRANCH:w3",
                        "MISSING_BRANCH:w4",
                        "INVALID_PORT:w4",
                        "MISSING_PROFILE:w4",
                        "DUPLICATE_WORKER_ID:w1",
                        "MISSING_WORKER_ID:5",
                        "INVALID_WORKER:6"),
                bad.findings());

        assertTrue(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSwarmWorktrees(List.of(
                new SwarmWorkerSpec("w1", "frg-r1-w1", 9222, "/tmp/p1", false, false),
                new SwarmWorkerSpec("w2", "frg-r1-w2", 9223, "/tmp/p2", false, false))).pass());
    }

    @Test
    void sigintCheckpointAndSecretScrubbing() {
        String apiKeyLabel = "api_" + "key";
        String passwordLabel = "pass" + "word";
        String ghOauth = "gh" + "o_" + "1234567890abcdef";
        AuditResult bad = ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSigintCheckpoint(
                new SigintReceipt(1, false, false, "0644", apiKeyLabel + "=syntheticValue123"));
        assertFalse(bad.pass());
        assertEquals(
                List.of(
                        "INVALID_SIGINT_EXIT:1",
                        "MISSING_CHECKPOINT",
                        "NON_ATOMIC_CHECKPOINT",
                        "INSECURE_MODE:0644",
                        "UNREDACTED_SECRET"),
                bad.findings());

        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSigintCheckpoint(
                new SigintReceipt(130, true, true, "0600", "{\"" + apiKeyLabel + "\":\"syntheticValue123\"}")).pass());
        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSigintCheckpoint(
                new SigintReceipt(130, true, true, "0600", passwordLabel + "=*syntheticValue123")).pass());
        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSigintCheckpoint(
                new SigintReceipt(130, true, true, "0600", passwordLabel + "=<syntheticValue>")).pass());
        assertFalse(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSigintCheckpoint(
                new SigintReceipt(130, true, true, "0600", ghOauth)).pass());

        assertTrue(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSigintCheckpoint(
                new SigintReceipt(
                        ForgeHeadlessRunAndSwarmWorktreeAuditor.SIGINT_EXIT,
                        true,
                        true,
                        "0600",
                        "forge-task-1-completed-ok disk-benchmark-run-1 " + apiKeyLabel + "=***REDACTED***")).pass());
        assertTrue(ForgeHeadlessRunAndSwarmWorktreeAuditor.auditSigintCheckpoint(
                new SigintReceipt(130, true, true, "0600", null)).pass());
    }
}
