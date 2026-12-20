package com.shaft.sikulix;

import com.shaft.sikulix.DisplayScaleNormalizer.MonitorScale;
import com.shaft.sikulix.DisplayScaleNormalizer.Point;
import com.shaft.sikulix.DisplayScaleNormalizer.Rect;
import org.testng.Assert;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.awt.GraphicsEnvironment;
import java.util.List;

public class DisplayScaleNormalizerTest {

    @DataProvider(name = "scaleFactors")
    public Object[][] scaleFactors() {
        return new Object[][]{
                {1.0, 1.0, 100, 200, 100, 200, 300, 150},
                {1.25, 1.25, 1000, 500, 800, 400, 500, 250},
                {1.5, 1.5, 1500, 900, 1000, 600, 600, 300},
                {2.0, 2.0, 1920, 1080, 960, 540, 400, 200}
        };
    }

    @Test(dataProvider = "scaleFactors")
    public void convertsPhysicalAndLogicalPointsAndRectsAndRoundTrips(
            double scaleX, double scaleY,
            int physX, int physY,
            int expectedLogicalX, int expectedLogicalY,
            int physWidth, int physHeight
    ) {
        MonitorScale monitor = new MonitorScale(0, 0, 0, 1920, 1080, scaleX, scaleY);
        Assert.assertEquals(monitor.monitorId(), 0);
        Assert.assertEquals(monitor.originLogicalX(), 0);
        Assert.assertEquals(monitor.originLogicalY(), 0);
        Assert.assertEquals(monitor.widthLogical(), 1920);
        Assert.assertEquals(monitor.heightLogical(), 1080);
        Assert.assertEquals(monitor.scaleX(), scaleX);
        Assert.assertEquals(monitor.scaleY(), scaleY);
        Assert.assertEquals(monitor.originPhysX(), 0);
        Assert.assertEquals(monitor.originPhysY(), 0);

        Point logical = DisplayScaleNormalizer.physicalToLogical(physX, physY, monitor);
        Assert.assertEquals(logical, new Point(expectedLogicalX, expectedLogicalY));
        Assert.assertEquals(logical.x(), expectedLogicalX);
        Assert.assertEquals(logical.y(), expectedLogicalY);

        Point backPhys = DisplayScaleNormalizer.logicalToPhysical(logical.x(), logical.y(), monitor);
        Assert.assertEquals(backPhys, new Point(physX, physY));

        Rect physRect = new Rect(physX, physY, physWidth, physHeight);
        Rect logicalRect = DisplayScaleNormalizer.physicalToLogical(physRect, monitor);
        Assert.assertEquals(logicalRect.x(), expectedLogicalX);
        Assert.assertEquals(logicalRect.y(), expectedLogicalY);
        Assert.assertEquals(logicalRect.width(), (int) Math.round(physWidth / scaleX));
        Assert.assertEquals(logicalRect.height(), (int) Math.round(physHeight / scaleY));

        Rect backPhysRect = DisplayScaleNormalizer.logicalToPhysical(logicalRect, monitor);
        Assert.assertEquals(backPhysRect, physRect);
    }

    @Test
    public void convertsNegativeMultiMonitorCoordinatesAndExplicitPhysicalOrigins() {
        MonitorScale leftDerived = new MonitorScale(1, -1920, 0, 1920, 1080, 1.25, 1.25);
        Assert.assertEquals(leftDerived.originPhysX(), -2400);
        Assert.assertEquals(leftDerived.originPhysY(), 0);

        Point leftOrigin = DisplayScaleNormalizer.physicalToLogical(-2400, 0, leftDerived);
        Assert.assertEquals(leftOrigin, new Point(-1920, 0));

        Point leftCenter = DisplayScaleNormalizer.physicalToLogical(-1200, 675, leftDerived);
        Assert.assertEquals(leftCenter, new Point(-960, 540));
        Assert.assertEquals(DisplayScaleNormalizer.logicalToPhysical(-960, 540, leftDerived), new Point(-1200, 675));

        Rect leftRect = new Rect(-1800, 125, 500, 250);
        Rect leftLogicalRect = DisplayScaleNormalizer.physicalToLogical(leftRect, leftDerived);
        Assert.assertEquals(leftLogicalRect, new Rect(-1440, 100, 400, 200));
        Assert.assertEquals(DisplayScaleNormalizer.logicalToPhysical(leftLogicalRect, leftDerived), leftRect);

        // Mixed-DPI adjacent monitor: left Retina 1920x1080 @ 2.0x ends at physical 3840, right monitor @ 1.0x starts at logical 1920 / physical 3840.
        MonitorScale rightMixedDpi = new MonitorScale(2, 1920, 0, 1920, 1080, 1.0, 1.0, 3840, 0);
        Assert.assertEquals(DisplayScaleNormalizer.physicalToLogical(3840, 0, rightMixedDpi), new Point(1920, 0));
        Assert.assertEquals(DisplayScaleNormalizer.physicalToLogical(4800, 540, rightMixedDpi), new Point(2880, 540));
        Assert.assertEquals(DisplayScaleNormalizer.logicalToPhysical(2880, 540, rightMixedDpi), new Point(4800, 540));
    }

    @Test
    public void clampsConvertedTinyRectDimensionsToAtLeastOnePixel() {
        MonitorScale retina = new MonitorScale(0, 0, 0, 1920, 1080, 2.0, 2.0);
        Rect tiny = DisplayScaleNormalizer.physicalToLogical(new Rect(10, 20, 1, 1), retina);
        Assert.assertEquals(tiny, new Rect(5, 10, 1, 1));

        MonitorScale halfScale = new MonitorScale(0, 0, 0, 1920, 1080, 0.25, 0.25);
        Rect tinyPhysical = DisplayScaleNormalizer.logicalToPhysical(new Rect(4, 8, 1, 1), halfScale);
        Assert.assertEquals(tinyPhysical, new Rect(1, 2, 1, 1));
    }

    @DataProvider(name = "invalidScales")
    public Object[][] invalidScales() {
        return new Object[][]{
                {0.0},
                {-1.0},
                {Double.NaN},
                {Double.POSITIVE_INFINITY},
                {Double.NEGATIVE_INFINITY}
        };
    }

    @Test(dataProvider = "invalidScales")
    public void rejectsInvalidScaleFactors(double badScale) {
        IllegalArgumentException scaleXEx = Assert.expectThrows(IllegalArgumentException.class,
                () -> new MonitorScale(0, 0, 0, 1920, 1080, badScale, 1.0));
        Assert.assertTrue(scaleXEx.getMessage().contains("scaleX"));

        IllegalArgumentException scaleYEx = Assert.expectThrows(IllegalArgumentException.class,
                () -> new MonitorScale(0, 0, 0, 1920, 1080, 1.0, badScale));
        Assert.assertTrue(scaleYEx.getMessage().contains("scaleY"));

        IllegalArgumentException canonicalEx = Assert.expectThrows(IllegalArgumentException.class,
                () -> new MonitorScale(0, 0, 0, 1920, 1080, badScale, 1.0, 0, 0));
        Assert.assertTrue(canonicalEx.getMessage().contains("scaleX"));

        IllegalArgumentException pyramidEx = Assert.expectThrows(IllegalArgumentException.class,
                () -> DisplayScaleNormalizer.candidateTemplateScales(badScale));
        Assert.assertTrue(pyramidEx.getMessage().contains("activeScale"));
    }

    @Test
    public void rejectsNonPositiveMonitorAndRectDimensions() {
        IllegalArgumentException zeroWidth = Assert.expectThrows(IllegalArgumentException.class,
                () -> new MonitorScale(0, 0, 0, 0, 1080, 1.0, 1.0));
        Assert.assertTrue(zeroWidth.getMessage().contains("dimensions"));

        IllegalArgumentException negHeight = Assert.expectThrows(IllegalArgumentException.class,
                () -> new MonitorScale(0, 0, 0, 1920, -1, 1.0, 1.0));
        Assert.assertTrue(negHeight.getMessage().contains("dimensions"));

        IllegalArgumentException zeroRectWidth = Assert.expectThrows(IllegalArgumentException.class,
                () -> new Rect(0, 0, 0, 10));
        Assert.assertTrue(zeroRectWidth.getMessage().contains("width and height"));

        IllegalArgumentException negRectHeight = Assert.expectThrows(IllegalArgumentException.class,
                () -> new Rect(0, 0, 10, -5));
        Assert.assertTrue(negRectHeight.getMessage().contains("width and height"));
    }

    @Test
    public void ordersCandidateTemplateScalesByClosenessAndDeduplicatesActiveScale() {
        double[] for125 = DisplayScaleNormalizer.candidateTemplateScales(1.25);
        Assert.assertEquals(for125, new double[]{1.25, 1.0, 1.5, 0.67, 0.5, 2.0});

        double[] for200 = DisplayScaleNormalizer.candidateTemplateScales(2.0);
        Assert.assertEquals(for200, new double[]{2.0, 1.5, 1.25, 1.0, 0.67, 0.5});

        double[] for175 = DisplayScaleNormalizer.candidateTemplateScales(1.75);
        Assert.assertEquals(for175, new double[]{1.75, 1.5, 2.0, 1.25, 1.0, 0.67, 0.5});
    }

    @Test
    public void detectMonitorsIsHeadlessSafe() {
        List<MonitorScale> monitors = DisplayScaleNormalizer.detectMonitors();
        Assert.assertNotNull(monitors);
        if (GraphicsEnvironment.isHeadless()) {
            Assert.assertTrue(monitors.isEmpty());
        } else {
            for (MonitorScale monitor : monitors) {
                Assert.assertTrue(monitor.widthLogical() > 0);
                Assert.assertTrue(monitor.heightLogical() > 0);
                Assert.assertTrue(Double.isFinite(monitor.scaleX()) && monitor.scaleX() > 0.0);
                Assert.assertTrue(Double.isFinite(monitor.scaleY()) && monitor.scaleY() > 0.0);
            }
        }
    }
}
