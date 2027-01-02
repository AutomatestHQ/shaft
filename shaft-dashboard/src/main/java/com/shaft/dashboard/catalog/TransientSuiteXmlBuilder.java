package com.shaft.dashboard.catalog;

import com.shaft.dashboard.internal.DashboardRunValidator;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Generates transient TestNG XML suites safely under {@code target/shaft-dashboard/suites/}
 * for multi-select group, tag, or class executions without ever polluting {@code src/test/resources/}.
 */
public final class TransientSuiteXmlBuilder {

    /** Relative directory under repoRoot for generated transient TestNG suite XML files. */
    public static final String TRANSIENT_SUITES_REL = "target/shaft-dashboard/suites";

    private static final Pattern CAMEL_LOWER_TO_UPPER = Pattern.compile("([a-z0-9])([A-Z])");
    private static final Pattern CAMEL_ACRONYM_SPLIT = Pattern.compile("([A-Z]+)([A-Z][a-z])");

    private TransientSuiteXmlBuilder() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Writes a transient TestNG XML file combining {@code groups}, {@code classes}, and {@code parameters}
     * inside {@code target/shaft-dashboard/suites/} and returns its repository-relative path.
     *
     * @param repoRoot   repository root
     * @param suiteName  TestNG suite name
     * @param groups     optional included TestNG group names
     * @param classes    optional included FQCNs
     * @param parameters optional TestNG suite {@code <parameter>} entries
     * @return relative path under {@code target/shaft-dashboard/suites/}
     * @throws IOException if writing fails
     */
    public static String writeTransientSuite(
            Path repoRoot,
            String suiteName,
            List<String> groups,
            List<String> classes,
            Map<String, String> parameters) throws IOException {
        return writeTransientSuite(repoRoot, suiteName, groups, classes, List.of(), parameters);
    }

    /**
     * Writes a transient TestNG XML file combining {@code groups}, {@code classes}, optional
     * {@code methods}, and {@code parameters} inside {@code target/shaft-dashboard/suites/}.
     */
    public static String writeTransientSuite(
            Path repoRoot,
            String suiteName,
            List<String> groups,
            List<String> classes,
            List<String> methods,
            Map<String, String> parameters) throws IOException {
        String xml = renderXml(suiteName, groups, classes, methods, parameters);
        return writeRenderedSuite(repoRoot, xml);
    }

    /**
     * Writes an already-rendered transient TestNG XML document under {@code target/shaft-dashboard/suites/}
     * and returns its repository-relative path.
     *
     * @param repoRoot    repository root
     * @param renderedXml serialized TestNG suite XML
     * @return relative path under {@code target/shaft-dashboard/suites/}
     * @throws IOException if writing fails
     */
    public static String writeRenderedSuite(Path repoRoot, String renderedXml) throws IOException {
        Path realRoot = repoRoot.toAbsolutePath().normalize().toRealPath();
        Path target = allocateTransientFile(realRoot);
        Files.writeString(target, renderedXml, StandardCharsets.UTF_8);
        return realRoot.relativize(target).toString().replace('\\', '/');
    }

    /**
     * Pure in-memory transformation of an existing TestNG suite XML using an XXE-hardened DOM parser.
     * Writes zero files to disk.
     *
     * @param repoRoot        repository root
     * @param sourceSuiteRel  repository-relative path to source TestNG suite XML
     * @param suiteParameters optional {@code <parameter>} entries upserted on {@code <suite>}
     * @param testParameters  optional {@code <parameter>} entries upserted on every kept {@code <test>}
     * @param testFilters     optional filters keeping only matching {@code <test>} nodes
     * @param includeGroups   optional TestNG groups upserted as {@code <include>} inside kept {@code <test>} nodes
     * @param excludeGroups   optional TestNG groups upserted as {@code <exclude>} inside kept {@code <test>} nodes
     * @return transformed TestNG suite XML string
     * @throws IOException if reading the source suite fails
     */
    public static String renderTransformedSuite(
            Path repoRoot,
            String sourceSuiteRel,
            @Nullable Map<String, String> suiteParameters,
            @Nullable Map<String, String> testParameters,
            @Nullable Map<String, String> testFilters,
            @Nullable List<String> includeGroups,
            @Nullable List<String> excludeGroups) throws IOException {
        Path realSource = resolveSafeSourceSuite(repoRoot, sourceSuiteRel);
        Map<String, String> safeSuiteParams = nonNullMap(suiteParameters);
        Map<String, String> safeTestParams = nonNullMap(testParameters);
        Map<String, String> safeFilters = nonNullMap(testFilters);
        List<String> safeIncludes = nonNullList(includeGroups);
        List<String> safeExcludes = nonNullList(excludeGroups);
        validateGroupNames(safeIncludes);
        validateGroupNames(safeExcludes);
        try {
            Document doc = parseHardenedXml(realSource);
            Element root = requireSuiteRoot(doc, sourceSuiteRel);
            upsertParameters(doc, root, safeSuiteParams);
            List<Element> keptTests = filterTestNodes(root, safeFilters);
            applyTestTransforms(doc, keptTests, safeTestParams, safeIncludes, safeExcludes);
            return serializeXml(doc);
        } catch (ParserConfigurationException | SAXException | TransformerException e) {
            throw new IllegalArgumentException("Failed to transform suite XML: " + e.getMessage(), e);
        }
    }

    private static Path resolveSafeSourceSuite(Path repoRoot, @Nullable String sourceSuiteRel) throws IOException {
        if (sourceSuiteRel == null || isUnsafeSourceSuiteRel(sourceSuiteRel)) {
            throw new SecurityException("Invalid source suite XML: " + sourceSuiteRel);
        }
        Path normRoot = repoRoot.toAbsolutePath().normalize();
        Path realRoot = normRoot.toRealPath();
        Path source = normRoot.resolve(sourceSuiteRel).normalize();
        if (!isValidSourceSuiteFile(normRoot, source)) {
            throw new SecurityException("Invalid source suite XML: " + sourceSuiteRel);
        }
        Path realSource = source.toRealPath();
        if (!realSource.startsWith(realRoot) || !Files.isRegularFile(realSource)) {
            throw new SecurityException("Source suite XML escapes repository root: " + sourceSuiteRel);
        }
        return realSource;
    }

    private static boolean isUnsafeSourceSuiteRel(String sourceSuiteRel) {
        return sourceSuiteRel.isBlank()
                || sourceSuiteRel.contains("..")
                || sourceSuiteRel.contains("\\")
                || sourceSuiteRel.indexOf('\0') >= 0;
    }

    private static boolean isValidSourceSuiteFile(Path normRoot, Path source) {
        return source.startsWith(normRoot)
                && !Files.isSymbolicLink(source)
                && Files.isRegularFile(source);
    }

    private static Element requireSuiteRoot(Document doc, String sourceSuiteRel) {
        Element root = doc.getDocumentElement();
        if (root == null || !"suite".equalsIgnoreCase(root.getTagName())) {
            throw new IllegalArgumentException("Suite XML root element must be <suite>: " + sourceSuiteRel);
        }
        return root;
    }

    private static void applyTestTransforms(
            Document doc,
            List<Element> keptTests,
            Map<String, String> testParams,
            List<String> includeGroups,
            List<String> excludeGroups) {
        boolean hasGroupChanges = !includeGroups.isEmpty() || !excludeGroups.isEmpty();
        for (Element testEl : keptTests) {
            upsertParameters(doc, testEl, testParams);
            if (hasGroupChanges) {
                upsertTestGroups(doc, testEl, includeGroups, excludeGroups);
            }
        }
    }

    private static Map<String, String> nonNullMap(@Nullable Map<String, String> map) {
        return map != null ? map : Map.of();
    }

    private static List<String> nonNullList(@Nullable List<String> list) {
        return list != null ? list : List.of();
    }

    /**
     * Non-destructively clones an existing TestNG suite XML into {@code target/shaft-dashboard/suites/}
     * with injected or overridden {@code <parameter>} entries using an XXE-hardened DOM parser.
     */
    public static String transformExistingSuite(
            Path repoRoot,
            String sourceSuiteRel,
            Map<String, String> parameters) throws IOException {
        return transformExistingSuite(repoRoot, sourceSuiteRel, parameters, Map.of(), Map.of(), List.of(), List.of());
    }

    /**
     * Non-destructively clones and transforms an existing TestNG suite XML into
     * {@code target/shaft-dashboard/suites/} with suite parameters, test parameters, test filters,
     * and include/exclude groups.
     */
    public static String transformExistingSuite(
            Path repoRoot,
            String sourceSuiteRel,
            @Nullable Map<String, String> suiteParameters,
            @Nullable Map<String, String> testParameters,
            @Nullable Map<String, String> testFilters,
            @Nullable List<String> includeGroups,
            @Nullable List<String> excludeGroups) throws IOException {
        String rendered = renderTransformedSuite(
                repoRoot, sourceSuiteRel, suiteParameters, testParameters, testFilters, includeGroups, excludeGroups);
        return writeRenderedSuite(repoRoot, rendered);
    }

    private static Path allocateTransientFile(Path normRoot) throws IOException {
        Path realRoot = normRoot.toRealPath();
        Path suitesDir = realRoot.resolve(TRANSIENT_SUITES_REL).normalize();
        if (!suitesDir.startsWith(realRoot)) {
            throw new SecurityException("Transient suites directory escapes repository root");
        }
        Files.createDirectories(suitesDir);
        Path realSuitesDir = suitesDir.toRealPath();
        if (!realSuitesDir.startsWith(realRoot)) {
            throw new SecurityException("Transient suites directory escapes repository root via symlink");
        }
        String fileName = "suite-" + UUID.randomUUID().toString().substring(0, 8) + ".xml";
        Path target = realSuitesDir.resolve(fileName).normalize();
        if (!target.startsWith(realSuitesDir) || !realSuitesDir.equals(target.getParent())) {
            throw new SecurityException("Transient suite path escapes " + TRANSIENT_SUITES_REL);
        }
        return target;
    }

    private static Document parseHardenedXml(Path source)
            throws ParserConfigurationException, SAXException, IOException {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
        dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        dbf.setXIncludeAware(false);
        dbf.setExpandEntityReferences(false);
        DocumentBuilder builder = dbf.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> new org.xml.sax.InputSource(new java.io.StringReader("")));
        return builder.parse(source.toFile());
    }

    private static void validateGroupNames(List<String> groups) {
        for (String g : groups) {
            if (g == null || !DashboardRunValidator.SAFE_TOKEN.matcher(g).matches()) {
                throw new IllegalArgumentException("Invalid TestNG group name: " + g);
            }
        }
    }

    private static List<Element> filterTestNodes(Element suite, Map<String, String> testFilters) {
        List<Element> tests = new ArrayList<>();
        NodeList children = suite.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && "test".equalsIgnoreCase(el.getTagName())) {
                tests.add(el);
            }
        }
        for (String key : testFilters.keySet()) {
            if (key != null && !key.isBlank() && !DashboardRunValidator.SAFE_TOKEN.matcher(key).matches()) {
                throw new IllegalArgumentException("Invalid testFilter parameter name: " + key);
            }
        }
        List<Element> kept = new ArrayList<>(tests.size());
        for (Element testEl : tests) {
            if (matchesAllTestFilters(testEl, testFilters)) {
                kept.add(testEl);
            } else {
                suite.removeChild(testEl);
            }
        }
        return kept;
    }

    private static boolean matchesAllTestFilters(Element testEl, Map<String, String> testFilters) {
        if (testFilters.isEmpty()) {
            return true;
        }
        String testName = testEl.getAttribute("name");
        for (Map.Entry<String, String> filter : testFilters.entrySet()) {
            String rawVal = filter.getValue();
            if (rawVal == null || rawVal.isBlank()) {
                continue;
            }
            String trimmedVal = rawVal.trim();
            if ("both".equalsIgnoreCase(trimmedVal) || "all".equalsIgnoreCase(trimmedVal)) {
                continue;
            }
            String paramName = filter.getKey() == null ? "" : filter.getKey().trim();
            if (!matchesSingleTestFilter(testEl, testName, paramName, trimmedVal)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesSingleTestFilter(
            Element testEl, String testName, String paramName, String expectedVal) {
        if (!paramName.isEmpty()) {
            List<String> declaredValues = findChildParameterValues(testEl, paramName);
            if (!declaredValues.isEmpty()) {
                for (String declared : declaredValues) {
                    if (expectedVal.equalsIgnoreCase(declared)) {
                        return true;
                    }
                }
                return false;
            }
        }
        return matchesTestNameToken(testName, expectedVal);
    }

    private static List<String> findChildParameterValues(Element testEl, String paramName) {
        List<String> values = new ArrayList<>();
        NodeList children = testEl.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && "parameter".equalsIgnoreCase(el.getTagName())) {
                if (paramName.equalsIgnoreCase(el.getAttribute("name"))) {
                    values.add(el.getAttribute("value").trim());
                }
            }
        }
        return values;
    }

    private static boolean matchesTestNameToken(String testName, String expectedVal) {
        String trimmedName = testName.trim();
        if (trimmedName.isEmpty()) {
            return false;
        }
        if (trimmedName.equalsIgnoreCase(expectedVal)) {
            return true;
        }
        Pattern boundary = Pattern.compile(
                "(?i)(?:^|[^A-Za-z0-9])" + Pattern.quote(expectedVal) + "(?:$|[^A-Za-z0-9])");
        if (boundary.matcher(trimmedName).find()) {
            return true;
        }
        String camelSpaced = CAMEL_ACRONYM_SPLIT.matcher(
                CAMEL_LOWER_TO_UPPER.matcher(trimmedName).replaceAll("$1 $2")).replaceAll("$1 $2");
        return boundary.matcher(camelSpaced).find();
    }

    private static void upsertParameters(Document doc, Element parent, Map<String, String> parameters) {
        if (parameters.isEmpty()) {
            return;
        }
        Map<String, Element> existing = new LinkedHashMap<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && "parameter".equalsIgnoreCase(el.getTagName())) {
                existing.put(el.getAttribute("name"), el);
            }
        }
        for (Map.Entry<String, String> entry : parameters.entrySet()) {
            String key = entry.getKey();
            if (key == null || !DashboardRunValidator.SAFE_TOKEN.matcher(key).matches()) {
                throw new IllegalArgumentException("Invalid parameter name: " + key);
            }
            Element paramEl = existing.get(key);
            if (paramEl == null) {
                paramEl = doc.createElement("parameter");
                paramEl.setAttribute("name", key);
                parent.insertBefore(paramEl, parent.getFirstChild());
                existing.put(key, paramEl);
            }
            paramEl.setAttribute("value", entry.getValue() == null ? "" : entry.getValue());
        }
    }

    private static void upsertTestGroups(
            Document doc, Element testEl, List<String> includeGroups, List<String> excludeGroups) {
        Element groupsEl = findDirectChild(testEl, "groups");
        if (groupsEl == null) {
            groupsEl = doc.createElement("groups");
            Node insertBefore = findFirstOf(testEl, "packages", "classes");
            if (insertBefore != null) {
                testEl.insertBefore(groupsEl, insertBefore);
            } else {
                testEl.appendChild(groupsEl);
            }
        }
        Element runEl = findDirectChild(groupsEl, "run");
        if (runEl == null) {
            runEl = doc.createElement("run");
            groupsEl.appendChild(runEl);
        }
        upsertGroupDirectives(doc, runEl, "include", includeGroups);
        upsertGroupDirectives(doc, runEl, "exclude", excludeGroups);
    }

    private static void upsertGroupDirectives(
            Document doc, Element runEl, String tagName, List<String> groupNames) {
        Set<String> existing = new LinkedHashSet<>();
        NodeList children = runEl.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && tagName.equalsIgnoreCase(el.getTagName())) {
                existing.add(el.getAttribute("name"));
            }
        }
        for (String g : groupNames) {
            if (existing.add(g)) {
                Element node = doc.createElement(tagName);
                node.setAttribute("name", g);
                runEl.appendChild(node);
            }
        }
    }

    private static @Nullable Element findDirectChild(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && tagName.equalsIgnoreCase(el.getTagName())) {
                return el;
            }
        }
        return null;
    }

    private static @Nullable Node findFirstOf(Element parent, String... tagNames) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el) {
                for (String t : tagNames) {
                    if (t.equalsIgnoreCase(el.getTagName())) {
                        return el;
                    }
                }
            }
        }
        return null;
    }

    private static String serializeXml(Document doc) throws TransformerException {
        TransformerFactory tf = TransformerFactory.newInstance();
        tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        Transformer t = tf.newTransformer();
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        t.setOutputProperty(OutputKeys.INDENT, "yes");
        t.setOutputProperty(OutputKeys.DOCTYPE_SYSTEM, "https://testng.org/testng-1.0.dtd");
        StringWriter sw = new StringWriter();
        t.transform(new DOMSource(doc), new StreamResult(sw));
        return sw.toString();
    }

    /**
     * Renders a TestNG XML suite document using {@link XMLStreamWriter} so all attribute values are safely escaped.
     */
    public static String renderXml(
            String suiteName,
            List<String> groups,
            List<String> classes,
            Map<String, String> parameters) {
        return renderXml(suiteName, groups, List.of(), classes, List.of(), parameters, Map.of());
    }

    /**
     * Renders a TestNG XML suite document with optional class-method includes.
     */
    public static String renderXml(
            String suiteName,
            List<String> groups,
            List<String> classes,
            List<String> methods,
            Map<String, String> parameters) {
        return renderXml(suiteName, groups, List.of(), classes, methods, parameters, Map.of());
    }

    /**
     * Renders a TestNG XML suite document with include/exclude groups, classes, methods,
     * suite-level parameters, and test-level parameters.
     */
    public static String renderXml(
            String suiteName,
            List<String> includeGroups,
            List<String> excludeGroups,
            List<String> classes,
            List<String> methods,
            Map<String, String> suiteParameters,
            Map<String, String> testParameters) {
        String safeName = suiteName.isBlank() ? "SHAFT Transient Suite" : suiteName.trim();
        StringWriter sw = new StringWriter();
        try {
            XMLOutputFactory factory = XMLOutputFactory.newInstance();
            XMLStreamWriter xw = factory.createXMLStreamWriter(sw);
            xw.writeStartDocument("UTF-8", "1.0");
            xw.writeCharacters("\n");
            xw.writeDTD("<!DOCTYPE suite SYSTEM \"https://testng.org/testng-1.0.dtd\">");
            xw.writeCharacters("\n");
            xw.writeStartElement("suite");
            xw.writeAttribute("name", safeName);
            xw.writeCharacters("\n");

            writeStreamParameters(xw, suiteParameters, "  ");

            xw.writeCharacters("  ");
            xw.writeStartElement("test");
            xw.writeAttribute("name", "DashboardSelection");
            xw.writeCharacters("\n");

            writeStreamParameters(xw, testParameters, "    ");
            if (!includeGroups.isEmpty() || !excludeGroups.isEmpty()) {
                writeGroupsBlock(xw, includeGroups, excludeGroups);
            }
            writeClassesOrPackages(xw, classes, methods);

            xw.writeCharacters("  ");
            xw.writeEndElement();
            xw.writeCharacters("\n");
            xw.writeEndElement();
            xw.writeCharacters("\n");
            xw.writeEndDocument();
            xw.flush();
            xw.close();
            return sw.toString();
        } catch (XMLStreamException e) {
            throw new IllegalStateException("Failed to serialize transient TestNG XML", e);
        }
    }

    private static void writeStreamParameters(
            XMLStreamWriter xw, Map<String, String> parameters, String indent) throws XMLStreamException {
        for (Map.Entry<String, String> p : parameters.entrySet()) {
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(p.getKey()).matches()) {
                throw new IllegalArgumentException("Invalid parameter name: " + p.getKey());
            }
            xw.writeCharacters(indent);
            xw.writeEmptyElement("parameter");
            xw.writeAttribute("name", p.getKey());
            xw.writeAttribute("value", p.getValue());
            xw.writeCharacters("\n");
        }
    }

    private static void writeGroupsBlock(
            XMLStreamWriter xw, List<String> includeGroups, List<String> excludeGroups) throws XMLStreamException {
        xw.writeCharacters("    ");
        xw.writeStartElement("groups");
        xw.writeStartElement("run");
        xw.writeCharacters("\n");
        for (String g : includeGroups) {
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(g).matches()) {
                throw new IllegalArgumentException("Invalid TestNG group name: " + g);
            }
            xw.writeCharacters("      ");
            xw.writeEmptyElement("include");
            xw.writeAttribute("name", g);
            xw.writeCharacters("\n");
        }
        for (String g : excludeGroups) {
            if (!DashboardRunValidator.SAFE_TOKEN.matcher(g).matches()) {
                throw new IllegalArgumentException("Invalid TestNG group name: " + g);
            }
            xw.writeCharacters("      ");
            xw.writeEmptyElement("exclude");
            xw.writeAttribute("name", g);
            xw.writeCharacters("\n");
        }
        xw.writeCharacters("    ");
        xw.writeEndElement();
        xw.writeEndElement();
        xw.writeCharacters("\n");
    }

    private static void writeClassesOrPackages(
            XMLStreamWriter xw, List<String> classes, List<String> methods) throws XMLStreamException {
        if (classes.isEmpty()) {
            writeDefaultPackages(xw);
            return;
        }
        xw.writeCharacters("    ");
        xw.writeStartElement("classes");
        xw.writeCharacters("\n");
        for (int idx = 0; idx < classes.size(); idx++) {
            writeClassEntry(xw, classes.get(idx), idx == 0 ? methods : List.of());
        }
        xw.writeCharacters("    ");
        xw.writeEndElement();
        xw.writeCharacters("\n");
    }

    private static void writeDefaultPackages(XMLStreamWriter xw) throws XMLStreamException {
        xw.writeCharacters("    ");
        xw.writeStartElement("packages");
        xw.writeEmptyElement("package");
        xw.writeAttribute("name", ".*");
        xw.writeEndElement();
        xw.writeCharacters("\n");
    }

    private static void writeClassEntry(
            XMLStreamWriter xw, String className, List<String> methods) throws XMLStreamException {
        if (!DashboardRunValidator.SAFE_CLASS.matcher(className).matches()) {
            throw new IllegalArgumentException("Invalid TestNG class name: " + className);
        }
        xw.writeCharacters("      ");
        if (methods.isEmpty()) {
            xw.writeEmptyElement("class");
            xw.writeAttribute("name", className);
            xw.writeCharacters("\n");
            return;
        }
        xw.writeStartElement("class");
        xw.writeAttribute("name", className);
        writeClassMethods(xw, methods);
        xw.writeCharacters("\n      ");
        xw.writeEndElement();
        xw.writeCharacters("\n");
    }

    private static void writeClassMethods(XMLStreamWriter xw, List<String> methods) throws XMLStreamException {
        xw.writeCharacters("\n        ");
        xw.writeStartElement("methods");
        xw.writeCharacters("\n");
        for (String m : methods) {
            if (!DashboardRunValidator.SAFE_METHOD.matcher(m).matches()) {
                throw new IllegalArgumentException("Invalid TestNG method name: " + m);
            }
            xw.writeCharacters("          ");
            xw.writeEmptyElement("include");
            xw.writeAttribute("name", m);
            xw.writeCharacters("\n");
        }
        xw.writeCharacters("        ");
        xw.writeEndElement();
    }
}
