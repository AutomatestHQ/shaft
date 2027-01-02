package com.shaft.mcp.visual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.visual.LongHorizonVisualContinuityAuditor.AuditInput;
import com.shaft.mcp.visual.LongHorizonVisualContinuityAuditor.AuditResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit tests for {@link LongHorizonVisualContinuityAuditor}. */
class LongHorizonVisualContinuityAuditorTest {

    @Test
    void passesWhenAllAxesMeetThresholdAndHaloWithinTolerance() {
        AuditResult result = LongHorizonVisualContinuityAuditor.audit(
                new AuditInput(0.95, 0.94, 0.92, 0.91, 2, 4, 0.85));
        assertTrue(result.passed());
        assertTrue(result.findings().isEmpty());
    }

    @Test
    void passesOnExactThresholdAndToleranceBoundaries() {
        AuditResult result = LongHorizonVisualContinuityAuditor.audit(
                new AuditInput(0.85, 0.85, 0.85, 0.85, 4, 4, 0.85));
        assertTrue(result.passed());
        assertEquals(List.of(), result.findings());
    }

    @Test
    void flagsEachIndividualAxisAndHaloFinding() {
        AuditResult state = LongHorizonVisualContinuityAuditor.audit(
                new AuditInput(0.70, 0.90, 0.90, 0.90, 1, 4, 0.85));
        assertFalse(state.passed());
        assertEquals(List.of("PERSISTENT_STATE_BELOW_THRESHOLD"), state.findings());

        AuditResult entity = LongHorizonVisualContinuityAuditor.audit(
                new AuditInput(0.90, 0.70, 0.90, 0.90, 1, 4, 0.85));
        assertFalse(entity.passed());
        assertEquals(List.of("ENTITY_IDENTITY_BELOW_THRESHOLD"), entity.findings());

        AuditResult post = LongHorizonVisualContinuityAuditor.audit(
                new AuditInput(0.95, 0.94, 0.92, 0.60, 2, 4, 0.85));
        assertFalse(post.passed());
        assertEquals(List.of("POST_HORIZON_IDENTITY_COLLAPSE"), post.findings());

        AuditResult revisitAndHalo = LongHorizonVisualContinuityAuditor.audit(
                new AuditInput(0.90, 0.90, 0.72, 0.90, 6, 4, 0.85));
        assertFalse(revisitAndHalo.passed());
        assertEquals(
                List.of("LOCATION_REVISIT_BELOW_THRESHOLD", "HALO_DRIFT_EXCEEDS_TOLERANCE"),
                revisitAndHalo.findings());
    }

    @Test
    void failsClosedOnNaNAndNonFiniteScoresOrThreshold() {
        AuditResult nanScores = LongHorizonVisualContinuityAuditor.audit(
                new AuditInput(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.90, 0, 4, 0.85));
        assertFalse(nanScores.passed());
        assertEquals(
                List.of(
                        "PERSISTENT_STATE_BELOW_THRESHOLD",
                        "ENTITY_IDENTITY_BELOW_THRESHOLD",
                        "LOCATION_REVISIT_BELOW_THRESHOLD"),
                nanScores.findings());

        AuditResult nanThreshold = LongHorizonVisualContinuityAuditor.audit(
                new AuditInput(0.95, 0.95, 0.95, 0.95, 0, 4, Double.NaN));
        assertFalse(nanThreshold.passed());
        assertEquals(4, nanThreshold.findings().size());

        AuditResult infThreshold = LongHorizonVisualContinuityAuditor.audit(
                new AuditInput(0.95, 0.95, 0.95, 0.95, 0, 4, Double.POSITIVE_INFINITY));
        assertFalse(infThreshold.passed());
        assertEquals(4, infThreshold.findings().size());
    }

    @Test
    @SuppressWarnings("NullAway")
    void rejectsNullInputAndCopiesFindingsDefensively() {
        assertThrows(IllegalArgumentException.class, () -> LongHorizonVisualContinuityAuditor.audit(null));
        assertThrows(NullPointerException.class, () -> new AuditResult(true, null));

        List<String> mutable = new ArrayList<>();
        mutable.add("HALO_DRIFT_EXCEEDS_TOLERANCE");
        AuditResult result = new AuditResult(false, mutable);
        mutable.clear();
        assertEquals(List.of("HALO_DRIFT_EXCEEDS_TOLERANCE"), result.findings());
        assertThrows(UnsupportedOperationException.class, () -> result.findings().add("EXTRA"));
    }
}
