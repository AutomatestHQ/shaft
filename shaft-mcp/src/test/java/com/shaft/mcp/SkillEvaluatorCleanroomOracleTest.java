package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.SkillEvaluatorCleanroomOracle.ParseResult;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link SkillEvaluatorCleanroomOracle}. */
class SkillEvaluatorCleanroomOracleTest {

    @Test
    void exposesConstantsAndHostTable() {
        assertEquals(15, SkillEvaluatorCleanroomOracle.HOSTS_15.size());
        assertEquals(1024, SkillEvaluatorCleanroomOracle.MAX_COPILOT_UTF16_DESC);
        assertEquals(32, SkillEvaluatorCleanroomOracle.MAX_COPILOT_SKILLS);
        assertEquals(64, SkillEvaluatorCleanroomOracle.MAX_MCP_TOOL_NAME_CHARS);
        assertEquals(215, SkillEvaluatorCleanroomOracle.SHAFT_MCP_TOOL_COUNT);
    }

    @Test
    void parsesFrontmatterStrictlyIncludingCrlfCommentsDuplicatesAndErrors() {
        ParseResult missingNull = SkillEvaluatorCleanroomOracle.parseFrontmatterStrict(null);
        assertEquals("MISSING_FRONTMATTER", missingNull.errors().get(0));
        assertEquals("", missingNull.body());

        ParseResult missingNoFence = SkillEvaluatorCleanroomOracle.parseFrontmatterStrict("Plain text");
        assertEquals("MISSING_FRONTMATTER", missingNoFence.errors().get(0));

        ParseResult unterminated = SkillEvaluatorCleanroomOracle.parseFrontmatterStrict("---\nname: x\n");
        assertEquals("UNTERMINATED_FRONTMATTER", unterminated.errors().get(0));

        ParseResult dup = SkillEvaluatorCleanroomOracle.parseFrontmatterStrict(
                "---\r\n# comment\r\n\r\nno-colon-line\r\n:no-key\r\nname: a\r\nname: b\r\n"
                        + "description: Valid trigger line\r\n---\r\nBody");
        assertTrue(dup.errors().contains("DUPLICATE_YAML_KEY:name"));
        assertEquals("a", dup.frontmatter().get("name"));
        assertEquals("Valid trigger line", dup.frontmatter().get("description"));
        assertEquals("\nBody", dup.body());

        ParseResult emptyFm = SkillEvaluatorCleanroomOracle.parseFrontmatterStrict("---\n---\nBody");
        assertTrue(emptyFm.frontmatter().isEmpty());
        assertTrue(emptyFm.errors().isEmpty());
        assertEquals("\nBody", emptyFm.body());

        ParseResult ok = SkillEvaluatorCleanroomOracle.parseFrontmatterStrict(
                "---\nname: shaft-oracle\ndescription: Validates MCP skill metadata strictly.\n---\nClean body");
        assertTrue(ok.errors().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> ok.frontmatter().put("k", "v"));
        assertThrows(UnsupportedOperationException.class, () -> ok.errors().add("err"));
    }

    @Test
    void scoresTier1AndComputesHarnessExitCodes() {
        // assert-justified: empty-frontmatter check already covered in parsesFrontmatterStrictlyIncludingCrlfCommentsDuplicatesAndErrors
        ParseResult ok = SkillEvaluatorCleanroomOracle.parseFrontmatterStrict(
                "---\nname: shaft-oracle\ndescription: Validates MCP skill metadata strictly.\n---\nClean body");
        assertEquals(100.0, SkillEvaluatorCleanroomOracle.scoreTier1(ok), 1e-9);

        ParseResult poor = new ParseResult(
                Map.of("description", "short"),
                "x".repeat(16385),
                java.util.List.of("DUPLICATE_YAML_KEY:name"));
        assertTrue(SkillEvaluatorCleanroomOracle.scoreTier1(poor) < 60.0);

        ParseResult longDesc = new ParseResult(
                Map.of("name", "big", "description", "d".repeat(1025)),
                "body",
                java.util.List.of());
        assertTrue(SkillEvaluatorCleanroomOracle.scoreTier1(longDesc) < 100.0);

        assertEquals(0, SkillEvaluatorCleanroomOracle.harnessExitCode(ok, 10, 10, "shaft_click", true));
        assertEquals(0, SkillEvaluatorCleanroomOracle.harnessExitCode(ok, 10, 10, null, true));
        assertEquals(0, SkillEvaluatorCleanroomOracle.harnessExitCode(poor, 999, 999, "x".repeat(99), false));
        assertEquals(1, SkillEvaluatorCleanroomOracle.harnessExitCode(poor, 10, 10, "shaft_click", true));
        assertEquals(1, SkillEvaluatorCleanroomOracle.harnessExitCode(ok, 10, 1374, "shaft_click", true));
        assertEquals(2, SkillEvaluatorCleanroomOracle.harnessExitCode(ok, 74, 10, "shaft_click", true));
        assertEquals(2, SkillEvaluatorCleanroomOracle.harnessExitCode(ok, 10, 10, "x".repeat(65), true));
        assertEquals(2, SkillEvaluatorCleanroomOracle.harnessExitCode(longDesc, 10, 10, "shaft_click", true));
    }

    @Test
    void computesFourGramJaccardHesterbergCiAbbaBiasAndJunitXml() {
        double j = SkillEvaluatorCleanroomOracle.fourGramJaccard("a b c d e f", "a b c d x y");
        assertTrue(j > 0.1 && j < 1.0);
        assertEquals(0.0, SkillEvaluatorCleanroomOracle.fourGramJaccard("", "a b c d"), 1e-9);
        assertEquals(0.0, SkillEvaluatorCleanroomOracle.fourGramJaccard("a b c", "a b c d"), 1e-9);
        assertEquals(0.0, SkillEvaluatorCleanroomOracle.fourGramJaccard("a b c d", "a b"), 1e-9);
        assertEquals(1.0, SkillEvaluatorCleanroomOracle.fourGramJaccard("A b  C d", "a b c d"), 1e-9);

        double[] deltas = new double[] {0.2, 0.25, 0.3, 0.28};
        double[] ci = SkillEvaluatorCleanroomOracle.hesterbergBootstrapCi(deltas, 42L);
        assertArrayEquals(ci, SkillEvaluatorCleanroomOracle.hesterbergBootstrapCi(deltas, 42L), 1e-12);
        assertTrue(ci[1] > 0.1 && ci[2] > ci[1]);
        assertThrows(
                IllegalArgumentException.class,
                () -> SkillEvaluatorCleanroomOracle.hesterbergBootstrapCi(new double[] {0.1}, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> SkillEvaluatorCleanroomOracle.hesterbergBootstrapCi(new double[] {0.1, Double.NaN}, 1L));

        assertTrue(SkillEvaluatorCleanroomOracle.abbaOrderBiasOk(0.80, 0.77, 0.15));
        assertFalse(SkillEvaluatorCleanroomOracle.abbaOrderBiasOk(0.90, 0.60, 0.15));

        assertEquals(
                "<testcase name=\"t1\"><skipped message=\"INCOMPLETE\"/></testcase>",
                SkillEvaluatorCleanroomOracle.emitJunitXml("t1", false, false));
        assertEquals(
                "<testcase name=\"t2\"/>",
                SkillEvaluatorCleanroomOracle.emitJunitXml("t2", true, true));
        assertEquals(
                "<testcase name=\"t3\"><failure message=\"FAIL\"/></testcase>",
                SkillEvaluatorCleanroomOracle.emitJunitXml("t3", true, false));
        assertEquals(
                "<testcase name=\"a&amp;&quot;&lt;&gt;b\"/>",
                SkillEvaluatorCleanroomOracle.emitJunitXml("a&\"<>b", true, true));
    }
}
