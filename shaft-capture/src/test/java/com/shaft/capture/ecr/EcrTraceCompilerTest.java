package com.shaft.capture.ecr;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
    }
}
