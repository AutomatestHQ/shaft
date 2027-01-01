package com.shaft.mcp.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.governance.UiUx101VisualAndSemanticReadinessOracle.AuditReport;
import com.shaft.mcp.governance.UiUx101VisualAndSemanticReadinessOracle.SurfaceProbe;
import java.util.List;
import org.junit.jupiter.api.Test;

/** JUnit 5 tests for {@link UiUx101VisualAndSemanticReadinessOracle}. */
class UiUx101VisualAndSemanticReadinessOracleTest {

    private static final String VALID_BLURHASH = "L" + "0".repeat(27);

    private static SurfaceProbe compliantProbe() {
        return new SurfaceProbe(
                "https://docs.automatest.org/img/social-card.png",
                1200,
                630,
                "SHAFT UI/UX 101 Readiness Oracle",
                "summary_large_image",
                true,
                true,
                true,
                1600,
                800,
                2.0,
                "Run verification",
                "Image lacks width/height; declare intrinsic aspect-ratio.",
                0.12,
                8,
                44.0,
                4.8,
                "Optical center aligns asymmetric play glyphs",
                VALID_BLURHASH,
                true,
                0.0,
                true,
                ".tile { background: var(--surface-card); color: var(--ink-on-tint); }",
                "#CD004A",
                "#FFE3EA");
    }

    @Test
    void verifiesWcagContrastTrapOpticalCentroidAndBlurHashValidation() {
        double rawBentoRatio = UiUx101VisualAndSemanticReadinessOracle.wcagContrastRatio("#F31B5C", "#FFE3EA");
        assertTrue(rawBentoRatio > 3.35 && rawBentoRatio < 3.45);
        double remediatedRatio = UiUx101VisualAndSemanticReadinessOracle.wcagContrastRatio("#CD004A", "#FFE3EA");
        assertTrue(remediatedRatio >= 4.5);
        assertEquals(0.0, UiUx101VisualAndSemanticReadinessOracle.srgbRelativeLuminance("000000"), 1e-9);
        assertEquals(1.0, UiUx101VisualAndSemanticReadinessOracle.srgbRelativeLuminance("#FFFFFF"), 1e-9);
        assertThrows(IllegalArgumentException.class,
                () -> UiUx101VisualAndSemanticReadinessOracle.srgbRelativeLuminance("#FFF"));
        assertThrows(IllegalArgumentException.class,
                () -> UiUx101VisualAndSemanticReadinessOracle.srgbRelativeLuminance("#+10000"));

        double nudge = UiUx101VisualAndSemanticReadinessOracle.playTriangleOpticalNudgePx(48.0, 0.5);
        assertEquals(4.0, nudge, 1e-6);
        assertThrows(IllegalArgumentException.class,
                () -> UiUx101VisualAndSemanticReadinessOracle.playTriangleOpticalNudgePx(0.0, 0.5));
        assertThrows(IllegalArgumentException.class,
                () -> UiUx101VisualAndSemanticReadinessOracle.playTriangleOpticalNudgePx(48.0, -0.5));
        assertThrows(IllegalArgumentException.class,
                () -> UiUx101VisualAndSemanticReadinessOracle.playTriangleOpticalNudgePx(Double.NaN, 0.5));
        assertThrows(IllegalArgumentException.class,
                () -> UiUx101VisualAndSemanticReadinessOracle.playTriangleOpticalNudgePx(48.0, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> UiUx101VisualAndSemanticReadinessOracle.playTriangleOpticalNudgePx(Double.MAX_VALUE, 10.0));
        // assert-justified: NullAway statically forbids literal null on @NonNull params; assert invalid hex & boundary instead
        assertThrows(IllegalArgumentException.class,
                () -> UiUx101VisualAndSemanticReadinessOracle.srgbRelativeLuminance("#GGGGGG"));
        assertTrue(UiUx101VisualAndSemanticReadinessOracle.wcagContrastRatio("#000000", "#FFFFFF") > 20.9);

        assertTrue(UiUx101VisualAndSemanticReadinessOracle.isValidBase83BlurHash(VALID_BLURHASH));
        assertTrue(UiUx101VisualAndSemanticReadinessOracle.isValidBase83BlurHash("000000"));
        assertTrue(UiUx101VisualAndSemanticReadinessOracle.isValidBase83BlurHash("|" + "0".repeat(165)));
        assertFalse(UiUx101VisualAndSemanticReadinessOracle.isValidBase83BlurHash("}" + "0".repeat(165)));
        assertFalse(UiUx101VisualAndSemanticReadinessOracle.isValidBase83BlurHash(null));
        assertFalse(UiUx101VisualAndSemanticReadinessOracle.isValidBase83BlurHash("short"));
        assertFalse(UiUx101VisualAndSemanticReadinessOracle.isValidBase83BlurHash("L" + " ".repeat(27)));
        assertFalse(UiUx101VisualAndSemanticReadinessOracle.isValidBase83BlurHash("~" + "0".repeat(27)));
        assertFalse(UiUx101VisualAndSemanticReadinessOracle.isValidBase83BlurHash("L" + "0".repeat(20)));
    }

    @Test
    void passesAllTenPrimitivesOnCompliantProbeAndFailsAllTenOnBrokenProbe() {
        AuditReport okReport = UiUx101VisualAndSemanticReadinessOracle.evaluate(compliantProbe());
        assertTrue(okReport.passed());
        assertEquals(10, okReport.passedPrimitives());
        assertTrue(okReport.failedCodes().isEmpty());
        assertTrue(okReport.contrastRatio() >= 4.5);
        assertThrows(UnsupportedOperationException.class, () -> okReport.failedCodes().add("X"));

        SurfaceProbe broken = new SurfaceProbe(
                "http://insecure.example/og.png",
                800,
                400,
                "",
                "summary",
                false,
                false,
                false,
                400,
                400,
                2.0,
                "Submit",
                "Error",
                2.2,
                3,
                24.0,
                1.5,
                "Welcome to our generic portal",
                "invalid",
                false,
                0.18,
                false,
                ".tile { color: #F31B5C; }",
                "#F31B5C",
                "#FFE3EA");
        AuditReport failReport = UiUx101VisualAndSemanticReadinessOracle.evaluate(broken);
        assertFalse(failReport.passed());
        assertEquals(0, failReport.passedPrimitives());
        assertEquals(List.of("OG01", "GZ02", "HD03", "MC04", "OC05", "AF06", "FL07", "BH08", "LS09", "ST10"),
                failReport.failedCodes());
    }

    @Test
    void catchesNullableEdgeCasesAndNumericBoundsPerPrimitive() {
        SurfaceProbe nullFields = new SurfaceProbe(
                null,
                1200,
                630,
                null,
                null,
                true,
                false,
                true,
                1600,
                0,
                Double.NaN,
                null,
                null,
                -0.1,
                8,
                40.0,
                2.9,
                null,
                VALID_BLURHASH,
                false,
                -0.01,
                true,
                null,
                "#CD004A",
                "#FFE3EA");
        AuditReport nullReport = UiUx101VisualAndSemanticReadinessOracle.evaluate(nullFields);
        assertEquals(List.of("OG01", "GZ02", "HD03", "MC04", "OC05", "AF06", "FL07", "BH08", "LS09", "ST10"),
                nullReport.failedCodes());

        SurfaceProbe subtleFails = new SurfaceProbe(
                "https://docs.automatest.org/img/social-card.png",
                1200,
                630,
                "A".repeat(61),
                "summary_large_image",
                true,
                true,
                true,
                1200,
                800,
                2.0,
                "Learn More",
                "Three word error",
                Double.NaN,
                8,
                39.0,
                3.0,
                "   ",
                VALID_BLURHASH,
                true,
                0.0,
                false,
                ".tile { color: var(--primitive-pink-500); }",
                "#CD004A",
                "#FFE3EA");
        AuditReport subtleReport = UiUx101VisualAndSemanticReadinessOracle.evaluate(subtleFails);
        assertEquals(List.of("OG01", "HD03", "MC04", "OC05", "AF06", "FL07", "LS09", "ST10"),
                subtleReport.failedCodes());

        SurfaceProbe singleWordCta = new SurfaceProbe(
                "https://docs.automatest.org/img/social-card.png",
                1200,
                630,
                "Valid title",
                "summary_large_image",
                true,
                true,
                true,
                1600,
                800,
                3.0,
                "Deploy",
                "Image lacks width/height; declare intrinsic aspect-ratio.",
                0.5,
                8,
                40.0,
                3.0,
                "Clear value-first heading",
                VALID_BLURHASH,
                true,
                0.0001,
                true,
                ".tile { color: var(--ink-on-tint); }",
                "#CD004A",
                "#FFE3EA");
        AuditReport singleWordReport = UiUx101VisualAndSemanticReadinessOracle.evaluate(singleWordCta);
        assertEquals(List.of("MC04"), singleWordReport.failedCodes());
    }

    @Test
    void exercisesSingleAxisGuardsWithoutShortCircuitMasking() {
        SurfaceProbe base = compliantProbe();

        // OG01 individual failures: bare scheme, whitespace, hostless, SSRF loopback, malformed URI, bad width/height, null/blank title, wrong card
        assertEquals(List.of("OG01"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                "https://", base.ogWidth(), base.ogHeight(), base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("OG01"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                "https://localhost/og.png", base.ogWidth(), base.ogHeight(), base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("OG01"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                "https://[invalid-uri", base.ogWidth(), base.ogHeight(), base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("OG01"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                "https://docs.automatest.org/bad url.png", base.ogWidth(), base.ogHeight(), base.ogTitle(),
                base.twitterCard(), true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("OG01"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1199, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("OG01"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 629, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("OG01"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, null, base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("OG01"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, "   ", base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("OG01"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), "summary",
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());

        // HD03 non-finite and non-positive DPR with positive clientWidth
        assertEquals(List.of("HD03"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, Double.NaN, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("HD03"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, -1.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());

        // MC04 individual failures: null error, blank CTA, multi-space vague CTA, blank error, short error
        assertEquals(List.of("MC04"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, "Run audit", null,
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("MC04"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, "   ", base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("MC04"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, "Click   here", base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("MC04"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, "Run audit", "   ",
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("MC04"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, "Run audit", "Too short error",
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());

        // AF06 non-finite hit target & focus ring, FL07 multi-space boilerplate, LS09 NaN CLS, ST10 uppercase RGB & contrast-only fail
        assertEquals(List.of("AF06"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, Double.NaN, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("AF06"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, Double.NaN, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("FL07"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, "Welcome   to   the dashboard", VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("FL07"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, "Welcome to", VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("LS09"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, Double.NaN, true,
                base.componentCssRule(), base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("ST10"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                "   ", base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("ST10"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                ".tile { color: RGB(255, 0, 0); }", base.fgHex(), base.bgHex())).failedCodes());
        assertEquals(List.of("ST10"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                ".tile { color: oklch(0.62 0.24 13); }", base.fgHex(), base.bgHex())).failedCodes());
        assertTrue(UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                "#cafe { color: var(--ink-on-tint); }", base.fgHex(), base.bgHex())).passed());
        assertEquals(List.of("ST10"), UiUx101VisualAndSemanticReadinessOracle.evaluate(new SurfaceProbe(
                base.ogImageUrl(), 1200, 630, base.ogTitle(), base.twitterCard(),
                true, true, true, 1600, 800, 2.0, base.primaryCtaLabel(), base.errorMicrocopy(),
                0.1, 8, 44.0, 4.8, base.heroHeading(), VALID_BLURHASH, true, 0.0, true,
                base.componentCssRule(), "#F31B5C", "#FFE3EA")).failedCodes());
    }
}
