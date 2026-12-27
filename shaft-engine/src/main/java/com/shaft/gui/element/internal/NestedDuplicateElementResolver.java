package com.shaft.gui.element.internal;

import com.shaft.properties.internal.Properties;
import com.shaft.tools.io.internal.RuntimeGuiBridge;
import io.appium.java_client.AppiumDriver;
import org.openqa.selenium.Capabilities;
import org.openqa.selenium.Rectangle;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.WrapsDriver;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.annotation.Nullable;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Safely deduplicates proven nested mobile accessibility duplicates (such as iOS 26/27 Liquid Glass
 * {@code UIAlertController} wrappers emitting an {@code accessible="true"} node nested with one or
 * more {@code accessible="false"} nodes sharing the same semantic identity) before SHAFT throws
 * {@link com.shaft.gui.internal.exceptions.MultipleElementsFoundException}.
 *
 * <p>Fail-closed: returns {@link Optional#empty()} unless mobile-native execution is confirmed,
 * {@code deduplicateNestedMobileElements} is enabled, exactly one match reports
 * {@code accessible="true"}, every other match reports {@code accessible="false"} with matching
 * semantic identity ({@code name} or {@code label}), and every redundant match is proven nested
 * via bounding-box containment (tolerance &le; 2px) or direct XML hierarchy ancestor/descendant
 * verification when bounding rects are unavailable.
 */
final class NestedDuplicateElementResolver {
    private static final int CONTAINMENT_TOLERANCE_PX = 2;
    private static final int MAX_DRIVER_UNWRAP_DEPTH = 10;

    private record ElementSnapshot(
            WebElement element,
            boolean accessible,
            @Nullable String name,
            @Nullable String label,
            @Nullable Rectangle rect) {
    }

    private record PartitionedSnapshots(ElementSnapshot accessibleTarget, List<ElementSnapshot> redundants) {
    }

    private NestedDuplicateElementResolver() {
    }

    static Optional<WebElement> resolve(@Nullable WebDriver driver, @Nullable List<WebElement> elements) {
        if (!isEligibleForDeduplication(driver, elements)) {
            return Optional.empty();
        }
        try {
            PartitionedSnapshots partitioned = partitionSnapshots(elements);
            if (partitioned == null) {
                return Optional.empty();
            }
            return verifyNesting(driver, partitioned.accessibleTarget(), partitioned.redundants());
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private static boolean isEligibleForDeduplication(@Nullable WebDriver driver, @Nullable List<WebElement> elements) {
        return driver != null
                && elements != null
                && elements.size() >= 2
                && Properties.flags.deduplicateNestedMobileElements()
                && isMobileNativeDriver(driver);
    }

    @Nullable
    private static PartitionedSnapshots partitionSnapshots(List<WebElement> elements) {
        List<ElementSnapshot> redundants = new ArrayList<>(elements.size() - 1);
        ElementSnapshot accessibleTarget = null;
        for (WebElement element : elements) {
            ElementSnapshot snapshot = captureSnapshot(element);
            if (snapshot == null) {
                return null;
            }
            if (snapshot.accessible()) {
                if (accessibleTarget != null) {
                    return null;
                }
                accessibleTarget = snapshot;
            } else {
                redundants.add(snapshot);
            }
        }
        if (accessibleTarget == null || redundants.isEmpty()) {
            return null;
        }
        return new PartitionedSnapshots(accessibleTarget, redundants);
    }

    @Nullable
    private static ElementSnapshot captureSnapshot(@Nullable WebElement element) {
        if (element == null) {
            return null;
        }
        Boolean accessible = readAccessibleFlag(element);
        if (accessible == null) {
            return null;
        }
        String name = readTrimmedAttribute(element, "name");
        String label = readTrimmedAttribute(element, "label");
        Rectangle rect = readValidRect(element);
        return new ElementSnapshot(element, accessible, name, label, rect);
    }

    private static Optional<WebElement> verifyNesting(
            WebDriver driver, ElementSnapshot accessibleTarget, List<ElementSnapshot> redundants) {
        List<ElementSnapshot> xmlPendingRedundants = new ArrayList<>();
        for (ElementSnapshot redundant : redundants) {
            if (!hasMatchingSemanticIdentity(accessibleTarget, redundant)) {
                return Optional.empty();
            }
            if (!checkRectOrQueueXml(accessibleTarget, redundant, xmlPendingRedundants)) {
                return Optional.empty();
            }
        }
        if (!xmlPendingRedundants.isEmpty()
                && !verifyXmlHierarchyNesting(driver, accessibleTarget, xmlPendingRedundants)) {
            return Optional.empty();
        }
        return Optional.of(accessibleTarget.element());
    }

    private static boolean checkRectOrQueueXml(
            ElementSnapshot accessibleTarget, ElementSnapshot redundant, List<ElementSnapshot> xmlPendingRedundants) {
        if (accessibleTarget.rect() != null && redundant.rect() != null) {
            return isRectNested(accessibleTarget.rect(), redundant.rect());
        }
        xmlPendingRedundants.add(redundant);
        return true;
    }

    static boolean isMobileNativeDriver(@Nullable WebDriver driver) {
        WebDriver unwrapped = unwrapDriver(driver);
        if (!(unwrapped instanceof AppiumDriver appiumDriver)) {
            return false;
        }
        if (RuntimeGuiBridge.isMobileWebExecution()) {
            return false;
        }
        try {
            Capabilities capabilities = appiumDriver.getCapabilities();
            if (capabilities != null) {
                String browserName = capabilities.getBrowserName();
                if (browserName != null && !browserName.isBlank()) {
                    return false;
                }
            }
        } catch (RuntimeException ignored) {
            // Capabilities may be unavailable on mocked or custom AppiumDriver subclasses.
        }
        return !isMobileWebPropertyConfigured();
    }

    private static boolean isMobileWebPropertyConfigured() {
        String targetPlatform = Properties.platform.targetPlatform();
        boolean mobileTarget = "ios".equalsIgnoreCase(targetPlatform) || "android".equalsIgnoreCase(targetPlatform);
        return mobileTarget && !Properties.mobile.browserName().isBlank();
    }

    @Nullable
    private static WebDriver unwrapDriver(@Nullable WebDriver driver) {
        WebDriver current = driver;
        int depth = 0;
        while (current instanceof WrapsDriver wrapsDriver && depth < MAX_DRIVER_UNWRAP_DEPTH) {
            WebDriver next = wrapsDriver.getWrappedDriver();
            if (next == null || next == current) {
                break;
            }
            current = next;
            depth++;
        }
        return current;
    }

    @Nullable
    private static Boolean readAccessibleFlag(WebElement element) {
        String raw = element.getAttribute("accessible");
        if (raw == null) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(normalized)) {
            return Boolean.TRUE;
        }
        if ("false".equals(normalized)) {
            return Boolean.FALSE;
        }
        return null;
    }

    @Nullable
    private static String readTrimmedAttribute(WebElement element, String attributeName) {
        String raw = element.getAttribute(attributeName);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Nullable
    private static Rectangle readValidRect(WebElement element) {
        try {
            Rectangle rect = element.getRect();
            if (rect == null || rect.getWidth() <= 0 || rect.getHeight() <= 0) {
                return null;
            }
            return rect;
        } catch (ClassCastException | WebDriverException ignored) {
            return null;
        }
    }

    static boolean hasMatchingSemanticIdentity(ElementSnapshot target, ElementSnapshot candidate) {
        boolean nameBothPresent = target.name() != null && candidate.name() != null;
        boolean labelBothPresent = target.label() != null && candidate.label() != null;
        if (nameBothPresent && !target.name().equals(candidate.name())) {
            return false;
        }
        if (labelBothPresent && !target.label().equals(candidate.label())) {
            return false;
        }
        return (nameBothPresent && target.name().equals(candidate.name()))
                || (labelBothPresent && target.label().equals(candidate.label()));
    }

    static boolean isRectNested(Rectangle first, Rectangle second) {
        return rectContains(first, second) || rectContains(second, first);
    }

    private static boolean rectContains(Rectangle outer, Rectangle inner) {
        long outerLeft = outer.getX();
        long outerTop = outer.getY();
        long outerRight = outerLeft + outer.getWidth();
        long outerBottom = outerTop + outer.getHeight();
        long innerLeft = inner.getX();
        long innerTop = inner.getY();
        long innerRight = innerLeft + inner.getWidth();
        long innerBottom = innerTop + inner.getHeight();
        return innerLeft >= outerLeft - CONTAINMENT_TOLERANCE_PX
                && innerTop >= outerTop - CONTAINMENT_TOLERANCE_PX
                && innerRight <= outerRight + CONTAINMENT_TOLERANCE_PX
                && innerBottom <= outerBottom + CONTAINMENT_TOLERANCE_PX;
    }

    private static boolean verifyXmlHierarchyNesting(
            WebDriver driver,
            ElementSnapshot accessibleTarget,
            List<ElementSnapshot> xmlPendingRedundants) {
        String pageSource = driver.getPageSource();
        if (pageSource == null || pageSource.isBlank()) {
            return false;
        }
        Document document = parseSecureXml(pageSource);
        if (document == null) {
            return false;
        }
        List<Element> allNodes = collectDomElements(document);
        if (allNodes.isEmpty()) {
            return false;
        }

        List<Element> targetNodes = findMatchingDomNodes(
                allNodes,
                accessibleTarget,
                readOptionalAttribute(accessibleTarget.element(), "type"),
                readOptionalAttribute(accessibleTarget.element(), "UID"));
        if (targetNodes.size() != 1) {
            return false;
        }
        Element targetNode = targetNodes.getFirst();

        for (ElementSnapshot redundant : xmlPendingRedundants) {
            List<Element> redundantNodes = findMatchingDomNodes(
                    allNodes,
                    redundant,
                    readOptionalAttribute(redundant.element(), "type"),
                    readOptionalAttribute(redundant.element(), "UID"));
            redundantNodes.remove(targetNode);
            if (redundantNodes.isEmpty()) {
                return false;
            }
            for (Element candidateNode : redundantNodes) {
                if (!isAncestorOrDescendant(targetNode, candidateNode)) {
                    return false;
                }
            }
        }
        return true;
    }

    @Nullable
    private static String readOptionalAttribute(WebElement element, String attributeName) {
        try {
            return readTrimmedAttribute(element, attributeName);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    @Nullable
    private static Document parseSecureXml(String xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static List<Element> collectDomElements(Document document) {
        NodeList nodeList = document.getElementsByTagName("*");
        List<Element> elements = new ArrayList<>(nodeList.getLength());
        for (int i = 0; i < nodeList.getLength(); i++) {
            if (nodeList.item(i) instanceof Element element) {
                elements.add(element);
            }
        }
        return elements;
    }

    private static List<Element> findMatchingDomNodes(
            List<Element> allNodes,
            ElementSnapshot snapshot,
            @Nullable String expectedType,
            @Nullable String expectedUid) {
        List<Element> matches = new ArrayList<>();
        String expectedAccessible = snapshot.accessible() ? "true" : "false";
        for (Element node : allNodes) {
            if (domNodeMatchesSnapshot(node, snapshot, expectedAccessible, expectedType, expectedUid)) {
                matches.add(node);
            }
        }
        return matches;
    }

    private static boolean domNodeMatchesSnapshot(
            Element node,
            ElementSnapshot snapshot,
            String expectedAccessible,
            @Nullable String expectedType,
            @Nullable String expectedUid) {
        String nodeAccessible = trimToNull(node.getAttribute("accessible"));
        if (nodeAccessible == null || !expectedAccessible.equalsIgnoreCase(nodeAccessible)) {
            return false;
        }
        return matchesExpectedUid(node, expectedUid)
                && matchesExpectedType(node, expectedType)
                && matchesExpectedIdentity(node, snapshot);
    }

    private static boolean matchesExpectedUid(Element node, @Nullable String expectedUid) {
        if (expectedUid == null) {
            return true;
        }
        String nodeUid = trimToNull(node.getAttribute("UID"));
        return nodeUid == null || expectedUid.equals(nodeUid);
    }

    private static boolean matchesExpectedType(Element node, @Nullable String expectedType) {
        if (expectedType == null) {
            return true;
        }
        String nodeType = trimToNull(node.getAttribute("type"));
        return expectedType.equals(node.getTagName()) || expectedType.equals(nodeType);
    }

    private static boolean matchesExpectedIdentity(Element node, ElementSnapshot snapshot) {
        if (snapshot.name() != null && !snapshot.name().equals(trimToNull(node.getAttribute("name")))) {
            return false;
        }
        return snapshot.label() == null || snapshot.label().equals(trimToNull(node.getAttribute("label")));
    }

    private static boolean isAncestorOrDescendant(Element first, Element second) {
        return isAncestor(first, second) || isAncestor(second, first);
    }

    private static boolean isAncestor(Element possibleAncestor, Element node) {
        Node parent = node.getParentNode();
        while (parent != null) {
            if (parent == possibleAncestor) {
                return true;
            }
            parent = parent.getParentNode();
        }
        return false;
    }

    @Nullable
    private static String trimToNull(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
