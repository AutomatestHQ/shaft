package com.shaft.mcp;

import com.shaft.driver.MobileLiveAttachFacade;
import com.shaft.driver.SHAFT;
import com.shaft.gui.driver.OcrProcessingFacade;
import com.shaft.gui.element.SikuliActions;
import com.shaft.gui.ocr.OcrOptions;
import com.shaft.gui.ocr.OcrRectangle;
import com.shaft.gui.ocr.OcrResult;
import com.shaft.gui.ocr.OcrTarget;
import com.shaft.gui.ocr.OcrTextBlock;
import com.shaft.sikulix.DisplayScaleNormalizer;
import com.shaft.sikulix.SikuliDriver;
import jakarta.annotation.PreDestroy;
import org.jspecify.annotations.Nullable;
import org.sikuli.script.App;
import org.sikuli.script.FindFailed;
import org.sikuli.script.Key;
import org.sikuli.script.Match;
import org.sikuli.script.Pattern;
import org.sikuli.script.Region;
import org.sikuli.script.Screen;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Service;

import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.PatternSyntaxException;
import javax.imageio.ImageIO;

/**
 * First-class desktop automation MCP service bridging native OS accessibility inspection (Windows UIA,
 * macOS AppleScript/Mac2, Linux AT-SPI2 / X11 / virtual Xvfb headless display), optional SHAFT
 * SikuliX visual image clicks, and Tesseract / shaft-ocr reading.
 */
@Service
public class DesktopMcpService implements AutoCloseable {
    private static final int MAX_WINDOW_TITLE_REGEX_LENGTH = 256;
    private static final int MAX_TEMPLATE_BASE64_BYTES = 10 * 1024 * 1024;
    private static final double DEFAULT_SIMILARITY_THRESHOLD = 0.7;
    private static final Object SECURE_TYPE_LOCK = new Object();
    private static final Set<String> SUPPORTED_VISUAL_ACTIONS = Set.of(
            "click", "double_click", "right_click", "hover", "drag_and_drop",
            "type", "type_append", "type_secure", "wait_vanish", "find_all");

    /** Result of an in-process {@code shaft-ocr} recognition attempt. */
    record OcrRecognitionResult(String text, double confidence, int blockCount) {
    }

    /** Injectable seam for in-process OCR recognition so tests cover both shaft-ocr and CLI fallback. */
    @FunctionalInterface
    interface InProcessOcrRunner {
        @Nullable OcrRecognitionResult recognize(byte[] imageBytes, String language) throws Exception;
    }

    private final McpWorkspacePolicy workspacePolicy;
    private final McpProcessRunner processRunner;
    private final @Nullable InProcessOcrRunner inProcessOcrRunner;
    private final LinuxDisplayServerBridge displayBridge;
    private final DesktopOsInputBridge osInputBridge;
    private final DesktopA11yRuntimeBridge a11yBridge;

    /** Creates a {@link DesktopMcpService} using the active workspace policy and system process runner. */
    public DesktopMcpService() {
        this(McpWorkspacePolicy.current(), McpProcessRunner.system(), DesktopMcpService::defaultInProcessOcr, null, null, null);
    }

    DesktopMcpService(McpWorkspacePolicy workspacePolicy, McpProcessRunner processRunner) {
        this(workspacePolicy, processRunner, DesktopMcpService::defaultInProcessOcr, null, null, null);
    }

    DesktopMcpService(
            McpWorkspacePolicy workspacePolicy,
            McpProcessRunner processRunner,
            @Nullable InProcessOcrRunner inProcessOcrRunner) {
        this(workspacePolicy, processRunner, inProcessOcrRunner, null, null, null);
    }

    DesktopMcpService(
            McpWorkspacePolicy workspacePolicy,
            McpProcessRunner processRunner,
            @Nullable InProcessOcrRunner inProcessOcrRunner,
            @Nullable LinuxDisplayServerBridge displayBridge,
            @Nullable Supplier<List<Map<String, Object>>> windowsEnumerator) {
        this(workspacePolicy, processRunner, inProcessOcrRunner, displayBridge, windowsEnumerator, null);
    }

    DesktopMcpService(
            McpWorkspacePolicy workspacePolicy,
            McpProcessRunner processRunner,
            @Nullable InProcessOcrRunner inProcessOcrRunner,
            @Nullable LinuxDisplayServerBridge displayBridge,
            @Nullable Supplier<List<Map<String, Object>>> windowsEnumerator,
            @Nullable DesktopA11yRuntimeBridge a11yBridge) {
        this.workspacePolicy = workspacePolicy;
        this.processRunner = processRunner;
        this.inProcessOcrRunner = inProcessOcrRunner;
        this.displayBridge = displayBridge != null
                ? displayBridge
                : new LinuxDisplayServerBridge(
                        processRunner,
                        workspacePolicy.root(),
                        System.getenv(),
                        LinuxDisplayServerBridge.defaultRestoreTokenPath());
        Supplier<List<Map<String, Object>>> enumerator = windowsEnumerator != null
                ? windowsEnumerator
                : DesktopMcpService::defaultWindowsEnumerator;
        this.osInputBridge = new DesktopOsInputBridge(workspacePolicy, processRunner, enumerator);
        this.a11yBridge = a11yBridge != null ? a11yBridge : new DesktopA11yRuntimeBridge();
    }

    /** Shuts down the supervised accessibility worker executor when the MCP service stops. */
    @PreDestroy
    @Override
    public void close() {
        a11yBridge.close();
    }

    private static List<Map<String, Object>> defaultWindowsEnumerator() {
        List<MobileLiveAttachFacade.WindowInfo> windows = MobileLiveAttachFacade.enumerateWindows();
        List<Map<String, Object>> result = new ArrayList<>(windows.size());
        for (MobileLiveAttachFacade.WindowInfo info : windows) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("hwndHex", info.hwndHex());
            entry.put("pid", info.pid());
            entry.put("title", info.title());
            entry.put("processName", info.processName());
            entry.put("elevated", info.elevated());
            entry.put("warningCode", info.warningCode());
            result.add(entry);
        }
        return result;
    }

    /** Starts a headed or Xvfb-headless desktop automation session. */
    @Tool(name = "desktop_session_start", description = "starts a headed or Xvfb-headless desktop automation session and detects native accessibility backends")
    public Map<String, Object> startSession(
            @ToolParam(required = false, description = "HEADED or HEADLESS (default HEADLESS on CI/Linux if Xvfb available)") ExecutionMode executionMode,
            @ToolParam(required = false, description = "backend: auto (default), windows_uia, macos_mac2, linux_atspi2, xvfb") String backend,
            @ToolParam(required = false, description = "optional application path or window title") String applicationOrTitle,
            @ToolParam(required = false, description = "named session ID") String sessionId) {
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            ExecutionMode mode = executionMode != null
                    ? executionMode
                    : (GraphicsEnvironment.isHeadless() ? ExecutionMode.HEADLESS : ExecutionMode.HEADED);
            String os = System.getProperty("os.name", "unknown").toLowerCase(Locale.ROOT);
            String resolvedBackend = (backend == null || backend.isBlank() || "auto".equalsIgnoreCase(backend))
                    ? detectDefaultBackend(os)
                    : backend.trim().toLowerCase(Locale.ROOT);
            String display = "";
            if (mode == ExecutionMode.HEADLESS && os.contains("linux")) {
                display = startXvfbIfAvailable(session);
            }
            session.setExecutionMode(mode);
            session.setActiveEngine(ActiveEngine.DESKTOP);
            session.setActiveDesktopBackend(resolvedBackend);
            session.setActiveDesktopWindow(applicationOrTitle == null ? "" : applicationOrTitle.trim());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("sessionId", session.sessionId);
            out.put("activeEngine", ActiveEngine.DESKTOP.name());
            out.put("executionMode", mode.name());
            out.put("backend", resolvedBackend);
            out.put("xvfbDisplay", display);
            out.put("target", session.activeDesktopWindow());
            return out;
        });
    }

    /** Enumerates open top-level desktop windows across Windows, macOS, or Linux/Xvfb. */
    @Tool(name = "desktop_windows", description = "enumerates open top-level desktop windows across Windows, macOS, or Linux/Xvfb")
    public Map<String, Object> listWindows(
            @ToolParam(required = false, description = "named session ID") String sessionId) {
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            List<String> windows = new ArrayList<>();
            String note = "";
            if (DesktopOsInputBridge.isLinux(os)) {
                note = osInputBridge.collectLinuxWindows(
                        windows, displayBridge.isWaylandSession(), McpSessionRegistry.currentSession().xvfbDisplay());
            } else if (DesktopOsInputBridge.isMac(os)) {
                osInputBridge.collectMacWindows(windows);
            } else if (DesktopOsInputBridge.isWindows(os)) {
                osInputBridge.collectWindowsTitles(windows);
            } else {
                note = DesktopOsInputBridge.unsupportedOsDiagnostic(os);
            }
            return Map.of(
                    "sessionId", McpSessionRegistry.currentSessionId(),
                    "count", windows.size(),
                    "windows", windows,
                    "note", note);
        });
    }

    /** Inspects desktop UI accessibility nodes and binds compact {@code @eN} refs in the session. */
    @Tool(name = "desktop_inspect_tree", description = "inspects desktop UI accessibility nodes and assigns compact @e1, @e2 refs in the active session")
    public Map<String, Object> inspectTree(
            @ToolParam(required = false, description = "window title filter") String windowTitle,
            @ToolParam(required = false, description = "named session ID") String sessionId) {
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            var a11yResult = a11yBridge.runAccessibilityQueryWithGeneration(
                    () -> collectAccessibilityNodes(os, windowTitle));
            List<Map<String, String>> nodes = a11yResult.value();
            int generation = a11yResult.generation();
            Map<String, McpSessionContext.ElementRefEntry> refs = new LinkedHashMap<>();
            StringBuilder compact = new StringBuilder();
            int idx = 1;
            for (Map<String, String> node : nodes) {
                String ref = "@e" + idx++;
                String role = node.getOrDefault("role", "control");
                String rawName = node.getOrDefault("name", "");
                String rawId = node.getOrDefault("id", rawName);
                String rawBounds = node.getOrDefault("bounds", "");
                HybridDesktopGrounder.GroundedTarget grounded = HybridDesktopGrounder.redactIfSensitive(
                        new HybridDesktopGrounder.GroundedTarget(
                                HybridDesktopGrounder.TIER_A11Y, rawName, role,
                                parseOptionalBounds(rawBounds), 1.0, false));
                HybridDesktopGrounder.GroundedTarget idGrounded = HybridDesktopGrounder.redactIfSensitive(
                        new HybridDesktopGrounder.GroundedTarget(
                                HybridDesktopGrounder.TIER_A11Y, rawId, role,
                                null, 1.0, false));
                boolean redacted = grounded.sensitiveRedacted() || idGrounded.sensitiveRedacted();
                String name = redacted ? HybridDesktopGrounder.REDACTED_LABEL : grounded.label();
                String aid = redacted ? HybridDesktopGrounder.REDACTED_LABEL : rawId;
                HybridDesktopGrounder.BoundingBox bounds = grounded.bounds();
                String cssBounds = bounds != null && bounds.isValid()
                        ? "bounds=" + bounds.x() + "," + bounds.y() + ","
                        + bounds.width() + "," + bounds.height()
                        : "";
                refs.put(ref, new McpSessionContext.ElementRefEntry(
                        ref, role, name, cssBounds, "", locatorStrategy.ACCESSIBILITY_ID.name(), aid));
                compact.append(ref).append(' ').append(role);
                if (!name.isBlank()) {
                    compact.append(" \"").append(name).append('"');
                }
                compact.append('\n');
            }
            String serialized = compact.toString();
            session.replaceElementRefs(refs, sha256(serialized), serialized);
            session.setDesktopA11yGeneration(generation);
            return Map.of(
                    "sessionId", session.sessionId,
                    "backend", session.activeDesktopBackend(),
                    "generation", generation,
                    "nodeCount", refs.size(),
                    "snapshot", serialized);
        });
    }

    /** Clicks a desktop target by cached {@code @eN} ref or screen coordinates. */
    @Tool(name = "desktop_click", description = "clicks a desktop target by @eN accessibility ref or explicit screen coordinates x,y")
    public Map<String, Object> clickDesktop(
            @ToolParam(required = false, description = "cached @eN element ref or accessibility name") String target,
            @ToolParam(required = false, description = "optional screen X pixel coordinate") Integer x,
            @ToolParam(required = false, description = "optional screen Y pixel coordinate") Integer y,
            @ToolParam(required = false, description = "named session ID") String sessionId) {
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (x != null && y != null) {
                int[] aligned = DesktopLiveCoordinateMapper.alignClick(x, y);
                Map<String, Object> occluded = a11yBridge.occlusionDiagnostic(
                        aligned[0], aligned[1], session.activeDesktopWindow());
                if (occluded != null) {
                    return occluded;
                }
                LinuxDisplayServerBridge.BridgeResult res = dispatchCoordinateClick(session, aligned[0], aligned[1], os);
                return Map.of("clicked", res.ok(), "mode", res.backend(), "x", aligned[0], "y", aligned[1],
                        "diagnostic", res.diagnostic());
            }
            McpSessionContext.ElementRefEntry entry = target == null ? null : session.elementRef(target.trim());
            if (entry != null) {
                a11yBridge.assertRefGenerationCurrent(entry.ref(), session.desktopA11yGeneration());
                return clickResolvedRef(session, entry, os);
            }
            throw new IllegalArgumentException("Supply screen coordinates x/y or a cached @eN desktop accessibility ref.");
        });
    }

    private LinuxDisplayServerBridge.BridgeResult dispatchCoordinateClick(
            McpSessionContext session, int x, int y, String os) {
        if (DesktopOsInputBridge.isLinux(os)) {
            String xvfbDisplay = session.xvfbDisplay();
            return DesktopOsInputBridge.hasXvfbDisplay(xvfbDisplay)
                    ? displayBridge.dispatchX11Click(x, y, xvfbDisplay)
                    : displayBridge.dispatchClick(x, y, null);
        }
        if (!GraphicsEnvironment.isHeadless()) {
            try {
                Robot robot = new Robot();
                robot.mouseMove(x, y);
                robot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
                robot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
                return new LinuxDisplayServerBridge.BridgeResult(true, "coordinates", "");
            } catch (Exception ex) {
                throw new IllegalStateException("Desktop Robot click failed: " + ex.getMessage(), ex);
            }
        }
        return new LinuxDisplayServerBridge.BridgeResult(
                false, "coordinates", "Headless environment has no active display for coordinate click.");
    }

    private Map<String, Object> clickResolvedRef(
            McpSessionContext session, McpSessionContext.ElementRefEntry entry, String os) {
        HybridDesktopGrounder.BoundingBox bounds = extractBounds(entry);
        if (bounds != null && bounds.isValid()) {
            int[] aligned = DesktopLiveCoordinateMapper.alignClick(bounds.centerX(), bounds.centerY());
            int cx = aligned[0];
            int cy = aligned[1];
            Map<String, Object> occluded = a11yBridge.occlusionDiagnostic(cx, cy, session.activeDesktopWindow());
            if (occluded != null) {
                return occluded;
            }
            LinuxDisplayServerBridge.BridgeResult res = dispatchCoordinateClick(session, cx, cy, os);
            return Map.of(
                    "clicked", res.ok(),
                    "mode", "a11y-ref",
                    "backend", res.backend(),
                    "ref", entry.ref(),
                    "name", entry.name(),
                    "x", cx,
                    "y", cy,
                    "diagnostic", res.diagnostic());
        }
        if (DesktopOsInputBridge.isMac(os) && !entry.name().isBlank()) {
            return osInputBridge.clickMacRef(entry);
        }
        if (DesktopOsInputBridge.isWindows(os) && !entry.name().isBlank()) {
            return osInputBridge.clickWindowsUiaRef(entry);
        }
        if (!DesktopOsInputBridge.isLinux(os) && !DesktopOsInputBridge.isMac(os) && !DesktopOsInputBridge.isWindows(os)) {
            return DesktopOsInputBridge.refResult(false, "unsupported-os", entry,
                    DesktopOsInputBridge.unsupportedOsDiagnostic(os));
        }
        return DesktopOsInputBridge.refResult(false, "unavailable", entry,
                "Cached @eN target has no bounding box; supply coordinates x/y or inspect element bounds before clicking.");
    }

    private static HybridDesktopGrounder.@Nullable BoundingBox extractBounds(McpSessionContext.ElementRefEntry entry) {
        String css = entry.cssSelector();
        if (css != null && css.startsWith("bounds=")) {
            return parseOptionalBounds(css.substring("bounds=".length()));
        }
        return parseOptionalBounds(entry.value());
    }

    private static HybridDesktopGrounder.@Nullable BoundingBox parseOptionalBounds(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parts = raw.trim().split(",", -1);
        if (parts.length != 4) {
            return null;
        }
        try {
            return new HybridDesktopGrounder.BoundingBox(
                    Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim()),
                    Integer.parseInt(parts[3].trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** Types text into the active desktop window or element. */
    @Tool(name = "desktop_type", description = "types text into the active desktop window or element")
    public Map<String, Object> typeText(
            String text,
            @ToolParam(required = false, description = "named session ID") String sessionId) {
        if (text == null) {
            throw new IllegalArgumentException("text must not be null.");
        }
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (DesktopOsInputBridge.isLinux(os)) {
                String xvfbDisplay = McpSessionRegistry.currentSession().xvfbDisplay();
                LinuxDisplayServerBridge.BridgeResult res = DesktopOsInputBridge.hasXvfbDisplay(xvfbDisplay)
                        ? displayBridge.dispatchX11Type(text, xvfbDisplay)
                        : displayBridge.dispatchType(text, null);
                return Map.of("typed", res.ok(), "backend", res.backend(), "length", text.length(),
                        "diagnostic", res.diagnostic());
            }
            if (DesktopOsInputBridge.isMac(os)) {
                return osInputBridge.typeMac(text);
            }
            if (DesktopOsInputBridge.isWindows(os)) {
                return DesktopA11yRuntimeBridge.attachWin32PacingMetadata(osInputBridge.typeWindows(text), text, 0);
            }
            return Map.of("typed", false, "backend", "unsupported-os", "length", text.length(),
                    "diagnostic", DesktopOsInputBridge.unsupportedOsDiagnostic(os));
        });
    }

    /** Sends a keyboard chord such as {@code CTRL+C} or {@code ALT+F4} to the active desktop focus. */
    @Tool(name = "desktop_hotkey", description = "sends a keyboard chord such as CTRL+C, ALT+F4, or META+SPACE to the active desktop focus")
    public Map<String, Object> sendHotkey(
            String keys,
            @ToolParam(required = false, description = "named session ID") String sessionId) {
        if (keys == null || keys.isBlank()) {
            throw new IllegalArgumentException("keys must not be blank.");
        }
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            String rawKeys = keys.trim();
            if (DesktopOsInputBridge.isLinux(os)) {
                String xvfbDisplay = McpSessionRegistry.currentSession().xvfbDisplay();
                LinuxDisplayServerBridge.BridgeResult res = DesktopOsInputBridge.hasXvfbDisplay(xvfbDisplay)
                        ? displayBridge.dispatchX11Hotkey(rawKeys, xvfbDisplay)
                        : displayBridge.dispatchHotkey(rawKeys, null);
                return Map.of("keys", keys, "dispatched", res.ok(), "backend", res.backend(),
                        "diagnostic", res.diagnostic());
            }
            if (DesktopOsInputBridge.isMac(os)) {
                return osInputBridge.sendMacHotkey(keys, rawKeys);
            }
            if (DesktopOsInputBridge.isWindows(os)) {
                return osInputBridge.sendWindowsHotkey(keys, rawKeys);
            }
            return Map.of("keys", keys, "dispatched", false, "backend", "unsupported-os",
                    "diagnostic", DesktopOsInputBridge.unsupportedOsDiagnostic(os));
        });
    }

    /** Focuses a desktop application window and scopes subsequent visual and OCR operations to its region. */
    @Tool(name = "desktop_window_focus", description = "focuses a desktop application window and scopes subsequent visual and OCR operations to its region")
    public Map<String, Object> focusWindow(
            @ToolParam(required = false, description = "application name or executable") @Nullable String applicationName,
            @ToolParam(required = false, description = "optional window title regex") @Nullable String windowTitleRegex,
            @ToolParam(required = false, description = "optional process ID") @Nullable Integer pid,
            @ToolParam(required = false, description = "named session ID") @Nullable String sessionId) {
        validateWindowTitleRegex(windowTitleRegex);
        if (pid != null && pid <= 0) {
            throw new IllegalArgumentException("pid must be a positive integer.");
        }
        String target = resolveFocusTarget(applicationName, windowTitleRegex);
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            session.setActiveDesktopWindow(target);
            List<DisplayScaleNormalizer.MonitorScale> monitors = DisplayScaleNormalizer.detectMonitors();
            DisplayScaleNormalizer.MonitorScale primary = monitors.isEmpty() ? null : monitors.getFirst();
            double scaleFactor = primary != null ? primary.scaleX() : 1.0;

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("sessionId", session.sessionId);
            out.put("target", target);
            if (pid != null) {
                out.put("pid", pid);
            }
            out.put("scaleFactor", scaleFactor);
            return performFocusWindow(session, applicationName, target, pid, primary, out);
        });
    }

    private static Map<String, Object> performFocusWindow(
            McpSessionContext session,
            @Nullable String applicationName,
            String target,
            @Nullable Integer pid,
            DisplayScaleNormalizer.@Nullable MonitorScale primary,
            Map<String, Object> out) {
        if (target.isBlank()) {
            return unfocusedResult(session, out, pid != null
                    ? "Direct PID-only focus is not supported by Sikuli App(String); supply applicationName or windowTitleRegex."
                    : "Supply applicationName, windowTitleRegex, or pid to focus a window.");
        }
        if (GraphicsEnvironment.isHeadless()) {
            return unfocusedResult(session, out,
                    "Headless environment has no active display to focus a desktop window.");
        }
        return executeNativeFocus(session, applicationName, target, primary, out);
    }

    record NativeFocusOps(
            java.util.function.Consumer<String> launchApp,
            java.util.function.Consumer<String> focusTitle,
            Supplier<@Nullable Region> focusedWindow) {
    }

    private static final NativeFocusOps DEFAULT_NATIVE_FOCUS_OPS = new NativeFocusOps(
            SikuliDriver::new,
            title -> new App(title).focus(),
            App::focusedWindow);

    static Map<String, Object> executeNativeFocus(
            McpSessionContext session,
            @Nullable String applicationName,
            String target,
            DisplayScaleNormalizer.@Nullable MonitorScale primary,
            Map<String, Object> out) {
        return executeNativeFocus(session, applicationName, target, primary, out, DEFAULT_NATIVE_FOCUS_OPS);
    }

    static Map<String, Object> executeNativeFocus(
            McpSessionContext session,
            @Nullable String applicationName,
            String target,
            DisplayScaleNormalizer.@Nullable MonitorScale primary,
            Map<String, Object> out,
            NativeFocusOps ops) {
        try {
            if (applicationName != null && !applicationName.isBlank()) {
                ops.launchApp().accept(applicationName.trim());
            } else {
                ops.focusTitle().accept(target);
            }
            DisplayScaleNormalizer.Rect normalized = normalizeRegion(ops.focusedWindow().get(), primary);
            session.setFocusedRegion(normalized == null ? null : formatRegion(normalized));
            out.put("focused", true);
            Map<String, Integer> regionMap = regionToMap(normalized);
            if (regionMap != null) {
                out.put("windowRegion", regionMap);
            }
            out.put("diagnostic", "");
            return out;
        } catch (Throwable ex) {
            return unfocusedResult(session, out, safeDiagnostic(ex));
        }
    }

    private static Map<String, Object> unfocusedResult(
            McpSessionContext session, Map<String, Object> out, String diagnostic) {
        session.setFocusedRegion(null);
        out.put("focused", false);
        out.put("diagnostic", diagnostic);
        return out;
    }

    static final class VisualActionRequest {
        private final String action;
        private final double threshold;
        private final @Nullable Integer monitorId;
        private final boolean isSecure;
        private final @Nullable Path resolvedTemplate;
        private final @Nullable Path resolvedTargetTemplate;
        private final byte @Nullable [] decodedBase64;
        private final DisplayScaleNormalizer.@Nullable Rect explicitRegion;
        private final @Nullable String ocrText;
        private final @Nullable String textToType;
        private final @Nullable String secureText;

        private VisualActionRequest(
                String action,
                double threshold,
                @Nullable Integer monitorId,
                boolean isSecure,
                @Nullable Path resolvedTemplate,
                @Nullable Path resolvedTargetTemplate,
                byte @Nullable [] decodedBase64,
                DisplayScaleNormalizer.@Nullable Rect explicitRegion,
                @Nullable String ocrText,
                @Nullable String textToType,
                @Nullable String secureText) {
            this.action = action;
            this.threshold = threshold;
            this.monitorId = monitorId;
            this.isSecure = isSecure;
            this.resolvedTemplate = resolvedTemplate;
            this.resolvedTargetTemplate = resolvedTargetTemplate;
            this.decodedBase64 = decodedBase64;
            this.explicitRegion = explicitRegion;
            this.ocrText = ocrText;
            this.textToType = textToType;
            this.secureText = secureText;
        }

        String action() { return action; }
        double threshold() { return threshold; }
        @Nullable Integer monitorId() { return monitorId; }
        boolean isSecure() { return isSecure; }
        @Nullable Path resolvedTemplate() { return resolvedTemplate; }
        @Nullable Path resolvedTargetTemplate() { return resolvedTargetTemplate; }
        byte @Nullable [] decodedBase64() { return decodedBase64; }
        DisplayScaleNormalizer.@Nullable Rect explicitRegion() { return explicitRegion; }
        @Nullable String ocrText() { return ocrText; }
        @Nullable String textToType() { return textToType; }
        @Nullable String secureText() { return secureText; }
    }

    /** Performs a SikuliX/OculiX visual or OCR desktop action with HiDPI coordinate normalization. */
    @SuppressWarnings("PMD.ExcessiveParameterList") // MCP @Tool parameters define the flat JSON tool schema.
    @Tool(name = "desktop_visual_action", description = "performs a SikuliX/OculiX visual or OCR desktop action with HiDPI coordinate normalization")
    public Map<String, Object> visualAction(
            String action,
            @ToolParam(required = false, description = "workspace template image path") @Nullable String templatePath,
            @ToolParam(required = false, description = "optional base64-encoded PNG template (<= 10 MiB)") @Nullable String templateBase64,
            @ToolParam(required = false, description = "optional OCR text target") @Nullable String ocrText,
            @ToolParam(required = false, description = "template similarity threshold in (0.0, 1.0]") @Nullable Double similarityThreshold,
            @ToolParam(required = false, description = "optional zero-based monitor ID") @Nullable Integer monitorId,
            @ToolParam(required = false, description = "optional region formatted as x,y,width,height") @Nullable String region,
            @ToolParam(required = false, description = "text to type for type/type_append") @Nullable String textToType,
            @ToolParam(required = false, description = "sensitive text to type for type_secure (never returned or logged)") @Nullable String secureText,
            @ToolParam(required = false, description = "target template path for drag_and_drop") @Nullable String targetTemplatePath,
            @ToolParam(required = false, description = "named session ID") @Nullable String sessionId) {
        VisualActionRequest request = buildVisualActionRequest(
                action, templatePath, templateBase64, ocrText, similarityThreshold,
                monitorId, region, textToType, secureText, targetTemplatePath);
        return McpSessionRegistry.runInScope(sessionId, false,
                () -> executeVisualRequest(McpSessionRegistry.currentSession(), request));
    }

    VisualActionRequest buildVisualActionRequest(
            @Nullable String action,
            @Nullable String templatePath,
            @Nullable String templateBase64,
            @Nullable String ocrText,
            @Nullable Double similarityThreshold,
            @Nullable Integer monitorId,
            @Nullable String region,
            @Nullable String textToType,
            @Nullable String secureText,
            @Nullable String targetTemplatePath) {
        String normalizedAction = validateVisualAction(action);
        double threshold = validateSimilarityThreshold(similarityThreshold);
        if (monitorId != null && monitorId < 0) {
            throw new IllegalArgumentException("monitorId must be non-negative.");
        }
        validateVisualActionInputs(normalizedAction, templatePath, templateBase64, ocrText, textToType, secureText, targetTemplatePath);
        Path resolvedTemplate = resolveExistingPath(templatePath, "SikuliX template image");
        Path resolvedTargetTemplate = resolveExistingPath(targetTemplatePath, "SikuliX target template image");
        byte[] decodedBase64 = decodeOptionalBase64(templateBase64);
        DisplayScaleNormalizer.Rect explicitRegion = parseOptionalRegion(region);
        return new VisualActionRequest(
                normalizedAction, threshold, monitorId, "type_secure".equals(normalizedAction),
                resolvedTemplate, resolvedTargetTemplate, decodedBase64, explicitRegion,
                ocrText, textToType, secureText);
    }

    private @Nullable Path resolveExistingPath(@Nullable String path, String label) {
        return (path == null || path.isBlank()) ? null : workspacePolicy.existing(path, label);
    }

    private static byte @Nullable [] decodeOptionalBase64(@Nullable String base64) {
        return (base64 == null || base64.isBlank()) ? null : decodeBoundedTemplateBase64(base64);
    }

    private static DisplayScaleNormalizer.@Nullable Rect parseOptionalRegion(@Nullable String region) {
        return (region == null || region.isBlank()) ? null : parseRegion(region);
    }

    private Map<String, Object> executeVisualRequest(McpSessionContext session, VisualActionRequest request) {
        List<DisplayScaleNormalizer.MonitorScale> monitors = DisplayScaleNormalizer.detectMonitors();
        DisplayScaleNormalizer.MonitorScale monitor = selectMonitor(monitors, request.monitorId());
        double activeScale = monitor != null ? monitor.scaleX() : 1.0;
        List<Double> candidateScales = toDoubleList(DisplayScaleNormalizer.candidateTemplateScales(activeScale));
        DisplayScaleNormalizer.Rect effectiveRegion = resolveEffectiveRegion(request.explicitRegion(), session, monitor);
        Map<String, Object> out = buildVisualResponseBase(session, request, activeScale, candidateScales, effectiveRegion);

        Path tempTemplate = null;
        try {
            byte[] decodedBase64 = request.decodedBase64();
            if (decodedBase64 != null) {
                tempTemplate = Files.createTempFile("shaft-visual-tpl-", ".png");
                Files.write(tempTemplate, decodedBase64);
            }
            if (GraphicsEnvironment.isHeadless()) {
                out.put("successful", false);
                out.put("diagnostic", "Headless environment has no active display for SikuliX visual action.");
                return out;
            }
            Path activeTemplate = request.resolvedTemplate() != null ? request.resolvedTemplate() : tempTemplate;
            return executeVisualAction(out, request, activeTemplate, effectiveRegion, monitor);
        } catch (IOException ioEx) {
            out.put("successful", false);
            out.put("diagnostic", "Failed to materialize template image.");
            return out;
        } finally {
            deleteQuietly(tempTemplate);
        }
    }

    private static Map<String, Object> buildVisualResponseBase(
            McpSessionContext session,
            VisualActionRequest request,
            double activeScale,
            List<Double> candidateScales,
            DisplayScaleNormalizer.@Nullable Rect effectiveRegion) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("action", request.action());
        out.put("sessionId", session.sessionId);
        out.put("scaleFactor", activeScale);
        out.put("candidateScales", candidateScales);
        out.put("similarityThreshold", request.threshold());
        if (effectiveRegion != null) {
            Map<String, Integer> regionMap = regionToMap(effectiveRegion);
            if (regionMap != null) {
                out.put("region", regionMap);
            }
        }
        if (request.isSecure()) {
            out.put("secure", true);
            out.put("redacted", true);
        }
        return out;
    }

    /** Clicks a desktop UI region matching a workspace template image via SHAFT SikuliX. */
    @Tool(name = "desktop_visual_click", description = "clicks a desktop UI region matching a workspace template image via SHAFT.SikuliX when installed")
    public Map<String, Object> visualClick(String templateImagePath) {
        Path path = workspacePolicy.existing(templateImagePath, "SikuliX template image");
        try {
            SHAFT.GUI.SikuliX sikuliX = new SHAFT.GUI.SikuliX();
            sikuliX.element().click(path.toString());
            return Map.of("clicked", true, "templatePath", path.toString());
        } catch (Throwable ex) {
            return Map.of(
                    "clicked", false,
                    "templatePath", path.toString(),
                    "diagnostic", safeDiagnostic(ex),
                    "hint", "Add optional io.github.shafthq:shaft-sikulix dependency on classpath for template-matching desktop clicks.");
        }
    }

    /** Reads visible text from a workspace image or screen capture using OCR. */
    @Tool(name = "desktop_ocr_read", description = "reads visible text from a workspace image or screen capture using shaft-ocr or system Tesseract")
    public Map<String, Object> ocrRead(
            @ToolParam(required = false, description = "workspace image path; omit to OCR a live desktop screenshot") @Nullable String imagePath,
            @ToolParam(required = false, description = "Tesseract language code (default eng)") @Nullable String language) {
        String lang = resolveOcrLanguage(language);
        boolean capturedTemp = imagePath == null || imagePath.isBlank();
        Path targetImage = resolveOcrImage(imagePath);
        if (targetImage == null) {
            return Map.of("successful", false, "text", "", "diagnostic", "No imagePath supplied and display unavailable in headless environment.");
        }
        try {
            return performOcr(targetImage, lang);
        } finally {
            if (capturedTemp) {
                deleteQuietly(targetImage);
            }
        }
    }

    private static String resolveOcrLanguage(@Nullable String language) {
        return (language == null || language.isBlank()) ? "eng" : language.trim();
    }

    private @Nullable Path resolveOcrImage(@Nullable String imagePath) {
        return (imagePath == null || imagePath.isBlank())
                ? captureTempScreen()
                : workspacePolicy.existing(imagePath, "OCR image");
    }

    private Map<String, Object> performOcr(Path targetImage, String lang) {
        if (inProcessOcrRunner != null) {
            try {
                byte[] imageBytes = Files.readAllBytes(targetImage);
                OcrRecognitionResult inProcess = inProcessOcrRunner.recognize(imageBytes, lang);
                if (inProcess != null) {
                    return Map.of(
                            "successful", true,
                            "engine", "shaft-ocr",
                            "language", lang,
                            "text", inProcess.text() == null ? "" : inProcess.text().trim(),
                            "confidence", inProcess.confidence(),
                            "blockCount", inProcess.blockCount());
                }
            } catch (Throwable ignored) {
                // Fall back cleanly to system tesseract CLI.
            }
        }
        var tesseract = runSafe(List.of("tesseract", targetImage.toString(), "stdout", "-l", lang));
        if (tesseract.exitCode() == 0) {
            return Map.of("successful", true, "engine", "tesseract-cli", "language", lang, "text", tesseract.stdout().trim());
        }
        return Map.of(
                "successful", false,
                "engine", "unavailable",
                "text", "",
                "diagnostic", "Add optional shaft-ocr dependency or install tesseract-ocr on PATH.");
    }

    /** Captures a desktop PNG screenshot and optionally saves it inside the MCP workspace. */
    @Tool(name = "desktop_screenshot", description = "captures a desktop PNG screenshot and optionally saves it to the MCP workspace")
    public Map<String, Object> screenshot(
            @ToolParam(required = false, description = "optional workspace-relative PNG output path") String outputPath,
            @ToolParam(required = false, description = "named session ID") String sessionId) {
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            String[] diagHolder = {""};
            byte[] png = captureDisplayBytes(McpSessionRegistry.currentSession(), diagHolder);
            if (png.length == 0) {
                String diag = diagHolder[0] == null ? "" : diagHolder[0];
                return Map.of("captured", false, "bytes", 0,
                        "diagnostic", diag.isBlank() ? "Headless environment has no active X11/Xvfb framebuffer." : diag);
            }
            String savedPath = "";
            if (outputPath != null && !outputPath.isBlank()) {
                Path dest = workspacePolicy.output(outputPath, "desktop screenshot output");
                try {
                    if (dest.getParent() != null) {
                        Files.createDirectories(dest.getParent());
                    }
                    Files.write(dest, png);
                    savedPath = dest.toString();
                } catch (IOException e) {
                    throw new IllegalArgumentException("Failed to write desktop screenshot inside workspace.", e);
                }
            }
            return Map.of(
                    "captured", true,
                    "bytes", png.length,
                    "savedPath", savedPath,
                    "base64Png", Base64.getEncoder().encodeToString(png));
        });
    }

    private String startXvfbIfAvailable(McpSessionContext session) {
        String display = allocateFreeDisplay();
        try {
            Process proc = processRunner.start(List.of("Xvfb", display, "-screen", "0", "1920x1080x24"),
                    workspacePolicy.root(), Map.of());
            session.setXvfb(display, proc);
            return display;
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static String allocateFreeDisplay() {
        for (int num = 99; num <= 199; num++) {
            if (!Files.exists(Path.of("/tmp/.X" + num + "-lock"))) {
                return ":" + num;
            }
        }
        return ":99";
    }

    private List<Map<String, String>> collectAccessibilityNodes(String os, @Nullable String windowTitle) {
        List<Map<String, String>> nodes = new ArrayList<>();
        if (os.contains("mac")) {
            var res = runSafe(List.of("osascript", "-e",
                    "tell application \"System Events\" to get {role, name} of UI elements of front window of first process whose frontmost is true"));
            if (res.exitCode() == 0 && !res.stdout().isBlank()) {
                for (String nodeLabel : res.stdout().split(",", -1)) {
                    if (!nodeLabel.isBlank()) {
                        nodes.add(Map.of("role", "control", "name", nodeLabel.trim(), "id", nodeLabel.trim()));
                    }
                }
            }
        } else if (os.contains("linux")) {
            var res = runSafe(List.of("wmctrl", "-l"));
            if (res.exitCode() == 0 && !res.stdout().isBlank()) {
                res.stdout().lines().map(String::trim).forEach(trimmed -> {
                    if (!trimmed.isEmpty() && (windowTitle == null || windowTitle.isBlank()
                            || trimmed.toLowerCase(Locale.ROOT).contains(windowTitle.toLowerCase(Locale.ROOT)))) {
                        nodes.add(Map.of("role", "window", "name", trimmed, "id", trimmed));
                    }
                });
            }
        }
        return nodes;
    }

    private byte[] captureDisplayBytes(McpSessionContext session) {
        return captureDisplayBytes(session, new String[]{""});
    }

    private byte[] captureDisplayBytes(McpSessionContext session, String[] diagHolder) {
        String xvfbDisplay = session.xvfbDisplay();
        if (DesktopOsInputBridge.hasXvfbDisplay(xvfbDisplay)) {
            byte[] png = displayBridge.captureX11Png(xvfbDisplay);
            if (png.length == 0) {
                diagHolder[0] = displayBridge.lastDiagnostic();
            }
            return DesktopFrameCaptureHelper.refineScreenshot(png, session.focusedRegion());
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (DesktopOsInputBridge.isLinux(os) && displayBridge.isWaylandSession()) {
            byte[] png = displayBridge.captureScreenshotPng(null);
            if (png.length == 0) {
                diagHolder[0] = displayBridge.lastDiagnostic();
            }
            return DesktopFrameCaptureHelper.refineScreenshot(png, session.focusedRegion());
        }
        if (!GraphicsEnvironment.isHeadless()) {
            try {
                BufferedImage img = DesktopFrameCaptureHelper.captureLive(
                        DesktopFrameCaptureHelper.roiFromFocusedRegion(session.focusedRegion()),
                        DesktopHudWindowIds.current()).image();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                ImageIO.write(img, "png", baos);
                return baos.toByteArray();
            } catch (RuntimeException | IOException ignored) {
                // Fall through when live capture fails.
            }
        }
        return new byte[0];
    }

    private @Nullable Path captureTempScreen() {
        byte[] bytes = captureDisplayBytes(McpSessionRegistry.currentSession());
        if (bytes.length == 0) {
            return null;
        }
        try {
            Path tmp = Files.createTempFile("shaft-desktop-ocr-", ".png");
            tmp.toFile().deleteOnExit();
            Files.write(tmp, bytes);
            return tmp;
        } catch (IOException ignored) {
            return null;
        }
    }

    private McpProcessRunner.ProcessResult runSafe(List<String> command) {
        return osInputBridge.runSafe(command, Map.of());
    }

    private static String detectDefaultBackend(String os) {
        if (os.contains("win")) {
            return "windows_uia";
        }
        if (os.contains("mac")) {
            return "macos_mac2";
        }
        return "linux_atspi2";
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException ex) {
            return String.format(Locale.ROOT, "%08x", value.hashCode());
        }
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.isBlank();
    }

    private static void validateWindowTitleRegex(@Nullable String regex) {
        if (regex == null || regex.isBlank()) {
            return;
        }
        if (regex.length() > MAX_WINDOW_TITLE_REGEX_LENGTH) {
            throw new IllegalArgumentException(
                    "windowTitleRegex exceeds maximum length of " + MAX_WINDOW_TITLE_REGEX_LENGTH + " characters.");
        }
        try {
            java.util.regex.Pattern.compile(regex);
        } catch (PatternSyntaxException ex) {
            throw new IllegalArgumentException("Invalid windowTitleRegex syntax: " + ex.getDescription(), ex);
        }
    }

    private static String resolveFocusTarget(
            @Nullable String applicationName, @Nullable String windowTitleRegex) {
        if (applicationName != null && !applicationName.isBlank()) {
            return applicationName.trim();
        }
        if (windowTitleRegex != null && !windowTitleRegex.isBlank()) {
            return windowTitleRegex.trim();
        }
        return "";
    }

    private static String validateVisualAction(@Nullable String action) {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action must not be blank.");
        }
        String normalized = action.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_VISUAL_ACTIONS.contains(normalized)) {
            throw new IllegalArgumentException("Unsupported desktop_visual_action: " + action
                    + ". Supported: " + SUPPORTED_VISUAL_ACTIONS);
        }
        return normalized;
    }

    private static double validateSimilarityThreshold(@Nullable Double threshold) {
        if (threshold == null) {
            return DEFAULT_SIMILARITY_THRESHOLD;
        }
        if (!Double.isFinite(threshold) || threshold <= 0.0 || threshold > 1.0) {
            throw new IllegalArgumentException("similarityThreshold must be finite and in (0.0, 1.0].");
        }
        return threshold;
    }

    private static void validateVisualActionInputs(
            String action, @Nullable String templatePath, @Nullable String templateBase64,
            @Nullable String ocrText, @Nullable String textToType, @Nullable String secureText,
            @Nullable String targetTemplatePath) {
        if (isBlank(templatePath) && isBlank(templateBase64) && isBlank(ocrText)) {
            throw new IllegalArgumentException("Supply templatePath, templateBase64, or ocrText.");
        }
        if ("drag_and_drop".equals(action) && isBlank(targetTemplatePath)) {
            throw new IllegalArgumentException("targetTemplatePath is required for drag_and_drop.");
        }
        if (("type".equals(action) || "type_append".equals(action)) && textToType == null) {
            throw new IllegalArgumentException("textToType is required for " + action + ".");
        }
        if ("type_secure".equals(action) && secureText == null) {
            throw new IllegalArgumentException("secureText is required for type_secure.");
        }
    }

    static byte[] decodeBoundedTemplateBase64(String base64) {
        String trimmed = base64.trim();
        long approxMaxDecoded = ((long) trimmed.length() / 4L) * 3L;
        if (approxMaxDecoded > MAX_TEMPLATE_BASE64_BYTES + 3L) {
            throw new IllegalArgumentException("templateBase64 exceeds maximum size of 10 MiB.");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("templateBase64 is not valid Base64.", ex);
        }
        if (decoded.length == 0 || decoded.length > MAX_TEMPLATE_BASE64_BYTES) {
            throw new IllegalArgumentException("templateBase64 decoded bytes must be between 1 and 10 MiB.");
        }
        return decoded;
    }

    private static DisplayScaleNormalizer.Rect parseRegion(String region) {
        String[] parts = region.split(",", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("region must be formatted as x,y,width,height.");
        }
        try {
            int x = Integer.parseInt(parts[0].trim());
            int y = Integer.parseInt(parts[1].trim());
            int w = Integer.parseInt(parts[2].trim());
            int h = Integer.parseInt(parts[3].trim());
            return new DisplayScaleNormalizer.Rect(x, y, w, h);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("region coordinates must be valid integers.", ex);
        }
    }

    static DisplayScaleNormalizer.@Nullable MonitorScale selectMonitor(
            List<DisplayScaleNormalizer.MonitorScale> monitors, @Nullable Integer monitorId) {
        if (monitors.isEmpty()) {
            return null;
        }
        if (monitorId == null) {
            return monitors.getFirst();
        }
        if (monitorId >= monitors.size()) {
            throw new IllegalArgumentException("monitorId out of range: " + monitorId + " (detected: " + monitors.size() + ").");
        }
        return monitors.get(monitorId);
    }

    static DisplayScaleNormalizer.@Nullable Rect resolveEffectiveRegion(
            DisplayScaleNormalizer.@Nullable Rect explicitRegion,
            McpSessionContext session,
            DisplayScaleNormalizer.@Nullable MonitorScale monitor) {
        if (explicitRegion != null) {
            return monitor != null ? DisplayScaleNormalizer.physicalToLogical(explicitRegion, monitor) : explicitRegion;
        }
        // Explicit monitorId scopes to that monitor when caller omits region (don't let stale focus override it).
        if (monitor != null) {
            return null;
        }
        String stored = session.focusedRegion();
        return (stored == null || stored.isBlank()) ? null : parseRegion(stored);
    }

    static String formatRegion(DisplayScaleNormalizer.Rect rect) {
        return rect.x() + "," + rect.y() + "," + rect.width() + "," + rect.height();
    }

    static DisplayScaleNormalizer.@Nullable Rect normalizeRegion(
            @Nullable Region raw, DisplayScaleNormalizer.@Nullable MonitorScale monitor) {
        if (raw == null || raw.getW() <= 0 || raw.getH() <= 0) {
            return null;
        }
        DisplayScaleNormalizer.Rect phys = new DisplayScaleNormalizer.Rect(raw.getX(), raw.getY(), raw.getW(), raw.getH());
        return monitor != null ? DisplayScaleNormalizer.physicalToLogical(phys, monitor) : phys;
    }

    static @Nullable Map<String, Integer> regionToMap(DisplayScaleNormalizer.@Nullable Rect rect) {
        if (rect == null) {
            return null;
        }
        return Map.of("x", rect.x(), "y", rect.y(), "width", rect.width(), "height", rect.height());
    }

    static List<Double> toDoubleList(double[] values) {
        List<Double> list = new ArrayList<>(values.length);
        for (double value : values) {
            list.add(value);
        }
        return list;
    }

    static Map<String, Object> executeVisualAction(
            Map<String, Object> out,
            VisualActionRequest request,
            @Nullable Path activeTemplate,
            DisplayScaleNormalizer.@Nullable Rect effectiveRegion,
            DisplayScaleNormalizer.@Nullable MonitorScale monitor) {
        try {
            Region searchRegion = resolveSearchRegion(effectiveRegion, request.monitorId());
            if ("wait_vanish".equals(request.action()) && activeTemplate != null) {
                return executeWaitVanish(out, searchRegion, activeTemplate, request.threshold());
            }
            if ("find_all".equals(request.action()) && activeTemplate != null) {
                return executeFindAll(out, searchRegion, activeTemplate, request.threshold(), monitor);
            }
            String ocrText = request.ocrText();
            if (ocrText != null && !ocrText.isBlank() && isOcrVisualAction(request.action())) {
                return executeOcrVisualAction(out, request.action(), ocrText, request.threshold(), effectiveRegion, request.monitorId());
            }
            if (activeTemplate == null) {
                out.put("successful", false);
                out.put("diagnostic", "Template image is required for action: " + request.action());
                return out;
            }
            Path targetTemplate = request.resolvedTargetTemplate();
            dispatchTemplateAction(
                    searchRegion,
                    request.action(),
                    activeTemplate.toString(),
                    targetTemplate == null ? null : targetTemplate.toString(),
                    request.threshold(),
                    request.textToType(),
                    request.secureText());
            out.put("successful", true);
            return out;
        } catch (Throwable ex) {
            out.put("successful", false);
            out.put("diagnostic", request.isSecure()
                    ? "Secure desktop visual action failed (" + ex.getClass().getSimpleName() + ")."
                    : safeDiagnostic(ex));
            return out;
        }
    }

    static Region resolveSearchRegion(
            DisplayScaleNormalizer.@Nullable Rect effectiveRegion, @Nullable Integer monitorId) {
        if (effectiveRegion != null) {
            return new Region(effectiveRegion.x(), effectiveRegion.y(),
                    effectiveRegion.width(), effectiveRegion.height());
        }
        if (monitorId != null && monitorId >= 0 && monitorId < Screen.getNumberScreens()) {
            return new Screen(monitorId);
        }
        return new Screen();
    }

    static boolean isOcrVisualAction(String action) {
        return "click".equals(action) || "double_click".equals(action) || "hover".equals(action);
    }

    static Map<String, Object> executeWaitVanish(
            Map<String, Object> out, Region searchRegion, Path activeTemplate, double threshold) {
        boolean vanished = searchRegion.waitVanish(
                new Pattern(activeTemplate.toString()).similar((float) threshold), 5.0);
        out.put("successful", vanished);
        return out;
    }

    static Map<String, Object> executeFindAll(
            Map<String, Object> out,
            Region searchRegion,
            Path activeTemplate,
            double threshold,
            DisplayScaleNormalizer.@Nullable MonitorScale monitor) throws FindFailed {
        List<Map<String, Object>> matches = findAllMatches(searchRegion, activeTemplate, threshold, monitor);
        out.put("successful", !matches.isEmpty());
        out.put("matchCount", matches.size());
        out.put("matches", matches);
        return out;
    }

    static Map<String, Object> executeOcrVisualAction(
            Map<String, Object> out,
            String action,
            String ocrText,
            double threshold,
            DisplayScaleNormalizer.@Nullable Rect effectiveRegion,
            @Nullable Integer monitorId) {
        boolean priorActionLogs = org.sikuli.basics.Settings.ActionLogs;
        boolean priorDebugLogs = org.sikuli.basics.Settings.DebugLogs;
        DisplayScaleNormalizer.@Nullable Rect scopedRegion = effectiveRegion;
        if (scopedRegion == null && monitorId != null && monitorId >= 0 && monitorId < Screen.getNumberScreens()) {
            Screen screen = new Screen(monitorId);
            scopedRegion = new DisplayScaleNormalizer.Rect(screen.getX(), screen.getY(), screen.getW(), screen.getH());
        }
        SikuliActions sikuli = new SikuliActions();
        org.sikuli.basics.Settings.ActionLogs = priorActionLogs;
        org.sikuli.basics.Settings.DebugLogs = priorDebugLogs;
        OcrTarget target = buildOcrTarget(ocrText, threshold, scopedRegion);
        switch (action) {
            case "click" -> sikuli.click(target);
            case "double_click" -> sikuli.doubleClick(target);
            case "hover" -> sikuli.hover(target);
            default -> throw new IllegalArgumentException("Unsupported OCR visual action: " + action);
        }
        out.put("successful", true);
        return out;
    }

    static void dispatchTemplateAction(
            Region searchRegion, String action, String template, @Nullable String targetTemplate,
            double threshold, @Nullable String textToType, @Nullable String secureText)
            throws FindFailed {
        Pattern pattern = new Pattern(template).similar((float) threshold);
        switch (action) {
            case "click" -> searchRegion.wait(pattern).click();
            case "double_click" -> searchRegion.wait(pattern).doubleClick();
            case "right_click" -> searchRegion.wait(pattern).rightClick();
            case "hover" -> searchRegion.wait(pattern).hover();
            case "drag_and_drop" -> dragAndDropOnRegion(searchRegion, pattern, targetTemplate, threshold);
            case "type" -> clearAndTypeOnRegion(searchRegion, pattern, textToType);
            case "type_append" -> typeAppendOnRegion(searchRegion, pattern, textToType);
            case "type_secure" -> typeSecureOnRegion(searchRegion, pattern, secureText);
            default -> throw new IllegalArgumentException("Unsupported desktop_visual_action: " + action);
        }
    }

    private static void typeSecureOnRegion(Region searchRegion, Pattern pattern, @Nullable String secret)
            throws FindFailed {
        if (secret == null) {
            throw new IllegalArgumentException("secureText is required for type_secure.");
        }
        synchronized (SECURE_TYPE_LOCK) {
            boolean priorActionLogs = org.sikuli.basics.Settings.ActionLogs;
            boolean priorDebugLogs = org.sikuli.basics.Settings.DebugLogs;
            int priorDebugLevel = org.sikuli.basics.Debug.getDebugLevel();
            boolean hasNonAscii = hasNonAscii(secret);
            java.awt.datatransfer.Transferable priorClipboard = hasNonAscii ? snapshotClipboard() : null;
            try {
                // Suppress SikuliX/OculiX action & debug logging so plaintext secret is never emitted.
                org.sikuli.basics.Settings.ActionLogs = false;
                org.sikuli.basics.Settings.DebugLogs = false;
                org.sikuli.basics.Debug.setDebugLevel(0);
                Match match = searchRegion.wait(pattern);
                match.click();
                match.type("a", org.sikuli.script.KeyModifier.CTRL);
                match.type(Key.BACKSPACE);
                match.type(secret);
            } finally {
                if (hasNonAscii) {
                    restoreOrClearClipboard(priorClipboard);
                }
                org.sikuli.basics.Debug.setDebugLevel(priorDebugLevel);
                org.sikuli.basics.Settings.DebugLogs = priorDebugLogs;
                org.sikuli.basics.Settings.ActionLogs = priorActionLogs;
            }
        }
    }

    static boolean hasNonAscii(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) > 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static java.awt.datatransfer.@Nullable Transferable snapshotClipboard() {
        if (GraphicsEnvironment.isHeadless()) {
            return null;
        }
        try {
            return Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static void restoreOrClearClipboard(java.awt.datatransfer.@Nullable Transferable prior) {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        try {
            java.awt.datatransfer.Transferable replacement =
                    prior != null ? prior : new java.awt.datatransfer.StringSelection("");
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(replacement, null);
        } catch (RuntimeException ignored) {
            // Best-effort clipboard scrub after non-ASCII secure typing.
        }
    }

    private static void dragAndDropOnRegion(
            Region searchRegion, Pattern source, @Nullable String targetTemplate, double threshold)
            throws FindFailed {
        if (targetTemplate == null || targetTemplate.isBlank()) {
            throw new IllegalArgumentException("targetTemplatePath is required for drag_and_drop.");
        }
        searchRegion.dragDrop(source, new Pattern(targetTemplate).similar((float) threshold));
    }

    private static void typeAppendOnRegion(Region searchRegion, Pattern pattern, @Nullable String text)
            throws FindFailed {
        if (text == null) {
            throw new IllegalArgumentException("textToType is required for type_append.");
        }
        searchRegion.wait(pattern).type(text);
    }

    private static void clearAndTypeOnRegion(Region searchRegion, Pattern pattern, @Nullable String text)
            throws FindFailed {
        if (text == null) {
            throw new IllegalArgumentException("Text is required for typing.");
        }
        Match match = searchRegion.wait(pattern);
        String existing = match.getText();
        int existingLen = existing == null ? 0 : existing.replace("\n", "").trim().length();
        for (int i = 0; i < existingLen; i++) {
            match.type(Key.BACKSPACE);
        }
        match.type(text);
    }

    private static List<Map<String, Object>> findAllMatches(
            Region searchRegion,
            Path template,
            double threshold,
            DisplayScaleNormalizer.@Nullable MonitorScale monitor) throws FindFailed {
        Iterator<Match> iter = searchRegion.findAll(new Pattern(template.toString()).similar((float) threshold));
        List<Map<String, Object>> matches = new ArrayList<>();
        while (iter != null && iter.hasNext()) {
            Match match = iter.next();
            DisplayScaleNormalizer.Rect normalized = normalizeRegion(match, monitor);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("score", match.getScore());
            Map<String, Integer> regionMap = regionToMap(normalized);
            if (regionMap != null) {
                item.put("region", regionMap);
            }
            matches.add(item);
        }
        return matches;
    }

    private static OcrTarget buildOcrTarget(
            String ocrText, double threshold, DisplayScaleNormalizer.@Nullable Rect effectiveRegion) {
        OcrTarget target = OcrTarget.containing(ocrText).minimumConfidence(threshold);
        if (effectiveRegion != null) {
            target = target.within(new OcrRectangle(
                    effectiveRegion.x(), effectiveRegion.y(), effectiveRegion.width(), effectiveRegion.height()));
        }
        return target;
    }

    private static String safeDiagnostic(Throwable ex) {
        return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
    }

    static OcrRecognitionResult defaultInProcessOcr(byte[] imageBytes, String language) {
        String[] languages = Arrays.stream(language.split("\\+", -1))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
        OcrOptions options = languages.length == 0
                ? OcrOptions.defaults()
                : OcrOptions.defaults().withLanguages(languages);
        OcrResult result = OcrProcessingFacade.recognize(imageBytes, options);
        List<OcrTextBlock> blocks = result.blocks();
        double confidence = blocks.isEmpty()
                ? 0.0
                : blocks.stream().mapToDouble(OcrTextBlock::confidence).average().orElse(0.0);
        return new OcrRecognitionResult(result.fullText(), confidence, blocks.size());
    }

    /**
     * Speculative desktop action batch that halts at the first diverged predicate.
     *
     * @param stepsJson JSON array of speculative steps
     * @return completedSteps/haltedAt/freshState
     */
    @Tool(name = "desktop_act_speculative_batch", description = "runs a speculative desktop action batch with inline OsPredicate checks and halts at the first diverged step")
    public Map<String, Object> speculativeBatch(String stepsJson) {
        OsPredicateEvaluator.Snapshot start = new OsPredicateEvaluator.Snapshot("start", "a11y0", "roi0", "geo0");
        List<OsPredicateEvaluator.Step> steps = new ArrayList<>();
        if (stepsJson != null && !stepsJson.isBlank()) {
            try {
                tools.jackson.databind.JsonNode root = new tools.jackson.databind.ObjectMapper().readTree(stepsJson);
                if (root.isArray()) {
                    for (tools.jackson.databind.JsonNode node : root) {
                        String name = node.path("name").asText("step");
                        OsPredicateEvaluator.Kind kind = OsPredicateEvaluator.Kind.valueOf(
                                node.path("kind").asText("WINDOW_GEOMETRY_STABLE"));
                        tools.jackson.databind.JsonNode after = node.path("after");
                        steps.add(new OsPredicateEvaluator.Step(name, kind, new OsPredicateEvaluator.Snapshot(
                                after.path("focusOwner").asText(start.focusOwner()),
                                after.path("a11yDigest").asText(start.a11yDigest()),
                                after.path("roiHash").asText(start.roiHash()),
                                after.path("geometryDigest").asText(start.geometryDigest()))));
                    }
                }
            } catch (RuntimeException ignored) {
                return OsPredicateEvaluator.speculativeBatch(start, List.of());
            }
        }
        if (steps.isEmpty()) {
            steps.add(new OsPredicateEvaluator.Step("noop", OsPredicateEvaluator.Kind.WINDOW_GEOMETRY_STABLE, start));
        }
        return OsPredicateEvaluator.speculativeBatch(start, steps);
    }

    static void deleteQuietly(@Nullable Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // Best-effort temp cleanup.
            }
        }
    }
}
