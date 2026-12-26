package com.shaft.mcp;

import com.shaft.mcp.OcrDeterministicTestReviewEngine.Finding;
import com.shaft.mcp.OcrDeterministicTestReviewEngine.ReviewCandidate;
import com.shaft.mcp.OcrDeterministicTestReviewEngine.ReviewOutcome;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class OcrDeterministicTestReviewEngineTest {

    @Test
    void coupledPageTestAndPropertiesBundleTogetherWithCompleteCoverageLedger() {
        List<ReviewCandidate> candidates = List.of(
                new ReviewCandidate("src/main/java/pages/CheckoutPage.java", "public class CheckoutPage {}", 95, false),
                new ReviewCandidate("src/test/java/tests/CheckoutTest.java", "public class CheckoutTest {}", 110, false),
                new ReviewCandidate("src/main/resources/properties/checkout_en.properties", "btn=Pay", 12, false),
                new ReviewCandidate(".env.secret", "TOKEN=1", 1, false),
                new ReviewCandidate("logo.png", "bin", 0, true));

        ReviewOutcome out = OcrDeterministicTestReviewEngine.executeHybridReview(candidates, Map.of(), List.of());
        Assertions.assertEquals("READY", out.status());
        Assertions.assertEquals(1, out.bundles().size());
        Assertions.assertEquals(3, out.bundles().get(0).targetFiles().size());
        Assertions.assertEquals("SKIPPED:secret_exclude", out.coverageLedger().get(".env.secret"));
        Assertions.assertEquals("SKIPPED:binary", out.coverageLedger().get("logo.png"));
    }

    @Test
    void deterministicRulesCatchStaticDriverThreadSleepBrittleXpathAndPrTarget() {
        String badTest = """
                public class ParallelLoginTest {
                    private static WebDriver driver;
                    public void run() throws Exception {
                        Thread.sleep(2000);
                        String xp = "//div[1]/span[2]";
                    }
                }
                """;
        List<ReviewCandidate> candidates = List.of(
                new ReviewCandidate("src/test/java/ParallelLoginTest.java", badTest, 8, false),
                new ReviewCandidate(".github/workflows/review.yml", "on: [pull_request_target]\n", 2, false));

        ReviewOutcome out = OcrDeterministicTestReviewEngine.executeHybridReview(candidates, Map.of(), List.of());
        List<String> rules = out.verifiedFindings().stream().map(Finding::ruleId).toList();
        Assertions.assertTrue(rules.contains("STATIC_DRIVER_THREAD_HAZARD"));
        Assertions.assertTrue(rules.contains("HARD_THREAD_SLEEP_FORBIDDEN"));
        Assertions.assertTrue(rules.contains("BRITTLE_INDEXED_XPATH"));
        Assertions.assertTrue(rules.contains("CI_PULL_REQUEST_TARGET_HAZARD"));
    }

    @Test
    void relocateCommentReanchorsDriftedLineAndFalsifierDropsUngroundedHallucination() {
        List<ReviewCandidate> candidates = List.of(
                new ReviewCandidate("src/test/java/OrderTest.java", "class OrderTest {}\n", 10, false));
        Map<String, Map<Integer, String>> hunks = Map.of(
                "src/test/java/OrderTest.java",
                Map.of(52, "        driver.element().click(submitBtn);"));
        List<Finding> llm = List.of(
                new Finding("src/test/java/OrderTest.java", 48, null, "MISSING-ASSERT", "llm_agent", "PENDING",
                        "driver.element().click(submitBtn)", "Action lacks post-click assertion."),
                new Finding("src/test/java/OrderTest.java", 52, null, "GHOST-NPE", "llm_agent", "PENDING",
                        "ghostObject.deref()", "Invented NPE."));

        ReviewOutcome out = OcrDeterministicTestReviewEngine.executeHybridReview(candidates, hunks, llm);
        Assertions.assertEquals(1, out.verifiedFindings().size());
        Assertions.assertEquals(52, out.verifiedFindings().get(0).line());
        Assertions.assertEquals(Integer.valueOf(48), out.verifiedFindings().get(0).relocatedFrom());
        Assertions.assertEquals(1, out.falsifiedFindings().size());
        Assertions.assertEquals("GHOST-NPE", out.falsifiedFindings().get(0).ruleId());
    }

    @Test
    void emptyReviewableSetReturnsExplicitNoReviewableFilesStatus() {
        ReviewOutcome out = OcrDeterministicTestReviewEngine.executeHybridReview(
                List.of(new ReviewCandidate("capture.png", "bin", 0, true)), Map.of(), List.of());
        Assertions.assertEquals("NO_REVIEWABLE_FILES", out.status());
        Assertions.assertEquals(
                "src/test/java/OrderTest.java",
                new ReviewCandidate("./src/test//java/OrderTest.java", "class OrderTest {}\n", 1, false).normalizedPath());
    }

    @Test
    void unsafeTraversalOrLeadingDashPathFailsClosed() {
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new ReviewCandidate("--output=/tmp/pwn", "x", 1, false));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new ReviewCandidate("../secret.java", "x", 1, false));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new ReviewCandidate("./--evil.java", "x", 1, false));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new ReviewCandidate("\\etc\\passwd", "x", 1, false));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new ReviewCandidate("C:\\Windows\\win.ini", "x", 1, false));
    }

    @Test
    void smallDeltaMergeDotSlashNormalizationSecretExtensionsAndNullLlmEntries() {
        List<ReviewCandidate> candidates = List.of(
                new ReviewCandidate("./AlphaPage.java", "class AlphaPage {}", 20, false),
                new ReviewCandidate("./BetaPage.java", "class BetaPage {}", 30, false),
                new ReviewCandidate("GammaPage.java", "class GammaPage {}", 180, false),
                new ReviewCandidate("certs/server.pem", "x", 1, false),
                new ReviewCandidate(".env", "K=V", 1, false),
                new ReviewCandidate("notes.md", "hi", 1, false),
                new ReviewCandidate("src/test/java/OrderTest.java", "class OrderTest {}\n", 10, false));
        Map<String, Map<Integer, String>> hunks = Map.of(
                "src/test/java/OrderTest.java",
                Map.of(52, "        driver.element().click(submitBtn);"));
        List<Finding> llm = new java.util.ArrayList<>();
        llm.add(null);
        llm.add(new Finding("./src/test/java/OrderTest.java", 52, null, "EXACT", "llm_agent", "PENDING",
                "driver.element().click(submitBtn)", "Exact match."));
        llm.add(new Finding("src/test/java/OrderTest.java", 52, null, "EMPTY", "llm_agent", "PENDING",
                "", "Empty snippet."));

        ReviewOutcome out = OcrDeterministicTestReviewEngine.executeHybridReview(candidates, hunks, llm);
        Assertions.assertEquals("READY", out.status());
        Assertions.assertEquals("SKIPPED:secret_exclude", out.coverageLedger().get("certs/server.pem"));
        Assertions.assertEquals("SKIPPED:secret_exclude", out.coverageLedger().get(".env"));
        Assertions.assertEquals("SKIPPED:unsupported_ext", out.coverageLedger().get("notes.md"));
        Assertions.assertEquals(1, out.verifiedFindings().size());
        Assertions.assertNull(out.verifiedFindings().get(0).relocatedFrom());
        Assertions.assertEquals(1, out.falsifiedFindings().size());
        Assertions.assertTrue(out.bundles().stream().anyMatch(b -> b.targetFiles().size() == 2));
        Assertions.assertThrows(UnsupportedOperationException.class, () -> out.bundles().clear());
        Assertions.assertThrows(UnsupportedOperationException.class, () -> out.coverageLedger().clear());

        Assertions.assertThrows(IllegalArgumentException.class, () -> new ReviewCandidate("a\0b.java", "x", 1, false));
        List<ReviewCandidate> extra = new java.util.ArrayList<>();
        extra.add(new ReviewCandidate("bin.java", "abc\0def", 1, false));
        extra.add(new ReviewCandidate("a.java", "private static WebDriver d; // ThreadLocal", 1, false));
        extra.add(new ReviewCandidate("k.key", "x", 1, false));
        extra.add(new ReviewCandidate("t.jks", "x", 1, false));
        extra.add(new ReviewCandidate("p.p12", "x", 1, false));
        extra.add(new ReviewCandidate("sub/.env.local", "x", 1, false));
        extra.add(new ReviewCandidate("c.yaml", "on: push\n", 1, false));
        Map<Integer, String> nullHunk = new java.util.HashMap<>();
        nullHunk.put(40, null);
        nullHunk.put(100, "farLine()");
        ReviewOutcome extraOut = OcrDeterministicTestReviewEngine.executeHybridReview(
                extra,
                Map.of("a.java", nullHunk),
                List.of(new Finding("a.java", 40, null, "FAR", "llm_agent", "PENDING", "farLine()", "too far")));
        Assertions.assertEquals("SKIPPED:binary", extraOut.coverageLedger().get("bin.java"));
        Assertions.assertEquals("SKIPPED:secret_exclude", extraOut.coverageLedger().get("k.key"));
        Assertions.assertEquals("SKIPPED:secret_exclude", extraOut.coverageLedger().get("sub/.env.local"));
        Assertions.assertTrue(extraOut.verifiedFindings().isEmpty());
        Assertions.assertEquals(1, extraOut.falsifiedFindings().size());

        List<ReviewCandidate> secAndDup = List.of(
                new ReviewCandidate("./DupPage.java", "class DupPage {}", 10, false),
                new ReviewCandidate("DupPage.java", "class DupPage {}", 10, false),
                new ReviewCandidate("a//./Foo..Bar.java", "class Foo {}", 5, false),
                new ReviewCandidate("secrets.yml", "KEY=secret", 1, false),
                new ReviewCandidate(".env", "TOKEN=topsecret", 1, false));
        Map<String, Map<Integer, String>> secHunks = Map.of(
                ".env", Map.of(1, "TOKEN=topsecret"),
                "./DupPage.java", Map.of(1, "class DupPage {}"));
        List<Finding> secLlm = List.of(
                new Finding(".env", 1, null, "LEAK", "llm_agent", "PENDING", "TOKEN=topsecret", "secret"),
                new Finding("../escape.java", 1, null, "TRAV", "llm_agent", "PENDING", "x", "escape"),
                new Finding("DupPage.java", Integer.MIN_VALUE, null, "OVF", "llm_agent", "PENDING", "class DupPage {}", "overflow"));
        ReviewOutcome secOut = OcrDeterministicTestReviewEngine.executeHybridReview(secAndDup, secHunks, secLlm);
        Assertions.assertEquals("READY", secOut.status());
        Assertions.assertEquals("SKIPPED:secret_exclude", secOut.coverageLedger().get("secrets.yml"));
        Assertions.assertEquals("REVIEWED", secOut.coverageLedger().get("a/Foo..Bar.java"));
        Assertions.assertTrue(secOut.verifiedFindings().isEmpty());
        Assertions.assertEquals(3, secOut.falsifiedFindings().size());

        List<ReviewCandidate> tieAndFlip = List.of(
                new ReviewCandidate("TieTest.java", "class TieTest {}", 5, false),
                new ReviewCandidate("Flip.java", "class Flip {}", 5, false),
                new ReviewCandidate("./Flip.java", "bin\0data", 5, false),
                new ReviewCandidate("id_rsa", "key", 1, false),
                new ReviewCandidate("secrets.yaml", "s", 1, false),
                new ReviewCandidate("c.pfx", "p", 1, false));
        Map<String, Map<Integer, String>> mergeHunks = new java.util.LinkedHashMap<>();
        mergeHunks.put("./TieTest.java", Map.of(12, "needle()"));
        mergeHunks.put("TieTest.java", Map.of(8, "needle()"));
        mergeHunks.put("../bad.java", Map.of(1, "needle()"));
        ReviewOutcome tieOut = OcrDeterministicTestReviewEngine.executeHybridReview(
                tieAndFlip,
                mergeHunks,
                List.of(new Finding("TieTest.java", 10, null, "TIE", "llm_agent", "PENDING", "needle()", "tie")));
        Assertions.assertEquals(1, tieOut.verifiedFindings().size());
        Assertions.assertEquals(8, tieOut.verifiedFindings().get(0).line());
        Assertions.assertEquals("SKIPPED:binary", tieOut.coverageLedger().get("Flip.java"));
        Assertions.assertEquals("SKIPPED:secret_exclude", tieOut.coverageLedger().get("id_rsa"));
        Assertions.assertEquals("SKIPPED:secret_exclude", tieOut.coverageLedger().get("secrets.yaml"));
        Assertions.assertEquals("SKIPPED:secret_exclude", tieOut.coverageLedger().get("c.pfx"));
    }
}
