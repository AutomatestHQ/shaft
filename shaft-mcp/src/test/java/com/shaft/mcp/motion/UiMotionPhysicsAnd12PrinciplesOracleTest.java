package com.shaft.mcp.motion;

import com.shaft.mcp.motion.UiMotionPhysicsAnd12PrinciplesOracle.AuditResult;
import com.shaft.mcp.motion.UiMotionPhysicsAnd12PrinciplesOracle.MotionSpanTelemetry;

/**
 * Pure-JDK 17 standalone verification harness for {@link UiMotionPhysicsAnd12PrinciplesOracle}.
 * Run with {@code java -ea}.
 */
public final class UiMotionPhysicsAnd12PrinciplesOracleTest {

    private UiMotionPhysicsAnd12PrinciplesOracleTest() {
    }

    /**
     * Executes all standalone pure-JDK oracle assertions.
     *
     * @param args unused CLI arguments
     */
    public static void main(String[] args) {
        int passed = 0;
        testAnalyticSpringAllRegimes();
        passed++;
        testValidMotionSpanPasses();
        passed++;
        testRejectsTextDeformationAndVolumeLoss();
        passed++;
        testRejectsForbiddenCssAndMobile100vh();
        passed++;
        testRejectsClsScrollReducedMotionAndFlashHz();
        passed++;
        testRejectsLayoutThrashStaggerAndReducedMotionSpatialTransform();
        passed++;
        System.out.println("UiMotionPhysicsAnd12PrinciplesOracleTest: " + passed + "/6 tests PASS");
    }

    static void testAnalyticSpringAllRegimes() {
        double dt = 1e-6;
        double[][] regimes = {
            {180.0, 12.0, 1.0, 3.0},   // underdamped
            {100.0, 20.0, 1.0, 2.0},   // critically damped
            {100.0, 30.0, 1.0, -1.0},  // overdamped
            {100.0, 0.0, 1.0, 1.5}     // undamped
        };
        for (double[] r : regimes) {
            double x0 = UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(0.0, r[0], r[1], r[2], r[3]);
            double xDt = UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(dt, r[0], r[1], r[2], r[3]);
            assert Math.abs(x0) < 1e-9 : "Expected x(0)=0, got " + x0;
            assert Math.abs((xDt / dt) - r[3]) < 0.05 : "Expected v(0)=" + r[3] + ", got " + (xDt / dt);
            if (r[1] > 0.0) {
                double xInf = UiMotionPhysicsAnd12PrinciplesOracle.evaluateAnalyticSpring(20.0, r[0], r[1], r[2], r[3]);
                assert Math.abs(xInf - 1.0) < 1e-5 : "Expected x(inf)=1, got " + xInf;
            }
        }
    }

    static void testValidMotionSpanPasses() {
        MotionSpanTelemetry span = new MotionSpanTelemetry(
                "click", 10, 200.0, 150.0, true,
                1.08, 0.9259, false,
                "transition: transform 200ms ease-in-out;",
                true, 0.0, 120.0, 0.05, true, 1.5
        );
        AuditResult res = UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(span);
        assert res.ok() : "Expected ok, got " + res.violations();
    }

    static void testRejectsTextDeformationAndVolumeLoss() {
        MotionSpanTelemetry span = new MotionSpanTelemetry(
                "keyboard", 40, 100.0, 75.0, false,
                1.25, 1.0, true,
                "", false, 0.0, 0.0, 0.0, true, 0.0
        );
        AuditResult res = UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(span);
        assert !res.ok();
        assert res.violations().contains("TEXT_NODE_DEFORMATION_FORBIDDEN");
        assert res.violations().contains("VOLUME_CONSERVATION_VIOLATION");
        assert res.violations().contains("ZERO_MS_REQUIRED_FOR_KEYBOARD_OR_HIGH_FREQ");
    }

    static void testRejectsForbiddenCssAndMobile100vh() {
        String badCss = "transition: all 200ms ease-in; transform: scale(0); filter: blur(24px); height: 100vh; color: "
                + UiMotionPhysicsAnd12PrinciplesOracle.LEGACY_FORBIDDEN_HEX + ";";
        MotionSpanTelemetry span = new MotionSpanTelemetry(
                "click", 5, 200.0, 100.0, false,
                1.0, 1.0, false,
                badCss, true, 0.0, 0.0, 0.0, true, 0.0
        );
        AuditResult res = UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(span);
        assert res.violations().contains("EXIT_RATIO_OUT_OF_RANGE");
        assert res.violations().contains("EXIT_INERT_REQUIRED");
        assert res.violations().contains("FORBIDDEN_TRANSITION_ALL");
        assert res.violations().contains("FORBIDDEN_EASE_IN");
        assert res.violations().contains("FORBIDDEN_SCALE_ZERO");
        assert res.violations().contains("FORBIDDEN_BLUR_OVER_20PX");
        assert res.violations().contains("FORBIDDEN_MOBILE_100VH");
        assert res.violations().contains("LEGACY_FORBIDDEN_BLUE_HEX");
    }

    static void testRejectsClsScrollReducedMotionAndFlashHz() {
        MotionSpanTelemetry span = new MotionSpanTelemetry(
                "click", 5, 200.0, 150.0, true,
                1.0, 1.0, false,
                "", false, 0.02, 650.0, 0.05, false, 4.0
        );
        AuditResult res = UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(span);
        assert res.violations().contains("CLS_DURING_SCROLL_FORBIDDEN");
        assert res.violations().contains("CLS_OUTSIDE_500MS_TAP_WINDOW");
        assert res.violations().contains("REDUCED_MOTION_NOT_RESPECTED");
        assert res.violations().contains("WCAG_2_3_1_FLASH_HZ_EXCEEDED");
    }

    static void testRejectsLayoutThrashStaggerAndReducedMotionSpatialTransform() {
        String badCss = "transition: width 200ms ease-out; animation-delay: 50ms; "
                + "@media (prefers-reduced-motion: reduce) { .card { transform: translateY(16px); } }";
        MotionSpanTelemetry span = new MotionSpanTelemetry(
                "click", 5, 200.0, 150.0, true,
                1.0, 1.0, false,
                badCss, false, 0.0, 0.0, 0.0, true, 0.0
        );
        AuditResult res = UiMotionPhysicsAnd12PrinciplesOracle.auditMotionSpan(span);
        assert !res.ok();
        assert res.violations().contains("FORBIDDEN_LAYOUT_THRASH_PROPERTY");
        assert res.violations().contains("STAGGER_MISSING_FILL_MODE_BOTH");
        assert res.violations().contains("REDUCED_MOTION_SPATIAL_TRANSFORM_FORBIDDEN");

        AuditResult staggerPass = UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(6, 50.0, true);
        assert staggerPass.ok() : "Expected valid stagger schedule, got " + staggerPass.violations();
        AuditResult staggerFail = UiMotionPhysicsAnd12PrinciplesOracle.auditStaggerSchedule(8, 25.0, false);
        assert !staggerFail.ok();
        assert staggerFail.violations().contains("STAGGER_ITEM_CAP_EXCEEDED");
        assert staggerFail.violations().contains("STAGGER_STEP_OUT_OF_RANGE");
        assert staggerFail.violations().contains("STAGGER_MISSING_FILL_MODE_BOTH");
    }
}
