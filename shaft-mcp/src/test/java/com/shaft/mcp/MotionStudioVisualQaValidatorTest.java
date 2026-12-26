package com.shaft.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class MotionStudioVisualQaValidatorTest {

    @Test
    void caliberSvgEnforcesZeroClsDualThemeAndNoLegacyHex() {
        String validSvg = "<svg xmlns=\"http://www.w3.org/2000/svg\" data-title=\"a>b\" viewBox=\"0, 0, .5e3, +310\">"
                + "<style>@media (prefers-color-scheme: light) { .bg { fill: #f8fafc; } }</style>"
                + "<text>only=1 ?onboarding=1</text></svg>";
        assertTrue(MotionStudioVisualQaValidator.validateCaliberSvg(validSvg).passed());

        String legacySvg = "<svg fill=\"#005596\"><script>alert(1)</script></svg>";
        var bad = MotionStudioVisualQaValidator.validateCaliberSvg(legacySvg);
        assertFalse(bad.passed());
        assertEquals(4, bad.violations().size());
        assertTrue(codes(bad.violations()).containsAll(List.of(
                "LEGACY_HEX_FORBIDDEN", "SVG_ZERO_CLS_VIEWBOX_MISSING", "SVG_DUAL_THEME_MISSING", "SVG_INLINE_SCRIPT_FORBIDDEN")));

        String overflow = "<svg viewBox=\"0 0 " + "9".repeat(400) + " 100\"><style>@media (prefers-color-scheme: dark){}</style></svg>";
        assertEquals(List.of("SVG_VIEWBOX_NON_POSITIVE"), codes(MotionStudioVisualQaValidator.validateCaliberSvg(overflow).violations()));

        for (String badVb : List.of("0 0 10 10,", "0 0 10f 10d", "0 0 0x1p2 10", "0 0 1e 10", "0 0 . 10", "0 0 10 10 5")) {
            String svg = "<svg viewBox=\"" + badVb + "\"><style>@media (prefers-color-scheme: dark){}</style></svg>";
            assertEquals(List.of("SVG_ZERO_CLS_VIEWBOX_MISSING"), codes(MotionStudioVisualQaValidator.validateCaliberSvg(svg).violations()), badVb);
        }
        assertTrue(MotionStudioVisualQaValidator.validateCaliberSvg(
                "<svg viewBox=\"0 0 10. 1e+2\"><style>@media (prefers-color-scheme: dark){}</style></svg>").passed());

        String spliced = "<svg vi<!-- -->ewBox=\"0 0 10 10\"><style>@media (pref<!-- -->ers-color-scheme: dark){}</style></svg>";
        assertTrue(codes(MotionStudioVisualQaValidator.validateCaliberSvg(spliced).violations())
                .containsAll(List.of("SVG_ZERO_CLS_VIEWBOX_MISSING", "SVG_DUAL_THEME_MISSING")));

        String attrQuoteComment = "<svg data-x=\"<!--\" viewBox=\"0 0 10 10\"><style>@media (prefers-color-scheme: dark){}</style>"
                + "<script>alert(1)</script><!-- --></svg>";
        assertEquals(List.of("SVG_INLINE_SCRIPT_FORBIDDEN"), codes(MotionStudioVisualQaValidator.validateCaliberSvg(attrQuoteComment).violations()));

        String nestedAttrVb = "<svg title=\"a viewBox='0 0 10 10'\"><style>@media (prefers-color-scheme: dark){}</style></svg>";
        assertEquals(List.of("SVG_ZERO_CLS_VIEWBOX_MISSING"), codes(MotionStudioVisualQaValidator.validateCaliberSvg(nestedAttrVb).violations()));

        String entityJs = "<svg viewBox=\"0 0 10 10\"><style>@media (prefers-color-scheme: dark){}</style>"
                + "<a href=\"&#106;ava&#x09;script:alert(1)\">&#99999999999999999;</a></svg>";
        assertEquals(List.of("SVG_INLINE_SCRIPT_FORBIDDEN"), codes(MotionStudioVisualQaValidator.validateCaliberSvg(entityJs).violations()));

        String rgb4 = "<svg viewBox=\"0 0 10 10\" fill=\"rgb(0 85 150)\"><style>@media (prefers-color-scheme: dark){}</style></svg>";
        assertEquals(List.of("LEGACY_HEX_FORBIDDEN"), codes(MotionStudioVisualQaValidator.validateCaliberSvg(rgb4).violations()));

        String mediaOutsideStyle = "<svg viewBox=\"0 0 10 10\"><text>@media (prefers-color-scheme: dark){}</text></svg>";
        assertEquals(List.of("SVG_DUAL_THEME_MISSING"), codes(MotionStudioVisualQaValidator.validateCaliberSvg(mediaOutsideStyle).violations()));

        String shaftSapphire = "<svg viewBox=\"0 0 10 10\" fill=\"#005596\"><style>@media (prefers-color-scheme: dark){}</style></svg>";
        assertTrue(MotionStudioVisualQaValidator.validateCaliberSvg(shaftSapphire, MotionStudioVisualQaValidator.BrandScope.SHAFT).passed());
        assertTrue(MotionStudioVisualQaValidator.validateCaliberSvg(shaftSapphire, MotionStudioVisualQaValidator.BrandScope.AUTOMATEST).passed());
        assertEquals(List.of("LEGACY_HEX_FORBIDDEN"),
                codes(MotionStudioVisualQaValidator.validateCaliberSvg(shaftSapphire, MotionStudioVisualQaValidator.BrandScope.CHAOS).violations()));
        assertEquals(List.of("LEGACY_HEX_FORBIDDEN"), codes(MotionStudioVisualQaValidator.validateCaliberSvg(shaftSapphire).violations()));
        @SuppressWarnings("NullAway")
        var nullScopeViolations = MotionStudioVisualQaValidator.validateCaliberSvg(shaftSapphire, null).violations();
        assertEquals(List.of("LEGACY_HEX_FORBIDDEN"), codes(nullScopeViolations));
        assertTrue(MotionStudioVisualQaValidator.validateCaliberSvg(rgb4, MotionStudioVisualQaValidator.BrandScope.SHAFT).passed());

        @SuppressWarnings("NullAway")
        boolean nullSvgPassed = MotionStudioVisualQaValidator.validateCaliberSvg(null).passed();
        assertFalse(nullSvgPassed);
    }

    @Test
    void lottiePayloadBlocksExpressionsAndUnicodeEscapesWithoutFalsePositives() {
        assertTrue(MotionStudioVisualQaValidator.validateLottiePayload(
                "{\"v\":\"5.13.0\",\"nm\":\"retrieval(v1)\",\"o\":{\"x\":[0.167]},\"layers\":[]}").passed());
        @SuppressWarnings("NullAway")
        boolean nullLottiePassed = MotionStudioVisualQaValidator.validateLottiePayload(null).passed();
        assertTrue(nullLottiePassed);
        assertTrue(MotionStudioVisualQaValidator.validateLottiePayload("{\"nm\":\"\\\\u0065val(1)\"}").passed());
        assertTrue(MotionStudioVisualQaValidator.validateLottiePayload("{\"nm\":\"\\u+078\"}").passed());

        var expr = MotionStudioVisualQaValidator.validateLottiePayload("{\"x\":\"var $bm_rt = 1;\"}");
        assertEquals(List.of("LOTTIE_EXPRESSION_FORBIDDEN", "LOTTIE_DYNAMIC_CODE_FORBIDDEN"), codes(expr.violations()));

        var unicodeBypass = MotionStudioVisualQaValidator.validateLottiePayload("{\"\\u0078\":\"\\u0065val(1)\"}");
        assertEquals(List.of("LOTTIE_EXPRESSION_FORBIDDEN", "LOTTIE_DYNAMIC_CODE_FORBIDDEN"), codes(unicodeBypass.violations()));

        assertEquals(List.of("LOTTIE_DYNAMIC_CODE_FORBIDDEN"),
                codes(MotionStudioVisualQaValidator.validateLottiePayload("{\"nm\":\"eval?.(1)\"}").violations()));
        assertEquals(List.of("LOTTIE_DYNAMIC_CODE_FORBIDDEN"),
                codes(MotionStudioVisualQaValidator.validateLottiePayload("{\"nm\":\"eval`1`\"}").violations()));
        assertEquals(List.of("LOTTIE_DYNAMIC_CODE_FORBIDDEN"),
                codes(MotionStudioVisualQaValidator.validateLottiePayload("{\"nm\":\"this[\\\"ev\\\"+\\\"al\\\"](1)\"}").violations()));
        assertEquals(List.of("LOTTIE_DYNAMIC_CODE_FORBIDDEN"),
                codes(MotionStudioVisualQaValidator.validateLottiePayload("{\"nm\":\"import('x')\"}").violations()));
        assertEquals(List.of("LOTTIE_DYNAMIC_CODE_FORBIDDEN"),
                codes(MotionStudioVisualQaValidator.validateLottiePayload("{\"nm\":\"setTimeout(1)\"}").violations()));
    }

    @Test
    void webGlTelemetryCatchesLeaksBoundariesAndNonFiniteBudgets() {
        assertTrue(MotionStudioVisualQaValidator.validateWebGlAndMediaTelemetry(16.67, 16.67, 4, 0, -20.0, 20.0).passed());
        var bad = MotionStudioVisualQaValidator.validateWebGlAndMediaTelemetry(24.5, 16.67, 5, -1, 45.0, 20.0);
        assertEquals(List.of(
                "WEBGL_FRAME_BUDGET_INVALID", "WEBGL_CONTEXT_CAP_INVALID", "THREE_DISPOSAL_LEAK", "MEDIA_AV_SYNC_DRIFT"),
                codes(bad.violations()));

        assertFalse(MotionStudioVisualQaValidator.validateWebGlAndMediaTelemetry(0.0, 0.0, 1, 0, 0.0, 20.0).passed());
        assertFalse(MotionStudioVisualQaValidator.validateWebGlAndMediaTelemetry(-1.0, 16.67, 1, 0, 0.0, 20.0).passed());
        assertFalse(MotionStudioVisualQaValidator.validateWebGlAndMediaTelemetry(10.0, Double.NaN, 1, 0, 0.0, 20.0).passed());
        assertFalse(MotionStudioVisualQaValidator.validateWebGlAndMediaTelemetry(10.0, 16.67, -1, 0, Double.POSITIVE_INFINITY, 20.0).passed());
        assertFalse(MotionStudioVisualQaValidator.validateWebGlAndMediaTelemetry(10.0, 16.67, 1, 0, 0.0, -1.0).passed());
    }

    private static List<String> codes(List<String> violations) {
        return violations.stream().map(v -> v.split(":", 2)[0]).toList();
    }
}
