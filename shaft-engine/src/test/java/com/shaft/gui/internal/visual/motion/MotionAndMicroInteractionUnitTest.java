package com.shaft.gui.internal.visual.motion;

import com.shaft.gui.internal.visual.a11y.DeterministicSceneSteppers;
import com.shaft.gui.internal.visual.a11y.UiMicroInteractionAssertions;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;

public class MotionAndMicroInteractionUnitTest {

    @Test
    public void virtualClockActivityCurveAndBoxBlurredParticleDiffWorkDeterministically() {
        String clockJs = VirtualClockCaptureDriver.installVirtualClockScript(42);
        Assert.assertTrue(clockJs.contains("__shaftStepMotionClock"));
        Assert.assertTrue(clockJs.contains("cancelAnimationFrame="));
        Assert.assertTrue(clockJs.contains("document.getAnimations"));
        Assert.assertTrue(VirtualClockCaptureDriver.stepToMsScript(250.0d).contains("250.0"));
        IllegalArgumentException negTime = Assert.expectThrows(
                IllegalArgumentException.class, () -> VirtualClockCaptureDriver.stepToMsScript(-1.0d));
        Assert.assertTrue(negTime.getMessage().contains("targetMs"));

        Assert.assertFalse(ActivityCurveTimingOracle.evaluate(
                java.util.Arrays.asList(new ActivityCurveTimingOracle.CurveSample(0, 0), null),
                new ActivityCurveTimingOracle.MotionExpectation(16, 200, 100, 80, 50, 0.1)).passed());
        Assert.assertFalse(ActivityCurveTimingOracle.evaluate(
                List.of(
                        new ActivityCurveTimingOracle.CurveSample(0, 0),
                        new ActivityCurveTimingOracle.CurveSample(Double.NaN, 100)),
                new ActivityCurveTimingOracle.MotionExpectation(16, 200, 100, 80, 50, 0.1)).passed());

        Assert.assertEquals(
                VirtualClockCaptureDriver.classifyUniformChannel(List.of(1.0d, 1.0d, 1.0d)),
                VirtualClockCaptureDriver.ChannelState.FROZEN);
        Assert.assertEquals(
                VirtualClockCaptureDriver.classifyUniformChannel(List.of(0.0d, 0.5d, 1.0d)),
                VirtualClockCaptureDriver.ChannelState.ACTIVE);
        Assert.assertEquals(
                VirtualClockCaptureDriver.classifyUniformChannel(List.of(1.0d)),
                VirtualClockCaptureDriver.ChannelState.FROZEN);

        ActivityCurveTimingOracle.MotionExpectation exp = new ActivityCurveTimingOracle.MotionExpectation(
                16.0d, 200.0d, 100.0d, 80.0d, 50.0d, 0.10d);
        List<ActivityCurveTimingOracle.CurveSample> smooth = List.of(
                new ActivityCurveTimingOracle.CurveSample(0, 0),
                new ActivityCurveTimingOracle.CurveSample(16, 10),
                new ActivityCurveTimingOracle.CurveSample(66, 35),
                new ActivityCurveTimingOracle.CurveSample(116, 60),
                new ActivityCurveTimingOracle.CurveSample(166, 85),
                new ActivityCurveTimingOracle.CurveSample(216, 100));
        ActivityCurveTimingOracle.TimingVerdict pass = ActivityCurveTimingOracle.evaluate(smooth, exp);
        Assert.assertTrue(pass.passed());

        List<ActivityCurveTimingOracle.CurveSample> stalledAndDrifted = List.of(
                new ActivityCurveTimingOracle.CurveSample(0, 0),
                new ActivityCurveTimingOracle.CurveSample(120, 20),
                new ActivityCurveTimingOracle.CurveSample(220, 20),
                new ActivityCurveTimingOracle.CurveSample(460, 50));
        ActivityCurveTimingOracle.TimingVerdict fail = ActivityCurveTimingOracle.evaluate(stalledAndDrifted, exp);
        Assert.assertFalse(fail.passed());
        Assert.assertTrue(fail.violations().size() >= 3);
        Assert.assertFalse(ActivityCurveTimingOracle.evaluate(List.of(), exp).passed());

        BufferedImage base = solidImage(64, 64, new Color(100, 120, 140));
        BufferedImage noisyParticle = solidImage(64, 64, new Color(100, 120, 140));
        noisyParticle.setRGB(32, 32, Color.WHITE.getRGB());
        BoxBlurredParticleDiffEngine.ParticleDiffResult noiseOk = BoxBlurredParticleDiffEngine.compare(
                base, noisyParticle, 6, 8, BoxBlurredParticleDiffEngine.DEFAULT_REST_MISMATCH_RATIO);
        Assert.assertTrue(noiseOk.passed());

        BufferedImage missingLayer = solidImage(64, 64, new Color(100, 120, 140));
        Graphics2D g = missingLayer.createGraphics();
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, 32, 64);
        g.dispose();
        BoxBlurredParticleDiffEngine.ParticleDiffResult layerMissing = BoxBlurredParticleDiffEngine.compare(
                base, missingLayer, 6, 8, BoxBlurredParticleDiffEngine.DEFAULT_ACTIVE_MISMATCH_RATIO);
        Assert.assertFalse(layerMissing.passed());
        Assert.assertFalse(BoxBlurredParticleDiffEngine.compare(base, solidImage(32, 32, Color.BLACK), 4, 5, 0.01d).passed());
    }

    @Test
    public void verifiesSceneSteppersAndAllFiveUiMicroInteractionAssertions() {
        Assert.assertTrue(DeterministicSceneSteppers.stepR3fFrameScript(100.0d).contains("__R3F_ROOT__"));
        Assert.assertTrue(DeterministicSceneSteppers.stepLottieMsScript("heroAnim", 500.0d).contains("runExpressions!==false"));
        Assert.assertTrue(DeterministicSceneSteppers.verifyLottieSandbox(false, false, "hero").safe());
        Assert.assertFalse(DeterministicSceneSteppers.verifyLottieSandbox(true, false, "hero").safe());
        Assert.assertFalse(DeterministicSceneSteppers.verifyLottieSandbox(false, true, "hero").safe());
        IllegalArgumentException badRef = Assert.expectThrows(
                IllegalArgumentException.class, () -> DeterministicSceneSteppers.stepLottieMsScript("bad;ref", 10.0d));
        Assert.assertTrue(badRef.getMessage().contains("identifier"));

        Assert.assertTrue(UiMicroInteractionAssertions.assertZeroHorizontalReflowAt320Px(320, 320, 0).passed());
        Assert.assertFalse(UiMicroInteractionAssertions.assertZeroHorizontalReflowAt320Px(360, 320, 1).passed());

        Assert.assertTrue(UiMicroInteractionAssertions.assertChipWrapNoEllipsisTruncation(
                new UiMicroInteractionAssertions.ChipRowState(2, true, true)).passed());
        Assert.assertFalse(UiMicroInteractionAssertions.assertChipWrapNoEllipsisTruncation(
                new UiMicroInteractionAssertions.ChipRowState(2, false, false)).passed());
        Assert.assertFalse(UiMicroInteractionAssertions.assertChipWrapNoEllipsisTruncation(
                new UiMicroInteractionAssertions.ChipRowState(2, true, false)).passed());

        Assert.assertTrue(UiMicroInteractionAssertions.assertCancelablePointerMotion(
                new UiMicroInteractionAssertions.InterruptedMotionState(true, true, true, List.of())).passed());
        Assert.assertFalse(UiMicroInteractionAssertions.assertCancelablePointerMotion(
                new UiMicroInteractionAssertions.InterruptedMotionState(false, false, false, List.of("is-animating"))).passed());

        Assert.assertTrue(UiMicroInteractionAssertions.assertPrefersReducedMotionQuiescence(true, 1).passed());
        Assert.assertFalse(UiMicroInteractionAssertions.assertPrefersReducedMotionQuiescence(false, 4).passed());

        Assert.assertTrue(UiMicroInteractionAssertions.assertFocusRingContrastAndUnobscured(
                new UiMicroInteractionAssertions.FocusAndBadgeState(true, 4.5d, false, true)).passed());
        Assert.assertFalse(UiMicroInteractionAssertions.assertFocusRingContrastAndUnobscured(
                new UiMicroInteractionAssertions.FocusAndBadgeState(false, 1.5d, true, false)).passed());
    }

    private static BufferedImage solidImage(int w, int h, Color color) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, w, h);
        g.dispose();
        return img;
    }
}
