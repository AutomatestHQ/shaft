package com.shaft.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Clean-room Wave SEG security planner, PoC-gated SARIF 2.1.0 evaluator, and spec-to-test drift auditor. */
public final class SegSecurityAndSpecDriftGate {
    private static final int MAX_TEST_BYTES = 1_048_576;
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "localhost", "::1", "[::1]");
    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");
    private static final Set<String> WRITE_VERBS = Set.of("POST", "PUT", "PATCH");
    private static final Set<String> SKIPPED_DIRS = Set.of(".git", "target", "build", "node_modules", ".idea");
    private static final Map<String, String> TOOLSET_SIGNALS = Map.of("openapi", "api", "graphql", "api",
            "playwright", "web", "selenium", "web", "appium", "mobile", "android", "mobile", "jdbc", "database", "sql", "database");
    private static final List<String> TOOLSET_ORDER = List.of("api", "web", "mobile", "database");
    private static final Map<Character, String> JSON_ESCAPES = Map.of('\\', "\\\\", '"', "\\\"",
            '\n', "\\n", '\r', "\\r", '\t', "\\t", '\b', "\\b", '\f', "\\f");
    private static final Pattern OBL_PATTERN = Pattern.compile(
            "^\\s*-\\s*\\[(TEST-OBL-[A-Za-z0-9_-]+)]\\s*`([A-Za-z_][A-Za-z0-9_]*)`\\s*:\\s*(.+)$", Pattern.MULTILINE);
    private static final Pattern TEST_ANN = Pattern.compile("@([A-Za-z0-9_.]+)\\b");
    private static final Set<String> TEST_ANNOTATION_NAMES = Set.of("Test", "ParameterizedTest", "RepeatedTest", "TestFactory");
    private static final Pattern MODIFIERS = Pattern.compile("\\s*(?:(?:public|protected|private|static|final|synchronized|default)\\s+)*");
    private static final Pattern IDENT = Pattern.compile("\\s*([A-Za-z_][A-Za-z0-9_.]*)");
    private static final Pattern METHOD_NAME = Pattern.compile("\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*\\(");
    private static final Pattern AUTH_ROUTE = Pattern.compile("(?i)(?:^|/)(?:login|token|auth|signin|oauth)(?:/|$|\\?)");
    private static final Pattern PATH_PARAM = Pattern.compile("\\{[A-Za-z0-9_]+}|:[A-Za-z0-9_]+");

    /** Vulnerability severity tiers aligned with Strix {@code --fail-on}. */
    public enum Severity { LOW(1), MEDIUM(2), HIGH(3), CRITICAL(4); private final int rank; Severity(int rank) { this.rank = rank; } public int rank() { return rank; } }
    /** Spec-vs-test drift categories aligned with EGM {@code /egm-drift-report}. */
    public enum DriftCategory { MISSING_TEST_IMPLEMENTATION, DELIBERATE_TEST_CHANGE, UNEXPLAINED_SPEC_DRIFT }
    /** Planned SHAFT {@code RestActions}/{@code BrowserActions} security test hypothesis. */
    public record SecurityHypothesis(String method, String route, String checkClass, String shaftSurface) {}
    /** Candidate security finding with optional reproducible PoC receipt. */
    public record CandidateFinding(String ruleId, Severity severity, String relativeFile, boolean pocVerified, String pocReceipt) {
        public CandidateFinding { Objects.requireNonNull(severity, "severity"); }
    }
    /** Result of PoC-gated diff-scoped SARIF 2.1.0 evaluation. */
    public record SarifGateResult(int exitCode, List<CandidateFinding> verifiedFindings, String sarifJson) {
        public SarifGateResult {
            verifiedFindings = List.copyOf(verifiedFindings);
        }
    }
    /** Single spec-vs-test drift record. */
    public record DriftRecord(String obligationId, String testMethod, DriftCategory category, String detail) {}
    private SegSecurityAndSpecDriftGate() { throw new IllegalStateException("Utility class"); }

    /** Verifies target base URL is loopback or leased and routes are relative, then plans OWASP checks. */
    public static List<SecurityHypothesis> planEndpointHypotheses(
            String baseUrl, List<String> methodRoutes, Set<String> leasedHosts) {
        Objects.requireNonNull(baseUrl, "baseUrl");
        URI uri = URI.create(baseUrl.trim());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!ALLOWED_SCHEMES.contains(scheme) || !allowedHosts(leasedHosts).contains(host)) {
            throw new SecurityException("DAST_TARGET_NOT_AUTHORIZED:" + baseUrl);
        }
        List<SecurityHypothesis> out = new ArrayList<>();
        for (String entry : methodRoutes == null ? List.<String>of() : methodRoutes) addHypothesesForRoute(entry, out);
        return List.copyOf(out);
    }

    /** Filters findings to PoC-verified diff-scoped hits (empty diff matches nothing) and emits SARIF 2.1.0. */
    public static SarifGateResult evaluatePocFindings(
            List<CandidateFinding> candidates, Set<String> changedPaths, Severity failOn) {
        Objects.requireNonNull(failOn, "failOn");
        Set<String> normChanged = normalizePaths(changedPaths);
        List<CandidateFinding> verified = new ArrayList<>();
        StringBuilder resultsJson = new StringBuilder();
        int blocking = 0;
        for (CandidateFinding f : candidates == null ? List.<CandidateFinding>of() : candidates) {
            String normFile = eligibleNormalizedFile(f, normChanged);
            if (normFile.isEmpty()) continue;
            verified.add(f);
            if (f.severity().rank() >= failOn.rank()) blocking++;
            appendSarifResult(resultsJson, f, normFile, verified.size() - 1);
        }
        String sarif = "{\"version\":\"2.1.0\",\"runs\":[{\"tool\":{\"driver\":{\"name\":\"SHAFT-SEG-PocGate\"}},"
                + "\"results\":[" + resultsJson + "]}]}";
        return new SarifGateResult(blocking > 0 ? 2 : 0, List.copyOf(verified), sarif);
    }

    /** Stateless Goldfish spec-vs-test drift check using {@code NOFOLLOW_LINKS} bounded reads. */
    public static List<DriftRecord> auditSpecToTestDrift(
            String specMarkdown, Path testRoot, Map<String, String> deliberateWaivers) throws IOException {
        Set<String> discoveredTests = collectTestMethodsSafely(testRoot);
        Map<String, String> waivers = deliberateWaivers == null ? Map.of() : deliberateWaivers;
        List<DriftRecord> drift = new ArrayList<>();
        Set<String> declared = new HashSet<>();
        Matcher m = OBL_PATTERN.matcher(specMarkdown == null ? "" : specMarkdown);
        while (m.find()) recordObligationDrift(m.group(1), m.group(2), m.group(3).trim(), discoveredTests, waivers, declared, drift);
        // Only flag untracked tests when the spec declares at least one obligation.
        if (!declared.isEmpty()) addExtraTestDrift(discoveredTests, declared, waivers, drift);
        return List.copyOf(drift);
    }
    /** Read-only codebase-signal recommender returning at most 2 SHAFT toolsets beyond gateway. */
    public static List<String> recommendShaftToolsets(Set<String> projectSignals) {
        if (projectSignals == null || projectSignals.isEmpty()) return List.of();
        Set<String> matched = new HashSet<>();
        for (String signal : projectSignals) {
            String mapped = signal == null ? null : TOOLSET_SIGNALS.get(signal.trim().toLowerCase(Locale.ROOT));
            if (mapped != null) matched.add(mapped);
        }
        List<String> picks = new ArrayList<>();
        for (String toolset : TOOLSET_ORDER) if (matched.contains(toolset)) picks.add(toolset);
        return List.copyOf(picks.subList(0, Math.min(2, picks.size())));
    }
    private static Set<String> allowedHosts(Set<String> leasedHosts) {
        Set<String> allowed = new HashSet<>(LOOPBACK);
        if (leasedHosts != null) for (String h : leasedHosts) if (!isBlank(h)) allowed.add(h.trim().toLowerCase(Locale.ROOT));
        return allowed;
    }
    private static void addHypothesesForRoute(String entry, List<SecurityHypothesis> out) {
        if (isBlank(entry)) return;
        String[] parts = entry.trim().split("\\s+", 2);
        String verb = parts[0].toUpperCase(Locale.ROOT), route = parts.length > 1 ? parts[1].trim() : "/";
        if (!isRelativeRoute(route)) throw new SecurityException("DAST_ROUTE_NOT_AUTHORIZED:" + route);
        addIf(out, PATH_PARAM.matcher(route).find(), verb, route, "BOLA_IDOR_CROSS_TENANT", "RestActions");
        addIf(out, WRITE_VERBS.contains(verb), verb, route, "MASS_ASSIGNMENT_AND_AUTHZ", "RestActions");
        addIf(out, AUTH_ROUTE.matcher(route).find(), verb, route, "JWT_CLAIM_AND_SESSION_FIXATION", "RestActions");
        addIf(out, "GET".equals(verb) && !route.startsWith("/api/"), verb, route, "DOM_XSS_AND_CSRF_FLOW", "BrowserActions");
    }

    private static boolean isRelativeRoute(String r) {
        if (!r.startsWith("/") || r.startsWith("//") || r.contains("://") || r.indexOf('\\') >= 0) return false;
        for (int i = 0; i < r.length(); i++) if (r.charAt(i) < 0x20 || r.charAt(i) == 0x7F) return false;
        for (String seg : r.split("/", -1)) if ("..".equals(seg)) return false;
        return true;
    }
    private static void addIf(List<SecurityHypothesis> out, boolean cond, String v, String r, String cls, String surf) { if (cond) out.add(new SecurityHypothesis(v, r, cls, surf)); }
    private static Set<String> normalizePaths(Set<String> paths) {
        Set<String> out = new HashSet<>();
        if (paths != null) for (String p : paths) { String n = normalizeRelPath(p); if (!n.isEmpty()) out.add(n); }
        return out;
    }
    private static String normalizeRelPath(String raw) {
        if (isBlank(raw) || raw.indexOf('\0') >= 0) return "";
        String unix = raw.replace('\\', '/');
        if (unix.startsWith("/") || (unix.length() >= 2 && unix.charAt(1) == ':')) return "";
        Deque<String> stack = new ArrayDeque<>();
        for (String seg : unix.split("/", -1)) if (!applySegment(stack, seg)) return "";
        if (stack.isEmpty()) return "";
        List<String> ordered = new ArrayList<>(stack); Collections.reverse(ordered); return String.join("/", ordered);
    }
    private static boolean applySegment(Deque<String> stack, String seg) {
        if (seg.isEmpty() || ".".equals(seg)) return true;
        if (!"..".equals(seg)) { stack.push(seg); return true; }
        if (stack.isEmpty()) return false; stack.pop(); return true;
    }
    private static String eligibleNormalizedFile(CandidateFinding f, Set<String> normChanged) {
        if (f == null || !f.pocVerified() || isBlank(f.ruleId()) || isBlank(f.pocReceipt()) || normChanged.isEmpty()) return "";
        String normFile = normalizeRelPath(f.relativeFile()); return (!normFile.isEmpty() && normChanged.contains(normFile)) ? normFile : "";
    }
    private static void appendSarifResult(StringBuilder out, CandidateFinding f, String normFile, int idx) {
        if (idx > 0) out.append(',');
        String lvl = f.severity().rank() >= Severity.HIGH.rank() ? "error" : "warning";
        out.append("{\"ruleId\":\"").append(escapeJson(f.ruleId())).append("\",\"level\":\"").append(lvl)
                .append("\",\"message\":{\"text\":\"").append(escapeJson(f.pocReceipt()))
                .append("\"},\"locations\":[{\"physicalLocation\":{\"artifactLocation\":{\"uri\":\"")
                .append(escapeJson(encodeSarifUri(normFile))).append("\"}}}]}");
    }
    private static String encodeSarifUri(String path) { return path.replace("%", "%25").replace("#", "%23").replace("?", "%3F").replace(" ", "%20"); }
    private static void recordObligationDrift(String id, String method, String desc, Set<String> discovered, Map<String, String> waivers, Set<String> declared, List<DriftRecord> drift) {
        declared.add(method);
        if (discovered.contains(method)) return;
        String waiver = waivers.get(id) != null ? waivers.get(id) : waivers.get(method);
        drift.add(waiver != null ? new DriftRecord(id, method, DriftCategory.DELIBERATE_TEST_CHANGE, waiver)
                : new DriftRecord(id, method, DriftCategory.MISSING_TEST_IMPLEMENTATION, desc));
    }
    private static void addExtraTestDrift(Set<String> discovered, Set<String> declared, Map<String, String> waivers, List<DriftRecord> drift) {
        List<String> extras = new ArrayList<>(discovered); Collections.sort(extras);
        for (String extra : extras) if (!declared.contains(extra) && !waivers.containsKey(extra)) {
            drift.add(new DriftRecord("UNTRACKED", extra, DriftCategory.UNEXPLAINED_SPEC_DRIFT, "Test exists without spec obligation"));
        }
    }
    private static Set<String> collectTestMethodsSafely(Path root) throws IOException {
        if (root == null || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return Set.of();
        Set<String> methods = new LinkedHashSet<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) { return (!dir.equals(root) && shouldSkipDir(dir, attrs)) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE; }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!attrs.isSymbolicLink() && attrs.isRegularFile() && file.toString().endsWith(".java") && attrs.size() <= MAX_TEST_BYTES) scanTestFile(file, methods);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path file, IOException exc) { return FileVisitResult.CONTINUE; }
        });
        return methods;
    }

    private static boolean shouldSkipDir(Path dir, BasicFileAttributes attrs) {
        Path name = dir.getFileName();
        return (name != null && SKIPPED_DIRS.contains(name.toString())) || attrs.isSymbolicLink() || Files.isSymbolicLink(dir);
    }
    private static void scanTestFile(Path file, Set<String> methods) {
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buf = in.readNBytes(MAX_TEST_BYTES + 1);
            if (buf.length > MAX_TEST_BYTES) return;
            String code = stripJavaCommentsAndStrings(new String(buf, StandardCharsets.UTF_8));
            Matcher tm = TEST_ANN.matcher(code);
            while (tm.find()) {
                String annName = tm.group(1);
                int dot = annName.lastIndexOf('.');
                if (!TEST_ANNOTATION_NAMES.contains(dot >= 0 ? annName.substring(dot + 1) : annName)) {
                    continue;
                }
                String name = extractMethodName(code, skipAnnotations(code, tm.end()));
                if (!name.isEmpty()) methods.add(name);
            }
        } catch (IOException ignored) { /* Skip unreadable or symlink-swapped file cleanly */ }
    }
    private static String extractMethodName(String code, int pos) {
        Matcher mod = MODIFIERS.matcher(code).region(pos, code.length());
        int i = mod.lookingAt() ? mod.end() : pos;
        Matcher ret = IDENT.matcher(code).region(i, code.length());
        if (!ret.lookingAt()) return "";
        i = skipBalanced(code, skipWs(code, ret.end()), '<', '>');
        Matcher fn = METHOD_NAME.matcher(code).region(i, code.length());
        return fn.lookingAt() ? fn.group(1) : "";
    }
    private static int skipAnnotations(String s, int pos) {
        int i = skipWs(s, pos);
        while (i < s.length() && (s.charAt(i) == '(' || s.charAt(i) == '@')) {
            i = skipWs(s, s.charAt(i) == '(' ? skipBalanced(s, i, '(', ')') : skipAnnName(s, i));
        }
        return i;
    }
    private static int skipAnnName(String s, int i) {
        while (i < s.length() && (s.charAt(i) == '@' || Character.isJavaIdentifierPart(s.charAt(i)) || s.charAt(i) == '.')) i++;
        return i;
    }
    private static int skipBalanced(String s, int start, char open, char close) {
        if (start >= s.length() || s.charAt(start) != open) return start;
        int depth = 1, i = start + 1;
        while (i < s.length() && depth > 0) {
            char c = s.charAt(i++);
            if (c == open) depth++; else if (c == close) depth--;
        }
        return i;
    }
    private static String stripJavaCommentsAndStrings(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0, n = s.length();
        while (i < n) {
            int next = skipCommentOrLiteral(s, i, n);
            if (next > i) { out.append(' '); i = next; } else out.append(s.charAt(i++));
        }
        return out.toString();
    }
    private static int skipCommentOrLiteral(String s, int i, int n) {
        if (s.startsWith("//", i)) { int e = s.indexOf('\n', i); return e < 0 ? n : e; }
        if (s.startsWith("/*", i)) { int e = s.indexOf("*/", i + 2); return e < 0 ? n : e + 2; }
        if (s.startsWith("\"\"\"", i)) return skipTextBlock(s, i + 3, n);
        char c = s.charAt(i);
        return (c == '"' || c == '\'') ? skipQuoted(s, i + 1, n, c) : i;
    }
    private static int skipTextBlock(String s, int i, int n) {
        while (i < n) {
            if (s.charAt(i) == '\\') { i += 2; continue; }
            if (s.startsWith("\"\"\"", i)) { i += 3; while (i < n && s.charAt(i) == '"') { i++; } return i; }
            i++;
        }
        return n;
    }
    private static int skipQuoted(String s, int i, int n, char q) {
        while (i < n) { char c = s.charAt(i++); if (c == '\\') i++; else if (c == q) return i; }
        return n;
    }
    private static int skipWs(String s, int i) { while (i < s.length() && Character.isWhitespace(s.charAt(i))) { i++; } return i; }
    private static boolean isBlank(String s) { return s == null || s.isBlank(); }
    private static String escapeJson(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i); String esc = JSON_ESCAPES.get(c);
            if (esc != null) sb.append(esc);
            else if (c < 0x20 || isLoneSurrogate(raw, i, c)) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.toString();
    }
    private static boolean isLoneSurrogate(String s, int i, char c) {
        if (Character.isHighSurrogate(c)) return i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1));
        return Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(s.charAt(i - 1)));
    }
}
