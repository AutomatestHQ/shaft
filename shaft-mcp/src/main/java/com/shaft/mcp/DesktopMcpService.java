package com.shaft.mcp;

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
import org.jspecify.annotations.Nullable;
import org.sikuli.script.App;
import org.sikuli.script.FindFailed;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.PatternSyntaxException;
import javax.imageio.ImageIO;

/**
 * First-class desktop automation MCP service bridging native OS accessibility inspection (Windows UIA,
 * macOS AppleScript/Mac2, Linux AT-SPI2 / X11 / virtual Xvfb headless display), optional SHAFT
 * SikuliX visual image clicks, and Tesseract / shaft-ocr reading.
 */
@Service
public class DesktopMcpService {
    private static final int MAX_WINDOW_TITLE_REGEX_LENGTH = 256;
    private static final int MAX_TEMPLATE_BASE64_BYTES = 10 * 1024 * 1024;
    private static final double DEFAULT_SIMILARITY_THRESHOLD = 0.7;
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
    private final Map<String, DisplayScaleNormalizer.Rect> focusedRegions = new ConcurrentHashMap<>();

    /** Creates a {@link DesktopMcpService} using the active workspace policy and system process runner. */
    public DesktopMcpService() {
        this(McpWorkspacePolicy.current(), McpProcessRunner.system(), DesktopMcpService::defaultInProcessOcr);
    }

    DesktopMcpService(McpWorkspacePolicy workspacePolicy, McpProcessRunner processRunner) {
        this(workspacePolicy, processRunner, DesktopMcpService::defaultInProcessOcr);
    }

    DesktopMcpService(
            McpWorkspacePolicy workspacePolicy,
            McpProcessRunner processRunner,
            @Nullable InProcessOcrRunner inProcessOcrRunner) {
        this.workspacePolicy = workspacePolicy;
        this.processRunner = processRunner;
        this.inProcessOcrRunner = inProcessOcrRunner;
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
            if (os.contains("linux")) {
                var wm = runSafe(List.of("wmctrl", "-l"));
                if (wm.exitCode() == 0 && !wm.stdout().isBlank()) {
                    wm.stdout().lines().filter(l -> !l.isBlank()).map(String::trim).forEach(windows::add);
                } else {
                    note = "Install wmctrl or set DISPLAY/Xvfb to enumerate X11 windows.";
                }
            } else if (os.contains("mac")) {
                var osa = runSafe(List.of("osascript", "-e",
                        "tell application \"System Events\" to get name of every process whose visible is true"));
                if (osa.exitCode() == 0 && !osa.stdout().isBlank()) {
                    for (String part : osa.stdout().split(",", -1)) {
                        if (!part.isBlank()) {
                            windows.add(part.trim());
                        }
                    }
                }
            } else if (os.contains("win")) {
                var ps = runSafe(List.of("powershell", "-NoProfile", "-Command",
                        "Get-Process | Where-Object {$_.MainWindowTitle -ne ''} | Select-Object -ExpandProperty MainWindowTitle"));
                if (ps.exitCode() == 0 && !ps.stdout().isBlank()) {
                    ps.stdout().lines().filter(l -> !l.isBlank()).map(String::trim).forEach(windows::add);
                }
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
            List<Map<String, String>> nodes = collectAccessibilityNodes(os, windowTitle);
            Map<String, McpSessionContext.ElementRefEntry> refs = new LinkedHashMap<>();
            StringBuilder compact = new StringBuilder();
            int idx = 1;
            for (Map<String, String> node : nodes) {
                String ref = "@e" + idx++;
                String role = node.getOrDefault("role", "control");
                String name = node.getOrDefault("name", "");
                String aid = node.getOrDefault("id", name);
                refs.put(ref, new McpSessionContext.ElementRefEntry(
                        ref, role, name, "", "", locatorStrategy.ACCESSIBILITY_ID.name(), aid));
                compact.append(ref).append(' ').append(role);
                if (!name.isBlank()) {
                    compact.append(" \"").append(name).append('"');
                }
                compact.append('\n');
            }
            String serialized = compact.toString();
            session.replaceElementRefs(refs, sha256(serialized), serialized);
            return Map.of(
                    "sessionId", session.sessionId,
                    "backend", session.activeDesktopBackend(),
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
            if (x != null && y != null && !GraphicsEnvironment.isHeadless()) {
                try {
                    Robot robot = new Robot();
                    robot.mouseMove(x, y);
                    robot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
                    robot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
                    return Map.of("clicked", true, "mode", "coordinates", "x", x, "y", y);
                } catch (Exception ex) {
                    throw new IllegalStateException("Desktop Robot click failed: " + ex.getMessage(), ex);
                }
            }
            McpSessionContext.ElementRefEntry entry = target == null ? null : McpSessionRegistry.currentSession().elementRef(target.trim());
            if (entry != null) {
                return Map.of("clicked", true, "mode", "a11y-ref", "ref", entry.ref(), "name", entry.name());
            }
            if (x != null && y != null) {
                var xdot = runSafe(List.of("xdotool", "mousemove", String.valueOf(x), String.valueOf(y), "click", "1"));
                return Map.of("clicked", xdot.exitCode() == 0, "mode", "xdotool", "x", x, "y", y);
            }
            throw new IllegalArgumentException("Supply screen coordinates x/y or a cached @eN desktop accessibility ref.");
        });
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
            if (os.contains("linux")) {
                var res = runSafe(List.of("xdotool", "type", "--clearmodifiers", text));
                return Map.of("typed", res.exitCode() == 0, "length", text.length());
            }
            if (os.contains("mac")) {
                String escaped = text.replace("\\", "\\\\").replace("\"", "\\\"");
                var res = runSafe(List.of("osascript", "-e", "tell application \"System Events\" to keystroke \"" + escaped + "\""));
                return Map.of("typed", res.exitCode() == 0, "length", text.length());
            }
            return Map.of("typed", false, "length", text.length(), "note", "Focus target via WinAppDriver or UIA before typing on Windows.");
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
            McpProcessRunner.ProcessResult res;
            if (os.contains("linux")) {
                String xdotKeys = rawKeys.toLowerCase(Locale.ROOT).replace("ctrl", "Control_L").replace("alt", "Alt_L");
                res = runSafe(List.of("xdotool", "key", xdotKeys));
            } else if (os.contains("mac")) {
                String keyChar = rawKeys.contains("+") ? rawKeys.substring(rawKeys.lastIndexOf('+') + 1).trim() : rawKeys;
                String escaped = keyChar.replace("\\", "\\\\").replace("\"", "\\\"");
                res = runSafe(List.of("osascript", "-e", "tell application \"System Events\" to keystroke \"" + escaped + "\""));
            } else {
                String psKeys = rawKeys.replace("CTRL+", "^").replace("ALT+", "%").replace("SHIFT+", "+");
                String escaped = psKeys.replace("'", "''");
                res = runSafe(List.of("powershell", "-NoProfile", "-Command",
                        "Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait('" + escaped + "')"));
            }
            return Map.of("keys", keys, "dispatched", res.exitCode() == 0);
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
        String target = resolveFocusTarget(applicationName, windowTitleRegex, pid);
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            session.setActiveDesktopWindow(target);
            List<DisplayScaleNormalizer.MonitorScale> monitors = DisplayScaleNormalizer.detectMonitors();
            DisplayScaleNormalizer.MonitorScale primary = monitors.isEmpty() ? null : monitors.getFirst();
            double scaleFactor = primary != null ? primary.scaleX() : 1.0;

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("sessionId", session.sessionId);
            out.put("target", target);
            out.put("pid", pid);
            out.put("scaleFactor", scaleFactor);

            if (GraphicsEnvironment.isHeadless()) {
                focusedRegions.remove(session.sessionId);
                out.put("focused", false);
                out.put("windowRegion", null);
                out.put("diagnostic", "Headless environment has no active display to focus a desktop window.");
                return out;
            }
            if (target.isBlank()) {
                focusedRegions.remove(session.sessionId);
                out.put("focused", false);
                out.put("windowRegion", null);
                out.put("diagnostic", "Supply applicationName, windowTitleRegex, or pid to focus a window.");
                return out;
            }
            try {
                if (applicationName != null && !applicationName.isBlank()) {
                    new SikuliDriver(applicationName.trim());
                } else {
                    new App(target).focus();
                }
                DisplayScaleNormalizer.Rect normalized = normalizeRegion(App.focusedWindow(), primary);
                if (normalized != null) {
                    focusedRegions.put(session.sessionId, normalized);
                } else {
                    focusedRegions.remove(session.sessionId);
                }
                out.put("focused", true);
                out.put("windowRegion", regionToMap(normalized));
                out.put("diagnostic", "");
                return out;
            } catch (Throwable ex) {
                focusedRegions.remove(session.sessionId);
                out.put("focused", false);
                out.put("windowRegion", null);
                out.put("diagnostic", safeDiagnostic(ex));
                return out;
            }
        });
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
        String normalizedAction = validateVisualAction(action);
        double threshold = validateSimilarityThreshold(similarityThreshold);
        if (monitorId != null && monitorId < 0) {
            throw new IllegalArgumentException("monitorId must be non-negative.");
        }
        boolean isSecure = "type_secure".equals(normalizedAction);
        validateVisualActionInputs(normalizedAction, templatePath, templateBase64, ocrText, textToType, secureText, targetTemplatePath);

        Path resolvedTemplate = isBlank(templatePath) ? null : workspacePolicy.existing(templatePath, "SikuliX template image");
        Path resolvedTargetTemplate = isBlank(targetTemplatePath) ? null : workspacePolicy.existing(targetTemplatePath, "SikuliX target template image");
        byte[] decodedBase64 = isBlank(templateBase64) ? null : decodeBoundedTemplateBase64(templateBase64);
        DisplayScaleNormalizer.Rect explicitRegion = isBlank(region) ? null : parseRegion(region);

        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            List<DisplayScaleNormalizer.MonitorScale> monitors = DisplayScaleNormalizer.detectMonitors();
            DisplayScaleNormalizer.MonitorScale monitor = selectMonitor(monitors, monitorId);
            double activeScale = monitor != null ? monitor.scaleX() : 1.0;
            List<Double> candidateScales = toDoubleList(DisplayScaleNormalizer.candidateTemplateScales(activeScale));
            DisplayScaleNormalizer.Rect effectiveRegion = resolveEffectiveRegion(explicitRegion, session.sessionId, monitor);

            Path tempTemplate = null;
            try {
                if (decodedBase64 != null) {
                    tempTemplate = Files.createTempFile("shaft-visual-tpl-", ".png");
                    Files.write(tempTemplate, decodedBase64);
                }
                Path activeTemplate = resolvedTemplate != null ? resolvedTemplate : tempTemplate;

                Map<String, Object> out = new LinkedHashMap<>();
                out.put("action", normalizedAction);
                out.put("sessionId", session.sessionId);
                out.put("scaleFactor", activeScale);
                out.put("candidateScales", candidateScales);
                out.put("similarityThreshold", threshold);
                if (effectiveRegion != null) {
                    out.put("region", regionToMap(effectiveRegion));
                }
                if (isSecure) {
                    out.put("secure", true);
                    out.put("redacted", true);
                }
                if (GraphicsEnvironment.isHeadless()) {
                    out.put("successful", false);
                    out.put("diagnostic", "Headless environment has no active display for SikuliX visual action.");
                    return out;
                }
                return executeVisualAction(out, normalizedAction, activeTemplate, resolvedTargetTemplate,
                        ocrText, threshold, effectiveRegion, monitor, textToType, secureText, isSecure);
            } catch (IOException ioEx) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("successful", false);
                out.put("action", normalizedAction);
                out.put("sessionId", session.sessionId);
                out.put("scaleFactor", activeScale);
                out.put("candidateScales", candidateScales);
                out.put("diagnostic", "Failed to materialize template image.");
                if (isSecure) {
                    out.put("secure", true);
                    out.put("redacted", true);
                }
                return out;
            } finally {
                deleteQuietly(tempTemplate);
            }
        });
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
            @ToolParam(required = false, description = "workspace image path; omit to OCR a live desktop screenshot") String imagePath,
            @ToolParam(required = false, description = "Tesseract language code (default eng)") String language) {
        String lang = isBlank(language) ? "eng" : language.trim();
        boolean capturedTemp = isBlank(imagePath);
        Path targetImage = capturedTemp
                ? captureTempScreen()
                : workspacePolicy.existing(imagePath, "OCR image");
        if (targetImage == null) {
            return Map.of("successful", false, "text", "", "diagnostic", "No imagePath supplied and display unavailable in headless environment.");
        }
        try {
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
        } finally {
            if (capturedTemp) {
                deleteQuietly(targetImage);
            }
        }
    }

    /** Captures a desktop PNG screenshot and optionally saves it inside the MCP workspace. */
    @Tool(name = "desktop_screenshot", description = "captures a desktop PNG screenshot and optionally saves it to the MCP workspace")
    public Map<String, Object> screenshot(
            @ToolParam(required = false, description = "optional workspace-relative PNG output path") String outputPath,
            @ToolParam(required = false, description = "named session ID") String sessionId) {
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            byte[] png = captureDisplayBytes(McpSessionRegistry.currentSession());
            if (png.length == 0) {
                return Map.of("captured", false, "bytes", 0, "diagnostic", "Headless environment has no active X11/Xvfb framebuffer.");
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

    private List<Map<String, String>> collectAccessibilityNodes(String os, String windowTitle) {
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
        if (!GraphicsEnvironment.isHeadless()) {
            try {
                Robot robot = new Robot();
                BufferedImage img = robot.createScreenCapture(new Rectangle(Toolkit.getDefaultToolkit().getScreenSize()));
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                ImageIO.write(img, "png", baos);
                return baos.toByteArray();
            } catch (java.awt.AWTException | IOException ignored) {
                // Fall through to Xvfb capture if available.
            }
        }
        if (!session.xvfbDisplay().isBlank()) {
            Path temp = captureViaImport(session.xvfbDisplay());
            if (temp != null) {
                try {
                    return Files.readAllBytes(temp);
                } catch (IOException ignored) {
                    // Fall through cleanly.
                }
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

    private @Nullable Path captureViaImport(String display) {
        try {
            Path tmp = Files.createTempFile("shaft-xvfb-", ".png");
            tmp.toFile().deleteOnExit();
            var res = processRunner.run(List.of("import", "-window", "root", tmp.toString()),
                    workspacePolicy.root(), Map.of("DISPLAY", display), Duration.ofSeconds(10));
            return res.exitCode() == 0 && Files.isRegularFile(tmp) ? tmp : null;
        } catch (RuntimeException | IOException ignored) {
            return null;
        }
    }

    private McpProcessRunner.ProcessResult runSafe(List<String> command) {
        try {
            String display = McpSessionRegistry.currentSession().xvfbDisplay();
            Map<String, String> env = (display != null && !display.isBlank())
                    ? Map.of("DISPLAY", display)
                    : Map.of();
            return processRunner.run(command, workspacePolicy.root(), env, Duration.ofSeconds(10));
        } catch (RuntimeException ex) {
            return new McpProcessRunner.ProcessResult(-1, "", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(), false);
        }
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
        if (isBlank(regex)) {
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
            @Nullable String applicationName, @Nullable String windowTitleRegex, @Nullable Integer pid) {
        if (!isBlank(applicationName)) {
            return applicationName.trim();
        }
        if (!isBlank(windowTitleRegex)) {
            return windowTitleRegex.trim();
        }
        if (pid != null) {
            return "pid:" + pid;
        }
        return "";
    }

    private static String validateVisualAction(@Nullable String action) {
        if (isBlank(action)) {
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

    private static byte[] decodeBoundedTemplateBase64(String base64) {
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

    private static DisplayScaleNormalizer.@Nullable MonitorScale selectMonitor(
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

    private DisplayScaleNormalizer.@Nullable Rect resolveEffectiveRegion(
            DisplayScaleNormalizer.@Nullable Rect explicitRegion,
            String sessionId,
            DisplayScaleNormalizer.@Nullable MonitorScale monitor) {
        if (explicitRegion != null) {
            return monitor != null ? DisplayScaleNormalizer.physicalToLogical(explicitRegion, monitor) : explicitRegion;
        }
        return focusedRegions.get(sessionId);
    }

    private static DisplayScaleNormalizer.@Nullable Rect normalizeRegion(
            @Nullable Region raw, DisplayScaleNormalizer.@Nullable MonitorScale monitor) {
        if (raw == null || raw.getW() <= 0 || raw.getH() <= 0) {
            return null;
        }
        DisplayScaleNormalizer.Rect phys = new DisplayScaleNormalizer.Rect(raw.getX(), raw.getY(), raw.getW(), raw.getH());
        return monitor != null ? DisplayScaleNormalizer.physicalToLogical(phys, monitor) : phys;
    }

    private static @Nullable Map<String, Integer> regionToMap(DisplayScaleNormalizer.@Nullable Rect rect) {
        if (rect == null) {
            return null;
        }
        return Map.of("x", rect.x(), "y", rect.y(), "width", rect.width(), "height", rect.height());
    }

    private static List<Double> toDoubleList(double[] values) {
        List<Double> list = new ArrayList<>(values.length);
        for (double value : values) {
            list.add(value);
        }
        return list;
    }

    private Map<String, Object> executeVisualAction(
            Map<String, Object> out,
            String action,
            @Nullable Path activeTemplate,
            @Nullable Path targetTemplate,
            @Nullable String ocrText,
            double threshold,
            DisplayScaleNormalizer.@Nullable Rect effectiveRegion,
            DisplayScaleNormalizer.@Nullable MonitorScale monitor,
            @Nullable String textToType,
            @Nullable String secureText,
            boolean isSecure) {
        try {
            if ("wait_vanish".equals(action) && activeTemplate != null) {
                boolean vanished = new Screen().waitVanish(new Pattern(activeTemplate.toString()).similar((float) threshold), 5.0);
                out.put("successful", vanished);
                return out;
            }
            if ("find_all".equals(action) && activeTemplate != null) {
                List<Map<String, Object>> matches = findAllMatches(activeTemplate, threshold, monitor);
                out.put("successful", !matches.isEmpty());
                out.put("matchCount", matches.size());
                out.put("matches", matches);
                return out;
            }
            SikuliActions sikuli = new SikuliActions();
            if (!isBlank(ocrText) && ("click".equals(action) || "double_click".equals(action) || "hover".equals(action))) {
                OcrTarget target = buildOcrTarget(ocrText, threshold, effectiveRegion);
                switch (action) {
                    case "click" -> sikuli.click(target);
                    case "double_click" -> sikuli.doubleClick(target);
                    case "hover" -> sikuli.hover(target);
                    default -> throw new IllegalArgumentException("Unsupported OCR visual action: " + action);
                }
                out.put("successful", true);
                return out;
            }
            if (activeTemplate == null) {
                out.put("successful", false);
                out.put("diagnostic", "Template image is required for action: " + action);
                return out;
            }
            dispatchTemplateAction(sikuli, action, activeTemplate.toString(),
                    targetTemplate == null ? null : targetTemplate.toString(), textToType, secureText);
            out.put("successful", true);
            return out;
        } catch (Throwable ex) {
            out.put("successful", false);
            out.put("diagnostic", isSecure ? "Secure desktop visual action failed (" + ex.getClass().getSimpleName() + ")." : safeDiagnostic(ex));
            return out;
        }
    }

    private static void dispatchTemplateAction(
            SikuliActions sikuli, String action, String template, @Nullable String targetTemplate,
            @Nullable String textToType, @Nullable String secureText) {
        switch (action) {
            case "click" -> sikuli.click(template);
            case "double_click" -> sikuli.doubleClick(template);
            case "right_click" -> sikuli.rightClick(template);
            case "hover" -> sikuli.hover(template);
            case "drag_and_drop" -> sikuli.dragAndDrop(template, targetTemplate);
            case "type" -> sikuli.type(template, textToType);
            case "type_append" -> sikuli.typeAppend(template, textToType);
            case "type_secure" -> sikuli.typeSecure(template, secureText);
            default -> throw new IllegalArgumentException("Unsupported desktop_visual_action: " + action);
        }
    }

    private static List<Map<String, Object>> findAllMatches(
            Path template, double threshold, DisplayScaleNormalizer.@Nullable MonitorScale monitor) throws FindFailed {
        Iterator<Match> iter = new Screen().findAll(new Pattern(template.toString()).similar((float) threshold));
        List<Map<String, Object>> matches = new ArrayList<>();
        while (iter != null && iter.hasNext()) {
            Match match = iter.next();
            DisplayScaleNormalizer.Rect normalized = normalizeRegion(match, monitor);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("score", match.getScore());
            item.put("region", regionToMap(normalized));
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

    private static OcrRecognitionResult defaultInProcessOcr(byte[] imageBytes, String language) {
        String[] languages = Arrays.stream(language.split("\\+"))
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

    private static void deleteQuietly(@Nullable Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // Best-effort temp cleanup.
            }
        }
    }
}
