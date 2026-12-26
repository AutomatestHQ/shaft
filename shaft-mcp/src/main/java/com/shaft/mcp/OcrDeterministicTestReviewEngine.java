package com.shaft.mcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room hybrid deterministic + diff-falsified test code review engine for SHAFT Engine ({@code +0} Maven deps).
 *
 * <p>Bundles coupled {@code *Page.java}, {@code *Test.java}, and {@code *.properties} files ({@code <= 10} files/bundle,
 * {@code < 200}-line small-delta merge, 100% file-coverage ledger), runs zero-token deterministic TestNG/JUnit/SHAFT
 * static rules (mutable {@code static WebDriver} parallel thread-safety hazards, hard {@code Thread.sleep}, brittle
 * positional XPaths, and {@code pull_request_target} CI hazards), re-anchors drifted LLM line citations against
 * unified diff hunks, and filters ungrounded LLM hallucinations via asymmetric diff-only falsification.
 */
public final class OcrDeterministicTestReviewEngine {

    private static final int MAX_FILES_PER_BUNDLE = 10;
    private static final int SMALL_DELTA_THRESHOLD = 200;
    private static final int MAX_RELOCATE_DISTANCE = 12;

    private static final Pattern STATIC_DRIVER_PATTERN = Pattern.compile(
            "\\bstatic\\s+(?:(?:public|private|protected|final|volatile)\\s+)*(?:WebDriver|SHAFT\\.GUI\\.WebDriver|RemoteWebDriver)\\b");
    private static final Pattern THREAD_SLEEP_PATTERN = Pattern.compile("\\bThread\\.sleep\\s*\\(");
    private static final Pattern BRITTLE_XPATH_PATTERN = Pattern.compile("//[A-Za-z0-9_*-]+\\[\\d+\\]/[A-Za-z0-9_*-]+\\[\\d+\\]");
    private static final Pattern PR_TARGET_HAZARD_PATTERN = Pattern.compile("\\bpull_request_target\\b");

    private OcrDeterministicTestReviewEngine() {
    }

    private static String normalizePath(String rawPath) {
        String p = rawPath.replace('\\', '/');
        StringBuilder out = new StringBuilder(p.length());
        String[] parts = p.split("/", -1);
        for (String part : parts) {
            if (part.isEmpty() && p.startsWith("/") && out.isEmpty()) {
                out.append('/');
                continue;
            }
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if (out.length() > 0 && out.charAt(out.length() - 1) != '/') {
                out.append('/');
            }
            out.append(part);
        }
        return out.toString();
    }

    private static boolean isUnsafePath(String rawPath) {
        String norm = normalizePath(rawPath);
        if (rawPath.contains("\0") || rawPath.startsWith("/") || rawPath.startsWith("-")
                || norm.startsWith("/") || norm.startsWith("-") || hasWindowsDrivePrefix(norm)) {
            return true;
        }
        for (String seg : norm.split("/", -1)) {
            if ("..".equals(seg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSecretPath(String normPath) {
        String lower = normPath.toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        String fileName = slash >= 0 ? lower.substring(slash + 1) : lower;
        if (fileName.equals(".env") || fileName.startsWith(".env.")
                || fileName.equals("id_rsa") || fileName.equals("id_ed25519")
                || fileName.equals("secrets.yml") || fileName.equals("secrets.yaml")) {
            return true;
        }
        return lower.endsWith(".pem") || lower.endsWith(".key") || lower.endsWith(".jks")
                || lower.endsWith(".p12") || lower.endsWith(".pfx") || lower.endsWith(".keystore");
    }

    private static boolean hasWindowsDrivePrefix(String p) {
        return p.length() >= 2 && p.charAt(1) == ':' && Character.isLetter(p.charAt(0));
    }

    public record ReviewCandidate(String path, String content, int deltaLines, boolean binary) {
        public ReviewCandidate {
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(content, "content");
            if (isUnsafePath(path)) {
                throw new IllegalArgumentException("UNSAFE_REVIEW_PATH:" + path);
            }
        }

        public String normalizedPath() {
            return normalizePath(path);
        }
    }

    public record ReviewBundle(String bundleId, List<String> targetFiles, int totalDeltaLines) {
        public ReviewBundle {
            targetFiles = List.copyOf(targetFiles);
        }
    }

    public record Finding(
            String path,
            int line,
            @Nullable Integer relocatedFrom,
            String ruleId,
            String source,
            String verdict,
            @Nullable String existingCode,
            String message) {
    }

    public record ReviewOutcome(
            String status,
            List<ReviewBundle> bundles,
            Map<String, String> coverageLedger,
            List<Finding> verifiedFindings,
            List<Finding> falsifiedFindings) {
        public ReviewOutcome {
            bundles = List.copyOf(bundles);
            coverageLedger = Collections.unmodifiableMap(new LinkedHashMap<>(coverageLedger));
            verifiedFindings = List.copyOf(verifiedFindings);
            falsifiedFindings = List.copyOf(falsifiedFindings);
        }
    }

    private static String familyKey(String normPath) {
        int slash = normPath.lastIndexOf('/');
        String name = slash >= 0 ? normPath.substring(slash + 1) : normPath;
        int dot = name.indexOf('.');
        String stem = (dot > 0 ? name.substring(0, dot) : name).toLowerCase(Locale.ROOT);
        for (String suffix : List.of("pagetest", "test", "tests", "page", "_en", "_ar")) {
            if (stem.endsWith(suffix) && stem.length() > suffix.length() + 2) {
                stem = stem.substring(0, stem.length() - suffix.length());
                break;
            }
        }
        return stem;
    }

    public static ReviewOutcome executeHybridReview(
            List<ReviewCandidate> rawCandidates,
            Map<String, Map<Integer, String>> diffHunksByPath,
            List<Finding> llmCandidates) {
        Objects.requireNonNull(rawCandidates, "rawCandidates");
        Map<String, Map<Integer, String>> hunks = diffHunksByPath == null ? Map.of() : diffHunksByPath;
        List<Finding> rawLlm = llmCandidates == null ? List.of() : llmCandidates;

        Map<String, String> coverage = new LinkedHashMap<>();
        Map<String, ReviewCandidate> selectedByPath = new LinkedHashMap<>();

        for (ReviewCandidate cand : rawCandidates) {
            String norm = cand.normalizedPath();
            if (cand.binary() || cand.content().indexOf('\0') >= 0) {
                selectedByPath.remove(norm);
                coverage.put(norm, "SKIPPED:binary");
                continue;
            }
            if (isSecretPath(norm)) {
                selectedByPath.remove(norm);
                coverage.put(norm, "SKIPPED:secret_exclude");
                continue;
            }
            if (!(norm.endsWith(".java") || norm.endsWith(".properties") || norm.endsWith(".yml") || norm.endsWith(".yaml"))) {
                coverage.putIfAbsent(norm, "SKIPPED:unsupported_ext");
                continue;
            }
            String existingStatus = coverage.get(norm);
            if ("SKIPPED:binary".equals(existingStatus) || "SKIPPED:secret_exclude".equals(existingStatus)) {
                continue;
            }
            if (selectedByPath.containsKey(norm)) {
                continue;
            }
            selectedByPath.put(norm, new ReviewCandidate(norm, cand.content(), Math.max(0, cand.deltaLines()), false));
            coverage.put(norm, "REVIEWED");
        }
        List<ReviewCandidate> selected = new ArrayList<>(selectedByPath.values());

        if (selected.isEmpty()) {
            return new ReviewOutcome(
                    "NO_REVIEWABLE_FILES",
                    List.of(),
                    Collections.unmodifiableMap(coverage),
                    List.of(),
                    List.of());
        }

        List<ReviewBundle> bundles = buildCoupledBundles(selected);
        List<Finding> verified = new ArrayList<>();
        List<Finding> falsified = new ArrayList<>();

        // Stage 1: Zero-token deterministic SHAFT / TestNG / JUnit static rules (100% deterministic recall)
        for (ReviewCandidate file : selected) {
            String[] lines = file.content().split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                int ln = i + 1;
                String text = lines[i];
                if (file.path().endsWith(".java")) {
                    if (STATIC_DRIVER_PATTERN.matcher(text).find() && !text.contains("ThreadLocal")) {
                        verified.add(new Finding(
                                file.path(),
                                ln,
                                null,
                                "STATIC_DRIVER_THREAD_HAZARD",
                                "deterministic_static",
                                "VERIFIED",
                                text.trim(),
                                "Mutable static WebDriver leaks browser sessions across parallel TestNG/JUnit threads."));
                    }
                    if (THREAD_SLEEP_PATTERN.matcher(text).find()) {
                        verified.add(new Finding(
                                file.path(),
                                ln,
                                null,
                                "HARD_THREAD_SLEEP_FORBIDDEN",
                                "deterministic_static",
                                "VERIFIED",
                                text.trim(),
                                "Replace hard Thread.sleep with explicit SHAFT fluent synchronization."));
                    }
                    if (BRITTLE_XPATH_PATTERN.matcher(text).find()) {
                        verified.add(new Finding(
                                file.path(),
                                ln,
                                null,
                                "BRITTLE_INDEXED_XPATH",
                                "deterministic_static",
                                "VERIFIED",
                                text.trim(),
                                "Positional multi-index XPath breaks under minor DOM wrapper changes."));
                    }
                } else if ((file.path().endsWith(".yml") || file.path().endsWith(".yaml"))
                        && PR_TARGET_HAZARD_PATTERN.matcher(text).find()) {
                    verified.add(new Finding(
                            file.path(),
                            ln,
                            null,
                            "CI_PULL_REQUEST_TARGET_HAZARD",
                            "deterministic_static",
                            "VERIFIED",
                            text.trim(),
                            "pull_request_target workflow exposes base secrets to untrusted PR head rules."));
                }
            }
        }

        // Stage 2: ReLocateComment line anchoring + asymmetric diff-only falsification for LLM candidates
        Map<String, Map<Integer, String>> normalizedHunks = new LinkedHashMap<>();
        for (Map.Entry<String, Map<Integer, String>> e : hunks.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || isUnsafePath(e.getKey())) {
                continue;
            }
            normalizedHunks.computeIfAbsent(normalizePath(e.getKey()), k -> new LinkedHashMap<>())
                    .putAll(e.getValue());
        }
        for (Finding cand : rawLlm) {
            if (cand == null || cand.path() == null) {
                continue;
            }
            String snippet = cand.existingCode() == null ? "" : cand.existingCode().trim();
            if (isUnsafePath(cand.path())) {
                falsified.add(new Finding(
                        cand.path(), cand.line(), null, cand.ruleId(), "llm_agent", "FALSIFIED",
                        snippet, "Dropped by unsafe path gate."));
                continue;
            }
            String normPath = normalizePath(cand.path());
            if (!"REVIEWED".equals(coverage.get(normPath))) {
                falsified.add(new Finding(
                        normPath, cand.line(), null, cand.ruleId(), "llm_agent", "FALSIFIED",
                        snippet, "Dropped (path not in REVIEWED ledger)."));
                continue;
            }
            Map<Integer, String> fileHunk = normalizedHunks.getOrDefault(normPath, Map.of());
            Integer anchored = relocateLineInHunk(cand.line(), snippet, fileHunk);
            if (anchored != null && !snippet.isEmpty()) {
                Integer movedFrom = anchored.intValue() == cand.line() ? null : cand.line();
                verified.add(new Finding(
                        normPath,
                        anchored,
                        movedFrom,
                        cand.ruleId(),
                        "llm_agent",
                        "VERIFIED",
                        snippet,
                        cand.message()));
            } else {
                falsified.add(new Finding(
                        normPath,
                        cand.line(),
                        null,
                        cand.ruleId(),
                        "llm_agent",
                        "FALSIFIED",
                        snippet,
                        "Dropped by asymmetric diff-only falsifier (ungrounded in hunk)."));
            }
        }

        return new ReviewOutcome(
                "READY",
                Collections.unmodifiableList(bundles),
                Collections.unmodifiableMap(coverage),
                Collections.unmodifiableList(verified),
                Collections.unmodifiableList(falsified));
    }

    private static @Nullable Integer relocateLineInHunk(int reportedLine, String snippet, Map<Integer, String> fileHunk) {
        if (snippet.isEmpty() || fileHunk.isEmpty()) {
            return null;
        }
        String direct = fileHunk.get(reportedLine);
        if (direct != null && direct.contains(snippet)) {
            return reportedLine;
        }
        Integer bestLine = null;
        long bestDistance = MAX_RELOCATE_DISTANCE + 1L;
        for (Map.Entry<Integer, String> entry : fileHunk.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            long distance = Math.abs((long) entry.getKey() - reportedLine);
            if (distance <= MAX_RELOCATE_DISTANCE && entry.getValue() != null
                    && entry.getValue().contains(snippet)
                    && (distance < bestDistance || (distance == bestDistance && (bestLine == null || entry.getKey() < bestLine)))) {
                bestDistance = distance;
                bestLine = entry.getKey();
            }
        }
        return bestLine;
    }

    private static List<ReviewBundle> buildCoupledBundles(List<ReviewCandidate> selected) {
        Map<String, List<ReviewCandidate>> families = new LinkedHashMap<>();
        selected.stream()
                .sorted((a, b) -> a.path().compareTo(b.path()))
                .forEach(c -> families.computeIfAbsent(familyKey(c.path()), k -> new ArrayList<>()).add(c));

        List<ReviewBundle> bundles = new ArrayList<>();
        List<ReviewCandidate> smallCarry = new ArrayList<>();
        long smallLines = 0L;

        for (List<ReviewCandidate> group : families.values()) {
            long groupDelta = group.stream().mapToLong(ReviewCandidate::deltaLines).sum();
            boolean isSmallSingle = group.size() == 1 && groupDelta > 0L && groupDelta < SMALL_DELTA_THRESHOLD;
            if (isSmallSingle && smallCarry.size() < 3 && (smallLines + groupDelta) < SMALL_DELTA_THRESHOLD) {
                smallCarry.add(group.get(0));
                smallLines += groupDelta;
                continue;
            }
            if (!smallCarry.isEmpty()) {
                bundles.add(toBundle(bundles.size() + 1, smallCarry));
                smallCarry.clear();
                smallLines = 0L;
            }
            if (isSmallSingle) {
                smallCarry.add(group.get(0));
                smallLines = groupDelta;
                continue;
            }
            for (int idx = 0; idx < group.size(); idx += MAX_FILES_PER_BUNDLE) {
                List<ReviewCandidate> slice = group.subList(idx, Math.min(group.size(), idx + MAX_FILES_PER_BUNDLE));
                bundles.add(toBundle(bundles.size() + 1, slice));
            }
        }
        if (!smallCarry.isEmpty()) {
            bundles.add(toBundle(bundles.size() + 1, smallCarry));
        }

        Set<String> seen = new LinkedHashSet<>();
        for (ReviewBundle b : bundles) {
            for (String p : b.targetFiles()) {
                if (!seen.add(p)) {
                    throw new IllegalStateException("DUPLICATE_BUNDLE_MEMBERSHIP:" + p);
                }
            }
        }
        return bundles;
    }

    private static ReviewBundle toBundle(int seq, List<ReviewCandidate> files) {
        List<String> paths = files.stream().map(ReviewCandidate::path).toList();
        long sum = files.stream().mapToLong(ReviewCandidate::deltaLines).sum();
        int delta = (int) Math.min(Integer.MAX_VALUE, sum);
        return new ReviewBundle(String.format(Locale.ROOT, "shaft-bundle-%02d", seq), paths, delta);
    }
}
