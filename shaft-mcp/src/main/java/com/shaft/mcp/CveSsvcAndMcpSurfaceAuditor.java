package com.shaft.mcp;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Pure-JDK 17 Maven/SBOM CVE risk, CISA KEV/SSVC v2 gate, pin-hold waiver
 * evaluator, and MCP {@code manifest://tool-hash} surface auditor for {@code shaft-mcp}.
 *
 * <p>Clean-room implementation (+0 Maven dependencies; pin-holds {@code #7423} and
 * {@code #7751} untouched).
 */
public final class CveSsvcAndMcpSurfaceAuditor {

    private static final int MAX_POM_CHARS = 1_048_576;
    private static final int MAX_PROP_PASSES = 8;
    private static final int MAX_RESOLVED_VALUE_CHARS = 4_096;
    private static final double KEV_OVERRIDE_MIN_SCORE = 76.0;
    private static final String MANIFEST_PREFIX = "manifest://tool-hash:";
    private static final Pattern PROP_REF = Pattern.compile("\\$\\{([^${}]+)}");

    static final ErrorHandler STRICT_SILENT_ERROR_HANDLER = new ErrorHandler() {
        @Override
        public void warning(SAXParseException exception) {
            // Suppress stderr noise during stdio MCP parsing.
        }

        @Override
        public void error(SAXParseException exception) throws SAXException {
            throw exception;
        }

        @Override
        public void fatalError(SAXParseException exception) throws SAXException {
            throw exception;
        }
    };

    /** Normalized vulnerability severity tier derived from composite risk and KEV status. */
    public enum Severity {
        CRITICAL,
        HIGH,
        MEDIUM,
        LOW
    }

    /** CISA SSVC v2 stakeholder action decision. */
    public enum SsvcDecision {
        ACT("Act"),
        ATTEND("Attend"),
        TRACK_STAR("Track*"),
        TRACK("Track");

        private final String label;

        SsvcDecision(String label) {
            this.label = label;
        }

        /** Returns the canonical SSVC v2 display label. */
        public String label() {
            return label;
        }
    }

    /** Observed exploitation maturity state for SSVC v2 evaluation. */
    public enum Exploitation {
        ACTIVE,
        POC,
        NONE
    }

    /** Technical impact severity for SSVC v2 evaluation. */
    public enum TechnicalImpact {
        TOTAL,
        PARTIAL
    }

    /** Asset mission prevalence tier for SSVC v2 evaluation. */
    public enum MissionPrevalence {
        ESSENTIAL,
        SUPPORT,
        MINIMAL
    }

    /** Evaluation state of a dated pin-hold waiver. */
    public enum WaiverStatus {
        WAIVER_ACTIVE,
        WAIVER_EXPIRED,
        NO_WAIVER
    }

    /** Maven coordinate tuple rendered as a {@code pkg:maven/...} PURL. */
    public record PurlEntry(String groupId, String artifactId, String version, String scope) {
        /** Validates that {@code groupId} and {@code artifactId} are non-null and non-blank. */
        public PurlEntry {
            if (groupId == null || groupId.isBlank() || artifactId == null || artifactId.isBlank()) {
                throw new IllegalArgumentException("groupId and artifactId must not be null or blank");
            }
            groupId = groupId.trim();
            artifactId = artifactId.trim();
            version = version == null ? "" : version.trim();
            scope = (scope == null || scope.isBlank()) ? "compile" : scope.trim();
        }

        /** Formats this coordinate as a canonical {@code pkg:maven/<groupId>/<artifactId>@<version>} URI. */
        public String toPurl() {
            String ver = version.isEmpty() ? "UNKNOWN" : version;
            return "pkg:maven/" + groupId + "/" + artifactId + "@" + ver;
        }
    }

    /** Composite CVE risk score, resulting severity tier, and KEV override flag. */
    public record RiskScoreResult(double score, Severity severity, boolean kevOverrideApplied) {}

    /** Dated upstream pin-hold waiver record (for example {@code #7423} or {@code #7751}). */
    public record PinHoldWaiver(String issueRef, String purl, LocalDate expiresOn) {}

    /** Descriptor of an exposed MCP tool checked for risk annotations and manifest drift. */
    public record McpToolSpec(
            String name,
            String description,
            String inputSchemaJson,
            Boolean readOnlyHint,
            Boolean destructiveHint) {}

    /** Immutable result of auditing an MCP tool surface and its canonical manifest digest. */
    public record McpSurfaceAuditResult(
            String manifestHashUri,
            boolean compliant,
            List<String> findings) {
        /** Defensively copies {@code findings} into an immutable list. */
        public McpSurfaceAuditResult {
            findings = findings == null ? List.of() : List.copyOf(findings);
        }
    }

    private CveSsvcAndMcpSurfaceAuditor() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * XXE-hardened Maven {@code pom.xml} parser extracting deterministic, sorted
     * {@code pkg:maven/<groupId>/<artifactId>@<version>} PURL entries from direct
     * {@code <project>/<dependencies>/<dependency>} elements only.
     */
    public static List<PurlEntry> extractMavenPurls(String pomXml) {
        Objects.requireNonNull(pomXml, "pomXml must not be null");
        if (pomXml.length() > MAX_POM_CHARS) {
            throw new IllegalArgumentException("INVALID_POM_XML: exceeds max size " + MAX_POM_CHARS);
        }
        try {
            Document doc = parseHardenedXml(pomXml);
            Element projectEl = doc.getDocumentElement();
            if (projectEl == null || !"project".equals(projectEl.getTagName())) {
                throw new IllegalArgumentException("INVALID_POM_XML: root element must be project");
            }
            Map<String, String> properties = readProperties(projectEl);
            List<PurlEntry> entries = parseDependencies(projectEl, properties);
            entries.sort(Comparator.comparing(PurlEntry::toPurl).thenComparing(PurlEntry::scope));
            return List.copyOf(entries);
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("XML_PARSER_HARDENING_FAILED: " + e.getMessage(), e);
        } catch (SAXException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            String upper = msg.toUpperCase(Locale.ROOT);
            if (upper.contains("DOCTYPE IS DISALLOWED")
                    || upper.contains("DISALLOW-DOCTYPE-DECL")
                    || upper.contains("EXTERNAL ENTITY")
                    || upper.contains("UNDECLARED ENTITY")) {
                throw new IllegalArgumentException("XXE_REJECTED: DOCTYPE/ENTITY declarations forbidden", e);
            }
            throw new IllegalArgumentException("INVALID_POM_XML: " + msg, e);
        } catch (IOException e) {
            throw new IllegalArgumentException("INVALID_POM_XML: " + e.getMessage(), e);
        }
    }

    /**
     * Composite risk score: {@code 0.20*CVSS + 0.35*EPSS + 0.30*KEV + 0.15*PoC}
     * normalized to {@code [0, 100]}. Active CISA KEV forces score {@code >= 76.0}
     * and {@link Severity#CRITICAL}.
     */
    public static RiskScoreResult computeCompositeRisk(
            double cvssBase,
            double epssProbability,
            boolean inKev,
            boolean hasPublicPoc) {
        double cvssNorm = clamp(cvssBase, 0.0, 10.0) * 10.0;
        double epssNorm = clamp(epssProbability, 0.0, 1.0) * 100.0;
        double kevNorm = inKev ? 100.0 : 0.0;
        double pocNorm = hasPublicPoc ? 100.0 : 0.0;

        double raw = (0.20 * cvssNorm) + (0.35 * epssNorm) + (0.30 * kevNorm) + (0.15 * pocNorm);
        boolean overrideApplied = inKev && raw < KEV_OVERRIDE_MIN_SCORE;
        double finalScore = Math.round((overrideApplied ? KEV_OVERRIDE_MIN_SCORE : raw) * 100.0) / 100.0;
        Severity severity = classifySeverity(inKev, finalScore);
        return new RiskScoreResult(finalScore, severity, overrideApplied);
    }

    /** Deterministic CISA SSVC v2 stakeholder decision tree. */
    public static SsvcDecision evaluateSsvcV2(
            Exploitation exploitation,
            boolean automatable,
            TechnicalImpact impact,
            MissionPrevalence prevalence) {
        Objects.requireNonNull(exploitation, "exploitation must not be null");
        Objects.requireNonNull(impact, "impact must not be null");
        Objects.requireNonNull(prevalence, "prevalence must not be null");

        if (exploitation == Exploitation.ACTIVE) {
            if (automatable || impact == TechnicalImpact.TOTAL) {
                return SsvcDecision.ACT;
            }
            return prevalence == MissionPrevalence.MINIMAL ? SsvcDecision.ATTEND : SsvcDecision.ACT;
        }
        if (exploitation == Exploitation.POC) {
            return evaluatePocSsvc(automatable, impact, prevalence);
        }
        if (automatable && impact == TechnicalImpact.TOTAL && prevalence == MissionPrevalence.ESSENTIAL) {
            return SsvcDecision.TRACK_STAR;
        }
        return SsvcDecision.TRACK;
    }

    /** Evaluates a dated pin-hold waiver (for example {@code #7423} or {@code #7751}) against {@code asOf}. */
    public static WaiverStatus evaluateWaiver(PinHoldWaiver waiver, LocalDate asOf) {
        Objects.requireNonNull(asOf, "asOf must not be null");
        if (waiver == null || waiver.expiresOn() == null) {
            return WaiverStatus.NO_WAIVER;
        }
        return waiver.expiresOn().isBefore(asOf) ? WaiverStatus.WAIVER_EXPIRED : WaiverStatus.WAIVER_ACTIVE;
    }

    /**
     * Computes collision-free canonical JSON {@code manifest://tool-hash:<sha256>} and enforces
     * mandatory {@code readOnlyHint}, {@code destructiveHint}, unique tool names, and no-{@code sampling}.
     */
    public static McpSurfaceAuditResult auditMcpSurface(
            List<McpToolSpec> tools,
            boolean samplingCapabilityDeclared,
            String expectedManifestHashUri) {
        Objects.requireNonNull(tools, "tools must not be null");
        List<String> findings = new ArrayList<>();
        if (samplingCapabilityDeclared) {
            findings.add("SAMPLING_CAPABILITY_FORBIDDEN");
        }
        List<McpToolSpec> validTools = collectNonNullTools(tools, findings);
        validTools.sort(Comparator.comparing((McpToolSpec t) -> nullToEmpty(t.name()))
                .thenComparing(t -> nullToEmpty(t.description()))
                .thenComparing(t -> nullToEmpty(t.inputSchemaJson()))
                .thenComparing(McpToolSpec::readOnlyHint, Comparator.nullsFirst(Boolean::compareTo))
                .thenComparing(McpToolSpec::destructiveHint, Comparator.nullsFirst(Boolean::compareTo)));

        StringBuilder canonical = new StringBuilder("[");
        Set<String> seenNames = new HashSet<>();
        for (int i = 0; i < validTools.size(); i++) {
            if (i > 0) {
                canonical.append(',');
            }
            auditToolAndAppendJson(validTools.get(i), seenNames, findings, canonical);
        }
        canonical.append(']');

        String manifestHashUri = MANIFEST_PREFIX + sha256Hex(canonical.toString());
        if (expectedManifestHashUri != null
                && !expectedManifestHashUri.isBlank()
                && !MessageDigest.isEqual(
                        manifestHashUri.getBytes(StandardCharsets.UTF_8),
                        expectedManifestHashUri.trim().getBytes(StandardCharsets.UTF_8))) {
            findings.add("MANIFEST_HASH_DRIFT");
        }
        return new McpSurfaceAuditResult(manifestHashUri, findings.isEmpty(), findings);
    }

    private static List<McpToolSpec> collectNonNullTools(List<McpToolSpec> tools, List<String> findings) {
        List<McpToolSpec> valid = new ArrayList<>(tools.size());
        for (McpToolSpec tool : tools) {
            if (tool == null) {
                findings.add("NULL_TOOL_SPEC");
            } else {
                valid.add(tool);
            }
        }
        return valid;
    }

    private static void auditToolAndAppendJson(
            McpToolSpec tool, Set<String> seenNames, List<String> findings, StringBuilder canonical) {
        String toolName = nullToEmpty(tool.name());
        if (toolName.isEmpty()) {
            findings.add("MISSING_TOOL_NAME");
        } else if (!seenNames.add(toolName)) {
            findings.add("DUPLICATE_TOOL_NAME:" + toolName);
        }
        if (tool.readOnlyHint() == null) {
            findings.add("MISSING_READ_ONLY_HINT:" + toolName);
        }
        if (tool.destructiveHint() == null) {
            findings.add("MISSING_DESTRUCTIVE_HINT:" + toolName);
        }
        if (Boolean.TRUE.equals(tool.readOnlyHint()) && Boolean.TRUE.equals(tool.destructiveHint())) {
            findings.add("CONFLICTING_TOOL_HINTS:" + toolName);
        }
        canonical.append("{\"name\":").append(quoteJson(toolName))
                .append(",\"description\":").append(quoteJson(nullToEmpty(tool.description())))
                .append(",\"readOnlyHint\":").append(tool.readOnlyHint())
                .append(",\"destructiveHint\":").append(tool.destructiveHint())
                .append(",\"inputSchema\":").append(quoteJson(nullToEmpty(tool.inputSchemaJson())))
                .append('}');
    }

    private static Document parseHardenedXml(String pomXml)
            throws ParserConfigurationException, SAXException, IOException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        setAttributeQuietly(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
        setAttributeQuietly(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setNamespaceAware(false);

        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(STRICT_SILENT_ERROR_HANDLER);
        Document doc = builder.parse(new InputSource(new StringReader(pomXml)));
        doc.getDocumentElement().normalize();
        return doc;
    }

    private static void setAttributeQuietly(DocumentBuilderFactory factory, String name, String value) {
        try {
            factory.setAttribute(name, value);
        } catch (IllegalArgumentException ignored) {
            // Non-Xerces parser implementation does not support this attribute.
        }
    }

    private static Map<String, String> readProperties(Element projectEl) {
        Map<String, String> properties = new HashMap<>();
        putProjectBuiltin(projectEl, "groupId", "project.groupId", properties);
        putProjectBuiltin(projectEl, "artifactId", "project.artifactId", properties);
        putProjectBuiltin(projectEl, "version", "project.version", properties);
        for (Element propsEl : directChildren(projectEl, "properties")) {
            putChildProperties(propsEl, properties);
        }
        return properties;
    }

    private static void putProjectBuiltin(
            Element projectEl, String tag, String key, Map<String, String> properties) {
        String value = directChildText(projectEl, tag);
        if (!value.isEmpty()) {
            properties.put(key, value);
        }
    }

    private static void putChildProperties(Element propsEl, Map<String, String> properties) {
        NodeList children = propsEl.getChildNodes();
        for (int j = 0; j < children.getLength(); j++) {
            if (children.item(j) instanceof Element child) {
                properties.put(child.getTagName().trim(), child.getTextContent().trim());
            }
        }
    }

    private static List<PurlEntry> parseDependencies(Element projectEl, Map<String, String> properties) {
        List<PurlEntry> entries = new ArrayList<>();
        for (Element depsEl : directChildren(projectEl, "dependencies")) {
            for (Element depEl : directChildren(depsEl, "dependency")) {
                String groupId = resolveProperty(directChildText(depEl, "groupId"), properties);
                String artifactId = resolveProperty(directChildText(depEl, "artifactId"), properties);
                String version = resolveProperty(directChildText(depEl, "version"), properties);
                String scope = resolveProperty(directChildText(depEl, "scope"), properties);
                if (!groupId.isBlank() && !artifactId.isBlank()) {
                    entries.add(new PurlEntry(groupId, artifactId, version, scope));
                }
            }
        }
        return entries;
    }

    private static List<Element> directChildren(Element parent, String tagName) {
        List<Element> result = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node instanceof Element el && tagName.equals(el.getTagName())) {
                result.add(el);
            }
        }
        return result;
    }

    private static String directChildText(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node instanceof Element el && tagName.equals(el.getTagName())) {
                return el.getTextContent().trim();
            }
        }
        return "";
    }

    private static Severity classifySeverity(boolean inKev, double finalScore) {
        if (inKev || finalScore >= KEV_OVERRIDE_MIN_SCORE) {
            return Severity.CRITICAL;
        }
        if (finalScore >= 50.0) {
            return Severity.HIGH;
        }
        if (finalScore >= 25.0) {
            return Severity.MEDIUM;
        }
        return Severity.LOW;
    }

    private static SsvcDecision evaluatePocSsvc(
            boolean automatable, TechnicalImpact impact, MissionPrevalence prevalence) {
        if (automatable && impact == TechnicalImpact.TOTAL) {
            return prevalence == MissionPrevalence.ESSENTIAL ? SsvcDecision.ACT : SsvcDecision.ATTEND;
        }
        if (impact == TechnicalImpact.TOTAL && prevalence == MissionPrevalence.ESSENTIAL) {
            return SsvcDecision.ATTEND;
        }
        return SsvcDecision.TRACK_STAR;
    }

    private static String resolveProperty(String value, Map<String, String> properties) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String current = value.trim();
        for (int pass = 0; pass < MAX_PROP_PASSES; pass++) {
            String next = expandPropertyPass(current, properties);
            if (next.equals(current)) {
                break;
            }
            current = next;
        }
        return current;
    }

    private static String expandPropertyPass(String current, Map<String, String> properties) {
        Matcher matcher = PROP_REF.matcher(current);
        StringBuilder out = new StringBuilder();
        int prevEnd = 0;
        boolean changed = false;
        while (matcher.find()) {
            String resolved = properties.get(matcher.group(1));
            String replacement = resolved != null ? resolved : matcher.group(0);
            if (resolved != null) {
                changed = true;
            }
            int literalLen = matcher.start() - prevEnd;
            if ((long) out.length() + literalLen + replacement.length() > MAX_RESOLVED_VALUE_CHARS) {
                throw new IllegalArgumentException("INVALID_POM_XML: property expansion exceeds limit");
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
            prevEnd = matcher.end();
        }
        if (!changed) {
            return current;
        }
        if ((long) out.length() + (current.length() - prevEnd) > MAX_RESOLVED_VALUE_CHARS) {
            throw new IllegalArgumentException("INVALID_POM_XML: property expansion exceeds limit");
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String quoteJson(String raw) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20 || Character.isSurrogate(c)) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    private static double clamp(double value, double min, double max) {
        if (Double.isNaN(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
