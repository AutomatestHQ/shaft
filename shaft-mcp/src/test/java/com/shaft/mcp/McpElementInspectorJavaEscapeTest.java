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
                "By.xpath(\"//div[normalize-space()=concat('He said \\\"O', \\\"'\\\", 'Brien\\\" \\\\now')]\")",
                complex);
        assertEquals(
                "By.xpath(\"//div\")",
                McpElementInspector.recommendThreeTierWebLocator("div", "", "", "  \n\t  ", bare));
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

    @Test
    void inspectHtmlDomMasksSecretsBeforeTruncationAndInIdsAndAttrNames() {
        String longJwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwMTIzNDU2Nzg5MDEyMzQ1Njc4OTAiLCJuYW1lIjoiQWxpY2UifQ.sig1234567890";
        String lateJwt = "a".repeat(65) + " " + longJwt;
        String longSafe = "safe text ".repeat(8).trim();
        String html = "<button>" + longJwt + "</button>"
                + "<input id=\"" + longJwt + "\" name=\"" + longJwt + "\" />"
                + "<button name=\"" + longJwt + "\">Save</button>"
                + "<label for=\"a\\b&quot;c\">Label Text</label>"
                + "<input id=\"a\\b&quot;c\" />"
                + "<button>" + lateJwt + "</button>"
                + "<button>" + longSafe + "</button>";
        McpElementInspector.InspectionBundle bundle = McpElementInspector.inspectHtmlDom(html, "main");
        assertEquals(6, bundle.nodes().size());
        assertFalse(bundle.compactSummary().contains("eyJ"), bundle.compactSummary());
        assertTrue(bundle.compactSummary().contains("\"***\""), bundle.compactSummary());
        assertEquals("***", bundle.nodes().get(0).name());
        assertEquals("***", bundle.refEntries().get("@e1").name());
        assertEquals("By.xpath(\"//button\")", bundle.nodes().get(0).recommendedLocator());
        assertEquals("input", bundle.nodes().get(1).selector());
        assertEquals("By.xpath(\"//input\")", bundle.nodes().get(1).recommendedLocator());
        assertEquals("button", bundle.nodes().get(2).selector());
        assertEquals("#a\\\\b\\\"c", bundle.nodes().get(3).selector());
        assertEquals("Label Text", bundle.nodes().get(3).name());
        assertEquals("***", bundle.nodes().get(4).name());
        assertEquals("***", bundle.refEntries().get("@e5").name());
        assertEquals(60, bundle.nodes().get(5).name().length());

        String attrHtml = "<input name=\"user_email\" />"
                + "<button id=\":r1:\">Continue</button>"
                + "<button name=\"" + longJwt + "\"></button>";
        McpElementInspector.InspectionBundle attrBundle = McpElementInspector.inspectHtmlDom(attrHtml, null);
        assertEquals(3, attrBundle.nodes().size());
        assertEquals("main", attrBundle.nodes().get(0).frame());
        assertEquals("input[name=\"user_email\"]", attrBundle.nodes().get(0).selector());
        assertEquals(
                "SHAFT.GUI.Locator.hasTagName(\"input\").hasAttribute(\"name\", \"user_email\").build()",
                attrBundle.nodes().get(0).recommendedLocator());
        assertEquals("button", attrBundle.nodes().get(1).selector());
        assertEquals("By.xpath(\"//button\")", attrBundle.nodes().get(2).recommendedLocator());
        assertFalse(attrBundle.compactSummary().contains("eyJ"), attrBundle.compactSummary());
    }

    @Test
    void masksSecretsInRoleNativeXmlAndEscapesCssControlChars() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signaturevalue";
        String html = "<div role=\"" + jwt + "\">Open</div><input id=\"a\nb\rc\fd\" />";
        McpElementInspector.InspectionBundle web = McpElementInspector.inspectHtmlDom(html, "main");
        assertEquals("***", web.nodes().get(0).role());
        assertEquals("By.xpath(\"//div[normalize-space()='Open']\")", web.nodes().get(0).recommendedLocator());
        assertFalse(web.compactSummary().contains("eyJ"), web.compactSummary());
        assertEquals("#a\\a b\\d c\\c d", web.nodes().get(1).selector());

        String xml = "<hierarchy><node class=\"android.widget.TextView\" content-desc=\"" + jwt + "\" clickable=\"true\" /></hierarchy>";
        McpElementInspector.InspectionBundle nat = McpElementInspector.inspectNativeXml(xml, "Android");
        assertEquals("***", nat.nodes().get(0).name());
        assertEquals("XPATH", nat.refEntries().get("@e1").strategy());
        assertEquals("//node", nat.refEntries().get("@e1").xpath());
        assertEquals("//node", nat.refEntries().get("@e1").value());
        assertFalse(nat.compactSummary().contains("eyJ"), nat.compactSummary());
        assertEquals("By.xpath(\"//node\")", nat.nodes().get(0).recommendedLocator());

        String nonSecretDescSecretId = "<hierarchy><node class=\"android.widget.Button\" "
                + "content-desc=\"Pay\" resource-id=\"" + jwt + "\" clickable=\"true\" /></hierarchy>";
        McpElementInspector.InspectionBundle keepDesc = McpElementInspector.inspectNativeXml(nonSecretDescSecretId, "Android");
        assertEquals("AppiumBy.accessibilityId(\"Pay\")", keepDesc.nodes().get(0).recommendedLocator());
        assertEquals("ACCESSIBILITY_ID", keepDesc.refEntries().get("@e1").strategy());
        assertEquals("Pay", keepDesc.refEntries().get("@e1").value());

        String quotesXml = "<hierarchy><node class=\"android.widget.TextView\" text=\"He said &quot;O'Brien&quot;\" clickable=\"true\" /></hierarchy>";
        McpElementInspector.InspectionBundle quoted = McpElementInspector.inspectNativeXml(quotesXml, "Android");
        assertEquals(
                "By.xpath(\"//node[@text=concat('He said \\\"O', \\\"'\\\", 'Brien\\\"')]\")",
                quoted.nodes().get(0).recommendedLocator());
    }
}
