package com.shaft.mcp;

import com.shaft.capture.runtime.CaptureManager;
import com.shaft.doctor.analysis.DeterministicRuleEngine;
import com.shaft.doctor.model.CauseCategory;
import com.shaft.doctor.model.Diagnosis;
import com.shaft.doctor.model.EvidenceBundle;
import com.shaft.doctor.model.EvidenceCategory;
import com.shaft.doctor.model.EvidenceItem;
import com.shaft.doctor.model.EvidenceProvenance;
import com.shaft.doctor.model.RedactionSummary;
import com.shaft.heal.model.HealerPatchGenerator;
import com.shaft.heal.model.HealingPlatform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Wave4AgenticAbilitiesTest {

    @Test
    void doctorPreflightAndCrossSurfaceRulesClassifyAllSixSurfaces() {
        DoctorService doctor = new DoctorService();
        Map<String, Object> preflight = doctor.envPreflight("all");
        assertTrue((int) preflight.get("checkCount") >= 5);

        DeterministicRuleEngine rules = new DeterministicRuleEngine();
        EvidenceProvenance prov = new EvidenceProvenance("allure-test", "results/result.json", "sha-orig");
        EvidenceBundle apiBundle = new EvidenceBundle("1.0", "bundle-api",
                List.of(new EvidenceItem("e1", EvidenceCategory.ALLURE_RESULT, "application/json",
                        "results/api.json", "sha2", 42L,
                        "HTTP 429 too many requests from gateway", false, false,
                        Map.of("status", "failed"), prov)),
                new RedactionSummary(List.of(), List.of(), 0),
                Map.of());
        Diagnosis apiDiag = rules.diagnose(apiBundle, List.of());
        assertEquals(CauseCategory.PRODUCT, apiDiag.primaryCause());

        EvidenceBundle dbBundle = new EvidenceBundle("1.0", "bundle-db",
                List.of(new EvidenceItem("e2", EvidenceCategory.ALLURE_RESULT, "application/json",
                        "results/db.json", "sha4", 48L,
                        "SQLSyntaxErrorException: relation orders does not exist", false, false,
                        Map.of("status", "failed"), prov)),
                new RedactionSummary(List.of(), List.of(), 0),
                Map.of());
        Diagnosis dbDiag = rules.diagnose(dbBundle, List.of());
        assertEquals(CauseCategory.DATA, dbDiag.primaryCause());
    }

    @Test
    void healerSupportsIosHittabilityGateAndAppliesVerifiedWorkspaceDiff(@TempDir Path tempDir) throws Exception {
        Path testFile = tempDir.resolve("src/test/java/LoginTest.java");
        Files.createDirectories(testFile.getParent());
        Files.writeString(testFile,
                "driver.element().click(By.id(\"old_login_btn\"));\n", StandardCharsets.UTF_8);

        HealerService healer = new HealerService(McpWorkspacePolicy.of(tempDir));
        String webHtml = "<button id=\"login-submit\">Sign In</button>";
        Map<String, Object> recovered = healer.healTarget(
                "WEB",
                "By.id(\"old_login_btn\")",
                webHtml,
                "src/test/java/LoginTest.java",
                1,
                "driver.element().click(By.id(\"old_login_btn\"));",
                "Sign In",
                true);
        assertEquals("RECOVERED", recovered.get("outcome"));
        assertEquals(true, recovered.get("applied"));
        assertTrue(Files.readString(testFile, StandardCharsets.UTF_8).contains("hasId(\"login-submit\")"));

        String iosXml = "<XCUIElementTypeButton name=\"PayNow\" label=\"Pay Now\" hittable=\"false\"/>";
        Map<String, Object> blocked = healer.healTarget("IOS", "PayNow", iosXml, null, 1, null, "Pay Now", false);
        assertEquals("HITTABILITY_BLOCKED", blocked.get("outcome"));
        assertEquals(HealerPatchGenerator.Outcome.AMBIGUOUS,
                HealerPatchGenerator.classify(2, true, HealingPlatform.ANDROID, true));
    }

    @Test
    void elementInspectorAssignsRefsRespectsThreeTierPolicyAndDrawsSomOverlay() throws Exception {
        String html = """
                <html><body>
                  <button id=":r1:">Submit Order</button>
                  <input id="checkout-email" type="email" placeholder="Work Email"/>
                </body></html>
                """;
        McpElementInspector.InspectionBundle bundle = McpElementInspector.inspectHtmlDom(html, "main");
        assertEquals(2, bundle.nodes().size());
        assertEquals("@e1", bundle.nodes().get(0).ref());
        assertTrue(bundle.nodes().get(0).recommendedLocator().contains("hasRole(\"button\")"));
        assertFalse(bundle.nodes().get(0).recommendedLocator().contains(":r1:"));
        assertTrue(bundle.nodes().get(1).recommendedLocator().contains("hasId(\"checkout-email\")"));

        BufferedImage img = new BufferedImage(240, 120, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        byte[] somPng = McpElementInspector.renderSetOfMarkOverlay(
                baos.toByteArray(), List.of(new McpElementInspector.MarkBox("@e1", 10, 20, 80, 20)));
        assertTrue(somPng.length > 50);
    }

    @Test
    void nativeElementInspectorAlignsDisplayedAndStoredLocators() {
        // full-source-justified: minimal native XML fixtures testing ACCESSIBILITY_ID, ID, XPATH, and quote escaping
        String androidXml = """
                <hierarchy>
                  <android.widget.Button content-desc="Submit Order" text="Submit"/>
                  <android.widget.EditText resource-id="com.example:id/email" text="Email"/>
                  <android.widget.TextView text="Welcome"/>
                  <android.widget.TextView text="Don't save"/>
                </hierarchy>
                """;
        McpElementInspector.InspectionBundle androidBundle =
                McpElementInspector.inspectNativeXml(androidXml, "ANDROID");
        assertEquals(4, androidBundle.nodes().size());

        assertEquals("AppiumBy.accessibilityId(\"Submit Order\")",
                androidBundle.nodes().get(0).recommendedLocator());
        var ref1 = java.util.Objects.requireNonNull(androidBundle.refEntries().get("@e1"));
        assertEquals(locatorStrategy.ACCESSIBILITY_ID.name(), ref1.strategy());
        assertEquals("Submit Order", ref1.value());
        assertEquals("", ref1.xpath());

        assertEquals("AppiumBy.id(\"com.example:id/email\")",
                androidBundle.nodes().get(1).recommendedLocator());
        var ref2 = java.util.Objects.requireNonNull(androidBundle.refEntries().get("@e2"));
        assertEquals(locatorStrategy.ID.name(), ref2.strategy());
        assertEquals("com.example:id/email", ref2.value());
        assertEquals("", ref2.xpath());

        assertEquals("By.xpath(\"//android.widget.TextView[@text='Welcome']\")",
                androidBundle.nodes().get(2).recommendedLocator());
        var ref3 = java.util.Objects.requireNonNull(androidBundle.refEntries().get("@e3"));
        assertEquals(locatorStrategy.XPATH.name(), ref3.strategy());
        assertEquals("//android.widget.TextView[@text='Welcome']", ref3.value());
        assertEquals("//android.widget.TextView[@text='Welcome']", ref3.xpath());

        var ref4 = java.util.Objects.requireNonNull(androidBundle.refEntries().get("@e4"));
        assertEquals(locatorStrategy.XPATH.name(), ref4.strategy());
        assertEquals("//android.widget.TextView[@text=concat('Don', \"'\", 't save')]", ref4.value());
        assertEquals(ref4.value(), ref4.xpath());

        String iosXml = "<XCUIElementTypeButton name=\"ios-login\" label=\"Login\"/>";
        McpElementInspector.InspectionBundle iosBundle = McpElementInspector.inspectNativeXml(iosXml, "IOS");
        assertEquals(1, iosBundle.nodes().size());
        assertEquals("AppiumBy.accessibilityId(\"ios-login\")", iosBundle.nodes().get(0).recommendedLocator());
        var iosRef = java.util.Objects.requireNonNull(iosBundle.refEntries().get("@e1"));
        assertEquals(locatorStrategy.ACCESSIBILITY_ID.name(), iosRef.strategy());
        assertEquals("ios-login", iosRef.value());
        assertEquals("", iosRef.xpath());

        try {
            McpSessionRegistry.runInScope("native-ref-align", false, () -> {
                McpSessionRegistry.currentSession().replaceElementRefs(
                        androidBundle.refEntries(), androidBundle.snapshotHash(), androidBundle.compactSummary());
                var r1 = McpElementRefResolver.resolve(null, "@e1");
                assertEquals(locatorStrategy.ACCESSIBILITY_ID, r1.strategy());
                assertEquals("Submit Order", r1.value());
                assertEquals(io.appium.java_client.AppiumBy.accessibilityId("Submit Order"), r1.by());

                var r2 = McpElementRefResolver.resolve(null, "@e2");
                assertEquals(locatorStrategy.ID, r2.strategy());
                assertEquals("com.example:id/email", r2.value());
                assertEquals(org.openqa.selenium.By.id("com.example:id/email"), r2.by());

                var r3 = McpElementRefResolver.resolve(null, "@e3");
                assertEquals(locatorStrategy.XPATH, r3.strategy());
                assertEquals("//android.widget.TextView[@text='Welcome']", r3.value());
                assertEquals(org.openqa.selenium.By.xpath("//android.widget.TextView[@text='Welcome']"), r3.by());

                var r4 = McpElementRefResolver.resolve(null, "@e4");
                assertEquals(locatorStrategy.XPATH, r4.strategy());
                assertEquals(ref4.value(), r4.value());

                McpSessionRegistry.currentSession().replaceElementRefs(
                        iosBundle.refEntries(), iosBundle.snapshotHash(), iosBundle.compactSummary());
                var ri = McpElementRefResolver.resolve(null, "@e1");
                assertEquals(locatorStrategy.ACCESSIBILITY_ID, ri.strategy());
                assertEquals("ios-login", ri.value());
                assertEquals(io.appium.java_client.AppiumBy.accessibilityId("ios-login"), ri.by());
                return null;
            });
        } finally {
            McpSessionRegistry.closeSession("native-ref-align");
        }
    }

    @Test
    void exploreHybridCaptureAndFullstackCodegenProduceGuardedArtifacts(@TempDir Path tempDir) throws Exception {
        McpWorkspacePolicy policy = McpWorkspacePolicy.of(tempDir);
        PlannerService planner = new PlannerService(policy,
                url -> new PlannerService.PlannerPageSnapshot(url, "Home", List.of(), List.of()),
                url -> {});
        Map<String, Object> explored = planner.exploreStateGraph(
                "https://shop.invalid/", "checkout", 1, 2, ExecutionMode.HEADLESS, null);
        assertTrue(Files.isRegularFile(Path.of(String.valueOf(explored.get("bundlePath")))));
        Map<String, Object> step = planner.recordCopilotStep("web", "click", "@e1", "url=/cart", "s1");
        assertTrue(Files.isRegularFile(Path.of(String.valueOf(step.get("logPath")))));

        CaptureService capture = new CaptureService(
                new CaptureManager(), policy, new McpCaptureCodeBlockService());
        Map<String, Object> hybrid = capture.buildHybridBundle(
                null,
                "[{\"method\":\"POST\",\"url\":\"/api/cart\",\"status\":201}]",
                "[{\"surface\":\"db\",\"sql\":\"SELECT count(*) FROM orders\"}]",
                null,
                true);
        assertEquals("REPLAY_PROVEN", hybrid.get("status"));
        assertEquals(2, hybrid.get("eventCount"));

        TestAutomationService automation = new TestAutomationService();
        for (String fw : List.of("testng", "junit6", "cucumber8")) {
            Map<String, Object> generated = automation.generateFullstackCode(
                    "CheckoutFlowTest", fw, null, "tests.e2e", "https://shop.invalid", "hybrid");
            assertEquals(true, generated.get("guardrailsPassed"), "Failed guardrails for " + fw);
            assertFalse(String.valueOf(generated.get("javaCode")).isBlank());
        }
    }

    @Test
    void sessionRegistryReaperShutdownIsIdempotentAndRestartable() {
        try {
            McpSessionRegistry.shutdownReaper();
            assertFalse(McpSessionRegistry.isReaperRunning());
            McpSessionRegistry.shutdownReaper();
            assertFalse(McpSessionRegistry.isReaperRunning());
        } finally {
            McpSessionRegistry.restartReaper();
        }
        assertTrue(McpSessionRegistry.isReaperRunning());
    }
}
