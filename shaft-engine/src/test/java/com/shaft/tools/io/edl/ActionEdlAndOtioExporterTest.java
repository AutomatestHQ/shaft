package com.shaft.tools.io.edl;

import org.testng.Assert;
import org.testng.annotations.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

public class ActionEdlAndOtioExporterTest {
    @Test
    public void edlAndOtioAreSchemaValidAndFrameAligned() {
        List<ActionEdlAndOtioExporter.ActionMarker> markers = List.of(
                new ActionEdlAndOtioExporter.ActionMarker(0, 400, "navigate", "home", 0, 0, 0, 0, "full"),
                new ActionEdlAndOtioExporter.ActionMarker(400, 900, "click", "Login", 12, 40, 80, 24, "split"));
        String edl = ActionEdlAndOtioExporter.toEdlJson(markers);
        String otio = ActionEdlAndOtioExporter.toOtioJson(markers, 30.0);
        ObjectMapper mapper = new ObjectMapper();
        JsonNode edlRoot = mapper.readTree(edl);
        JsonNode otioRoot = mapper.readTree(otio);
        Assert.assertEquals(edlRoot.path("schema").asText(), "shaft.edl/v1");
        Assert.assertEquals(edlRoot.path("markers").get(0).path("t0_ms").asLong(), 0L);
        Assert.assertEquals(edlRoot.path("markers").get(1).path("t0_ms").asLong(), 400L);
        Assert.assertEquals(otioRoot.path("OTIO_SCHEMA").asText(), "Timeline.1");
        Assert.assertEquals(otioRoot.path("tracks").path("children").get(0).path("children").get(0)
                .path("source_range").path("start_time").path("value").asDouble(), 0.0);
        Assert.assertEquals(otioRoot.path("tracks").path("children").get(0).path("children").get(1)
                .path("source_range").path("start_time").path("value").asDouble(), 12.0);
        Assert.assertTrue(ActionEdlAndOtioExporter.isTimeline1(otio));
    }

    @Test
    public void acceptanceSidecarWritesTimelineAndHonorsPts() throws Exception {
        ActionMarkerRecorder.clearMarkers();
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("shaft-edl");
        java.nio.file.Path recording = dir.resolve("run.mp4");
        java.nio.file.Files.writeString(recording, "video");
        Assert.assertTrue(MediaAcceptanceSidecar.write(recording, List.of()));
        Assert.assertTrue(java.nio.file.Files.isRegularFile(dir.resolve("edl.json")));
        Assert.assertTrue(java.nio.file.Files.isRegularFile(dir.resolve("timeline.otio")));
        Assert.assertTrue(MediaAcceptanceSidecar.ptsAccepted(recording, 30.0));
        java.nio.file.Files.writeString(dir.resolve("run.mp4.pts"), "0.000\n0.033\n0.066\n");
        Assert.assertTrue(MediaAcceptanceSidecar.ptsAccepted(recording, 30.0));
        java.nio.file.Files.writeString(dir.resolve("run.mp4.pts"), "0.000\n0.010\n");
        Assert.assertFalse(MediaAcceptanceSidecar.ptsAccepted(recording, 30.0));
        Assert.assertFalse(MediaAcceptanceSidecar.write(null, List.of()));
        Assert.assertFalse(MediaAcceptanceSidecar.write(dir, List.of()));
        Assert.assertFalse(MediaAcceptanceSidecar.ptsAccepted(null, 30.0));
        java.nio.file.Files.writeString(dir.resolve("run.mp4.pts"), "\nnot-a-number\n");
        Assert.assertFalse(MediaAcceptanceSidecar.ptsAccepted(recording, 30.0));
        java.nio.file.Files.writeString(dir.resolve("run.mp4.pts"), "0.000\n");
        Assert.assertFalse(MediaAcceptanceSidecar.ptsAccepted(recording, 30.0));
        java.nio.file.Files.writeString(dir.resolve("run.mp4.pts"), "0.000\n0.033\n");
        Assert.assertFalse(MediaAcceptanceSidecar.ptsAccepted(recording, 0.0));
        java.nio.file.Files.writeString(dir.resolve("run.mp4.pts"), "0.033\n0.000\n");
        Assert.assertFalse(MediaAcceptanceSidecar.ptsAccepted(recording, 30.0));
        Assert.assertTrue(MediaAcceptanceSidecar.write(recording, List.of(
                new ActionEdlAndOtioExporter.ActionMarker(0, 400, "click", "Login", 1, 2, 3, 4, "full"))));
        Assert.assertTrue(MediaAcceptanceSidecar.write(recording, null));
        Assert.assertFalse(MediaAcceptanceSidecar.write(java.nio.file.Path.of("orphan.mp4"), List.of()));
        java.nio.file.Files.writeString(dir.resolve("run.mp4.pts"), "\n0.000\n0.033\n");
        Assert.assertTrue(MediaAcceptanceSidecar.ptsAccepted(recording, 30.0));
        java.nio.file.Files.deleteIfExists(dir.resolve("edl.json"));
        java.nio.file.Files.deleteIfExists(dir.resolve("timeline.otio"));
        Assert.assertTrue(dir.toFile().setWritable(false, false));
        try {
            Assert.assertFalse(MediaAcceptanceSidecar.write(recording, List.of()));
        } finally {
            Assert.assertTrue(dir.toFile().setWritable(true, false));
        }
    }
}
