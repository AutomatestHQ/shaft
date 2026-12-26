package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemotionProductDemoTimelineExporterTest {

    @Test
    void quinticEaseMatchesMinimumJerkBoundariesAndClamps() {
        assertEquals(0.0, RemotionProductDemoTimelineExporter.quinticEase(-0.5), 1e-9);
        assertEquals(0.0, RemotionProductDemoTimelineExporter.quinticEase(0.0), 1e-9);
        assertEquals(0.5, RemotionProductDemoTimelineExporter.quinticEase(0.5), 1e-9);
        assertEquals(1.0, RemotionProductDemoTimelineExporter.quinticEase(1.0), 1e-9);
        assertEquals(1.0, RemotionProductDemoTimelineExporter.quinticEase(1.5), 1e-9);
        assertThrows(IllegalArgumentException.class, () -> RemotionProductDemoTimelineExporter.quinticEase(Double.NaN));
    }

    @Test
    void normalizes30To60FpsAndInterpolatesWaypoints() {
        var exporter = new RemotionProductDemoTimelineExporter();
        var traces = List.of(
                new RemotionProductDemoTimelineExporter.DemoStepTrace(
                        "s1", "https://example.com/app?token=abc123&tab=home", "click",
                        100, 100, 40, 20, 0, 30
                ),
                new RemotionProductDemoTimelineExporter.DemoStepTrace(
                        "s2", "https://example.com/done?api_key=secret999", "type",
                        300, 200, 80, 40, 30, 30
                )
        );
        var result = exporter.export(traces, 60);
        assertEquals(60, result.compositionFps());
        assertEquals(24, result.minRequiredHoldFrames());
        assertEquals(120, result.totalFrames());
        assertEquals(2, result.beats().size());
        assertEquals(60, result.beats().get(1).fromFrame());
        assertTrue(result.beats().get(0).sanitizedUrl().contains("token=[REDACTED]"));
        assertFalse(result.beats().get(1).sanitizedUrl().contains("secret999"));
        var wps = result.beats().get(1).waypoints();
        assertEquals(120.0, wps.get(0).x(), 1e-9);
        assertEquals(110.0, wps.get(0).y(), 1e-9);
        assertEquals(340.0, wps.get(wps.size() - 1).x(), 1e-9);
        assertEquals(220.0, wps.get(wps.size() - 1).y(), 1e-9);
    }

    @Test
    void rejectsInvalidFpsSubHoldAndBadRecords() {
        var exporter = new RemotionProductDemoTimelineExporter();
        var shortStep = List.of(
                new RemotionProductDemoTimelineExporter.DemoStepTrace(
                        "s0", "https://example.com", "click", 0, 0, 10, 10, 0, 5
                )
        );
        assertThrows(IllegalArgumentException.class, () -> exporter.export(shortStep, 60));
        assertThrows(IllegalArgumentException.class, () -> exporter.export(List.of(), 14));
        assertThrows(IllegalArgumentException.class, () -> exporter.export(List.of(), 121));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.DemoStepTrace(
                "s", "https://example.com", "click", Double.NaN, 0, 10, 10, 0, 30
        ));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.DemoStepTrace(
                "s", "https://example.com", "click", 0, Double.NaN, 10, 10, 0, 30
        ));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.DemoStepTrace(
                "s", "https://example.com", "click", 0, 0, Double.NaN, 10, 0, 30
        ));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.DemoStepTrace(
                "s", "https://example.com", "click", 0, 0, 10, Double.NaN, 0, 30
        ));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.DemoStepTrace(
                "s", "https://example.com", "click", 0, 0, -1, 10, 0, 30
        ));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.DemoStepTrace(
                "s", "https://example.com", "click", 0, 0, 10, -1, 0, 30
        ));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.DemoStepTrace(
                "s", "https://example.com", "click", 0, 0, 10, 10, -1, 30
        ));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.DemoStepTrace(
                "s", "https://example.com", "click", 0, 0, 10, 10, 0, 0
        ));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.CursorWaypoint(-1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.CursorWaypoint(0, Double.POSITIVE_INFINITY, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.CursorWaypoint(0, 0, Double.NaN, 0));
        assertThrows(IllegalArgumentException.class, () -> new RemotionProductDemoTimelineExporter.CursorWaypoint(0, 0, 0, Double.NaN));
        assertThrows(ArithmeticException.class, () -> RemotionProductDemoTimelineExporter.scaleFrame(1_500_000_000, 120));

        var equalHold = exporter.export(List.of(
                new RemotionProductDemoTimelineExporter.DemoStepTrace(
                        "eq", "https://example.com", "hold", 10, 20, 40, 20, 0, 12
                )
        ), 30);
        assertEquals(12, equalHold.beats().get(0).holdFrames());
        assertEquals(1, equalHold.beats().get(0).waypoints().size());
        assertEquals(0, equalHold.beats().get(0).waypoints().get(0).frame());
    }

    @Test
    void redactsJwtAndBearerTokens() {
        String raw = "https://example.com?code=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3OCJ9.abcdefghijkl";
        String clean = RemotionProductDemoTimelineExporter.sanitizeUrl(raw);
        assertFalse(clean.contains("eyJhbGci"));
        assertTrue(clean.contains("[REDACTED]"));

        String bareJwt = "https://example.com/path/eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3OCJ9.abcdefghijkl";
        assertTrue(RemotionProductDemoTimelineExporter.sanitizeUrl(bareJwt).contains("[REDACTED_JWT]"));

        String bearer = "Authorization: Bearer abc.def_123/456==";
        assertEquals("Authorization: Bearer [REDACTED]", RemotionProductDemoTimelineExporter.sanitizeUrl(bearer));

        String encodedBearer = "https://example.com?hdr=Bearer%20tok12345";
        assertFalse(RemotionProductDemoTimelineExporter.sanitizeUrl(encodedBearer).contains("tok12345"));

        String plusBearer = "https://example.com?hdr=Bearer+tok98765";
        assertFalse(RemotionProductDemoTimelineExporter.sanitizeUrl(plusBearer).contains("tok98765"));

        String pctBearer = "https://example.com?hdr=Bearer%20abc%2Fdef%2Bghi%3D";
        String cleanPct = RemotionProductDemoTimelineExporter.sanitizeUrl(pctBearer);
        assertFalse(cleanPct.contains("def"));
        assertFalse(cleanPct.contains("ghi"));
        assertFalse(cleanPct.contains("%3D"));

        String cupbearer = "https://example.com?note=cupbearer+friend";
        assertEquals(cupbearer, RemotionProductDemoTimelineExporter.sanitizeUrl(cupbearer));

        String fragment = "https://example.com/cb#access_token=fragsecret&refresh_token=refsecret";
        String cleanFrag = RemotionProductDemoTimelineExporter.sanitizeUrl(fragment);
        assertFalse(cleanFrag.contains("fragsecret"));
        assertFalse(cleanFrag.contains("refsecret"));

        String userinfo = "https://alice:hunter2@example.com/app?sessionid=sess123";
        String cleanUser = RemotionProductDemoTimelineExporter.sanitizeUrl(userinfo);
        assertFalse(cleanUser.contains("hunter2"));
        assertFalse(cleanUser.contains("sess123"));

        String tokenOnlyUser = "https://tok_only_user@example.org/org/repo.git";
        assertFalse(RemotionProductDemoTimelineExporter.sanitizeUrl(tokenOnlyUser).contains("tok_only_user"));
        assertEquals("mailto:alice@example.com", RemotionProductDemoTimelineExporter.sanitizeUrl("mailto:alice@example.com"));
    }
}
