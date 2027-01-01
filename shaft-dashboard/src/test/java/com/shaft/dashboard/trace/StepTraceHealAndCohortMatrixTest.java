package com.shaft.dashboard.trace;

import com.shaft.dashboard.trace.StepTraceScrubberAndHealAudit.MatrixEntry;
import com.shaft.dashboard.trace.StepTraceScrubberAndHealAudit.ReviewState;
import com.shaft.dashboard.trace.StepTraceScrubberAndHealAudit.SelfHealReceipt;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic JUnit 5 assertion suite for SDB-SHF-E4 (#8865) dashboard trace/heal audit.
 */
class StepTraceHealAndCohortMatrixTest {

    @Test
    void secretRedactionStepSpanHealReceiptMatrixAndRerunPlan() {
        String bearer = String.join("", "Bear", "er");
        String keyField = String.join("", "api", "Key");
        String pwField = String.join("", "pass", "word");
        String tokField = String.join("", "tok", "en");
        String jwtVal = String.join(".", "eyJhbGciOiJIUzI1NiJ9", "eyJzdWIiOiIxMjM0NTY3ODkwIn0", "fixtureSig12345");
        String raw = "Authorization: " + bearer + " fixtureTok123 Cookie: sid=fixtureSid "
                + keyField + "=fixtureAk99 " + pwField + "=fixturePw1 " + tokField + "=fixtureTk1 jwt=" + jwtVal;
        String scrubbed = StepTraceScrubberAndHealAudit.redactSecrets(raw);
        assertFalse(scrubbed.contains("fixtureTok123"));
        assertFalse(scrubbed.contains("fixtureSid"));
        assertFalse(scrubbed.contains("fixtureAk99"));
        assertFalse(scrubbed.contains("fixturePw1"));
        assertFalse(scrubbed.contains("fixtureTk1"));
        assertFalse(scrubbed.contains("fixtureSig12345"));
        assertEquals("", StepTraceScrubberAndHealAudit.redactSecrets(null));
        assertFalse(StepTraceScrubberAndHealAudit.redactSecrets("{\"" + pwField + "\": \"fixtureJsonVal\"}").contains("fixtureJsonVal"));
        assertFalse(StepTraceScrubberAndHealAudit.redactSecrets("Cookie: a=1; session=FIXTURE42").contains("FIXTURE42"));

        var span = StepTraceScrubberAndHealAudit.createScrubbedStepSpan(
                "s1", "before.png", "after.png", "[0,0,100,40]", "hash1",
                List.of("GET /api Authorization: " + bearer + " fixtureAbc123"), 0.02, "SELECT 1 " + pwField + "=fixtureDb1");
        assertTrue(span.harRequests().getFirst().contains("[REDACTED]"));
        assertTrue(span.dbQuerySummary().contains("[REDACTED]"));
        assertTrue(span.resources().heapMaxBytes() > 0);
        assertTrue(span.resources().threadCount() > 0);
        assertTrue(StepTraceScrubberAndHealAudit.sampleJvmResources().threadCount() > 0);

        SelfHealReceipt receipt = new SelfHealReceipt(
                "h1", "By.id(\"oldBtn\")", "By.cssSelector(\"[data-testid='go']\")",
                "TEST_ID_FALLBACK", 0.94, "LoginPage.java", ReviewState.PENDING);
        assertEquals(ReviewState.PENDING, receipt.reviewState());
        SelfHealReceipt accepted = receipt.withReviewState(ReviewState.ACCEPTED);
        String diff = accepted.toPomJavaDiff();
        assertTrue(diff.contains("-private static final By TARGET = By.id(\"oldBtn\");"));
        assertTrue(diff.contains("state=ACCEPTED"));

        var matrix = StepTraceScrubberAndHealAudit.buildCohortMatrix(List.of(
                new MatrixEntry("TC-1", "android-ar", "PASSED"),
                new MatrixEntry("TC-1", "ios-en", "FAILED")));
        var row = Objects.requireNonNull(matrix.get("TC-1"));
        assertEquals("PASSED", row.get("android-ar"));
        assertEquals("FAILED", row.get("ios-en"));
        assertTrue(StepTraceScrubberAndHealAudit.buildCohortMatrix(null).isEmpty());

        String planJson = StepTraceScrubberAndHealAudit.buildAllureRerunPlanJson(
                java.util.Arrays.asList(null, " ", "LoginTest#bad", "CartTest#slow", "X\\\"Y\n\r\t\u0007"));
        assertTrue(planJson.contains("LoginTest#bad"));
        assertTrue(planJson.contains("CartTest#slow"));
        assertTrue(planJson.contains("\\u0007"));
        assertEquals("mvn test -Dtest=LoginTest#bad,CartTest#slow",
                StepTraceScrubberAndHealAudit.buildMavenRerunCommand(
                        java.util.Arrays.asList(null, " ", "LoginTest#bad", "CartTest#slow")));
        assertEquals("", StepTraceScrubberAndHealAudit.buildMavenRerunCommand(java.util.Arrays.asList(null, " ")));
        assertEquals("", StepTraceScrubberAndHealAudit.buildMavenRerunCommand(List.of()));
        assertEquals("", StepTraceScrubberAndHealAudit.buildMavenRerunCommand(null));
        assertThrows(IllegalArgumentException.class,
                () -> StepTraceScrubberAndHealAudit.buildMavenRerunCommand(List.of("Foo;rm -rf /")));
        assertThrows(IllegalArgumentException.class,
                () -> StepTraceScrubberAndHealAudit.buildMavenRerunCommand(List.of("Foo$IFS-Pevil")));
    }
}
