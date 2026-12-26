package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class McpVfsAndLivingWikiAuditorTest {

    private final McpVfsAndLivingWikiAuditor auditor = new McpVfsAndLivingWikiAuditor();

    @Test
    void acceptsValidSkillManifestAndReadOnlyTool() {
        byte[] payload = "# Skill: login-flow\n".getBytes(StandardCharsets.UTF_8);
        String digest = McpVfsAndLivingWikiAuditor.sha256Prefixed(payload);
        var skill = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "login-flow",
                "mcp://skills/login-flow",
                "skills/login-flow/SKILL.md",
                digest,
                payload.length,
                payload,
                false
        );
        var skillCopy = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "login-flow", "mcp://skills/login-flow", "skills/login-flow/SKILL.md", digest, payload.length, payload, false);
        assertEquals(skill, skillCopy);
        assertEquals(skill.hashCode(), skillCopy.hashCode());
        assertTrue(skill.toString().contains("payloadBytes=" + payload.length));

        var tool = new McpVfsAndLivingWikiAuditor.ToolMountDescriptor(
                "shaft-mcp", "browser.snapshot", "servers/shaft-mcp/tools/browser.snapshot", true, false, false);
        var leasedMutating = new McpVfsAndLivingWikiAuditor.ToolMountDescriptor(
                "shaft-mcp", "browser.click", "servers/shaft-mcp/tools/browser.click", true, true, true);
        var rwMutating = new McpVfsAndLivingWikiAuditor.ToolMountDescriptor(
                "shaft-mcp", "file.write", "servers/shaft-mcp/tools/file.write", false, true, false);
        var escapedReserved = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "esc", "mcp://skills/~server-foo", "skills/~opaque-~valueserver-foo/SKILL.md", digest, payload.length, payload, false);
        var escapedTilde = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "tilde", "mcp://skills/~", "skills/~value/SKILL.md", digest, payload.length, payload, false);

        var report = auditor.audit(List.of(skill, escapedReserved, escapedTilde), List.of(tool, leasedMutating, rwMutating));
        assertTrue(report.passed(), () -> "Expected clean audit but got: " + report.findings());
        assertEquals(6, report.projectedPathToUri().size());
    }

    @Test
    void rejectsDigestMismatchSizeMismatchActivationAndUnleasedMutation() {
        byte[] payload = "body".getBytes(StandardCharsets.UTF_8);
        var badSkill = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "bad-skill", "mcp://skills/bad", "skills/bad/SKILL.md",
                McpVfsAndLivingWikiAuditor.sha256Prefixed("other".getBytes(StandardCharsets.UTF_8)), 999, payload, true);
        var badScheme = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "bad-scheme", "mcp://skills/scheme", "skills/scheme/SKILL.md", "md5:abcd", payload.length, payload, false);
        var badHex = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "bad-hex", "mcp://skills/hex", "skills/hex/SKILL.md", "sha256:ZZZZ", payload.length, payload, false);
        var mutatingTool = new McpVfsAndLivingWikiAuditor.ToolMountDescriptor(
                "github", "delete_repo", "servers/github/tools/delete_repo", true, true, false);

        var report = auditor.audit(List.of(badSkill, badScheme, badHex), List.of(mutatingTool));
        assertFalse(report.passed());
        List<String> codes = report.findings().stream().map(McpVfsAndLivingWikiAuditor.AuditFinding::code).toList();
        assertTrue(codes.contains("MANIFEST_DIGEST_MISMATCH"));
        assertTrue(codes.contains("MANIFEST_DIGEST_SCHEME_INVALID"));
        assertTrue(codes.contains("MANIFEST_DIGEST_FORMAT_INVALID"));
        assertTrue(codes.contains("MANIFEST_BYTE_SIZE_MISMATCH"));
        assertTrue(codes.contains("RESOURCES_READ_ACTIVATION_FORBIDDEN"));
        assertTrue(codes.contains("READONLY_MOUNT_MUTATION_UNLEASED"));
        assertThrows(IllegalArgumentException.class, () -> auditor.audit(java.util.Arrays.asList((McpVfsAndLivingWikiAuditor.SkillManifestEntry) null), List.of()));
    }

    @Test
    void detectsBijectivePathCollisionAndReservedEscapeEncoding() {
        byte[] p = "ok".getBytes(StandardCharsets.UTF_8);
        String d = McpVfsAndLivingWikiAuditor.sha256Prefixed(p);
        var s1 = new McpVfsAndLivingWikiAuditor.SkillManifestEntry("s1", "mcp://a", "same/path", d, p.length, p, false);
        var s2 = new McpVfsAndLivingWikiAuditor.SkillManifestEntry("s2", "mcp://b", "same/path", d, p.length, p, false);
        var s3 = new McpVfsAndLivingWikiAuditor.SkillManifestEntry("s3", "mcp://a", "other/path", d, p.length, p, false);
        var unsafe = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "s4", "mcp://u?ref=https://x", "../~empty/~server-spoof/~opaque-~valuefoo/a~suffix-slashb/~value2/a\\b:c\u202E",
                d, p.length, p, false);
        var absAndDot = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "s5", "mcp://abs", "/skills/./con/x./", d, p.length, p, false);
        var doubleEmpty = new McpVfsAndLivingWikiAuditor.SkillManifestEntry(
                "s6", "mcp://trail/", "skills/~empty/~empty/doc.md", d, p.length, p, false);

        var report = auditor.audit(List.of(s1, s2, s3, unsafe, absAndDot, doubleEmpty), List.of());
        assertFalse(report.passed());
        List<String> codes = report.findings().stream().map(McpVfsAndLivingWikiAuditor.AuditFinding::code).toList();
        assertTrue(codes.contains("BIJECTIVE_PATH_COLLISION"));
        assertTrue(codes.contains("BIJECTIVE_URI_DUPLICATE"));
        assertTrue(codes.contains("PROJECTED_PATH_UNSAFE_CHAR"));
        assertTrue(codes.contains("PROJECTED_PATH_TRAVERSAL"));
        assertEquals(6, codes.stream().filter("RESERVED_TAG_COLLISION"::equals).count());

        assertEquals("~empty", McpVfsAndLivingWikiAuditor.encodeBijectiveSegment(""));
        assertEquals("~value", McpVfsAndLivingWikiAuditor.encodeBijectiveSegment("~"));
        assertEquals("~opaque-dot", McpVfsAndLivingWikiAuditor.encodeBijectiveSegment("."));
        assertEquals("~opaque-dotdot", McpVfsAndLivingWikiAuditor.encodeBijectiveSegment(".."));
        assertEquals("~opaque-~valueserver-foo", McpVfsAndLivingWikiAuditor.encodeBijectiveSegment("~server-foo"));
        assertEquals("a~suffix-slashb~suffix-backslashc~suffix-colon",
                McpVfsAndLivingWikiAuditor.encodeBijectiveSegment("a/b\\c:"));
        assertEquals("a~suffix-u000ab", McpVfsAndLivingWikiAuditor.encodeBijectiveSegment("a\nb"));
    }

    @Test
    void compilesFourPillarWikiAndPreservesMtimeOnIdenticalBytes(@TempDir Path tmp, @TempDir Path outside) throws Exception {
        var checkout = new McpVfsAndLivingWikiAuditor.WikiEntry(
                McpVfsAndLivingWikiAuditor.WikiPillar.BUSINESS_DOMAIN,
                "checkout-journey", "Checkout [Journey]\\", "Covers guest checkout and coupon validation.",
                "src/test/`CheckoutTest.java`", List.of("POST /api/cart/checkout", " POST /api/cart/checkout ", "CouponService.apply"),
                List.of("RefundController.issue"));
        var adr = new McpVfsAndLivingWikiAuditor.WikiEntry(
                McpVfsAndLivingWikiAuditor.WikiPillar.DECISIONS,
                "adr-001-readonly-vfs", "ADR-001 Read-Only VFS", "All resources/read calls stay side-effect free.",
                "docs/adr-001.md", List.of(), List.of());
        var entries = List.of(checkout, adr);

        var first = auditor.compileLivingWiki(tmp, entries);
        assertEquals(3, first.writtenFiles().size());
        assertEquals("01_business-domain", McpVfsAndLivingWikiAuditor.WikiPillar.BUSINESS_DOMAIN.folder());
        assertEquals("Business Domain", McpVfsAndLivingWikiAuditor.WikiPillar.BUSINESS_DOMAIN.label());
        assertTrue(Files.exists(tmp.resolve("01_business-domain/checkout-journey.md")));
        assertTrue(Files.exists(tmp.resolve("04_decisions/adr-001-readonly-vfs.md")));
        assertTrue(Files.readString(tmp.resolve("01_business-domain/checkout-journey.md"), StandardCharsets.UTF_8)
                .contains("`` src/test/`CheckoutTest.java` ``"));
        String index = Files.readString(first.indexPath(), StandardCharsets.UTF_8);
        assertTrue(index.contains("Hits: 2 | Does not hit: 1"));
        assertTrue(index.contains("Checkout \\[Journey\\]\\\\"));

        Path card = tmp.resolve("01_business-domain/checkout-journey.md");
        FileTime fixedTime = FileTime.from(Instant.parse("2026-01-01T00:00:00Z"));
        Files.setLastModifiedTime(card, fixedTime);

        var second = auditor.compileLivingWiki(tmp, entries);
        assertTrue(second.writtenFiles().isEmpty());
        assertEquals(3, second.unchangedFiles().size());
        assertEquals(fixedTime, Files.getLastModifiedTime(card));

        var updated = new McpVfsAndLivingWikiAuditor.WikiEntry(
                checkout.pillar(), checkout.slug(), "Checkout Journey v2", checkout.summary(),
                checkout.sourceRef(), checkout.hits(), checkout.doesNotHit());
        assertEquals(2, auditor.compileLivingWiki(tmp, List.of(updated, adr)).writtenFiles().size());

        assertThrows(IllegalArgumentException.class, () -> auditor.compileLivingWiki(tmp, List.of(checkout, checkout)));
        assertThrows(IllegalArgumentException.class, () -> new McpVfsAndLivingWikiAuditor.WikiEntry(
                McpVfsAndLivingWikiAuditor.WikiPillar.TECHNICAL, "nul.md", "Bad", "Reserved", "ref", List.of(), List.of()));

        Path outsideFile = Files.writeString(outside.resolve("target.md"), "ext");
        Path symlinkCard = tmp.resolve("03_technical/evil.md");
        try {
            Files.createSymbolicLink(symlinkCard, outsideFile);
            var evil = new McpVfsAndLivingWikiAuditor.WikiEntry(
                    McpVfsAndLivingWikiAuditor.WikiPillar.TECHNICAL, "evil", "Evil", "No symlink overwrite.", "docs/evil.md", List.of(), List.of());
            assertThrows(IOException.class, () -> auditor.compileLivingWiki(tmp, List.of(evil)));
        } catch (UnsupportedOperationException | FileSystemException ignored) {
            // Symlinks optional on restricted filesystems
        }
        Path symRoot = tmp.resolve("sym-wiki");
        Path realPillarTarget = Files.createDirectories(outside.resolve("pillar"));
        try {
            Files.createDirectories(symRoot);
            Files.createSymbolicLink(symRoot.resolve("03_technical"), realPillarTarget);
            assertThrows(IOException.class, () -> auditor.compileLivingWiki(symRoot, List.of()));
        } catch (UnsupportedOperationException | FileSystemException ignored) {
            // Symlinks optional on restricted filesystems
        }
    }
}
