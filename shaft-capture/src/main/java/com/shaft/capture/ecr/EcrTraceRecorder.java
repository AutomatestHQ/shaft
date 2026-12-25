package com.shaft.capture.ecr;

import com.shaft.capture.format.CaptureJsonCodec;
import com.shaft.capture.model.CaptureEvent;
import com.shaft.capture.model.CaptureSession;
import com.shaft.capture.model.ElementSnapshot;
import com.shaft.capture.model.ExternalTestDataReference;
import com.shaft.capture.model.LocatorCandidate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Converts recorded {@link CaptureSession} trajectories into validated {@code shaft.ecr.trace/v1}
 * traces with live pre-action locator uniqueness checks and vault-key-only auth replay.
 */
public final class EcrTraceRecorder {
    private static final ObjectMapper JSON = new ObjectMapper();

    private EcrTraceRecorder() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Converts a recorded capture session into a typed {@link EcrTrace}.
     *
     * @param recordedSession browser or mobile capture session
     * @param authPrefix optional vault-key-only auth prefix; defaults to {@link EcrTrace.AuthPrefix#none()}
     * @return typed ECR trace retaining observed pre-action locator uniqueness counts
     */
    public static EcrTrace fromCaptureSession(
            CaptureSession recordedSession,
            EcrTrace.AuthPrefix authPrefix) {
        Objects.requireNonNull(recordedSession, "recordedSession");
        List<EcrTrace.EcrStep> steps = new ArrayList<>();
        for (CaptureEvent event : recordedSession.events()) {
            toStep(event).ifPresent(steps::add);
        }
        return new EcrTrace(EcrTrace.SCHEMA, steps, authPrefix == null ? EcrTrace.AuthPrefix.none() : authPrefix);
    }

    /**
     * Parses either a {@code shaft.ecr.trace/v1} document or a recorded {@link CaptureSession} JSON
     * into a typed {@link EcrTrace}.
     *
     * @param rawJson ECR trace or capture session JSON
     * @return typed ECR trace
     */
    public static EcrTrace fromJson(String rawJson) {
        Objects.requireNonNull(rawJson, "rawJson");
        JsonNode rootNode = JSON.readTree(rawJson);
        if (rootNode.has("events") && !rootNode.has("steps")) {
            CaptureSession decoded = new CaptureJsonCodec().read(rawJson);
            return fromCaptureSession(decoded, extractAuthPrefix(rootNode.path("auth")));
        }
        List<EcrTrace.EcrStep> steps = new ArrayList<>();
        for (JsonNode stepNode : rootNode.path("steps")) {
            steps.add(new EcrTrace.EcrStep(
                    stepNode.path("action").asText(""),
                    stepNode.path("locator").asText(""),
                    stepNode.path("matchCount").asInt(0),
                    stepNode.path("value").asText("")));
        }
        return new EcrTrace(
                rootNode.path("schema").asText(EcrTrace.SCHEMA),
                steps,
                extractAuthPrefix(rootNode.path("auth")));
    }

    /**
     * Serializes an {@link EcrTrace} to deterministic JSON after validating uniqueness and secret rules.
     *
     * @param trace validated ECR trajectory
     * @return canonical JSON string
     */
    public static String toJson(EcrTrace trace) {
        Objects.requireNonNull(trace, "trace");
        List<String> errors = trace.validate();
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", errors));
        }
        ObjectNode rootNode = JSON.createObjectNode();
        rootNode.put("schema", trace.schema());
        ObjectNode authNode = rootNode.putObject("auth");
        authNode.put("vaultKey", trace.auth().vaultKey());
        authNode.put("otpVaultKey", trace.auth().otpVaultKey());
        ArrayNode stepsNode = rootNode.putArray("steps");
        for (EcrTrace.EcrStep step : trace.steps()) {
            ObjectNode item = stepsNode.addObject();
            item.put("action", step.action());
            item.put("locator", step.locator());
            item.put("matchCount", step.matchCount());
            item.put("value", step.value());
        }
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(rootNode) + "\n";
    }

    private static EcrTrace.AuthPrefix extractAuthPrefix(JsonNode authNode) {
        if (authNode == null || authNode.isMissingNode() || authNode.isNull()) {
            return EcrTrace.AuthPrefix.none();
        }
        return new EcrTrace.AuthPrefix(
                authNode.path("vaultKey").asText(""),
                authNode.path("otpVaultKey").asText(""));
    }

    private static Optional<EcrTrace.EcrStep> toStep(CaptureEvent event) {
        if (event instanceof CaptureEvent.NavigationEvent nav) {
            return Optional.of(new EcrTrace.EcrStep(
                    "navigate", nav.targetUrl(), 1, nav.action().name().toLowerCase(Locale.ROOT)));
        }
        if (event instanceof CaptureEvent.ClickEvent click) {
            return Optional.of(targetStep("click", click.target(), ""));
        }
        if (event instanceof CaptureEvent.TypeEvent typed) {
            return Optional.of(targetStep("type", typed.target(), vaultRef(typed.value())));
        }
        if (event instanceof CaptureEvent.ClearEvent cleared) {
            return Optional.of(targetStep("clear", cleared.target(), ""));
        }
        if (event instanceof CaptureEvent.SelectEvent selected) {
            return Optional.of(targetStep("select", selected.target(), vaultRef(selected.value())));
        }
        if (event instanceof CaptureEvent.ToggleEvent toggled) {
            return Optional.of(targetStep("toggle", toggled.target(), Boolean.toString(toggled.checked())));
        }
        return Optional.empty();
    }

    private static EcrTrace.EcrStep targetStep(String action, ElementSnapshot target, String value) {
        List<LocatorCandidate> candidates = target.locatorCandidates();
        if (candidates.isEmpty()) {
            return new EcrTrace.EcrStep(action, target.logicalElementId(), 0, value);
        }
        LocatorCandidate best = candidates.getFirst();
        return new EcrTrace.EcrStep(action, best.expression(), best.uniquenessCount(), value);
    }

    private static String vaultRef(ExternalTestDataReference reference) {
        if (reference == null || reference.logicalName().isBlank()) {
            return "";
        }
        return "vault:" + reference.logicalName();
    }
}
