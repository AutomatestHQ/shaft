package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Zero-LLM Contextual {@code cAST} header builder, pure-JDK sparse Personalized PageRank (PPR)
 * ranker over caller-callee / PageObject-to-Test edges, and {@code CRAG} on-disk line-range
 * staleness verifier for {@link ShaftCodeExploreSlicer} (#8594).
 */
public final class CodeExplorePprRanker {
    /** Edge trust weight for extracted compiled/SCIP edges. */
    public static final double WEIGHT_EXTRACTED = 1.0d;
    /** Edge trust weight for dirty-worktree AST overlay edges. */
    public static final double WEIGHT_DIRTY_OVERLAY = 0.9d;
    /** Edge trust weight for quarantined/unverified edges (excluded). */
    public static final double WEIGHT_QUARANTINED = 0.0d;

    /**
     * Weighted directed graph edge between two Java source nodes.
     *
     * @param targetId destination node identifier
     * @param weight non-negative edge trust weight ({@code 1.0} extracted, {@code 0.9} dirty, {@code 0.0} quarantined)
     */
    public record WeightedEdge(String targetId, double weight) {
        /** Validates target and clamps negative/non-finite weights to zero. */
        public WeightedEdge {
            Objects.requireNonNull(targetId, "targetId");
            if (!Double.isFinite(weight) || weight < 0.0d) {
                weight = 0.0d;
            }
        }
    }

    /**
     * Ranked PPR score for a source node.
     *
     * @param nodeId node identifier
     * @param score Personalized PageRank score
     */
    public record RankedNode(String nodeId, double score) {
    }

    /**
     * Result of verifying whether a cached line range still matches on-disk source content.
     *
     * @param fresh {@code true} when file exists, line range is in bounds, and expected snippet matches
     * @param reason deterministic verification reason
     */
    public record FreshnessVerdict(boolean fresh, String reason) {
    }

    private CodeExplorePprRanker() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Formats a zero-LLM Contextual {@code cAST} header in canonical form
     * {@code [<module>/<package>::<Class#method(ParamTypes)>]}.
     *
     * @param moduleName Maven module or root folder name
     * @param packageName Java package name (or {@code "default"})
     * @param className simple class name
     * @param methodSignature method signature such as {@code login(String, String)}
     * @return contextual header token
     */
    public static String formatCastHeader(
            @Nullable String moduleName,
            @Nullable String packageName,
            String className,
            @Nullable String methodSignature) {
        String mod = (moduleName == null || moduleName.isBlank()) ? "root" : moduleName.trim();
        String pkg = (packageName == null || packageName.isBlank()) ? "default" : packageName.trim();
        String cls = (className == null || className.isBlank()) ? "Unknown" : className.trim();
        String suffix = (methodSignature == null || methodSignature.isBlank()) ? "" : "#" + methodSignature.trim();
        return "[" + mod + "/" + pkg + "::" + cls + suffix + "]";
    }

    /**
     * Extracts the declared Java package name from source text using a linear scan.
     *
     * @param source Java source text
     * @return package name or {@code "default"}
     */
    public static String extractPackageName(@Nullable String source) {
        if (source == null || source.isEmpty()) {
            return "default";
        }
        int pos = 0;
        int len = source.length();
        while (pos < len) {
            pos = skipWs(source, pos, len);
            if (pos >= len) {
                break;
            }
            int lineEnd = source.indexOf('\n', pos);
            int end = lineEnd < 0 ? len : lineEnd;
            String line = source.substring(pos, end).trim();
            if (line.startsWith("package ") && line.endsWith(";")) {
                return line.substring("package ".length(), line.length() - 1).trim();
            }
            if (!isCommentLine(line)) {
                break;
            }
            pos = end + 1;
        }
        return "default";
    }

    private static int skipWs(String s, int pos, int len) {
        int idx = pos;
        while (idx < len && Character.isWhitespace(s.charAt(idx))) {
            idx++;
        }
        return idx;
    }

    private static boolean isCommentLine(String line) {
        return line.startsWith("//") || line.startsWith("/*") || line.startsWith("*");
    }

    /**
     * Computes deterministic sparse Personalized PageRank over weighted directed edges.
     * Quarantined edges ({@code weight == 0.0}) contribute zero rank flow.
     *
     * @param nodeIds all candidate node identifiers
     * @param adjacency directed adjacency list per node
     * @param seedWeights initial personalization weights (normalized automatically)
     * @param damping teleport damping factor in {@code (0.0, 1.0)} (for example {@code 0.85})
     * @param iterations positive power-iteration count
     * @return descending ranked list of {@link RankedNode}
     */
    public static List<RankedNode> rankPersonalizedPageRank(
            List<String> nodeIds,
            Map<String, List<WeightedEdge>> adjacency,
            Map<String, Double> seedWeights,
            double damping,
            int iterations) {
        if (nodeIds == null || nodeIds.isEmpty()) {
            return List.of();
        }
        List<String> uniqueNodes = new ArrayList<>(new LinkedHashSet<>(nodeIds));
        double alpha = (Double.isFinite(damping) && damping > 0.0d && damping < 1.0d) ? damping : 0.85d;
        int steps = Math.max(1, Math.min(iterations, 50));
        Map<String, Double> personalization = normalizeSeeds(uniqueNodes, seedWeights);
        Map<String, Double> rank = new LinkedHashMap<>(personalization);

        for (int iter = 0; iter < steps; iter++) {
            Map<String, Double> next = new HashMap<>(uniqueNodes.size() * 2);
            for (String node : uniqueNodes) {
                next.put(node, (1.0d - alpha) * personalization.getOrDefault(node, 0.0d));
            }
            double danglingMass = propagateEdges(uniqueNodes, adjacency, rank, next, alpha);
            if (danglingMass > 0.0d) {
                for (String node : uniqueNodes) {
                    next.put(node, next.get(node) + alpha * danglingMass * personalization.getOrDefault(node, 0.0d));
                }
            }
            rank = next;
        }

        List<RankedNode> out = new ArrayList<>(uniqueNodes.size());
        for (String node : uniqueNodes) {
            out.add(new RankedNode(node, rank.getOrDefault(node, 0.0d)));
        }
        out.sort(Comparator.comparingDouble(RankedNode::score).reversed().thenComparing(RankedNode::nodeId));
        return List.copyOf(out);
    }

    private static Map<String, Double> normalizeSeeds(List<String> nodeIds, @Nullable Map<String, Double> seedWeights) {
        Map<String, Double> raw = new LinkedHashMap<>();
        double sum = 0.0d;
        if (seedWeights != null) {
            for (String id : nodeIds) {
                double w = seedWeights.getOrDefault(id, 0.0d);
                if (Double.isFinite(w) && w > 0.0d) {
                    raw.put(id, w);
                    sum += w;
                }
            }
        }
        Map<String, Double> normalized = new LinkedHashMap<>();
        if (sum <= 0.0d) {
            double uniform = 1.0d / nodeIds.size();
            for (String id : nodeIds) {
                normalized.put(id, uniform);
            }
        } else {
            for (String id : nodeIds) {
                normalized.put(id, raw.getOrDefault(id, 0.0d) / sum);
            }
        }
        return normalized;
    }

    private static double propagateEdges(
            List<String> nodeIds,
            @Nullable Map<String, List<WeightedEdge>> adjacency,
            Map<String, Double> rank,
            Map<String, Double> next,
            double alpha) {
        double danglingMass = 0.0d;
        for (String src : nodeIds) {
            double srcRank = rank.getOrDefault(src, 0.0d);
            List<WeightedEdge> edges = adjacency == null ? null : adjacency.get(src);
            if (edges == null || !distributeFromSource(edges, alpha * srcRank, next)) {
                danglingMass += srcRank;
            }
        }
        return danglingMass;
    }

    private static boolean distributeFromSource(
            List<WeightedEdge> edges, double srcMass, Map<String, Double> next) {
        double totalWeight = 0.0d;
        for (WeightedEdge e : edges) {
            if (e.weight() > 0.0d && next.containsKey(e.targetId())) {
                totalWeight += e.weight();
            }
        }
        if (totalWeight <= 0.0d) {
            return false;
        }
        for (WeightedEdge e : edges) {
            if (e.weight() > 0.0d && next.containsKey(e.targetId())) {
                double share = srcMass * (e.weight() / totalWeight);
                next.put(e.targetId(), next.get(e.targetId()) + share);
            }
        }
        return true;
    }

    /**
     * Performs {@code CRAG} on-disk line-range staleness verification against the live workspace file.
     *
     * @param file workspace Java file
     * @param startLine 1-based inclusive start line
     * @param endLine 1-based inclusive end line
     * @param expectedToken symbol or snippet expected inside the line range
     * @return freshness verdict
     */
    public static FreshnessVerdict verifyLineRangeFreshness(
            @Nullable Path file, long startLine, long endLine, @Nullable String expectedToken) {
        if (file == null || !Files.isRegularFile(file)) {
            return new FreshnessVerdict(false, "FILE_MISSING");
        }
        if (startLine <= 0L || endLine < startLine) {
            return new FreshnessVerdict(false, "INVALID_LINE_RANGE");
        }
        return checkFileSlice(file, startLine, endLine, expectedToken);
    }

    private static FreshnessVerdict checkFileSlice(
            Path file, long startLine, long endLine, @Nullable String expectedToken) {
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            if (endLine > lines.size()) {
                return new FreshnessVerdict(false, "LINE_RANGE_OUT_OF_BOUNDS");
            }
            if (expectedToken == null || expectedToken.isBlank()) {
                return new FreshnessVerdict(true, "FRESH_RANGE_IN_BOUNDS");
            }
            StringBuilder slice = new StringBuilder();
            for (int i = (int) startLine - 1; i < (int) endLine; i++) {
                slice.append(lines.get(i)).append('\n');
            }
            return slice.toString().contains(expectedToken)
                    ? new FreshnessVerdict(true, "FRESH_VERIFIED")
                    : new FreshnessVerdict(false, "STALE_SYMBOL_DRIFT");
        } catch (IOException ex) {
            return new FreshnessVerdict(false, "READ_ERROR");
        }
    }
}
