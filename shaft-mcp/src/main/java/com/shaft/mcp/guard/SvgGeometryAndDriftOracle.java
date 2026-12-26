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

        public int rank() {
            return rank;
        }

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
        public boolean isHorizontal() {
            return Math.abs(y1 - y2) <= EPS;
        }

        public boolean isVertical() {
            return Math.abs(x1 - x2) <= EPS;
        }

        public boolean isOrthogonal() {
            return isHorizontal() || isVertical();
        }

        public double length() {
            return Math.hypot(x2 - x1, y2 - y1);
        }
    }

    public record Box(String ownerId, double x, double y, double w, double h) {
        public double x2() {
            return x + w;
        }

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

    /**
     * Depth-aware HTML tokenizer extracting top-level {@code <svg>} blocks while ignoring
     * {@code <script>}/{@code <style>} raw text (#117) and nested {@code <foreignObject><svg>} (#1025).
     */
    public static List<String> extractTopLevelSvgs(String htmlOrSvg) {
        Objects.requireNonNull(htmlOrSvg, "htmlOrSvg");
        if (htmlOrSvg.length() > MAX_DOCUMENT_BYTES) {
            throw new IllegalArgumentException("Document exceeds MAX_DOCUMENT_BYTES (chars=" + htmlOrSvg.length() + ")");
        }
        byte[] utf8 = htmlOrSvg.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_DOCUMENT_BYTES) {
            throw new IllegalArgumentException("Document exceeds MAX_DOCUMENT_BYTES (" + utf8.length + ")");
        }

        List<String> roots = new ArrayList<>();
        int len = htmlOrSvg.length();
        int i = 0;
        int svgDepth = 0;
        int rootStart = -1;
        String ignoredRawTag = null;

        while (i < len) {
            if (ignoredRawTag != null) {
                int closeIdx = findRawTextClose(htmlOrSvg, i, ignoredRawTag);
                if (closeIdx < 0) {
                    break;
                }
                ignoredRawTag = null;
                i = closeIdx;
                continue;
            }
            int lt = htmlOrSvg.indexOf('<', i);
            if (lt < 0) {
                break;
            }
            if (htmlOrSvg.startsWith("<!--", lt)) {
                if (htmlOrSvg.startsWith("<!-->", lt)) {
                    i = lt + 5;
                } else if (htmlOrSvg.startsWith("<!--->", lt)) {
                    i = lt + 6;
                } else {
                    int endStd = htmlOrSvg.indexOf("-->", lt + 4);
                    int endBang = htmlOrSvg.indexOf("--!>", lt + 4);
                    if (endStd < 0 && endBang < 0) {
                        i = len;
                    } else if (endBang >= 0 && (endStd < 0 || endBang < endStd)) {
                        i = endBang + 4;
                    } else {
                        i = endStd + 3;
                    }
                }
                continue;
            }
            if (htmlOrSvg.startsWith("<![CDATA[", lt)) {
                int endCdata = htmlOrSvg.indexOf("]]>", lt + 9);
                i = (endCdata < 0) ? len : endCdata + 3;
                continue;
            }
            int gt = findTagCloseRespectingQuotes(htmlOrSvg, lt + 1);
            if (gt < 0) {
                break;
            }
            String inside = htmlOrSvg.substring(lt + 1, gt).trim();
            boolean closing = inside.startsWith("/");
            String body = closing ? inside.substring(1).trim() : inside;
            String tagName = extractTagName(body).toLowerCase(Locale.ROOT);
            boolean isRawTextTag = "script".equals(tagName)
                    || "style".equals(tagName)
                    || "textarea".equals(tagName)
                    || "xmp".equals(tagName)
                    || "iframe".equals(tagName);
            boolean selfClosing = !closing && !isRawTextTag && inside.endsWith("/");

            if (!closing && svgDepth == 0 && isRawTextTag) {
                ignoredRawTag = tagName;
                i = gt + 1;
                continue;
            }
            if ("svg".equals(tagName)) {
                if (selfClosing) {
                    if (svgDepth == 0) {
                        roots.add(htmlOrSvg.substring(lt, gt + 1));
                    }
                } else if (!closing) {
                    if (svgDepth == 0) {
                        rootStart = lt;
                    }
                    svgDepth++;
                } else if (svgDepth > 0) {
                    svgDepth--;
                    if (svgDepth == 0 && rootStart >= 0) {
                        roots.add(htmlOrSvg.substring(rootStart, gt + 1));
                        rootStart = -1;
                    }
                }
            }
            i = gt + 1;
        }
        return List.copyOf(roots);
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

    public static ValidationReport validateShowcase(String htmlOrSvg) {
        List<String> svgs = extractTopLevelSvgs(htmlOrSvg);
        List<GateResult> checks = new ArrayList<>(9);
        boolean singleOk = svgs.size() == 1;
        checks.add(new GateResult("single_svg", singleOk, List.of("found " + svgs.size() + " root <svg>")));
        if (!singleOk) {
            for (String rest : List.of(
                    "finite_svg", "orthogonal_arrows", "label_route_clearance",
                    "relationship_crossings", "relationship_corridors",
                    "container_border_runs", "route_rhythm", "legend_clearance")) {
                checks.add(new GateResult(rest, false, List.of("skipped: single_svg failed")));
            }
            return new ValidationReport(false, checks);
        }

        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");

        List<String> finiteErrs = new ArrayList<>();
        Map<String, List<Segment>> routes = new LinkedHashMap<>();
        List<Box> labels = new ArrayList<>();
        List<Box> containers = new ArrayList<>();
        List<Box> legends = new ArrayList<>();
        int foreignObjectDepth = 0;
        int pathSeq = 0;

        XMLStreamReader reader = null;
        try {
            reader = factory.createXMLStreamReader(new StringReader(svgs.get(0)));
            while (reader.hasNext()) {
                int ev = reader.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    String local = reader.getLocalName().toLowerCase(Locale.ROOT);
                    if ("script".equals(local)) {
                        finiteErrs.add("inline <script> inside <svg> forbidden");
                    }
                    Map<String, String> attrs = inspectAndReadAttributes(reader, local, foreignObjectDepth, finiteErrs);
                    if ("foreignobject".equals(local)) {
                        foreignObjectDepth++;
                        continue;
                    }
                    if (foreignObjectDepth == 0) {
                        String role = attrs.getOrDefault("data-role", "").trim().toLowerCase(Locale.ROOT);
                        String relId = attrs.getOrDefault("data-rel-id", attrs.getOrDefault("id", "rel_" + pathSeq));
                        if ("path".equals(local) && "relationship".equals(role)) {
                            String routeKey = relId + "#" + pathSeq++;
                            List<Segment> segs = parsePathSegments(attrs.getOrDefault("d", ""), relId, finiteErrs);
                            routes.put(routeKey, segs);
                        } else if ("rect".equals(local)) {
                            OptionalDouble rx = parseFiniteDouble(attrs.getOrDefault("x", "0"));
                            OptionalDouble ry = parseFiniteDouble(attrs.getOrDefault("y", "0"));
                            OptionalDouble rw = parseFiniteDouble(attrs.getOrDefault("width", "0"));
                            OptionalDouble rh = parseFiniteDouble(attrs.getOrDefault("height", "0"));
                            if (rx.isPresent() && ry.isPresent() && rw.isPresent() && rh.isPresent()) {
                                if (rw.getAsDouble() < 0.0 || rh.getAsDouble() < 0.0) {
                                    finiteErrs.add("negative rect dimension on " + relId);
                                    continue;
                                }
                                Box box = new Box(
                                        attrs.getOrDefault("data-rel-id", ""),
                                        rx.getAsDouble(),
                                        ry.getAsDouble(),
                                        rw.getAsDouble(),
                                        rh.getAsDouble()
                                );
                                switch (role) {
                                    case "edge-label" -> labels.add(box);
                                    case "container" -> containers.add(box);
                                    case "legend" -> legends.add(box);
                                    default -> {}
                                }
                            }
                        }
                    }
                } else if (ev == XMLStreamConstants.END_ELEMENT) {
                    if ("foreignobject".equals(reader.getLocalName().toLowerCase(Locale.ROOT)) && foreignObjectDepth > 0) {
                        foreignObjectDepth--;
                    }
                }
            }
        } catch (XMLStreamException ex) {
            finiteErrs.add("StAX XML error: " + ex.getMessage());
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (XMLStreamException ignored) {
                    // Best-effort close after StAX traversal.
                }
            }
        }

        checks.add(new GateResult("finite_svg", finiteErrs.isEmpty(), finiteErrs));

        List<Segment> allSegs = new ArrayList<>();
        routes.values().forEach(allSegs::addAll);
        List<String> nonOrth = new ArrayList<>();
        for (Segment s : allSegs) {
            if (!s.isOrthogonal()) {
                nonOrth.add(s.relId());
            }
        }
        checks.add(new GateResult("orthogonal_arrows", nonOrth.isEmpty(), nonOrth));

        List<String> labelErrs = new ArrayList<>();
        for (Box lbl : labels) {
            for (Segment s : allSegs) {
                if (!lbl.ownerId().isEmpty() && lbl.ownerId().equals(s.relId())) {
                    continue;
                }
                if (boxSegmentClearance(lbl, s) + EPS < 4.0) {
                    labelErrs.add(lbl.ownerId() + "<->" + s.relId());
                }
            }
        }
        checks.add(new GateResult("label_route_clearance", labelErrs.isEmpty(), labelErrs));

        List<String> crossErrs = new ArrayList<>();
        List<String> corridorErrs = new ArrayList<>();
        List<String> keys = new ArrayList<>(routes.keySet());
        for (int i = 0; i < keys.size(); i++) {
            for (int j = i + 1; j < keys.size(); j++) {
                for (Segment a : routes.getOrDefault(keys.get(i), List.of())) {
                    for (Segment b : routes.getOrDefault(keys.get(j), List.of())) {
                        if (properCrossing(a, b)) {
                            crossErrs.add(a.relId() + "x" + b.relId());
                        }
                        if (collinearOverlap(a, b) >= 8.0 - EPS) {
                            corridorErrs.add(a.relId() + "//" + b.relId());
                        }
                    }
                }
            }
        }
        checks.add(new GateResult("relationship_crossings", crossErrs.isEmpty(), crossErrs));
        checks.add(new GateResult("relationship_corridors", corridorErrs.isEmpty(), corridorErrs));

        List<String> borderErrs = new ArrayList<>();
        for (Box c : containers) {
            List<Segment> edges = List.of(
                    new Segment("b", c.x(), c.y(), c.x2(), c.y()),
                    new Segment("b", c.x(), c.y2(), c.x2(), c.y2()),
                    new Segment("b", c.x(), c.y(), c.x(), c.y2()),
                    new Segment("b", c.x2(), c.y(), c.x2(), c.y2())
            );
            for (Segment s : allSegs) {
                for (Segment e : edges) {
                    if (collinearOverlap(s, e) > EPS) {
                        borderErrs.add(s.relId());
                    }
                }
            }
        }
        checks.add(new GateResult("container_border_runs", borderErrs.isEmpty(), borderErrs));

        List<String> rhythmErrs = new ArrayList<>();
        for (Map.Entry<String, List<Segment>> entry : routes.entrySet()) {
            List<Segment> segs = entry.getValue();
            for (int idx = 0; idx < segs.size(); idx++) {
                boolean interior = idx > 0 && idx < segs.size() - 1;
                double floor = interior ? 16.0 : 8.0;
                if (segs.get(idx).length() + EPS < floor) {
                    rhythmErrs.add(entry.getKey() + "[" + idx + "]");
                }
            }
        }
        checks.add(new GateResult("route_rhythm", rhythmErrs.isEmpty(), rhythmErrs));

        List<String> legendErrs = new ArrayList<>();
        for (Box leg : legends) {
            for (Segment s : allSegs) {
                if (boxSegmentClearance(leg, s) + EPS < 12.0) {
                    legendErrs.add(s.relId());
                }
            }
        }
        checks.add(new GateResult("legend_clearance", legendErrs.isEmpty(), legendErrs));

        boolean allOk = checks.stream().allMatch(GateResult::ok);
        return new ValidationReport(allOk, checks);
    }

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
        int len = d.length();
        int i = 0;
        while (i < len) {
            char c = d.charAt(i);
            if (Character.isWhitespace(c) || c == ',') {
                i++;
                continue;
            }
            if ("MLHVQZmlhvqz".indexOf(c) >= 0) {
                toks.add(String.valueOf(c));
                i++;
                continue;
            }
            if (d.startsWith("NaN", i)) {
                toks.add("NaN");
                i += 3;
                continue;
            }
            if (d.startsWith("Infinity", i)) {
                toks.add("Infinity");
                i += 8;
                continue;
            }
            if (d.startsWith("-Infinity", i)) {
                toks.add("-Infinity");
                i += 9;
                continue;
            }
            int start = i;
            if (c == '+' || c == '-') {
                i++;
            }
            boolean hasDigits = false;
            while (i < len && Character.isDigit(d.charAt(i))) {
                hasDigits = true;
                i++;
            }
            if (i < len && d.charAt(i) == '.') {
                i++;
                while (i < len && Character.isDigit(d.charAt(i))) {
                    hasDigits = true;
                    i++;
                }
            }
            if (hasDigits) {
                if (i < len && (d.charAt(i) == 'e' || d.charAt(i) == 'E')) {
                    int expPos = i + 1;
                    if (expPos < len && (d.charAt(expPos) == '+' || d.charAt(expPos) == '-')) {
                        expPos++;
                    }
                    int expStart = expPos;
                    while (expPos < len && Character.isDigit(d.charAt(expPos))) {
                        expPos++;
                    }
                    if (expPos > expStart) {
                        i = expPos;
                    }
                }
                toks.add(d.substring(start, i));
                continue;
            }
            // Emit unrecognized character so parsePathSegments fails closed.
            toks.add(String.valueOf(c));
            i = start + 1;
        }
        return toks;
    }

    private static List<Segment> parsePathSegments(String d, String relId, List<String> finiteErrs) {
        List<String> toks = tokenizePath(d);
        if (toks.isEmpty()) {
            finiteErrs.add("empty path on " + relId);
            return List.of();
        }
        List<Segment> segs = new ArrayList<>();
        int idx = 0;
        String cmd = "";
        double cx = 0.0;
        double cy = 0.0;
        double mx = 0.0;
        double my = 0.0;
        boolean hasPt = false;
        while (idx < toks.size()) {
            String t = toks.get(idx);
            if (t.length() == 1 && "MLHVQZmlhvqz".indexOf(t.charAt(0)) >= 0) {
                cmd = t;
                idx++;
                if ("Z".equalsIgnoreCase(cmd)) {
                    if (hasPt && (Math.abs(cx - mx) > EPS || Math.abs(cy - my) > EPS)) {
                        segs.add(new Segment(relId, cx, cy, mx, my));
                        cx = mx;
                        cy = my;
                    }
                    continue;
                }
            }
            if ("M".equals(cmd) || "L".equals(cmd)) {
                if (idx + 1 >= toks.size()) {
                    finiteErrs.add("truncated " + cmd + " on " + relId);
                    return List.of();
                }
                OptionalDouble nx = parseFiniteDouble(toks.get(idx++));
                OptionalDouble ny = parseFiniteDouble(toks.get(idx++));
                if (nx.isEmpty() || ny.isEmpty()) {
                    finiteErrs.add("non-finite coord on " + relId);
                    return List.of();
                }
                if ("L".equals(cmd) && hasPt) {
                    segs.add(new Segment(relId, cx, cy, nx.getAsDouble(), ny.getAsDouble()));
                } else if ("M".equals(cmd)) {
                    mx = nx.getAsDouble();
                    my = ny.getAsDouble();
                }
                cx = nx.getAsDouble();
                cy = ny.getAsDouble();
                hasPt = true;
                cmd = "L";
            } else if ("H".equals(cmd) && idx < toks.size() && hasPt) {
                OptionalDouble nx = parseFiniteDouble(toks.get(idx++));
                if (nx.isEmpty()) {
                    finiteErrs.add("non-finite H on " + relId);
                    return List.of();
                }
                segs.add(new Segment(relId, cx, cy, nx.getAsDouble(), cy));
                cx = nx.getAsDouble();
            } else if ("V".equals(cmd) && idx < toks.size() && hasPt) {
                OptionalDouble ny = parseFiniteDouble(toks.get(idx++));
                if (ny.isEmpty()) {
                    finiteErrs.add("non-finite V on " + relId);
                    return List.of();
                }
                segs.add(new Segment(relId, cx, cy, cx, ny.getAsDouble()));
                cy = ny.getAsDouble();
            } else {
                finiteErrs.add("unsupported path token " + t + " on " + relId);
                return List.of();
            }
        }
        if (segs.isEmpty()) {
            finiteErrs.add("empty path on " + relId);
        }
        return segs;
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
