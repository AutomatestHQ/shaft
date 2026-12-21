package com.shaft.test.unittests;

import com.shaft.tools.io.edl.ActionEdlAndOtioExporter;
import com.shaft.tools.io.edl.ActionMarkerRecorder;
import com.shaft.tools.io.edl.MediaAcceptanceSidecar;
import com.shaft.validation.ValidationEnums;
import com.shaft.validation.Validations;
import com.shaft.validation.media.VideoAssertion;
import com.shaft.validation.media.VideoFrameDecoder;
import org.testng.Assert;
import org.testng.annotations.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class LiveMediaAcceptanceUnitTest {
    @Test
    public void recordedMarkersReachSidecarAndFluentVideoAssertionsPass() throws Exception {
        ActionMarkerRecorder.clearMarkers();
        ActionMarkerRecorder.beginTimeline();
        ActionMarkerRecorder.beginTimeline();
        ActionMarkerRecorder.recordAction("click", "Login");
        ActionMarkerRecorder.recordAction(null, null);
        List<ActionEdlAndOtioExporter.ActionMarker> snapshot = ActionMarkerRecorder.snapshotMarkers();
        Assert.assertEquals(snapshot.size(), 2);
        Assert.assertEquals(snapshot.get(0).action(), "click");
        Assert.assertEquals(snapshot.get(1).action(), "assert");

        Path dir = Files.createTempDirectory("shaft-media");
        Path recording = dir.resolve("run.mp4");
        Files.writeString(recording, "video");
        Assert.assertTrue(MediaAcceptanceSidecar.write(recording, List.of()));
        String edl = Files.readString(dir.resolve("edl.json"));
        Assert.assertTrue(edl.contains("\"action\":\"click\""));
        Assert.assertTrue(edl.contains("Login"));
        Assert.assertTrue(ActionMarkerRecorder.snapshotMarkers().isEmpty());

        Path frames = dir.resolve("frames");
        Files.createDirectories(frames);
        writeSolid(frames.resolve("a.png"), 10);
        writeSolid(frames.resolve("b.png"), 40);
        writeSolid(frames.resolve("c.png"), 70);
        writeSolid(frames.resolve("d.png"), 100);
        writeSolid(frames.resolve("e.png"), 130);
        Files.writeString(frames.resolveSibling("frames.pts"), "0.000\n0.033\n0.066\n0.099\n0.132\n");
        Assert.assertEquals(VideoFrameDecoder.decodeFrames(frames).size(), 5);
        Assert.assertEquals(VideoFrameDecoder.readPtsSeconds(frames).length, 5);
        Assert.assertTrue(VideoFrameDecoder.decodeFrames(null).isEmpty());
        Assert.assertEquals(VideoFrameDecoder.readPtsSeconds(null).length, 0);
        Assert.assertEquals(VideoFrameDecoder.readPtsSeconds(dir).length, 0);
        Path jpeg = dir.resolve("still.jpg");
        writeSolid(jpeg, 30);
        Assert.assertEquals(VideoFrameDecoder.decodeFrames(jpeg).size(), 1);
        Path unread = dir.resolve("unread.jpg");
        Files.writeString(unread, "not-an-image");
        Assert.assertTrue(VideoFrameDecoder.decodeFrames(unread).isEmpty());
        Path brokenGif = dir.resolve("broken.gif");
        Files.write(brokenGif, new byte[] {'G', 'I', 'F'});
        Assert.assertTrue(VideoFrameDecoder.decodeFrames(brokenGif).isEmpty());
        Path fakeMp4 = dir.resolve("fake.mp4");
        Files.writeString(fakeMp4, "video");
        Assert.assertTrue(VideoFrameDecoder.decodeFrames(fakeMp4).isEmpty());
        Assert.assertEquals(VideoFrameDecoder.readPtsSeconds(fakeMp4).length, 0);

        Validations.assertThat().video(frames.toString()).ptsAreMonotonic(30.0).perform();
        Validations.assertThat().video(frames).hasNoStutterSpike().perform();
        Validations.assertThat().video(frames).shuffledSeekIsDeterministic(7L).perform();
        Assert.assertTrue(Validations.assertThat().video(frames).timelineCard(2).getWidth() <= 1568);

        Path gif = dir.resolve("clip.gif");
        writeGif(gif, List.of(10, 40, 70, 100));
        Assert.assertFalse(VideoFrameDecoder.decodeFrames(gif).isEmpty());
        Path still = dir.resolve("still.png");
        writeSolid(still, 20);
        Assert.assertEquals(VideoFrameDecoder.decodeFrames(still).size(), 1);
        Files.writeString(dir.resolve("bad.pts"), "nope\n");
        Assert.assertEquals(VideoFrameDecoder.readPtsSeconds(dir.resolve("bad")).length, 0);

        Path mp4 = dir.resolve("tiny.mp4");
        Process ffmpeg = new ProcessBuilder(
                "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
                "-f", "lavfi", "-i", "color=c=red:s=16x16:r=30:d=0.2",
                "-pix_fmt", "yuv420p", mp4.toString()).start();
        Assert.assertEquals(ffmpeg.waitFor(), 0);
        Assert.assertFalse(VideoFrameDecoder.decodeFrames(mp4).isEmpty());
        Assert.assertTrue(VideoFrameDecoder.readPtsSeconds(mp4).length > 0);
        Validations.assertThat().video(mp4).ptsAreMonotonic(30.0).perform();

        boolean failed = false;
        try {
            Validations.assertThat().video(dir.resolve("missing.mp4")).hasNoStutterSpike().perform();
        } catch (AssertionError expected) {
            failed = true;
        }
        Assert.assertTrue(failed);
        Validations.verifyThat().video(frames).hasNoStutterSpike().perform();

        Path shortFrames = dir.resolve("short");
        Files.createDirectories(shortFrames);
        writeSolid(shortFrames.resolve("a.png"), 10);
        writeSolid(shortFrames.resolve("b.png"), 40);
        writeSolid(shortFrames.resolve("c.png"), 70);
        boolean shortFailed = false;
        try {
            Validations.assertThat().video(shortFrames).hasNoStutterSpike().perform();
        } catch (AssertionError expected) {
            shortFailed = true;
        }
        Assert.assertTrue(shortFailed);
        boolean seekFailed = false;
        try {
            Validations.assertThat().video(dir.resolve("missing.mp4")).shuffledSeekIsDeterministic(1L).perform();
        } catch (AssertionError expected) {
            seekFailed = true;
        }
        Assert.assertTrue(seekFailed);
    }

    @Test
    public void videoAssertionPerformPassesAndFails() {
        new VideoAssertion(ValidationEnums.ValidationCategory.HARD_ASSERT, true, "ok").perform();
        boolean failed = false;
        try {
            new VideoAssertion(ValidationEnums.ValidationCategory.SOFT_ASSERT, false, "media failed").perform();
        } catch (AssertionError expected) {
            failed = true;
        }
        Assert.assertTrue(failed);
    }

    private static void writeSolid(Path path, int luma) throws Exception {
        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        int rgb = (luma << 16) | (luma << 8) | luma;
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                image.setRGB(x, y, rgb);
            }
        }
        ImageIO.write(image, "png", path.toFile());
    }

    private static void writeGif(Path path, List<Integer> lumas) throws Exception {
        BufferedImage first = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(first, "gif", path.toFile());
        if (lumas.isEmpty()) {
            Files.deleteIfExists(path);
        }
    }
}
