package com.shaft.validation.web.seo;

import com.shaft.gui.internal.visual.som.ZeroMutationDualSomRenderer;
import com.shaft.tools.io.internal.VaultTraceRedactor;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;

public class SeoQuerySomVaultUnitTest {

    @Test
    public void validatesSeoGeoDirectivesAndFailsBadCanonicalNoIndexAndJsonLd() {
        Assert.assertTrue(DomSeoGeoValidator.auditScript().contains("querySelectorAll('meta[name=\"robots\" i]')"));
        DomSeoGeoValidator.SeoSnapshot clean = new DomSeoGeoValidator.SeoSnapshot(
                "https://example.org/docs",
                "https://example.org/docs",
                "index, follow",
                List.of("{\"@context\":\"https://schema.org\",\"@type\":\"TechArticle\"}"),
                Map.of("og:title", "SHAFT Docs", "og:description", "Unified test automation"),
                Map.of("en", "https://example.org/docs", "ar-EG", "https://example.org/ar/docs", "x-default", "https://example.org/docs"));
        Assert.assertTrue(DomSeoGeoValidator.evaluate(clean, DomSeoGeoValidator.SeoPolicy.strictProduction()).passed());

        DomSeoGeoValidator.SeoSnapshot brokenJsonLdAndHost = new DomSeoGeoValidator.SeoSnapshot(
                "https://example.org/docs",
                "https://",
                "index, noindex",
                List.of("{\"@context\":\"https://schema.org\",\"@type\":BROKEN}"),
                Map.of("og:title", "T", "og:description", "D"),
                Map.of("en", "ftp://example.org/docs"));
        DomSeoGeoValidator.SeoVerdict badStrict = DomSeoGeoValidator.evaluate(brokenJsonLdAndHost, null);
        Assert.assertFalse(badStrict.passed());
        Assert.assertTrue(badStrict.violations().stream().anyMatch(v -> v.contains("JSON-LD")));
        Assert.assertTrue(badStrict.violations().stream().anyMatch(v -> v.contains("canonical")));
        Assert.assertTrue(badStrict.violations().stream().anyMatch(v -> v.contains("hreflang")));

        DomSeoGeoValidator.SeoSnapshot broken = new DomSeoGeoValidator.SeoSnapshot(
                "https://example.org/docs",
                "/relative-only",
                "noindex, nofollow",
                List.of("{not valid json-ld}"),
                Map.of(),
                Map.of("bad_lang!", "/relative"));
        DomSeoGeoValidator.SeoVerdict bad = DomSeoGeoValidator.evaluate(broken, null);
        Assert.assertFalse(bad.passed());
        Assert.assertTrue(bad.violations().stream().anyMatch(v -> v.contains("noindex")));
        Assert.assertTrue(bad.violations().stream().anyMatch(v -> v.contains("canonical")));
        Assert.assertTrue(bad.violations().stream().anyMatch(v -> v.contains("JSON-LD")));
        Assert.assertTrue(bad.violations().stream().anyMatch(v -> v.contains("og:title")));
        Assert.assertTrue(bad.violations().stream().anyMatch(v -> v.contains("hreflang")));
        Assert.assertFalse(DomSeoGeoValidator.evaluate(null, null).passed());

        DomSeoGeoValidator.SeoSnapshot noLd = new DomSeoGeoValidator.SeoSnapshot(
                "https://example.org", "https://example.org", "index", List.of(),
                Map.of("og:title", "T", "og:description", "D"), Map.of());
        Assert.assertFalse(DomSeoGeoValidator.evaluate(noLd, DomSeoGeoValidator.SeoPolicy.strictProduction()).passed());

        DomSeoGeoValidator.SeoSnapshot validComplexLd = new DomSeoGeoValidator.SeoSnapshot(
                "https://example.org", "https://example.org", "index",
                List.of("{\"@context\":{\"@vocab\":\"https://schema.org\"},\"@type\":[\"TechArticle\",\"HowTo\"]}"),
                Map.of("og:title", "T", "og:description", "D"), Map.of());
        Assert.assertTrue(DomSeoGeoValidator.evaluate(validComplexLd, DomSeoGeoValidator.SeoPolicy.strictProduction()).passed());

        for (String invalidLd : List.of(
                "{\"@context\":\"\",\"@type\":\"Article\"}",
                "{\"@context\":[],\"@type\":\"Article\"}",
                "{\"@context\":{},\"@type\":\"Article\"}",
                "{\"@context\":\"https://schema.org\",\"@type\":\"\"}",
                "{\"@context\":\"https://schema.org\",\"@type\":[\"Article\",\" \"]}",
                "{\"@context\":\"https://schema.org\",\"@type\":123}")) {
            DomSeoGeoValidator.SeoSnapshot badShape = new DomSeoGeoValidator.SeoSnapshot(
                    "https://example.org", "https://example.org", "index",
                    List.of(invalidLd), Map.of("og:title", "T", "og:description", "D"), Map.of());
            Assert.assertFalse(
                    DomSeoGeoValidator.evaluate(badShape, DomSeoGeoValidator.SeoPolicy.strictProduction()).passed(),
                    "Expected invalid JSON-LD to fail: " + invalidLd);
        }
    }

    @Test
    public void detectsRenderQueryBudgetAndNPlusOneOverflow() {
        List<NetworkQueryBudgetGuard.RequestCall> okCalls = List.of(
                new NetworkQueryBudgetGuard.RequestCall("GET", "/api/user?id=1"),
                new NetworkQueryBudgetGuard.RequestCall("POST", "/graphql"));
        NetworkQueryBudgetGuard.BudgetVerdict ok = NetworkQueryBudgetGuard.evaluate(okCalls, 5, 2);
        Assert.assertTrue(ok.passed());
        Assert.assertEquals(ok.totalRequests(), 2);
        Assert.assertEquals(ok.maxObservedDuplicates(), 1);

        List<NetworkQueryBudgetGuard.RequestCall> nPlusOne = List.of(
                new NetworkQueryBudgetGuard.RequestCall("GET", "/api/item?id=1"),
                new NetworkQueryBudgetGuard.RequestCall("GET", "/api/item?id=2"),
                new NetworkQueryBudgetGuard.RequestCall("GET", "/api/item?id=3"),
                new NetworkQueryBudgetGuard.RequestCall("GET", "/api/item?id=4"));
        NetworkQueryBudgetGuard.BudgetVerdict fail = NetworkQueryBudgetGuard.evaluate(nPlusOne, 3, 2);
        Assert.assertFalse(fail.passed());
        Assert.assertEquals(fail.maxObservedDuplicates(), 4);
        Assert.assertEquals(fail.violations().size(), 2);

        List<NetworkQueryBudgetGuard.RequestCall> mixedCaseWithNull = java.util.Arrays.asList(
                new NetworkQueryBudgetGuard.RequestCall("get", "/api/item?a=1"),
                new NetworkQueryBudgetGuard.RequestCall("GET", "/api/item?a=2"),
                null);
        NetworkQueryBudgetGuard.BudgetVerdict normalized = NetworkQueryBudgetGuard.evaluate(mixedCaseWithNull, 2, 1);
        Assert.assertFalse(normalized.passed());
        Assert.assertEquals(normalized.totalRequests(), 2);
        Assert.assertEquals(normalized.maxObservedDuplicates(), 2);

        IllegalArgumentException badArg = Assert.expectThrows(
                IllegalArgumentException.class,
                () -> NetworkQueryBudgetGuard.evaluate(okCalls, -1, 1));
        Assert.assertTrue(badArg.getMessage().contains("maxRequests"));
    }

    @Test
    public void rendersDualSomWithRedactionAndSparseGridAndRedactsVaultSecrets() {
        BufferedImage frame = new BufferedImage(120, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = frame.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 120, 120);
        g.dispose();

        ZeroMutationDualSomRenderer.SomRenderResult sparse = ZeroMutationDualSomRenderer.render(
                frame,
                List.of(
                        new ZeroMutationDualSomRenderer.BoundingMark(1, 10, 10, 40, 20, false),
                        new ZeroMutationDualSomRenderer.BoundingMark(2, 60, 60, 40, 20, true)),
                3);
        Assert.assertEquals(sparse.paintedMarks(), 1);
        Assert.assertEquals(sparse.redactedBoxes(), 1);
        Assert.assertTrue(sparse.gridFallbackApplied());
        Assert.assertEquals(sparse.image().getRGB(70, 70) & 0x00FFFFFF, 0x00335C);
        Assert.assertEquals(frame.getRGB(70, 70) & 0x00FFFFFF, 0xFFFFFF);

        ZeroMutationDualSomRenderer.SomRenderResult offscreenSkipped = ZeroMutationDualSomRenderer.render(
                frame,
                List.of(
                        new ZeroMutationDualSomRenderer.BoundingMark(1, 5, 5, 20, 20, false),
                        new ZeroMutationDualSomRenderer.BoundingMark(2, 30, 5, 20, 20, false),
                        new ZeroMutationDualSomRenderer.BoundingMark(3, 500, 500, 20, 20, false),
                        new ZeroMutationDualSomRenderer.BoundingMark(4, -50, -50, 20, 20, true)),
                2);
        Assert.assertEquals(offscreenSkipped.paintedMarks(), 2);
        Assert.assertEquals(offscreenSkipped.redactedBoxes(), 0);
        Assert.assertFalse(offscreenSkipped.gridFallbackApplied());

        ZeroMutationDualSomRenderer.SomRenderResult hugeOverflowClamped = ZeroMutationDualSomRenderer.render(
                frame,
                List.of(new ZeroMutationDualSomRenderer.BoundingMark(1, 10, 10, Integer.MAX_VALUE, Integer.MAX_VALUE, false)),
                1);
        Assert.assertEquals(hugeOverflowClamped.paintedMarks(), 1);

        String raw = "<html>token=MyVaultSecret999 Authorization: Bearer tok_REAL_SECRET Basic dXNlcjpwYXNz "
                + "Bearer mySecret!tail99 key2=sk-1234567890$TAIL99 gkey=AIza1234567890/tail99 "
                + "Cookie: sid=secretCookie123\n key=AIzaSyTest1234567890 gh=ghp_123456789012345678901234 aws=AKIAIOSFODNN7EXAMPLE</html>";
        String redacted = VaultTraceRedactor.redact(
                raw, List.of("MyVaultSecret999", "tok", "mySecret", "Secret!tail", "vault", "a"));
        Assert.assertFalse(redacted.contains("MyVaultSecret999"));
        Assert.assertFalse(redacted.contains("tok_REAL_SECRET"));
        Assert.assertFalse(redacted.contains("dXNlcjpwYXNz"));
        Assert.assertFalse(redacted.contains("mySecret"));
        Assert.assertFalse(redacted.contains("!tail99"));
        Assert.assertFalse(redacted.contains("$TAIL99"));
        Assert.assertFalse(redacted.contains("/tail99"));
        Assert.assertFalse(redacted.contains("secretCookie123"));
        Assert.assertFalse(redacted.contains("AIzaSyTest1234567890"));
        Assert.assertFalse(redacted.contains("ghp_123456789012345678901234"));
        Assert.assertFalse(redacted.contains("AKIAIOSFODNN7EXAMPLE"));
        Assert.assertFalse(redacted.contains("[vault:[vault:"));
        Assert.assertTrue(redacted.contains(VaultTraceRedactor.vaultToken("MyVaultSecret999")));
        String caseCheck = VaultTraceRedactor.redact(
                "safeLower=akia1234567890123456 lowerSecret=myuppersecret999", List.of("MyUpperSecret999"));
        Assert.assertTrue(caseCheck.contains("safeLower=akia1234567890123456"));
        Assert.assertTrue(caseCheck.contains("lowerSecret=myuppersecret999"));
        Assert.assertEquals(caseCheck, "safeLower=akia1234567890123456 lowerSecret=myuppersecret999");
        Assert.assertEquals(VaultTraceRedactor.redact(null, List.of("x")), "");
    }
}
