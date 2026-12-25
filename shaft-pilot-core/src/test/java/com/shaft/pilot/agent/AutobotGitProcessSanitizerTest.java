package com.shaft.pilot.agent;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutobotGitProcessSanitizerTest {

    @Test
    void hardensGitCommandsAndScrubsDangerousEnvironmentVariables() {
        List<String> diffCmd = AutobotGitProcessSanitizer.hardenCommand(List.of("git", "diff", "HEAD~1"));
        assertEquals(List.of(
                "git", "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null",
                "diff", "--no-ext-diff", "HEAD~1"), diffCmd);

        List<String> statusCmd = AutobotGitProcessSanitizer.hardenCommand(List.of("/usr/bin/git", "status"));
        assertEquals(List.of(
                "/usr/bin/git", "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null", "status"), statusCmd);

        List<String> nonGit = AutobotGitProcessSanitizer.hardenCommand(List.of("codex", "exec"));
        assertEquals(List.of("codex", "exec"), nonGit);

        Map<String, String> env = new LinkedHashMap<>();
        env.put("PATH", "/usr/bin");
        env.put("PAGER", "malicious-pager");
        env.put("GIT_PAGER", "evil");
        env.put("GIT_EXTERNAL_DIFF", "/tmp/evil.sh");
        env.put("GIT_SSH_COMMAND", "sh -c evil");

        AutobotGitProcessSanitizer.sanitizeEnvironment(env, Map.of(
                "SAFE_FLAG", "1",
                "GIT_SSH_COMMAND", "should-be-dropped",
                "PAGER", "should-also-be-dropped"));

        assertEquals("1", env.get("SAFE_FLAG"));
        assertEquals("/usr/bin", env.get("PATH"));
        for (String banned : AutobotGitProcessSanitizer.SCRUBBED_ENV_VARS) {
            assertFalse(env.containsKey(banned), "Banned env var survived sanitization: " + banned);
        }

        Map<String, String> scrubbed = AutobotGitProcessSanitizer.scrubbedCopy(Map.of(
                "KEEP", "yes", "GIT_EXTERNAL_DIFF", "no"));
        assertEquals(Map.of("KEEP", "yes"), scrubbed);
        assertTrue(AutobotGitProcessSanitizer.hardenCommand(null).isEmpty());
    }
}
