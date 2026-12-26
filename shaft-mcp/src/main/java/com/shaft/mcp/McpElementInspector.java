package com.shaft.mcp;

import com.shaft.gui.driver.SemanticLocatorFacade;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * Normalizes Web DOM (including frames/shadow markers), Mobile Native XML (Android/iOS hittable
 * attributes), and Desktop Accessibility trees into compact {@code @e1..@eN} element refs paired
 * with strict 3-Tier SHAFT Java locators and optional Set-of-Mark overlay PNG rendering.
 */
final class McpElementInspector {
    private static final Pattern FRAMEWORK_RECYCLED_ID = Pattern.compile(
            "^(:r\\d+:|mat-input-\\d+|cdk-overlay-\\d+|ember\\d+|j_idt\\d+|ctl00_.*|sc-[A-Za-z]{4,})$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final int MAX_REFS = 150;

    private McpElementInspector() {
    }

    static InspectionBundle inspectHtmlDom(String html, String frameContext) {
        Document doc = Jsoup.parse(html == null ? "" : html);
        Map<String, String> labelsByFor = indexLabelsByFor(doc);
        Elements candidates = doc.select("a, button, input, select, textarea, [role], [data-testid]");
        List<InspectedNode> nodes = new ArrayList<>();
        Map<String, McpSessionContext.ElementRefEntry> refEntries = new LinkedHashMap<>();
        int index = 1;
        for (Element el : candidates) {
            if (index > MAX_REFS) {
                break;
            }
            String ref = "@e" + index++;
            String tag = el.tagName();
            String id = el.id().trim();
            String role = resolveRole(el, tag);
            String safeRole = SemanticLocatorFacade.isMaskedSecret(role) ? "***" : role;
            String name = resolveAccessibleName(labelsByFor, el);
            String safeName = SemanticLocatorFacade.isMaskedSecret(name) ? "***" : name;
            String shaftLocator = recommendThreeTierWebLocator(tag, id, safeRole, name, el);
            String css = resolveWebCssSelector(tag, id, el);
            boolean enabled = !el.hasAttr("disabled") && !"true".equalsIgnoreCase(el.attr("aria-disabled"));
            boolean hittable = enabled && !"hidden".equalsIgnoreCase(el.attr("type")) && !"none".equalsIgnoreCase(el.attr("display"));

            nodes.add(new InspectedNode(ref, safeRole, safeName, tag, frameContext == null ? "main" : frameContext,
                    shaftLocator, css, hittable, List.of()));
            refEntries.put(ref, new McpSessionContext.ElementRefEntry(
                    ref, safeRole, safeName, css, "", locatorStrategy.CSSSELECTOR.name(), css));
        }
        return buildBundle("WEB_DOM", nodes, refEntries);
    }

    static InspectionBundle inspectNativeXml(String pageSourceXml, String platform) {
        Document doc = Jsoup.parse(pageSourceXml == null ? "" : pageSourceXml, "", org.jsoup.parser.Parser.xmlParser());
        List<InspectedNode> nodes = new ArrayList<>();
        Map<String, McpSessionContext.ElementRefEntry> refEntries = new LinkedHashMap<>();
        boolean isIos = "IOS".equalsIgnoreCase(platform);
        int index = 1;
        for (Element el : doc.getAllElements()) {
            if (index > MAX_REFS) {
                break;
            }
            if (appendNativeNode(el, index, isIos, nodes, refEntries)) {
                index++;
            }
        }
        return buildBundle(isIos ? "IOS_NATIVE" : "ANDROID_NATIVE", nodes, refEntries);
    }

    private static boolean appendNativeNode(
            Element el, int index, boolean isIos,
            List<InspectedNode> nodes, Map<String, McpSessionContext.ElementRefEntry> refEntries) {
        if ("#root".equals(el.tagName()) || "hierarchy".equalsIgnoreCase(el.tagName())) {
            return false;
        }
        String resourceId = el.attr("resource-id").trim();
        String contentDesc = el.attr("content-desc").trim();
        String text = el.attr("text").trim();
        String iosName = el.attr("name").trim();
        String iosLabel = el.attr("label").trim();
        if (!isNativeCandidate(el, resourceId, contentDesc, text, iosName)) {
            return false;
        }
        String ref = "@e" + index;
        String safeDisplayName = maskIfSecret(firstNonBlank(contentDesc, iosLabel, text, iosName));
        boolean hittable = !isIos || !"false".equalsIgnoreCase(el.attr("hittable"));
        String strategy = resolveNativeStrategy(contentDesc, iosName, resourceId);
        String val = resolveNativeValue(el.tagName(), contentDesc, iosName, resourceId, text);
        boolean maskedVal = isSecret(val) || isSecret(resourceId);
        String shaftLocator = formatNativeLocator(el.tagName(), contentDesc, iosName, resourceId, val, maskedVal);
        String safeVal = maskedVal ? "***" : val;
        String xpath = locatorStrategy.XPATH.name().equals(strategy) ? safeVal : "";
        List<String> badges = hittable ? List.of() : List.of("ios_hittable_false");

        nodes.add(new InspectedNode(ref, el.tagName(), safeDisplayName, el.tagName(), "NATIVE_APP",
                shaftLocator, "", hittable, badges));
        refEntries.put(ref, new McpSessionContext.ElementRefEntry(
                ref, el.tagName(), safeDisplayName, "", xpath, strategy, safeVal));
        return true;
    }

    private static boolean isNativeCandidate(
            Element el, String resourceId, String contentDesc, String text, String iosName) {
        boolean clickable = "true".equalsIgnoreCase(el.attr("clickable")) || el.tagName().contains("Button");
        return !resourceId.isBlank() || !contentDesc.isBlank() || !text.isBlank() || !iosName.isBlank() || clickable;
    }

    private static boolean isSecret(String value) {
        return SemanticLocatorFacade.isMaskedSecret(value);
    }

    private static String maskIfSecret(String value) {
        return isSecret(value) ? "***" : value;
    }

    private static String formatNativeLocator(
            String tagName, String contentDesc, String iosName, String resourceId, String val, boolean maskedVal) {
        return maskedVal
                ? "By.xpath(\"//" + javaEscape(tagName) + "\")"
                : buildNativeShaftLocator(contentDesc, iosName, resourceId, val);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private static String resolveNativeStrategy(String contentDesc, String iosName, String resourceId) {
        if (!contentDesc.isBlank() || !iosName.isBlank()) {
            return locatorStrategy.ACCESSIBILITY_ID.name();
        }
        return !resourceId.isBlank() ? locatorStrategy.ID.name() : locatorStrategy.XPATH.name();
    }

    private static String resolveNativeValue(
            String tagName, String contentDesc, String iosName, String resourceId, String text) {
        if (!contentDesc.isBlank()) {
            return contentDesc;
        }
        if (!iosName.isBlank()) {
            return iosName;
        }
        if (!resourceId.isBlank()) {
            return resourceId;
        }
        return "//" + tagName + (text.isBlank() ? "" : "[@text=" + xpathStringLiteral(text) + "]");
    }

    private static String buildNativeShaftLocator(String contentDesc, String iosName, String resourceId, String val) {
        if (!contentDesc.isBlank() || !iosName.isBlank()) {
            return "AppiumBy.accessibilityId(\"" + javaEscape(val) + "\")";
        }
        if (!resourceId.isBlank()) {
            return "AppiumBy.id(\"" + javaEscape(resourceId) + "\")";
        }
        return "By.xpath(\"" + javaEscape(val) + "\")";
    }

    static byte[] renderSetOfMarkOverlay(byte[] pngBytes, List<MarkBox> boxes) throws IOException {
        BufferedImage base = ImageIO.read(new ByteArrayInputStream(pngBytes));
        if (base == null) {
            return pngBytes;
        }
        BufferedImage copy = new BufferedImage(base.getWidth(), base.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = copy.createGraphics();
        try {
            g.drawImage(base, 0, 0, null);
            g.setStroke(new BasicStroke(2f));
            g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));
            for (MarkBox box : boxes) {
                g.setColor(new Color(0, 85, 150, 230));
                g.drawRect(box.x(), box.y(), Math.max(10, box.width()), Math.max(10, box.height()));
                int labelW = Math.max(28, box.ref().length() * 8 + 8);
                int labelY = Math.max(0, box.y() - 16);
                g.fillRect(box.x(), labelY, labelW, 16);
                g.setColor(Color.WHITE);
                g.drawString(box.ref(), box.x() + 4, labelY + 12);
            }
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(copy, "png", out);
        return out.toByteArray();
    }

    private static String resolveWebCssSelector(String tag, String id, Element el) {
        if (!id.isBlank() && !FRAMEWORK_RECYCLED_ID.matcher(id).matches() && !SemanticLocatorFacade.isMaskedSecret(id)) {
            return "#" + cssEscape(id);
        }
        if (el.hasAttr("name")) {
            String attrName = el.attr("name");
            if (!SemanticLocatorFacade.isMaskedSecret(attrName)) {
                return tag + "[name=\"" + cssEscape(attrName) + "\"]";
            }
        }
        return tag;
    }

    static String recommendThreeTierWebLocator(String tag, String id, String role, String name, Element el) {
        if (!id.isBlank() && !FRAMEWORK_RECYCLED_ID.matcher(id).matches() && !SemanticLocatorFacade.isMaskedSecret(id)) {
            return "SHAFT.GUI.Locator.hasAnyTagName().hasId(\"" + javaEscape(id) + "\").build()";
        }
        if (!role.isBlank() && !name.isBlank() && !SemanticLocatorFacade.isMaskedSecret(name)) {
            return "SHAFT.GUI.Locator.hasRole(\"" + javaEscape(role)
                    + "\").hasNormalizedText(\"" + javaEscape(name) + "\").build()";
        }
        String attrName = el.attr("name").trim();
        if (!attrName.isBlank() && !SemanticLocatorFacade.isMaskedSecret(attrName)) {
            return "SHAFT.GUI.Locator.hasTagName(\"" + javaEscape(tag)
                    + "\").hasAttribute(\"name\", \"" + javaEscape(attrName) + "\").build()";
        }
        return fallbackWebXpath(tag, name);
    }

    private static String fallbackWebXpath(String tag, String name) {
        String safeTag = tag == null || tag.isBlank() ? "*" : tag;
        if (name.isBlank() || SemanticLocatorFacade.isMaskedSecret(name)) {
            return "By.xpath(\"//" + javaEscape(safeTag) + "\")";
        }
        String normalized = WHITESPACE.matcher(name.trim()).replaceAll(" ");
        String predicate = "[normalize-space()=" + xpathStringLiteral(normalized) + "]";
        return "By.xpath(\"//" + javaEscape(safeTag) + javaEscape(predicate) + "\")";
    }

    private static InspectionBundle buildBundle(
            String surface, List<InspectedNode> nodes, Map<String, McpSessionContext.ElementRefEntry> refEntries) {
        StringBuilder compact = new StringBuilder();
        for (InspectedNode n : nodes) {
            compact.append(n.ref()).append(' ').append(n.role());
            if (!n.name().isBlank()) {
                compact.append(" \"").append(SemanticLocatorFacade.isMaskedSecret(n.name()) ? "***" : n.name()).append('"');
            }
            compact.append(" -> ").append(n.recommendedLocator());
            if (!n.hittable()) {
                compact.append(" [not-hittable]");
            }
            compact.append('\n');
        }
        String text = compact.toString();
        return new InspectionBundle(surface, sha256(text), nodes, refEntries, text);
    }

    private static String resolveRole(Element el, String tag) {
        String explicit = el.attr("role").trim();
        if (!explicit.isBlank()) {
            return explicit;
        }
        return switch (tag.toLowerCase(Locale.ROOT)) {
            case "a" -> "link";
            case "button" -> "button";
            case "select" -> "combobox";
            case "textarea" -> "textbox";
            case "input" -> {
                String type = el.attr("type").toLowerCase(Locale.ROOT);
                yield switch (type) {
                    case "checkbox" -> "checkbox";
                    case "radio" -> "radio";
                    case "submit", "button", "reset" -> "button";
                    default -> "textbox";
                };
            }
            default -> tag;
        };
    }

    private static String resolveAccessibleName(Map<String, String> labelsByFor, Element el) {
        String ariaLabel = el.attr("aria-label").trim();
        if (!ariaLabel.isBlank()) {
            return ariaLabel;
        }
        String id = el.id().trim();
        if (!id.isBlank()) {
            String labelText = labelsByFor.get(id);
            if (labelText != null && !labelText.isBlank()) {
                return labelText;
            }
        }
        String text = el.text().trim();
        if (!text.isBlank()) {
            if (SemanticLocatorFacade.isMaskedSecret(text)) {
                return text;
            }
            return text.length() <= 60 ? text : text.substring(0, 60);
        }
        return el.attr("placeholder").trim();
    }

    private static Map<String, String> indexLabelsByFor(Document doc) {
        Map<String, String> labels = new LinkedHashMap<>();
        for (Element label : doc.select("label[for]")) {
            String forId = label.attr("for").trim();
            String labelText = label.text().trim();
            if (!forId.isBlank() && !labelText.isBlank()) {
                labels.putIfAbsent(forId, labelText);
            }
        }
        return labels;
    }

    private static String cssEscape(String id) {
        return id.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\a ")
                .replace("\r", "\\d ")
                .replace("\f", "\\c ");
    }

    static String javaEscape(String value) {
        return value == null ? "" : value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static String xpathStringLiteral(String value) {
        if (!value.contains("'")) {
            return "'" + value + "'";
        }
        if (!value.contains("\"")) {
            return "\"" + value + "\"";
        }
        String[] parts = value.split("'", -1);
        StringBuilder sb = new StringBuilder("concat(");
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append(", \"'\", ");
            }
            sb.append('\'').append(parts[i]).append('\'');
        }
        return sb.append(')').toString();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            return String.format(Locale.ROOT, "%08x", value.hashCode());
        }
    }

    record MarkBox(String ref, int x, int y, int width, int height) {
    }

    record InspectedNode(
            String ref,
            String role,
            String name,
            String tag,
            String frame,
            String recommendedLocator,
            String selector,
            boolean hittable,
            List<String> badges) {
    }

    record InspectionBundle(
            String surface,
            String snapshotHash,
            List<InspectedNode> nodes,
            Map<String, McpSessionContext.ElementRefEntry> refEntries,
            String compactSummary) {
    }
}
