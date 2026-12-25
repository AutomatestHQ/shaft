package com.shaft.capture.ecr;

import com.shaft.capture.format.CaptureJsonCodec;
import com.shaft.capture.model.BrowserMetadata;
import com.shaft.capture.model.CaptureEvent;
import com.shaft.capture.model.CaptureSession;
import com.shaft.capture.model.ElementSnapshot;
import com.shaft.capture.model.EventContext;
import com.shaft.capture.model.ExternalTestDataReference;
import com.shaft.capture.model.LocatorCandidate;
import com.shaft.capture.model.PageContext;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EcrTraceRecorderTest {

    @Test
    void convertsLiveCaptureSessionToValidatedEcrJsonAndCompilesDeterministically() {
        Instant started = Instant.parse("2026-12-25T08:00:00Z");
        EventContext navCtx = context(1, started);
        EventContext typeCtx = context(2, started.plusSeconds(1));
        EventContext clickCtx = context(3, started.plusSeconds(2));
        EventContext clearCtx = context(4, started.plusSeconds(3));
        EventContext selectCtx = context(5, started.plusSeconds(4));
        EventContext toggleCtx = context(6, started.plusSeconds(5));
        EventContext keyCtx = context(7, started.plusSeconds(6));

        ElementSnapshot userField = snapshot("el-user", "[data-testid=\"username\"]", 1);
        ElementSnapshot submitBtn = snapshot("el-submit", "#submit-btn", 1);
        ElementSnapshot countrySelect = snapshot("el-country", "#country", 1);
        ElementSnapshot rememberBox = snapshot("el-remember", "#remember", 1);

        CaptureSession session = CaptureSession.start("sess-ecr-1", started,
                        new BrowserMetadata("chrome", "130", "linux", "headless", Map.of()))
                .append(new CaptureEvent.NavigationEvent(navCtx, CaptureEvent.NavigationAction.OPEN, "https://example.test/login"))
                .append(new CaptureEvent.TypeEvent(typeCtx, userField, new ExternalTestDataReference(
                        "ref-user", "login_user", ExternalTestDataReference.DataSource.SECRET_PROVIDER,
                        "", "", ExternalTestDataReference.DataClassification.SECRET)))
                .append(new CaptureEvent.ClickEvent(clickCtx, submitBtn, CaptureEvent.MouseButton.PRIMARY, 1))
                .append(new CaptureEvent.ClearEvent(clearCtx, userField))
                .append(new CaptureEvent.SelectEvent(selectCtx, countrySelect, CaptureEvent.SelectMode.VALUE,
                        new ExternalTestDataReference(
                                "ref-country", "country_eg", ExternalTestDataReference.DataSource.JSON,
                                "data/login.json", "/country", ExternalTestDataReference.DataClassification.ORDINARY)))
                .append(new CaptureEvent.ToggleEvent(toggleCtx, rememberBox, true))
                .append(new CaptureEvent.KeyboardEvent(keyCtx, submitBtn, List.of("Enter")));

        EcrTrace.AuthPrefix auth = new EcrTrace.AuthPrefix("vault:login_pass", "vault:totp_seed");
        EcrTrace trace = EcrTraceRecorder.fromCaptureSession(session, auth);
        assertEquals(EcrTrace.SCHEMA, trace.schema());
        assertEquals(6, trace.steps().size());
        assertTrue(trace.validate().isEmpty());
        assertTrue(trace.steps().stream().anyMatch(step -> "vault:login_user".equals(step.value())));

        String ecrJson = EcrTraceRecorder.toJson(trace);
        assertFalse(ecrJson.contains("plaintext"));
        EcrTrace roundTripped = EcrTraceRecorder.fromJson(ecrJson);
        assertEquals(trace, roundTripped);

        String sessionJson = new CaptureJsonCodec().write(session);
        EcrTrace fromSessionJson = EcrTraceRecorder.fromJson(sessionJson);
        assertEquals(6, fromSessionJson.steps().size());

        EcrTraceCompiler.Compiled first = EcrTraceCompiler.compile(roundTripped);
        EcrTraceCompiler.Compiled second = EcrTraceCompiler.compile(roundTripped);
        assertArrayEquals(first.bytes(), second.bytes());
        assertTrue(first.testJava().contains("\\\"username\\\""));
        assertTrue(first.pageObjectJava().contains("\\\"username\\\""));
    }

    @Test
    void rejectsAmbiguousOrMissingLocatorsFailClosed() {
        Instant started = Instant.parse("2026-12-25T08:00:00Z");
        ElementSnapshot ambiguous = snapshot("el-dup", ".btn", 3);
        ElementSnapshot noCandidates = new ElementSnapshot(
                "el-empty", "button", "button", "Go", "", Map.of(), List.of(), true, true, false);
        CaptureSession session = CaptureSession.start("sess-dup", started,
                        new BrowserMetadata("chrome", "130", "linux", "headless", Map.of()))
                .append(new CaptureEvent.ClickEvent(context(1, started), ambiguous, CaptureEvent.MouseButton.PRIMARY, 1))
                .append(new CaptureEvent.ClickEvent(context(2, started.plusSeconds(1)), noCandidates, CaptureEvent.MouseButton.PRIMARY, 1));

        EcrTrace trace = EcrTraceRecorder.fromCaptureSession(session, null);
        assertEquals(2, trace.validate().size());
        assertThrows(IllegalArgumentException.class, () -> EcrTraceRecorder.toJson(trace));
        assertThrows(IllegalArgumentException.class, () -> EcrTraceCompiler.compile(trace));

        EcrTrace missingMatchCount = EcrTraceRecorder.fromJson(
                "{\"schema\":\"shaft.ecr.trace/v1\",\"steps\":[{\"action\":\"click\",\"locator\":\"#btn\",\"value\":\"\"}]}");
        assertEquals(0, missingMatchCount.steps().getFirst().matchCount());
        assertFalse(missingMatchCount.validate().isEmpty());
    }

    @Test
    void compilerEscapesBackslashesAndControlCharacters() {
        EcrTrace trace = new EcrTrace(EcrTrace.SCHEMA, List.of(
                new EcrTrace.EcrStep("click", "//div[@id=\"a\\b\"]\n\r\t", 1, "")),
                new EcrTrace.AuthPrefix("vault:key", ""));
        EcrTraceCompiler.Compiled compiled = EcrTraceCompiler.compile(trace);
        assertTrue(compiled.testJava().contains("\\\\b"));
        assertTrue(compiled.testJava().contains("\\n\\r\\t"));
    }

    private static EventContext context(long seq, Instant timestamp) {
        return new EventContext(seq, timestamp,
                new PageContext("https://example.test/login", "Login", "win-1", List.of(), 1280, 720),
                EventContext.ReplayStatus.NOT_REPLAYED, List.of(), Map.of());
    }

    private static ElementSnapshot snapshot(String id, String expression, int uniquenessCount) {
        LocatorCandidate candidate = new LocatorCandidate(
                LocatorCandidate.LocatorStrategy.CSS,
                expression,
                uniquenessCount,
                true,
                true,
                Set.of(LocatorCandidate.LocatorSignal.STABLE_ATTRIBUTE));
        return new ElementSnapshot(id, "button", "button", id, "", Map.of(), List.of(candidate), true, true, false);
    }
}
