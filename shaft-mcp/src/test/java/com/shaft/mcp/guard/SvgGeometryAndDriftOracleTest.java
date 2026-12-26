package com.shaft.mcp.guard;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SvgGeometryAndDriftOracleTest {

    private static final String VALID_HTML = String.join("\n",
            "<!doctype html>",
            "<html><head>",
            "<!-- <svg></svg> -->",
            "<script>const fake = \"<svg><rect/></svg>\"; if (a < b && c === '\"') {}</script>",
            "<style>.x::before { content: '<svg>'; }</style>",
            "</head>",
            "<body>",
            "  <svg xmlns=\"http://www.w3.org/2000/svg\" width=\"520\" height=\"260\" viewBox=\"0 0 520 260\">",
            "    <rect data-role=\"container\" x=\"16\" y=\"16\" width=\"488\" height=\"176\"/>",
            "    <foreignObject x=\"32\" y=\"40\" width=\"96\" height=\"48\">",
            "      <div xmlns=\"http://www.w3.org/1999/xhtml\"><svg width=\"12\" height=\"12\"><rect x=\"1\" y=\"1\" width=\"10\" height=\"10\"/></svg></div>",
            "    </foreignObject>",
            "    <path data-role=\"relationship\" data-rel-id=\"r1\" d=\"M 140 64 L 240 64 L 240 112 L 340 112\"/>",
            "    <rect data-role=\"edge-label\" data-rel-id=\"r1\" x=\"172\" y=\"44\" width=\"44\" height=\"14\"/>",
            "    <rect data-role=\"legend\" x=\"16\" y=\"212\" width=\"160\" height=\"32\"/>",
            "  </svg>",
            "</body></html>"
    );

    @Test
    void passesNineGatesWithNestedForeignObjectAndScriptSvgLiterals() {
        var report = SvgGeometryAndDriftOracle.validateShowcase(VALID_HTML);
        assertTrue(report.ok(), report.checks().toString());
        assertEquals(9, report.checks().size());
        var segH = new SvgGeometryAndDriftOracle.Segment("h", 0, 10, 20, 10);
        assertTrue(segH.isHorizontal());
        assertFalse(segH.isVertical());
        assertTrue(segH.isOrthogonal());
        var box = new SvgGeometryAndDriftOracle.Box("b", 10, 20, 30, 40);
        assertEquals(40.0, box.x2());
        assertEquals(60.0, box.y2());
    }

    private static SvgGeometryAndDriftOracle.GateResult gate(
            SvgGeometryAndDriftOracle.ValidationReport report, String name
    ) {
        return Objects.requireNonNull(report.byName().get(name), name);
    }

    @Test
    void extractsSelfClosingAndMultipleRootSvgsAndEnforcesSizeCap() {
        assertEquals(1, SvgGeometryAndDriftOracle.extractTopLevelSvgs("<svg width='10'/>").size());
        var multi = SvgGeometryAndDriftOracle.validateShowcase("<svg></svg><svg></svg>");
        assertFalse(multi.ok());
        assertFalse(gate(multi, "single_svg").ok());
        assertEquals(9, multi.checks().size());

        String oversized = "a".repeat(SvgGeometryAndDriftOracle.MAX_DOCUMENT_BYTES + 1);
        assertThrows(IllegalArgumentException.class, () -> SvgGeometryAndDriftOracle.extractTopLevelSvgs(oversized));
    }

    @Test
    void catchesNaNDiagonalVueInlineScriptAndEventHandlers() {
        String nanHtml = VALID_HTML.replace("x=\"16\" y=\"212\"", "x=\"NaN\" y=\"212\"");
        var nanRep = SvgGeometryAndDriftOracle.validateShowcase(nanHtml);
        assertFalse(nanRep.ok());
        assertFalse(gate(nanRep, "finite_svg").ok());

        String diagHtml = VALID_HTML.replace("L 240 64", "L 245 79");
        var diagRep = SvgGeometryAndDriftOracle.validateShowcase(diagHtml);
        assertFalse(diagRep.ok());
        assertFalse(gate(diagRep, "orthogonal_arrows").ok());

        String vueHtml = VALID_HTML.replace(
                "width=\"520\"",
                "width=\"520px\" data-brand=\"vue\" onclick=\"alert(1)\""
        );
        var vueRep = SvgGeometryAndDriftOracle.validateShowcase(vueHtml);
        assertFalse(gate(vueRep, "finite_svg").ok());
        assertTrue(gate(vueRep, "finite_svg").details().stream().anyMatch(s -> s.contains("vue")));
        assertTrue(gate(vueRep, "finite_svg").details().stream().anyMatch(s -> s.contains("onclick")));

        String scriptInSvg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>1</script></svg>";
        assertFalse(gate(SvgGeometryAndDriftOracle.validateShowcase(scriptInSvg), "finite_svg").ok());

        String malformed = "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect></svg>";
        assertFalse(gate(SvgGeometryAndDriftOracle.validateShowcase(malformed), "finite_svg").ok());
    }

    @Test
    void catchesCrossingsCorridorsBorderRunsRhythmLabelsAndLegends() {
        String html = String.join("\n",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"400\" height=\"300\">",
                "  <rect data-role=\"container\" x=\"10\" y=\"10\" width=\"200\" height=\"100\"/>",
                "  <path data-role=\"relationship\" data-rel-id=\"a\" d=\"M 10 10 H 100 V 40 H 104 V 80 Z\"/>",
                "  <path data-role=\"relationship\" data-rel-id=\"b\" d=\"M 20 10 H 80 V 60\"/>",
                "  <path data-role=\"relationship\" data-rel-id=\"c\" d=\"M 10 60 H 120\"/>",
                "  <path data-role=\"relationship\" data-rel-id=\"d\" d=\"M 80 20 V 55\"/>",
                "  <rect data-role=\"edge-label\" data-rel-id=\"other\" x=\"100\" y=\"60\" width=\"20\" height=\"10\"/>",
                "  <rect data-role=\"legend\" x=\"10\" y=\"68\" width=\"80\" height=\"20\"/>",
                "</svg>"
        );
        var rep = SvgGeometryAndDriftOracle.validateShowcase(html);
        assertFalse(rep.ok());
        assertFalse(gate(rep, "orthogonal_arrows").ok());
        assertFalse(gate(rep, "relationship_crossings").ok());
        assertFalse(gate(rep, "relationship_corridors").ok());
        assertFalse(gate(rep, "container_border_runs").ok());
        assertFalse(gate(rep, "route_rhythm").ok());
        assertFalse(gate(rep, "label_route_clearance").ok());
        assertFalse(gate(rep, "legend_clearance").ok());
    }

    @Test
    void blocksHtmlParserDifferentialsNamespacesDuplicatesAndNegativeRect() {
        String expandingRaw = "a<script>\u0130\u0130\u0130\u0130\u0130</script><svg><script>bad()</script></svg><svg></svg>";
        assertEquals(2, SvgGeometryAndDriftOracle.extractTopLevelSvgs(expandingRaw).size());
        assertFalse(SvgGeometryAndDriftOracle.validateShowcase(expandingRaw).ok());

        String slashTag = "<svg/xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>";
        assertFalse(SvgGeometryAndDriftOracle.validateShowcase(slashTag).ok());

        String abruptComment = "<!--><svg xmlns=\"http://www.w3.org/2000/svg\"></svg>";
        assertEquals(1, SvgGeometryAndDriftOracle.extractTopLevelSvgs(abruptComment).size());

        String selfClosedScript = "<script/><svg xmlns=\"http://www.w3.org/2000/svg\"></svg></script>";
        assertEquals(0, SvgGeometryAndDriftOracle.extractTopLevelSvgs(selfClosedScript).size());

        String nsShadow = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:c=\"urn:x\">"
                + "<rect x=\"NaN\" c:x=\"10\" y=\"0\" width=\"10\" height=\"10\"/>"
                + "<rect x=\"0\" y=\"0\" width=\"-5\" height=\"10\"/>"
                + "</svg>";
        var nsRep = SvgGeometryAndDriftOracle.validateShowcase(nsShadow);
        assertFalse(gate(nsRep, "finite_svg").ok());
        assertTrue(gate(nsRep, "finite_svg").details().stream().anyMatch(s -> s.contains("NaN")));
        assertTrue(gate(nsRep, "finite_svg").details().stream().anyMatch(s -> s.contains("negative rect")));

        String dupIds = "<svg xmlns=\"http://www.w3.org/2000/svg\">"
                + "<path data-role=\"relationship\" data-rel-id=\"same\" d=\"M 10 20 H 90\"/>"
                + "<path data-role=\"relationship\" data-rel-id=\"same\" d=\"M 50 0 V 60\"/>"
                + "</svg>";
        assertFalse(gate(SvgGeometryAndDriftOracle.validateShowcase(dupIds), "relationship_crossings").ok());

        String bangComment = "<!-- x --!><svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg><!-- --><svg></svg>";
        assertEquals(2, SvgGeometryAndDriftOracle.extractTopLevelSvgs(bangComment).size());
        assertFalse(SvgGeometryAndDriftOracle.validateShowcase(bangComment).ok());

        String longSFold = "<script>const x=\"</\u017Fcript><!--\";</script><svg><script>bad()</script></svg><!-- --><svg></svg>";
        assertEquals(2, SvgGeometryAndDriftOracle.extractTopLevelSvgs(longSFold).size());
        assertFalse(SvgGeometryAndDriftOracle.validateShowcase(longSFold).ok());

        String cdataSvg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><desc><![CDATA[quote \" and </svg>]]></desc></svg>";
        assertEquals(1, SvgGeometryAndDriftOracle.extractTopLevelSvgs(cdataSvg).size());
        assertTrue(SvgGeometryAndDriftOracle.validateShowcase(cdataSvg).ok());
    }

    @Test
    void flagsInvalidPathSyntax() {
        for (String d : List.of("", "Z", "M 10 10", "M 10", "M NaN 10", "M 10 10 H bad", "M 10 10 V bad", "M 10 10 H Infinity", "M 10 10 V -Infinity", "M 10,10 H 2.5e1 V .5e-1 @", "M 10 10 H 0x1p4", "M 10 10 H 10d", "Q 1 2 3 4")) {
            String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><path data-role=\"relationship\" data-rel-id=\"p\" d=\"" + d + "\"/></svg>";
            var rep = SvgGeometryAndDriftOracle.validateShowcase(svg);
            assertFalse(gate(rep, "finite_svg").ok(), "expected failure for d=" + d);
        }
    }

    @Test
    void immutableDriftRejectsInvalidThresholdAndRespectsEntrypointReachability() {
        assertThrows(
                IllegalArgumentException.class,
                () -> SvgGeometryAndDriftOracle.compareImmutableDrift(Set.of(), List.of(), "oops", Map.of(), Set.of())
        );
        assertThrows(IllegalArgumentException.class, () -> SvgGeometryAndDriftOracle.Severity.parseStrict(" "));
        assertEquals(SvgGeometryAndDriftOracle.Severity.MEDIUM, SvgGeometryAndDriftOracle.Severity.parseStrict("medium"));
        assertEquals(SvgGeometryAndDriftOracle.Severity.LOW, SvgGeometryAndDriftOracle.Severity.parseStrict("LOW"));

        var findings = List.of(
                new SvgGeometryAndDriftOracle.DriftFinding("fp-base", "cycle", SvgGeometryAndDriftOracle.Severity.HIGH, "com.shaft.a"),
                new SvgGeometryAndDriftOracle.DriftFinding("fp-low", "smell", SvgGeometryAndDriftOracle.Severity.LOW, "com.shaft.c"),
                new SvgGeometryAndDriftOracle.DriftFinding("fp-new", "cycle", SvgGeometryAndDriftOracle.Severity.CRITICAL, "com.shaft.b")
        );
        var graph = Map.of(
                "com.shaft.cli", Set.of("com.shaft.core"),
                "com.shaft.core", Set.of("com.shaft.cli"),
                "com.shaft.orphan", Set.<String>of()
        );
        var res = SvgGeometryAndDriftOracle.compareImmutableDrift(
                Set.of("fp-base"), findings, "high", graph, Set.of("com.shaft.cli")
        );
        assertFalse(res.ok());
        assertEquals(1, res.newBlockingFindings().size());
        assertEquals("fp-new", res.newBlockingFindings().get(0).fingerprint());
        assertEquals(Set.of("com.shaft.orphan"), res.deadUnreachableModules());
    }
}
