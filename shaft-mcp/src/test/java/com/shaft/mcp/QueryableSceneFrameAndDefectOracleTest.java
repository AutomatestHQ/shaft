package com.shaft.mcp;

import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.AuditReport;
import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.DefectFinding;
import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.FrameSnapshot;
import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.NodeRole;
import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.SceneNodeSnapshot;
import com.shaft.mcp.QueryableSceneFrameAndDefectOracle.Severity;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryableSceneFrameAndDefectOracleTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void detectsOverflowContrastSafeZoneFreezeAndShortCaptionWithValidJson() {
        SceneNodeSnapshot badWordmark = new SceneNodeSnapshot(
                "brand-wordmark\n\"ctrl\u0001", NodeRole.COLD_OPEN_WORDMARK,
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
        assertEquals(5, report.defects().size());
        JsonNode root = MAPPER.readTree(report.toJson());
        assertEquals(QueryableSceneFrameAndDefectOracle.SCHEMA, root.path("schema").asText());
        assertEquals(3, root.path("framesAudited").asInt());
        assertEquals(5, root.path("defectCount").asInt());
        assertEquals("brand-wordmark\n\"ctrl\u0001", root.path("defects").get(0).path("targetId").asText());
        assertEquals("P0", root.path("defects").get(0).path("severity").asText());
        assertTrue(report.toJson().contains("TEXT_BOX_OVERFLOW"));
        assertTrue(report.toJson().contains("SAFE_VIEWPORT_BREACH"));
        assertTrue(report.toJson().contains("CONTRAST_BELOW_THRESHOLD"));
        assertTrue(report.toJson().contains("CAPTION_DURATION_TOO_SHORT"));
        assertTrue(report.toJson().contains("FROZEN_FRAME_STALL"));
    }

    @Test
    void honorsShortUtteranceGraceBoundariesAndPassesCleanFrames() {
        // "Go!" has length 3 -> req = (3/17.0) - 0.10 = 0.07647s; 0.09 passes, 0.07 fails.
        SceneNodeSnapshot okCaption = new SceneNodeSnapshot(
                "cap-ok", NodeRole.CAPTION,
                80, 1400, 1000, 1520, 120, 60,
                "#F8FAFC", "#0F172A", "Go!", 0.09
        );
        SceneNodeSnapshot tooShort = new SceneNodeSnapshot(
                "cap-short", NodeRole.CAPTION,
                80, 1400, 1000, 1520, 120, 60,
                "#F8FAFC", "#0F172A", "Go!", 0.07
        );
        AuditReport clean = QueryableSceneFrameAndDefectOracle.auditFrames(
                List.of(new FrameSnapshot(0, 1080, 1920, 72.0, "h0", List.of(okCaption)),
                        new FrameSnapshot(1, 1080, 1920, 72.0, "h1", List.of(okCaption))), 3);
        assertTrue(clean.passed());
        assertEquals(0, clean.defects().size());

        AuditReport shortFail = QueryableSceneFrameAndDefectOracle.auditFrames(
                List.of(new FrameSnapshot(0, 1080, 1920, 72.0, "h0", List.of(tooShort))), 3);
        assertFalse(shortFail.passed());
        assertEquals("CAPTION_DURATION_TOO_SHORT", shortFail.defects().get(0).code());
        assertEquals(Severity.P1, shortFail.defects().get(0).severity());
    }

    @Test
    void enforcesRoleContrastThresholdsHeightOverflowAndRightBottomSafeMargin() {
        // #767676 on #FFFFFF has contrast 4.54:1 (passes normal 4.5); #777777 on #FFFFFF is 4.48:1 (fails normal, passes large 3.0).
        SceneNodeSnapshot normalFail = new SceneNodeSnapshot(
                "norm", NodeRole.NORMAL_TEXT, 100, 100, 500, 200, 100, 220, "#777777", "#FFFFFF", "x", 0.0);
        SceneNodeSnapshot largePass = new SceneNodeSnapshot(
                "large", NodeRole.LARGE_TEXT, 100, 100, 1020, 1860, 100, 50, "#777777", "#FFFFFF", "x", 0.0);
        SceneNodeSnapshot stageFail = new SceneNodeSnapshot(
                "stage", NodeRole.STAGE_CARD, 100, 100, 500, 200, 100, 50, "#777777", "#FFFFFF", "x", 0.0);
        AuditReport report = QueryableSceneFrameAndDefectOracle.auditFrames(
                List.of(new FrameSnapshot(0, 1080, 1920, 72.0, "h0", List.of(normalFail, largePass, stageFail))), 2);
        List<String> codes = report.defects().stream().map(DefectFinding::targetId).toList();
        assertEquals(List.of("norm", "norm", "large", "stage"), codes);
        assertTrue(QueryableSceneFrameAndDefectOracle.auditFrames(List.of(), 2).passed());
    }

    @Test
    void rejectsNonFiniteInvertedNegativeSignedHexAndNullInputs() {
        assertThrows(IllegalArgumentException.class, () -> new SceneNodeSnapshot(
                "n", NodeRole.NORMAL_TEXT, Double.NaN, 0, 10, 10, 5, 5, null, null, null, 0));
        assertThrows(IllegalArgumentException.class, () -> new SceneNodeSnapshot(
                "n", NodeRole.NORMAL_TEXT, 20, 0, 10, 10, 5, 5, null, null, null, 0));
        assertThrows(IllegalArgumentException.class, () -> new SceneNodeSnapshot(
                "n", NodeRole.CAPTION, 0, 0, 10, 10, 5, 5, null, null, "hi", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new FrameSnapshot(
                0, 1080, 1920, Double.NaN, "h", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new FrameSnapshot(
                0, 1080, 1920, 0, "   ", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new FrameSnapshot(
                0, 0, 1920, 0, "h", List.of()));
        assertThrows(NullPointerException.class, () -> QueryableSceneFrameAndDefectOracle.auditFrames(
                Arrays.asList((FrameSnapshot) null), 2));
        assertThrows(IllegalArgumentException.class, () -> QueryableSceneFrameAndDefectOracle.auditFrames(
                List.of(), 1));
        assertThrows(IllegalArgumentException.class, () -> QueryableSceneFrameAndDefectOracle.computeWcagContrast(
                "#-10000", "#FFFFFF"));
        assertThrows(IllegalArgumentException.class, () -> QueryableSceneFrameAndDefectOracle.computeWcagContrast(
                "+A+B+C", "#FFFFFF"));
        assertThrows(NullPointerException.class, () -> QueryableSceneFrameAndDefectOracle.computeWcagContrast(
                null, "#FFFFFF"));
        assertThrows(NullPointerException.class, () -> new AuditReport(null, true, 0, List.of()));
        assertThrows(NullPointerException.class, () -> new DefectFinding(Severity.P0, null, 0, "t", "m", "th", "r"));
    }
}
