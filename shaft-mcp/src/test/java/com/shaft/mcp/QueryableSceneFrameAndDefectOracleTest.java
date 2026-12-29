package com.shaft.mcp;

import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.AuditReport;
import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.FrameSnapshot;
import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.NodeRole;
import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.SceneNodeSnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryableSceneFrameAndDefectOracleTest {

    @Test
    void detectsOverflowContrastSafeZoneFreezeAndShortCaption() {
        SceneNodeSnapshot badWordmark = new SceneNodeSnapshot(
                "brand-wordmark", NodeRole.COLD_OPEN_WORDMARK,
                10, 10, 300, 80, 340, 80,
                "#526378", "#162033", "OMG", 0.0
        );
        SceneNodeSnapshot fastCaption = new SceneNodeSnapshot(
                "cap-1", NodeRole.CAPTION,
                80, 1400, 1000, 1520, 800, 100,
                "#FFFFFF", "#0F172A", "This spoken subtitle disappears far too quickly for viewers", 0.40
        );
        List<FrameSnapshot> frames = List.of(
                new FrameSnapshot(0, 1080, 1920, 72.0, "hashA", List.of(badWordmark, fastCaption)),
                new FrameSnapshot(1, 1080, 1920, 72.0, "hashA", List.of()),
                new FrameSnapshot(2, 1080, 1920, 72.0, "hashA", List.of())
        );
        AuditReport report = QueryableSceneFrameAndDefectOracle.auditFrames(frames, 3);
        assertFalse(report.passed());
        String json = report.toJson();
        assertTrue(json.contains("TEXT_BOX_OVERFLOW"));
        assertTrue(json.contains("SAFE_VIEWPORT_BREACH"));
        assertTrue(json.contains("CONTRAST_BELOW_THRESHOLD"));
        assertTrue(json.contains("CAPTION_DURATION_TOO_SHORT"));
        assertTrue(json.contains("FROZEN_FRAME_STALL"));
    }

    @Test
    void honorsShortUtteranceGraceAndPassesCleanFrames() {
        SceneNodeSnapshot microCaption = new SceneNodeSnapshot(
                "cap-ok", NodeRole.CAPTION,
                80, 1400, 1000, 1520, 120, 60,
                "#F8FAFC", "#0F172A", "Go!", 0.09
        );
        FrameSnapshot f0 = new FrameSnapshot(0, 1080, 1920, 72.0, "h0", List.of(microCaption));
        FrameSnapshot f1 = new FrameSnapshot(1, 1080, 1920, 72.0, "h1", List.of(microCaption));
        AuditReport report = QueryableSceneFrameAndDefectOracle.auditFrames(List.of(f0, f1), 3);
        assertTrue(report.passed());
        assertEquals(0, report.defects().size());
    }
}
