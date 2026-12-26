package com.shaft.mcp;

import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.Exploitation;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.McpSurfaceAuditResult;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.McpToolSpec;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.MissionPrevalence;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.PinHoldWaiver;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.PurlEntry;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.RiskScoreResult;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.Severity;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.SsvcDecision;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.TechnicalImpact;
import com.shaft.mcp.CveSsvcAndMcpSurfaceAuditor.WaiverStatus;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.xml.sax.SAXParseException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** JUnit 5 verification suite for {@link CveSsvcAndMcpSurfaceAuditor} (+0 test dependencies). */
class CveSsvcAndMcpSurfaceAuditorTest {

    @Test
    void extractsDirectMavenPurlsIgnoresNestedSectionsAndResolvesCompositeProperties() {
        String pom = """
                <project>
                  <groupId>io.github.shafthq</groupId>
                  <artifactId>demo</artifactId>
                  <version>1.2.3</version>
                  <properties>
                    <sel.major>4</sel.major>
                    <sel.minor>27.0</sel.minor>
                    <sel.ref>${sel.major}.${sel.minor}</sel.ref>
                  </properties>
                  <dependencyManagement>
                    <dependencies>
                      <dependency>
                        <groupId>org.ignored</groupId>
                        <artifactId>managed-only</artifactId>
                        <version>9.9.9</version>
                      </dependency>
                    </dependencies>
                  </dependencyManagement>
                  <dependencies>
                    <!-- <!DOCTYPE comment-should-not-fail> -->
                    <dependency>
                      <groupId>org.seleniumhq.selenium</groupId>
                      <artifactId>selenium-java</artifactId>
                      <version>${sel.ref}</version>
                      <exclusions>
                        <exclusion>
                          <groupId>org.excluded</groupId>
                          <artifactId>excluded-art</artifactId>
                        </exclusion>
                      </exclusions>
                    </dependency>
                    <dependency>
                      <groupId>com.google.code.gson</groupId>
                      <artifactId>gson</artifactId>
                      <version>${project.version}</version>
                      <scope>test</scope>
                    </dependency>
                    <dependency>
                      <groupId>com.example</groupId>
                      <artifactId>no-version</artifactId>
                    </dependency>
                  </dependencies>
                  <build>
                    <plugins>
                      <plugin>
                        <dependencies>
                          <dependency>
                            <groupId>org.ignored</groupId>
                            <artifactId>plugin-dep</artifactId>
                            <version>1.0.0</version>
                          </dependency>
                        </dependencies>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """;
        List<PurlEntry> purls = CveSsvcAndMcpSurfaceAuditor.extractMavenPurls(pom);
        assertEquals(3, purls.size());
        assertEquals("pkg:maven/com.example/no-version@UNKNOWN", purls.get(0).toPurl());
        assertEquals("pkg:maven/com.google.code.gson/gson@1.2.3", purls.get(1).toPurl());
        assertEquals("test", purls.get(1).scope());
        assertEquals("pkg:maven/org.seleniumhq.selenium/selenium-java@4.27.0", purls.get(2).toPurl());
        assertEquals("compile", purls.get(2).scope());

        assertThrows(IllegalArgumentException.class, () -> new PurlEntry(null, "gson", "2.11.0", "compile"));
        assertThrows(IllegalArgumentException.class, () -> new PurlEntry("com.example", " ", "1.0", "compile"));
    }

    @Test
    void rejectsXxeNonProjectRootAndMalformedPomXml() throws Exception {
        String malicious = """
                <?xml version="1.0"?>
                <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <project><dependencies/></project>
                """;
        IllegalArgumentException xxe = assertThrows(
                IllegalArgumentException.class,
                () -> CveSsvcAndMcpSurfaceAuditor.extractMavenPurls(malicious));
        assertTrue(Objects.requireNonNullElse(xxe.getMessage(), "").contains("XXE_REJECTED"));

        IllegalArgumentException nonProject = assertThrows(
                IllegalArgumentException.class,
                () -> CveSsvcAndMcpSurfaceAuditor.extractMavenPurls("<notproject/>"));
        assertTrue(Objects.requireNonNullElse(nonProject.getMessage(), "").contains("INVALID_POM_XML"));

        IllegalArgumentException broken = assertThrows(
                IllegalArgumentException.class,
                () -> CveSsvcAndMcpSurfaceAuditor.extractMavenPurls("<project>"));
        assertTrue(Objects.requireNonNullElse(broken.getMessage(), "").contains("INVALID_POM_XML"));

        SAXParseException sample = new SAXParseException("boom", null);
        CveSsvcAndMcpSurfaceAuditor.STRICT_SILENT_ERROR_HANDLER.warning(sample);
        assertThrows(SAXParseException.class, () -> CveSsvcAndMcpSurfaceAuditor.STRICT_SILENT_ERROR_HANDLER.error(sample));
        assertThrows(SAXParseException.class, () -> CveSsvcAndMcpSurfaceAuditor.STRICT_SILENT_ERROR_HANDLER.fatalError(sample));

        String bomb = """
                <project>
                  <properties>
                    <p0>AAAAAAAAAA</p0>
                    <p1>${p0}${p0}${p0}${p0}${p0}${p0}${p0}${p0}${p0}${p0}</p1>
                    <p2>${p1}${p1}${p1}${p1}${p1}${p1}${p1}${p1}${p1}${p1}</p2>
                    <p3>${p2}${p2}${p2}${p2}${p2}${p2}${p2}${p2}${p2}${p2}</p3>
                    <p4>${p3}${p3}${p3}${p3}${p3}${p3}${p3}${p3}${p3}${p3}</p4>
                  </properties>
                  <dependencies>
                    <dependency>
                      <groupId>com.example</groupId>
                      <artifactId>bomb</artifactId>
                      <version>${p4}</version>
                    </dependency>
                  </dependencies>
                </project>
                """;
        IllegalArgumentException boomEx = assertThrows(
                IllegalArgumentException.class,
                () -> CveSsvcAndMcpSurfaceAuditor.extractMavenPurls(bomb));
        assertTrue(Objects.requireNonNullElse(boomEx.getMessage(), "").contains("property expansion exceeds limit"));
    }

    @Test
    void computesCompositeRiskThresholdsAndKevOverride() {
        RiskScoreResult kev = CveSsvcAndMcpSurfaceAuditor.computeCompositeRisk(4.0, 0.10, true, false);
        assertEquals(76.0, kev.score());
        assertEquals(Severity.CRITICAL, kev.severity());
        assertTrue(kev.kevOverrideApplied());

        RiskScoreResult kevHigh = CveSsvcAndMcpSurfaceAuditor.computeCompositeRisk(10.0, 1.0, true, true);
        assertEquals(100.0, kevHigh.score());
        assertEquals(Severity.CRITICAL, kevHigh.severity());
        assertFalse(kevHigh.kevOverrideApplied());

        RiskScoreResult high = CveSsvcAndMcpSurfaceAuditor.computeCompositeRisk(9.0, 0.80, false, true);
        assertEquals(61.0, high.score());
        assertEquals(Severity.HIGH, high.severity());
        assertFalse(high.kevOverrideApplied());

        RiskScoreResult medium = CveSsvcAndMcpSurfaceAuditor.computeCompositeRisk(5.0, 0.50, false, false);
        assertEquals(27.5, medium.score());
        assertEquals(Severity.MEDIUM, medium.severity());

        RiskScoreResult low = CveSsvcAndMcpSurfaceAuditor.computeCompositeRisk(Double.NaN, -1.0, false, false);
        assertEquals(0.0, low.score());
        assertEquals(Severity.LOW, low.severity());

        RiskScoreResult clamped = CveSsvcAndMcpSurfaceAuditor.computeCompositeRisk(Double.POSITIVE_INFINITY, 2.0, false, true);
        assertEquals(70.0, clamped.score());
        assertEquals(Severity.HIGH, clamped.severity());
    }

    @Test
    void evaluatesSsvcV2DecisionTreeAndLabels() {
        assertEquals(
                SsvcDecision.ACT,
                CveSsvcAndMcpSurfaceAuditor.evaluateSsvcV2(
                        Exploitation.ACTIVE, true, TechnicalImpact.TOTAL, MissionPrevalence.SUPPORT));
        assertEquals("Act", SsvcDecision.ACT.label());
        assertEquals(
                SsvcDecision.ACT,
                CveSsvcAndMcpSurfaceAuditor.evaluateSsvcV2(
                        Exploitation.ACTIVE, false, TechnicalImpact.PARTIAL, MissionPrevalence.SUPPORT));
        assertEquals(
                SsvcDecision.ATTEND,
                CveSsvcAndMcpSurfaceAuditor.evaluateSsvcV2(
                        Exploitation.ACTIVE, false, TechnicalImpact.PARTIAL, MissionPrevalence.MINIMAL));
        assertEquals("Attend", SsvcDecision.ATTEND.label());
        assertEquals(
                SsvcDecision.ACT,
                CveSsvcAndMcpSurfaceAuditor.evaluateSsvcV2(
                        Exploitation.POC, true, TechnicalImpact.TOTAL, MissionPrevalence.ESSENTIAL));
        assertEquals(
                SsvcDecision.ATTEND,
                CveSsvcAndMcpSurfaceAuditor.evaluateSsvcV2(
                        Exploitation.POC, true, TechnicalImpact.TOTAL, MissionPrevalence.SUPPORT));
        assertEquals(
                SsvcDecision.ATTEND,
                CveSsvcAndMcpSurfaceAuditor.evaluateSsvcV2(
                        Exploitation.POC, false, TechnicalImpact.TOTAL, MissionPrevalence.ESSENTIAL));
        assertEquals(
                SsvcDecision.TRACK_STAR,
                CveSsvcAndMcpSurfaceAuditor.evaluateSsvcV2(
                        Exploitation.POC, false, TechnicalImpact.PARTIAL, MissionPrevalence.SUPPORT));
        assertEquals("Track*", SsvcDecision.TRACK_STAR.label());
        assertEquals(
                SsvcDecision.TRACK_STAR,
                CveSsvcAndMcpSurfaceAuditor.evaluateSsvcV2(
                        Exploitation.NONE, true, TechnicalImpact.TOTAL, MissionPrevalence.ESSENTIAL));
        assertEquals(
                SsvcDecision.TRACK,
                CveSsvcAndMcpSurfaceAuditor.evaluateSsvcV2(
                        Exploitation.NONE, false, TechnicalImpact.PARTIAL, MissionPrevalence.MINIMAL));
        assertEquals("Track", SsvcDecision.TRACK.label());
    }

    @Test
    void evaluatesPinHoldWaiverExpiry() {
        LocalDate asOf = LocalDate.of(2026, 12, 26);
        PinHoldWaiver active = new PinHoldWaiver(
                "#7423", "pkg:maven/org.example/lib@1.0.0", LocalDate.of(2027, 1, 15));
        PinHoldWaiver sameDay = new PinHoldWaiver(
                "#7423", "pkg:maven/org.example/lib@1.0.0", asOf);
        PinHoldWaiver expired = new PinHoldWaiver(
                "#7751", "pkg:maven/org.example/old@0.9.0", LocalDate.of(2026, 12, 25));
        assertEquals(WaiverStatus.WAIVER_ACTIVE, CveSsvcAndMcpSurfaceAuditor.evaluateWaiver(active, asOf));
        assertEquals(WaiverStatus.WAIVER_ACTIVE, CveSsvcAndMcpSurfaceAuditor.evaluateWaiver(sameDay, asOf));
        assertEquals(WaiverStatus.WAIVER_EXPIRED, CveSsvcAndMcpSurfaceAuditor.evaluateWaiver(expired, asOf));
        assertEquals(WaiverStatus.NO_WAIVER, CveSsvcAndMcpSurfaceAuditor.evaluateWaiver(null, asOf));
    }

    @Test
    void auditsMcpSurfaceManifestHashCollisionFreedomHintsAndSampling() {
        McpToolSpec t1 = new McpToolSpec("inspect_pom", "Read-only POM scan", "{}", true, false);
        McpToolSpec t2 = new McpToolSpec("get_status", "Server status", "{}", true, false);
        McpSurfaceAuditResult clean = CveSsvcAndMcpSurfaceAuditor.auditMcpSurface(List.of(t1, t2), false, null);
        McpSurfaceAuditResult reordered = CveSsvcAndMcpSurfaceAuditor.auditMcpSurface(
                List.of(t2, t1), false, clean.manifestHashUri());
        assertTrue(clean.compliant());
        assertTrue(reordered.compliant());
        assertEquals(clean.manifestHashUri(), reordered.manifestHashUri());
        assertTrue(clean.manifestHashUri().startsWith("manifest://tool-hash:"));

        // Delimiter injection must not collide across 1 vs 2 tool specs.
        McpSurfaceAuditResult spoofed = CveSsvcAndMcpSurfaceAuditor.auditMcpSurface(
                List.of(new McpToolSpec("a", "d1\ntrue\nfalse\n{}\n---\nb\nd2", "{}", true, false)), false, null);
        McpSurfaceAuditResult pair = CveSsvcAndMcpSurfaceAuditor.auditMcpSurface(
                List.of(
                        new McpToolSpec("a", "d1", "{}", true, false),
                        new McpToolSpec("b", "d2", "{}", true, false)),
                false,
                null);
        assertNotEquals(spoofed.manifestHashUri(), pair.manifestHashUri());

        McpToolSpec dupA = new McpToolSpec("t", "d", "{}", true, false);
        McpToolSpec dupB = new McpToolSpec("t", "d", "{}", false, true);
        assertEquals(
                CveSsvcAndMcpSurfaceAuditor.auditMcpSurface(List.of(dupA, dupB), false, null).manifestHashUri(),
                CveSsvcAndMcpSurfaceAuditor.auditMcpSurface(List.of(dupB, dupA), false, null).manifestHashUri());

        McpSurfaceAuditResult bad = CveSsvcAndMcpSurfaceAuditor.auditMcpSurface(
                Arrays.asList(
                        null,
                        new McpToolSpec(" ", "blank", "{}", true, true),
                        new McpToolSpec("risky", "No hints", "{}", null, null),
                        new McpToolSpec("risky", "Duplicate", "{}", true, false)),
                true,
                clean.manifestHashUri());
        assertFalse(bad.compliant());
        assertEquals(
                List.of(
                        "SAMPLING_CAPABILITY_FORBIDDEN",
                        "NULL_TOOL_SPEC",
                        "MISSING_TOOL_NAME",
                        "CONFLICTING_TOOL_HINTS:",
                        "DUPLICATE_TOOL_NAME:risky",
                        "MISSING_READ_ONLY_HINT:risky",
                        "MISSING_DESTRUCTIVE_HINT:risky",
                        "MANIFEST_HASH_DRIFT"),
                bad.findings());
    }
}
