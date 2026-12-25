package com.shaft.tools.lint;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Unit tests for {@link ShaftJavaAstSecurityAndFlakeLinter} (#8611 / #8613).
 */
public class ShaftJavaAstSecurityAndFlakeLinterTest {

    @Test
    public void detectsAllFiveAstAndIntraMethodTaintRules() throws Exception {
        String testAnnotation = "@" + "Test";
        String sleepStmt = "Thread." + "sleep(1000);";
        String badTestSource = String.join("\n",
                "import org.openqa.selenium.WebDriver;",
                "import org.openqa.selenium.chrome.ChromeDriver;",
                "class BadSampleTest {",
                "    private static WebDriver sharedDriver;",
                "    " + testAnnotation,
                "    void flakyAndUnsafe(String userArg, java.sql.Statement stmt) throws Exception {",
                "        " + sleepStmt,
                "        WebDriver raw = new ChromeDriver();",
                "        boolean same1 = userArg.equals(userArg);",
                "        boolean same2 = userArg == userArg;",
                "        String cmd = \"echo \" + userArg;",
                "        Runtime.getRuntime().exec(cmd);",
                "        new ProcessBuilder(cmd);",
                "        String sql = \"SELECT * FROM users WHERE id=\" + System.getenv(\"TEST_ID\");",
                "        stmt.executeQuery(sql);",
                "    }",
                "}");

        List<ShaftJavaAstSecurityAndFlakeLinter.LintFinding> findings =
                ShaftJavaAstSecurityAndFlakeLinter.lintSource("BadSampleTest.java", badTestSource);
        Set<String> ruleIds = findings.stream()
                .map(ShaftJavaAstSecurityAndFlakeLinter.LintFinding::ruleId)
                .collect(Collectors.toSet());

        Assert.assertTrue(ruleIds.contains("SHAFT-FLAKE-001"), "Missing Thread.sleep rule: " + findings);
        Assert.assertTrue(ruleIds.contains("SHAFT-ASSERT-001"), "Missing self-assertion rule: " + findings);
        Assert.assertTrue(ruleIds.contains("SHAFT-DRIVER-001"), "Missing leaked ChromeDriver rule: " + findings);
        Assert.assertTrue(ruleIds.contains("SHAFT-DRIVER-002"), "Missing static WebDriver rule: " + findings);
        Assert.assertTrue(ruleIds.contains("SHAFT-SEC-001"), "Missing intra-method taint rule: " + findings);

        String cleanSource = String.join("\n",
                "class CleanTest {",
                "    private static final ThreadLocal<Object> DRIVER = new ThreadLocal<>();",
                "    " + testAnnotation,
                "    void clean(String expected, String actual) {",
                "        boolean ok = expected.equals(actual);",
                "    }",
                "}");
        Path cleanFile = Files.createTempFile("CleanTest-", ".java");
        try {
            Files.writeString(cleanFile, cleanSource, StandardCharsets.UTF_8);
            Assert.assertTrue(ShaftJavaAstSecurityAndFlakeLinter.lintFile(cleanFile).isEmpty());
            Assert.assertTrue(ShaftJavaAstSecurityAndFlakeLinter.lintSource("", "class A { int x = 1; void f() { int a = 1; boolean b = a == 2; } }").isEmpty());
            String beforeSleep = String.join("\n",
                    "class B {",
                    "    @" + "BeforeMethod",
                    "    void setup() throws Exception { " + sleepStmt + " }",
                    "    void helper() throws Exception { " + sleepStmt + " }",
                    "}");
            Assert.assertEquals(ShaftJavaAstSecurityAndFlakeLinter.lintSource("B.java", beforeSleep).size(), 1);
            String fieldAndAssign = String.join("\n",
                    "class TaintField {",
                    "    String f = System.getProperty(\"cmd\");",
                    "    void run() {",
                    "        String copy = \"\";",
                    "        copy = f;",
                    "        new ProcessBuilder().command(copy);",
                    "    }",
                    "}");
            Assert.assertFalse(ShaftJavaAstSecurityAndFlakeLinter.lintSource("My Test File.java", fieldAndAssign).isEmpty());
        } finally {
            Files.deleteIfExists(cleanFile);
        }
    }

    @Test
    public void preScansDeclaredAfterFieldsAndClearsReassignedTaint() {
        String declaredAfterField = String.join("\n",
                "class LateFieldTaint {",
                "    void run() {",
                "        new ProcessBuilder().command(lateField);",
                "    }",
                "    String lateField = System.getProperty(\"cmd\");",
                "}");
        List<ShaftJavaAstSecurityAndFlakeLinter.LintFinding> lateFindings =
                ShaftJavaAstSecurityAndFlakeLinter.lintSource("LateFieldTaint.java", declaredAfterField);
        Assert.assertTrue(lateFindings.stream().anyMatch(f -> "SHAFT-SEC-001".equals(f.ruleId())),
                "Expected SHAFT-SEC-001 for field declared after method: " + lateFindings);

        String clearedTaint = String.join("\n",
                "class ClearedTaint {",
                "    void run() {",
                "        String copy = System.getProperty(\"cmd\");",
                "        copy = \"safe-literal\";",
                "        new ProcessBuilder().command(copy);",
                "    }",
                "}");
        Assert.assertTrue(
                ShaftJavaAstSecurityAndFlakeLinter.lintSource("ClearedTaint.java", clearedTaint).isEmpty(),
                "Expected clean result after taint cleared by literal reassignment");
    }

    @Test
    public void coversAdditionalRuleBranchesAndFileGuards() throws Exception {
        String mixed = String.join("\n",
                "class ExtraCases {",
                "    private WebDriver instanceDriver;",
                "    private static String staticName = \"ok\";",
                "    private String target;",
                "    @Deprecated",
                "    void notATest(String userArg, String userArg2, java.sql.Statement stmt) throws Exception {",
                "        boolean neq = userArg != userArg;",
                "        boolean eqTwo = equals(userArg, userArg);",
                "        boolean diff = userArg.equals(userArg2);",
                "        String ok = \"prefix\" + userArg2;",
                "        Runtime.getRuntime().exec(\"echo safe\");",
                "        new ProcessBuilder(\"echo\");",
                "        new FirefoxDriver();",
                "        this.target = userArg;",
                "        stmt.executeUpdate(target);",
                "        other.sleep(10);",
                "    }",
                "}");
        List<ShaftJavaAstSecurityAndFlakeLinter.LintFinding> findings =
                ShaftJavaAstSecurityAndFlakeLinter.lintSource("NoExt", mixed);
        Set<String> ids = findings.stream()
                .map(ShaftJavaAstSecurityAndFlakeLinter.LintFinding::ruleId)
                .collect(Collectors.toSet());
        Assert.assertTrue(ids.contains("SHAFT-ASSERT-001"), findings.toString());
        Assert.assertTrue(ids.contains("SHAFT-DRIVER-001"), findings.toString());
        Assert.assertTrue(ids.contains("SHAFT-SEC-001"), findings.toString());
        Assert.assertFalse(ids.contains("SHAFT-FLAKE-001"), findings.toString());
        Assert.assertFalse(ids.contains("SHAFT-DRIVER-002"), findings.toString());

        Assert.assertTrue(ShaftJavaAstSecurityAndFlakeLinter.lintSource(null, null).isEmpty());

        Path tmpDir = Files.createTempDirectory("shaft-lint-guard-");
        try {
            Assert.assertThrows(java.io.IOException.class, () -> ShaftJavaAstSecurityAndFlakeLinter.lintFile(tmpDir));
            Path realFile = Files.writeString(tmpDir.resolve("Ok.java"), "class Ok {}", StandardCharsets.UTF_8);
            try {
                Path link = Files.createSymbolicLink(tmpDir.resolve("Link.java"), realFile);
                Assert.assertThrows(java.io.IOException.class, () -> ShaftJavaAstSecurityAndFlakeLinter.lintFile(link));
            } catch (UnsupportedOperationException ignored) {
                // Skip symlink test on unsupported filesystems
            }
        } finally {
            Files.deleteIfExists(tmpDir.resolve("Link.java"));
            Files.deleteIfExists(tmpDir.resolve("Ok.java"));
            Files.deleteIfExists(tmpDir);
        }
    }
}
