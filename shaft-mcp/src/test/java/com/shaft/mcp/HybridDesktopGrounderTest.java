package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HybridDesktopGrounderTest {

    @Test
    void computeIoUHandlesExactOverlapDisjointNullAndDegenerateBoxes() {
        var a = new HybridDesktopGrounder.BoundingBox(0, 0, 11, 10);
        var exactTenPercent = new HybridDesktopGrounder.BoundingBox(9, 0, 11, 10);
        var aboveTenPercent = new HybridDesktopGrounder.BoundingBox(8, 0, 11, 10);
        var disjoint = new HybridDesktopGrounder.BoundingBox(50, 50, 10, 10);
        var touching = new HybridDesktopGrounder.BoundingBox(11, 0, 10, 10);
        var zeroWidth = new HybridDesktopGrounder.BoundingBox(0, 0, 0, 10);
        var negativeHeight = new HybridDesktopGrounder.BoundingBox(0, 0, 10, -5);

        assertEquals(1.0, HybridDesktopGrounder.computeIoU(a, a), 1e-9);
        assertEquals(0.10, HybridDesktopGrounder.computeIoU(a, exactTenPercent), 1e-9);
        assertTrue(HybridDesktopGrounder.computeIoU(a, aboveTenPercent) > 0.10);
        assertEquals(0.0, HybridDesktopGrounder.computeIoU(a, disjoint), 1e-9);
        assertEquals(0.0, HybridDesktopGrounder.computeIoU(a, touching), 1e-9);
        assertEquals(0.0, HybridDesktopGrounder.computeIoU(null, a), 1e-9);
        assertEquals(0.0, HybridDesktopGrounder.computeIoU(a, null), 1e-9);
        assertEquals(0.0, HybridDesktopGrounder.computeIoU(zeroWidth, a), 1e-9);
        assertEquals(0.0, HybridDesktopGrounder.computeIoU(a, negativeHeight), 1e-9);
        assertTrue(a.isValid());
        assertFalse(zeroWidth.isValid());
        assertFalse(negativeHeight.isValid());
        assertEquals(5, a.centerX());
        assertEquals(5, a.centerY());
    }

    @Test
    void deduplicateByIoUKeepsAtOrBelowTenPercentAndDropsAboveTenPercent() {
        var a11y = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_A11Y, "@e1 Submit", "button",
                new HybridDesktopGrounder.BoundingBox(0, 0, 11, 10), 1.0, false);
        var visualExact = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_VISUAL, "OCR-Exact", "text",
                new HybridDesktopGrounder.BoundingBox(9, 0, 11, 10), 0.9, false);
        var visualOverlap = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_VISUAL, "OCR-Overlap", "text",
                new HybridDesktopGrounder.BoundingBox(8, 0, 11, 10), 0.95, false);
        var visualFar = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_VISUAL, "OCR-Far", "text",
                new HybridDesktopGrounder.BoundingBox(100, 100, 20, 20), 0.85, false);

        List<HybridDesktopGrounder.GroundedTarget> kept = HybridDesktopGrounder.deduplicateByIoU(
                List.of(a11y), List.of(visualExact, visualOverlap, visualFar),
                HybridDesktopGrounder.DEFAULT_IOU_THRESHOLD);

        assertEquals(List.of("@e1 Submit", "OCR-Exact", "OCR-Far"),
                kept.stream().map(HybridDesktopGrounder.GroundedTarget::label).toList());
        assertThrows(IllegalArgumentException.class,
                () -> HybridDesktopGrounder.deduplicateByIoU(List.of(), List.of(), 1.5));
        assertThrows(IllegalArgumentException.class,
                () -> HybridDesktopGrounder.deduplicateByIoU(List.of(), List.of(), -0.01));
    }

    @Test
    void redactIfSensitiveMasksPasswordAndSecretTargetsOnly() {
        var box = new HybridDesktopGrounder.BoundingBox(10, 10, 100, 30);
        var password = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_A11Y, "s3cr3t!", "password_field", box, 1.0, false);
        var apiKeyLabel = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_VISUAL, "api_key=abc123", "textbox", box, 0.8, false);
        var normal = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_A11Y, "Save", "button", box, 1.0, false);

        var redactedPw = HybridDesktopGrounder.redactIfSensitive(password);
        var redactedKey = HybridDesktopGrounder.redactIfSensitive(apiKeyLabel);
        var unchanged = HybridDesktopGrounder.redactIfSensitive(normal);

        assertTrue(redactedPw.sensitiveRedacted());
        assertEquals(HybridDesktopGrounder.REDACTED_LABEL, redactedPw.label());
        assertTrue(redactedKey.sensitiveRedacted());
        assertEquals(HybridDesktopGrounder.REDACTED_LABEL, redactedKey.label());
        assertFalse(unchanged.sensitiveRedacted());
        assertEquals("Save", unchanged.label());

        for (String keyword : List.of(
                "api-key", "access-key", "accesskey", "authorization",
                "cookie", "set-cookie", "credit card", "card number")) {
            var labelTarget = new HybridDesktopGrounder.GroundedTarget(
                    HybridDesktopGrounder.TIER_A11Y, "user " + keyword + " value", "textbox", box, 1.0, false);
            var roleTarget = new HybridDesktopGrounder.GroundedTarget(
                    HybridDesktopGrounder.TIER_A11Y, "sensitive-value", keyword, box, 1.0, false);
            assertTrue(HybridDesktopGrounder.redactIfSensitive(labelTarget).sensitiveRedacted(),
                    "Expected label redaction for keyword: " + keyword);
            assertTrue(HybridDesktopGrounder.redactIfSensitive(roleTarget).sensitiveRedacted(),
                    "Expected role redaction for keyword: " + keyword);
        }
    }

    @Test
    void desktopMcpServiceInspectTreeRedactsSensitiveIdEvenWhenLabelIsBenign(@TempDir Path tempDir) {
        McpProcessRunner runner = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory, Map<String, String> environment, Duration timeout) {
                if (!command.isEmpty() && "wmctrl".equals(command.getFirst())) {
                    return new ProcessResult(0, "0x001 0 host api-key=secret123\n0x002 0 host Normal Window\n", "", false);
                }
                return new ProcessResult(0, "Input, cookie-jar, Safe, safe-btn\n", "", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new IllegalStateException("spawn unused");
            }
        };
        DesktopMcpService service = new DesktopMcpService(McpWorkspacePolicy.of(tempDir), runner);
        String prevOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Linux");
            Map<String, Object> tree = service.inspectTree(null, "redact-sess");
            String snapshot = String.valueOf(tree.get("snapshot"));
            assertTrue(snapshot.contains(HybridDesktopGrounder.REDACTED_LABEL));
            assertFalse(snapshot.contains("secret123"));
            assertTrue(snapshot.contains("Normal Window"));
            assertEquals(HybridDesktopGrounder.REDACTED_LABEL,
                    McpSessionRegistry.existingSession("redact-sess").elementRef("@e1").value());
            assertEquals(HybridDesktopGrounder.REDACTED_LABEL,
                    McpSessionRegistry.existingSession("redact-sess").elementRef("@e1").name());
        } finally {
            System.setProperty("os.name", prevOs);
            McpSessionRegistry.closeSession("redact-sess");
        }
    }

    @Test
    void groundOrdersTiersAndUsesSomFallbackWhenEmptyOrSupplementary() {
        var a11y = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_A11Y, "Password", "password",
                new HybridDesktopGrounder.BoundingBox(0, 0, 50, 20), 1.0, false);
        var visualDup = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_VISUAL, "Pass", "text",
                new HybridDesktopGrounder.BoundingBox(0, 0, 50, 20), 0.9, false);
        var visualUnique = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_VISUAL, "Continue", "text",
                new HybridDesktopGrounder.BoundingBox(120, 0, 60, 20), 0.88, false);
        var somOverlap = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_SOM_FALLBACK, "SOM-Dup", "region",
                new HybridDesktopGrounder.BoundingBox(120, 0, 60, 20), 0.5, false);
        var somExtra = new HybridDesktopGrounder.GroundedTarget(
                HybridDesktopGrounder.TIER_SOM_FALLBACK, "SOM-Extra", "region",
                new HybridDesktopGrounder.BoundingBox(300, 300, 40, 40), 0.5, false);

        List<HybridDesktopGrounder.GroundedTarget> grounded = HybridDesktopGrounder.ground(
                List.of(a11y), List.of(visualDup, visualUnique), List.of(somOverlap, somExtra));

        assertEquals(List.of(HybridDesktopGrounder.REDACTED_LABEL, "Continue", "SOM-Extra"),
                grounded.stream().map(HybridDesktopGrounder.GroundedTarget::label).toList());
        assertEquals(List.of(
                        HybridDesktopGrounder.TIER_A11Y,
                        HybridDesktopGrounder.TIER_VISUAL,
                        HybridDesktopGrounder.TIER_SOM_FALLBACK),
                grounded.stream().map(HybridDesktopGrounder.GroundedTarget::tier).toList());

        List<HybridDesktopGrounder.GroundedTarget> fallbackOnly =
                HybridDesktopGrounder.ground(List.of(), List.of(), List.of(somOverlap, somExtra));
        assertEquals(List.of("SOM-Dup", "SOM-Extra"),
                fallbackOnly.stream().map(HybridDesktopGrounder.GroundedTarget::label).toList());
    }

    @Test
    void desktopMcpServiceSourceContainsNoLegacyFakeSuccessOrWindowsTypingStub() throws Exception {
        Path sourcePath = Path.of("src/main/java/com/shaft/mcp/DesktopMcpService.java");
        if (!Files.isRegularFile(sourcePath)) {
            sourcePath = Path.of("shaft-mcp/src/main/java/com/shaft/mcp/DesktopMcpService.java");
        }
        String src = Files.readString(sourcePath, StandardCharsets.UTF_8);
        assertFalse(src.contains("Map.of(\"clicked\", true, \"mode\", \"a11y-ref\""),
                "DesktopMcpService must never fake clicked=true for a11y-ref");
        assertFalse(src.contains("Focus target via WinAppDriver or UIA before typing on Windows."),
                "DesktopMcpService must not keep the Windows typing stub");
    }
}
