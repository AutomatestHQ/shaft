package com.shaft.gui.element;

import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Unit tests for {@link DomSourceProvenance} and {@link DomSourceProvenanceResolver} (#8611 / #8613).
 */
public class DomSourceProvenanceTest {

    @Test
    public void parsesReadOnlyProvenanceFromReactFiberVueDataOidAndSourceMaps() throws Exception {
        // Verify read-only JS probe performs zero DOM mutations
        Assert.assertFalse(DomSourceProvenance.READ_ONLY_PROVENANCE_JS.contains("setAttribute"));
        Assert.assertFalse(DomSourceProvenance.READ_ONLY_PROVENANCE_JS.contains("appendChild"));

        Optional<DomSourceProvenance> react = DomSourceProvenance.fromJsMap(Map.of(
                "filePath", "src/components/CheckoutButton.tsx",
                "lineNumber", 42,
                "columnNumber", 7,
                "componentName", "CheckoutButton",
                "sourceKind", "react-fiber"));
        Assert.assertTrue(react.isPresent());
        Assert.assertEquals(react.get().locationLabel(), "src/components/CheckoutButton.tsx:42:7");
        Assert.assertTrue(DomSourceProvenanceResolver.toAttachmentJson(react.get()).contains("CheckoutButton.tsx:42:7"));

        Optional<DomSourceProvenance> oid = DomSourceProvenance.fromJsMap(Map.of(
                "rawOid", "oid-hero-cta",
                "sourceKind", "data-oid"));
        Assert.assertTrue(oid.isPresent());
        Assert.assertEquals(oid.get().locationLabel(), "oid-hero-cta");

        Assert.assertTrue(DomSourceProvenance.fromJsMap(null).isEmpty());
        Assert.assertTrue(DomSourceProvenance.fromJsMap(Map.of("filePath", "   ")).isEmpty());

        // WebDriver JavascriptExecutor integration
        WebDriver driver = mock(WebDriver.class, withSettings().extraInterfaces(JavascriptExecutor.class));
        WebElement element = mock(WebElement.class);
        when(((JavascriptExecutor) driver).executeScript(anyString(), any())).thenReturn(Map.of(
                "filePath", "src/views/Cart.vue",
                "lineNumber", 1,
                "columnNumber", 1,
                "componentName", "Cart",
                "sourceKind", "vue-sfc"));
        Optional<DomSourceProvenance> resolved = DomSourceProvenanceResolver.resolve(driver, element);
        Assert.assertTrue(resolved.isPresent());
        Assert.assertEquals(resolved.get().sourceKind(), "vue-sfc");

        // Pure-JDK Source Map v3 VLQ resolution
        Path mapFile = Files.createTempFile("bundle-", ".js.map");
        try {
            // AAAA => genCol=0, srcIdx=0, origLine=0, origCol=0; IACQ => genCol+=4, srcIdx+=0, origLine+=1, origCol+=8
            Files.writeString(mapFile, """
                    {"version":3,"sources":["src/App.tsx"],"mappings":"AAAA,IACQ"}
                    """, StandardCharsets.UTF_8);
            DomSourceProvenance minified = new DomSourceProvenance("dist/bundle.js", 1, 5, "App", "react-fiber");
            DomSourceProvenance mapped = DomSourceProvenanceResolver.resolveWithSourceMap(minified, mapFile);
            Assert.assertEquals(mapped.filePath(), "src/App.tsx");
            Assert.assertEquals(mapped.lineNumber(), 2);
            Assert.assertEquals(mapped.columnNumber(), 9);
            Assert.assertEquals(DomSourceProvenanceResolver.decodeVlqSegment("AAAA"), new int[]{0, 0, 0, 0});
            Assert.assertEquals(DomSourceProvenanceResolver.decodeVlqSegment("!bad!").length, 0);
            Assert.assertEquals(DomSourceProvenanceResolver.decodeVlqSegment("g").length, 0);
            Assert.assertEquals(DomSourceProvenanceResolver.decodeVlqSegment("ggggggg").length, 0);
            Assert.assertTrue(DomSourceProvenance.READ_ONLY_PROVENANCE_JS.contains("hops < 256"));
            Assert.assertEquals(
                    DomSourceProvenanceResolver.extractSources("{\"sources\":[\"app/users/[id]/page.tsx\"]}"),
                    List.of("app/users/[id]/page.tsx"));
            Assert.assertTrue(DomSourceProvenanceResolver.toAttachmentJson(
                    new DomSourceProvenance("a\u0007b.tsx", 1, 1, "C", "data-oid")).contains("\\u0007"));
            Assert.assertTrue(DomSourceProvenanceResolver.lookupSourceMapPosition(minified, "{}").isEmpty());
            Assert.assertSame(minified, DomSourceProvenanceResolver.resolveWithSourceMap(minified, null));
            Assert.assertEquals(new DomSourceProvenance("a.tsx", 10, 0, "A", "data-oid").locationLabel(), "a.tsx:10");
            Assert.assertTrue(DomSourceProvenanceResolver.resolve(mock(WebDriver.class), element).isEmpty());
            Assert.assertTrue(DomSourceProvenanceResolver.resolve(driver, null).isEmpty());
            when(((JavascriptExecutor) driver).executeScript(anyString(), any())).thenThrow(new RuntimeException("js err"));
            Assert.assertTrue(DomSourceProvenanceResolver.resolve(driver, element).isEmpty());
        } finally {
            Files.deleteIfExists(mapFile);
        }
    }

    @Test
    public void extractSourcesSkipsEarlierStringOccurrencesAndHandlesWhitespace() {
        String mapWithEarlierLiteral =
                "{\"file\":\"not \\\"sources\\\" here\",\"sources\" : [ \"src/Real.tsx\" , \"app/[id]/page.tsx\" ]}";
        Assert.assertEquals(
                DomSourceProvenanceResolver.extractSources(mapWithEarlierLiteral),
                List.of("src/Real.tsx", "app/[id]/page.tsx"));

        String mapWithEscapedMarker =
                "{\"note\":\"escaped \\\"sources\\\":[1]\",\"sources\":[\"src/Ok.tsx\"]}";
        Assert.assertEquals(
                DomSourceProvenanceResolver.extractSources(mapWithEscapedMarker),
                List.of("src/Ok.tsx"));
    }

    @Test
    public void coversSourceMapEdgeCasesEscapesAndMultiLineVlq() throws Exception {
        DomSourceProvenance base = new DomSourceProvenance("dist/app.js", 2, 5, "Btn", "react-fiber");
        Assert.assertNull(DomSourceProvenanceResolver.resolveWithSourceMap(null, Path.of("unused.map")));
        DomSourceProvenance zeroLine = new DomSourceProvenance("dist/app.js", 0, 0, "", "data-oid");
        Assert.assertSame(zeroLine, DomSourceProvenanceResolver.resolveWithSourceMap(zeroLine, Path.of("unused.map")));

        Path tmpDir = Files.createTempDirectory("shaft-smap-edge-");
        try {
            Assert.assertSame(base, DomSourceProvenanceResolver.resolveWithSourceMap(base, tmpDir));
            Assert.assertSame(base, DomSourceProvenanceResolver.resolveWithSourceMap(base, tmpDir.resolve("missing.map")));

            Path targetMap = Files.writeString(tmpDir.resolve("real.map"),
                    "{\"sources\":[\"a.tsx\"],\"mappings\":\"AAAA\"}", StandardCharsets.UTF_8);
            try {
                Path linkMap = Files.createSymbolicLink(tmpDir.resolve("link.map"), targetMap);
                Assert.assertSame(base, DomSourceProvenanceResolver.resolveWithSourceMap(base, linkMap));
            } catch (UnsupportedOperationException ignored) {
                // Skip symlink assertion on filesystems without symlink support
            }

            String multiMap = """
                    {"sources":["src/First.tsx","src/Second.tsx"],"mappings":"AAAA,,!bad!,A;AACA,ICDA"}
                    """;
            Optional<DomSourceProvenance> mapped = DomSourceProvenanceResolver.lookupSourceMapPosition(base, multiMap);
            Assert.assertTrue(mapped.isPresent());
            Assert.assertEquals(mapped.get().filePath(), "src/Second.tsx");

            Assert.assertEquals(
                    DomSourceProvenanceResolver.extractSources(
                            "{\"sources\":\"not-array\",\"sources\" : [\"a\\nb\\rc\\td\\\"e\\\\f\\/g\\xh\"]}"),
                    List.of("a\nb\rc\td\"e\\f/gxh"));
            Assert.assertTrue(DomSourceProvenanceResolver.extractSources("{\"sources\":[\"unterminated}").isEmpty());
            Assert.assertTrue(DomSourceProvenanceResolver.extractSources("{\"other\":[]}").isEmpty());
            Assert.assertTrue(DomSourceProvenanceResolver.extractSources("{\"sources\" \"no-colon\"}").isEmpty());

            String json = DomSourceProvenanceResolver.toAttachmentJson(
                    new DomSourceProvenance("a\\b\"c\nd\re\tf\u0001.tsx", 1, 1, "Comp", "react-fiber"));
            Assert.assertTrue(json.contains("\\\\"));
            Assert.assertTrue(json.contains("\\\""));
            Assert.assertTrue(json.contains("\\n"));
            Assert.assertTrue(json.contains("\\r"));
            Assert.assertTrue(json.contains("\\t"));
            Assert.assertTrue(json.contains("\\u0001"));

            Optional<DomSourceProvenance> fallback = DomSourceProvenance.fromJsMap(Map.of(
                    "filePath", "src/Fallback.tsx",
                    "lineNumber", "not-a-number",
                    "columnNumber", 0));
            Assert.assertTrue(fallback.isPresent());
            Assert.assertEquals(fallback.get().lineNumber(), 0);
            Assert.assertEquals(fallback.get().locationLabel(), "src/Fallback.tsx");
        } finally {
            Files.deleteIfExists(tmpDir.resolve("link.map"));
            Files.deleteIfExists(tmpDir.resolve("real.map"));
            Files.deleteIfExists(tmpDir);
        }
    }
}
