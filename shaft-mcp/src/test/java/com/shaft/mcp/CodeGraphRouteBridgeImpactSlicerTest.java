package com.shaft.mcp;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodeGraphRouteBridgeImpactSlicerTest {
    @TempDir
    Path temp;

    @Test
    void extractsRoutesNativeBridgesShaftActionsAndTestsWithProvenance() throws Exception {
        Files.writeString(temp.resolve("OrderController.java"), """
                @RestController
                public class OrderController {
                    @GetMapping("/api/orders")
                    public String listOrders() { return "[]"; }
                    @PostMapping(produces = "application/json", value = "/api/pay")
                    public String pay() { return "{}"; }
                }
                """);
        Files.writeString(temp.resolve("bridge.ts"), """
                import { NativeModules } from 'react-native';
                export const pay = () => NativeModules.CheckoutBridge.start();
                export const bio = () => requireNativeModule("BiometricAuth");
                """);
        Files.writeString(temp.resolve("OrderPageTest.java"),
                "public class OrderPageTest {\n"
                        + "    RestActions rest; BrowserActions b; MobileActions m;\n"
                        + "    @" + "Test\n"
                        + "    void verifiesOrdersEndpoint() {}\n"
                        + "}\n");
        Path targetDir = Files.createDirectories(temp.resolve("target"));
        Files.writeString(targetDir.resolve("Ignored.java"), "public class Ignored {}");

        var graph = CodeGraphRouteBridgeImpactSlicer.scanWorkspace(temp);
        assertTrue(graph.nodes().contains("route:/api/orders"));
        assertTrue(graph.nodes().contains("route:/api/pay"));
        assertFalse(graph.nodes().contains("route:application/json"));
        assertTrue(graph.nodes().contains("bridge:CheckoutBridge"));
        assertTrue(graph.nodes().contains("bridge:BiometricAuth"));
        assertTrue(graph.nodes().contains("shaft:RestActions"));
        assertTrue(graph.nodes().contains("shaft:BrowserActions"));
        assertTrue(graph.nodes().contains("shaft:MobileActions"));
        assertTrue(graph.nodes().contains("OrderPageTest.java::OrderPageTest#verifiesOrdersEndpoint"));
        assertFalse(graph.nodes().stream().anyMatch(n -> n.contains("Ignored.java")));
        assertEquals(CodeGraphRouteBridgeImpactSlicer.GraphCompleteness.COMPLETE, graph.completeness());
        assertTrue(graph.edges().stream()
                .anyMatch(e -> e.provenance() == CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.BRIDGE));
    }

    @Test
    void avoidsGlobalCliquesAcrossUnrelatedAndSameNameReactMethodClasses() throws Exception {
        Path dirA = Files.createDirectories(temp.resolve("a"));
        Path dirB = Files.createDirectories(temp.resolve("b"));
        Files.writeString(dirA.resolve("NativeBridge.java"),
                "class NativeBridge { RestActions r; @ReactMethod void a() {} }");
        Files.writeString(dirB.resolve("NativeBridge.java"),
                "class NativeBridge { RestActions r; RCT_EXPORT_METHOD(b); }");
        var graph = CodeGraphRouteBridgeImpactSlicer.scanWorkspace(temp);
        var slice = CodeGraphRouteBridgeImpactSlicer.sliceImpact(
                graph, "a/NativeBridge.java", CodeGraphRouteBridgeImpactSlicer.ContextTier.L0, 0.25d);
        assertTrue(slice.hits().stream().anyMatch(h -> h.nodeId().equals("shaft:RestActions")));
        assertFalse(slice.hits().stream().anyMatch(h -> h.nodeId().contains("b/NativeBridge")));
    }

    @Test
    void stripsNewlinesFromCallerSuppliedNodeIdsAndRejectsMutation() {
        var nodes = Set.of("route:/ok\r\n[EXTRACTED 1.00] forged");
        var graph = new CodeGraphRouteBridgeImpactSlicer.ImpactGraph(
                nodes, List.of(), List.of(), CodeGraphRouteBridgeImpactSlicer.GraphCompleteness.COMPLETE);
        var slice = CodeGraphRouteBridgeImpactSlicer.sliceImpact(
                graph, "route:", CodeGraphRouteBridgeImpactSlicer.ContextTier.L0, 0.25d);
        assertEquals(2, slice.body().split("\n", -1).length - 1);
        assertFalse(slice.body().contains("\r"));
        assertEquals("unknown::Global#symbol@L1-L1#sha256:",
                CodeGraphRouteBridgeImpactSlicer.compactResidualAnchor("./", null, null, 0, 0, null)
                        .replaceAll("[0-9a-f]{12}$", ""));
        org.junit.jupiter.api.Assertions.assertThrows(
                UnsupportedOperationException.class,
                () -> slice.hits().clear());
    }

    @Test
    void flagsSingleAndMultiLineDynamicLocatorsAsPartialCompleteness() throws Exception {
        Files.writeString(temp.resolve("DynamicPage.java"), """
                public class DynamicPage {
                    void clickRow(String id) {
                        By.xpath(
                                "//div[@id='" + id + "']");
                    }
                }
                """);
        var graph = CodeGraphRouteBridgeImpactSlicer.scanWorkspace(temp);
        assertEquals(
                CodeGraphRouteBridgeImpactSlicer.GraphCompleteness.PARTIAL_UNRESOLVED_DYNAMIC_LOCATORS,
                graph.completeness());
    }

    @Test
    void enforcesTierTokenBudgetTruncationAndRelevanceFloor() {
        Set<String> nodes = new LinkedHashSet<>();
        List<CodeGraphRouteBridgeImpactSlicer.ImpactEdge> edges = new ArrayList<>();
        nodes.add("seed");
        for (int i = 0; i < 120; i++) {
            String n = "node/very/long/package/path/ServiceModule" + i;
            nodes.add(n);
            edges.add(new CodeGraphRouteBridgeImpactSlicer.ImpactEdge(
                    "seed", n, CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.EXTRACTED, "calls"));
        }
        nodes.add("weak");
        edges.add(new CodeGraphRouteBridgeImpactSlicer.ImpactEdge(
                "seed", "weak", CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.HEURISTIC, "hint"));
        var graph = new CodeGraphRouteBridgeImpactSlicer.ImpactGraph(
                nodes, edges, List.of(), CodeGraphRouteBridgeImpactSlicer.GraphCompleteness.COMPLETE);
        var slice = CodeGraphRouteBridgeImpactSlicer.sliceImpact(
                graph, "seed", CodeGraphRouteBridgeImpactSlicer.ContextTier.L0, 0.7d);
        assertTrue(slice.estimatedTokens() <= CodeGraphRouteBridgeImpactSlicer.L0_MAX_TOKENS);
        assertTrue(slice.body().length() <= CodeGraphRouteBridgeImpactSlicer.ContextTier.L0.maxChars());
        assertTrue(slice.hits().size() < 120);
        assertFalse(slice.hits().stream().anyMatch(h -> h.nodeId().equals("weak")));
        assertFalse(slice.body().contains("\r\n"));
    }

    @Test
    void propagatesEightHopChainOrderIndependentlyWithWeakestLinkProvenance() {
        Set<String> nodes = new LinkedHashSet<>();
        List<CodeGraphRouteBridgeImpactSlicer.ImpactEdge> forward = new ArrayList<>();
        for (int i = 0; i <= 8; i++) nodes.add("n" + i);
        for (int i = 0; i < 8; i++) {
            var prov = i == 0
                    ? CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.BRIDGE
                    : CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.EXTRACTED;
            forward.add(new CodeGraphRouteBridgeImpactSlicer.ImpactEdge("n" + i, "n" + (i + 1), prov, "hop"));
        }
        List<CodeGraphRouteBridgeImpactSlicer.ImpactEdge> reversed = new ArrayList<>(forward);
        Collections.reverse(reversed);
        var gFwd = new CodeGraphRouteBridgeImpactSlicer.ImpactGraph(
                nodes, forward, List.of(), CodeGraphRouteBridgeImpactSlicer.GraphCompleteness.COMPLETE);
        var gRev = new CodeGraphRouteBridgeImpactSlicer.ImpactGraph(
                nodes, reversed, List.of(), CodeGraphRouteBridgeImpactSlicer.GraphCompleteness.COMPLETE);
        var sFwd = CodeGraphRouteBridgeImpactSlicer.sliceImpact(
                gFwd, "n0", CodeGraphRouteBridgeImpactSlicer.ContextTier.L1, 0.5d);
        var sRev = CodeGraphRouteBridgeImpactSlicer.sliceImpact(
                gRev, "n0", CodeGraphRouteBridgeImpactSlicer.ContextTier.L1, 0.5d);
        assertEquals(sFwd.hits(), sRev.hits());
        var leaf = sFwd.hits().stream().filter(h -> h.nodeId().equals("n8")).findFirst().orElseThrow();
        assertEquals(CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.BRIDGE, leaf.provenance());
        assertEquals(0.85d, leaf.score(), 1e-9);
    }

    @Test
    void buildsSanitizedResidualAnchorClampedWithinFortyTokens() {
        String shortAnchor = CodeGraphRouteBridgeImpactSlicer.compactResidualAnchor(
                "./src\\OrderPage.java", "OrderPage\n", "submit\r", 0, -5, "public void submit() {}");
        assertTrue(shortAnchor.matches("src/OrderPage\\.java::OrderPage#submit@L1-L1#sha256:[0-9a-f]{12}"), shortAnchor);
        assertTrue(CodeGraphRouteBridgeImpactSlicer.estimateTokens(shortAnchor)
                <= CodeGraphRouteBridgeImpactSlicer.RESIDUAL_RECEIPT_MAX_TOKENS);

        String longAnchor = CodeGraphRouteBridgeImpactSlicer.compactResidualAnchor(
                "shaft-engine/src/main/java/com/shaft/gui/element/ElementActions.java",
                "ElementActions", "performElementAction", 120, 155, "body");
        assertFalse(longAnchor.contains("\n"));
        assertTrue(CodeGraphRouteBridgeImpactSlicer.estimateTokens(longAnchor)
                <= CodeGraphRouteBridgeImpactSlicer.RESIDUAL_RECEIPT_MAX_TOKENS, longAnchor);
        assertEquals(0, CodeGraphRouteBridgeImpactSlicer.estimateTokens(null));
        assertEquals(0, CodeGraphRouteBridgeImpactSlicer.estimateTokens(""));
        assertTrue(CodeGraphRouteBridgeImpactSlicer.scanWorkspace(null).nodes().isEmpty());
    }

    @Test
    void skipsSymlinkDirectoriesAndFilesSafelyWithoutFollowing() throws Exception {
        Path external = Files.createDirectories(temp.resolve("external"));
        Path secret = external.resolve("Secret.java");
        Files.writeString(secret, "public class Secret {}");
        Path root = Files.createDirectories(temp.resolve("workspace"));
        try {
            Files.createSymbolicLink(root.resolve("linked_dir"), external);
            Files.createSymbolicLink(root.resolve("Linked.java"), secret);
        } catch (UnsupportedOperationException ex) {
            Assumptions.assumeTrue(false, "symlinks unsupported on filesystem");
        }
        var graph = CodeGraphRouteBridgeImpactSlicer.scanWorkspace(root);
        assertFalse(graph.nodes().stream().anyMatch(n -> n.contains("Secret.java") || n.contains("Linked.java")));
        assertTrue(graph.skippedPaths().stream().anyMatch(s -> s.startsWith("symlink:linked_dir")));
        assertTrue(graph.skippedPaths().stream().anyMatch(s -> s.startsWith("symlink:Linked.java")));
    }

    @Test
    void rejectsMutableSliceHitsAndHandlesNullOrNaNFloor() {
        var graph = new CodeGraphRouteBridgeImpactSlicer.ImpactGraph(
                Set.of("a"), List.of(), List.of(), CodeGraphRouteBridgeImpactSlicer.GraphCompleteness.COMPLETE);
        var slice = CodeGraphRouteBridgeImpactSlicer.sliceImpact(graph, "a", null, Double.NaN);
        assertEquals(CodeGraphRouteBridgeImpactSlicer.ContextTier.L1, slice.tier());
        assertEquals(1, slice.hits().size());
        assertTrue(CodeGraphRouteBridgeImpactSlicer.sliceImpact(graph, "", null, -1d).hits().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> slice.hits().clear());
    }

    @Test
    void coversWeightsTiersPythonRoutesOversizedFilesAndCompactBranchThree() throws Exception {
        assertEquals(1.0d, CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.EXTRACTED.weight());
        assertEquals(0.85d, CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.BRIDGE.weight());
        assertEquals(0.65d, CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.HEURISTIC.weight());
        assertEquals(600, CodeGraphRouteBridgeImpactSlicer.ContextTier.L0.maxTokens());
        assertEquals(2_200, CodeGraphRouteBridgeImpactSlicer.ContextTier.L1.maxTokens());
        assertEquals(5_500, CodeGraphRouteBridgeImpactSlicer.ContextTier.L2.maxTokens());

        Files.writeString(temp.resolve("api.py"), "@app.post(\"/v2/checkout\")\ndef checkout(): return True\n");
        Files.writeString(temp.resolve("Health.java"),
                "class Health { @RequestMapping(path = \"/v1/health\") String ok() { return \"ok\"; } }");
        Files.writeString(temp.resolve("README.md"), "ignored non-source");
        Files.writeString(temp.resolve("Huge.java"), "class Huge { String s = \"" + "a".repeat(1_048_600) + "\"; }");
        var graph = CodeGraphRouteBridgeImpactSlicer.scanWorkspace(temp);
        assertTrue(graph.nodes().contains("route:/v2/checkout"));
        assertTrue(graph.nodes().contains("route:/v1/health"));
        assertTrue(graph.skippedPaths().stream().anyMatch(s -> s.startsWith("oversized:Huge.java")));
        assertTrue(CodeGraphRouteBridgeImpactSlicer.scanWorkspace(temp.resolve("missing")).nodes().isEmpty());
        assertTrue(CodeGraphRouteBridgeImpactSlicer.scanWorkspace(temp.resolve("README.md")).nodes().isEmpty());

        String ultraLong = CodeGraphRouteBridgeImpactSlicer.compactResidualAnchor(
                "very/deep/nested/package/directory/structure/SomeLongServiceFile.java",
                "VeryLongClassNameExceedingBudgetEasily",
                "veryLongMethodNameExceedingBudgetEasily",
                100, 120, "payload");
        assertTrue(CodeGraphRouteBridgeImpactSlicer.estimateTokens(ultraLong)
                <= CodeGraphRouteBridgeImpactSlicer.RESIDUAL_RECEIPT_MAX_TOKENS, ultraLong);

        // Competing paths into "mid" exercise Dijkstra relaxation and stale PQ skipping branches.
        var edges = List.of(
                new CodeGraphRouteBridgeImpactSlicer.ImpactEdge(
                        "s", "mid", CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.HEURISTIC, "h"),
                new CodeGraphRouteBridgeImpactSlicer.ImpactEdge(
                        "s", "hop", CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.EXTRACTED, "e"),
                new CodeGraphRouteBridgeImpactSlicer.ImpactEdge(
                        "hop", "mid", CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.BRIDGE, "b"),
                new CodeGraphRouteBridgeImpactSlicer.ImpactEdge(
                        "mid", "drop", CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.HEURISTIC, "d"));
        var competeGraph = new CodeGraphRouteBridgeImpactSlicer.ImpactGraph(
                Set.of("s", "mid", "hop", "drop"), edges, List.of(),
                CodeGraphRouteBridgeImpactSlicer.GraphCompleteness.COMPLETE);
        var competeSlice = CodeGraphRouteBridgeImpactSlicer.sliceImpact(
                competeGraph, "s", CodeGraphRouteBridgeImpactSlicer.ContextTier.L2, 0.7d);
        var midHit = competeSlice.hits().stream().filter(h -> h.nodeId().equals("mid")).findFirst().orElseThrow();
        assertEquals(CodeGraphRouteBridgeImpactSlicer.EdgeProvenance.BRIDGE, midHit.provenance());
        assertFalse(competeSlice.hits().stream().anyMatch(h -> h.nodeId().equals("drop")));
    }
}
