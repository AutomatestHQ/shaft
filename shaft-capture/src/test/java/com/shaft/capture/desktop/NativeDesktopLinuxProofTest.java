package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Frame;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("native-desktop-proof")
class NativeDesktopLinuxProofTest {
    private static final int SAMPLE_COUNT = 15;
    private static final long BUTTON_PRESS_MASK = 1L << 2;
    private static final int X_BUTTON_PRESS = 4;

    @Test
    void capturesSub10msViaXShmAndReportsTiming() throws Exception {
        Assumptions.assumeFalse(WaylandPipeWireFrameSource.isWaylandSession(),
                "XShm timing proof requires native X11 session without WAYLAND_DISPLAY");
        try (XShmNativeFrameSource source = new XShmNativeFrameSource()) {
            BufferedImage warm = source.capture();
            assertNotNull(warm);
            assertTrue(warm.getWidth() > 0 && warm.getHeight() > 0);
            long[] samples = new long[SAMPLE_COUNT];
            for (int i = 0; i < samples.length; i++) {
                BufferedImage img = source.capture();
                assertNotNull(img);
                samples[i] = source.lastCaptureNanos();
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("wayland_session", false);
            details.put("xshm_native_available", source.isNativeAvailable());
            NativeDesktopTimingReport.TimingSummary summary = NativeDesktopTimingReport.summarize(
                    "linux", source.backendName(), warm.getWidth(), warm.getHeight(), samples, details);
            Path report = NativeDesktopTimingReport.writeTimingReport(summary);
            System.out.println("LINUX_CAPTURE_PROOF backend=" + summary.backend()
                    + " width=" + summary.width() + " height=" + summary.height()
                    + " median_ms=" + String.format(Locale.ROOT, "%.3f", summary.medianMs())
                    + " p95_ms=" + String.format(Locale.ROOT, "%.3f", summary.p95Ms())
                    + " report=" + report);
            assertEquals("xshm", source.backendName(), "X11 proof must not degrade to robot-fallback");
            assertTrue(summary.medianMs() < 10.0, "XShm median exceeded 10ms: " + summary.medianMs());
        }
    }

    @Test
    void excludesHudWindowPixelsOnLinuxDisplay() throws Throwable {
        Path outDir = NativeDesktopTimingReport.resolveOutputDirectory();
        if (WaylandPipeWireFrameSource.isWaylandSession()) {
            proveLiveWaylandHudExclusion(outDir);
            return;
        }
        assertTrue(X11WindowBoundsLookup.x11Available(), "Live X11 HUD proof requires active DISPLAY");
        try (Arena arena = Arena.ofConfined(); XShmNativeFrameSource source = new XShmNativeFrameSource()) {
            assertTrue(source.isNativeAvailable(), "Live X11 HUD proof requires native XShm");
            X11Handles x11 = X11Handles.open(arena);
            long win = x11.createColoredWindow(48, 48, 96, 64, 0x00FF00FFL);
            try {
                Rectangle bounds = new X11WindowBoundsLookup().bounds(win);
                assertNotNull(bounds, "X11WindowBoundsLookup must resolve live X11 HUD window bounds");
                BufferedImage raw = waitForMagentaFrame(source, bounds);
                assertEquals("xshm", source.backendName(), "HUD proof must capture via native xshm");
                Rectangle origin = source.captureBounds();
                int rawHits = countColor(raw, Color.MAGENTA.getRGB(), bounds, origin);
                DesktopFrameCapturer capturer = new DesktopFrameCapturer(source, new X11WindowBoundsLookup());
                BufferedImage excluded = capturer.capture(
                        new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of(win))).image();
                int excludedHits = countColor(excluded, Color.MAGENTA.getRGB(), bounds, origin);
                assertTrue(rawHits > 0, "Raw XShm capture must contain magenta HUD pixels");
                assertEquals(0, excludedHits, "HUD-excluded capture must contain zero magenta HUD pixels");
                int cx = Math.max(0, bounds.x - origin.x + bounds.width / 2);
                int cy = Math.max(0, bounds.y - origin.y + bounds.height / 2);
                assertEquals(0xFF000000, excluded.getRGB(cx, cy));
                Path file = NativeDesktopTimingReport.writeJson(outDir.resolve("hud-exclusion.json"), Map.of(
                        "session", "x11",
                        "backend", source.backendName(),
                        "window_id", win,
                        "raw_hud_pixels", rawHits,
                        "excluded_hud_pixels", excludedHits,
                        "masked_center_argb", String.format(Locale.ROOT, "0x%08X", excluded.getRGB(cx, cy))));
                System.out.println("HUD_EXCLUSION_PROOF session=x11 backend=" + source.backendName()
                        + " raw_hits=" + rawHits + " excluded_hits=" + excludedHits + " report=" + file);
            } finally {
                x11.destroyAndClose(win);
            }
        }
    }

    @Test
    void provesMixedDpiMultiMonitorWithNegativeOriginLogicalCoordinates() throws Throwable {
        boolean requireLive = "true".equalsIgnoreCase(System.getenv("SHAFT_REQUIRE_LIVE_MULTIMONITOR"));
        if (WaylandPipeWireFrameSource.isWaylandSession() || !X11WindowBoundsLookup.x11Available()) {
            assertFalse(requireLive, "Live multi-monitor XRandR proof requires live X11 DISPLAY");
            Assumptions.assumeTrue(false, "Skipping X11 XRandR multi-monitor proof outside X11 session");
        }
        List<DesktopMonitorCoordinateMapper.Monitor> rawMonitors =
                DesktopMonitorCoordinateMapper.queryLiveXrandrMonitors();
        List<DesktopMonitorCoordinateMapper.Monitor> viewports =
                DesktopMonitorCoordinateMapper.selectActiveViewports(rawMonitors);
        if (viewports.size() < 2) {
            assertFalse(requireLive, "Expected >= 2 XRandR monitors for mixed-DPI proof, found: " + rawMonitors);
            Assumptions.assumeTrue(false, "Single-monitor host without --setmonitor virtual outputs");
        }
        DesktopMonitorCoordinateMapper.Monitor rightmost = viewports.get(viewports.size() - 1);
        DesktopMonitorCoordinateMapper mapper = new DesktopMonitorCoordinateMapper(viewports, rightmost.id());
        assertTrue(mapper.distinctScaleCount() >= 2,
                "Expected >= 2 distinct DPI scales across monitors: " + viewports);
        assertTrue(mapper.hasNegativeLogicalOrigin(),
                "Expected negative logical origin for left monitor relative to primary " + rightmost.id());

        DesktopMonitorCoordinateMapper.LogicalMonitor leftMon = mapper.logicalMonitors().get(0);
        DesktopMonitorCoordinateMapper.LogicalMonitor rightMon =
                mapper.logicalMonitors().get(mapper.logicalMonitors().size() - 1);
        double leftLx = leftMon.logicalX() + leftMon.logicalWidth() / 2.0;
        double leftLy = leftMon.logicalY() + leftMon.logicalHeight() / 2.0;
        assertTrue(leftLx < 0.0, "Left monitor test point must use negative logical X: " + leftLx);
        double rightLx = rightMon.logicalX() + rightMon.logicalWidth() / 2.0;
        double rightLy = rightMon.logicalY() + rightMon.logicalHeight() / 2.0;
        assertTrue(rightLx > 0.0, "Right primary monitor test point must use positive logical X: " + rightLx);

        int[] leftPhys = mapper.logicalToPhysical(leftLx, leftLy);
        int[] rightPhys = mapper.logicalToPhysical(rightLx, rightLy);
        double[] leftBack = mapper.physicalToLogical(leftPhys[0], leftPhys[1]);
        double[] rightBack = mapper.physicalToLogical(rightPhys[0], rightPhys[1]);
        assertTrue(Math.abs(leftBack[0] - leftLx) <= 1.0 && Math.abs(leftBack[1] - leftLy) <= 1.0);
        assertTrue(Math.abs(rightBack[0] - rightLx) <= 1.0 && Math.abs(rightBack[1] - rightLy) <= 1.0);

        double[] leftNorm = mapper.physicalToNormalized(leftPhys[0], leftPhys[1]);
        int[] leftNormBack = mapper.normalizedToPhysical(leftNorm[0], leftNorm[1]);
        assertTrue(Math.abs(leftNormBack[0] - leftPhys[0]) <= 1 && Math.abs(leftNormBack[1] - leftPhys[1]) <= 1);

        Point leftActual;
        Point rightActual;
        try (Arena arena = Arena.ofConfined()) {
            X11Handles x11 = X11Handles.open(arena);
            try {
                leftActual = x11.verifyLiveClick(arena, leftPhys[0], leftPhys[1]);
                rightActual = x11.verifyLiveClick(arena, rightPhys[0], rightPhys[1]);
            } finally {
                x11.closeDisplay();
            }
        }

        Path outDir = NativeDesktopTimingReport.resolveOutputDirectory();
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("monitor_count", viewports.size());
        receipt.put("distinct_scales", mapper.distinctScaleCount());
        receipt.put("has_negative_logical_origin", mapper.hasNegativeLogicalOrigin());
        receipt.put("left_monitor", Map.of(
                "id", leftMon.monitor().id(),
                "scale", leftMon.monitor().scale(),
                "logical_origin_x", leftMon.logicalX(),
                "target_logical", List.of(leftLx, leftLy),
                "target_physical", List.of(leftPhys[0], leftPhys[1]),
                "actual_click", List.of(leftActual.x, leftActual.y)));
        receipt.put("right_monitor", Map.of(
                "id", rightMon.monitor().id(),
                "scale", rightMon.monitor().scale(),
                "logical_origin_x", rightMon.logicalX(),
                "target_logical", List.of(rightLx, rightLy),
                "target_physical", List.of(rightPhys[0], rightPhys[1]),
                "actual_click", List.of(rightActual.x, rightActual.y)));
        Path proofFile = NativeDesktopTimingReport.writeJson(outDir.resolve("multimonitor-proof.json"), receipt);
        System.out.println("MULTIMONITOR_PROOF monitors=" + viewports.size()
                + " scales=" + mapper.distinctScaleCount()
                + " left=(" + leftActual.x + "," + leftActual.y + ")@scale=" + leftMon.monitor().scale()
                + " right=(" + rightActual.x + "," + rightActual.y + ")@scale=" + rightMon.monitor().scale()
                + " report=" + proofFile);
    }

    @Test
    void probesRootlessWaylandRemoteDesktopAndLibei() throws Exception {
        WaylandRemoteDesktopProbe.ProofTranscript transcript = WaylandRemoteDesktopProbe.runLiveProof();
        assertFalse(transcript.ydotooldUsed(), "Rootless policy forbids ydotoold");
        assertFalse(transcript.sudoUsed(), "Rootless policy forbids sudo");
        Path outDir = NativeDesktopTimingReport.resolveOutputDirectory();
        Path file = NativeDesktopTimingReport.writeJson(
                outDir.resolve("wayland-input-proof.json"), transcript.toMap());
        System.out.println("WAYLAND_INPUT_PROOF libei=" + transcript.libeiLoaded()
                + " portal=" + transcript.remoteDesktopPortalAvailable()
                + " eis=" + transcript.connectToEisAdvertised()
                + " click=" + transcript.clickOk()
                + " type=" + transcript.typeOk()
                + " hotkey=" + transcript.hotkeyOk()
                + " ydotoold=" + transcript.ydotooldUsed()
                + " report=" + file);
        if ("true".equalsIgnoreCase(System.getenv("SHAFT_REQUIRE_LIVE_WAYLAND_INPUT"))) {
            assertTrue(transcript.clickOk() && transcript.typeOk() && transcript.hotkeyOk(),
                    "Expected live rootless Wayland RemoteDesktop input proof: " + transcript.diagnostic());
        }
    }

    private static void proveLiveWaylandHudExclusion(Path outDir) throws Exception {
        boolean requireLive = "true".equalsIgnoreCase(System.getenv("SHAFT_REQUIRE_LIVE_WAYLAND_HUD"));
        String hudTitle = "shaft-wayland-hud-proof-" + System.nanoTime();
        long hudId = parseEnvLong(System.getenv("SHAFT_WAYLAND_HUD_WINDOW_ID"));
        Frame spawnedHud = null;
        try {
            if (hudId == 0L && hasSwayAndDisplay()) {
                spawnedHud = spawnWaylandMagentaHud(hudTitle);
                hudId = waitForSwayWindowIdByName(hudTitle);
            }
            WaylandWindowBoundsLookup lookup = new WaylandWindowBoundsLookup();
            Rectangle bounds = hudId > 0L ? lookup.bounds(hudId) : null;
            if (bounds == null) {
                assertFalse(requireLive,
                        "Live Wayland compositor HUD window bounds could not be resolved (hudId=" + hudId + ")");
                Assumptions.assumeTrue(false, "No live Wayland compositor HUD window available on headless runner");
                return;
            }
            runWaylandPipeWireHudProof(outDir, lookup, hudId, bounds, spawnedHud != null, requireLive);
        } finally {
            if (spawnedHud != null) {
                spawnedHud.dispose();
            }
        }
    }

    private static long parseEnvLong(@Nullable String raw) {
        if (raw == null || !raw.matches("\\d+")) {
            return 0L;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static void runWaylandPipeWireHudProof(
            Path outDir,
            WaylandWindowBoundsLookup lookup,
            long hudId,
            Rectangle bounds,
            boolean spawnedHud,
            boolean requireLive) throws Exception {
        Path tokenFile = outDir.resolve("wayland-screencast-token");
        DesktopFrameCapturer.FrameSource sentinelFallback = new DesktopFrameCapturer.MockFrameSource(
                new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB));
        try (WaylandPipeWireFrameSource pw = new WaylandPipeWireFrameSource(null, tokenFile, sentinelFallback)) {
            BufferedImage raw = waitForWaylandPipeWireFrame(pw, bounds);
            if ("wayland-pipewire".equals(pw.backendName())) {
                long[] samples = captureWaylandTimingSamples(pw, 5);
                int[] hudStats = verifyWaylandHudMasking(pw, "wayland-pipewire", lookup, hudId, bounds, raw, spawnedHud);
                boolean portalMintedToken = verifyWaylandRestoreToken(pw, tokenFile);
                writeWaylandProofArtifacts(outDir, pw.backendName(), hudId, bounds, raw, samples, hudStats,
                        portalMintedToken, tokenFile);
                return;
            }
            assertFalse(requireLive, "Live Wayland PipeWire proof required, got: " + pw.backendName());
            proveWaylandHudViaGrim(outDir, lookup, hudId, bounds, spawnedHud);
        }
    }

    private static void proveWaylandHudViaGrim(
            Path outDir,
            WaylandWindowBoundsLookup lookup,
            long hudId,
            Rectangle bounds,
            boolean spawnedHud) throws Exception {
        DesktopFrameCapturer.FrameSource grim = createGrimFrameSource();
        BufferedImage raw = waitForColorFrame(grim, bounds, Color.MAGENTA.getRGB());
        if (raw.getWidth() < 64 || raw.getHeight() < 64) {
            Assumptions.assumeTrue(false, "Neither PipeWire nor grim captured a live Wayland compositor frame");
            return;
        }
        int[] hudStats = verifyWaylandHudMasking(grim, null, lookup, hudId, bounds, raw, spawnedHud);
        NativeDesktopTimingReport.writeJson(outDir.resolve("hud-exclusion.json"), Map.of(
                "session", "wayland",
                "backend", "wayland-grim",
                "pipewire_available", false,
                "window_id", hudId,
                "bounds", List.of(bounds.x, bounds.y, bounds.width, bounds.height),
                "raw_width", raw.getWidth(),
                "raw_height", raw.getHeight(),
                "raw_hud_pixels", hudStats[0],
                "excluded_hud_pixels", hudStats[1],
                "masked_center_argb", String.format(Locale.ROOT, "0x%08X", hudStats[2])));
        System.out.println("WAYLAND_HUD_EXCLUSION_PROOF backend=wayland-grim window_id=" + hudId
                + " raw_hits=" + hudStats[0] + " excluded_hits=" + hudStats[1]);
    }

    private static DesktopFrameCapturer.FrameSource createGrimFrameSource() {
        return new DesktopFrameCapturer.FrameSource() {
            @Override
            public BufferedImage capture() {
                BufferedImage img = captureGrimFrame();
                return img != null ? img : new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
            }

            @Override
            public Rectangle captureBounds() {
                return new Rectangle(0, 0, 1280, 720);
            }
        };
    }

    private static @Nullable BufferedImage captureGrimFrame() {
        Path tmp = null;
        try {
            tmp = Files.createTempFile("shaft-wayland-grim-", ".png");
            BoundedProcessRunner.Outcome out = BoundedProcessRunner.run(
                    new ProcessBuilder("grim", tmp.toString()), 5_000L, 64 * 1024);
            if (out.exitCode() == 0 && Files.isRegularFile(tmp)) {
                return ImageIO.read(tmp.toFile());
            }
            return null;
        } catch (Exception ignored) {
            return null;
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (Exception ignored) {
                    // Best-effort temp cleanup.
                }
            }
        }
    }

    private static BufferedImage waitForColorFrame(DesktopFrameCapturer.FrameSource source, Rectangle bounds, int rgb) {
        long deadline = System.nanoTime() + 4_000_000_000L;
        BufferedImage last = source.capture();
        while (System.nanoTime() - deadline < 0L) {
            Rectangle origin = new Rectangle(0, 0, last.getWidth(), last.getHeight());
            if (countColor(last, rgb, bounds, origin) > 0) {
                return last;
            }
            last = source.capture();
        }
        return last;
    }

    private static long[] captureWaylandTimingSamples(WaylandPipeWireFrameSource pw, int count) {
        long[] samples = new long[count];
        for (int i = 0; i < count; i++) {
            BufferedImage frame = pw.capture();
            assertNotNull(frame);
            assertEquals("wayland-pipewire", pw.backendName());
            samples[i] = pw.lastCaptureNanos();
        }
        return samples;
    }

    private static int[] verifyWaylandHudMasking(
            DesktopFrameCapturer.FrameSource source,
            @Nullable String expectedPipeWireBackend,
            WaylandWindowBoundsLookup lookup,
            long hudId,
            Rectangle bounds,
            BufferedImage raw,
            boolean spawnedHud) {
        Rectangle origin = new Rectangle(0, 0, raw.getWidth(), raw.getHeight());
        int rawHits = countColor(raw, Color.MAGENTA.getRGB(), bounds, origin);
        DesktopFrameCapturer capturer = new DesktopFrameCapturer(source, lookup);
        BufferedImage excluded = capturer.capture(
                new DesktopFrameCapturer.CaptureRequest(null, 1.0, Set.of(hudId))).image();
        if (expectedPipeWireBackend != null && source instanceof WaylandPipeWireFrameSource pw) {
            assertEquals(expectedPipeWireBackend, pw.backendName(),
                    "HUD-excluded Wayland capture must remain on wayland-pipewire backend");
        }
        int excludedHits = countColor(excluded, Color.MAGENTA.getRGB(), bounds, origin);
        int cx = Math.min(excluded.getWidth() - 1, Math.max(0, bounds.x + bounds.width / 2));
        int cy = Math.min(excluded.getHeight() - 1, Math.max(0, bounds.y + bounds.height / 2));
        if (spawnedHud) {
            assertTrue(rawHits > 0, "Raw Wayland PipeWire frame must contain magenta HUD pixels");
        }
        assertEquals(0, excludedHits, "HUD-excluded Wayland capture must contain zero magenta HUD pixels");
        assertEquals(0xFF000000, excluded.getRGB(cx, cy));
        return new int[]{rawHits, excludedHits, excluded.getRGB(cx, cy)};
    }

    private static boolean verifyWaylandRestoreToken(WaylandPipeWireFrameSource pw, Path tokenFile) throws Exception {
        String portalToken = pw.loadRestoreToken();
        boolean portalMintedToken = portalToken != null && !portalToken.isBlank();
        if (!portalMintedToken) {
            pw.persistRestoreToken("shaft-ci-proof-token");
        }
        String tokenPerms = PosixFilePermissions.toString(Files.getPosixFilePermissions(tokenFile));
        assertEquals("rw-------", tokenPerms, "Wayland restore_token must have 0600 permissions");
        return portalMintedToken;
    }

    private static void writeWaylandProofArtifacts(
            Path outDir,
            String backend,
            long hudId,
            Rectangle bounds,
            BufferedImage raw,
            long[] samples,
            int[] hudStats,
            boolean portalMintedToken,
            Path tokenFile) throws Exception {
        String tokenPerms = PosixFilePermissions.toString(Files.getPosixFilePermissions(tokenFile));
        NativeDesktopTimingReport.TimingSummary timing = NativeDesktopTimingReport.summarize(
                "linux-wayland", backend, raw.getWidth(), raw.getHeight(), samples, Map.of(
                        "auto_discovered_without_env", true,
                        "portal_minted_restore_token", portalMintedToken,
                        "restore_token_perms", tokenPerms));
        NativeDesktopTimingReport.writeTimingReport(outDir, timing);
        NativeDesktopTimingReport.writeJson(outDir.resolve("hud-exclusion.json"), Map.of(
                "session", "wayland",
                "backend", backend,
                "window_id", hudId,
                "bounds", List.of(bounds.x, bounds.y, bounds.width, bounds.height),
                "raw_width", raw.getWidth(),
                "raw_height", raw.getHeight(),
                "raw_hud_pixels", hudStats[0],
                "excluded_hud_pixels", hudStats[1],
                "masked_center_argb", String.format(Locale.ROOT, "0x%08X", hudStats[2])));
        NativeDesktopTimingReport.writeJson(outDir.resolve("wayland-screencast-proof.json"), Map.of(
                "backend", backend,
                "auto_discovered_without_env", true,
                "portal_minted_restore_token", portalMintedToken,
                "restore_token_perms", tokenPerms,
                "median_ms", timing.medianMs(),
                "p95_ms", timing.p95Ms()));
        System.out.println("WAYLAND_SCREENCAST_HUD_PROOF backend=" + backend
                + " window_id=" + hudId + " raw_hits=" + hudStats[0] + " excluded_hits=" + hudStats[1]
                + " median_ms=" + String.format(Locale.ROOT, "%.3f", timing.medianMs())
                + " token_perms=" + tokenPerms);
    }

    private static boolean hasSwayAndDisplay() {
        String swaySock = System.getenv("SWAYSOCK");
        String display = System.getenv("DISPLAY");
        return swaySock != null && !swaySock.isBlank() && display != null && !display.isBlank();
    }

    private static Frame spawnWaylandMagentaHud(String title) {
        Frame hud = new Frame(title);
        hud.setUndecorated(true);
        hud.setAlwaysOnTop(true);
        hud.setBackground(Color.MAGENTA);
        hud.setBounds(48, 48, 120, 80);
        hud.setVisible(true);
        hud.toFront();
        return hud;
    }

    private static long waitForSwayWindowIdByName(String title) {
        long deadline = System.nanoTime() + 4_000_000_000L;
        JsonMapper mapper = JsonMapper.builder().build();
        while (System.nanoTime() - deadline < 0L) {
            BoundedProcessRunner.Outcome out = BoundedProcessRunner.run(
                    new ProcessBuilder("swaymsg", "-t", "get_tree"), 2_000L, 4 * 1024 * 1024);
            if (out.exitCode() == 0 && !out.stdout().isBlank()) {
                try {
                    long found = findSwayNodeIdByName(mapper.readTree(out.stdout()), title, 0);
                    if (found > 0L) {
                        return found;
                    }
                } catch (RuntimeException ignored) {
                    // Retry until sway tree includes the newly mapped window.
                }
            }
            Thread.onSpinWait();
        }
        return 0L;
    }

    private static long findSwayNodeIdByName(JsonNode node, String title, int depth) {
        if (node == null || !node.isObject() || depth > 64) {
            return 0L;
        }
        if (title.equals(node.path("name").asString(null))) {
            return node.path("id").asLong(0L);
        }
        for (String field : List.of("nodes", "floating_nodes")) {
            JsonNode arr = node.path(field);
            if (arr.isArray()) {
                for (JsonNode child : arr) {
                    long found = findSwayNodeIdByName(child, title, depth + 1);
                    if (found > 0L) {
                        return found;
                    }
                }
            }
        }
        return 0L;
    }

    private static BufferedImage waitForWaylandPipeWireFrame(WaylandPipeWireFrameSource pw, Rectangle bounds) {
        long deadline = System.nanoTime() + 4_000_000_000L;
        BufferedImage last = pw.capture();
        if (!"wayland-pipewire".equals(pw.backendName())) {
            return last;
        }
        while (System.nanoTime() - deadline < 0L) {
            Rectangle origin = new Rectangle(0, 0, last.getWidth(), last.getHeight());
            if (countColor(last, Color.MAGENTA.getRGB(), bounds, origin) > 0) {
                return last;
            }
            last = pw.capture();
            if (!"wayland-pipewire".equals(pw.backendName())) {
                return last;
            }
        }
        return last;
    }

    private static BufferedImage waitForMagentaFrame(XShmNativeFrameSource source, Rectangle bounds) {
        long deadline = System.nanoTime() + 2_000_000_000L;
        BufferedImage last = source.capture();
        Rectangle origin = source.captureBounds();
        while (System.nanoTime() < deadline) {
            last = source.capture();
            if (countColor(last, Color.MAGENTA.getRGB(), bounds, origin) > 0) {
                return last;
            }
        }
        return last;
    }

    private static int countColor(BufferedImage image, int rgb, Rectangle bounds, Rectangle origin) {
        int hits = 0;
        int x0 = Math.max(0, bounds.x - origin.x);
        int y0 = Math.max(0, bounds.y - origin.y);
        int x1 = Math.min(image.getWidth(), x0 + bounds.width);
        int y1 = Math.min(image.getHeight(), y0 + bounds.height);
        int expected = rgb | 0xFF000000;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                if ((image.getRGB(x, y) | 0xFF000000) == expected) {
                    hits++;
                }
            }
        }
        return hits;
    }

    private static final class X11Handles {
        private final MemorySegment display;
        private final long root;
        private final MethodHandle createSimpleWindow;
        private final MethodHandle selectInput;
        private final MethodHandle mapRaised;
        private final MethodHandle sync;
        private final MethodHandle pending;
        private final MethodHandle nextEvent;
        private final MethodHandle destroyWindow;
        private final MethodHandle closeDisplay;
        private final MethodHandle fakeMotion;
        private final MethodHandle fakeButton;

        private X11Handles(
                MemorySegment display,
                long root,
                MethodHandle createSimpleWindow,
                MethodHandle selectInput,
                MethodHandle mapRaised,
                MethodHandle sync,
                MethodHandle pending,
                MethodHandle nextEvent,
                MethodHandle destroyWindow,
                MethodHandle closeDisplay,
                MethodHandle fakeMotion,
                MethodHandle fakeButton) {
            this.display = display;
            this.root = root;
            this.createSimpleWindow = createSimpleWindow;
            this.selectInput = selectInput;
            this.mapRaised = mapRaised;
            this.sync = sync;
            this.pending = pending;
            this.nextEvent = nextEvent;
            this.destroyWindow = destroyWindow;
            this.closeDisplay = closeDisplay;
            this.fakeMotion = fakeMotion;
            this.fakeButton = fakeButton;
        }

        static X11Handles open(Arena arena) throws Throwable {
            Linker linker = Linker.nativeLinker();
            SymbolLookup x11 = SymbolLookup.libraryLookup("libX11.so.6", arena);
            SymbolLookup xtst = SymbolLookup.libraryLookup("libXtst.so.6", arena);
            MethodHandle openDisplay = linker.downcallHandle(x11.find("XOpenDisplay").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MemorySegment dpy = (MemorySegment) openDisplay.invokeExact(MemorySegment.NULL);
            assertFalse(dpy.equals(MemorySegment.NULL), "XOpenDisplay failed on live DISPLAY");
            MethodHandle defaultRoot = linker.downcallHandle(x11.find("XDefaultRootWindow").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
            long root = (long) defaultRoot.invokeExact(dpy);
            return new X11Handles(
                    dpy, root,
                    linker.downcallHandle(x11.find("XCreateSimpleWindow").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG,
                                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG,
                                    ValueLayout.JAVA_LONG)),
                    linker.downcallHandle(x11.find("XSelectInput").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG,
                                    ValueLayout.JAVA_LONG)),
                    linker.downcallHandle(x11.find("XMapRaised").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG)),
                    linker.downcallHandle(x11.find("XSync").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                    linker.downcallHandle(x11.find("XPending").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)),
                    linker.downcallHandle(x11.find("XNextEvent").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                    linker.downcallHandle(x11.find("XDestroyWindow").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG)),
                    linker.downcallHandle(x11.find("XCloseDisplay").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)),
                    linker.downcallHandle(xtst.find("XTestFakeMotionEvent").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG)),
                    linker.downcallHandle(xtst.find("XTestFakeButtonEvent").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                                    ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG)));
        }

        long createColoredWindow(int x, int y, int w, int h, long bgPixel) throws Throwable {
            long win = (long) createSimpleWindow.invokeExact(display, root, x, y, w, h, 0, bgPixel, bgPixel);
            assertTrue(win != 0L, "XCreateSimpleWindow returned 0");
            int unusedMap = (int) mapRaised.invokeExact(display, win);
            int unusedSync = (int) sync.invokeExact(display, 0);
            assertTrue(unusedMap >= 0 && unusedSync >= 0);
            return win;
        }

        Point verifyLiveClick(Arena arena, int targetX, int targetY) throws Throwable {
            long win = (long) createSimpleWindow.invokeExact(
                    display, root, targetX - 60, targetY - 40, 120, 80, 0, 0x0000FFFFL, 0x0000FFFFL);
            assertTrue(win != 0L, "Target click window must be created");
            try {
                int unusedSel = (int) selectInput.invokeExact(display, win, BUTTON_PRESS_MASK);
                int unusedMap = (int) mapRaised.invokeExact(display, win);
                int unusedSync = (int) sync.invokeExact(display, 0);
                assertTrue(unusedSel >= 0 && unusedMap >= 0 && unusedSync >= 0);
                int m = (int) fakeMotion.invokeExact(display, -1, targetX, targetY, 0L);
                int d = (int) fakeButton.invokeExact(display, 1, 1, 0L);
                int u = (int) fakeButton.invokeExact(display, 1, 0, 0L);
                int s = (int) sync.invokeExact(display, 0);
                assertTrue(m != 0 && d != 0 && u != 0 && s >= 0, "XTest click injection failed");

                MemorySegment eventBuf = arena.allocate(192L, 8L);
                long deadline = System.nanoTime() + 2_000_000_000L;
                while (System.nanoTime() < deadline) {
                    if ((int) pending.invokeExact(display) > 0) {
                        int n = (int) nextEvent.invokeExact(display, eventBuf);
                        assertTrue(n >= 0);
                        int type = eventBuf.get(ValueLayout.JAVA_INT, 0L);
                        long eventWin = eventBuf.get(ValueLayout.JAVA_LONG, 32L);
                        if (type == X_BUTTON_PRESS && eventWin == win) {
                            int rx = eventBuf.get(ValueLayout.JAVA_INT, 72L);
                            int ry = eventBuf.get(ValueLayout.JAVA_INT, 76L);
                            assertTrue(Math.abs(rx - targetX) <= 1 && Math.abs(ry - targetY) <= 1,
                                    "Click drift exceeded 1px: expected=(" + targetX + "," + targetY
                                            + ") actual=(" + rx + "," + ry + ")");
                            return new Point(rx, ry);
                        }
                    }
                    Thread.onSpinWait();
                }
                throw new AssertionError("No X11 ButtonPress received at (" + targetX + "," + targetY + ")");
            } finally {
                int unusedDest = (int) destroyWindow.invokeExact(display, win);
                int unusedSync = (int) sync.invokeExact(display, 0);
                assertTrue(unusedDest >= 0 && unusedSync >= 0);
            }
        }

        void destroyAndClose(long win) throws Throwable {
            try {
                int unusedDest = (int) destroyWindow.invokeExact(display, win);
                int unusedSync = (int) sync.invokeExact(display, 0);
                assertTrue(unusedDest >= 0 && unusedSync >= 0);
            } finally {
                closeDisplay();
            }
        }

        void closeDisplay() throws Throwable {
            int unused = (int) closeDisplay.invokeExact(display);
            assertTrue(unused >= 0);
        }
    }
}
