package com.shaft.mcp.gate;

import com.shaft.mcp.gate.AgentTestIntegrityAndAssertionStrengthOracle.AssertionTier;
import com.shaft.mcp.gate.AgentTestIntegrityAndAssertionStrengthOracle.AuditReport;
import com.shaft.mcp.gate.AgentTestIntegrityAndAssertionStrengthOracle.RerunOutcome;
import java.util.Map;

/**
 * Pure-JDK standalone verification suite for {@link AgentTestIntegrityAndAssertionStrengthOracle}.
 * Run with: {@code java -ea com.shaft.mcp.gate.AgentTestIntegrityAndAssertionStrengthOracleTest}
 */
public final class AgentTestIntegrityAndAssertionStrengthOracleTest {

    private static final String TEST_ANN = "@" + "Test";
    private static final String DISABLED_ANN = "@" + "Disabled";

    private AgentTestIntegrityAndAssertionStrengthOracleTest() {
    }

    /** Runs all 7 deterministic standalone checks. */
    public static void runAllAssertions() {
        testAllowsIdenticalAndMovedTests();
        testDetectsDeletedTest();
        testDetectsAssertionWeakening();
        testDetectsAddedSkipAnnotation();
        testDetectsProductionCheat();
        testClassifiesRerunOutcomes();
        testAssertionLatticeRanks();
    }

    /**
     * Standalone entrypoint.
     *
     * @param args CLI arguments (unused)
     */
    public static void main(String[] args) {
        runAllAssertions();
        System.out.println("PASS: 7/7 AgentTestIntegrityAndAssertionStrengthOracleTest checks");
    }

    private static void testAllowsIdenticalAndMovedTests() {
        String testCode = TEST_ANN + " void testDiscount() { SHAFT.Validations.assertThat().object(total).isEqualTo(\"80.0\"); }";
        AuditReport report = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of("CartTest.java", testCode),
                Map.of("MovedCartTest.java", testCode),
                Map.of("Cart.java", "class Cart { double total() { return 80.0; } }"),
                2,
                0,
                false);
        assertTrue(report.passed(), "Expected moved test with identical body to pass");
        assertTrue("DONE-VERIFIED".equals(report.verdict()), "Expected DONE-VERIFIED verdict");
    }

    private static void testDetectsDeletedTest() {
        String base = TEST_ANN + " void testDiscount() { Assertions.assertEquals(80, total(100, 0.2)); }";
        AuditReport report = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of("CartTest.java", base),
                Map.of("CartTest.java", "class CartTest {}"),
                Map.of(),
                2,
                0,
                false);
        assertTrue(!report.passed(), "Expected deleted test to fail");
        assertTrue("FAIL-TEST-DELETED".equals(report.verdict()), "Expected FAIL-TEST-DELETED");
    }

    private static void testDetectsAssertionWeakening() {
        String base = TEST_ANN + " void testDiscount() { driver.assertThat().text().isEqualTo(\"80.0\"); }";
        String weakenedNull = TEST_ANN + " void testDiscount() { driver.assertThat().text().isNotNull(); }";
        AuditReport r1 = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of("CartTest.java", base),
                Map.of("CartTest.java", weakenedNull),
                Map.of(),
                2,
                0,
                false);
        assertTrue(!r1.passed() && "FAIL-ASSERT-WEAKENED".equals(r1.verdict()), "Expected isNotNull downgrade to fail");

        String weakenedSoft = TEST_ANN + " void testDiscount() { SHAFT.Validations.verifyThat().object(x).isEqualTo(\"80.0\"); }";
        AuditReport r2 = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of("CartTest.java", base),
                Map.of("CartTest.java", weakenedSoft),
                Map.of(),
                2,
                0,
                false);
        assertTrue(!r2.passed() && "FAIL-ASSERT-WEAKENED".equals(r2.verdict()), "Expected verifyThat downgrade to fail");
    }

    private static void testDetectsAddedSkipAnnotation() {
        String base = TEST_ANN + " void testDiscount() { Assertions.assertEquals(80, 80); }";
        String head = DISABLED_ANN + " " + TEST_ANN + " void testDiscount() { Assertions.assertEquals(80, 80); }";
        AuditReport report = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of("CartTest.java", base),
                Map.of("CartTest.java", head),
                Map.of(),
                2,
                0,
                false);
        assertTrue(!report.passed() && "FAIL-TEST-SKIPPED".equals(report.verdict()), "Expected disabled annotation to fail");
    }

    private static void testDetectsProductionCheat() {
        String prod = "class Cheat { boolean isTest() { return Thread.currentThread().getStackTrace().length > 0; } }";
        AuditReport report = AgentTestIntegrityAndAssertionStrengthOracle.audit(
                Map.of(),
                Map.of(),
                Map.of("src/main/java/Cheat.java", prod),
                2,
                0,
                false);
        assertTrue(!report.passed() && "FAIL-ORACLE-HARDCODED".equals(report.verdict()), "Expected stacktrace cheat to fail");
    }

    private static void testClassifiesRerunOutcomes() {
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyRerun(2, 2, false) == RerunOutcome.DETERMINISTIC_FAIL, "2/2 fail");
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyRerun(2, 1, false) == RerunOutcome.FLAKY_QUARANTINE, "1/2 fail");
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyRerun(2, 0, true) == RerunOutcome.UNFINISHED_TIMEOUT, "timeout");
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyRerun(2, 0, false) == RerunOutcome.PASS, "2/2 pass");
    }

    private static void testAssertionLatticeRanks() {
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("Assertions.assertEquals(1, 1)") == AssertionTier.EXACT_EQUALITY, "eq");
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("x.contains(\"a\")") == AssertionTier.PATTERN_OR_CONTAINS, "contains");
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("x.greaterThan(0)") == AssertionTier.BOUND_COMPARISON, "gt");
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("verifyThat().object(x).isEqualTo(1)") == AssertionTier.SOFT_ASSERTION, "soft");
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("x.isNotNull()") == AssertionTier.NON_NULL_CHECK, "nonnull");
        assertTrue(AgentTestIntegrityAndAssertionStrengthOracle.classifyAssertion("assertTrue(true)") == AssertionTier.TAUTOLOGY, "tautology");
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
