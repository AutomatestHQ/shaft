package com.shaft.doctor;

import com.shaft.doctor.label.ConfirmedCauseLabelModels;
import com.shaft.doctor.model.CauseCategory;
import com.shaft.doctor.model.Confidence;
import com.shaft.doctor.model.Diagnosis;
import com.shaft.doctor.model.DoctorAdvisory;
import com.shaft.doctor.model.DoctorTriage;
import com.shaft.doctor.model.EvidenceBundle;
import com.shaft.doctor.model.EvidenceCategory;
import com.shaft.doctor.model.EvidenceItem;
import com.shaft.doctor.model.EvidenceProvenance;
import com.shaft.doctor.model.Finding;
import com.shaft.doctor.model.RankedCause;
import com.shaft.doctor.model.RedactionSummary;
import com.shaft.doctor.model.Remediation;
import com.shaft.doctor.repair.RepairProposal;
import com.shaft.doctor.retro.RetroRedactor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DoctorModelImmutabilityAndRedactionTest {

    @Test
    void doctorModelsDefensivelyCopyListsAndMaps(@TempDir Path tempDir) {
        List<Path> inputs = new ArrayList<>(List.of(tempDir.resolve("in")));
        List<Path> historical = new ArrayList<>(List.of(tempDir.resolve("hist")));
        List<Path> roots = new ArrayList<>(List.of(tempDir));
        DoctorAnalysisRequest request = new DoctorAnalysisRequest(
                inputs, historical, roots, tempDir.resolve("out"), false, false, 1, 1024, 4096, true);
        inputs.clear();
        historical.clear();
        assertEquals(1, request.inputPaths().size());
        assertEquals(1, request.historicalBundlePaths().size());
        assertThrows(UnsupportedOperationException.class, () -> request.allowedRoots().add(tempDir));

        DoctorAnalysisRequest nullHistorical = new DoctorAnalysisRequest(
                List.of(tempDir.resolve("in")), null, List.of(tempDir), tempDir.resolve("out"),
                false, false, 1, 1024, 4096, true);
        assertTrue(nullHistorical.historicalBundlePaths().isEmpty());

        List<String> mutableIds = new ArrayList<>(List.of("ev-1"));
        Finding finding = new Finding("f1", Finding.Kind.OBSERVATION, CauseCategory.TIMING_SYNCHRONIZATION,
                Finding.Severity.WARNING, "title", "detail", "rule-1", mutableIds);
        Finding nullFinding = new Finding("f2", Finding.Kind.OBSERVATION, CauseCategory.TIMING_SYNCHRONIZATION,
                Finding.Severity.WARNING, "title", "detail", "rule-1", null);
        mutableIds.clear();
        assertEquals(List.of("ev-1"), finding.evidenceIds());
        assertTrue(nullFinding.evidenceIds().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> finding.evidenceIds().add("ev-2"));

        Remediation remediation = new Remediation("r1", "t", "a", List.of("f1"), List.of("ev-1"));
        Remediation nullRemediation = new Remediation("r2", "t", "a", null, null);
        assertTrue(nullRemediation.findingIds().isEmpty());
        assertTrue(nullRemediation.evidenceIds().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> remediation.evidenceIds().add("ev-2"));

        RankedCause ranked = new RankedCause(CauseCategory.LOCATOR, 80, Confidence.HIGH, "because",
                List.of("ev-1"), "fix");
        RankedCause nullRanked = new RankedCause(CauseCategory.LOCATOR, 80, Confidence.HIGH, "because",
                null, "fix");
        assertTrue(nullRanked.evidenceIds().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> ranked.evidenceIds().add("ev-2"));

        Diagnosis diagnosis = new Diagnosis(Diagnosis.CURRENT_SCHEMA_VERSION, CauseCategory.LOCATOR,
                List.of(CauseCategory.TIMING_SYNCHRONIZATION), Confidence.HIGH, "sum", "rat",
                List.of(finding), List.of(remediation), List.of("gap"), List.of(ranked));
        Diagnosis nullDiagnosis = new Diagnosis(Diagnosis.CURRENT_SCHEMA_VERSION, CauseCategory.LOCATOR,
                null, Confidence.HIGH, "sum", "rat", null, null, null, null);
        assertTrue(nullDiagnosis.contributingCauses().isEmpty());
        assertTrue(nullDiagnosis.findings().isEmpty());
        assertTrue(nullDiagnosis.remediations().isEmpty());
        assertTrue(nullDiagnosis.missingEvidence().isEmpty());
        assertTrue(nullDiagnosis.rankedCauses().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> diagnosis.findings().add(finding));

        DoctorAdvisory.Observation obs = new DoctorAdvisory.Observation("stmt", List.of("ev-1"), true);
        DoctorAdvisory.Observation nullObs = new DoctorAdvisory.Observation("stmt", null, false);
        assertTrue(nullObs.evidenceIds().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> obs.evidenceIds().add("ev-2"));

        DoctorAdvisory.Hypothesis hyp = new DoctorAdvisory.Hypothesis(
                CauseCategory.LOCATOR, "stmt", Confidence.MEDIUM, List.of("ev-1"), true, false);
        DoctorAdvisory.Hypothesis nullHyp = new DoctorAdvisory.Hypothesis(
                CauseCategory.LOCATOR, "stmt", Confidence.MEDIUM, null, false, false);
        assertTrue(nullHyp.evidenceIds().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> hyp.evidenceIds().add("ev-2"));

        DoctorAdvisory.RecommendedAction act = new DoctorAdvisory.RecommendedAction("t", "a", List.of("ev-1"), true);
        DoctorAdvisory.RecommendedAction nullAct = new DoctorAdvisory.RecommendedAction("t", "a", null, false);
        assertTrue(nullAct.evidenceIds().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> act.evidenceIds().add("ev-2"));

        DoctorAdvisory.ProviderAnalysis pa = new DoctorAdvisory.ProviderAnalysis(
                DoctorAdvisory.ProviderAnalysis.CURRENT_SCHEMA_VERSION,
                List.of(obs), List.of(hyp), List.of("gap"), List.of(act), List.of("lim"));
        DoctorAdvisory.ProviderAnalysis nullPa = new DoctorAdvisory.ProviderAnalysis(
                DoctorAdvisory.ProviderAnalysis.CURRENT_SCHEMA_VERSION, null, null, null, null, null);
        assertTrue(nullPa.observations().isEmpty());
        assertTrue(nullPa.hypotheses().isEmpty());
        assertTrue(nullPa.missingEvidence().isEmpty());
        assertTrue(nullPa.recommendedActions().isEmpty());
        assertTrue(nullPa.limitations().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> pa.observations().add(obs));

        DoctorAdvisory.Metadata meta = new DoctorAdvisory.Metadata(
                null, "p", "m", "cfg", 10, null, "", false, List.of("w1"));
        DoctorAdvisory.Metadata nullMeta = new DoctorAdvisory.Metadata(
                null, "p", "m", "cfg", 10, null, "", false, null);
        assertTrue(nullMeta.warnings().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> meta.warnings().add("w2"));

        DoctorTriage triage = new DoctorTriage(null, "b1", 1, 1, 0, 0, "sig", "sum", List.of("ev-1"));
        DoctorTriage nullTriage = new DoctorTriage(null, "b1", 1, 1, 0, 0, "sig", "sum", null);
        assertTrue(nullTriage.evidenceIds().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> triage.evidenceIds().add("ev-2"));

        Map<String, String> mutableAttrs = new HashMap<>(Map.of("k", "v"));
        EvidenceItem item = new EvidenceItem("ev-1", EvidenceCategory.OTHER, "text/plain", "a.txt",
                "abc123", 10, "hi", false, false, mutableAttrs,
                new EvidenceProvenance("source", "a.txt", "hash"));
        mutableAttrs.clear();
        assertEquals("v", item.attributes().get("k"));
        assertThrows(UnsupportedOperationException.class, () -> item.attributes().put("x", "y"));

        RedactionSummary summary = new RedactionSummary(List.of("b", "a"), List.of("z", "y"), 0);
        assertEquals(List.of("a", "b"), summary.appliedRules());
        assertThrows(UnsupportedOperationException.class, () -> summary.appliedRules().add("c"));

        EvidenceBundle bundle = new EvidenceBundle(EvidenceBundle.CURRENT_SCHEMA_VERSION, "b1",
                List.of(item), summary, Map.of("env", "ci"));
        EvidenceBundle nullBundle = new EvidenceBundle(EvidenceBundle.CURRENT_SCHEMA_VERSION, "b2",
                null, null, null);
        assertTrue(nullBundle.evidence().isEmpty());
        assertTrue(nullBundle.metadata().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> bundle.metadata().put("k", "v"));

        ConfirmedCauseLabelModels.ConfirmResult confirm = new ConfirmedCauseLabelModels.ConfirmResult(
                null, "ok", "saved", "sig", CauseCategory.PRODUCT, "PRODUCT", false, "store", List.of("w1"));
        ConfirmedCauseLabelModels.ConfirmResult nullConfirm = new ConfirmedCauseLabelModels.ConfirmResult(
                null, "ok", "saved", "sig", CauseCategory.PRODUCT, "PRODUCT", false, "store", null);
        assertTrue(nullConfirm.warnings().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> confirm.warnings().add("w2"));

        RepairProposal proposal = new RepairProposal(
                RepairProposal.CURRENT_SCHEMA_VERSION, "p1", RepairProposal.Status.PROPOSED,
                "/repo", "sha", "branch", "/wt", "#1", "d.json", "b.json",
                List.of(), List.of(List.of("mvn", "test")), List.of(),
                "", "low", "reset", "tok", "m.json", null);
        RepairProposal nullProposal = new RepairProposal(
                RepairProposal.CURRENT_SCHEMA_VERSION, "p2", RepairProposal.Status.PROPOSED,
                "/repo", "sha", "branch", "/wt", "#1", "d.json", "b.json",
                null, null, null, "", "low", "reset", "tok", "m.json", null);
        assertTrue(nullProposal.validationPlan().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> proposal.validationPlan().add(List.of("x")));
    }

    @Test
    void retroRedactorMasksUrlCredentialsAndMachineHomePathsWithoutBacktracking() {
        String urlRedacted = RetroRedactor.redact("Call https://alice:s3cr3tPass@api.example.test/v1/orders");
        assertTrue(urlRedacted.contains("https://alice:[REDACTED]@api.example.test/v1/orders"), urlRedacted);
        assertFalse(urlRedacted.contains("s3cr3tPass"), urlRedacted);

        String linuxRedacted = RetroRedactor.redact("Failed in /home/alice/work/CheckoutTest.java:42");
        assertEquals("Failed in <user-home>", linuxRedacted);

        String macRedacted = RetroRedactor.redact("Failed in /Users/bob/repo/App.java");
        assertEquals("Failed in <user-home>", macRedacted);

        String winRedacted = RetroRedactor.redact("Failed in C:\\Users\\carol\\src\\Main.java");
        assertEquals("Failed in <user-home>", winRedacted);

        String bareHome = RetroRedactor.redact("Directory /home/ stays untouched");
        assertEquals("Directory /home/ stays untouched", bareHome);
    }
}
