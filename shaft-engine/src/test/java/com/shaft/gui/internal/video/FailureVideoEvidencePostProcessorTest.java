package com.shaft.gui.internal.video;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Unit tests for {@link FailureVideoEvidencePostProcessor} (#8612 / #8613).
 */
public class FailureVideoEvidencePostProcessorTest {

    private static final String SAMPLE_PROBE_JSON = """
            {
              "format": {"duration": "12.500"},
              "streams": [
                {"codec_type": "video", "codec_name": "h264", "pix_fmt": "yuv420p", "color_transfer": "bt709", "width": 1280, "height": 720},
                {"codec_type": "audio", "codec_name": "aac"}
              ]
            }
            """;

    private static final String HDR_PROBE_JSON = """
            {
              "format": {"duration": "8.000"},
              "streams": [
                {"codec_type": "video", "codec_name": "hevc", "pix_fmt": "yuv420p10le", "color_transfer": "smpte2084", "width": 1920, "height": 1080}
              ]
            }
            """;

    @Test
    public void happyPathSmartCutLookSheetAndVdcReceiptWithStubExecutor() throws Exception {
        Path temp = Files.createTempDirectory("shaft-video-vdc-");
        try {
            Path input = Files.writeString(temp.resolve("recording.mp4"), "raw-mp4-data", StandardCharsets.UTF_8);
            Path outDir = temp.resolve("out");
            List<List<String>> recordedCmds = new ArrayList<>();

            FailureVideoEvidencePostProcessor processor = new FailureVideoEvidencePostProcessor(
                    "ffmpeg", "ffprobe", (cmd, timeout) -> {
                recordedCmds.add(cmd);
                if (cmd.contains("-version")) {
                    return new FailureVideoEvidencePostProcessor.CommandOutput(0, "ffmpeg version 7.0", "", false);
                }
                if (cmd.contains("-filters")) {
                    return new FailureVideoEvidencePostProcessor.CommandOutput(0, " drawtext ", "", false);
                }
                if (cmd.getFirst().equals("ffprobe")) {
                    return new FailureVideoEvidencePostProcessor.CommandOutput(0, SAMPLE_PROBE_JSON, "", false);
                }
                try {
                    Files.writeString(Path.of(cmd.getLast()), "derived-artifact", StandardCharsets.UTF_8);
                } catch (Exception ex) {
                    return new FailureVideoEvidencePostProcessor.CommandOutput(1, "", ex.getMessage(), false);
                }
                return new FailureVideoEvidencePostProcessor.CommandOutput(0, "", "", false);
            }, 10L);

            Assert.assertEquals(processor.probeToolchainState(), "available");
            FailureVideoEvidencePostProcessor.PostProcessResult result =
                    processor.processFailureVideo(input, outDir, "CheckoutTest#pay", 10.0, null);

            Assert.assertEquals(result.status(), "ok");
            Assert.assertFalse(result.outputIdentity().isEmpty());
            Assert.assertTrue(Files.isRegularFile(result.vdcReceiptPath()));
            Assert.assertTrue(result.unverified().contains("visual_layout_correctness"));
            Assert.assertTrue(recordedCmds.stream().anyMatch(c -> c.contains("-protocol_whitelist") && c.contains("file")));
            Assert.assertTrue(recordedCmds.stream().anyMatch(c -> c.contains("-nostdin")));

            // Tail sentinel (-1.0) anchors to recording duration; non-finite rejected
            Assert.assertEquals(processor.processFailureVideo(input, outDir, "TailCase", -1.0, null).status(), "ok");
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> processor.processFailureVideo(input, outDir, "NanCase", Double.NaN, null));
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> processor.processFailureVideo(input, outDir, "InfCase", Double.POSITIVE_INFINITY, null));
            Assert.assertNull(FailureVideoEvidencePostProcessor.parseProbeJson("{\"duration\":\"1.2.3\",\"width\":99999999999999}"));

            // Stale expected identity fails closed as identity_mismatch
            FailureVideoEvidencePostProcessor.PostProcessResult stale =
                    processor.processFailureVideo(input, outDir, "CheckoutTest#pay", 10.0, "999:111");
            Assert.assertEquals(stale.status(), "identity_mismatch");
            Assert.assertEquals(stale.errorKind(), "identity_mismatch");
        } finally {
            deleteTree(temp);
        }
    }

    @Test
    public void guardsInputHygieneTimeoutsHdrFilterAndMissingFfmpeg() throws Exception {
        Path temp = Files.createTempDirectory("shaft-video-guard-");
        try {
            Path input = Files.writeString(temp.resolve("case1-failure-clip.mp4"), "raw", StandardCharsets.UTF_8);
            FailureVideoEvidencePostProcessor missingTool = new FailureVideoEvidencePostProcessor(
                    "ffmpeg", "ffprobe",
                    (cmd, timeout) -> new FailureVideoEvidencePostProcessor.CommandOutput(127, "", "not found", false),
                    5L);
            Assert.assertEquals(missingTool.probeToolchainState(), "missing");

            // output_is_input must be refused
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> missingTool.processFailureVideo(input, temp, "case1", 1.0, null));

            // URL and playlist inputs refused
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> missingTool.processFailureVideo(Path.of("playlist.m3u8"), temp.resolve("o"), "case1", 1.0, null));

            // Missing ffmpeg skips cleanly
            FailureVideoEvidencePostProcessor.PostProcessResult skipped =
                    missingTool.processFailureVideo(input, temp.resolve("sub"), "other", 2.0, null);
            Assert.assertEquals(skipped.status(), "skipped_ffmpeg_unavailable");

            // Timeout triggers cleanup & error.kind = timeout
            FailureVideoEvidencePostProcessor timeoutProc = new FailureVideoEvidencePostProcessor(
                    "ffmpeg", "ffprobe", (cmd, t) -> {
                if (cmd.contains("-version")) {
                    return new FailureVideoEvidencePostProcessor.CommandOutput(0, "ok", "", false);
                }
                if (cmd.getFirst().equals("ffprobe")) {
                    return new FailureVideoEvidencePostProcessor.CommandOutput(0, HDR_PROBE_JSON, "", false);
                }
                return new FailureVideoEvidencePostProcessor.CommandOutput(-1, "", "timed out", true);
            }, 5L);
            FailureVideoEvidencePostProcessor.PostProcessResult timedOut =
                    timeoutProc.processFailureVideo(input, temp.resolve("to"), "slow", 2.0, null);
            Assert.assertEquals(timedOut.errorKind(), "timeout");

            // HDR filter includes tonemap=hable; --no-timecode fallback omits drawtext
            String hdrFilter = FailureVideoEvidencePostProcessor.buildLookFilter(true, false);
            Assert.assertTrue(hdrFilter.contains("tonemap=hable"));
            Assert.assertFalse(hdrFilter.contains("drawtext"));
            Assert.assertTrue(hdrFilter.contains("tile=3x2"));

            FailureVideoEvidencePostProcessor.ProbeMetadata hdrMeta =
                    FailureVideoEvidencePostProcessor.parseProbeJson(HDR_PROBE_JSON);
            Assert.assertNotNull(hdrMeta);
            Assert.assertTrue(hdrMeta.isHdr());
            Assert.assertFalse(hdrMeta.hasAudio());
            Assert.assertFalse(FailureVideoEvidencePostProcessor.computeOutputIdentity(input).isEmpty());
            Assert.assertNull(FailureVideoEvidencePostProcessor.parseProbeJson("{}"));

            // Real default constructor probe + failure branches
            assertFailureBranches(input, temp);
        } finally {
            deleteTree(temp);
        }
    }

    private static void assertFailureBranches(Path input, Path temp) throws Exception {
        FailureVideoEvidencePostProcessor realProc = new FailureVideoEvidencePostProcessor();
        Assert.assertTrue(List.of("available", "missing", "unknown").contains(realProc.probeToolchainState()));

        FailureVideoEvidencePostProcessor unknownTool = new FailureVideoEvidencePostProcessor(
                "ffmpeg", "ffprobe",
                (cmd, t) -> new FailureVideoEvidencePostProcessor.CommandOutput(-1, "", "", true), 2L);
        Assert.assertEquals(unknownTool.probeToolchainState(), "unknown");

        FailureVideoEvidencePostProcessor probeFail = new FailureVideoEvidencePostProcessor(
                "ffmpeg", "ffprobe", (cmd, t) -> cmd.contains("-version")
                ? new FailureVideoEvidencePostProcessor.CommandOutput(0, "ok", "", false)
                : new FailureVideoEvidencePostProcessor.CommandOutput(1, "", "err", false), 5L);
        Assert.assertEquals(probeFail.processFailureVideo(input, temp.resolve("pf"), "t1", 1.0, null).status(),
                "not_measured");

        FailureVideoEvidencePostProcessor cutFail = new FailureVideoEvidencePostProcessor(
                "ffmpeg", "ffprobe", (cmd, t) -> {
            if (cmd.contains("-version") || cmd.getFirst().equals("ffprobe")) {
                return new FailureVideoEvidencePostProcessor.CommandOutput(0, SAMPLE_PROBE_JSON, "", false);
            }
            return new FailureVideoEvidencePostProcessor.CommandOutput(1, "", "cut err", false);
        }, 5L);
        Assert.assertEquals(cutFail.processFailureVideo(input, temp.resolve("cf"), "t2", 1.0, null).errorKind(),
                "ffmpeg_error");

        FailureVideoEvidencePostProcessor lookFail = new FailureVideoEvidencePostProcessor(
                "ffmpeg", "ffprobe", FailureVideoEvidencePostProcessorTest::simulateLookFailure, 5L);
        Assert.assertEquals(lookFail.processFailureVideo(input, temp.resolve("lf"), "t3", 1.0, null).errorKind(),
                "ffmpeg_error");

        // Missing file, directory input, URL/playlist inputs, symlink input, and no-drawtext fallback
        Assert.assertThrows(java.io.IOException.class,
                () -> lookFail.processFailureVideo(temp.resolve("absent.mp4"), temp.resolve("o1"), "t", 1.0, null));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> lookFail.processFailureVideo(temp, temp.resolve("o2"), "t", 1.0, null));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> lookFail.processFailureVideo(Path.of("stream.pls"), temp.resolve("o3"), "t", 1.0, null));

        // No drawtext filter available + blank caseId + failureTimeSec == 0.0 + failureTimeSec > duration
        FailureVideoEvidencePostProcessor noDrawtext = new FailureVideoEvidencePostProcessor(
                "ffmpeg", "ffprobe", (cmd, t) -> {
            if (cmd.contains("-version")) {
                return new FailureVideoEvidencePostProcessor.CommandOutput(0, "ok", "", false);
            }
            if (cmd.contains("-filters")) {
                return new FailureVideoEvidencePostProcessor.CommandOutput(0, "scale", "", false);
            }
            if (cmd.getFirst().equals("ffprobe")) {
                return new FailureVideoEvidencePostProcessor.CommandOutput(0, SAMPLE_PROBE_JSON, "", false);
            }
            try {
                Files.writeString(Path.of(cmd.getLast()), "derived", StandardCharsets.UTF_8);
            } catch (Exception ex) {
                return new FailureVideoEvidencePostProcessor.CommandOutput(1, "", String.valueOf(ex.getMessage()), false);
            }
            return new FailureVideoEvidencePostProcessor.CommandOutput(0, "", "", false);
        }, 5L);
        Assert.assertEquals(noDrawtext.processFailureVideo(input, temp.resolve("nd"), "   ", 0.0, null).status(), "ok");
        Assert.assertEquals(noDrawtext.processFailureVideo(input, temp.resolve("nd2"), "end", 99.0, null).status(), "ok");

        // Symlink clip/look/receipt outputs refused
        Path symOutDir = Files.createDirectories(temp.resolve("sym-out"));
        try {
            Path symInput = Files.createSymbolicLink(temp.resolve("in-link.mp4"), input);
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> noDrawtext.processFailureVideo(symInput, symOutDir, "s0", 1.0, null));
            Path realFile = Files.writeString(temp.resolve("real-target.mp4"), "x", StandardCharsets.UTF_8);
            Files.createSymbolicLink(symOutDir.resolve("s1-failure-clip.mp4"), realFile);
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> noDrawtext.processFailureVideo(input, symOutDir, "s1", 1.0, null));
        } catch (UnsupportedOperationException ignored) {
            // Skip symlink check on unsupported filesystems
        }
    }

    private static FailureVideoEvidencePostProcessor.CommandOutput simulateLookFailure(List<String> cmd, long t) {
        if (cmd.contains("-version") || cmd.contains("-filters") || cmd.getFirst().equals("ffprobe")) {
            return new FailureVideoEvidencePostProcessor.CommandOutput(0, SAMPLE_PROBE_JSON, "", false);
        }
        if (cmd.contains("-c")) {
            try {
                Files.writeString(Path.of(cmd.getLast()), "clip", StandardCharsets.UTF_8);
            } catch (Exception ignored) { }
            return new FailureVideoEvidencePostProcessor.CommandOutput(0, "", "", false);
        }
        return new FailureVideoEvidencePostProcessor.CommandOutput(1, "", "look err", false);
    }

    private static void deleteTree(Path root) throws Exception {
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
