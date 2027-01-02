package com.shaft.mcp.skills;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ShaftSkillHygieneAndIntakeFreshnessOracle}.
 */
class ShaftSkillHygieneAndIntakeFreshnessOracleTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 1, 2);
    private static final String CLEAN_DESC =
            "Use when any SHAFT testing task starts, to load one specialist before work."
                    + " Do not use for non-SHAFT projects.";
    private static final String CLEAN_BODY =
            "https://github.com/AutomatestHQ/shaft and https://github.com/AutomatestHQ/docs";
    private static final Set<String> CLEAN_TOOLS = Set.of("element_click", "browser_navigate");

    @Test
    void auditPassesForCleanInputAndReturnsImmutableList() {
        List<String> ok = ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                CLEAN_DESC, true, LocalDate.of(2027, 1, 1), TODAY, 0, CLEAN_TOOLS, CLEAN_BODY);

        assertTrue(ok.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> ok.add("mutation"));
    }

    @Test
    void auditReportsAllSevenViolationsAndImmutableErrorList() {
        List<String> stale = ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                "\"Use when any SHAFT testing task starts.\"",
                false,
                LocalDate.of(2026, 8, 11),
                TODAY,
                7,
                Set.of("x".repeat(65)),
                "https://github.com/ShaftHQ/SHAFT_ENGINE");

        assertEquals(List.of(
                "SKH_SHF_OUTER_QUOTED_OR_EMPTY_DESC",
                "SKH_SHF_MISSING_NEGATIVE_TRIGGER",
                "SKH_SHF_MISSING_METADATA",
                "SKH_SHF_INTAKE_STALE_144D",
                "SKH_SHF_DUPLICATE_MOBILE_REFS",
                "SKH_SHF_TOOL_NAME_LEN_VIOLATION",
                "SKH_SHF_STALE_SHAFTHQ_REPO_SLUG"), stale);
        assertThrows(UnsupportedOperationException.class, () -> stale.add("mutation"));
    }

    @Test
    void auditEnforcesNinetyDayFreshnessBoundaryAndRejectsNegativeAge() {
        List<String> atBoundary = ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                CLEAN_DESC, true, TODAY.minusDays(90), TODAY, 0, CLEAN_TOOLS, CLEAN_BODY);
        assertTrue(atBoundary.isEmpty());

        List<String> pastBoundary = ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                CLEAN_DESC, true, TODAY.minusDays(91), TODAY, 0, CLEAN_TOOLS, CLEAN_BODY);
        assertEquals(List.of("SKH_SHF_INTAKE_STALE_91D"), pastBoundary);

        List<String> futureReviewed = ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                CLEAN_DESC, true, TODAY.plusDays(1), TODAY, 0, CLEAN_TOOLS, CLEAN_BODY);
        assertEquals(List.of("SKH_SHF_INTAKE_STALE_-1D"), futureReviewed);
    }

    @Test
    void auditFailsClosedOnNegativeDuplicateMobileRefCount() {
        List<String> errors = ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                CLEAN_DESC, true, TODAY, TODAY, -1, CLEAN_TOOLS, CLEAN_BODY);

        assertEquals(List.of("SKH_SHF_DUPLICATE_MOBILE_REFS"), errors);
    }

    @Test
    void auditHandlesNullAndEmptyOptionalFieldsAndBoundaryToolNames() {
        List<String> nullDescAndBody = ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                null, true, TODAY, TODAY, 0, Set.of("a".repeat(64)), null);
        assertEquals(List.of(
                "SKH_SHF_OUTER_QUOTED_OR_EMPTY_DESC",
                "SKH_SHF_MISSING_NEGATIVE_TRIGGER"), nullDescAndBody);

        List<String> singleQuoted = ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                "'Use when testing. do not use for non-shaft projects.'",
                true, TODAY, TODAY, 0, Set.of(""), "ShaftHQ/shafthq.github.io");
        assertEquals(List.of(
                "SKH_SHF_OUTER_QUOTED_OR_EMPTY_DESC",
                "SKH_SHF_TOOL_NAME_LEN_VIOLATION",
                "SKH_SHF_STALE_SHAFTHQ_REPO_SLUG"), singleQuoted);

        Set<String> withNull = new HashSet<>();
        withNull.add(null);
        List<String> nullTool = ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                CLEAN_DESC, true, TODAY, TODAY, 0, withNull, CLEAN_BODY);
        assertEquals(List.of("SKH_SHF_TOOL_NAME_LEN_VIOLATION"), nullTool);
    }

    @Test
    @SuppressWarnings("NullAway")
    void auditRejectsNullRequiredParameters() {
        assertThrows(NullPointerException.class, () -> ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                CLEAN_DESC, true, null, TODAY, 0, CLEAN_TOOLS, CLEAN_BODY));
        assertThrows(NullPointerException.class, () -> ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                CLEAN_DESC, true, TODAY, null, 0, CLEAN_TOOLS, CLEAN_BODY));
        assertThrows(NullPointerException.class, () -> ShaftSkillHygieneAndIntakeFreshnessOracle.audit(
                CLEAN_DESC, true, TODAY, TODAY, 0, null, CLEAN_BODY));
    }
}
