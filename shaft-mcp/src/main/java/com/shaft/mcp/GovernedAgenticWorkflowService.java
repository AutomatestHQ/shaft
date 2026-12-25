package com.shaft.mcp;

import com.shaft.ai.agentic.AgenticProposal;
import com.shaft.ai.agentic.AgenticSeed;
import com.shaft.ai.agentic.GovernedAgenticWorkflow;
import com.shaft.ai.agentic.UntrustedModelAdvice;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * In-process entrypoint for the governed agentic test workflow fixture (issue #5452).
 *
 * <p>Not a lean MCP {@code @Tool}: the fixture stays unit/test-facing so the public lean catalog
 * remains the checked-in MCP tool count. Deterministic, review-first, fail-closed. Model output is never test or
 * cleanup authority.</p>
 */
public class GovernedAgenticWorkflowService {
    private static final int MAX_PENDING_TAKEOVERS = 256;
    private static final SecureRandom RNG = new SecureRandom();
    private final GovernedAgenticWorkflow workflow;
    private final Map<String, String> pendingTakeovers = new LinkedHashMap<>();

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
    public Map<String, Object> partsNotLoadedEvent(
            List<String> missingSubsystems, Map<String, String> reasons) {
        List<String> parts = missingSubsystems == null ? List.of() : List.copyOf(missingSubsystems);
        Map<String, String> detail = reasons == null ? Map.of() : Map.copyOf(reasons);
        return Map.of(
                "type", "shaft.parts-not-loaded",
                "schemaVersion", "1.0",
                "missingParts", parts,
                "reasons", detail);
    }

    /**
     * Registers a bounded server-side human-takeover pause challenge and emits an AG-UI 1.0
     * {@code test.help_requested} event with an operator confirmation secret (#8556).
     *
     * @param challengeId unique non-blank challenge identifier
     * @param challengeType challenge kind (e.g. {@code 2fa}, {@code captcha}, {@code sso})
     * @param guidance actionable instructions for the human operator
     * @return structured takeover pause event map including {@code confirmationToken}
     */
    public Map<String, Object> requestHumanTakeover(
            String challengeId, String challengeType, String guidance) {
        String id = requireChallengeId(challengeId);
        String confirmation = mintConfirmationCode();
        synchronized (pendingTakeovers) {
            if (pendingTakeovers.containsKey(id)) {
                throw new IllegalStateException("Duplicate pending human-takeover challenge: " + id);
            }
            if (pendingTakeovers.size() >= MAX_PENDING_TAKEOVERS) {
                throw new IllegalStateException("Pending human-takeover challenge limit exceeded.");
            }
            pendingTakeovers.put(id, confirmation);
        }
        return Map.of(
                "type", "test.help_requested",
                "schemaVersion", "1.0",
                "challengeId", id,
                "challengeType", challengeType == null || challengeType.isBlank() ? "interactive" : challengeType.trim(),
                "guidance", guidance == null || guidance.isBlank()
                        ? "Complete the interactive step and confirm handled." : guidance.trim(),
                "confirmationToken", confirmation,
                "state", "PAUSED_AWAITING_HUMAN");
    }

    /**
     * Verifies and atomically consumes a pending human-takeover challenge using the minted operator
     * confirmation code, emitting an AG-UI 1.0 {@code test.help_handled} resume receipt (#8556).
     *
     * @param challengeId matching non-blank pending challenge identifier
     * @param confirmationToken operator confirmation code issued by {@link #requestHumanTakeover}
     * @param handled whether the operator confirmed completion
     * @return structured resume receipt map
     */
    public Map<String, Object> resumeAfterHumanTakeover(
            String challengeId, String confirmationToken, boolean handled) {
        String id = requireChallengeId(challengeId);
        if (confirmationToken == null || confirmationToken.isBlank()) {
            throw new IllegalStateException("Operator confirmationToken is required to resume takeover: " + id);
        }
        synchronized (pendingTakeovers) {
            String expected = pendingTakeovers.get(id);
            if (expected == null) {
                throw new IllegalStateException("Unknown or unpaused human-takeover challenge: " + id);
            }
            if (!MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    confirmationToken.trim().getBytes(StandardCharsets.UTF_8))) {
                throw new IllegalStateException("Invalid operator confirmationToken for takeover: " + id);
            }
            pendingTakeovers.remove(id);
        }
        return Map.of(
                "type", "test.help_handled",
                "schemaVersion", "1.0",
                "challengeId", id,
                "handled", handled,
                "state", handled ? "RESUMED" : "ABORTED");
    }

    private static String requireChallengeId(String challengeId) {
        if (challengeId == null || challengeId.isBlank()) {
            throw new IllegalArgumentException("challengeId must not be blank.");
        }
        return challengeId.trim();
    }

    private static String mintConfirmationCode() {
        byte[] bytes = new byte[16];
        RNG.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
