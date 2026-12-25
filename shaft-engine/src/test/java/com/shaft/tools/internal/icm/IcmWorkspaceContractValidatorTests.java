package com.shaft.tools.internal.icm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IcmWorkspaceContractValidatorTests {
    private static final String VALID_STAGE_CONTEXT = """
            # Stage Context
            ## Inputs
            - Working: journey-plan.md
            - Reference: selectors.md
            ## Do NOT load
            - target/**
            ## Write Scope
            - stages/01_plan/out/
            ## Outputs
            - plan.json
            ## Check
            - check.md first line pass/fail
            """;

    @TempDir
    Path tempDir;

    @Test
    void validatesHealthyWorkspace() throws IOException {
        Files.writeString(tempDir.resolve("AGENTS.md"), "# Router\n- stages/01_plan\n", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("CLAUDE.md"), "@AGENTS.md\n", StandardCharsets.UTF_8);
        Path s1 = Files.createDirectories(tempDir.resolve("stages/01_plan"));
        Files.writeString(s1.resolve("CONTEXT.md"), VALID_STAGE_CONTEXT, StandardCharsets.UTF_8);
        Files.writeString(s1.resolve("check.md"), "\uFEFFpass\nall assertions green\n", StandardCharsets.UTF_8);

        IcmWorkspaceContractValidator.ValidationReport report =
                new IcmWorkspaceContractValidator().validateWorkspace(tempDir);
        assertTrue(report.valid());
        assertTrue(report.pointerValid());
        assertEquals(2, report.agentsLineCount());
        assertEquals(64, report.workspaceDigestSha256().length());
        assertEquals(1, report.stages().size());
        assertTrue(report.stages().getFirst().verdict().passed());
    }

    @Test
    void rejectsOversizedAgentsMdBadPointerAndDuplicateStagePrefix() throws IOException {
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 65; i++) {
            lines.append("line ").append(i).append('\n');
        }
        Files.writeString(tempDir.resolve("AGENTS.md"), lines.toString(), StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("CLAUDE.md"), "@AGENTS.md\nextra line\n", StandardCharsets.UTF_8);
        Path s1 = Files.createDirectories(tempDir.resolve("stages/01_plan"));
        Files.writeString(s1.resolve("CONTEXT.md"), VALID_STAGE_CONTEXT, StandardCharsets.UTF_8);
        Path s2 = Files.createDirectories(tempDir.resolve("stages/01_dup"));
        Files.writeString(s2.resolve("CONTEXT.md"), VALID_STAGE_CONTEXT, StandardCharsets.UTF_8);

        IcmWorkspaceContractValidator.ValidationReport report =
                new IcmWorkspaceContractValidator().validateWorkspace(tempDir);
        assertFalse(report.valid());
        assertFalse(report.pointerValid());
        assertTrue(report.violations().stream().anyMatch(v -> v.startsWith("AGENTS_MD_TOO_LONG")));
        assertTrue(report.violations().stream().anyMatch(v -> v.startsWith("POINTER_INVALID")));
        assertTrue(report.stages().get(1).violations().stream().anyMatch(v -> v.startsWith("STAGE_PREFIX_DUPLICATE")));
    }

    @Test
    void enforcesTokenCeilingHeadingContractsAndHaltsDownstream() throws IOException {
        Files.writeString(tempDir.resolve("AGENTS.md"), "# Router\n", StandardCharsets.UTF_8);
        Path s1 = Files.createDirectories(tempDir.resolve("stages/01_discover"));
        Files.writeString(s1.resolve("CONTEXT.md"), VALID_STAGE_CONTEXT, StandardCharsets.UTF_8);
        Files.writeString(s1.resolve("check.md"), "fail: missing journey artifact\n", StandardCharsets.UTF_8);

        Path s2 = Files.createDirectories(tempDir.resolve("stages/02_verify"));
        String bloated = VALID_STAGE_CONTEXT + "x".repeat(33_000);
        Files.writeString(s2.resolve("CONTEXT.md"), bloated, StandardCharsets.UTF_8);

        Path s3 = Files.createDirectories(tempDir.resolve("stages/03_prose"));
        Files.writeString(s3.resolve("CONTEXT.md"),
                "working reference inputs do not load write scope outputs check\n", StandardCharsets.UTF_8);

        IcmWorkspaceContractValidator.ValidationReport report =
                new IcmWorkspaceContractValidator().validateWorkspace(tempDir);
        assertFalse(report.valid());
        assertFalse(report.stages().get(0).verdict().passed());
        assertEquals("missing journey artifact", report.stages().get(0).verdict().reason());
        assertTrue(report.stages().get(1).haltedByUpstream());
        assertTrue(report.stages().get(1).violations().stream()
                .anyMatch(v -> v.startsWith("STAGE_TOKEN_BUDGET_EXCEEDED")));
        assertTrue(report.stages().get(2).violations().stream()
                .anyMatch(v -> v.startsWith("STAGE_MISSING_SECTION")));
    }

    @Test
    void blocksSymlinkEscapeDotDotAfterSymlinkAndCaseFoldCollision() throws IOException {
        Path outsideDir = Files.createTempDirectory("icm-outside-dir-");
        Path outside = outsideDir.resolve("secret.md");
        try {
            Files.writeString(outside, "secret", StandardCharsets.UTF_8);
            Path link = tempDir.resolve("escape.md");
            Files.createSymbolicLink(link, outside);
            assertThrows(SecurityException.class,
                    () -> IcmWorkspaceContractValidator.resolveContained(tempDir, link));

            Path dirLink = tempDir.resolve("linked_dir");
            Files.createSymbolicLink(dirLink, outsideDir);
            assertThrows(SecurityException.class,
                    () -> IcmWorkspaceContractValidator.resolveContained(tempDir, dirLink.resolve("secret.md")));

            Files.createDirectories(tempDir.resolve("sub"));
            assertThrows(SecurityException.class,
                    () -> IcmWorkspaceContractValidator.resolveContained(
                            tempDir, Path.of("sub/../linked_dir/../escape.md")));

            List<String> collisions = IcmWorkspaceContractValidator.detectCaseFoldCollisions(tempDir);
            assertTrue(collisions.stream().anyMatch(c -> c.startsWith("CWE-59 symlink")));
        } finally {
            Files.deleteIfExists(outside);
            Files.deleteIfExists(outsideDir);
        }

        Path s1 = Files.createDirectories(tempDir.resolve("stages/01_case"));
        Files.writeString(s1.resolve("CONTEXT.md"), VALID_STAGE_CONTEXT, StandardCharsets.UTF_8);
        Files.writeString(s1.resolve("context.md"), VALID_STAGE_CONTEXT, StandardCharsets.UTF_8);
        List<String> caseHits = IcmWorkspaceContractValidator.detectCaseFoldCollisions(tempDir);
        assertTrue(caseHits.stream().anyMatch(c -> c.startsWith("CASE_FOLD_COLLISION")));
    }

    @Test
    void rejectsInvalidUtf8OversizedFileSymlinkRootAndBadCheckVerdict() throws IOException {
        Path badUtf8 = tempDir.resolve("bad.md");
        Files.write(badUtf8, new byte[]{(byte) 0xFF, (byte) 0xFE});
        assertThrows(SecurityException.class, () -> IcmWorkspaceContractValidator.readRegularUtf8(tempDir, badUtf8));

        Path huge = tempDir.resolve("huge.md");
        Files.write(huge, new byte[IcmWorkspaceContractValidator.MAX_FILE_BYTES + 1]);
        assertThrows(SecurityException.class, () -> IcmWorkspaceContractValidator.readRegularUtf8(tempDir, huge));

        Path realDir = Files.createDirectories(tempDir.resolve("real"));
        Path rootLink = tempDir.resolve("root_link");
        Files.createSymbolicLink(rootLink, realDir);
        assertFalse(new IcmWorkspaceContractValidator().validateWorkspace(rootLink).valid());
        assertTrue(IcmWorkspaceContractValidator.detectCaseFoldCollisions(rootLink).stream()
                .anyMatch(c -> c.startsWith("CWE-59 symlink")));

        assertFalse(IcmWorkspaceContractValidator.parseCheckVerdict(null).passed());
        assertFalse(IcmWorkspaceContractValidator.parseCheckVerdict("maybe").passed());
    }

    @Test
    void workspaceValidationReportsSymlinkContextWithoutThrowing() throws IOException {
        Path outside = Files.createTempFile("icm-outside-ctx-", ".md");
        try {
            Files.writeString(outside, VALID_STAGE_CONTEXT, StandardCharsets.UTF_8);
            Files.writeString(tempDir.resolve("AGENTS.md"), "# Router\n", StandardCharsets.UTF_8);
            Path s1 = Files.createDirectories(tempDir.resolve("stages/01_plan"));
            Files.createSymbolicLink(s1.resolve("CONTEXT.md"), outside);

            IcmWorkspaceContractValidator.ValidationReport report =
                    new IcmWorkspaceContractValidator().validateWorkspace(tempDir);
            assertFalse(report.valid());
            assertTrue(report.violations().stream().anyMatch(v -> v.startsWith("CWE-59 symlink")));
            assertTrue(report.stages().getFirst().violations().stream()
                    .anyMatch(v -> v.startsWith("CWE-59 symlink")));
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void validatesThreeUniverseImpactCard() {
        String card = """
                # System Map Impact Card
                - LIVE: LoginPage.java
                - LEFTOVER: LegacyLoginPage.java
                - GHOST: RemovedOAuthFlow.md
                ## Hits
                - LoginPage.submit()
                ## Does not hit
                - CheckoutPage
                ## looks-like-but-is-not
                - AdminLoginPage
                """;
        assertTrue(IcmWorkspaceContractValidator.validateImpactCard(card).isEmpty());
        assertFalse(IcmWorkspaceContractValidator.validateImpactCard(null).isEmpty());
        assertFalse(IcmWorkspaceContractValidator.validateImpactCard("   ").isEmpty());
        List<String> missing = IcmWorkspaceContractValidator.validateImpactCard("Hits: LoginPage\nLIVE");
        assertTrue(missing.stream().anyMatch(e -> e.contains("GHOST")));
        assertTrue(missing.stream().anyMatch(e -> e.contains("looks-like-but-is-not")));
    }
}
