/* SPDX-License-Identifier: Apache-2.0 */
package com.shaft.mcp;

import com.shaft.mcp.GroundedSpanExtractionAndEvidenceOracle.AlignmentStatus;
import com.shaft.mcp.GroundedSpanExtractionAndEvidenceOracle.AuditReport;
import com.shaft.mcp.GroundedSpanExtractionAndEvidenceOracle.CandidateExtraction;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class GroundedSpanExtractionAndEvidenceOracleTest {

    @Test
    void groundsRepeatedExactFuzzyArabicAndQuarantinesHallucinations() {
        String domLog = "Order #9041 failed with HTTP 503. تم رفض الطلب في بوابة الدفع ثم Order #9041 retried <script>.";
        AuditReport report = GroundedSpanExtractionAndEvidenceOracle.verifyAndGround(
                domLog,
                List.of(
                        new CandidateExtraction("order_id", "Order #9041", Map.of("attempt", "1")),
                        new CandidateExtraction("ar_reason", "رفض الطلب بوابه الدفع", Map.of()),
                        new CandidateExtraction("order_id", "Order #9041", Map.of("attempt", "2")),
                        new CandidateExtraction("blank_noise", "   \u200B ", Map.of()),
                        new CandidateExtraction("hallucination", "HTTP 200 OK", Map.of()),
                        new CandidateExtraction("hallucination", "HTTP 200 OK", Map.of())
                ),
                0.75,
                1.0 / 3.0);

        Assertions.assertFalse(report.allGrounded());
        Assertions.assertEquals(3, report.groundedClaims().size());
        Assertions.assertEquals(AlignmentStatus.MATCH_EXACT, report.groundedClaims().get(0).status());
        Assertions.assertEquals(AlignmentStatus.MATCH_FUZZY, report.groundedClaims().get(1).status());
        Assertions.assertEquals(AlignmentStatus.MATCH_EXACT, report.groundedClaims().get(2).status());
        Assertions.assertTrue(
                report.groundedClaims().get(0).charInterval().startPos()
                        < report.groundedClaims().get(2).charInterval().startPos());
        Assertions.assertEquals(1, report.quarantinedClaims().size());
        Assertions.assertFalse(report.allureHtmlSnippet().contains("<script>"));
        Assertions.assertTrue(report.allureHtmlSnippet().contains("&lt;script&gt;"));
    }

    @Test
    void handlesArabicTashkeelNfdBidiFormatCharsAndExactIntervals() {
        String domLog = "Order\u200F #77 at cafe\u0301: رَفْضُ الطَّـلَبِ";
        AuditReport report = GroundedSpanExtractionAndEvidenceOracle.verifyAndGround(
                domLog,
                List.of(
                        new CandidateExtraction("ord\"<x>", "Order #77", Map.of()),
                        new CandidateExtraction("venue", "café", Map.of()),
                        new CandidateExtraction("ar", "رفض الطلب", Map.of())
                ),
                0.75,
                1.0 / 3.0);

        Assertions.assertTrue(report.allGrounded());
        Assertions.assertEquals(3, report.groundedClaims().size());
        Assertions.assertEquals(AlignmentStatus.MATCH_EXACT, report.groundedClaims().get(0).status());
        Assertions.assertEquals(AlignmentStatus.MATCH_EXACT, report.groundedClaims().get(1).status());
        Assertions.assertEquals(AlignmentStatus.MATCH_EXACT, report.groundedClaims().get(2).status());
        Assertions.assertEquals("cafe\u0301", report.groundedClaims().get(1).matchedSourceSpan());
        Assertions.assertTrue(report.allureHtmlSnippet().contains("data-class=\"ord&quot;&lt;x&gt;\""));
        Assertions.assertEquals("طلب", GroundedSpanExtractionAndEvidenceOracle.foldTokenKey("الطَّـلَبِ".substring(2)));
        Assertions.assertEquals("order", GroundedSpanExtractionAndEvidenceOracle.foldTokenKey("Orders"));
    }

    @Test
    void preventsDoubleGroundingAndEnforcesDensityAndParameterBounds() {
        AuditReport dup = GroundedSpanExtractionAndEvidenceOracle.verifyAndGround(
                "Order #42",
                List.of(
                        new CandidateExtraction("order_id", "Order #42", Map.of()),
                        new CandidateExtraction("order_id", "Order #42", Map.of())
                ),
                0.75,
                1.0 / 3.0);
        Assertions.assertFalse(dup.allGrounded());
        Assertions.assertEquals(1, dup.groundedClaims().size());
        Assertions.assertEquals(1, dup.quarantinedClaims().size());

        AuditReport sparse = GroundedSpanExtractionAndEvidenceOracle.verifyAndGround(
                "alpha one two three four five six seven eight beta",
                List.of(new CandidateExtraction("pair", "alpha beta", Map.of())),
                0.75,
                0.5);
        Assertions.assertFalse(sparse.allGrounded());
        Assertions.assertEquals(0, sparse.groundedClaims().size());

        Assertions.assertThrows(IllegalArgumentException.class,
                () -> GroundedSpanExtractionAndEvidenceOracle.verifyAndGround("a b", List.of(), Double.NaN, 0.5));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> GroundedSpanExtractionAndEvidenceOracle.verifyAndGround("a b", List.of(), 0.0, 0.5));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> GroundedSpanExtractionAndEvidenceOracle.verifyAndGround("a b", List.of(), 0.75, -0.1));
    }
}
