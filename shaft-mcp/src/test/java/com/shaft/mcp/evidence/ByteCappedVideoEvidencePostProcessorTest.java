package com.shaft.mcp.evidence;

import com.shaft.mcp.evidence.ByteCappedVideoEvidencePostProcessor.CompactionPlan;
import com.shaft.mcp.evidence.ByteCappedVideoEvidencePostProcessor.ContainerCheckResult;
import com.shaft.mcp.evidence.ByteCappedVideoEvidencePostProcessor.EvidenceProfile;
import com.shaft.mcp.evidence.ByteCappedVideoEvidencePostProcessor.HwAccel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Self-contained unit test suite for {@link ByteCappedVideoEvidencePostProcessor}.
 * Runs with pure JDK 17 (zero third-party test JAR dependencies required).
 */
public final class ByteCappedVideoEvidencePostProcessorTest {

    private ByteCappedVideoEvidencePostProcessorTest() {
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static byte[] box(String type, int payloadLen) {
        int total = 8 + payloadLen;
        ByteBuffer b = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN);
        b.putInt(total);
        b.put(type.getBytes(StandardCharsets.US_ASCII));
        return b.array();
    }

    private static byte[] syntheticMp4(boolean moovFirst) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(box("ftyp", 8));
        if (moovFirst) {
            out.write(box("moov", 16));
            out.write(box("mdat", 32));
        } else {
            out.write(box("mdat", 32));
            out.write(box("moov", 16));
        }
        return out.toByteArray();
    }

    private static byte[] syntheticGif89a(int w, int h) {
        ByteBuffer b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        b.put("GIF89a".getBytes(StandardCharsets.US_ASCII));
        b.putShort((short) w);
        b.putShort((short) h);
        b.put((byte) 0x70);
        b.put((byte) 0x00);
        b.put((byte) 0x00);
        return b.array();
    }

    /**
     * Runs the standalone pure-JDK 17 test assertions.
     *
     * @param args unused CLI arguments
     * @throws Exception if an I/O or assertion failure occurs
     */
    public static void main(String[] args) throws Exception {
        // 1. Compaction plan preserves [-5s, +2s] failure window at 1.0x speed and bppf >= 0.055.
        CompactionPlan plan = ByteCappedVideoEvidencePostProcessor.planCompaction(
                EvidenceProfile.WEBHOOK_TRIAGE, 180_000L, 120_000L, 6.0d, 64_000L);
        assertTrue(plan.segments().size() == 3, "expected 3 segments");
        var roi = plan.segments().get(1);
        assertTrue("failure_window".equals(roi.role()), "middle segment must be failure_window");
        assertTrue(roi.srcStartMs() == 115_000L && roi.srcEndMs() == 122_000L, "ROI bounds mismatch");
        assertTrue(roi.speedFactor() == 1.0d, "ROI speed must be 1.0x");
        assertTrue(roi.targetBppf() >= 0.055d, "ROI bppf must be >= 0.055");
        assertTrue(plan.totalDstDurationMs() < plan.totalSrcDurationMs(), "compacted duration must shrink");

        // 2. Timestamp remap is monotonic and maps failure timestamp inside failure window.
        long mappedFail = ByteCappedVideoEvidencePostProcessor.remapSourceTimestampMs(plan, 120_000L);
        assertTrue(mappedFail == roi.dstStartMs() + 5_000L, "failure timestamp remap mismatch");

        String json = ByteCappedVideoEvidencePostProcessor.renderTimeMapJson(plan);
        assertTrue(json.contains("\"schema\":\"evidence-time-map/v1\""), "missing time-map schema");

        // 3. Fixed-argv zero-shell FFmpeg command includes cfr + faststart + audio copy.
        List<String> argv = ByteCappedVideoEvidencePostProcessor.buildFfmpegMp4Argv(
                Path.of("/usr/bin/ffmpeg"), Path.of("/tmp/in.mp4"), Path.of("/tmp/out.mp4"), HwAccel.NVENC, plan);
        assertTrue(argv.contains("-fps_mode") && argv.contains("cfr"), "missing CFR normalization");
        assertTrue(argv.contains("-movflags") && argv.contains("+faststart"), "missing +faststart");
        assertTrue(argv.contains("h264_nvenc"), "missing NVENC encoder");

        List<String> gifArgv = ByteCappedVideoEvidencePostProcessor.buildFailureReplayGifArgv(
                Path.of("/usr/bin/ffmpeg"), Path.of("/tmp/in.mp4"), Path.of("/tmp/fail.gif"), 115_000L, 7_000L, 640, 12);
        assertTrue(gifArgv.contains("-loop") && gifArgv.contains("0"), "missing GIF loop flag");

        // 4. ISO-BMFF container faststart checks.
        ContainerCheckResult okMp4 = ByteCappedVideoEvidencePostProcessor.verifyMp4Bytes(syntheticMp4(true), 1024);
        assertTrue(okMp4.valid() && okMp4.fastStartMoovFirst(), "valid faststart MP4 rejected");
        ContainerCheckResult badOrder = ByteCappedVideoEvidencePostProcessor.verifyMp4Bytes(syntheticMp4(false), 1024);
        assertTrue(!badOrder.valid() && "moov_after_mdat".equals(badOrder.reason()), "moov-after-mdat must fail");

        // 5. GIF89a verifier.
        ContainerCheckResult okGif = ByteCappedVideoEvidencePostProcessor.verifyGif89aBytes(syntheticGif89a(640, 360), 1024, 960);
        assertTrue(okGif.valid() && okGif.gifWidth() == 640 && okGif.gifHeight() == 360, "valid GIF rejected");
        ContainerCheckResult overCap = ByteCappedVideoEvidencePostProcessor.verifyGif89aBytes(syntheticGif89a(640, 360), 8, 960);
        assertTrue(!overCap.valid() && "exceeds_byte_cap".equals(overCap.reason()), "oversized GIF must fail");

        // 6. Atomic no-follow write refuses symlinks.
        Path tmpDir = Files.createTempDirectory("vsk-shf-test-");
        try {
            Path target = tmpDir.resolve("evidence.mp4");
            ByteCappedVideoEvidencePostProcessor.writeAtomicNoFollow(target, syntheticMp4(true));
            assertTrue(Files.isRegularFile(target), "atomic file missing");
            Path link = tmpDir.resolve("evil-link.mp4");
            Files.createSymbolicLink(link, target);
            boolean threw = false;
            try {
                ByteCappedVideoEvidencePostProcessor.writeAtomicNoFollow(link, syntheticMp4(true));
            } catch (IOException expected) {
                threw = true;
            }
            assertTrue(threw, "symlink write must be rejected");
        } finally {
            try (Stream<Path> walk = Files.walk(tmpDir)) {
                List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
                for (Path p : paths) {
                    Files.deleteIfExists(p);
                }
            }
        }

        System.out.println("PASS: ByteCappedVideoEvidencePostProcessorTest (6/6 assertions)");
    }
}
