package com.shaft.commandline.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class SkillLockV2HasherTest {

    @Test
    void matchesPublishedSkillsLockV2ReferenceVectors() {
        assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                SkillLockV2Hasher.hashEntries(List.of()));
        SkillLockV2Hasher.SkillFileEntry single = new SkillLockV2Hasher.SkillFileEntry(
                "SKILL.md", "# hi\r\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("SKILL.md", single.relativePath());
        assertArrayEquals("# hi\r\n".getBytes(StandardCharsets.UTF_8), single.content());
        assertEquals(
                "93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55",
                SkillLockV2Hasher.hashEntries(List.of(single)));
        assertEquals(
                "b22c4d22aa319d2924312fa18fcbfedc88fa89c74dbd8f298c683e1caf7b7f24",
                SkillLockV2Hasher.hashEntries(List.of(
                        new SkillLockV2Hasher.SkillFileEntry(
                                "docs/b.md", "b\n".getBytes(StandardCharsets.UTF_8)),
                        new SkillLockV2Hasher.SkillFileEntry(
                                "SKILL.md", "a\r\n".getBytes(StandardCharsets.UTF_8)))));
    }

    @Test
    void preservesBinaryNulContentAndExcludesMetadataAndGit(@TempDir Path temp) throws Exception {
        byte[] binary = new byte[]{0x00, '\r', '\n', 0x01};
        assertArrayEquals(binary, SkillLockV2Hasher.normalizeLineEndings(binary));

        Path skill = Files.createDirectories(temp.resolve("skill"));
        Files.writeString(skill.resolve("SKILL.md"), "# hi\r\n", StandardCharsets.UTF_8);
        Files.writeString(skill.resolve("metadata.json"), "{\"ignored\":true}", StandardCharsets.UTF_8);
        Path gitDir = Files.createDirectories(skill.resolve(".git"));
        Files.writeString(gitDir.resolve("HEAD"), "ref: refs/heads/main\n", StandardCharsets.UTF_8);

        assertEquals(
                "93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55",
                SkillLockV2Hasher.computeFolderHash(skill, temp));
        assertEquals(
                "93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55",
                SkillLockV2Hasher.computeFolderHash(skill, null));
        Path otherBoundary = Files.createDirectories(temp.resolve("other-boundary"));
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> SkillLockV2Hasher.computeFolderHash(skill, otherBoundary));

        Path outside = Files.writeString(temp.resolve("outside.txt"), "secret", StandardCharsets.UTF_8);
        Path confinedRoot = Files.createDirectories(temp.resolve("confined"));
        Path confinedSkill = Files.createDirectories(confinedRoot.resolve("skill"));
        Files.writeString(confinedSkill.resolve("SKILL.md"), "# hi\n", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(confinedSkill.resolve("escape.txt"), outside);
            Files.createSymbolicLink(confinedSkill.resolve("self-loop"), confinedSkill);
            assertEquals(
                    "93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55",
                    SkillLockV2Hasher.computeFolderHash(confinedSkill, confinedRoot));
            assertNotEquals(
                    "93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55",
                    SkillLockV2Hasher.computeFolderHash(confinedSkill, temp));

            // Leading slashes, backslash paths, broken symlink, symlinked subdir, and .git symlink target
            assertEquals(
                    "93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55",
                    SkillLockV2Hasher.hashEntries(List.of(
                            new SkillLockV2Hasher.SkillFileEntry("///SKILL.md", "# hi\n".getBytes(StandardCharsets.UTF_8)))));
            Path subDir = Files.createDirectories(confinedRoot.resolve("shared-sub"));
            Files.writeString(subDir.resolve("extra.md"), "ok\n", StandardCharsets.UTF_8);
            Files.createSymbolicLink(confinedSkill.resolve("broken.md"), confinedRoot.resolve("does-not-exist"));
            Files.createSymbolicLink(confinedSkill.resolve("linked-sub"), subDir);
            Path linkedGit = Files.createDirectories(confinedRoot.resolve(".git"));
            Files.writeString(linkedGit.resolve("HEAD"), "ref\n", StandardCharsets.UTF_8);
            Files.createSymbolicLink(confinedSkill.resolve("git-link"), linkedGit);
            String withSubHash = SkillLockV2Hasher.computeFolderHash(confinedSkill, confinedRoot);
            assertNotEquals("93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55", withSubHash);
        } catch (UnsupportedOperationException ignored) {
            // Filesystems without symlink support skip the symlink confinement branch.
        }
    }
}
