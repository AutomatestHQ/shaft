package com.shaft.mcp;

import com.shaft.mcp.CodeGraphRouteBridgeImpactSlicer.ContextSlice;
import com.shaft.mcp.CodeGraphRouteBridgeImpactSlicer.ContextTier;
import com.shaft.mcp.CodeGraphRouteBridgeImpactSlicer.EdgeProvenance;
import com.shaft.mcp.CodeGraphRouteBridgeImpactSlicer.GraphCompleteness;
import com.shaft.mcp.CodeGraphRouteBridgeImpactSlicer.ImpactEdge;
import com.shaft.mcp.CodeGraphRouteBridgeImpactSlicer.ImpactGraph;
import com.shaft.mcp.CodeGraphRouteBridgeImpactSlicer.ImpactHit;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Package-private order-independent Dijkstra ranker and slice formatter for
 * {@link CodeGraphRouteBridgeImpactSlicer}.
 *
 * <p>Uses weakest-link provenance along multi-hop paths and avoids bouncing back through shared
 * {@code shaft:*} hub nodes so unrelated classes never collapse into a clique.
 */
final class CodeGraphSliceRanker {
    private record QueueState(String nodeId, double score, EdgeProvenance prov) {}

    private CodeGraphSliceRanker() {
        throw new IllegalStateException("Utility class");
    }

    static ImpactGraph scanTree(Path root, Path realRoot) {
        Set<String> nodes = new LinkedHashSet<>();
        Set<ImpactEdge> edges = new LinkedHashSet<>();
        List<String> skipped = new ArrayList<>();
        boolean[] dynamicFound = {false};
        int[] scanned = {0};
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return visitDir(root, dir, attrs, skipped);
                }
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    return visitEntry(root, realRoot, file, attrs, nodes, edges, skipped, dynamicFound, scanned);
                }
                @Override public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    skipped.add("unreadable:" + CodeGraphRouteBridgeImpactSlicer.relPath(root, file));
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            skipped.add("walk-error:" + ex.getClass().getSimpleName());
        }
        return new ImpactGraph(nodes, List.copyOf(edges), skipped,
                dynamicFound[0] ? GraphCompleteness.PARTIAL_UNRESOLVED_DYNAMIC_LOCATORS : GraphCompleteness.COMPLETE);
    }

    private static FileVisitResult visitDir(Path root, Path dir, BasicFileAttributes attrs, List<String> skipped) {
        if (dir.equals(root)) {
            return FileVisitResult.CONTINUE;
        }
        Path name = dir.getFileName();
        if (name != null && CodeGraphRouteBridgeImpactSlicer.isSkippedDir(name.toString())) {
            return FileVisitResult.SKIP_SUBTREE;
        }
        if (attrs.isSymbolicLink() || Files.isSymbolicLink(dir)) {
            skipped.add("symlink:" + CodeGraphRouteBridgeImpactSlicer.relPath(root, dir));
            return FileVisitResult.SKIP_SUBTREE;
        }
        return FileVisitResult.CONTINUE;
    }

    private static FileVisitResult visitEntry(
            Path root, Path realRoot, Path file, BasicFileAttributes attrs,
            Set<String> nodes, Set<ImpactEdge> edges, List<String> skipped,
            boolean[] dynamicFound, int[] scanned) {
        String rel = CodeGraphRouteBridgeImpactSlicer.relPath(root, file);
        if (attrs.isSymbolicLink() || Files.isSymbolicLink(file)) {
            skipped.add("symlink:" + rel);
            return FileVisitResult.CONTINUE;
        }
        if (!attrs.isRegularFile()) {
            skipped.add("non-regular:" + rel);
            return FileVisitResult.CONTINUE;
        }
        if (!CodeGraphRouteBridgeImpactSlicer.isSupportedSource(rel)) {
            return FileVisitResult.CONTINUE;
        }
        return scanSupportedFile(realRoot, file, rel, attrs.size(), nodes, edges, skipped, dynamicFound, scanned);
    }

    private static FileVisitResult scanSupportedFile(
            Path realRoot, Path file, String rel, long size,
            Set<String> nodes, Set<ImpactEdge> edges, List<String> skipped,
            boolean[] dynamicFound, int[] scanned) {
        if (scanned[0] >= CodeGraphRouteBridgeImpactSlicer.MAX_SCANNED_FILES) {
            skipped.add("file-cap:" + rel);
            return FileVisitResult.TERMINATE;
        }
        if (size > CodeGraphRouteBridgeImpactSlicer.MAX_FILE_BYTES) {
            skipped.add("oversized:" + rel);
            return FileVisitResult.CONTINUE;
        }
        scanned[0]++;
        String text = CodeGraphRouteBridgeImpactSlicer.readRegularFileSafely(realRoot, file, rel, skipped);
        if (text != null) {
            CodeGraphRouteBridgeImpactSlicer.extractFileEdges(rel, text, nodes, edges, dynamicFound);
        }
        return FileVisitResult.CONTINUE;
    }

    static ContextSlice slice(
            ImpactGraph graph, @Nullable String query, @Nullable ContextTier tier, double relevanceFloor) {
        Objects.requireNonNull(graph, "graph");
        ContextTier safeTier = tier == null ? ContextTier.L1 : tier;
        double floor = (!Double.isFinite(relevanceFloor) || relevanceFloor < 0.0d)
                ? CodeGraphRouteBridgeImpactSlicer.DEFAULT_RELEVANCE_FLOOR
                : relevanceFloor;
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        Map<String, List<ImpactEdge>> adj = buildAdjacency(graph.edges());
        Map<String, Double> bestScore = new LinkedHashMap<>();
        Map<String, EdgeProvenance> bestProv = new LinkedHashMap<>();
        PriorityQueue<QueueState> pq = new PriorityQueue<>(Comparator
                .comparingDouble(QueueState::score).reversed()
                .thenComparing(Comparator.comparingDouble((QueueState s) -> s.prov().weight()).reversed())
                .thenComparing(QueueState::nodeId));
        for (String node : graph.nodes()) {
            if (!needle.isEmpty() && node.toLowerCase(Locale.ROOT).contains(needle)) {
                bestScore.put(node, 1.0d);
                bestProv.put(node, EdgeProvenance.EXTRACTED);
                pq.add(new QueueState(node, 1.0d, EdgeProvenance.EXTRACTED));
            }
        }
        runDijkstra(adj, floor, bestScore, bestProv, pq);
        List<ImpactHit> hits = new ArrayList<>();
        for (Map.Entry<String, Double> entry : bestScore.entrySet()) {
            EdgeProvenance prov = Objects.requireNonNull(bestProv.get(entry.getKey()), "provenance");
            if (entry.getValue() >= floor) {
                hits.add(new ImpactHit(entry.getKey(), entry.getValue(), prov));
            }
        }
        hits.sort(Comparator.comparingDouble(ImpactHit::score).reversed()
                .thenComparing(Comparator.comparingDouble((ImpactHit h) -> h.provenance().weight()).reversed())
                .thenComparing(ImpactHit::nodeId));
        return formatSlice(graph, safeTier, hits);
    }

    private static Map<String, List<ImpactEdge>> buildAdjacency(List<ImpactEdge> edges) {
        Map<String, List<ImpactEdge>> adj = new HashMap<>();
        for (ImpactEdge e : edges) {
            adj.computeIfAbsent(e.from(), k -> new ArrayList<>())
                    .add(new ImpactEdge(e.from(), e.to(), e.provenance(), e.relation()));
            // Avoid reverse traversal from shared shaft:* hubs to prevent unrelated class cliques.
            if (!e.to().startsWith("shaft:")) {
                adj.computeIfAbsent(e.to(), k -> new ArrayList<>())
                        .add(new ImpactEdge(e.to(), e.from(), e.provenance(), e.relation()));
            }
        }
        return adj;
    }

    private static void runDijkstra(
            Map<String, List<ImpactEdge>> adj,
            double floor,
            Map<String, Double> bestScore,
            Map<String, EdgeProvenance> bestProv,
            PriorityQueue<QueueState> pq) {
        while (!pq.isEmpty()) {
            QueueState cur = pq.poll();
            if (cur == null || isStale(cur, bestScore, bestProv)) {
                continue;
            }
            for (ImpactEdge e : adj.getOrDefault(cur.nodeId(), List.of())) {
                double nextScore = cur.score() * e.provenance().weight();
                if (nextScore < floor) {
                    continue;
                }
                EdgeProvenance nextProv = EdgeProvenance.weakest(cur.prov(), e.provenance());
                if (isBetter(e.to(), nextScore, nextProv, bestScore, bestProv)) {
                    bestScore.put(e.to(), nextScore);
                    bestProv.put(e.to(), nextProv);
                    pq.add(new QueueState(e.to(), nextScore, nextProv));
                }
            }
        }
    }

    private static boolean isStale(
            QueueState cur, Map<String, Double> bestScore, Map<String, EdgeProvenance> bestProv) {
        Double recorded = bestScore.get(cur.nodeId());
        if (recorded == null || cur.score() < recorded) {
            return true;
        }
        EdgeProvenance recProv = bestProv.get(cur.nodeId());
        return cur.score() == recorded && recProv != null && cur.prov().weight() < recProv.weight();
    }

    private static boolean isBetter(
            String nodeId, double score, EdgeProvenance prov,
            Map<String, Double> bestScore, Map<String, EdgeProvenance> bestProv) {
        Double prev = bestScore.get(nodeId);
        if (prev == null || score > prev) {
            return true;
        }
        EdgeProvenance prevProv = bestProv.get(nodeId);
        return score == prev && prevProv != null && prov.weight() > prevProv.weight();
    }

    private static ContextSlice formatSlice(ImpactGraph graph, ContextTier tier, List<ImpactHit> hits) {
        StringBuilder body = new StringBuilder();
        body.append("completeness=").append(graph.completeness().name())
                .append(" tier=").append(tier.name())
                .append(" skipped=").append(graph.skippedPaths().size()).append('\n');
        int maxChars = tier.maxChars();
        List<ImpactHit> included = new ArrayList<>();
        for (ImpactHit hit : hits) {
            String safeNode = CodeGraphRouteBridgeImpactSlicer.sanitizeNodeId(hit.nodeId());
            String line = String.format(Locale.ROOT, "[%s %.2f] %s\n",
                    hit.provenance().name(), hit.score(), safeNode);
            if (body.length() + line.length() > maxChars) {
                break;
            }
            body.append(line);
            included.add(hit);
        }
        String rendered = body.length() > maxChars ? body.substring(0, maxChars) : body.toString();
        return new ContextSlice(tier, graph.completeness(),
                CodeGraphRouteBridgeImpactSlicer.estimateTokens(rendered), included, rendered);
    }
}
