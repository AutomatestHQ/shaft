package com.shaft.mcp;

import com.shaft.gui.driver.OcrProcessingFacade;
import com.shaft.gui.element.SikuliActions;
import com.shaft.gui.ocr.OcrBlockLevel;
import com.shaft.gui.ocr.OcrOptions;
import com.shaft.gui.ocr.OcrRectangle;
import com.shaft.gui.ocr.OcrResult;
import com.shaft.gui.ocr.OcrTarget;
import com.shaft.gui.ocr.OcrTextBlock;
import com.shaft.sikulix.DisplayScaleNormalizer;
import com.shaft.sikulix.SikuliDriver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.sikuli.basics.Debug;
import org.sikuli.basics.Settings;
import org.sikuli.script.App;
import org.sikuli.script.FindFailed;
import org.sikuli.script.Key;
import org.sikuli.script.KeyModifier;
import org.sikuli.script.Match;
import org.sikuli.script.Pattern;
import org.sikuli.script.Region;
import org.sikuli.script.Screen;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DesktopVisualOcrMcpServiceTest {

    private static void writeTinyPng(Path path) throws IOException {
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", path.toFile());
    }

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

    @Test
    void defaultConstructorAndValidationEdgeCases(@TempDir Path tempDir) throws Exception {
        assertNotNull(new DesktopMcpService());
        Path tpl = tempDir.resolve("tpl.png");
        Files.write(tpl, new byte[]{1, 2, 3, 4});
        DesktopMcpService service = new DesktopMcpService(McpWorkspacePolicy.of(tempDir), stubRunner(127, ""));

        try {
            Map<String, Object> emptyFocus = service.focusWindow(null, null, null, "desk-edge-1");
            assertEquals(false, emptyFocus.get("focused"));
            assertTrue(String.valueOf(emptyFocus.get("diagnostic")).contains("Supply applicationName"));

            Map<String, Object> regexFocus = service.focusWindow(null, "^Calc$", null, "desk-edge-1");
            assertEquals("^Calc$", regexFocus.get("target"));
            assertEquals(false, regexFocus.get("focused"));
        } finally {
            McpSessionRegistry.closeSession("desk-edge-1");
        }

        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("   ", tpl.toString(), null, null, null, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopMcpService.decodeBoundedTemplateBase64(""));
        assertThrows(IllegalArgumentException.class,
                () -> service.visualAction("click", tpl.toString(), null, null, 0.8, null, "a,b,c,d", null, null, null, null));

        Map<String, Object> noImgOcr = service.ocrRead(null, "eng");
        assertEquals(false, noImgOcr.get("successful"));

        Path nonEmptyDir = Files.createDirectory(tempDir.resolve("non-empty"));
        Files.writeString(nonEmptyDir.resolve("child.txt"), "keep", StandardCharsets.UTF_8);
        DesktopMcpService.deleteQuietly(nonEmptyDir);
        assertTrue(Files.exists(nonEmptyDir));
        DesktopMcpService.deleteQuietly(null);
    }

    @Test
    void executeNativeFocusCoversAppSikuliDriverAndErrorBranch() {
        DisplayScaleNormalizer.MonitorScale monitor =
                new DisplayScaleNormalizer.MonitorScale(0, 0, 0, 1920, 1080, 2.0, 2.0);
        Region focused = mock(Region.class);
        when(focused.getX()).thenReturn(10);
        when(focused.getY()).thenReturn(20);
        when(focused.getW()).thenReturn(200);
        when(focused.getH()).thenReturn(100);
        List<String> launched = new ArrayList<>();
        List<String> focusedTitles = new ArrayList<>();

        McpSessionRegistry.runInScope("desk-native-focus", false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            try {
                DesktopMcpService.NativeFocusOps appOps = new DesktopMcpService.NativeFocusOps(
                        launched::add, focusedTitles::add, () -> focused);
                Map<String, Object> byApp = DesktopMcpService.executeNativeFocus(
                        session, "Calculator", "Calculator", monitor, new LinkedHashMap<>(), appOps);
                assertEquals(true, byApp.get("focused"));
                assertEquals(Map.of("x", 5, "y", 10, "width", 100, "height", 50), byApp.get("windowRegion"));
                assertEquals("5,10,100,50", session.focusedRegion());
                assertEquals("", byApp.get("diagnostic"));
                assertEquals(List.of("Calculator"), launched);

                DesktopMcpService.NativeFocusOps titleOps = new DesktopMcpService.NativeFocusOps(
                        launched::add, focusedTitles::add, () -> null);
                Map<String, Object> byTitle = DesktopMcpService.executeNativeFocus(
                        session, "  ", "^Calc$", monitor, new LinkedHashMap<>(), titleOps);
                assertEquals(true, byTitle.get("focused"));
                assertNull(byTitle.get("windowRegion"));
                assertNull(session.focusedRegion());
                assertEquals(List.of("^Calc$"), focusedTitles);

                DesktopMcpService.NativeFocusOps failingOps = new DesktopMcpService.NativeFocusOps(
                        launched::add, focusedTitles::add, () -> { throw new IllegalStateException("native err"); });
                Map<String, Object> failed = DesktopMcpService.executeNativeFocus(
                        session, "Calculator", "Calculator", monitor, new LinkedHashMap<>(), failingOps);
                assertEquals(false, failed.get("focused"));
                assertEquals("native err", failed.get("diagnostic"));
            } finally {
                McpSessionRegistry.closeSession("desk-native-focus");
            }
            return null;
        });
    }

    @Test
    void monitorRegionAndHelperMethodsCoverAllBranches() {
        DisplayScaleNormalizer.MonitorScale m0 =
                new DisplayScaleNormalizer.MonitorScale(0, 0, 0, 1920, 1080, 2.0, 2.0);
        DisplayScaleNormalizer.MonitorScale m1 =
                new DisplayScaleNormalizer.MonitorScale(1, 1920, 0, 1920, 1080, 1.0, 1.0);

        assertNull(DesktopMcpService.selectMonitor(List.of(), null));
        assertSame(m0, DesktopMcpService.selectMonitor(List.of(m0, m1), null));
        assertSame(m1, DesktopMcpService.selectMonitor(List.of(m0, m1), 1));
        assertThrows(IllegalArgumentException.class,
                () -> DesktopMcpService.selectMonitor(List.of(m0, m1), 2));

        DisplayScaleNormalizer.Rect explicit = new DisplayScaleNormalizer.Rect(10, 20, 200, 100);
        McpSessionRegistry.runInScope("desk-region-helper", false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            try {
                session.setFocusedRegion("1,2,30,40");
                assertEquals(explicit, DesktopMcpService.resolveEffectiveRegion(explicit, session, null));
                assertEquals(new DisplayScaleNormalizer.Rect(5, 10, 100, 50),
                        DesktopMcpService.resolveEffectiveRegion(explicit, session, m0));
                assertNull(DesktopMcpService.resolveEffectiveRegion(null, session, m0));
                assertEquals(new DisplayScaleNormalizer.Rect(1, 2, 30, 40),
                        DesktopMcpService.resolveEffectiveRegion(null, session, null));
                session.setFocusedRegion("   ");
                assertNull(DesktopMcpService.resolveEffectiveRegion(null, session, null));
            } finally {
                McpSessionRegistry.closeSession("desk-region-helper");
            }
            return null;
        });

        Region zeroW = mock(Region.class);
        when(zeroW.getW()).thenReturn(0);
        when(zeroW.getH()).thenReturn(10);
        Region zeroH = mock(Region.class);
        when(zeroH.getW()).thenReturn(10);
        when(zeroH.getH()).thenReturn(0);
        Region valid = mock(Region.class);
        when(valid.getX()).thenReturn(20);
        when(valid.getY()).thenReturn(40);
        when(valid.getW()).thenReturn(200);
        when(valid.getH()).thenReturn(80);

        assertNull(DesktopMcpService.normalizeRegion(null, m0));
        assertNull(DesktopMcpService.normalizeRegion(zeroW, m0));
        assertNull(DesktopMcpService.normalizeRegion(zeroH, m0));
        assertEquals(new DisplayScaleNormalizer.Rect(20, 40, 200, 80),
                DesktopMcpService.normalizeRegion(valid, null));
        assertEquals(new DisplayScaleNormalizer.Rect(10, 20, 100, 40),
                DesktopMcpService.normalizeRegion(valid, m0));

        assertNull(DesktopMcpService.regionToMap(null));
        assertEquals(Map.of("x", 10, "y", 20, "width", 200, "height", 100),
                DesktopMcpService.regionToMap(explicit));
        assertEquals("10,20,200,100", DesktopMcpService.formatRegion(explicit));
        assertEquals(List.of(1.0, 1.5, 2.0), DesktopMcpService.toDoubleList(new double[]{1.0, 1.5, 2.0}));

        List<List<?>> regionArgs = new ArrayList<>();
        try (MockedConstruction<Region> regions = mockConstruction(Region.class,
                (mock, ctx) -> regionArgs.add(ctx.arguments()))) {
            Region explicitRegion = DesktopMcpService.resolveSearchRegion(explicit, 0);
            assertEquals(1, regions.constructed().size());
            assertSame(regions.constructed().getFirst(), explicitRegion);
            assertEquals(List.of(10, 20, 200, 100), regionArgs.getFirst());
        }

        try (MockedStatic<Screen> screenStatic = mockStatic(Screen.class);
             MockedConstruction<Screen> screens = mockConstruction(Screen.class)) {
            screenStatic.when(Screen::getNumberScreens).thenReturn(2);
            Region byMonitor = DesktopMcpService.resolveSearchRegion(null, 1);
            Region defaultScreen = DesktopMcpService.resolveSearchRegion(null, null);
            assertEquals(2, screens.constructed().size());
            assertSame(screens.constructed().get(0), byMonitor);
            assertSame(screens.constructed().get(1), defaultScreen);
        }

        assertTrue(DesktopMcpService.isOcrVisualAction("click"));
        assertTrue(DesktopMcpService.isOcrVisualAction("double_click"));
        assertTrue(DesktopMcpService.isOcrVisualAction("hover"));
        assertFalse(DesktopMcpService.isOcrVisualAction("right_click"));
        assertFalse(DesktopMcpService.isOcrVisualAction("type"));

        assertFalse(DesktopMcpService.hasNonAscii(""));
        assertFalse(DesktopMcpService.hasNonAscii("ascii-123!"));
        assertTrue(DesktopMcpService.hasNonAscii("päss"));
        assertTrue(DesktopMcpService.hasNonAscii("مرحبا"));
    }

    @Test
    void dispatchTemplateActionCoversAllActionsAndRestoresSecureSettings() throws Exception {
        Region region = mock(Region.class);
        Match match = mock(Match.class);
        when(region.wait(any(Pattern.class))).thenReturn(match);

        DesktopMcpService.dispatchTemplateAction(region, "click", "btn.png", null, 0.8, null, null);
        verify(match).click();

        DesktopMcpService.dispatchTemplateAction(region, "double_click", "btn.png", null, 0.8, null, null);
        verify(match).doubleClick();

        DesktopMcpService.dispatchTemplateAction(region, "right_click", "btn.png", null, 0.8, null, null);
        verify(match).rightClick();

        DesktopMcpService.dispatchTemplateAction(region, "hover", "btn.png", null, 0.8, null, null);
        verify(match).hover();

        assertThrows(IllegalArgumentException.class, () ->
                DesktopMcpService.dispatchTemplateAction(region, "drag_and_drop", "btn.png", null, 0.8, null, null));
        assertThrows(IllegalArgumentException.class, () ->
                DesktopMcpService.dispatchTemplateAction(region, "drag_and_drop", "btn.png", "   ", 0.8, null, null));
        DesktopMcpService.dispatchTemplateAction(region, "drag_and_drop", "btn.png", "drop.png", 0.8, null, null);
        verify(region).dragDrop(any(Pattern.class), any(Pattern.class));

        assertThrows(IllegalArgumentException.class, () ->
                DesktopMcpService.dispatchTemplateAction(region, "type", "btn.png", null, 0.8, null, null));
        when(match.getText()).thenReturn("ab\n ");
        DesktopMcpService.dispatchTemplateAction(region, "type", "btn.png", null, 0.8, "new", null);
        verify(match, times(2)).type(Key.BACKSPACE);
        verify(match).type("new");

        when(match.getText()).thenReturn(null);
        DesktopMcpService.dispatchTemplateAction(region, "type", "btn.png", null, 0.8, "zero", null);
        verify(match, times(2)).type(Key.BACKSPACE);
        verify(match).type("zero");

        assertThrows(IllegalArgumentException.class, () ->
                DesktopMcpService.dispatchTemplateAction(region, "type_append", "btn.png", null, 0.8, null, null));
        DesktopMcpService.dispatchTemplateAction(region, "type_append", "btn.png", null, 0.8, "more", null);
        verify(match).type("more");

        assertThrows(IllegalArgumentException.class, () ->
                DesktopMcpService.dispatchTemplateAction(region, "type_secure", "btn.png", null, 0.8, null, null));

        boolean origActionLogs = Settings.ActionLogs;
        boolean origDebugLogs = Settings.DebugLogs;
        int origDebugLevel = Debug.getDebugLevel();
        try {
            Settings.ActionLogs = true;
            Settings.DebugLogs = true;
            Debug.setDebugLevel(2);

            DesktopMcpService.dispatchTemplateAction(region, "type_secure", "btn.png", null, 0.8, null, "asciiSecret");
            verify(match).type("a", KeyModifier.CTRL);
            verify(match).type("asciiSecret");
            assertTrue(Settings.ActionLogs);
            assertTrue(Settings.DebugLogs);
            assertEquals(2, Debug.getDebugLevel());

            DesktopMcpService.dispatchTemplateAction(region, "type_secure", "btn.png", null, 0.8, null, "sëcret");
            verify(match).type("sëcret");
            assertTrue(Settings.ActionLogs);
            assertTrue(Settings.DebugLogs);
            assertEquals(2, Debug.getDebugLevel());

            when(region.wait(any(Pattern.class))).thenThrow(new FindFailed("boom"));
            assertThrows(FindFailed.class, () ->
                    DesktopMcpService.dispatchTemplateAction(region, "type_secure", "btn.png", null, 0.8, null, "secret"));
            assertTrue(Settings.ActionLogs);
            assertTrue(Settings.DebugLogs);
            assertEquals(2, Debug.getDebugLevel());
        } finally {
            Debug.setDebugLevel(origDebugLevel);
            Settings.DebugLogs = origDebugLogs;
            Settings.ActionLogs = origActionLogs;
        }

        assertThrows(IllegalArgumentException.class, () ->
                DesktopMcpService.dispatchTemplateAction(region, "swipe", "btn.png", null, 0.8, null, null));
    }

    @Test
    void executeWaitVanishFindAllAndOcrVisualAction(@TempDir Path tempDir) throws Exception {
        Path tpl = tempDir.resolve("item.png");
        writeTinyPng(tpl);
        Region region = mock(Region.class);
        when(region.waitVanish(any(Pattern.class), eq(5.0))).thenReturn(true, false);

        Map<String, Object> vanished = DesktopMcpService.executeWaitVanish(new LinkedHashMap<>(), region, tpl, 0.8);
        assertEquals(true, vanished.get("successful"));
        Map<String, Object> stillThere = DesktopMcpService.executeWaitVanish(new LinkedHashMap<>(), region, tpl, 0.8);
        assertEquals(false, stillThere.get("successful"));

        Match withBounds = mock(Match.class);
        when(withBounds.getScore()).thenReturn(0.95);
        when(withBounds.getX()).thenReturn(20);
        when(withBounds.getY()).thenReturn(40);
        when(withBounds.getW()).thenReturn(100);
        when(withBounds.getH()).thenReturn(60);

        Match noBounds = mock(Match.class);
        when(noBounds.getScore()).thenReturn(0.75);
        when(noBounds.getW()).thenReturn(0);
        when(noBounds.getH()).thenReturn(0);

        DisplayScaleNormalizer.MonitorScale monitor =
                new DisplayScaleNormalizer.MonitorScale(0, 0, 0, 1920, 1080, 2.0, 2.0);
        Iterator<Match> twoMatches = List.of(withBounds, noBounds).iterator();
        when(region.findAll(any(Pattern.class))).thenReturn(twoMatches);
        Map<String, Object> found = DesktopMcpService.executeFindAll(new LinkedHashMap<>(), region, tpl, 0.7, monitor);
        assertEquals(true, found.get("successful"));
        assertEquals(2, found.get("matchCount"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> matchList = (List<Map<String, Object>>) found.get("matches");
        assertNotNull(matchList);
        assertEquals(Map.of("x", 10, "y", 20, "width", 50, "height", 30), matchList.get(0).get("region"));
        assertNull(matchList.get(1).get("region"));

        when(region.findAll(any(Pattern.class))).thenReturn(Collections.emptyIterator());
        Map<String, Object> empty = DesktopMcpService.executeFindAll(new LinkedHashMap<>(), region, tpl, 0.7, monitor);
        assertEquals(false, empty.get("successful"));
        assertEquals(0, empty.get("matchCount"));

        when(region.findAll(any(Pattern.class))).thenReturn(null);
        Map<String, Object> nullIter = DesktopMcpService.executeFindAll(new LinkedHashMap<>(), region, tpl, 0.7, monitor);
        assertEquals(false, nullIter.get("successful"));
        assertEquals(0, nullIter.get("matchCount"));

        DisplayScaleNormalizer.Rect rect = new DisplayScaleNormalizer.Rect(1, 2, 100, 50);
        boolean origActionLogs = Settings.ActionLogs;
        boolean origDebugLogs = Settings.DebugLogs;
        try (MockedConstruction<SikuliActions> sikuliMock = mockConstruction(SikuliActions.class);
             MockedStatic<Screen> screenStatic = mockStatic(Screen.class);
             MockedConstruction<Screen> screens = mockConstruction(Screen.class, (mock, ctx) -> {
                 when(mock.getX()).thenReturn(0);
                 when(mock.getY()).thenReturn(0);
                 when(mock.getW()).thenReturn(1920);
                 when(mock.getH()).thenReturn(1080);
             })) {
            screenStatic.when(Screen::getNumberScreens).thenReturn(1);
            Settings.ActionLogs = true;
            Settings.DebugLogs = true;

            assertEquals(true, DesktopMcpService.executeOcrVisualAction(
                    new LinkedHashMap<>(), "click", "Submit", 0.8, rect, null).get("successful"));
            assertEquals(true, DesktopMcpService.executeOcrVisualAction(
                    new LinkedHashMap<>(), "double_click", "Submit", 0.8, null, 0).get("successful"));
            assertEquals(true, DesktopMcpService.executeOcrVisualAction(
                    new LinkedHashMap<>(), "hover", "Submit", 0.8, null, null).get("successful"));
            assertThrows(IllegalArgumentException.class, () -> DesktopMcpService.executeOcrVisualAction(
                    new LinkedHashMap<>(), "right_click", "Submit", 0.8, rect, null));

            assertTrue(Settings.ActionLogs);
            assertTrue(Settings.DebugLogs);
            assertEquals(4, sikuliMock.constructed().size());
            assertEquals(1, screens.constructed().size());
            verify(sikuliMock.constructed().get(0)).click(any(OcrTarget.class));
            verify(sikuliMock.constructed().get(1)).doubleClick(any(OcrTarget.class));
            verify(sikuliMock.constructed().get(2)).hover(any(OcrTarget.class));
        } finally {
            Settings.DebugLogs = origDebugLogs;
            Settings.ActionLogs = origActionLogs;
        }
    }

    @Test
    void executeVisualActionCoversRoutingAndSecureRedaction(@TempDir Path tempDir) throws Exception {
        Path tpl = tempDir.resolve("src.png");
        Path drop = tempDir.resolve("dst.png");
        writeTinyPng(tpl);
        writeTinyPng(drop);
        DesktopMcpService service = new DesktopMcpService(McpWorkspacePolicy.of(tempDir), stubRunner(0, ""));
        DisplayScaleNormalizer.Rect rect = new DisplayScaleNormalizer.Rect(0, 0, 200, 100);
        Match match = mock(Match.class);
        when(match.getText()).thenReturn("");

        try (MockedConstruction<Region> regions = mockConstruction(Region.class, (mock, ctx) -> {
            when(mock.waitVanish(any(Pattern.class), eq(5.0))).thenReturn(true);
            when(mock.findAll(any(Pattern.class))).thenReturn(Collections.emptyIterator());
            when(mock.wait(any(Pattern.class))).thenReturn(match);
        });
             MockedConstruction<SikuliActions> sikuliMock = mockConstruction(SikuliActions.class)) {

            var waitReq = service.buildVisualActionRequest(
                    "wait_vanish", tpl.toString(), null, null, 0.8, null, "0,0,200,100", null, null, null);
            assertEquals(true, DesktopMcpService.executeVisualAction(
                    new LinkedHashMap<>(), waitReq, tpl, rect, null).get("successful"));

            var findAllReq = service.buildVisualActionRequest(
                    "find_all", tpl.toString(), null, null, 0.8, null, "0,0,200,100", null, null, null);
            Map<String, Object> findAllOut = DesktopMcpService.executeVisualAction(
                    new LinkedHashMap<>(), findAllReq, tpl, rect, null);
            assertEquals(false, findAllOut.get("successful"));
            assertEquals(0, findAllOut.get("matchCount"));

            var ocrClickReq = service.buildVisualActionRequest(
                    "click", null, null, "OK", 0.8, null, "0,0,200,100", null, null, null);
            assertEquals(true, DesktopMcpService.executeVisualAction(
                    new LinkedHashMap<>(), ocrClickReq, null, rect, null).get("successful"));
            assertEquals(1, sikuliMock.constructed().size());

            var missingTplReq = service.buildVisualActionRequest(
                    "right_click", null, null, "OK", 0.8, null, "0,0,200,100", null, null, null);
            Map<String, Object> missingTplOut = DesktopMcpService.executeVisualAction(
                    new LinkedHashMap<>(), missingTplReq, null, rect, null);
            assertEquals(false, missingTplOut.get("successful"));
            assertTrue(String.valueOf(missingTplOut.get("diagnostic")).contains("Template image is required"));

            var dragReq = service.buildVisualActionRequest(
                    "drag_and_drop", tpl.toString(), null, null, 0.8, null, "0,0,200,100", null, null, drop.toString());
            assertEquals(true, DesktopMcpService.executeVisualAction(
                    new LinkedHashMap<>(), dragReq, tpl, rect, null).get("successful"));

            var typeReq = service.buildVisualActionRequest(
                    "type", tpl.toString(), null, null, 0.8, null, "0,0,200,100", "hello", null, null);
            assertEquals(true, DesktopMcpService.executeVisualAction(
                    new LinkedHashMap<>(), typeReq, tpl, rect, null).get("successful"));
            assertEquals(6, regions.constructed().size());
        }

        try (MockedConstruction<Region> failRegions = mockConstruction(Region.class, (mock, ctx) ->
                when(mock.wait(any(Pattern.class))).thenThrow(new FindFailed("plain boom")))) {
            var plainFailReq = service.buildVisualActionRequest(
                    "click", tpl.toString(), null, null, 0.8, null, "0,0,200,100", null, null, null);
            Map<String, Object> plainFailOut = DesktopMcpService.executeVisualAction(
                    new LinkedHashMap<>(), plainFailReq, tpl, rect, null);
            assertEquals(false, plainFailOut.get("successful"));
            assertEquals("plain boom", plainFailOut.get("diagnostic"));

            var secureFailReq = service.buildVisualActionRequest(
                    "type_secure", tpl.toString(), null, null, 0.8, null, "0,0,200,100", null, "TOP_SECRET_LEAK", null);
            Map<String, Object> secureFailOut = DesktopMcpService.executeVisualAction(
                    new LinkedHashMap<>(), secureFailReq, tpl, rect, null);
            assertEquals(false, secureFailOut.get("successful"));
            assertEquals("Secure desktop visual action failed (FindFailed).", secureFailOut.get("diagnostic"));
            assertFalse(secureFailOut.toString().contains("TOP_SECRET_LEAK"));
            assertEquals(2, failRegions.constructed().size());
        }
    }

    @Test
    void defaultInProcessOcrCoversLanguagesAndConfidence() {
        OcrRectangle bounds = new OcrRectangle(0, 0, 20, 10);
        OcrResult twoBlocks = new OcrResult("hi", List.of(
                new OcrTextBlock("h", bounds, 0.8, OcrBlockLevel.WORD),
                new OcrTextBlock("i", bounds, 1.0, OcrBlockLevel.WORD)));
        OcrResult emptyBlocks = new OcrResult("", List.of());

        try (MockedStatic<OcrProcessingFacade> facade = mockStatic(OcrProcessingFacade.class)) {
            facade.when(() -> OcrProcessingFacade.recognize(any(byte[].class), any(OcrOptions.class)))
                    .thenReturn(twoBlocks, emptyBlocks);

            DesktopMcpService.OcrRecognitionResult res =
                    DesktopMcpService.defaultInProcessOcr(new byte[]{1, 2}, "eng+ara");
            assertEquals("hi", res.text());
            assertEquals(0.9, res.confidence(), 1e-9);
            assertEquals(2, res.blockCount());

            DesktopMcpService.OcrRecognitionResult blankLang =
                    DesktopMcpService.defaultInProcessOcr(new byte[]{1, 2}, " + ");
            assertEquals("", blankLang.text());
            assertEquals(0.0, blankLang.confidence(), 1e-9);
            assertEquals(0, blankLang.blockCount());
        }
    }
}
