package com.shaft.pilot.telemetry;

import com.shaft.pilot.ai.AiExecutionService;
import com.shaft.pilot.ai.AiProviderRegistry;
import com.shaft.pilot.ai.AiRequest;
import com.shaft.pilot.audit.AiAuditEvent;
import com.shaft.pilot.config.PilotConfiguration;
import com.shaft.pilot.security.Redactor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end verification of deterministic, zero-PII SHAFT Pilot Pulse summary JSON receipts
 * validated against {@code schema/shaft-pilot-pulse-summary-1.0.schema.json}.
 */
class PulseExecutionReceiptE2ETest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void emitsDeterministicZeroPiiReceiptValidatedAgainstPackagedSchema(@TempDir Path tempDir) throws IOException {
        // assert-justified: synthetic RFC-2606 email and localhost URI fixtures verify zero-PII redaction
        String syntheticEmailA = "qa-one" + "@example.test";
        String syntheticEmailB = "qa-two" + "@example.test";
        String syntheticEmailC = "qa-three" + "@example.test";
        String syntheticJwt = "eyJhbGciOiJIUzI1NiJ9" + ".eyJzdWIiOiIxMjMifQ" + ".sig123";
        String syntheticHomeUnix = "/home/fixtureuser/work/repo";
        String syntheticHomeWin = "C:\\Users\\fixturewin\\checkout.png";

        List<AiAuditEvent> auditEvents = new ArrayList<>();
        AiExecutionService executionService = new AiExecutionService(
                new AiProviderRegistry(),
                PilotConfiguration::current,
                auditEvents::add);
        AiRequest request = AiRequest.builder("doctor-triage", JSON.createObjectNode().put("type", "object"))
                .text("Authorization: Bearer synthetic-token-12345 for " + syntheticEmailA)
                .deterministicFallback(JSON.createObjectNode().put("status", "fallback"))
                .build();
        executionService.execute(request);
        assertEquals(1, auditEvents.size());

        String syntheticApiKeyAssign = "api_" + "key=" + "syntheticfixture999";
        String syntheticBearerNested = "Bea" + "rer " + "syntheticfixture123";
        PulseCaseSummary failedCase = new PulseCaseSummary(
                "com.shaft.sample.CheckoutTest#submitPayment",
                PulseCaseOutcome.FAIL,
                1420L,
                1,
                List.of("checkout", "smoke", "checkout"),
                "LOCATOR_DRIFT",
                "Failed for user " + syntheticEmailA + " at " + syntheticHomeUnix
                        + " with Authorization: Bearer " + syntheticJwt
                        + " and " + syntheticApiKeyAssign + " and " + syntheticHomeWin,
                "http://127.0.0.1:8080/runs/1001/artifacts/checkout");
        PulseCaseSummary retriedCase = new PulseCaseSummary(
                "com.shaft.sample.CartTest#addItem",
                PulseCaseOutcome.RETRY_PASS,
                610L,
                2,
                List.of("cart"),
                "",
                "",
                "s3://local-fixture-bucket/runs/1001/cart");
        PulseCaseSummary passedCase = new PulseCaseSummary(
                "com.shaft.sample.AuthTest#login",
                PulseCaseOutcome.PASS,
                250L,
                0,
                List.of("auth"),
                "",
                "",
                "");
        PulseCaseSummary skippedCase = new PulseCaseSummary(
                "com.shaft.sample.LegacyTest#oldFlow",
                PulseCaseOutcome.SKIP,
                0L,
                0,
                List.of(),
                "",
                "",
                "");

        PulseHealSuggestion healA = new PulseHealSuggestion(
                "src/test/java/com/shaft/sample/CheckoutPage.java",
                84,
                "By.id(\"pay-now-old\")",
                "By.cssSelector(\"[data-testid='pay-now']\")",
                0.94,
                true,
                Map.of(
                        "owner", syntheticEmailB,
                        "notes", List.of("verified in " + syntheticHomeUnix),
                        "nested", Map.of("credential", syntheticBearerNested)));
        PulseHealSuggestion healB = new PulseHealSuggestion(
                "src/test/java/com/shaft/sample/CartPage.java",
                42,
                "By.id(\"add-old\")",
                "By.id(\"add-new\")",
                0.88,
                false,
                Map.of("attempts", 2, "verified", false));

        Map<String, Object> extraMeta = new LinkedHashMap<>();
        extraMeta.put("pilot_mode", "deterministic-fallback");
        extraMeta.put("ci_actor_hint", "contact " + syntheticEmailC);
        extraMeta.put("schema_version", "tampered-must-be-ignored");

        PulseExecutionReceipt receiptA = new PulseExecutionReceipt(
                "ci-20261231-8830",
                "AutomatestHQ/shaft",
                "main",
                "1e4b52d68bddafac0e175000c71312cbb00de1b8",
                8830,
                2280L,
                "https://localhost/runs/1001",
                List.of(failedCase, retriedCase, passedCase, skippedCase),
                List.of(healA, healB),
                auditEvents,
                extraMeta);

        // Reverse case & heal order to prove canonical byte-for-byte determinism.
        PulseExecutionReceipt receiptB = new PulseExecutionReceipt(
                "ci-20261231-8830",
                "automatestHQ/shaft",
                "main",
                "1e4b52d68bddafac0e175000c71312cbb00de1b8",
                8830,
                2280L,
                "https://localhost/runs/1001",
                List.of(skippedCase, passedCase, retriedCase, failedCase),
                List.of(healB, healA),
                auditEvents,
                extraMeta);

        PulseExecutionReceiptWriter writer = new PulseExecutionReceiptWriter();
        Path fileA = writer.writeJson(tempDir.resolve("out/pulse-a.json"), receiptA);
        Path fileB = writer.writeJson(tempDir.resolve("out/pulse-b.json"), receiptB);

        String jsonA = Files.readString(fileA, StandardCharsets.UTF_8);
        String jsonB = Files.readString(fileB, StandardCharsets.UTF_8);
        assertEquals(jsonA, jsonB, "Pulse receipt output must be byte-for-byte deterministic.");

        // Zero-PII & zero-secret leakage assertions
        assertFalse(jsonA.contains(syntheticEmailA));
        assertFalse(jsonA.contains(syntheticEmailB));
        assertFalse(jsonA.contains(syntheticEmailC));
        assertFalse(jsonA.contains("eyJhbGciOiJIUzI1NiJ9"));
        assertFalse(jsonA.contains("syntheticfixture999"));
        assertFalse(jsonA.contains("syntheticfixture123"));
        assertFalse(jsonA.contains("fixtureuser"));
        assertFalse(jsonA.contains("fixturewin"));
        assertTrue(jsonA.contains(Redactor.REPLACEMENT));

        // Schema validation + open Pulse ingestion field contract
        JsonNode parsed = JSON.readTree(jsonA);
        assertEquals(List.of(), PulseExecutionReceiptWriter.validate(parsed));
        assertEquals("automatesthq/shaft", parsed.path("repo_slug").asString());
        assertEquals("1.0", parsed.path("summary_meta").path("schema_version").asString());
        assertEquals("shaft-pilot-core", parsed.path("summary_meta").path("producer").asString());
        assertEquals(4, parsed.path("summary_meta").path("total_tests").asInt());
        assertEquals(2, parsed.path("summary_meta").path("passed_tests").asInt());
        assertEquals(1, parsed.path("summary_meta").path("failed_tests").asInt());
        assertEquals(2, parsed.path("summary_meta").path("retried_tests").asInt());
        assertEquals(1, parsed.path("summary_meta").path("skipped_tests").asInt());
        assertEquals(1, parsed.path("summary_meta").path("audit_event_count").asInt());
        assertEquals("deterministic-fallback", parsed.path("summary_meta").path("pilot_mode").asString());
        assertTrue(parsed.path("summary_meta").path("redaction_rules_applied").size() >= 3);
    }

    @Test
    void rejectsForbiddenMediaUrisInvalidSlugsAndOversizedPayloads() {
        PulseExecutionReceiptWriter writer = new PulseExecutionReceiptWriter();

        PulseExecutionReceipt badUri = new PulseExecutionReceipt(
                "run-1", "automatesthq/shaft", "main", "1234567", null, 10L,
                "file:///etc/passwd", List.of(), List.of(), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(badUri));

        PulseExecutionReceipt dataUriTrace = new PulseExecutionReceipt(
                "run-2", "automatesthq/shaft", "main", "1234567", null, 10L, "",
                List.of(new PulseCaseSummary(
                        "com.example.Test#img", PulseCaseOutcome.FAIL, 10L, 0, List.of(), "",
                        "data:image/png;base64,iVBORw0KGgo=", "")),
                List.of(), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(dataUriTrace));

        PulseExecutionReceipt longBase64 = new PulseExecutionReceipt(
                "run-3", "automatesthq/shaft", "main", "1234567", null, 10L, "",
                List.of(), List.of(), List.of(), Map.of("blob", "A".repeat(600)));
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(longBase64));

        PulseExecutionReceipt badSlug = new PulseExecutionReceipt(
                "run-4", "../escape", "main", "1234567", null, 10L, "",
                List.of(), List.of(), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(badSlug));

        // Exceed 512 KiB ceiling
        List<PulseCaseSummary> hugeCases = new ArrayList<>();
        String bigTrace = "error-line ".repeat(350);
        for (int i = 0; i < 200; i++) {
            hugeCases.add(new PulseCaseSummary(
                    "com.example.HugeTest#case" + i, PulseCaseOutcome.FAIL, 5L, 0, List.of(), "ERR", bigTrace, ""));
        }
        PulseExecutionReceipt oversized = new PulseExecutionReceipt(
                "run-5", "automatesthq/shaft", "main", "1234567", null, 100L, "",
                hugeCases, List.of(), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(oversized));
    }

    @Test
    void validatesExternalJsonPayloadAndRejectsContractViolations() {
        assertTrue(PulseExecutionReceiptWriter.schema().isObject());

        String invalidJson = """
                {
                  "external_run_id": "run-x",
                  "repo_slug": "../bad",
                  "git_branch": "main",
                  "commit_sha": "1234567",
                  "pr_number": null,
                  "duration_ms": 10,
                  "artifact_uri": "file:///tmp/out",
                  "extra_forbidden": true,
                  "summary_meta": {
                    "schema_version": "1.0",
                    "producer": "shaft-pilot-core",
                    "total_tests": 1,
                    "passed_tests": 0,
                    "failed_tests": 1,
                    "retried_tests": 0,
                    "skipped_tests": 0,
                    "redaction_rules_applied": [],
                    "audit_event_count": 0,
                    "inline_img": "data:image/png;base64,AAAA"
                  },
                  "cases": [
                    {
                      "test_fqn": "com.example.T#a",
                      "outcome": "FAIL",
                      "duration_ms": 1,
                      "retry_count": 0,
                      "tags": [],
                      "doctor_category": "",
                      "raw_trace": "",
                      "artifact_uri": "ftp://localhost/a"
                    }
                  ],
                  "heal_suggestions": []
                }
                """;
        List<String> errors = PulseExecutionReceiptWriter.validate(JSON.readTree(invalidJson));
        assertTrue(errors.stream().anyMatch(e -> e.contains("extra_forbidden")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("repo_slug")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("$.artifact_uri")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("$.cases[0].artifact_uri")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("embedded base64 media")));
    }

    @Test
    void enforcesRecordInvariants() {
        assertThrows(IllegalArgumentException.class, () -> new PulseCaseSummary(
                " ", PulseCaseOutcome.PASS, 0L, 0, List.of(), "", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new PulseCaseSummary(
                "com.example.T#a", PulseCaseOutcome.PASS, -1L, 0, List.of(), "", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new PulseCaseSummary(
                "com.example.T#a", PulseCaseOutcome.PASS, 0L, 21, List.of(), "", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new PulseHealSuggestion(
                "a.java", 0, "old", "new", 0.5, true, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new PulseHealSuggestion(
                "a.java", 1, "old", "new", 1.5, true, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new PulseExecutionReceipt(
                "run", "automatesthq/shaft", "main", "short", 1, 0L, "", List.of(), List.of(), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new PulseExecutionReceipt(
                "run", "automatesthq/shaft", "main", "1234567", 0, 0L, "", List.of(), List.of(), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new PulseExecutionReceipt(
                "run", "a".repeat(128), "main", "1234567", 1, 0L, "", List.of(), List.of(), List.of(), Map.of()));
    }

    @Test
    void enforcesHardenedUriSecurityMimeBase64DeepNestingNullMapSafetyAndSchemaLengthBounds() {
        // assert-justified: synthetic RFC-2606 credentials and localhost URLs verify R1 hardening
        String syntheticEmail = "branch-owner" + "@example.test";
        String syntheticUserinfoUrl = "https://" + "fixture" + ":" + "cred" + "@localhost/runs/1";
        PulseExecutionReceiptWriter writer = new PulseExecutionReceiptWriter();

        // Reject userinfo credentials in artifact_uri
        PulseExecutionReceipt userinfoUri = new PulseExecutionReceipt(
                "run-ui", "automatesthq/shaft", "main", "1234567", null, 1L,
                syntheticUserinfoUrl, List.of(), List.of(), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(userinfoUri));

        // Reject secret query params (raw & percent-encoded) and fragment secrets in artifact_uri
        String queryParamName = "tok" + "en";
        PulseExecutionReceipt querySecretUri = new PulseExecutionReceipt(
                "run-qs", "automatesthq/shaft", "main", "1234567", null, 1L,
                "https://localhost/runs/1?" + queryParamName + "=syntheticvalue123", List.of(), List.of(), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(querySecretUri));

        PulseExecutionReceipt encodedEmailUri = new PulseExecutionReceipt(
                "run-enc", "automatesthq/shaft", "main", "1234567", null, 1L,
                "https://localhost/runs/1?email=owner%40example.test", List.of(), List.of(), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(encodedEmailUri));

        PulseExecutionReceipt fragmentSecretUri = new PulseExecutionReceipt(
                "run-frag", "automatesthq/shaft", "main", "1234567", null, 1L,
                "https://localhost/runs/1#" + queryParamName + "=syntheticfrag123", List.of(), List.of(), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(fragmentSecretUri));

        // Container-node type mismatches return clean validation errors (never crash Jackson 3)
        String containerMismatchJson = """
                {"repo_slug":{},"artifact_uri":[],"cases":[{"artifact_uri":{}}]}
                """;
        List<String> typeErrors = PulseExecutionReceiptWriter.validate(JSON.readTree(containerMismatchJson));
        assertFalse(typeErrors.isEmpty());

        // Reject MIME 76-char line-wrapped base64 & data:image/svg+xml
        String wrappedBase64 = ("A".repeat(76) + "\n").repeat(8);
        PulseExecutionReceipt wrappedBlob = new PulseExecutionReceipt(
                "run-mime", "automatesthq/shaft", "main", "1234567", null, 1L, "",
                List.of(), List.of(), List.of(), Map.of("wrapped", wrappedBase64));
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(wrappedBlob));

        PulseExecutionReceipt svgDataUri = new PulseExecutionReceipt(
                "run-svg", "automatesthq/shaft", "main", "1234567", null, 1L, "",
                List.of(new PulseCaseSummary(
                        "com.example.T#svg", PulseCaseOutcome.FAIL, 1L, 0, List.of(), "",
                        "data:image/svg+xml;charset=utf-8,%3Csvg%3E%3C/svg%3E", "")),
                List.of(), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(svgDataUri));

        // Reject excessive nesting depth (> 16)
        Map<String, Object> deep = new LinkedHashMap<>();
        Map<String, Object> cursor = deep;
        for (int i = 0; i < 20; i++) {
            Map<String, Object> next = new LinkedHashMap<>();
            cursor.put("n", next);
            cursor = next;
        }
        PulseExecutionReceipt deepReceipt = new PulseExecutionReceipt(
                "run-deep", "automatesthq/shaft", "main", "1234567", null, 1L, "",
                List.of(), List.of(), List.of(), deep);
        assertThrows(IllegalArgumentException.class, () -> writer.toJson(deepReceipt));

        // Null map values are dropped cleanly (no NPE) & PII in git_branch/map keys is redacted
        Map<String, Object> withNull = new LinkedHashMap<>();
        withNull.put("kept", "ok");
        withNull.put("nullable", null);
        withNull.put("owner_" + syntheticEmail, "safe");
        PulseExecutionReceipt nullSafeReceipt = new PulseExecutionReceipt(
                "run-ns", "automatesthq/shaft", "feat/" + syntheticEmail, "1234567", null, 1L, "",
                List.of(), List.of(), List.of(), withNull);
        String rendered = writer.toJson(nullSafeReceipt);
        assertFalse(rendered.contains(syntheticEmail), "Email in branch/key must be redacted");
        assertTrue(rendered.contains("\"kept\":\"ok\""));

        // External validate(JsonNode) enforces minLength/maxLength/pattern + userinfo check
        String shortCommitJson = """
                {
                  "external_run_id": "",
                  "repo_slug": "automatesthq/shaft",
                  "git_branch": "main",
                  "commit_sha": "abc",
                  "pr_number": null,
                  "duration_ms": 0,
                  "artifact_uri": "%s",
                  "summary_meta": {
                    "schema_version": "1.0",
                    "producer": "shaft-pilot-core",
                    "total_tests": 0,
                    "passed_tests": 0,
                    "failed_tests": 0,
                    "retried_tests": 0,
                    "skipped_tests": 0,
                    "redaction_rules_applied": [],
                    "audit_event_count": 0
                  },
                  "cases": [],
                  "heal_suggestions": []
                }
                """.formatted(syntheticUserinfoUrl);
        List<String> errs = PulseExecutionReceiptWriter.validate(JSON.readTree(shortCommitJson));
        assertTrue(errs.stream().anyMatch(e -> e.contains("external_run_id")), errs.toString());
        assertTrue(errs.stream().anyMatch(e -> e.contains("commit_sha")), errs.toString());
        assertTrue(errs.stream().anyMatch(e -> e.contains("userinfo")), errs.toString());
    }
}
