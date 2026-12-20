package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopVisualOcrMcpServiceTest {

    private static McpProcessRunner stubRunner(int exitCode, String stdout) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path workingDirectory, Map<String, String> environment, Duration timeout) {
                return new ProcessResult(exitCode, stdout, "", false);
            }

            @Override
            public Process start(List<String> command, Path workingDirectory, Map<String, String> environment) {
                throw new IllegalStateException("spawn skipped");
            }
        };
    }

    @Test
    void focusWindowValidatesRegexAndPidAndStoresTargetInHeadlessMode(@TempDir Path tempDir) {
        DesktopMcpService service = new DesktopMcpService(McpWorkspacePolicy.of(tempDir), stubRunner(0, ""));

        assertThrows(IllegalArgumentException.class,
                () -> service.focusWindow(null, "[unclosed", null, "desk-focus-1"));
        assertThrows(IllegalArgumentException.class,
                () -> service.focusWindow(null, "a".repeat(257), null, "desk-focus-1"));
        assertThrows(IllegalArgumentException.class,
                () -> service.focusWindow("calc", null, 0, "desk-focus-1"));
        assertThrows(IllegalArgumentException.class,
                () -> service.focusWindow("calc", null, -5, "desk-focus-1"));

        Map<String, Object> result = service.focusWindow("Calculator", "^Calc.*$", 4242, "desk-focus-1");
        assertEquals("desk-focus-1", result.get("sessionId"));
        assertEquals("Calculator", result.get("target"));
        assertEquals(4242, result.get("pid"));
        assertEquals(false, result.get("focused"));
        assertNull(result.get("windowRegion"));
        Double scaleFactor = (Double) result.get("scaleFactor");
        assertNotNull(scaleFactor);
        assertTrue(scaleFactor > 0.0);
        McpSessionContext deskSession = McpSessionRegistry.existingSession("desk-focus-1");
        assertNotNull(deskSession);
        assertEquals("Calculator", deskSession.activeDesktopWindow());

        Map<String, Object> pidOnly = service.focusWindow(null, null, 777, "desk-focus-1");
        assertEquals(false, pidOnly.get("focused"));
        assertEquals("", pidOnly.get("target"));
        assertEquals(777, pidOnly.get("pid"));
        assertTrue(String.valueOf(pidOnly.get("diagnostic")).contains("Direct PID-only focus is not supported"));
        McpSessionRegistry.closeSession("desk-focus-1");
    }

    @Test
    void visualActionValidatesInputsAndProtectsSecureTextAndBase64Bounds(@TempDir Path tempDir) throws Exception {
        Path tpl = tempDir.resolve("btn.png");
        Files.write(tpl, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        Path dropTarget = tempDir.resolve("drop.png");
        Files.write(dropTarget, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        DesktopMcpService service = new DesktopMcpService(McpWorkspacePolicy.of(tempDir), stubRunner(0, ""));

        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("unknown", tpl.toString(), null, null, null, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", null, null, null, null, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", tpl.toString(), null, null, 0.0, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", tpl.toString(), null, null, 1.01, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", tpl.toString(), null, null, Double.NaN, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", tpl.toString(), null, null, 0.8, -1, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", tpl.toString(), null, null, 0.8, null, "1,2,3", null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", tpl.toString(), null, null, 0.8, null, "1,2,0,4", null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("drag_and_drop", tpl.toString(), null, null, 0.8, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("type", tpl.toString(), null, null, 0.8, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("type_secure", tpl.toString(), null, null, 0.8, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", "../../etc/passwd", null, null, 0.8, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", null, "not!valid!base64", null, 0.8, null, null, null, null, null, null));
        String oversized = "A".repeat((10 * 1024 * 1024 / 3) * 4 + 16);
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", null, oversized, null, 0.8, null, null, null, null, null, null));

        String secret = "Sup3rS3cret!Value";
        Map<String, Object> secureRes = service.visualAction(
                "type_secure", tpl.toString(), null, null, 0.9, 0, "10,20,100,40", null, secret, null, "desk-vis-1");
        assertEquals(false, secureRes.get("successful"));
        assertEquals("type_secure", secureRes.get("action"));
        assertEquals(true, secureRes.get("secure"));
        assertEquals(true, secureRes.get("redacted"));
        assertFalse(secureRes.toString().contains(secret));
        assertTrue(secureRes.get("candidateScales") instanceof List<?> scales && !scales.isEmpty());
        assertEquals(Map.of("x", 10, "y", 20, "width", 100, "height", 40), secureRes.get("region"));

        String validBase64 = Base64.getEncoder().encodeToString("png-bytes".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> b64Res = service.visualAction(
                "drag_and_drop", null, validBase64, null, 0.85, null, null, null, null, dropTarget.toString(), "desk-vis-1");
        assertEquals(false, b64Res.get("successful"));
        assertEquals("drag_and_drop", b64Res.get("action"));

        for (String act : List.of("click", "double_click", "right_click", "hover", "type", "type_append", "wait_vanish", "find_all")) {
            Map<String, Object> res = service.visualAction(
                    act, tpl.toString(), null, "OK", 0.75, null, null, "hello", null, null, "desk-vis-1");
            assertEquals(act, res.get("action"));
            assertEquals(false, res.get("successful"));
        }

        // Backward-compatible desktop_visual_click alias remains intact.
        Map<String, Object> legacy = service.visualClick(tpl.toString());
        assertEquals(false, legacy.get("clicked"));
        assertEquals(tpl.toString(), legacy.get("templatePath"));

        McpSessionRegistry.closeSession("desk-vis-1");
    }

    @Test
    void ocrReadPrefersInProcessShaftOcrAndFallsBackToTesseractCli(@TempDir Path tempDir) throws Exception {
        Path img = tempDir.resolve("screen.png");
        Files.write(img, new byte[]{1, 2, 3});

        DesktopMcpService inProcessOk = new DesktopMcpService(
                McpWorkspacePolicy.of(tempDir),
                stubRunner(1, ""),
                (bytes, lang) -> new DesktopMcpService.OcrRecognitionResult("Hello OCR", 0.94, 2));
        Map<String, Object> okRes = inProcessOk.ocrRead(img.toString(), "eng");
        assertEquals(true, okRes.get("successful"));
        assertEquals("shaft-ocr", okRes.get("engine"));
        assertEquals("Hello OCR", okRes.get("text"));
        assertEquals(0.94, okRes.get("confidence"));
        assertEquals(2, okRes.get("blockCount"));

        DesktopMcpService fallbackCli = new DesktopMcpService(
                McpWorkspacePolicy.of(tempDir),
                stubRunner(0, "CLI Fallback Text"),
                (bytes, lang) -> {
                    throw new IllegalStateException("no tessdata");
                });
        Map<String, Object> cliRes = fallbackCli.ocrRead(img.toString(), "ara");
        assertEquals(true, cliRes.get("successful"));
        assertEquals("tesseract-cli", cliRes.get("engine"));
        assertEquals("ara", cliRes.get("language"));
        assertEquals("CLI Fallback Text", cliRes.get("text"));

        DesktopMcpService bothFail = new DesktopMcpService(
                McpWorkspacePolicy.of(tempDir),
                stubRunner(127, ""),
                (bytes, lang) -> null);
        Map<String, Object> failRes = bothFail.ocrRead(img.toString(), null);
        assertEquals(false, failRes.get("successful"));
        assertEquals("unavailable", failRes.get("engine"));
    }
}
