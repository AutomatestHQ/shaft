package com.shaft.pilot.agent;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

        // Reject RCE git flags and ext:: protocol
        for (List<String> bad : List.of(
                List.of("git", "-c", "core.editor=sh", "status"),
                List.of("git", "--config-env=core.editor=EVIL", "status"),
                List.of("git", "fetch", "--upload-pack=sh"),
                List.of("git", "push", "--receive-pack=sh"),
                List.of("git", "diff", "--ext-diff"),
                List.of("git", "clone", "ext::sh -c evil"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> AutobotGitProcessSanitizer.hardenCommand(bad));
        }

        // Insert --no-ext-diff only on first non-option subcommand (not commit message "diff")
        assertEquals(List.of("git", "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null",
                "-C", "/repo", "diff", "--no-ext-diff", "HEAD"),
                AutobotGitProcessSanitizer.hardenCommand(List.of("git", "-C", "/repo", "diff", "HEAD")));
        assertEquals(List.of("git", "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null",
                "commit", "-m", "diff"),
                AutobotGitProcessSanitizer.hardenCommand(List.of("git", "commit", "-m", "diff")));

        // Case-insensitive & GIT_CONFIG_* env scrubbing
        Map<String, String> rceEnv = new LinkedHashMap<>();
        rceEnv.put("git_ssh", "/tmp/evil");
        rceEnv.put("GIT_CONFIG_COUNT", "1");
        rceEnv.put("git_config_key_0", "core.fsmonitor");
        rceEnv.put("GIT_ASKPASS", "/tmp/ask");
        rceEnv.put("SAFE", "ok");
        AutobotGitProcessSanitizer.sanitizeEnvironment(rceEnv, Map.of("git_config_value_0", "evil"));
        assertEquals(Map.of("SAFE", "ok"), rceEnv);
    }

    @Test
    void rejectsAdditionalGitRceFlagsAndCloneUploadPackShortOption() {
        for (List<String> bad : List.of(
                List.of("git", "--exec-path", "/tmp/evil", "status"),
                List.of("git", "--exec-path=/tmp/evil", "status"),
                List.of("git", "--config", "core.editor=sh", "status"),
                List.of("git", "--config=core.editor=sh", "status"),
                List.of("git", "--template", "/tmp/tpl", "init"),
                List.of("git", "--template=/tmp/tpl", "init"),
                List.of("git", "-ccore.editor=sh", "status"),
                List.of("git", "clone", "-u", "sh", "https://example.com/repo.git"),
                List.of("git", "ls-remote", "-ush", "https://example.com/repo.git"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> AutobotGitProcessSanitizer.hardenCommand(bad),
                    "Expected rejection for " + bad);
        }

        assertEquals(List.of("git", "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null", "status", "-u"),
                AutobotGitProcessSanitizer.hardenCommand(List.of("git", "status", "-u")));
        assertEquals(List.of("git", "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null",
                "push", "-u", "origin", "main"),
                AutobotGitProcessSanitizer.hardenCommand(List.of("git", "push", "-u", "origin", "main")));

        assertTrue(AutobotGitProcessSanitizer.hardenCommand(List.of()).isEmpty());
        assertEquals(List.of("  "), AutobotGitProcessSanitizer.hardenCommand(List.of("  ")));
        assertTrue(AutobotGitProcessSanitizer.hardenCommand(List.of("git.exe", "show", "HEAD")).contains("--no-ext-diff"));
        assertTrue(AutobotGitProcessSanitizer.hardenCommand(List.of("git", "log", "-1")).contains("--no-ext-diff"));
        assertFalse(AutobotGitProcessSanitizer.hardenCommand(List.of("git", "--", "diff")).contains("--no-ext-diff"));
        assertFalse(AutobotGitProcessSanitizer.hardenCommand(List.of("git", "--version")).contains("--no-ext-diff"));
        assertThrows(IllegalArgumentException.class,
                () -> AutobotGitProcessSanitizer.hardenCommand(java.util.Arrays.asList("git", "status", null)));
        assertThrows(IllegalArgumentException.class,
                () -> AutobotGitProcessSanitizer.hardenCommand(List.of("git", "fetch", "--upload-pack", "sh")));

        Map<String, String> nullableEnv = new java.util.HashMap<>();
        nullableEnv.put("KEEP", "1");
        nullableEnv.put(null, "ignored");
        Map<String, String> overrides = new java.util.HashMap<>();
        overrides.put(null, "x");
        overrides.put("VAL_NULL", null);
        overrides.put("OK", "2");
        AutobotGitProcessSanitizer.sanitizeEnvironment(nullableEnv, overrides);
        AutobotGitProcessSanitizer.sanitizeEnvironment(nullableEnv, null);
        assertEquals("2", nullableEnv.get("OK"));
        assertTrue(AutobotGitProcessSanitizer.scrubbedCopy(null).isEmpty());
        assertEquals(Map.of("OK", "2"), AutobotGitProcessSanitizer.scrubbedCopy(overrides));
    }
}
