package com.shaft.commandline.command;

import com.shaft.commandline.mcp.McpException;
import com.shaft.commandline.runtime.ArgumentParser;
import com.shaft.commandline.runtime.ConnectionFactory;
import com.shaft.commandline.runtime.McpConnector;
import com.shaft.commandline.runtime.ToolOptions;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;
import tools.jackson.databind.node.ObjectNode;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * Curated desktop automation shortcuts across native accessibility, Xvfb headless displays, OCR, and SikuliX.
 */
@Command(mixinStandardHelpOptions = true,
        name = "desktop",
        description = "Desktop shortcuts: start | windows | inspect | click | type | hotkey | ocr | match | screenshot.")
public final class DesktopCommand implements Callable<Integer> {

    private static final Map<String, String> ACTIONS = Map.ofEntries(
            Map.entry("start", "desktop_session_start"),
            Map.entry("windows", "desktop_windows"),
            Map.entry("focus", "desktop_window_focus"),
            Map.entry("inspect", "desktop_inspect_tree"),
            Map.entry("click", "desktop_click"),
            Map.entry("type", "desktop_type"),
            Map.entry("hotkey", "desktop_hotkey"),
            Map.entry("ocr", "desktop_ocr_read"),
            Map.entry("match", "desktop_visual_click"),
            Map.entry("visual", "desktop_visual_action"),
            Map.entry("screenshot", "desktop_screenshot"));

    private static final List<String> VISUAL_ACTIONS = List.of(
            "click",
            "double_click",
            "right_click",
            "hover",
            "drag_and_drop",
            "type",
            "type_append",
            "type_secure",
            "wait_vanish",
            "find_all");

    @Parameters(index = "0", paramLabel = "ACTION", description = "start | windows | focus | inspect | click | type | hotkey | ocr | match | visual | screenshot")
    private String action = "";

    @Parameters(index = "1..*", paramLabel = "key=value", description = "Arguments as key=value pairs.")
    private List<String> keyValues = new ArrayList<>();

    @Mixin
    private ToolOptions options = new ToolOptions();

    @SuppressWarnings("NullAway.Init")
    @Spec
    private CommandSpec spec;

    private final McpConnector factory;

    /** Creates a {@code desktop} command backed by the default {@link ConnectionFactory}. */
    public DesktopCommand() {
        this(new ConnectionFactory());
    }

    /** Creates a {@code desktop} command using a supplied MCP connector. */
    public DesktopCommand(McpConnector factory) {
        this.factory = factory;
    }

    @Override
    public Integer call() {
        String normalized = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        if ("visual".equals(normalized)) {
            PrintWriter err = spec.commandLine().getErr();
            ObjectNode parsed;
            try {
                parsed = ArgumentParser.parse(options.argsJson, keyValues);
            } catch (McpException ex) {
                err.println(ex.getMessage() == null ? "Invalid arguments." : ex.getMessage());
                err.flush();
                return 2;
            }
            String visualAction = parsed.path("action").asText("").trim().toLowerCase(Locale.ROOT);
            if (!VISUAL_ACTIONS.contains(visualAction)) {
                err.println("Invalid or missing desktop visual action: '" + visualAction
                        + "'. Valid visual actions: " + String.join(", ", VISUAL_ACTIONS));
                err.flush();
                return 2;
            }
        }
        boolean stateless = "windows".equals(normalized) || "ocr".equals(normalized);
        return AliasSupport.invokeAction(ACTIONS, action, "desktop", factory, options, keyValues, !stateless, spec);
    }
}
