package com.shaft.mcp.guard;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;

/**
 * Pure-JDK 17 XXE-hardened StAX 9-Gate SVG visual-geometry oracle and JDeps immutable-baseline
 * architecture drift gate (+0 Maven dependencies).
 */
public final class SvgGeometryAndDriftOracle {

    public static final int MAX_DOCUMENT_BYTES = 8 * 1024 * 1024;
    private static final double EPS = 1e-4;
    private static final Set<String> BANNED_NC_BRANDS = Set.of("vue", "vuejs", "vue.js");
    private static final Set<String> NUMERIC_ATTRS = Set.of(
            "x", "y", "width", "height", "cx", "cy", "r", "x1", "y1", "x2", "y2"
    );

    private SvgGeometryAndDriftOracle() {}

    public enum Severity {
        CRITICAL(0),
        HIGH(1),
        MEDIUM(2),
        LOW(3);

        private final int rank;

        Severity(int rank) {
            this.rank = rank;
        }

        /** Returns the numeric severity rank (lower is more severe). */
        public int rank() {
            return rank;
        }

        /** Parses a severity name strictly, throwing on blank or unknown values. */
        public static Severity parseStrict(String raw) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalArgumentException("Severity threshold must be non-empty");
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "critical" -> CRITICAL;
                case "high" -> HIGH;
                case "medium" -> MEDIUM;
                case "low" -> LOW;
                default -> throw new IllegalArgumentException("Invalid severity enum: " + raw);
            };
        }
    }

    public record Segment(String relId, double x1, double y1, double x2, double y2) {
        /** Returns true when this segment is horizontal within tolerance. */
        public boolean isHorizontal() {
            return Math.abs(y1 - y2) <= EPS;
        }

        /** Returns true when this segment is vertical within tolerance. */
        public boolean isVertical() {
            return Math.abs(x1 - x2) <= EPS;
        }

        /** Returns true when this segment is strictly horizontal or vertical. */
        public boolean isOrthogonal() {
            return isHorizontal() || isVertical();
        }

        /** Returns the Euclidean length of this segment. */
        public double length() {
            return Math.hypot(x2 - x1, y2 - y1);
        }
    }

    public record Box(String ownerId, double x, double y, double w, double h) {
        /** Returns the right edge coordinate ({@code x + w}). */
        public double x2() {
            return x + w;
        }

        /** Returns the bottom edge coordinate ({@code y + h}). */
        public double y2() {
            return y + h;
        }
    }

    public record GateResult(String name, boolean ok, List<String> details) {
        public GateResult {
            Objects.requireNonNull(name, "name");
            details = List.copyOf(Objects.requireNonNull(details, "details"));
        }
    }

    public record ValidationReport(boolean ok, List<GateResult> checks) {
        public ValidationReport {
            checks = List.copyOf(Objects.requireNonNull(checks, "checks"));
        }

        /** Returns an unmodifiable map of gate results keyed by gate name. */
        public Map<String, GateResult> byName() {
            Map<String, GateResult> map = new LinkedHashMap<>();
            for (GateResult g : checks) {
                map.put(g.name(), g);
            }
            return Collections.unmodifiableMap(map);
        }
    }

    public record DriftFinding(String fingerprint, String kind, Severity severity, String moduleName) {
        public DriftFinding {
            Objects.requireNonNull(fingerprint, "fingerprint");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(severity, "severity");
            Objects.requireNonNull(moduleName, "moduleName");
        }
    }

    public record DriftComparisonResult(
            boolean ok,
            List<DriftFinding> newBlockingFindings,
            Set<String> deadUnreachableModules
    ) {
        public DriftComparisonResult {
            newBlockingFindings = List.copyOf(Objects.requireNonNull(newBlockingFindings, "newBlockingFindings"));
            deadUnreachableModules = Set.copyOf(Objects.requireNonNull(deadUnreachableModules, "deadUnreachableModules"));
        }
    }

    private static final class SvgScanState {
        final List<String> roots = new ArrayList<>();
        int svgDepth;
        int rootStart = -1;
        String ignoredRawTag = "";
    }

    /**
     * Depth-aware HTML tokenizer extracting top-level {@code <svg>} blocks while ignoring
     * {@code <script>}/{@code <style>} raw text (#117) and nested {@code <foreignObject><svg>} (#1025).
     */
    public static List<String> extractTopLevelSvgs(String htmlOrSvg) {
        Objects.requireNonNull(htmlOrSvg, "htmlOrSvg");
        checkDocumentSize(htmlOrSvg);
        SvgScanState state = new SvgScanState();
        int len = htmlOrSvg.length();
        int i = 0;
        while (i < len) {
            i = advanceSvgScan(htmlOrSvg, i, len, state);
        }
        return List.copyOf(state.roots);
    }

    private static void checkDocumentSize(String htmlOrSvg) {
        if (htmlOrSvg.length() > MAX_DOCUMENT_BYTES) {
            throw new IllegalArgumentException("Document exceeds MAX_DOCUMENT_BYTES (chars=" + htmlOrSvg.length() + ")");
        }
        byte[] utf8 = htmlOrSvg.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_DOCUMENT_BYTES) {
            throw new IllegalArgumentException("Document exceeds MAX_DOCUMENT_BYTES (" + utf8.length + ")");
        }
    }

    private static int advanceSvgScan(String htmlOrSvg, int i, int len, SvgScanState state) {
        if (!state.ignoredRawTag.isEmpty()) {
            int closeIdx = findRawTextClose(htmlOrSvg, i, state.ignoredRawTag);
            state.ignoredRawTag = "";
            return closeIdx < 0 ? len : closeIdx;
        }
        int lt = htmlOrSvg.indexOf('<', i);
        if (lt < 0) {
            return len;
        }
        int skipped = skipCommentOrCdata(htmlOrSvg, lt, len);
        if (skipped >= 0) {
            return skipped;
        }
        int gt = findTagCloseRespectingQuotes(htmlOrSvg, lt + 1);
        if (gt < 0) {
            return len;
        }
        handleHtmlTag(htmlOrSvg, lt, gt, state);
        return gt + 1;
    }

    private static int skipCommentOrCdata(String s, int lt, int len) {
        if (s.startsWith("<!--", lt)) {
            return skipHtmlComment(s, lt, len);
        }
        if (s.startsWith("<![CDATA[", lt)) {
            int endCdata = s.indexOf("]]>", lt + 9);
            return endCdata < 0 ? len : endCdata + 3;
        }
        return -1;
    }

    private static int skipHtmlComment(String s, int lt, int len) {
        if (s.startsWith("<!-->", lt)) {
            return lt + 5;
        }
        if (s.startsWith("<!--->", lt)) {
            return lt + 6;
        }
        int endStd = s.indexOf("-->", lt + 4);
        int endBang = s.indexOf("--!>", lt + 4);
        if (endStd < 0 && endBang < 0) {
            return len;
        }
        return (endBang >= 0 && (endStd < 0 || endBang < endStd)) ? endBang + 4 : endStd + 3;
    }

    private static void handleHtmlTag(String s, int lt, int gt, SvgScanState state) {
        String inside = s.substring(lt + 1, gt).trim();
        boolean closing = inside.startsWith("/");
        String body = closing ? inside.substring(1).trim() : inside;
        String tagName = extractTagName(body).toLowerCase(Locale.ROOT);
        boolean isRawTextTag = isHtmlRawTextTag(tagName);
        if (!closing && state.svgDepth == 0 && isRawTextTag) {
            state.ignoredRawTag = tagName;
            return;
        }
        if ("svg".equals(tagName)) {
            boolean selfClosing = !closing && !isRawTextTag && inside.endsWith("/");
            updateSvgDepth(s, lt, gt, closing, selfClosing, state);
        }
    }

    private static boolean isHtmlRawTextTag(String tagName) {
        return "script".equals(tagName)
                || "style".equals(tagName)
                || "textarea".equals(tagName)
                || "xmp".equals(tagName)
                || "iframe".equals(tagName);
    }

    private static void updateSvgDepth(
            String s, int lt, int gt, boolean closing, boolean selfClosing, SvgScanState state) {
        if (selfClosing) {
            if (state.svgDepth == 0) {
                state.roots.add(s.substring(lt, gt + 1));
            }
        } else if (!closing) {
            if (state.svgDepth == 0) {
                state.rootStart = lt;
            }
            state.svgDepth++;
        } else if (state.svgDepth > 0) {
            state.svgDepth--;
            if (state.svgDepth == 0 && state.rootStart >= 0) {
                state.roots.add(s.substring(state.rootStart, gt + 1));
                state.rootStart = -1;
            }
        }
    }

    private static int findRawTextClose(String s, int from, String tagName) {
        String needle = "</" + tagName;
        int nLen = needle.length();
        int sLen = s.length();
        int pos = from;
        while (pos + nLen <= sLen) {
            if (s.charAt(pos) == '<' && asciiEqualsIgnoreCaseAt(s, pos, needle)) {
                int after = pos + nLen;
                if (after < sLen) {
                    char ch = s.charAt(after);
                    if (ch == '>' || Character.isWhitespace(ch) || ch == '/') {
                        int gt = s.indexOf('>', after);
                        return gt < 0 ? -1 : gt + 1;
                    }
                }
            }
            pos++;
        }
        return -1;
    }

    private static boolean asciiEqualsIgnoreCaseAt(String s, int pos, String lowerAsciiNeedle) {
        for (int k = 0; k < lowerAsciiNeedle.length(); k++) {
            char c = s.charAt(pos + k);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + 32);
            }
            if (c != lowerAsciiNeedle.charAt(k)) {
                return false;
            }
        }
        return true;
    }

    private static int findTagCloseRespectingQuotes(String s, int from) {
        char quote = 0;
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static String extractTagName(String tagContent) {
        int idx = 0;
        while (idx < tagContent.length()) {
            char c = tagContent.charAt(idx);
            if (Character.isWhitespace(c) || c == '/') {
                break;
            }
            idx++;
        }
        return tagContent.substring(0, idx);
    }

    private static final class ShowcaseScene {
        final List<String> finiteErrs = new ArrayList<>();
        final Map<String, List<Segment>> routes = new LinkedHashMap<>();
        final List<Box> labels = new ArrayList<>();
        final List<Box> containers = new ArrayList<>();
        final List<Box> legends = new ArrayList<>();
        int foreignObjectDepth;
        int pathSeq;
    }

    /** Validates an HTML or SVG document against all 9 showcase visual-geometry and safety gates. */
    public static ValidationReport validateShowcase(String htmlOrSvg) {
        List<String> svgs = extractTopLevelSvgs(htmlOrSvg);
        if (svgs.size() != 1) {
            return singleSvgFailureReport(svgs.size());
        }
        ShowcaseScene scene = new ShowcaseScene();
        parseSvgScene(svgs.get(0), scene);
        List<Segment> allSegs = flattenSegments(scene.routes);
        List<GateResult> checks = List.of(
                new GateResult("single_svg", true, List.of("found 1 root <svg>")),
                new GateResult("finite_svg", scene.finiteErrs.isEmpty(), scene.finiteErrs),
                checkOrthogonalArrows(allSegs),
                checkLabelRouteClearance(scene.labels, allSegs),
                checkRelationshipCrossings(scene.routes),
                checkRelationshipCorridors(scene.routes),
                checkContainerBorderRuns(scene.containers, allSegs),
                checkRouteRhythm(scene.routes),
                checkLegendClearance(scene.legends, allSegs)
        );
        boolean allOk = checks.stream().allMatch(GateResult::ok);
        return new ValidationReport(allOk, checks);
    }

    private static ValidationReport singleSvgFailureReport(int count) {
        List<GateResult> checks = new ArrayList<>(9);
        checks.add(new GateResult("single_svg", false, List.of("found " + count + " root <svg>")));
        for (String rest : List.of(
                "finite_svg", "orthogonal_arrows", "label_route_clearance",
                "relationship_crossings", "relationship_corridors",
                "container_border_runs", "route_rhythm", "legend_clearance")) {
            checks.add(new GateResult(rest, false, List.of("skipped: single_svg failed")));
        }
        return new ValidationReport(false, checks);
    }

    private static void parseSvgScene(String svgXml, ShowcaseScene scene) {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        XMLStreamReader reader = null;
        try {
            reader = factory.createXMLStreamReader(new StringReader(svgXml));
            while (reader.hasNext()) {
                handleXmlEvent(reader, scene);
            }
        } catch (XMLStreamException ex) {
            scene.finiteErrs.add("StAX XML error: " + ex.getMessage());
        } finally {
            if (reader != null) {
                closeQuietly(reader);
            }
        }
    }

    private static void closeQuietly(XMLStreamReader reader) {
        try {
            reader.close();
        } catch (XMLStreamException ignored) {
            // Best-effort close after StAX traversal.
        }
    }

    private static void handleXmlEvent(XMLStreamReader reader, ShowcaseScene scene) throws XMLStreamException {
        int ev = reader.next();
        if (ev == XMLStreamConstants.START_ELEMENT) {
            handleStartElement(reader, scene);
        } else if (ev == XMLStreamConstants.END_ELEMENT
                && "foreignobject".equals(reader.getLocalName().toLowerCase(Locale.ROOT))
                && scene.foreignObjectDepth > 0) {
            scene.foreignObjectDepth--;
        }
    }

    private static void handleStartElement(XMLStreamReader reader, ShowcaseScene scene) {
        String local = reader.getLocalName().toLowerCase(Locale.ROOT);
        if ("script".equals(local)) {
            scene.finiteErrs.add("inline <script> inside <svg> forbidden");
        }
        Map<String, String> attrs = inspectAndReadAttributes(
                reader, local, scene.foreignObjectDepth, scene.finiteErrs);
        if ("foreignobject".equals(local)) {
            scene.foreignObjectDepth++;
            return;
        }
        if (scene.foreignObjectDepth == 0) {
            recordSvgElement(local, attrs, scene);
        }
    }

    private static void recordSvgElement(String local, Map<String, String> attrs, ShowcaseScene scene) {
        String role = attrs.getOrDefault("data-role", "").trim().toLowerCase(Locale.ROOT);
        String relId = attrs.getOrDefault("data-rel-id", attrs.getOrDefault("id", "rel_" + scene.pathSeq));
        if ("path".equals(local) && "relationship".equals(role)) {
            String routeKey = relId + "#" + scene.pathSeq++;
            scene.routes.put(routeKey, parsePathSegments(attrs.getOrDefault("d", ""), relId, scene.finiteErrs));
        } else if ("rect".equals(local)) {
            recordRectElement(role, relId, attrs, scene);
        }
    }

    private static void recordRectElement(
            String role, String relId, Map<String, String> attrs, ShowcaseScene scene) {
        OptionalDouble rx = parseFiniteDouble(attrs.getOrDefault("x", "0"));
        OptionalDouble ry = parseFiniteDouble(attrs.getOrDefault("y", "0"));
        OptionalDouble rw = parseFiniteDouble(attrs.getOrDefault("width", "0"));
        OptionalDouble rh = parseFiniteDouble(attrs.getOrDefault("height", "0"));
        if (rx.isEmpty() || ry.isEmpty() || rw.isEmpty() || rh.isEmpty()) {
            return;
        }
        if (rw.getAsDouble() < 0.0 || rh.getAsDouble() < 0.0) {
            scene.finiteErrs.add("negative rect dimension on " + relId);
            return;
        }
        Box box = new Box(
                attrs.getOrDefault("data-rel-id", ""),
                rx.getAsDouble(), ry.getAsDouble(), rw.getAsDouble(), rh.getAsDouble());
        switch (role) {
            case "edge-label" -> scene.labels.add(box);
            case "container" -> scene.containers.add(box);
            case "legend" -> scene.legends.add(box);
            default -> {}
        }
    }

    private static List<Segment> flattenSegments(Map<String, List<Segment>> routes) {
        List<Segment> allSegs = new ArrayList<>();
        routes.values().forEach(allSegs::addAll);
        return allSegs;
    }

    private static GateResult checkOrthogonalArrows(List<Segment> allSegs) {
        List<String> nonOrth = new ArrayList<>();
        for (Segment s : allSegs) {
            if (!s.isOrthogonal()) {
                nonOrth.add(s.relId());
            }
        }
        return new GateResult("orthogonal_arrows", nonOrth.isEmpty(), nonOrth);
    }

    private static GateResult checkLabelRouteClearance(List<Box> labels, List<Segment> allSegs) {
        List<String> errs = new ArrayList<>();
        for (Box lbl : labels) {
            collectLabelConflicts(lbl, allSegs, errs);
        }
        return new GateResult("label_route_clearance", errs.isEmpty(), errs);
    }

    private static void collectLabelConflicts(Box lbl, List<Segment> allSegs, List<String> errs) {
        for (Segment s : allSegs) {
            boolean owns = !lbl.ownerId().isEmpty() && lbl.ownerId().equals(s.relId());
            if (!owns && boxSegmentClearance(lbl, s) + EPS < 4.0) {
                errs.add(lbl.ownerId() + "<->" + s.relId());
            }
        }
    }

    private static GateResult checkRelationshipCrossings(Map<String, List<Segment>> routes) {
        List<String> errs = new ArrayList<>();
        List<String> keys = new ArrayList<>(routes.keySet());
        for (int i = 0; i < keys.size(); i++) {
            for (int j = i + 1; j < keys.size(); j++) {
                collectPairCrossings(
                        routes.getOrDefault(keys.get(i), List.of()),
                        routes.getOrDefault(keys.get(j), List.of()),
                        errs);
            }
        }
        return new GateResult("relationship_crossings", errs.isEmpty(), errs);
    }

    private static void collectPairCrossings(List<Segment> ra, List<Segment> rb, List<String> errs) {
        for (Segment a : ra) {
            for (Segment b : rb) {
                if (properCrossing(a, b)) {
                    errs.add(a.relId() + "x" + b.relId());
                }
            }
        }
    }

    private static GateResult checkRelationshipCorridors(Map<String, List<Segment>> routes) {
        List<String> errs = new ArrayList<>();
        List<String> keys = new ArrayList<>(routes.keySet());
        for (int i = 0; i < keys.size(); i++) {
            for (int j = i + 1; j < keys.size(); j++) {
                collectPairCorridors(
                        routes.getOrDefault(keys.get(i), List.of()),
                        routes.getOrDefault(keys.get(j), List.of()),
                        errs);
            }
        }
        return new GateResult("relationship_corridors", errs.isEmpty(), errs);
    }

    private static void collectPairCorridors(List<Segment> ra, List<Segment> rb, List<String> errs) {
        for (Segment a : ra) {
            for (Segment b : rb) {
                if (collinearOverlap(a, b) >= 8.0 - EPS) {
                    errs.add(a.relId() + "//" + b.relId());
                }
            }
        }
    }

    private static GateResult checkContainerBorderRuns(List<Box> containers, List<Segment> allSegs) {
        List<String> errs = new ArrayList<>();
        for (Box c : containers) {
            collectBorderRuns(c, allSegs, errs);
        }
        return new GateResult("container_border_runs", errs.isEmpty(), errs);
    }

    private static void collectBorderRuns(Box c, List<Segment> allSegs, List<String> errs) {
        List<Segment> edges = List.of(
                new Segment("b", c.x(), c.y(), c.x2(), c.y()),
                new Segment("b", c.x(), c.y2(), c.x2(), c.y2()),
                new Segment("b", c.x(), c.y(), c.x(), c.y2()),
                new Segment("b", c.x2(), c.y(), c.x2(), c.y2())
        );
        for (Segment s : allSegs) {
            if (edges.stream().anyMatch(e -> collinearOverlap(s, e) > EPS)) {
                errs.add(s.relId());
            }
        }
    }

    private static GateResult checkRouteRhythm(Map<String, List<Segment>> routes) {
        List<String> errs = new ArrayList<>();
        for (Map.Entry<String, List<Segment>> entry : routes.entrySet()) {
            List<Segment> segs = entry.getValue();
            for (int idx = 0; idx < segs.size(); idx++) {
                double floor = (idx > 0 && idx < segs.size() - 1) ? 16.0 : 8.0;
                if (segs.get(idx).length() + EPS < floor) {
                    errs.add(entry.getKey() + "[" + idx + "]");
                }
            }
        }
        return new GateResult("route_rhythm", errs.isEmpty(), errs);
    }

    private static GateResult checkLegendClearance(List<Box> legends, List<Segment> allSegs) {
        List<String> errs = new ArrayList<>();
        for (Box leg : legends) {
            for (Segment s : allSegs) {
                if (boxSegmentClearance(leg, s) + EPS < 12.0) {
                    errs.add(s.relId());
                }
            }
        }
        return new GateResult("legend_clearance", errs.isEmpty(), errs);
    }

    /** Compares current architecture findings against an immutable baseline and computes unreachable modules. */
    public static DriftComparisonResult compareImmutableDrift(
            Set<String> immutableBaselineFingerprints,
            List<DriftFinding> runFindings,
            String failOnThreshold,
            Map<String, Set<String>> packageAdjacency,
            Set<String> declaredEntrypointRoots
    ) {
        Objects.requireNonNull(immutableBaselineFingerprints, "immutableBaselineFingerprints");
        Objects.requireNonNull(runFindings, "runFindings");
        Objects.requireNonNull(packageAdjacency, "packageAdjacency");
        Objects.requireNonNull(declaredEntrypointRoots, "declaredEntrypointRoots");
        Severity threshold = Severity.parseStrict(failOnThreshold);
        Set<String> baselineSnapshot = Set.copyOf(immutableBaselineFingerprints);
        List<DriftFinding> blocking = new ArrayList<>();
        for (DriftFinding f : runFindings) {
            if (!baselineSnapshot.contains(f.fingerprint()) && f.severity().rank() <= threshold.rank()) {
                blocking.add(f);
            }
        }

        Set<String> visited = new HashSet<>();
        Deque<String> stack = new ArrayDeque<>(declaredEntrypointRoots);
        while (!stack.isEmpty()) {
            String cur = stack.pop();
            if (!visited.add(cur)) {
                continue;
            }
            for (String nxt : packageAdjacency.getOrDefault(cur, Set.of())) {
                if (!visited.contains(nxt)) {
                    stack.push(nxt);
                }
            }
        }
        Set<String> unreachable = new HashSet<>(packageAdjacency.keySet());
        unreachable.removeAll(visited);
        return new DriftComparisonResult(blocking.isEmpty(), blocking, unreachable);
    }

    private static Map<String, String> inspectAndReadAttributes(
            XMLStreamReader r, String local, int foreignObjectDepth, List<String> finiteErrs
    ) {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < r.getAttributeCount(); i++) {
            String name = r.getAttributeLocalName(i);
            String prefix = r.getAttributePrefix(i);
            String val = r.getAttributeValue(i);
            String ak = name.toLowerCase(Locale.ROOT);
            if ("data-brand".equals(ak)) {
                String brand = val.trim().toLowerCase(Locale.ROOT);
                if (BANNED_NC_BRANDS.contains(brand)) {
                    finiteErrs.add("CC-BY-NC-SA-4.0 brand mark forbidden: " + brand);
                }
            }
            if (ak.startsWith("on")) {
                finiteErrs.add("inline event handler forbidden: " + ak);
            }
            if (NUMERIC_ATTRS.contains(ak) && foreignObjectDepth == 0 && parseFiniteDouble(val).isEmpty()) {
                finiteErrs.add("non-finite " + local + "@" + ak + "=" + val);
            }
            if (prefix == null || prefix.isEmpty()) {
                map.put(name, val);
            }
        }
        return map;
    }

    private static OptionalDouble parseFiniteDouble(String raw) {
        String s = raw.trim();
        if (s.endsWith("px")) {
            s = s.substring(0, s.length() - 2).trim();
        }
        if (s.isEmpty() || s.indexOf('x') >= 0 || s.indexOf('X') >= 0) {
            return OptionalDouble.empty();
        }
        char last = s.charAt(s.length() - 1);
        if (last == 'd' || last == 'D' || last == 'f' || last == 'F') {
            return OptionalDouble.empty();
        }
        try {
            double v = Double.parseDouble(s);
            return Double.isFinite(v) ? OptionalDouble.of(v) : OptionalDouble.empty();
        } catch (NumberFormatException ex) {
            return OptionalDouble.empty();
        }
    }

    private static List<String> tokenizePath(String d) {
        List<String> toks = new ArrayList<>();
        int i = 0;
        while (i < d.length()) {
            i = readNextPathToken(d, i, toks);
        }
        return toks;
    }

    private static int readNextPathToken(String d, int i, List<String> toks) {
        char c = d.charAt(i);
        if (Character.isWhitespace(c) || c == ',') {
            return i + 1;
        }
        if ("MLHVQZmlhvqz".indexOf(c) >= 0) {
            toks.add(String.valueOf(c));
            return i + 1;
        }
        int specialEnd = matchNonFiniteToken(d, i, toks);
        if (specialEnd > i) {
            return specialEnd;
        }
        int numEnd = scanNumberEnd(d, i);
        if (numEnd > i) {
            toks.add(d.substring(i, numEnd));
            return numEnd;
        }
        // Emit unrecognized character so parsePathSegments fails closed.
        toks.add(String.valueOf(c));
        return i + 1;
    }

    private static int matchNonFiniteToken(String d, int i, List<String> toks) {
        for (String lit : List.of("NaN", "Infinity", "-Infinity")) {
            if (d.startsWith(lit, i)) {
                toks.add(lit);
                return i + lit.length();
            }
        }
        return i;
    }

    private static int scanNumberEnd(String d, int start) {
        int len = d.length();
        int i = start;
        char c = d.charAt(i);
        if (c == '+' || c == '-') {
            i++;
        }
        int intEnd = scanDigits(d, i);
        int fracEnd = (intEnd < len && d.charAt(intEnd) == '.') ? scanDigits(d, intEnd + 1) : intEnd;
        boolean hasDigits = intEnd > i || fracEnd > intEnd + 1;
        if (!hasDigits) {
            return start;
        }
        return scanExponentEnd(d, fracEnd);
    }

    private static int scanDigits(String d, int i) {
        while (i < d.length() && Character.isDigit(d.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int scanExponentEnd(String d, int i) {
        int len = d.length();
        if (i >= len || (d.charAt(i) != 'e' && d.charAt(i) != 'E')) {
            return i;
        }
        int expPos = i + 1;
        if (expPos < len && (d.charAt(expPos) == '+' || d.charAt(expPos) == '-')) {
            expPos++;
        }
        int expEnd = scanDigits(d, expPos);
        return expEnd > expPos ? expEnd : i;
    }

    private static final class PathCursor {
        final String relId;
        final List<String> toks;
        final List<Segment> segs = new ArrayList<>();
        final List<String> finiteErrs;
        int idx;
        String cmd = "";
        double cx;
        double cy;
        double mx;
        double my;
        boolean hasPt;

        PathCursor(String relId, List<String> toks, List<String> finiteErrs) {
            this.relId = relId;
            this.toks = toks;
            this.finiteErrs = finiteErrs;
        }
    }

    private static List<Segment> parsePathSegments(String d, String relId, List<String> finiteErrs) {
        List<String> toks = tokenizePath(d);
        if (toks.isEmpty()) {
            finiteErrs.add("empty path on " + relId);
            return List.of();
        }
        PathCursor cur = new PathCursor(relId, toks, finiteErrs);
        while (cur.idx < toks.size()) {
            if (!stepPathToken(cur)) {
                return List.of();
            }
        }
        if (cur.segs.isEmpty()) {
            finiteErrs.add("empty path on " + relId);
        }
        return cur.segs;
    }

    private static boolean stepPathToken(PathCursor cur) {
        String t = cur.toks.get(cur.idx);
        if (t.length() == 1 && "MLHVQZmlhvqz".indexOf(t.charAt(0)) >= 0) {
            cur.cmd = t;
            cur.idx++;
            if ("Z".equalsIgnoreCase(cur.cmd)) {
                closeSubpath(cur);
                return true;
            }
        }
        return switch (cur.cmd) {
            case "M", "L" -> consumeMoveOrLine(cur);
            case "H" -> consumeAxisMove(cur, true);
            case "V" -> consumeAxisMove(cur, false);
            default -> {
                cur.finiteErrs.add("unsupported path token " + t + " on " + cur.relId);
                yield false;
            }
        };
    }

    private static void closeSubpath(PathCursor cur) {
        if (cur.hasPt && (Math.abs(cur.cx - cur.mx) > EPS || Math.abs(cur.cy - cur.my) > EPS)) {
            cur.segs.add(new Segment(cur.relId, cur.cx, cur.cy, cur.mx, cur.my));
            cur.cx = cur.mx;
            cur.cy = cur.my;
        }
    }

    private static boolean consumeMoveOrLine(PathCursor cur) {
        if (cur.idx + 1 >= cur.toks.size()) {
            cur.finiteErrs.add("truncated " + cur.cmd + " on " + cur.relId);
            return false;
        }
        OptionalDouble nx = parseFiniteDouble(cur.toks.get(cur.idx++));
        OptionalDouble ny = parseFiniteDouble(cur.toks.get(cur.idx++));
        if (nx.isEmpty() || ny.isEmpty()) {
            cur.finiteErrs.add("non-finite coord on " + cur.relId);
            return false;
        }
        applyMoveOrLine(cur, nx.getAsDouble(), ny.getAsDouble());
        return true;
    }

    private static void applyMoveOrLine(PathCursor cur, double x, double y) {
        if ("L".equals(cur.cmd) && cur.hasPt) {
            cur.segs.add(new Segment(cur.relId, cur.cx, cur.cy, x, y));
        } else if ("M".equals(cur.cmd)) {
            cur.mx = x;
            cur.my = y;
        }
        cur.cx = x;
        cur.cy = y;
        cur.hasPt = true;
        cur.cmd = "L";
    }

    private static boolean consumeAxisMove(PathCursor cur, boolean horizontal) {
        if (!cur.hasPt || cur.idx >= cur.toks.size()) {
            cur.finiteErrs.add("unsupported path token " + cur.cmd + " on " + cur.relId);
            return false;
        }
        OptionalDouble val = parseFiniteDouble(cur.toks.get(cur.idx++));
        if (val.isEmpty()) {
            cur.finiteErrs.add("non-finite " + cur.cmd + " on " + cur.relId);
            return false;
        }
        double nx = horizontal ? val.getAsDouble() : cur.cx;
        double ny = horizontal ? cur.cy : val.getAsDouble();
        cur.segs.add(new Segment(cur.relId, cur.cx, cur.cy, nx, ny));
        cur.cx = nx;
        cur.cy = ny;
        return true;
    }

    private static double boxSegmentClearance(Box b, Segment s) {
        double sx1 = Math.min(s.x1(), s.x2());
        double sx2 = Math.max(s.x1(), s.x2());
        double sy1 = Math.min(s.y1(), s.y2());
        double sy2 = Math.max(s.y1(), s.y2());
        double dx = Math.max(Math.max(b.x() - sx2, sx1 - b.x2()), 0.0);
        double dy = Math.max(Math.max(b.y() - sy2, sy1 - b.y2()), 0.0);
        return Math.hypot(dx, dy);
    }

    private static boolean properCrossing(Segment a, Segment b) {
        if (a.isHorizontal() && b.isVertical()) {
            double ax1 = Math.min(a.x1(), a.x2());
            double ax2 = Math.max(a.x1(), a.x2());
            double by1 = Math.min(b.y1(), b.y2());
            double by2 = Math.max(b.y1(), b.y2());
            return (ax1 + EPS < b.x1() && b.x1() < ax2 - EPS) && (by1 + EPS < a.y1() && a.y1() < by2 - EPS);
        }
        if (a.isVertical() && b.isHorizontal()) {
            return properCrossing(b, a);
        }
        return false;
    }

    private static double collinearOverlap(Segment a, Segment b) {
        if (a.isHorizontal() && b.isHorizontal() && Math.abs(a.y1() - b.y1()) <= EPS) {
            double lo = Math.max(Math.min(a.x1(), a.x2()), Math.min(b.x1(), b.x2()));
            double hi = Math.min(Math.max(a.x1(), a.x2()), Math.max(b.x1(), b.x2()));
            return Math.max(0.0, hi - lo);
        }
        if (a.isVertical() && b.isVertical() && Math.abs(a.x1() - b.x1()) <= EPS) {
            double lo = Math.max(Math.min(a.y1(), a.y2()), Math.min(b.y1(), b.y2()));
            double hi = Math.min(Math.max(a.y1(), a.y2()), Math.max(b.y1(), b.y2()));
            return Math.max(0.0, hi - lo);
        }
        return 0.0;
    }
}
