package com.shaft.gui.element.internal;

import com.shaft.tools.io.edl.ActionEdlAndOtioExporter;
import com.shaft.tools.io.edl.ActionMarkerRecorder;
import org.openqa.selenium.Rectangle;
import org.openqa.selenium.WebElement;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ActionsSupportFocusMarkerTest {
    @Test
    public void liveActionMarkerRecordsTheFoundElementFocusRect() {
        ActionMarkerRecorder.clearMarkers();
        WebElement element = mock(WebElement.class);
        // Selenium Rectangle is (x, y, height, width).
        when(element.getRect()).thenReturn(new Rectangle(12, 40, 24, 80));

        ActionsSupport.recordActionMarker("click", "Login", List.of(element));

        List<ActionEdlAndOtioExporter.ActionMarker> markers = ActionMarkerRecorder.snapshotMarkers();
        Assert.assertEquals(markers.size(), 1);
        Assert.assertEquals(markers.getFirst().focusX(), 12);
        Assert.assertEquals(markers.getFirst().focusY(), 40);
        Assert.assertEquals(markers.getFirst().focusW(), 80);
        Assert.assertEquals(markers.getFirst().focusH(), 24);
        Assert.assertEquals(markers.getFirst().layout(), "split");
        ActionMarkerRecorder.clearMarkers();
    }

    @Test
    public void staleElementKeepsAZeroFocusRect() {
        ActionMarkerRecorder.clearMarkers();
        WebElement element = mock(WebElement.class);
        when(element.getRect()).thenThrow(new RuntimeException("stale"));

        ActionsSupport.recordActionMarker("click", "Login", List.of(element));

        ActionEdlAndOtioExporter.ActionMarker marker = ActionMarkerRecorder.snapshotMarkers().getFirst();
        Assert.assertEquals(marker.focusW(), 0);
        Assert.assertEquals(marker.layout(), "full");
        ActionMarkerRecorder.clearMarkers();
    }
}
