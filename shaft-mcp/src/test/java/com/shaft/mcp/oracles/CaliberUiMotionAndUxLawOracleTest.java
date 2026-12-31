package com.shaft.mcp.oracles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shaft.mcp.oracles.CaliberUiMotionAndUxLawOracle.AuditResult;
import com.shaft.mcp.oracles.CaliberUiMotionAndUxLawOracle.ControlBox;
import com.shaft.mcp.oracles.CaliberUiMotionAndUxLawOracle.MotionTelemetry;
import com.shaft.mcp.oracles.CaliberUiMotionAndUxLawOracle.Platform;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CaliberUiMotionAndUxLawOracleTest {

    private static Path resolveReportCssPath() {
        Path fromModule = Path.of("../shaft-engine/src/main/resources/report-templates/caliber-v21-report-components.css");
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        return Path.of("shaft-engine/src/main/resources/report-templates/caliber-v21-report-components.css");
    }

    @Test
    void verifiesShippedCaliberV21ReportStylesheetPassesAllOracleRules() throws IOException {
        String css = Files.readString(resolveReportCssPath(), StandardCharsets.UTF_8);
        AuditResult result = CaliberUiMotionAndUxLawOracle.auditCssAndBundle(css, true);
        assertTrue(result.passed(), () -> "Unexpected CSS violations: " + result.violations());
        assertTrue(css.contains("--caliber-focus-ring: #38BDF8;"));
        assertTrue(css.contains("--caliber-link: #38BDF8;"));
        assertFalse(css.contains("#60A5FA"));
        int mobileIdx = css.indexOf("@media (max-width: 375px)");
        assertTrue(mobileIdx >= 0);
        String mobileBlock = css.substring(mobileIdx, css.indexOf("@media (prefers-reduced-motion: reduce)", mobileIdx));
        assertTrue(mobileBlock.contains("gap: var(--caliber-destructive-gap);"));
        assertFalse(mobileBlock.contains("gap: 8px;"));
        assertEquals(10, CaliberUiMotionAndUxLawOracle.STANDARD_MOTION_LAWS.size());
        assertEquals("caliber-v1", CaliberUiMotionAndUxLawOracle.DESIGN_SYSTEM_GEOMETRY);
        for (String component : CaliberUiMotionAndUxLawOracle.CALIBER_KIT_COMPONENTS) {
            String kebab = component.replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
            assertTrue(css.contains("." + kebab), "Missing stylesheet selector for " + component);
        }
    }

    @Test
    void computesRubberBandAndConcentricRadiiWithoutOverflow() {
        double pos = CaliberUiMotionAndUxLawOracle.rubberBandDisplacement(100.0, 400.0);
        double neg = CaliberUiMotionAndUxLawOracle.rubberBandDisplacement(-100.0, 400.0);
        assertTrue(pos > 0.0 && pos < 100.0);
        assertEquals(-pos, neg, 1e-9);
        assertTrue(Double.isFinite(CaliberUiMotionAndUxLawOracle.rubberBandDisplacement(1e308, 1e308)));
        assertEquals(0.0, CaliberUiMotionAndUxLawOracle.rubberBandDisplacement(0.0, 400.0));
        assertEquals(0.0, CaliberUiMotionAndUxLawOracle.rubberBandDisplacement(10.0, 0.0));
        assertEquals(0.0, CaliberUiMotionAndUxLawOracle.rubberBandDisplacement(Double.NaN, 400.0));
        assertEquals(0.0, CaliberUiMotionAndUxLawOracle.rubberBandDisplacement(10.0, Double.POSITIVE_INFINITY));

        assertEquals(24.0, CaliberUiMotionAndUxLawOracle.concentricOuterRadius(8.0, 16.0));
        assertThrows(IllegalArgumentException.class, () -> CaliberUiMotionAndUxLawOracle.concentricOuterRadius(-1.0, 8.0));
        assertThrows(IllegalArgumentException.class, () -> CaliberUiMotionAndUxLawOracle.concentricOuterRadius(8.0, -1.0));
        assertThrows(IllegalArgumentException.class, () -> CaliberUiMotionAndUxLawOracle.concentricOuterRadius(Double.NaN, 8.0));
        assertThrows(IllegalArgumentException.class, () -> CaliberUiMotionAndUxLawOracle.concentricOuterRadius(8.0, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new AuditResult(true, List.of("ERR")));
    }

    @Test
    void evaluatesFittsHickNullSafetyAndDestructiveAdjacency() {
        assertTrue(CaliberUiMotionAndUxLawOracle.evaluateFittsAndHick(null).passed());
        assertTrue(CaliberUiMotionAndUxLawOracle.evaluateFittsAndHick(List.of()).passed());

        assertEquals(40.0, Platform.WEB.minHitTarget());
        assertEquals(48.0, Platform.ANDROID.minHitTarget());
        assertEquals(44.0, Platform.IOS.minHitTarget());
        assertEquals(36.0, Platform.DESKTOP.minHitTarget());

        List<ControlBox> valid = List.of(
                new ControlBox("save", Platform.WEB, 40.0, 40.0, true, false, 0.0),
                new ControlBox("delete", Platform.ANDROID, 48.0, 48.0, false, true, 16.0),
                new ControlBox("lonely-del", Platform.ANDROID, 48.0, 48.0, false, true, Double.POSITIVE_INFINITY),
                new ControlBox("cancel", Platform.IOS, 44.0, 44.0, false, false, 8.0),
                new ControlBox("help", Platform.DESKTOP, 36.0, 36.0, false, false, 4.0));
        assertTrue(CaliberUiMotionAndUxLawOracle.evaluateFittsAndHick(valid).passed());

        List<ControlBox> invalid = Arrays.asList(
                null,
                new ControlBox("no-plat", null, 40.0, 40.0, false, false, 0.0),
                new ControlBox("tiny-w", Platform.WEB, 32.0, 40.0, true, false, 0.0),
                new ControlBox("tiny-h", Platform.ANDROID, 48.0, 40.0, true, false, 0.0),
                new ControlBox("nan", Platform.IOS, Double.NaN, 44.0, false, false, 0.0),
                new ControlBox("nan-h", Platform.IOS, 44.0, Double.NaN, false, false, 0.0),
                new ControlBox("close-del", Platform.DESKTOP, 36.0, 36.0, false, true, 8.0),
                new ControlBox("nan-del", Platform.DESKTOP, 36.0, 36.0, false, true, Double.NaN));
        AuditResult result = CaliberUiMotionAndUxLawOracle.evaluateFittsAndHick(invalid);
        assertFalse(result.passed());
        assertEquals(List.of(
                "CONTROL_BOX_NULL",
                "FITTS_PLATFORM_MISSING:no-plat",
                "FITTS_TARGET_TOO_SMALL:tiny-w",
                "FITTS_TARGET_TOO_SMALL:tiny-h",
                "FITTS_TARGET_TOO_SMALL:nan",
                "FITTS_TARGET_TOO_SMALL:nan-h",
                "DESTRUCTIVE_ADJACENCY:close-del",
                "DESTRUCTIVE_ADJACENCY:nan-del",
                "HICKS_MULTIPLE_PRIMARY_CTAS"), result.violations());
    }

    @Test
    void evaluatesDohertyClsAndDurationGates() {
        assertFalse(CaliberUiMotionAndUxLawOracle.evaluateDohertyAndMotion(null).passed());
        assertTrue(CaliberUiMotionAndUxLawOracle.evaluateDohertyAndMotion(
                new MotionTelemetry(80.0, 220.0, 0.0, false, false, 220.0)).passed());
        assertTrue(CaliberUiMotionAndUxLawOracle.evaluateDohertyAndMotion(
                new MotionTelemetry(0.0, 0.0, 0.0, true, false, 0.0)).passed());
        assertTrue(CaliberUiMotionAndUxLawOracle.evaluateDohertyAndMotion(
                new MotionTelemetry(0.0, 0.0, 0.0, false, true, 0.0)).passed());

        AuditResult badAll = CaliberUiMotionAndUxLawOracle.evaluateDohertyAndMotion(
                new MotionTelemetry(120.0, 450.0, 0.02, true, false, 150.0));
        assertEquals(List.of(
                "DOHERTY_FEEDBACK_EXCEEDED",
                "DOHERTY_SETTLE_EXCEEDED",
                "CLS_NON_ZERO",
                "FREQUENCY_ZERO_GATE_VIOLATION"), badAll.violations());

        AuditResult badNan = CaliberUiMotionAndUxLawOracle.evaluateDohertyAndMotion(
                new MotionTelemetry(Double.NaN, -1.0, Double.NaN, false, true, Double.NaN));
        assertEquals(4, badNan.violations().size());

        AuditResult badNegFeedback = CaliberUiMotionAndUxLawOracle.evaluateDohertyAndMotion(
                new MotionTelemetry(-5.0, Double.NaN, -0.1, false, false, 500.0));
        assertEquals(List.of(
                "DOHERTY_FEEDBACK_EXCEEDED",
                "DOHERTY_SETTLE_EXCEEDED",
                "CLS_NON_ZERO",
                "MOTION_DURATION_INVALID"), badNegFeedback.violations());

        assertTrue(CaliberUiMotionAndUxLawOracle.evaluateDohertyAndMotion(
                new MotionTelemetry(10.0, 100.0, 0.0, false, false, Double.NaN))
                .violations().contains("MOTION_DURATION_INVALID"));
    }

    @Test
    void catchesCssBypassesAndRunsInLinearTime() {
        assertEquals(List.of("CSS_EMPTY"), CaliberUiMotionAndUxLawOracle.auditCssAndBundle(null, false).violations());
        assertEquals(List.of("CSS_EMPTY"), CaliberUiMotionAndUxLawOracle.auditCssAndBundle("   ", false).violations());

        String huge = "a".repeat(65537);
        assertEquals(List.of("CSS_BUDGET_EXCEEDED"),
                CaliberUiMotionAndUxLawOracle.auditCssAndBundle(huge, false).violations());

        String badCss = "/* \u2014 dialkit __caliber_tuner__ impeccable.style #F2F7FC #FFB547 #C4162A #526378 #484848 */\n"
                + ".btn:hover { color: rgb(82, 99, 120); height: 100vh; margin-left: 4px; transition: all 0ms/*c*/width 200ms; transform: scaleX(0); }\n";
        AuditResult bad = CaliberUiMotionAndUxLawOracle.auditCssAndBundle(badCss, true);
        assertFalse(bad.passed());
        List<String> v = bad.violations();
        assertTrue(v.contains("LEGACY_SURFACE_TOKEN_FORBIDDEN:#f2f7fc"));
        assertTrue(v.contains("LEGACY_SURFACE_TOKEN_FORBIDDEN:#ffb547"));
        assertTrue(v.contains("LEGACY_SURFACE_TOKEN_FORBIDDEN:#c4162a"));
        assertTrue(v.contains("LEGACY_SURFACE_TOKEN_FORBIDDEN:#526378"));
        assertTrue(v.contains("LEGACY_SURFACE_TOKEN_FORBIDDEN:#484848"));
        assertTrue(v.contains("LEGACY_SURFACE_TOKEN_FORBIDDEN:rgb"));
        assertTrue(v.contains("DIALKIT_OR_TELEMETRY_PROD_STRIP:dialkit"));
        assertTrue(v.contains("DIALKIT_OR_TELEMETRY_PROD_STRIP:__caliber_tuner__"));
        assertTrue(v.contains("DIALKIT_OR_TELEMETRY_PROD_STRIP:impeccable.style"));
        assertTrue(v.contains("EM_DASH_FORBIDDEN"));
        assertTrue(v.contains("SCALE_ZERO_POP_FORBIDDEN"));
        assertTrue(v.contains("LAYOUT_THRASH_TRANSITION"));
        assertTrue(v.contains("BARE_100VH_FORBIDDEN"));
        assertTrue(v.contains("REDUCED_MOTION_MISSING"));
        assertTrue(v.contains("FOCUS_VISIBLE_MISSING"));
        assertTrue(v.contains("RTL_PHYSICAL_PROPERTY_FORBIDDEN"));
        assertTrue(v.contains("UNGUARDED_HOVER_FORBIDDEN"));
        assertTrue(v.contains("MISSING_CALIBER_TOKEN:@layer caliber-base"));

        // Safe CSS with quoted escapes, custom prop, border-left-color, fractional vh, and @media ; edge cases
        String safe = "@charset \"UTF-8\";\n"
                + "@media print; /* unclosed @media statement */\n"
                + ".a { --x-padding-left: 4px; border-left-color: #cbd5e1; width: 0.100vh; content: \"a\\\"b:hover}\"; }\n"
                + ".a:focus-visible { outline: 2px solid #005596; }\n"
                + "@media (hover: hover) { .a:hover { opacity: 0.9; } }\n"
                + "@media (prefers-reduced-motion: reduce) { .a { transition-duration: 0ms; } }\n";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(safe, false).passed());

        // Bypasses must fail
        String negatedHover = "@media not (hover: hover) { .a:hover { opacity: 0.9; } }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(negatedHover, false).violations()
                .contains("UNGUARDED_HOVER_FORBIDDEN"));

        String mixedHover = "@media (hover: hover), (pointer: coarse) { .a:hover { opacity: 0.9; } }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(mixedHover, false).violations()
                .contains("UNGUARDED_HOVER_FORBIDDEN"));

        String attrHoverBypass = "a[title=\"@media (hover: hover)\"] { color: blue; } .b:hover { color: red; }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(attrHoverBypass, false).violations()
                .contains("UNGUARDED_HOVER_FORBIDDEN"));

        String emptyReduced = "@media (prefers-reduced-motion: reduce) {} .a:focus-visible { outline: none; }";
        List<String> emptyV = CaliberUiMotionAndUxLawOracle.auditCssAndBundle(emptyReduced, false).violations();
        assertTrue(emptyV.contains("REDUCED_MOTION_MISSING"));
        assertTrue(emptyV.contains("FOCUS_VISIBLE_MISSING"));

        String unclosedBrace = "@media (prefers-reduced-motion: reduce) { .a { transition: 0ms;";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(unclosedBrace, false).violations()
                .contains("REDUCED_MOTION_MISSING"));

        String commentMerge = ".a { transition: opacity 0ms/*c*/width 200ms; transform: scale(0, 0); }";
        List<String> cmV = CaliberUiMotionAndUxLawOracle.auditCssAndBundle(commentMerge, false).violations();
        assertTrue(cmV.contains("LAYOUT_THRASH_TRANSITION"));
        assertTrue(cmV.contains("SCALE_ZERO_POP_FORBIDDEN"));

        String commentSplitRgb = ".a:focus-visible { outline: 2px solid #005596; color: rgb(196/*a*/22/*b*/42); }\n"
                + "@media (prefers-reduced-motion: reduce) { .a { transition-duration: 0ms; } }\n";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(commentSplitRgb, false).violations()
                .contains("LEGACY_SURFACE_TOKEN_FORBIDDEN:rgb"));

        String commentedOutRgb = "/* rgb(196, 22, 42) rgb(82, 99, 120) rgb(72, 72, 72) */\n"
                + ".a:focus-visible { outline: 2px solid #005596; }\n"
                + "@media (prefers-reduced-motion: reduce) { .a { transition-duration: 0ms; } }\n";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(commentedOutRgb, false).passed());

        String adversarialAt = "@".repeat(65000) + "{";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(adversarialAt, false).violations()
                .contains("REDUCED_MOTION_MISSING"));
        String unclosedComment = "/*" + "a".repeat(65000);
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(unclosedComment, false).violations()
                .contains("REDUCED_MOTION_MISSING"));

        // R2 regressions: MQ4 or, multi-hyphen layout props, shorthand delay 0s, focus bypasses, scale(1,0), O(N) bound
        String orHover = "@media (hover: hover) or (pointer: coarse) { .a:hover { opacity: 0.9; } }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(orHover, false).violations()
                .contains("UNGUARDED_HOVER_FORBIDDEN"));
        String logicalThrash = ".a { transition: margin-inline-start 200ms; }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(logicalThrash, false).violations()
                .contains("LAYOUT_THRASH_TRANSITION"));
        String minWidthThrash = ".a { transition: min-width 200ms, padding-block-end 200ms; }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(minWidthThrash, false).violations()
                .contains("LAYOUT_THRASH_TRANSITION"));
        String delayZero = "@media (prefers-reduced-motion: reduce) { .a { transition: transform 300ms ease 0s; } }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(delayZero, false).violations()
                .contains("REDUCED_MOTION_MISSING"));
        String animFillNone = "@media (prefers-reduced-motion: reduce) { .a { animation: spin 5s infinite none; } }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(animFillNone, false).violations()
                .contains("REDUCED_MOTION_MISSING"));
        String[] badFocusCases = {
                ".a:focus-visible { outline: 0px solid transparent; }",
                ".a:focus-visible { outline: 0 !important; }",
                ".a:focus-visible { --x-outline: 2px solid red; }",
                ".a:disabled:focus-visible { outline: 2px solid red; }",
                "@media print { .a:focus-visible { outline: 2px solid #005596; } }",
                ".a:focus-visible { outline: 2px solid red; outline: none; }"
        };
        for (String focusCase : badFocusCases) {
            assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(focusCase, false).violations()
                    .contains("FOCUS_VISIBLE_MISSING"), "Expected FOCUS_VISIBLE_MISSING for: " + focusCase);
        }
        String scaleSecondArg = ".a { transform: scale(1, 0); }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(scaleSecondArg, false).violations()
                .contains("SCALE_ZERO_POP_FORBIDDEN"));
        String scalePct = ".a { transform: scale(0%); }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(scalePct, false).violations()
                .contains("SCALE_ZERO_POP_FORBIDDEN"));
        String unclosedNewline = ".x { content: \"unclosed\n}\n.b:hover { height: 100vh; }";
        List<String> nlV = CaliberUiMotionAndUxLawOracle.auditCssAndBundle(unclosedNewline, false).violations();
        assertTrue(nlV.contains("UNGUARDED_HOVER_FORBIDDEN"));
        assertTrue(nlV.contains("BARE_100VH_FORBIDDEN"));

        String tokenSpoof = ".a { content: \"@layer caliber-base tabular-nums slashed-zero 100svh "
                + "env(safe-area-inset-bottom) text-align: start font-weight: 400 line-height: 1.15 "
                + "margin-inline-end: auto #ffffff #f8fafc #0f172a #162033 #64748b #005596\"; }";
        assertTrue(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(tokenSpoof, true).violations()
                .contains("MISSING_CALIBER_TOKEN:@layer caliber-base"));

        // Linear-time DoS guards (< 250ms each, previously 0.4s-2.5s)
        String[] dosInputs = {
                "transition:opacity ".repeat(3000) + "x",
                "@media (a){".repeat(5000) + "}".repeat(5000),
                "@media ".repeat(9000),
                ":focus-visible ".repeat(4000)
        };
        long startNs = System.nanoTime();
        for (String dos : dosInputs) {
            assertFalse(CaliberUiMotionAndUxLawOracle.auditCssAndBundle(dos, false).passed());
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertTrue(elapsedMs < 1000L, "Expected linear-time CSS audit < 1000ms, got " + elapsedMs + "ms");
    }

    @Test
    void auditsComponentMatrixColdStartAndViewport() {
        assertEquals(List.of("COMPONENT_MATRIX_MISSING"),
                CaliberUiMotionAndUxLawOracle.auditComponentMatrix(null).violations());

        Map<String, Set<String>> complete = new HashMap<>();
        for (String component : CaliberUiMotionAndUxLawOracle.CALIBER_KIT_COMPONENTS) {
            complete.put(component, new HashSet<>(CaliberUiMotionAndUxLawOracle.REQUIRED_COMPONENT_STATES));
        }
        assertTrue(CaliberUiMotionAndUxLawOracle.auditComponentMatrix(complete).passed());

        complete.remove("CaliberToastBanner");
        java.util.Objects.requireNonNull(complete.get("CaliberActionButton")).remove("loading");
        AuditResult incomplete = CaliberUiMotionAndUxLawOracle.auditComponentMatrix(complete);
        assertFalse(incomplete.passed());
        assertEquals(List.of(
                "MISSING_COMPONENT_STATE:CaliberActionButton:loading",
                "MISSING_CALIBER_COMPONENT:CaliberToastBanner"), incomplete.violations());

        assertTrue(CaliberUiMotionAndUxLawOracle.auditColdStartWaterfall(true, 1, 250.0).passed());
        assertTrue(CaliberUiMotionAndUxLawOracle.auditColdStartWaterfall(true, 0, 0.0).passed());
        assertEquals(List.of(
                "COLD_START_CACHED_SHELL_MISSING",
                "COLD_START_WATERFALL_EXCEEDS_1_RTT",
                "COLD_START_BOOTSTRAP_EXCEEDS_400MS"),
                CaliberUiMotionAndUxLawOracle.auditColdStartWaterfall(false, 6, 900.0).violations());
        assertEquals(2, CaliberUiMotionAndUxLawOracle.auditColdStartWaterfall(true, -1, Double.NaN).violations().size());
        assertEquals(1, CaliberUiMotionAndUxLawOracle.auditColdStartWaterfall(true, 1, -1.0).violations().size());

        assertTrue(CaliberUiMotionAndUxLawOracle.auditViewportLayout(375, false, false, true).passed());
        assertTrue(CaliberUiMotionAndUxLawOracle.auditViewportLayout(320, false, false, true).passed());
        assertEquals(List.of(
                "VIEWPORT_BELOW_320PX",
                "VIEWPORT_HORIZONTAL_OVERFLOW",
                "ZOOM_200_CLIPPED",
                "SAFE_AREA_INSET_MISSING"),
                CaliberUiMotionAndUxLawOracle.auditViewportLayout(280, true, true, false).violations());
    }
}
