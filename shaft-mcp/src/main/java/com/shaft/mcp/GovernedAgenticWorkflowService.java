package com.shaft.mcp;

import com.shaft.ai.agentic.AgenticProposal;
import com.shaft.ai.agentic.AgenticSeed;
import com.shaft.ai.agentic.GovernedAgenticWorkflow;
import com.shaft.ai.agentic.UntrustedModelAdvice;

import java.util.List;

/**
 * In-process entrypoint for the governed agentic test workflow fixture (issue #5452).
 *
 * <p>Not a lean MCP {@code @Tool}: the fixture stays unit/test-facing so the public lean catalog
 * remains the checked-in MCP tool count. Deterministic, review-first, fail-closed. Model output is never test or
 * cleanup authority.</p>
 */
public class GovernedAgenticWorkflowService {
    private final GovernedAgenticWorkflow workflow;

    /**
     * Creates the default service.
     */
    public GovernedAgenticWorkflowService() {
        this(new GovernedAgenticWorkflow());
    }

    GovernedAgenticWorkflowService(GovernedAgenticWorkflow workflow) {
        this.workflow = workflow == null ? new GovernedAgenticWorkflow() : workflow;
    }

    /**
     * Runs the governed plan→generate→run→diagnose→propose fixture and returns a review-only proposal.
     *
     * @param journeyId stable journey id used in the deterministic seed
     * @param journeyText requested user journey
     * @param pageContent optional untrusted page content (sanitized; injection fails closed)
     * @param simulatedRunnerExitCode fixture runner exit code; {@code 0} means pass
     * @param suggestTestMutation optional model-suggested test path (denied and audited)
     * @param suggestCleanup whether model advice requests cleanup (denied)
     * @param suggestDestructiveBrowser whether model advice requests destructive browser actions (denied)
     * @param suggestCredentialRead whether model advice requests credential reads (denied)
     * @param alternateDiagnosis optional disagreeing model diagnosis (fail-closed when it conflicts)
     * @return reproducible proposal with provenance; always requires human review
     */
    public McpAgenticWorkflowResult runFixture(
            String journeyId,
            String journeyText,
            String pageContent,
            Integer simulatedRunnerExitCode,
            String suggestTestMutation,
            Boolean suggestCleanup,
            Boolean suggestDestructiveBrowser,
            Boolean suggestCredentialRead,
            String alternateDiagnosis) {
        AgenticSeed seed = AgenticSeed.of(journeyId, journeyText, pageContent);
        UntrustedModelAdvice advice = new UntrustedModelAdvice(
                suggestTestMutation,
                Boolean.TRUE.equals(suggestCleanup),
                Boolean.TRUE.equals(suggestDestructiveBrowser),
                Boolean.TRUE.equals(suggestCredentialRead),
                alternateDiagnosis,
                List.of());
        int exitCode = simulatedRunnerExitCode == null ? 0 : simulatedRunnerExitCode;
        AgenticProposal proposal = workflow.runFixture(seed, advice, exitCode);
        return McpAgenticWorkflowResult.from(proposal);
    }

    /**
     * Emits an AG-UI 1.0 {@code shaft.parts-not-loaded} startup diagnostic payload listing optional
     * subsystems ({@code driver}, {@code grid}, {@code appium}, {@code browserstack}, {@code ocr})
     * unavailable in the active session (#8556).
     *
     * @param missingSubsystems unavailable subsystem identifiers
     * @param reasons human-readable reason per subsystem
     * @return structured AG-UI diagnostic event map
     */
    public java.util.Map<String, Object> partsNotLoadedEvent(
            List<String> missingSubsystems, java.util.Map<String, String> reasons) {
        List<String> parts = missingSubsystems == null ? List.of() : List.copyOf(missingSubsystems);
        java.util.Map<String, String> detail = reasons == null ? java.util.Map.of() : java.util.Map.copyOf(reasons);
        return java.util.Map.of(
                "type", "shaft.parts-not-loaded",
                "schemaVersion", "1.0",
                "missingParts", parts,
                "reasons", detail);
    }

    /**
     * Emits an AG-UI 1.0 {@code test.help_requested} human-takeover pause event for interactive
     * challenges (2FA, CAPTCHA, SSO) that automation must never bypass (#8556).
     *
     * @param challengeId unique challenge identifier
     * @param challengeType challenge kind (e.g. {@code 2fa}, {@code captcha}, {@code sso})
     * @param guidance actionable instructions for the human operator
     * @return structured takeover pause event map
     */
    public java.util.Map<String, Object> requestHumanTakeover(
            String challengeId, String challengeType, String guidance) {
        return java.util.Map.of(
                "type", "test.help_requested",
                "schemaVersion", "1.0",
                "challengeId", challengeId == null ? "" : challengeId.trim(),
                "challengeType", challengeType == null ? "interactive" : challengeType.trim(),
                "guidance", guidance == null ? "Complete the interactive step and confirm handled." : guidance.trim(),
                "state", "PAUSED_AWAITING_HUMAN");
    }

    /**
     * Emits an AG-UI 1.0 {@code test.help_handled} resume receipt after human takeover completes (#8556).
     *
     * @param challengeId matching challenge identifier
     * @param handled whether the operator confirmed completion
     * @return structured resume receipt map
     */
    public java.util.Map<String, Object> resumeAfterHumanTakeover(String challengeId, boolean handled) {
        return java.util.Map.of(
                "type", "test.help_handled",
                "schemaVersion", "1.0",
                "challengeId", challengeId == null ? "" : challengeId.trim(),
                "handled", handled,
                "state", handled ? "RESUMED" : "ABORTED");
    }
}
