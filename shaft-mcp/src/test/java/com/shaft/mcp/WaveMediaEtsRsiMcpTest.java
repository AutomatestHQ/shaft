package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WaveMediaEtsRsiMcpTest {
    @TempDir
    Path temp;

    @Test
    void codeExplorePprRanksConnectedPageObjectIgnoresQuarantinedAndVerifiesFreshness() throws Exception {
        String header = CodeExplorePprRanker.formatCastHeader(
                "shaft-engine", "com.shaft.pages", "CheckoutPage", "submit(String)");
        assertEquals("[shaft-engine/com.shaft.pages::CheckoutPage#submit(String)]", header);
        assertEquals("com.acme.app", CodeExplorePprRanker.extractPackageName("package com.acme.app;\nclass A {}"));
        assertEquals("default", CodeExplorePprRanker.extractPackageName("class A {}"));

        List<String> nodes = List.of("Test", "Page", "Page", "Quarantined");
        Map<String, List<CodeExplorePprRanker.WeightedEdge>> graph = Map.of(
                "Test", List.of(
                        new CodeExplorePprRanker.WeightedEdge("Page", CodeExplorePprRanker.WEIGHT_EXTRACTED),
                        new CodeExplorePprRanker.WeightedEdge("Quarantined", CodeExplorePprRanker.WEIGHT_QUARANTINED)));
        List<CodeExplorePprRanker.RankedNode> ranked = CodeExplorePprRanker.rankPersonalizedPageRank(
                nodes, graph, Map.of("Test", 1.0d), 0.85d, 15);
        assertEquals(3, ranked.size());
        double totalMass = ranked.stream().mapToDouble(CodeExplorePprRanker.RankedNode::score).sum();
        assertEquals(1.0d, totalMass, 1e-6);
        double pageScore = ranked.stream().filter(r -> r.nodeId().equals("Page")).findFirst().orElseThrow().score();
        double quarScore = ranked.stream().filter(r -> r.nodeId().equals("Quarantined")).findFirst().orElseThrow().score();
        assertTrue(pageScore > quarScore);
        assertEquals(0.0d, quarScore, 1e-9);
        assertTrue(CodeExplorePprRanker.rankPersonalizedPageRank(List.of(), graph, Map.of(), 0.85d, 5).isEmpty());

        Path src = temp.resolve("SamplePage.java");
        Files.writeString(src, "package demo;\npublic class SamplePage {\n  public void submit() {}\n}\n");
        assertTrue(CodeExplorePprRanker.verifyLineRangeFreshness(src, 2, 3, "submit").fresh());
        assertFalse(CodeExplorePprRanker.verifyLineRangeFreshness(src, 2, 3, "deletedMethod").fresh());
        assertFalse(CodeExplorePprRanker.verifyLineRangeFreshness(src, 1, 99, "submit").fresh());
        assertFalse(CodeExplorePprRanker.verifyLineRangeFreshness(temp.resolve("missing.java"), 1, 2, "x").fresh());
        assertFalse(CodeExplorePprRanker.verifyLineRangeFreshness(src, 0, 1, "x").fresh());
    }

    @Test
    void mcpEfficiencyFormatterCanonicalizesJsonDiffsAxTreeAndSpillsVerboseLogs() {
        Map<String, Object> m1 = new LinkedHashMap<>();
        m1.put("z", 1);
        m1.put("a", Map.of("d", true, "b", List.of("x", "y")));
        Map<String, Object> m2 = new LinkedHashMap<>();
        m2.put("a", Map.of("b", List.of("x", "y"), "d", true));
        m2.put("z", 1);
        assertEquals(McpEfficiencyFormatter.canonicalJson(m1), McpEfficiencyFormatter.canonicalJson(m2));
        assertTrue(McpEfficiencyFormatter.canonicalJson(m1).startsWith("{\"a\":{\"b\":[\"x\",\"y\"],\"d\":true},\"z\":1}"));

        String tree1 = "T0 dialog \"Confirm\"\nT1 button \"Submit\"\n";
        String tree2 = "T0 dialog \"Confirm\"\nT1 button \"Cancel\"\n";
        McpEfficiencyFormatter.AxDeltaResult initial = McpEfficiencyFormatter.diffAxTree(tree1, null, null);
        assertFalse(initial.deltaApplied());
        assertEquals(tree1, initial.payload());

        McpEfficiencyFormatter.AxDeltaResult same = McpEfficiencyFormatter.diffAxTree(tree1, tree1, initial.treeSha256());
        assertTrue(same.deltaApplied());
        assertTrue(same.payload().startsWith("UNCHANGED @"));

        McpEfficiencyFormatter.AxDeltaResult delta = McpEfficiencyFormatter.diffAxTree(tree2, tree1, initial.treeSha256());
        assertTrue(delta.deltaApplied());
        assertTrue(delta.payload().contains("- T1 button \"Submit\""));
        assertTrue(delta.payload().contains("+ T1 button \"Cancel\""));

        String reordered = "T1 button \"Submit\"\nT0 dialog \"Confirm\"\n";
        McpEfficiencyFormatter.AxDeltaResult orderDelta = McpEfficiencyFormatter.diffAxTree(
                reordered, tree1, initial.treeSha256());
        assertTrue(orderDelta.deltaApplied());
        assertFalse(orderDelta.payload().isEmpty());

        assertEquals("{\"f\":null,\"n\":null}",
                McpEfficiencyFormatter.canonicalJson(Map.of("n", Double.NaN, "f", Float.POSITIVE_INFINITY)));

        McpEfficiencyFormatter.AxDeltaResult stale = McpEfficiencyFormatter.diffAxTree(tree2, tree1, "bad-sha");
        assertFalse(stale.deltaApplied());
        assertEquals(tree2, stale.payload());

        StringBuilder bigLog = new StringBuilder();
        for (int i = 1; i <= 40; i++) {
            bigLog.append("line-").append(i).append('\n');
        }
        String spilled = McpEfficiencyFormatter.spillStackTrace(bigLog.toString(), Path.of("/tmp/trace.log"));
        assertTrue(spilled.contains("line-1"));
        assertTrue(spilled.contains("line-5"));
        assertTrue(spilled.contains("omitted"));
        assertTrue(spilled.contains("full_log=/tmp/trace.log"));
        assertTrue(spilled.contains("line-40"));
        assertEquals("short", McpEfficiencyFormatter.spillStackTrace("short", null));
        assertEquals("", McpEfficiencyFormatter.spillStackTrace(null, null));
        assertEquals(2, McpEfficiencyFormatter.batchSpillLogs(List.of("a", "b", "c"), 2, Path.of("/tmp")).size());
        assertTrue(McpEfficiencyFormatter.batchSpillLogs(List.of(), 0, null).isEmpty());
        assertEquals("null", McpEfficiencyFormatter.canonicalJson(null));
        assertTrue(McpEfficiencyFormatter.canonicalJson("a\"b\\c\nd\re\tf").contains("\\\""));
    }

    @Test
    void codeExploreSlicerRanksLexicalMatchBeyondFirst128Files() throws Exception {
        Path manyDir = Files.createDirectories(temp.resolve("many"));
        for (int i = 0; i < 135; i++) {
            String name = String.format("A%03dNoise.java", i);
            Files.writeString(manyDir.resolve(name),
                    "public class A" + String.format("%03d", i) + "Noise { public void noop() {} }\n");
        }
        Files.writeString(manyDir.resolve("Z999UniqueTarget.java"),
                "public class Z999UniqueTarget { public void rareCheckoutProbe() {} }\n");
        String packet = ShaftCodeExploreSlicer.explore(manyDir, "rareCheckoutProbe", 4, 16_000);
        assertTrue(packet.contains("Z999UniqueTarget"), packet);
    }
}
