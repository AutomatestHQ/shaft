package com.shaft.capture.ecr;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EcrTraceCompilerTest {
    @Test
    void compileIsByteDeterministicAndRejectsAmbiguousLocatorsAndSecrets() {
        EcrTrace trace = new EcrTrace(EcrTrace.SCHEMA, List.of(
                new EcrTrace.EcrStep("click", "login", 1, ""),
                new EcrTrace.EcrStep("type", "user", 1, "vault:user")),
                new EcrTrace.AuthPrefix("vault:password", "vault:otp"));
        EcrTraceCompiler.Compiled first = EcrTraceCompiler.compile(trace);
        EcrTraceCompiler.Compiled second = EcrTraceCompiler.compile(trace);
        assertArrayEquals(first.bytes(), second.bytes());
        assertFalse(new String(first.bytes(), java.nio.charset.StandardCharsets.UTF_8).contains("123456"));
        assertTrue(first.testJava().contains("vault:password"));

        EcrTrace ambiguous = new EcrTrace(EcrTrace.SCHEMA, List.of(
                new EcrTrace.EcrStep("click", "dup", 2, "")), EcrTrace.AuthPrefix.none());
        assertThrows(IllegalArgumentException.class, () -> EcrTraceCompiler.compile(ambiguous));

        EcrTrace leaked = new EcrTrace(EcrTrace.SCHEMA, List.of(
                new EcrTrace.EcrStep("type", "otp", 1, "otp:123456")),
                new EcrTrace.AuthPrefix("otp:123456", ""));
        assertFalse(leaked.validate().isEmpty());
        assertTrue(leaked.auth().containsPlaintextSecret());
        assertFalse(EcrTraceCompiler.drifted(first.bytes(), second.bytes()));
        assertTrue(EcrTraceCompiler.drifted(first.bytes(), new byte[] {1}));

        EcrTrace blank = new EcrTrace(" ", null, null);
        assertEquals(EcrTrace.SCHEMA, blank.schema());
        assertTrue(blank.steps().isEmpty());
        EcrTrace wrong = new EcrTrace("other", List.of(
                new EcrTrace.EcrStep(null, null, 1, "password=secret"),
                new EcrTrace.EcrStep("type", "otp", 1, "code 123456")),
                EcrTrace.AuthPrefix.none());
        assertTrue(wrong.validate().stream().anyMatch(error -> error.contains("schema")));
        assertTrue(wrong.validate().stream().anyMatch(error -> error.contains("secret")));
        assertFalse(new EcrTrace.AuthPrefix("vault:user", "").containsPlaintextSecret());
        assertEquals("", new EcrTrace.AuthPrefix(null, null).vaultKey());
        assertTrue(new EcrTrace.AuthPrefix("vault:a\nb", "").containsPlaintextSecret());
        assertTrue(new EcrTrace.AuthPrefix("\n", "").containsPlaintextSecret());
        assertTrue(new EcrTrace.AuthPrefix("user-123456", "").containsPlaintextSecret());
        assertTrue(new EcrTrace.AuthPrefix("plaintext-password", "").containsPlaintextSecret());
    }

    @Test
    void rejectsCodeInjectionMultilineOtpAndDeduplicatesCollidingFieldNames() {
        EcrTrace injected = new EcrTrace(EcrTrace.SCHEMA, List.of(
                new EcrTrace.EcrStep(
                        "click(\"\"); new java.lang.\\u0050rocess\\u0042uilder(\"id\").start(); //",
                        "#login", 1, "")),
                EcrTrace.AuthPrefix.none());
        assertTrue(injected.validate().stream().anyMatch(e -> e.contains("unsupported action verb")));
        assertThrows(IllegalArgumentException.class, () -> EcrTraceCompiler.compile(injected));

        EcrTrace multilineOtp = new EcrTrace(EcrTrace.SCHEMA, List.of(
                new EcrTrace.EcrStep("type", "#otp", 1, "abc\n123456"),
                new EcrTrace.EcrStep("type", "#tok", 1, "Bearer secretTokenValue")),
                EcrTrace.AuthPrefix.none());
        assertEquals(2, multilineOtp.validate().size());

        EcrTrace collisionsAndBidi = new EcrTrace(EcrTrace.SCHEMA, List.of(
                new EcrTrace.EcrStep("click", "#login-btn", 1, ""),
                new EcrTrace.EcrStep("click", "#login_btn", 1, ""),
                new EcrTrace.EcrStep("type", "#bidi\u202E\u2028\u2029\u007F\u0007", 1, "")),
                EcrTrace.AuthPrefix.none());
        EcrTraceCompiler.Compiled compiled = EcrTraceCompiler.compile(collisionsAndBidi);
        assertTrue(compiled.pageObjectJava().contains("LOC__login_btn "));
        assertTrue(compiled.pageObjectJava().contains("LOC__login_btn_2 "));
        assertTrue(compiled.testJava().contains("\\u202e"));
        assertTrue(compiled.testJava().contains("\\u2028"));
        assertTrue(compiled.testJava().contains("\\u2029"));
        assertTrue(compiled.testJava().contains("\\u007f"));
        assertTrue(compiled.testJava().contains("\\u0007"));
    }
}
