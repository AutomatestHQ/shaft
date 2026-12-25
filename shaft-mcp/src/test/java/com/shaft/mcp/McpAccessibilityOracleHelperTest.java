package com.shaft.mcp;

import com.shaft.driver.SHAFT;
import com.shaft.gui.browser.BrowserActions;
import com.shaft.gui.browser.DialogQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpAccessibilityOracleHelperTest {

    @AfterEach
    void resetSession() {
        McpEngineSessionState.setActiveEngine(null);
    }

    @Test
    void evaluatesDeterministicWcagFocusOcclusionRtlAndLoadsPersonaAndDriftPacks() {
        BrowserService service = new BrowserService();
        Map<String, Object> clean = service.accessibilityOracles(
                "#111111", "#FFF", false,
                140.0, 40.0, 64.0,
                "ar-EG", "rtl", true, 900.0, 120.0,
                true, true);
        assertEquals(Boolean.TRUE, clean.get("passed"));
        assertEquals(Boolean.TRUE, clean.get("contrastMeetsAa"));
        assertEquals(Boolean.FALSE, clean.get("focusOccluded"));
        assertEquals(Boolean.TRUE, clean.get("rtlValid"));
        assertEquals(Boolean.TRUE, clean.get("rtlLogicalOrderValid"));
        assertEquals(8, ((List<?>) clean.get("personas")).size());
        assertEquals(6, ((List<?>) clean.get("driftTasks")).size());

        Map<String, Object> failing = service.accessibilityOracles(
                "0xAAAAAA", "#FFFFFF", false,
                10.0, 40.0, 64.0,
                "ar-EG", "ltr", false, 100.0, 900.0,
                false, false);
        assertEquals(Boolean.FALSE, failing.get("passed"));
        List<?> violations = (List<?>) failing.get("violations");
        assertTrue(violations.contains("WCAG_2_2_AA_CONTRAST_FAIL"));
        assertTrue(violations.contains("STICKY_HEADER_FOCUS_OCCLUSION"));
        assertTrue(violations.contains("RTL_BIDI_LAYOUT_FAIL"));
        assertTrue(violations.contains("RTL_LOGICAL_ORDER_FAIL"));
        assertFalse(failing.containsKey("personas"));
        assertFalse(failing.containsKey("driftTasks"));

        Map<String, Object> defaults = service.accessibilityOracles(
                null, null, null, null, null, null,
                null, null, null, null, null, null, null);
        assertEquals(Boolean.TRUE, defaults.get("passed"));
        assertEquals("en-US", defaults.get("locale"));
        assertEquals("ltr", defaults.get("direction"));

        assertThrows(IllegalArgumentException.class,
                () -> McpAccessibilityOracleHelper.parseRgb("#1234", 0));
        assertThrows(IllegalArgumentException.class,
                () -> McpAccessibilityOracleHelper.parseRgb("-12345", 0));
        assertThrows(IllegalArgumentException.class,
                () -> McpAccessibilityOracleHelper.parseRgb("+12345", 0));
        assertThrows(IllegalArgumentException.class,
                () -> service.accessibilityOracles(null, null, null, Double.NaN, 10.0, 64.0,
                        null, null, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.accessibilityOracles(null, null, null, 10.0, 10.0, Double.POSITIVE_INFINITY,
                        null, null, null, null, null, null, null));
    }

    @Test
    void handleAlertSupportsFifoQueueEnqueueActions() {
        BrowserService service = new BrowserService();
        DialogQueue.clear();
        try {
            int before = DialogQueue.pending();
            Map<String, Object> accept = service.handleAlert("enqueue_accept", null);
            assertEquals(before + 1, accept.get("queuedCount"));
            Map<String, Object> dismiss = service.handleAlert("enqueue_dismiss", null);
            assertEquals(before + 2, dismiss.get("queuedCount"));
            Map<String, Object> prompt = service.handleAlert("enqueue_prompt", "42");
            assertEquals(before + 3, prompt.get("queuedCount"));
        } finally {
            DialogQueue.clear();
        }
        assertEquals(0, DialogQueue.pending());
    }

    @Test
    void manageTabsCloseRestoresSurvivingWindowHandleAndToleratesLastTabClose() {
        BrowserActions webBrowser = mock(BrowserActions.class);
        SHAFT.GUI.WebDriver shaftDriver = mock(SHAFT.GUI.WebDriver.class);
        when(shaftDriver.browser()).thenReturn(webBrowser);
        when(webBrowser.getWindowHandle()).thenReturn("win-main");
        when(webBrowser.getWindowHandles()).thenReturn(List.of("win-main"));
        BrowserService service = new BrowserService();
        McpEngineSessionState.setActiveEngine(ActiveEngine.WEB);

        try (MockedStatic<McpEngineSessionState> mocked = mockStatic(McpEngineSessionState.class, CALLS_REAL_METHODS)) {
            mocked.when(McpEngineSessionState::getDriver).thenReturn(shaftDriver);
            Map<String, Object> result = service.manageTabs("close", "win-popup");
            assertEquals("win-main", result.get("currentHandle"));
            verify(webBrowser).switchToWindow("win-popup");
            verify(webBrowser).closeCurrentWindow();
            verify(webBrowser).switchToWindow("win-main");

            when(webBrowser.getWindowHandles()).thenThrow(new org.openqa.selenium.NoSuchSessionException("closed"));
            Map<String, Object> lastTab = service.manageTabs("close", null);
            assertEquals(List.of(), lastTab.get("handles"));
            assertFalse(lastTab.containsKey("currentHandle"));

            org.mockito.Mockito.doReturn(List.of("win-0", "win-1")).when(webBrowser).getWindowHandles();
            when(webBrowser.getWindowHandle()).thenReturn("win-1");
            Map<String, Object> switched = service.manageTabs("switch", "1");
            assertEquals("win-1", switched.get("currentHandle"));
            verify(webBrowser).switchToWindow("win-1");

            Map<String, Object> opened = service.manageTabs("new", "https://example.test/tab");
            assertEquals(List.of("win-0", "win-1"), opened.get("handles"));
            verify(webBrowser).openNewTab("https://example.test/tab");

            Map<String, Object> listed = service.manageTabs(null, null);
            assertEquals("win-1", listed.get("currentHandle"));
        }
    }
}
