package com.shaft.commandline.command;

import com.shaft.commandline.ShaftCli;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillsCommandTest {

    @Test
    void syncCheckAndFindWorkOfflineWithSkillsLockV2(@TempDir Path temp) throws Exception {
        Path source = Files.createDirectories(temp.resolve("src-skill"));
        Files.writeString(source.resolve("SKILL.md"), "---\nname: shaft-developer\n---\n# Router\n", StandardCharsets.UTF_8);
        Path specialists = Files.createDirectories(source.resolve("references/specialists"));
        Files.writeString(specialists.resolve("browser-testing.md"), "# Browser Playwright Selenium\n", StandardCharsets.UTF_8);
        Files.writeString(specialists.resolve("api-testing.md"), "# REST API Schema\n", StandardCharsets.UTF_8);

        ExecResult usage = run("skills");
        assertEquals(0, usage.exitCode());
        assertTrue(usage.out().contains("sync"));

        ExecResult missing = run("skills", "check", "--project-dir", temp.toString(), "--json");
        assertEquals(1, missing.exitCode());
        assertTrue(missing.out().contains("\"status\" : \"missing\"") || missing.out().contains("\"status\":\"missing\""));
        assertTrue(missing.out().contains("\"telemetryDisabled\" : true") || missing.out().contains("\"telemetryDisabled\":true"));

        ExecResult synced = run("skills", "sync", "--source-dir", source.toString(), "--project-dir", temp.toString());
        assertEquals(0, synced.exitCode());
        String hash = synced.out().trim();
        assertEquals(64, hash.length());

        ExecResult checked = run("skills", "check", "--project-dir", temp.toString(), "--json");
        assertEquals(0, checked.exitCode());
        assertTrue(checked.out().contains("\"tracked\""));
        assertTrue(checked.out().contains(hash));

        // Drift detection after modifying installed skill file
        Files.writeString(temp.resolve(".agents/skills/shaft-developer/SKILL.md"), "# drifted\n", StandardCharsets.UTF_8);
        ExecResult drifted = run("skills", "check", "--project-dir", temp.toString());
        assertEquals(1, drifted.exitCode());
        assertTrue(drifted.out().contains("modified"));

        // Invalid lock version & malformed JSON
        Files.writeString(temp.resolve("skills-lock.json"), "{broken-json", StandardCharsets.UTF_8);
        ExecResult badJson = run("skills", "check", "--project-dir", temp.toString(), "--json");
        assertEquals(1, badJson.exitCode());
        assertTrue(badJson.out().contains("invalid_json"));

        Files.writeString(temp.resolve("skills-lock.json"), "{\"version\":1,\"skills\":{}}", StandardCharsets.UTF_8);
        assertEquals(1, run("skills", "check", "--project-dir", temp.toString()).exitCode());

        // Untracked entry
        Files.writeString(temp.resolve("skills-lock.json"), "{\"version\":2,\"skills\":{}}", StandardCharsets.UTF_8);
        assertEquals(1, run("skills", "check", "--project-dir", temp.toString()).exitCode());

        // Missing source SKILL.md fails cleanly
        assertEquals(1, run("skills", "sync", "--source-dir", temp.resolve("nope").toString(), "--project-dir", temp.toString()).exitCode());

        // Offline find
        ExecResult found = run("skills", "find", "--specialists-dir", specialists.toString(), "playwright", "selenium");
        assertEquals(0, found.exitCode());
        assertTrue(found.out().contains("browser-testing.md"));
        assertTrue(found.out().contains("2"));

        // Find with missing dir, non-md file, and non-matching query
        Files.writeString(specialists.resolve("notes.txt"), "playwright", StandardCharsets.UTF_8);
        ExecResult noMatch = run("skills", "find", "--specialists-dir", specialists.toString(), "nonexistent-xyz");
        assertEquals(0, noMatch.exitCode());
        assertEquals("[]", noMatch.out().replace(" ", "").trim());
        assertEquals(0, run("skills", "find", "--specialists-dir", temp.resolve("no-dir").toString(), "x").exitCode());

        // Sync overwrites existing lock & dir cleanly (even when lock was a JSON array)
        Files.writeString(temp.resolve("skills-lock.json"), "[]", StandardCharsets.UTF_8);
        assertEquals(0, run("skills", "sync", "--source-dir", source.toString(), "--project-dir", temp.toString()).exitCode());

        // Missing installed skill directory returns missing_dir
        Path installedDir = temp.resolve(".agents/skills/shaft-developer");
        try (var walk = Files.walk(installedDir)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
        ExecResult missingDir = run("skills", "check", "--project-dir", temp.toString(), "--json");
        assertEquals(1, missingDir.exitCode());
        assertTrue(missingDir.out().contains("missing_dir"));

        // Symlinked skill directory rejected during check
        try {
            Files.createSymbolicLink(installedDir, source);
            ExecResult symCheck = run("skills", "check", "--project-dir", temp.toString(), "--json");
            assertEquals(1, symCheck.exitCode());
            assertTrue(symCheck.out().contains("symlink_rejected"));
            Files.deleteIfExists(installedDir);

            // Symlinked skills-lock.json rejected during sync
            Path realLock = temp.resolve("real-lock.json");
            Files.writeString(realLock, "{}", StandardCharsets.UTF_8);
            Files.deleteIfExists(temp.resolve("skills-lock.json"));
            Files.createSymbolicLink(temp.resolve("skills-lock.json"), realLock);
            assertEquals(1, run("skills", "sync", "--source-dir", source.toString(), "--project-dir", temp.toString()).exitCode());
        } catch (UnsupportedOperationException ignored) {
            // Skip symlink checks on filesystems without symlink support
        }
    }

    private static ExecResult run(String... args) {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int code = new CommandLine(new ShaftCli())
                .setOut(new PrintWriter(out))
                .setErr(new PrintWriter(err))
                .execute(args);
        return new ExecResult(code, out.toString(), err.toString());
    }

    private record ExecResult(int exitCode, String out, String err) {
    }
}
