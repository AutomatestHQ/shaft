package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class SegSecurityAndSpecDriftGateTest {
    @TempDir
    Path temp;

    @TempDir
    Path outside;

    @Test
    void rejectsNonLoopbackUnleasedTargetAndPlansAuthorizedHypotheses() {
        assertThrows(SecurityException.class, () ->
                SegSecurityAndSpecDriftGate.planEndpointHypotheses("https://prod.automatest.org", List.of("GET /api/users/{id}"), Set.of()));
        assertThrows(SecurityException.class, () ->
                SegSecurityAndSpecDriftGate.planEndpointHypotheses("ftp://127.0.0.1:21", List.of("GET /api/users"), Set.of()));
        assertThrows(SecurityException.class, () ->
                SegSecurityAndSpecDriftGate.planEndpointHypotheses("http://127.0.0.1:8080", List.of("GET https://evil.com/x"), Set.of()));
        assertThrows(SecurityException.class, () ->
                SegSecurityAndSpecDriftGate.planEndpointHypotheses("http://127.0.0.1:8080", List.of("GET //evil.com/x"), Set.of()));
        assertThrows(SecurityException.class, () ->
                SegSecurityAndSpecDriftGate.planEndpointHypotheses("http://127.0.0.1:8080", List.of("GET /api/../admin"), Set.of()));
        assertThrows(SecurityException.class, () ->
                SegSecurityAndSpecDriftGate.planEndpointHypotheses("http://127.0.0.1:8080", List.of("GET /x\r\nHost:evil"), Set.of()));

        var plan = SegSecurityAndSpecDriftGate.planEndpointHypotheses(
                "http://127.0.0.1:8080",
                List.of("GET /api/orders/{id}", "POST /api/auth/login", "GET /checkout", "GET /api/author/bio"),
                Set.of("staging.example.test"));
        assertTrue(plan.stream().anyMatch(h -> "BOLA_IDOR_CROSS_TENANT".equals(h.checkClass())));
        assertTrue(plan.stream().anyMatch(h -> "MASS_ASSIGNMENT_AND_AUTHZ".equals(h.checkClass())));
        assertTrue(plan.stream().anyMatch(h -> "JWT_CLAIM_AND_SESSION_FIXATION".equals(h.checkClass())));
        assertTrue(plan.stream().anyMatch(h -> "BrowserActions".equals(h.shaftSurface())));
        assertFalse(plan.stream().anyMatch(h -> "/api/author/bio".equals(h.route())));

        var leased = SegSecurityAndSpecDriftGate.planEndpointHypotheses(
                "https://staging.example.test", List.of("GET /api/items"), Set.of("staging.example.test"));
        assertTrue(leased.isEmpty());
    }

    @Test
    void filtersUnverifiedFindingsAndEnforcesDiffScopedSarifExitCode() throws Exception {
        var candidates = List.of(
                new SegSecurityAndSpecDriftGate.CandidateFinding("SEG-IDOR-1", SegSecurityAndSpecDriftGate.Severity.CRITICAL, "src/Auth.java", false, ""),
                new SegSecurityAndSpecDriftGate.CandidateFinding("SEG-IDOR-2", SegSecurityAndSpecDriftGate.Severity.HIGH, "src/Unchanged.java", true, "HTTP 200"),
                new SegSecurityAndSpecDriftGate.CandidateFinding("SEG-IDOR-3", SegSecurityAndSpecDriftGate.Severity.HIGH, "src/sub/.././Auth.java", true, "HTTP\n200\r\t\b\f\"B\"\u0007\uD800"),
                new SegSecurityAndSpecDriftGate.CandidateFinding("SEG-LOW-1", SegSecurityAndSpecDriftGate.Severity.LOW, "src\\Auth #1?.java", true, "info\\note"),
                new SegSecurityAndSpecDriftGate.CandidateFinding(" ", SegSecurityAndSpecDriftGate.Severity.CRITICAL, "src/Auth.java", true, "bad-rule"),
                new SegSecurityAndSpecDriftGate.CandidateFinding("SEG-TRAV", SegSecurityAndSpecDriftGate.Severity.CRITICAL, "../Auth.java", true, "bad-path")
        );
        var res = SegSecurityAndSpecDriftGate.evaluatePocFindings(
                candidates, Set.of("src/Auth.java", "src/Auth #1?.java"), SegSecurityAndSpecDriftGate.Severity.HIGH);
        assertEquals(2, res.exitCode());
        assertEquals(2, res.verifiedFindings().size());
        JsonNode sarif = new ObjectMapper().readTree(res.sarifJson());
        assertEquals("2.1.0", sarif.path("version").asText());
        assertEquals("src/Auth.java", sarif.path("runs").get(0).path("results").get(0)
                .path("locations").get(0).path("physicalLocation").path("artifactLocation").path("uri").asText());
        assertEquals("src/Auth%20%231%3F.java", sarif.path("runs").get(0).path("results").get(1)
                .path("locations").get(0).path("physicalLocation").path("artifactLocation").path("uri").asText());
        assertTrue(res.sarifJson().contains("\\u0007\\ud800"));
        assertTrue(res.sarifJson().contains("\"level\":\"warning\""));

        assertEquals(0, SegSecurityAndSpecDriftGate.evaluatePocFindings(
                candidates, Set.of(), SegSecurityAndSpecDriftGate.Severity.LOW).exitCode());
        assertTrue(SegSecurityAndSpecDriftGate.evaluatePocFindings(
                candidates, Set.of(" "), SegSecurityAndSpecDriftGate.Severity.LOW).verifiedFindings().isEmpty());
        assertEquals(0, SegSecurityAndSpecDriftGate.evaluatePocFindings(
                List.of(candidates.get(3)), Set.of("src/Auth #1?.java"), SegSecurityAndSpecDriftGate.Severity.HIGH).exitCode());
    }

    @Test
    void detectsMissingDeliberateAndUnexplainedSpecToTestDriftAndSkipsSymlinks() throws Exception {
        String atTest = "@" + "Test";
        String fqTest = "@" + "org.junit.jupiter.api.Test";
        String tf = "@" + "TestFactory";
        String q3 = "\"\"\"";
        String q4 = "\"\"\"\"";
        String longName = "a".repeat(180);
        Files.writeString(temp.resolve("AuthSpecTest.java"),
                "import org.junit.jupiter.api.Test;\nclass AuthSpecTest {\n"
                        + "    // " + atTest + " void commentedFakeTest() {}\n"
                        + "    String s = \"" + atTest + " void stringFakeTest() {}\";\n"
                        + "    String tb = " + q3 + "\nline\n" + q4 + ";\n"
                        + "    " + fqTest + " @DisplayName(\"" + longName + "\") void verifiesCrossTenantIdor() {}\n"
                        + "    " + tf + " Stream<List<DynamicNode>> factoryNestedTest() { return null; }\n"
                        + "    " + atTest + " void undocumentedExtraTest() {}\n"
                        + "    " + atTest + " void waivedExtraTest() {}\n"
                        + "}\n");
        Path outsideFile = Files.writeString(outside.resolve("SecretTest.java"), atTest + " void leakedSymlinkTest() {}");
        Path skipped = Files.createDirectories(temp.resolve("target"));
        Files.writeString(skipped.resolve("GeneratedTest.java"), atTest + " void skippedTargetTest() {}");
        try {
            Files.createSymbolicLink(temp.resolve("sym_dir"), outside);
            Files.createSymbolicLink(temp.resolve("SymFileTest.java"), outsideFile);
        } catch (UnsupportedOperationException | FileSystemException ignored) {
            // Symlinks optional on restricted filesystems
        }
        String spec = """
                - [TEST-OBL-1] `verifiesCrossTenantIdor`: Verified
                - [TEST-OBL-2] `verifiesLegacySoapAuth`: Waived
                - [TEST-OBL-3] `verifiesJwtAlgNoneRejected`: Missing
                - [TEST-OBL-4] `verifiesMethodKeyedWaiver`: Waived
                - [TEST-OBL-5] `factoryNestedTest`: Factory
                """;
        var waivers = Map.of(
                "TEST-OBL-2", "SOAP retired in v9",
                "verifiesMethodKeyedWaiver", "Method waiver",
                "waivedExtraTest", "Tracked externally");
        var drift = SegSecurityAndSpecDriftGate.auditSpecToTestDrift(spec, temp, waivers);
        assertTrue(drift.stream().anyMatch(d ->
                "verifiesLegacySoapAuth".equals(d.testMethod()) && "TEST-OBL-2".equals(d.obligationId())
                        && d.category() == SegSecurityAndSpecDriftGate.DriftCategory.DELIBERATE_TEST_CHANGE));
        assertTrue(drift.stream().anyMatch(d ->
                "verifiesMethodKeyedWaiver".equals(d.testMethod())
                        && d.category() == SegSecurityAndSpecDriftGate.DriftCategory.DELIBERATE_TEST_CHANGE));
        assertTrue(drift.stream().anyMatch(d ->
                "verifiesJwtAlgNoneRejected".equals(d.testMethod())
                        && d.category() == SegSecurityAndSpecDriftGate.DriftCategory.MISSING_TEST_IMPLEMENTATION));
        assertTrue(drift.stream().anyMatch(d ->
                "undocumentedExtraTest".equals(d.testMethod())
                        && d.category() == SegSecurityAndSpecDriftGate.DriftCategory.UNEXPLAINED_SPEC_DRIFT));
        assertFalse(drift.stream().anyMatch(d -> "factoryNestedTest".equals(d.testMethod())));
        assertFalse(drift.stream().anyMatch(d -> "waivedExtraTest".equals(d.testMethod())));
        assertFalse(drift.stream().anyMatch(d -> "commentedFakeTest".equals(d.testMethod())));
        assertFalse(drift.stream().anyMatch(d -> "stringFakeTest".equals(d.testMethod())));
        assertFalse(drift.stream().anyMatch(d -> "skippedTargetTest".equals(d.testMethod())));
        assertFalse(drift.stream().anyMatch(d -> "leakedSymlinkTest".equals(d.testMethod())));
    }

    @Test
    @SuppressWarnings("NullAway")
    void capsToolsetRecommendationsAtTwo() {
        var picks = SegSecurityAndSpecDriftGate.recommendShaftToolsets(
                Set.of("OpenAPI", "graphql", "playwright", "appium", "sql"));
        assertEquals(2, picks.size());
        assertEquals(List.of("api", "web"), picks);
        assertTrue(SegSecurityAndSpecDriftGate.recommendShaftToolsets(Set.of()).isEmpty());
        assertTrue(SegSecurityAndSpecDriftGate.recommendShaftToolsets(null).isEmpty());
    }
}
