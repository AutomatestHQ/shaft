package com.shaft.gui.element.internal;

import org.openqa.selenium.By;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.annotation.Nullable;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import javax.xml.xpath.XPathNodes;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Counts nodes in the current page-source document, including nodes whose
 * {@code displayed} attribute is {@code false}. {@code findElements} is not used.
 * Prefer {@link #parseSnapshot(String)} when evaluating multiple locators against
 * the same page source so the XML is parsed once.
 */
public final class PageSourcePresence {
    private PageSourcePresence() {
    }

    /**
     * Immutable view over a single parsed page-source XML document for batch presence queries.
     */
    public static final class Snapshot {
        private static final Snapshot EMPTY = new Snapshot(null);

        @Nullable
        private final Document document;

        private Snapshot(@Nullable Document document) {
            this.document = document;
        }

        /**
         * Returns {@code true} when the snapshot was created from {@code null} or blank page source.
         *
         * @return {@code true} if no XML document is present
         */
        public boolean isEmpty() {
            return document == null;
        }

        /**
         * Counts nodes matching {@code locator} in this pre-parsed document.
         *
         * @param locator an id, name, accessibility id, or xpath locator
         * @return match count, or {@code 0} when this snapshot is empty
         */
        public int count(By locator) {
            ParsedLocator parsed = parsedLocator(locator);
            if (document == null) {
                return 0;
            }
            return select(document, parsed);
        }

        /**
         * Returns {@code true} when at least one node matches {@code locator} in this snapshot.
         *
         * @param locator an id, name, accessibility id, or xpath locator
         * @return {@code true} when {@link #count(By)} is greater than zero
         */
        public boolean isPresent(By locator) {
            return count(locator) > 0;
        }

        /**
         * Counts matches for every locator in {@code locators}, preserving insertion order.
         *
         * @param locators ordered list of locators to evaluate against this single document
         * @return unmodifiable insertion-ordered map of locator to match count
         */
        public Map<By, Integer> countAll(List<By> locators) {
            if (locators == null) {
                throw new IllegalArgumentException("A locator list is required.");
            }
            Map<By, Integer> counts = new LinkedHashMap<>();
            for (By locator : locators) {
                counts.put(locator, count(locator));
            }
            return Collections.unmodifiableMap(counts);
        }

        /**
         * Returns every locator from {@code locators} whose match count is zero in this snapshot.
         *
         * @param locators ordered list of locators to evaluate against this single document
         * @return unmodifiable list of missing locators in input order
         */
        public List<By> missing(List<By> locators) {
            if (locators == null) {
                throw new IllegalArgumentException("A locator list is required.");
            }
            List<By> absent = new ArrayList<>();
            for (By locator : locators) {
                if (count(locator) == 0) {
                    absent.add(locator);
                }
            }
            return Collections.unmodifiableList(absent);
        }
    }

    /**
     * Parses {@code pageSource} once into a reusable {@link Snapshot}.
     *
     * @param pageSource the driver page source, or {@code null}/blank when the session has none
     * @return a reusable snapshot (empty when {@code pageSource} is {@code null} or blank)
     */
    public static Snapshot parseSnapshot(@Nullable String pageSource) {
        if (blank(pageSource)) {
            return Snapshot.EMPTY;
        }
        return new Snapshot(parse(pageSource));
    }

    /**
     * Counts matches for {@code locator} in {@code pageSource}.
     *
     * @param pageSource the driver page source, or blank when the session has none
     * @param locator    an id, name, accessibility id, or xpath locator
     * @return how many elements in {@code pageSource} match {@code locator}
     */
    public static int count(@Nullable String pageSource, By locator) {
        return parseSnapshot(pageSource).count(locator);
    }

    /**
     * Parses {@code pageSource} once and counts matches for every locator in {@code locators}.
     *
     * @param pageSource the driver page source, or {@code null}/blank when the session has none
     * @param locators   ordered list of locators to evaluate
     * @return unmodifiable insertion-ordered map of locator to match count
     */
    public static Map<By, Integer> countAll(@Nullable String pageSource, List<By> locators) {
        return parseSnapshot(pageSource).countAll(locators);
    }

    /**
     * Parses {@code pageSource} once and returns every locator in {@code locators} with zero matches.
     *
     * @param pageSource the driver page source, or {@code null}/blank when the session has none
     * @param locators   ordered list of locators to evaluate
     * @return unmodifiable list of missing locators in input order
     */
    public static List<By> missing(@Nullable String pageSource, List<By> locators) {
        return parseSnapshot(pageSource).missing(locators);
    }

    private static int select(Document document, ParsedLocator parsed) {
        if ("xpath".equals(parsed.strategy())) {
            return countXPath(document, parsed.value());
        }
        requireAttributeStrategy(parsed.strategy());
        return countAttributes(document, parsed.strategy(), parsed.value());
    }

    private static boolean blank(String pageSource) {
        return pageSource == null || pageSource.isBlank();
    }

    private static ParsedLocator parsedLocator(By locator) {
        if (locator == null) {
            throw new IllegalArgumentException("A locator is required.");
        }
        String text = locator.toString();
        int colon = text.indexOf(": ");
        if (colon < 0) {
            throw new IllegalArgumentException("Unsupported page-source locator: " + text);
        }
        String value = text.substring(colon + 2);
        if (value.isBlank()) {
            throw new IllegalArgumentException("A locator value is required.");
        }
        return new ParsedLocator(strategy(text.substring(0, colon)), value);
    }

    private static String strategy(String head) {
        int dot = head.lastIndexOf('.');
        return dot < 0 ? head : head.substring(dot + 1);
    }

    private static void requireAttributeStrategy(String strategy) {
        if ("id".equals(strategy) || "accessibilityId".equals(strategy) || "name".equals(strategy)) {
            return;
        }
        throw new IllegalArgumentException("Unsupported page-source locator strategy: " + strategy);
    }

    private record ParsedLocator(String strategy, String value) {
    }

    private static int countAttributes(Document document, String strategy, String value) {
        NodeList nodes = document.getElementsByTagName("*");
        int count = 0;
        for (int index = 0; index < nodes.getLength(); index++) {
            Node node = nodes.item(index);
            if (node instanceof Element element && matches(element, strategy, value)) {
                count++;
            }
        }
        return count;
    }

    private static boolean matches(Element element, String strategy, String value) {
        if ("id".equals(strategy)) {
            return idMatches(element, value);
        }
        if ("accessibilityId".equals(strategy)) {
            return accessibilityMatches(element, value);
        }
        return nameMatches(element, value);
    }

    private static boolean idMatches(Element element, String value) {
        return value.equals(element.getAttribute("id")) || resourceIdMatches(element, value);
    }

    private static boolean accessibilityMatches(Element element, String value) {
        return value.equals(element.getAttribute("content-desc")) || resourceIdMatches(element, value);
    }

    private static boolean nameMatches(Element element, String value) {
        return value.equals(element.getAttribute("name"))
                || value.equals(element.getAttribute("text"))
                || value.equals(element.getAttribute("content-desc"));
    }

    private static boolean resourceIdMatches(Element element, String value) {
        String resourceId = element.getAttribute("resource-id");
        if (resourceId.isEmpty()) {
            return false;
        }
        if (resourceId.equals(value)) {
            return true;
        }
        return !value.contains("/") && resourceId.endsWith("/" + value);
    }

    static int xpathNodeCount(@Nullable XPathNodes nodes) {
        if (nodes == null) {
            throw new IllegalArgumentException("Page-source xpath evaluation returned no result.");
        }
        return nodes.size();
    }

    private static int countXPath(Document document, String expression) {
        // JDK 25 documents do not implement org.w3c.dom.xpath.XPathEvaluator.
        // evaluateExpression is not a FindSecBugs XPath sink; evaluate and compile are.
        try {
            XPathNodes nodes = XPathFactory.newInstance().newXPath()
                    .evaluateExpression(expression, document, XPathNodes.class);
            return xpathNodeCount(nodes);
        } catch (XPathExpressionException invalid) {
            throw new IllegalArgumentException("Page-source xpath is not valid.", invalid);
        }
    }

    private static Document parse(String pageSource) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(new InputSource(new StringReader(pageSource)));
        } catch (ParserConfigurationException | SAXException | IOException invalid) {
            throw new IllegalArgumentException("Page source is not XML.", invalid);
        }
    }
}
