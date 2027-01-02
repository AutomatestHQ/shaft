package com.shaft.mcp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Clean-room JDK 17 SkillEvaluator oracle for shaft-mcp (0 extra Maven deps). */
public final class SkillEvaluatorCleanroomOracle {

    /** Maximum allowed UTF-16 code units for a Copilot skill description. */
    public static final int MAX_COPILOT_UTF16_DESC = 1024;

    /** Maximum allowed skill count for Copilot CLI packaging. */
    public static final int MAX_COPILOT_SKILLS = 32;

    /** Maximum allowed MCP tool name length in characters. */
    public static final int MAX_MCP_TOOL_NAME_CHARS = 64;

    /** Canonical SHAFT MCP tool count baseline. */
    public static final int SHAFT_MCP_TOOL_COUNT = 215;

    /** Canonical list of 15 supported agent hosts. */
    public static final List<String> HOSTS_15 = List.of(
            "claude-code", "codex", "copilot-cli", "hermes", "openclaw",
            "opencode", "pi", "gemini-cli", "antigravity", "cursor",
            "grok-build-1.0.77", "grok-bot", "openbot-sqlite", "aider", "gemini-app-zip");

    private static final int MAX_ZIP_ENTRIES = 88;
    private static final int BOOTSTRAP_SAMPLES = 400;
    private static final long SPLITMIX_INCREMENT = 0x9E3779B97F4A7C15L;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private SkillEvaluatorCleanroomOracle() {
    }

    /**
     * Immutable strict frontmatter parse result.
     *
     * @param frontmatter parsed key-value frontmatter map
     * @param body markdown body content following the frontmatter fence
     * @param errors immutable list of validation error tokens
     */
    public record ParseResult(Map<String, String> frontmatter, String body, List<String> errors) {

        /** Defensively copies {@code frontmatter} and {@code errors} and rejects nulls. */
        public ParseResult {
            frontmatter = Map.copyOf(Objects.requireNonNull(frontmatter, "frontmatter"));
            body = Objects.requireNonNull(body, "body");
            errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
        }
    }

    /**
     * Parses YAML-like markdown frontmatter strictly, normalizing CRLF line endings
     * and rejecting missing, unterminated, or duplicate keys.
     *
     * @param markdown raw markdown document (nullable)
     * @return immutable {@link ParseResult}
     */
    public static ParseResult parseFrontmatterStrict(@Nullable String markdown) {
        if (markdown == null) {
            return new ParseResult(Map.of(), "", List.of("MISSING_FRONTMATTER"));
        }
        String normalized = markdown.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n")) {
            return new ParseResult(Map.of(), normalized, List.of("MISSING_FRONTMATTER"));
        }
        int end = normalized.indexOf("\n---", 3);
        if (end < 0) {
            return new ParseResult(Map.of(), normalized, List.of("UNTERMINATED_FRONTMATTER"));
        }
        Map<String, String> fm = new HashMap<>();
        List<String> errs = new ArrayList<>();
        if (end > 4) {
            parseFrontmatterLines(normalized.substring(4, end), fm, errs);
        }
        String body = normalized.substring(Math.min(normalized.length(), end + 4));
        return new ParseResult(fm, body, errs);
    }

    private static void parseFrontmatterLines(
            String block,
            Map<String, String> fm,
            List<String> errs) {
        for (String line : block.split("\n", -1)) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int idx = trimmed.indexOf(':');
            if (idx <= 0) {
                continue;
            }
            String key = trimmed.substring(0, idx).strip();
            String value = trimmed.substring(idx + 1).strip();
            if (fm.containsKey(key)) {
                errs.add("DUPLICATE_YAML_KEY:" + key);
            } else {
                fm.put(key, value);
            }
        }
    }

    /**
     * Computes a weighted Tier-1 skill quality score in {@code [0.0, 100.0]}.
     *
     * @param parsed parsed skill frontmatter and body (non-null)
     * @return weighted score across correctness, discoverability, reliability, and efficiency
     */
    public static double scoreTier1(ParseResult parsed) {
        Objects.requireNonNull(parsed, "parsed");
        String name = parsed.frontmatter().getOrDefault("name", "");
        String desc = parsed.frontmatter().getOrDefault("description", "");
        double corr = (!name.isEmpty() && parsed.errors().isEmpty()) ? 100.0 : 40.0;
        double disc = (desc.length() >= 12 && desc.length() <= 200) ? 100.0 : 50.0;
        double rel = Math.max(0.0, 100.0 - 20.0 * parsed.errors().size());
        double eff = parsed.body().length() <= 16384 ? 100.0 : 60.0;
        return 0.35 * corr + 0.25 * disc + 0.25 * rel + 0.15 * eff;
    }

    /**
     * Computes the evaluator harness exit code ({@code 0} pass, {@code 1} hard drop, {@code 2} degraded).
     *
     * @param parsed parsed skill metadata (non-null)
     * @param skillCount total packaged skill count
     * @param zipEntries total archive entry count
     * @param mcpToolName optional MCP tool identifier (nullable)
     * @param strict whether strict gating is enabled
     * @return exit code in {@code {0, 1, 2}}
     */
    public static int harnessExitCode(
            ParseResult parsed,
            int skillCount,
            int zipEntries,
            @Nullable String mcpToolName,
            boolean strict) {
        Objects.requireNonNull(parsed, "parsed");
        if (!strict) {
            return 0;
        }
        if (!parsed.errors().isEmpty() || zipEntries > MAX_ZIP_ENTRIES) {
            return 1;
        }
        return isDegraded(parsed, skillCount, mcpToolName) ? 2 : 0;
    }

    private static boolean isDegraded(
            ParseResult parsed,
            int skillCount,
            @Nullable String mcpToolName) {
        String desc = parsed.frontmatter().getOrDefault("description", "");
        return desc.length() > MAX_COPILOT_UTF16_DESC
                || skillCount > MAX_COPILOT_SKILLS
                || (mcpToolName != null && mcpToolName.length() > MAX_MCP_TOOL_NAME_CHARS);
    }

    /**
     * Computes word-level 4-gram Jaccard similarity between two texts.
     *
     * @param a first text (non-null)
     * @param b second text (non-null)
     * @return Jaccard similarity in {@code [0.0, 1.0]}, or {@code 0.0} when either text has fewer than 4 words
     */
    public static double fourGramJaccard(String a, String b) {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        Set<String> sa = fourGrams(a);
        Set<String> sb = fourGrams(b);
        if (sa.isEmpty() || sb.isEmpty()) {
            return 0.0;
        }
        Set<String> inter = new HashSet<>(sa);
        inter.retainAll(sb);
        Set<String> union = new HashSet<>(sa);
        union.addAll(sb);
        return (double) inter.size() / union.size();
    }

    private static Set<String> fourGrams(String text) {
        String cleaned = text.toLowerCase(Locale.ROOT).strip();
        if (cleaned.isEmpty()) {
            return Set.of();
        }
        String[] toks = WHITESPACE.split(cleaned);
        Set<String> out = new HashSet<>();
        for (int i = 0; i + 3 < toks.length; i++) {
            out.add(toks[i] + " " + toks[i + 1] + " " + toks[i + 2] + " " + toks[i + 3]);
        }
        return out;
    }

    /**
     * Computes a deterministic Hesterberg-adjusted bootstrap 95% confidence interval
     * using a pure 64-bit SplitMix64 PRNG.
     *
     * @param deltas paired delta observations (non-null, length &gt;= 2, all finite)
     * @param seed deterministic PRNG seed
     * @return 3-element array {@code {mean, lower95, upper95}}
     */
    public static double[] hesterbergBootstrapCi(double[] deltas, long seed) {
        Objects.requireNonNull(deltas, "deltas");
        if (deltas.length < 2) {
            throw new IllegalArgumentException("Need >= 2 deltas");
        }
        int n = deltas.length;
        double sum = 0.0;
        for (double d : deltas) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("deltas must be finite");
            }
            sum += d;
        }
        double mid = sum / n;
        double[] means = new double[BOOTSTRAP_SAMPLES];
        long state = seed;
        for (int b = 0; b < BOOTSTRAP_SAMPLES; b++) {
            double sampleSum = 0.0;
            for (int i = 0; i < n; i++) {
                state += SPLITMIX_INCREMENT;
                int idx = (int) Long.remainderUnsigned(mixSplitMix64(state), n);
                sampleSum += deltas[idx];
            }
            means[b] = sampleSum / n;
        }
        Arrays.sort(means);
        double scale = Math.sqrt((double) n / (n - 1));
        double lo = mid + (means[(int) (0.025 * (BOOTSTRAP_SAMPLES - 1))] - mid) * scale;
        double hi = mid + (means[(int) (0.975 * (BOOTSTRAP_SAMPLES - 1))] - mid) * scale;
        return new double[] {mid, lo, hi};
    }

    private static long mixSplitMix64(long z) {
        long mixed = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        mixed = (mixed ^ (mixed >>> 27)) * 0x94D049BB133111EBL;
        return mixed ^ (mixed >>> 31);
    }

    /**
     * Checks whether the AB/BA ordering bias gap falls within the allowed tolerance.
     *
     * @param abMean mean score in A-then-B presentation order
     * @param baMean mean score in B-then-A presentation order
     * @param maxGap maximum acceptable absolute gap
     * @return {@code true} when {@code |abMean - baMean| <= maxGap}
     */
    public static boolean abbaOrderBiasOk(double abMean, double baMean, double maxGap) {
        return Math.abs(abMean - baMean) <= maxGap;
    }

    /**
     * Emits an XML-escaped JUnit {@code <testcase>} fragment distinguishing skipped/incomplete,
     * passing, and failing runs.
     *
     * @param testName test case name (non-null)
     * @param complete whether evaluation completed
     * @param passed whether evaluation passed (ignored when {@code complete} is {@code false})
     * @return JUnit XML testcase element string
     */
    public static String emitJunitXml(String testName, boolean complete, boolean passed) {
        String safeName = escapeXml(Objects.requireNonNull(testName, "testName"));
        if (!complete) {
            return "<testcase name=\"" + safeName + "\"><skipped message=\"INCOMPLETE\"/></testcase>";
        }
        if (passed) {
            return "<testcase name=\"" + safeName + "\"/>";
        }
        return "<testcase name=\"" + safeName + "\"><failure message=\"FAIL\"/></testcase>";
    }

    private static String escapeXml(String value) {
        return value
                .replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}
