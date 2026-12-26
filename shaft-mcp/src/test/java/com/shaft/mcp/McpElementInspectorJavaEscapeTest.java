package com.shaft.mcp;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpElementInspectorJavaEscapeTest {
    @Test
    void nullAndEmptyReturnEmptyString() {
        assertEquals("", McpElementInspector.javaEscape(null));
        assertEquals("", McpElementInspector.javaEscape(""));
        assertEquals("plain-id_1", McpElementInspector.javaEscape("plain-id_1"));
    }

    @Test
    void escapesBackslashesQuotesAndControlWhitespace() {
        assertEquals("\\\\", McpElementInspector.javaEscape("\\"));
        assertEquals("\\\"", McpElementInspector.javaEscape("\""));
        assertEquals("\\n", McpElementInspector.javaEscape("\n"));
        assertEquals("\\r", McpElementInspector.javaEscape("\r"));
        assertEquals("\\t", McpElementInspector.javaEscape("\t"));
        assertEquals(
                "a\\\\b\\\"c\\nd\\re\\tf",
                McpElementInspector.javaEscape("a\\b\"c\nd\re\tf"));
    }

    @Test
    void doesNotDoubleEscapeLiteralBackslashSequencesOrUnicodeEscapes() {
        assertEquals("\\\\n\\\\r\\\\t", McpElementInspector.javaEscape("\\n\\r\\t"));
        assertEquals("\\\\\\\"\\\\\\\\", McpElementInspector.javaEscape("\\\"\\\\"));
        assertEquals("\\\\u0022", McpElementInspector.javaEscape("\\u0022"));
    }

    @Test
    void inspectNativeXmlProducesSingleLineEscapedLocator() {
        String xml = "<hierarchy><node class=\"android.widget.Button\" "
                + "content-desc=\"Pay&#10;&quot;Now&quot;&#13;&#9;\\x\" clickable=\"true\" /></hierarchy>";
        McpElementInspector.InspectionBundle bundle = McpElementInspector.inspectNativeXml(xml, "Android");
        assertEquals(1, bundle.nodes().size());
        String locator = bundle.nodes().getFirst().recommendedLocator();
        assertFalse(locator.contains("\n"));
        assertFalse(locator.contains("\r"));
        assertFalse(locator.contains("\t"));
        assertTrue(locator.contains("AppiumBy.accessibilityId(\"Pay\\n\\\"Now\\\"\\r\\t\\\\x\")"), locator);
    }

    @Test
    void inspectNativeXmlEscapesResourceIdAndXpathBranches() {
        String xml = "<hierarchy>"
                + "<node class=\"android.widget.TextView\" resource-id=\"app:id/pay&#9;now\" clickable=\"true\" />"
                + "<node class=\"android.widget.TextView\" text=\"Line1&#10;Line2&#13;\\x\" clickable=\"true\" />"
                + "</hierarchy>";
        McpElementInspector.InspectionBundle bundle = McpElementInspector.inspectNativeXml(xml, "Android");
        assertEquals(2, bundle.nodes().size());
        assertEquals(
                "AppiumBy.id(\"app:id/pay\\tnow\")",
                bundle.nodes().get(0).recommendedLocator());
        assertEquals(
                "By.xpath(\"//node[@text='Line1\\nLine2\\r\\\\x']\")",
                bundle.nodes().get(1).recommendedLocator());
    }

    @Test
    void recommendThreeTierWebLocatorFallbackEscapesJavaXpathAndMasksSecrets() {
        Element bare = Jsoup.parseBodyFragment("<div></div>").selectFirst("div");
        assertEquals(
                "By.xpath(\"//div\")",
                McpElementInspector.recommendThreeTierWebLocator("div", "", "", "", bare));
        assertEquals(
                "By.xpath(\"//div[normalize-space()='Submit']\")",
                McpElementInspector.recommendThreeTierWebLocator("div", "", "", "Submit", bare));
        assertEquals(
                "By.xpath(\"//div[normalize-space()=\\\"O'Brien\\\"]\")",
                McpElementInspector.recommendThreeTierWebLocator("div", "", "", "O'Brien", bare));
        String complex = McpElementInspector.recommendThreeTierWebLocator(
                "div", "", "", "He said \"O'Brien\"\n\t\\now", bare);
        assertFalse(complex.contains("\n"));
        assertFalse(complex.contains("\r"));
        assertFalse(complex.contains("\t"));
        assertEquals(
                "By.xpath(\"//div[normalize-space()=concat('He said \\\"O', \\\"'\\\", 'Brien\\\"\\n\\t\\\\now')]\")",
                complex);
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signaturevalue";
        assertEquals(
                "By.xpath(\"//div\")",
                McpElementInspector.recommendThreeTierWebLocator("div", "", "", jwt, bare));
        assertEquals(
                "By.xpath(\"//*\")",
                McpElementInspector.recommendThreeTierWebLocator("", "", "", jwt, bare));
        assertEquals(
                "By.xpath(\"//div\\\\\\\"\\n\")",
                McpElementInspector.recommendThreeTierWebLocator("div\\\"\n", "", "", "", bare));
    }
}
