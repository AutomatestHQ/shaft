package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrowserCasePreservingStateAndScrollMissTest {
    @Test
    void rawCaseIsPreservedAndMissingScrollIsStructured() {
        String html = "<button id=\"ReceiptID\" aria-label=\"PayNow\">PayNow</button>";
        List<Map<String, String>> rows = CasePreservingInteractiveExtractor.extract(html);
        assertEquals("ReceiptID", rows.getFirst().get("id"));
        assertEquals("PayNow", rows.getFirst().get("ariaLabel"));
        assertTrue(CasePreservingInteractiveExtractor.snapshotWarning(html).contains("ReceiptID"));
        assertTrue(CasePreservingInteractiveExtractor.snapshotWarning(html).contains("PayNow"));
        Map<String, Object> miss = CasePreservingInteractiveExtractor.scrollToText(html, "absent-token");
        assertEquals(false, miss.get("found"));
        assertEquals(false, miss.get("scrolled"));
        Map<String, Object> hit = CasePreservingInteractiveExtractor.scrollToText(html, "PayNow");
        assertTrue((Boolean) hit.get("found"));
        assertFalse(html.contains("absent-token"));
    }

    @Test
    void browserScrollWithoutADriverReturnsAStructuredMiss(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) {
        BrowserService service = new BrowserService(McpWorkspacePolicy.of(temp));
        Map<String, Object> miss = service.scrollToText("PayNow");
        assertEquals(false, miss.get("found"));
        assertEquals(false, miss.get("scrolled"));
        assertEquals("PayNow", miss.get("query"));
        Map<String, Object> blank = service.scrollToText(null);
        assertEquals("", blank.get("query"));
    }
}
