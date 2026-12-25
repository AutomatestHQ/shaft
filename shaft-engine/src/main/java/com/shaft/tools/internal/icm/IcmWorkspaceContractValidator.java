package com.shaft.tools.internal.icm;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Pure-JDK validator for ICM (Interpretable Context Methodology) stage-structured
 * test-engineering and journey-evidence workspaces. Zero external dependencies.
 */
public final class IcmWorkspaceContractValidator {
    public static final int MAX_AGENTS_LINES = 60;
    public static final int MAX_STAGE_TOKENS = 8_000;
    public static final int MAX_FILE_BYTES = 1024 * 1024;
    public static final String POINTER_TOKEN = "@AGENTS.md";

    private static final Pattern STAGE_DIR_PATTERN = Pattern.compile("^(\\d{2})_([a-z0-9][a-z0-9_-]*)$");
    private static final Pattern FAIL_VERDICT = Pattern.compile("^fail:\\s*(\\S.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHECK_UNIVERSE = Pattern.compile("\\b(LIVE|LEFTOVER|GHOST)\\b");
    private static final Pattern HEADING_LINE = Pattern.compile("(?m)^(#{1,6})\\s+(.+)$");
    private static final List<String> REQUIRED_SECTIONS = List.of(
            "inputs", "do not load", "write scope", "outputs", "check");
    private static final List<String> REQUIRED_IMPACT_MARKERS = List.of(
            "hits", "does not hit", "looks-like-but-is-not");

    public enum Universe { LIVE, LEFTOVER, GHOST }
    public record CheckVerdict(boolean passed, String reason, String rawFirstLine) { }
    public record StageReport(
            String stageId, Path stageDir, int estimatedTokens,
            CheckVerdict verdict, boolean haltedByUpstream, List<String> violations) {
        public StageReport { violations = List.copyOf(violations); }
    }
    public record ValidationReport(
            boolean valid, int agentsLineCount, boolean pointerValid,
            String workspaceDigestSha256, List<StageReport> stages, List<String> violations) {
        public ValidationReport {
            stages = List.copyOf(stages);
            violations = List.copyOf(violations);
        }
    }

    public static int estimateTokens(String text) {
        return (text == null || text.isEmpty()) ? 0 : (int) Math.min(Integer.MAX_VALUE, (text.length() + 3L) / 4L);
    }

    /** Resolve {@code candidate} under {@code root}, rejecting symlinks on any segment and traversal (CWE-59). */
    public static Path resolveContained(Path root, Path candidate) throws IOException {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(candidate, "candidate");
        Path realRoot = root.toRealPath();
        Path rootNorm = root.toAbsolutePath().normalize();
        Path rel = extractRelative(rootNorm, realRoot, candidate);
        Deque<String> stack = new ArrayDeque<>();
        for (Path segment : rel) {
            String name = segment.toString();
            if (name.isEmpty() || ".".equals(name)) {
                continue;
            }
            if ("..".equals(name)) {
                if (stack.isEmpty()) {
                    throw new SecurityException("CWE-59 path traversal rejected: " + candidate);
                }
                stack.removeLast();
                continue;
            }
            stack.addLast(name);
            Path cur = buildPath(realRoot, stack);
            if (Files.isSymbolicLink(cur)) {
                throw new SecurityException("CWE-59 symlink rejected: " + candidate);
            }
        }
        Path resolved = buildPath(realRoot, stack);
        if (Files.exists(resolved, LinkOption.NOFOLLOW_LINKS)) {
            Path realTarget = resolved.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (Files.isSymbolicLink(realTarget) || !realTarget.startsWith(realRoot)) {
                throw new SecurityException("CWE-59 escaped root: " + candidate);
            }
            return realTarget;
        }
        return resolved;
    }

    private static Path extractRelative(Path rootNorm, Path realRoot, Path candidate) {
        if (!candidate.isAbsolute()) {
            return candidate;
        }
        Path candAbs = candidate.toAbsolutePath();
        if (candAbs.startsWith(realRoot)) {
            return realRoot.relativize(candAbs);
        }
        if (candAbs.startsWith(rootNorm)) {
            return rootNorm.relativize(candAbs);
        }
        throw new SecurityException("CWE-59 path traversal rejected: " + candidate);
    }

    private static Path buildPath(Path base, Deque<String> segments) {
        Path cur = base;
        for (String seg : segments) {
            cur = cur.resolve(seg);
        }
        return cur;
    }

    /** Read a bounded strict-UTF-8 regular non-symlink file inside {@code root}. */
    public static String readRegularUtf8(Path root, Path file) throws IOException {
        Path safe = resolveContained(root, file);
        BasicFileAttributes attrs = Files.readAttributes(safe, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
            throw new SecurityException("Non-regular file rejected: " + file);
        }
        // JDK Files.newInputStream lacks O_NONBLOCK; pre-check NOFOLLOW regular-file attributes above.
        try (InputStream in = Files.newInputStream(safe, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(MAX_FILE_BYTES + 1);
            if (bytes.length > MAX_FILE_BYTES) {
                throw new SecurityException("File exceeds " + MAX_FILE_BYTES + " byte cap: " + file);
            }
            try {
                return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException e) {
                throw new SecurityException("Invalid UTF-8 content rejected: " + file, e);
            }
        }
    }

    public static List<String> detectCaseFoldCollisions(Path root) throws IOException {
        Objects.requireNonNull(root, "root");
        List<String> collisions = new ArrayList<>();
        BasicFileAttributes rootAttrs = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (rootAttrs.isSymbolicLink() || !rootAttrs.isDirectory()) {
            collisions.add("CWE-59 symlink root rejected");
            return collisions;
        }
        Path realRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
        try (Stream<Path> walk = Files.walk(realRoot)) {
            List<Path> entries = walk.filter(e -> !e.equals(realRoot))
                    .sorted(Comparator.comparing(e -> realRoot.relativize(e).toString()))
                    .toList();
            Map<Path, Map<String, String>> byParent = new HashMap<>();
            for (Path entry : entries) {
                recordEntryCollision(realRoot, entry, byParent, collisions);
            }
        }
        collisions.sort(String::compareTo);
        return collisions;
    }

    private static void recordEntryCollision(
            Path realRoot, Path entry, Map<Path, Map<String, String>> byParent, List<String> collisions) {
        if (Files.isSymbolicLink(entry)) {
            collisions.add("CWE-59 symlink detected in workspace: " + realRoot.relativize(entry));
            return;
        }
        Path parent = Objects.requireNonNull(entry.getParent(), "parent");
        String name = Objects.requireNonNull(entry.getFileName(), "fileName").toString();
        String prev = byParent.computeIfAbsent(parent, k -> new HashMap<>())
                .putIfAbsent(name.toLowerCase(Locale.ROOT), name);
        if (prev != null && !prev.equals(name)) {
            collisions.add("CASE_FOLD_COLLISION: " + realRoot.relativize(parent) + " has '" + prev + "' and '" + name + "'");
        }
    }

    public static CheckVerdict parseCheckVerdict(String checkMarkdown) {
        if (checkMarkdown == null) {
            return new CheckVerdict(false, "missing check.md content", "");
        }
        String normalized = checkMarkdown.startsWith("\uFEFF") ? checkMarkdown.substring(1) : checkMarkdown;
        String firstLine = normalized.lines().findFirst().orElse("").trim();
        if (firstLine.equalsIgnoreCase("pass")) {
            return new CheckVerdict(true, "", firstLine);
        }
        Matcher m = FAIL_VERDICT.matcher(firstLine);
        return m.matches()
                ? new CheckVerdict(false, m.group(1).trim(), firstLine)
                : new CheckVerdict(false, "first line must be 'pass' or 'fail: <reason>'", firstLine);
    }

    public static List<String> validateImpactCard(String markdown) {
        List<String> errors = new ArrayList<>();
        if (markdown == null || markdown.isBlank()) {
            errors.add("IMPACT_CARD_EMPTY");
            return errors;
        }
        for (String marker : REQUIRED_IMPACT_MARKERS) {
            if (!Pattern.compile("(?im)^\\s*(?:#{1,6}\\s+|[-*]\\s+)?" + Pattern.quote(marker) + "(?![\\w-])")
                    .matcher(markdown).find()) {
                errors.add("IMPACT_CARD_MISSING_SECTION: " + marker);
            }
        }
        Set<Universe> found = EnumSet.noneOf(Universe.class);
        Matcher um = CHECK_UNIVERSE.matcher(markdown);
        while (um.find()) {
            found.add(Universe.valueOf(um.group(1)));
        }
        for (Universe u : Universe.values()) {
            if (!found.contains(u)) {
                errors.add("IMPACT_CARD_MISSING_UNIVERSE: " + u.name());
            }
        }
        return errors;
    }

    public ValidationReport validateWorkspace(Path workspaceRoot) throws IOException {
        Objects.requireNonNull(workspaceRoot, "workspaceRoot");
        List<String> violations = new ArrayList<>();
        if (!Files.isDirectory(workspaceRoot, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(workspaceRoot)) {
            violations.add("WORKSPACE_ROOT_INVALID");
            return new ValidationReport(false, 0, false, "", List.of(), violations);
        }
        violations.addAll(detectCaseFoldCollisions(workspaceRoot));
        StringBuilder digestBuf = new StringBuilder();
        int agentsLines = validateAgentsMd(workspaceRoot, violations, digestBuf);
        boolean pointerValid = validatePointerFile(workspaceRoot, violations, digestBuf);
        List<StageReport> stageReports = validateStages(workspaceRoot, violations, digestBuf);
        boolean allValid = violations.isEmpty()
                && stageReports.stream().allMatch(s -> s.violations().isEmpty() && !s.haltedByUpstream());
        return new ValidationReport(allValid, agentsLines, pointerValid, sha256Hex(digestBuf.toString()), stageReports, violations);
    }

    private static int validateAgentsMd(Path root, List<String> violations, StringBuilder digestBuf) throws IOException {
        Path agentsMd = root.resolve("AGENTS.md");
        if (!Files.exists(agentsMd, LinkOption.NOFOLLOW_LINKS)) {
            violations.add("MISSING_AGENTS_MD");
            return 0;
        }
        Optional<String> text = readUtf8OrRecord(root, agentsMd, violations);
        if (text.isEmpty()) {
            return 0;
        }
        appendDigestEntry(digestBuf, "AGENTS.md", text.get());
        int lines = text.get().isEmpty() ? 0 : (int) text.get().lines().count();
        if (lines > MAX_AGENTS_LINES) {
            violations.add("AGENTS_MD_TOO_LONG: " + lines + " > " + MAX_AGENTS_LINES);
        }
        return lines;
    }

    private static boolean validatePointerFile(Path root, List<String> violations, StringBuilder digestBuf) throws IOException {
        Path claudeMd = root.resolve("CLAUDE.md");
        if (!Files.exists(claudeMd, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        Optional<String> text = readUtf8OrRecord(root, claudeMd, violations);
        if (text.isEmpty()) {
            return false;
        }
        appendDigestEntry(digestBuf, "CLAUDE.md", text.get());
        List<String> nonBlank = text.get().lines().map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (nonBlank.size() != 1 || !POINTER_TOKEN.equals(nonBlank.getFirst())) {
            violations.add("POINTER_INVALID: CLAUDE.md must be a 1-line '@AGENTS.md' pointer");
            return false;
        }
        return true;
    }

    private static List<StageReport> validateStages(Path root, List<String> globalViolations, StringBuilder digestBuf) throws IOException {
        Path stagesRoot = root.resolve("stages");
        if (!Files.isDirectory(stagesRoot, LinkOption.NOFOLLOW_LINKS)) {
            globalViolations.add("MISSING_STAGES_DIR");
            return List.of();
        }
        List<Path> stageDirs;
        try (Stream<Path> s = Files.list(stagesRoot)) {
            stageDirs = s.filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing(p -> Objects.requireNonNull(p.getFileName(), "stageDir").toString()))
                    .toList();
        }
        if (stageDirs.isEmpty()) {
            globalViolations.add("NO_STAGES_FOUND");
            return List.of();
        }
        List<StageReport> reports = new ArrayList<>();
        Set<String> seenPrefixes = new HashSet<>();
        boolean haltDownstream = false;
        for (Path stageDir : stageDirs) {
            StageReport report = validateSingleStage(root, stageDir, haltDownstream, seenPrefixes, digestBuf);
            haltDownstream = haltDownstream || !report.violations().isEmpty() || !report.verdict().passed();
            reports.add(report);
        }
        return reports;
    }

    private static StageReport validateSingleStage(
            Path root, Path stageDir, boolean halted, Set<String> seenPrefixes, StringBuilder digestBuf) throws IOException {
        String dirName = Objects.requireNonNull(stageDir.getFileName(), "stageDir").toString();
        List<String> errs = new ArrayList<>();
        Matcher nameMatcher = STAGE_DIR_PATTERN.matcher(dirName);
        if (!nameMatcher.matches()) {
            errs.add("STAGE_NAME_INVALID: " + dirName);
        } else if (!seenPrefixes.add(nameMatcher.group(1))) {
            errs.add("STAGE_PREFIX_DUPLICATE: " + nameMatcher.group(1));
        }
        if (halted) {
            errs.add("STAGE_HALTED_BY_UPSTREAM_FAILURE: " + dirName);
        }
        int tokens = validateStageContext(root, stageDir, dirName, errs, digestBuf);
        CheckVerdict verdict = validateStageCheck(root, stageDir, dirName, errs, digestBuf)
                .orElse(new CheckVerdict(true, "", ""));
        return new StageReport(dirName, stageDir, tokens, verdict, halted, errs);
    }

    private static int validateStageContext(
            Path root, Path stageDir, String dirName, List<String> errs, StringBuilder digestBuf) throws IOException {
        Path contextFile = stageDir.resolve("CONTEXT.md");
        if (!Files.exists(contextFile, LinkOption.NOFOLLOW_LINKS)) {
            errs.add("MISSING_STAGE_CONTEXT: " + dirName);
            return 0;
        }
        Optional<String> ctxOpt = readUtf8OrRecord(root, contextFile, errs);
        if (ctxOpt.isEmpty()) {
            return 0;
        }
        String ctx = ctxOpt.get();
        appendDigestEntry(digestBuf, dirName + "/CONTEXT.md", ctx);
        int tokens = estimateTokens(ctx);
        if (tokens > MAX_STAGE_TOKENS) {
            errs.add("STAGE_TOKEN_BUDGET_EXCEEDED: " + tokens + " > " + MAX_STAGE_TOKENS);
        }
        Map<String, String> sections = extractSections(ctx);
        for (String sec : REQUIRED_SECTIONS) {
            if (sections.keySet().stream().noneMatch(h -> h.contains(sec))) {
                errs.add("STAGE_MISSING_SECTION: " + sec);
            }
        }
        String inputsBody = sections.entrySet().stream()
                .filter(e -> e.getKey().contains("inputs"))
                .map(Map.Entry::getValue)
                .reduce("", (a, b) -> a + "\n" + b);
        if (!inputsBody.contains("working") || !inputsBody.contains("reference")) {
            errs.add("STAGE_INPUTS_MISSING_WORKING_OR_REFERENCE");
        }
        return tokens;
    }

    private static Map<String, String> extractSections(String markdown) {
        Map<String, String> out = new HashMap<>();
        Matcher m = HEADING_LINE.matcher(markdown);
        List<int[]> spans = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (m.find()) {
            spans.add(new int[]{m.start(), m.end(), m.group(1).length()});
            names.add(m.group(2).trim().toLowerCase(Locale.ROOT));
        }
        for (int i = 0; i < names.size(); i++) {
            int level = spans.get(i)[2];
            int bodyEnd = markdown.length();
            for (int j = i + 1; j < spans.size(); j++) {
                if (spans.get(j)[2] <= level) {
                    bodyEnd = spans.get(j)[0];
                    break;
                }
            }
            String body = markdown.substring(spans.get(i)[1], bodyEnd).toLowerCase(Locale.ROOT);
            out.merge(names.get(i), body, (a, b) -> a + "\n" + b);
        }
        return out;
    }

    private static Optional<CheckVerdict> validateStageCheck(
            Path root, Path stageDir, String dirName, List<String> errs, StringBuilder digestBuf) throws IOException {
        Path checkFile = stageDir.resolve("check.md");
        if (!Files.exists(checkFile, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        Optional<String> chk = readUtf8OrRecord(root, checkFile, errs);
        if (chk.isEmpty()) {
            return Optional.of(new CheckVerdict(false, "unreadable or unsafe check.md", ""));
        }
        appendDigestEntry(digestBuf, dirName + "/check.md", chk.get());
        CheckVerdict verdict = parseCheckVerdict(chk.get());
        if (!verdict.passed()) {
            errs.add("STAGE_CHECK_FAILED: " + verdict.reason());
        }
        return Optional.of(verdict);
    }

    private static Optional<String> readUtf8OrRecord(Path root, Path file, List<String> violations) throws IOException {
        try {
            return Optional.of(readRegularUtf8(root, file));
        } catch (SecurityException ex) {
            violations.add(ex.getMessage());
            return Optional.empty();
        }
    }

    private static void appendDigestEntry(StringBuilder buf, String relName, String content) {
        buf.append(relName).append('\0').append(content.length()).append('\n').append(content).append('\0');
    }

    private static String sha256Hex(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
