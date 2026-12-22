package com.shaft.test.unittests;

import com.shaft.tools.io.edl.ActionEdlAndOtioExporter;
import com.shaft.tools.io.edl.ActionMarkerRecorder;
import com.shaft.tools.io.edl.MediaAcceptanceSidecar;
import com.shaft.tools.io.internal.AllureAttachments;
import com.shaft.validation.ValidationEnums;
import com.shaft.validation.Validations;
import com.shaft.validation.media.VideoAssertion;
import com.shaft.validation.media.VideoFrameDecoder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.List;

public class LiveMediaAcceptanceUnitTest {
    @Test
    public void recordedMarkersReachSidecarAndFluentVideoAssertionsPass() throws Exception {
        ActionMarkerRecorder.clearMarkers();
        ActionMarkerRecorder.beginTimeline();
        ActionMarkerRecorder.beginTimeline();
        ActionMarkerRecorder.recordAction("click", "Login");
        ActionMarkerRecorder.recordAction("click", "Submit", 12, 40, 80, 24);
        ActionMarkerRecorder.recordAction(null, null);
        List<ActionEdlAndOtioExporter.ActionMarker> snapshot = ActionMarkerRecorder.snapshotMarkers();
        Assert.assertEquals(snapshot.size(), 3);
        Assert.assertEquals(snapshot.get(0).action(), "click");
        Assert.assertEquals(snapshot.get(1).focusX(), 12);
        Assert.assertEquals(snapshot.get(1).focusY(), 40);
        Assert.assertEquals(snapshot.get(1).focusW(), 80);
        Assert.assertEquals(snapshot.get(1).focusH(), 24);
        Assert.assertEquals(snapshot.get(1).layout(), "split");
        Assert.assertEquals(snapshot.get(2).action(), "assert");

        Path dir = Files.createTempDirectory("shaft-media");
        Path recording = dir.resolve("run.mp4");
        Files.writeString(recording, "video");
        Assert.assertTrue(MediaAcceptanceSidecar.write(recording, List.of()));
        String edl = Files.readString(dir.resolve("edl.json"));
        Assert.assertTrue(edl.contains("\"action\":\"click\""));
        Assert.assertTrue(edl.contains("Login"));
        Assert.assertTrue(edl.contains("\"focus_rect\":[12,40,80,24]"));
        Assert.assertTrue(edl.contains("\"layout\":\"split\""));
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
        try {
            System.setProperty("shaft.media.ffmpeg", dir.resolve("missing-ffmpeg").toString());
            System.setProperty("shaft.media.ffprobe", dir.resolve("missing-ffprobe").toString());
            Assert.assertTrue(VideoFrameDecoder.decodeFrames(fakeMp4).isEmpty());
            Assert.assertEquals(VideoFrameDecoder.readPtsSeconds(fakeMp4).length, 0);
            Path failingFfmpeg = writeStub(dir.resolve("fail-ffmpeg"), "#!/bin/sh\nexit 1\n");
            Path failingFfprobe = writeStub(dir.resolve("fail-ffprobe"), "#!/bin/sh\nexit 1\n");
            System.setProperty("shaft.media.ffmpeg", failingFfmpeg.toString());
            System.setProperty("shaft.media.ffprobe", failingFfprobe.toString());
            Assert.assertTrue(VideoFrameDecoder.decodeFrames(fakeMp4).isEmpty());
            Assert.assertEquals(VideoFrameDecoder.readPtsSeconds(fakeMp4).length, 0);
        } finally {
            System.clearProperty("shaft.media.ffmpeg");
            System.clearProperty("shaft.media.ffprobe");
        }

        Validations.assertThat().video(frames.toString()).ptsAreMonotonic(30.0).perform();
        Validations.assertThat().animation(frames).hasNoStutterSpike().perform();
        Validations.assertThat().animation(frames.toString()).hasNoStutterSpike().perform();
        Validations.assertThat().browser(org.mockito.Mockito.mock(org.openqa.selenium.WebDriver.class))
                .animation(frames).hasNoStutterSpike().perform();
        Validations.assertThat().browser(org.mockito.Mockito.mock(org.openqa.selenium.WebDriver.class))
                .animation(frames.toString()).hasNoStutterSpike().perform();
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
        Files.writeString(mp4, "video");
        Path frame = dir.resolve("frame.png");
        writeSolid(frame, 80);
        Path ffmpeg = writeStub(dir.resolve("ffmpeg-stub"),
                "#!/bin/sh\nout=\"\"\nfor arg in \"$@\"; do out=\"$arg\"; done\n"
                        + "dir=$(dirname \"$out\")\ni=1\n"
                        + "while [ \"$i\" -le 6 ]; do\n"
                        + "  n=$(printf '%04d' \"$i\")\n"
                        + "  cp \"" + frame.toAbsolutePath() + "\" \"$dir/frame-$n.png\"\n"
                        + "  i=$((i+1))\n"
                        + "done\n");
        Path ffprobe = writeStub(dir.resolve("ffprobe-stub"),
                "#!/bin/sh\nprintf '0.000000,\\n0.033333\\n0.066667\\n0.100000\\n0.133333\\n0.166667\\nN/A\\n'\n");
        System.setProperty("shaft.media.ffmpeg", ffmpeg.toString());
        System.setProperty("shaft.media.ffprobe", ffprobe.toString());
        try {
            Assert.assertFalse(VideoFrameDecoder.decodeFrames(mp4).isEmpty());
            Assert.assertTrue(VideoFrameDecoder.readPtsSeconds(mp4).length > 0);
            Validations.assertThat().video(mp4).ptsAreMonotonic(30.0).perform();
        } finally {
            System.clearProperty("shaft.media.ffmpeg");
            System.clearProperty("shaft.media.ffprobe");
        }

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
        try (MockedStatic<AllureAttachments> allure = Mockito.mockStatic(AllureAttachments.class)) {
            try {
                Validations.assertThat().video(shortFrames).hasNoStutterSpike().perform();
            } catch (AssertionError expected) {
                shortFailed = true;
            }
            allure.verify(() -> AllureAttachments.add(Mockito.eq("timeline_view"), Mockito.eq("image/png"),
                    Mockito.any(byte[].class), Mockito.eq(".png")));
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
    public void sidecarAndDecoderRejectIncompletePathsAndUnsafeMediaBinaries() throws Exception {
        Assert.assertFalse(MediaAcceptanceSidecar.write(null, List.of()));
        Assert.assertFalse(MediaAcceptanceSidecar.write(Path.of("/"), List.of()));
        Path missing = Files.createTempDirectory("shaft-media-miss").resolve("absent.mp4");
        Assert.assertFalse(MediaAcceptanceSidecar.write(missing, List.of()));
        Assert.assertFalse(MediaAcceptanceSidecar.ptsAccepted(null, 30.0));
        Assert.assertFalse(MediaAcceptanceSidecar.ptsAccepted(Path.of("/"), 30.0));
        Path dir = Files.createTempDirectory("shaft-media-empty");
        Path recording = dir.resolve("run.mp4");
        Files.writeString(recording, "video");
        ActionMarkerRecorder.clearMarkers();
        Assert.assertTrue(MediaAcceptanceSidecar.write(recording, List.of()));
        Assert.assertTrue(Files.readString(dir.resolve("edl.json")).contains("run.mp4"));
        Assert.assertTrue(MediaAcceptanceSidecar.ptsAccepted(recording, 30.0));
        Assert.assertTrue(VideoFrameDecoder.decodeFrames(Path.of("/")).isEmpty());
        Assert.assertEquals(VideoFrameDecoder.readPtsSeconds(Path.of("/")).length, 0);
        Path fakeMp4 = dir.resolve("fake.mp4");
        Files.writeString(fakeMp4, "video");
        try {
            System.setProperty("shaft.media.ffmpeg", "ffmpeg;rm");
            System.setProperty("shaft.media.ffprobe", "ffprobe;rm");
            VideoFrameDecoder.decodeFrames(fakeMp4);
            VideoFrameDecoder.readPtsSeconds(fakeMp4);
            System.setProperty("shaft.media.ffmpeg", "ffmpeg");
            System.setProperty("shaft.media.ffprobe", "ffprobe");
            VideoFrameDecoder.decodeFrames(fakeMp4);
            VideoFrameDecoder.readPtsSeconds(fakeMp4);
        } finally {
            System.clearProperty("shaft.media.ffmpeg");
            System.clearProperty("shaft.media.ffprobe");
        }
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
        boolean sourcedFailed = false;
        try {
            new VideoAssertion(ValidationEnums.ValidationCategory.HARD_ASSERT, false, "media failed",
                    java.nio.file.Path.of("missing-timeline.mp4"), 0).perform();
        } catch (AssertionError expected) {
            sourcedFailed = true;
        }
        Assert.assertTrue(sourcedFailed);
    }

    private static Path writeStub(Path path, String script) throws Exception {
        Files.writeString(path, script, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(path, EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        return path;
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
