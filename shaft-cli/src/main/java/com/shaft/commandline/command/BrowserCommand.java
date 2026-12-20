package com.shaft.commandline.command;

import com.shaft.commandline.mcp.McpException;
import com.shaft.commandline.runtime.ArgumentParser;
import com.shaft.commandline.runtime.ConnectionFactory;
import com.shaft.commandline.runtime.McpConnector;
import com.shaft.commandline.runtime.ToolInvoker;
import com.shaft.commandline.runtime.ToolOptions;
import com.shaft.commandline.util.Json;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * Curated browser shortcuts. Pure alias over {@code call}; requires a live session.
 */
@Command(mixinStandardHelpOptions = true,
        name = "browser", description = "Browser shortcuts: init | quit | navigate | refresh | back | forward | resize | screenshot | dom | url | title | tabs | alert | console | network | route | unroute | storage-save | storage-load | emulate | cookies | a11y | aria | lighthouse | display-mode.")
public final class BrowserCommand implements Callable<Integer> {

    private static final Map<String, String> ACTIONS = Map.ofEntries(
            Map.entry("init", "driver_initialize"),
            Map.entry("quit", "driver_quit"),
            Map.entry("display-mode", "driver_switch_display_mode"),
            Map.entry("navigate", "browser_navigate"),
            Map.entry("refresh", "browser_refresh"),
            Map.entry("back", "browser_navigate_back"),
            Map.entry("forward", "browser_navigate_forward"),
            Map.entry("resize", "browser_set_window_size"),
            Map.entry("screenshot", "browser_take_screenshot"),
            Map.entry("dom", "browser_get_page_dom"),
            Map.entry("url", "browser_get_current_url"),
            Map.entry("title", "browser_get_title"),
            Map.entry("tabs", "browser_tabs"),
            Map.entry("alert", "browser_handle_alert"),
            Map.entry("console", "browser_console_logs"),
            Map.entry("network", "browser_network_requests"),
            Map.entry("route", "browser_route"),
            Map.entry("unroute", "browser_unroute"),
            Map.entry("storage-save", "browser_storage_state_save"),
            Map.entry("storage-load", "browser_storage_state_load"),
            Map.entry("emulate", "browser_emulate"),
            Map.entry("cookies", "browser_cookies"),
            Map.entry("a11y", "browser_accessibility_audit"),
            Map.entry("aria", "browser_aria_snapshot"),
            Map.entry("lighthouse", "browser_lighthouse_audit"));

    @Parameters(index = "0", paramLabel = "ACTION", description = "Browser action verb")
    private String action;

    @Parameters(index = "1..*", paramLabel = "key=value", description = "Arguments as key=value pairs.")
    private List<String> keyValues = new ArrayList<>();

    @Option(names = "--attach-auto", description = "Attach to an existing Chrome/Chromium browser via DevToolsActivePort (init only).")
    private boolean attachAuto;

    @Option(names = "--cdp-url", paramLabel = "URL", description = "Attach to an existing browser at an explicit CDP endpoint URL (init only).")
    private @Nullable String cdpUrl;

    @Option(names = "--profile", paramLabel = "NAME", description = "Launch with an isolated persistent profile name (init only).")
    private @Nullable String profile;

    @Option(names = "--user-data-dir", paramLabel = "DIR", description = "Browser user data directory for attach-auto or persistent profile (init only).")
    private @Nullable String userDataDir;

    @Option(names = "--allow-non-loopback-cdp", description = "Allow non-loopback hosts for --cdp-url (init only).")
    private boolean allowNonLoopbackCdp;

    @Option(names = "--attach-consent-timeout-ms", paramLabel = "MS", description = "Consent timeout in milliseconds for live browser attach (init only).")
    private @Nullable Integer attachConsentTimeoutMs;

    @Mixin
    private ToolOptions options;

    @Spec
    private CommandSpec spec;

    private final McpConnector factory;

    /** Uses the real connection factory. */
    public BrowserCommand() {
        this(new ConnectionFactory());
    }

    /** @param factory the connection factory */
    public BrowserCommand(McpConnector factory) {
        this.factory = factory;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        PrintWriter err = spec.commandLine().getErr();
        String tool = AliasSupport.resolve(ACTIONS, action, "browser", err);
        if (tool == null) {
            return 2;
        }
        ToolOptions effectiveOptions = options;
        if (hasLiveAttachFlag()) {
            if (!"driver_initialize".equals(tool)) {
                return usageError(err, "Live attach flags are only supported with 'browser init'.");
            }
            String validationError = validateLiveAttachFlags();
            if (validationError != null) {
                return usageError(err, validationError);
            }
            try {
                effectiveOptions = mergeLiveAttachOptions(options);
            } catch (McpException ex) {
                return usageError(err, ex.getMessage() == null ? "Invalid --args JSON." : ex.getMessage());
            }
        }
        return ToolInvoker.invoke(factory, tool, effectiveOptions, keyValues, true, out, err);
    }

    private boolean hasLiveAttachFlag() {
        return attachAuto
                || cdpUrl != null
                || profile != null
                || userDataDir != null
                || allowNonLoopbackCdp
                || attachConsentTimeoutMs != null;
    }

    private @Nullable String validateLiveAttachFlags() {
        if (attachModeCount() > 1) {
            return "Options --attach-auto, --cdp-url, and --profile are mutually exclusive; specify at most one.";
        }
        String blankError = validateNonBlankAttachOptions();
        if (blankError != null) {
            return blankError;
        }
        return validateAttachTimeout();
    }

    private int attachModeCount() {
        return flagValue(attachAuto) + flagValue(cdpUrl != null) + flagValue(profile != null);
    }

    private static int flagValue(boolean present) {
        return present ? 1 : 0;
    }

    private @Nullable String validateNonBlankAttachOptions() {
        if (isPresentAndBlank(cdpUrl)) {
            return "--cdp-url must not be blank.";
        }
        if (isPresentAndBlank(profile)) {
            return "--profile must not be blank.";
        }
        return isPresentAndBlank(userDataDir) ? "--user-data-dir must not be blank." : null;
    }

    private static boolean isPresentAndBlank(@Nullable String value) {
        return value != null && value.isBlank();
    }

    private @Nullable String validateAttachTimeout() {
        return (attachConsentTimeoutMs != null && attachConsentTimeoutMs <= 0)
                ? "--attach-consent-timeout-ms must be positive."
                : null;
    }

    private ToolOptions mergeLiveAttachOptions(ToolOptions source) {
        ObjectNode argsNode = ArgumentParser.parse(source.argsJson, List.of());
        JsonNode existing = argsNode.get("liveAttachOptions");
        ObjectNode liveAttach;
        if (existing == null || existing.isNull()) {
            liveAttach = Json.newObject();
        } else if (existing instanceof ObjectNode obj) {
            liveAttach = obj;
        } else {
            throw new McpException("--args liveAttachOptions must be a JSON object.");
        }
        if (attachAuto) {
            liveAttach.put("attachMode", "LIVE_CHROME_AUTO_CONNECT");
        } else if (cdpUrl != null) {
            liveAttach.put("attachMode", "LIVE_CDP_ENDPOINT");
            liveAttach.put("cdpEndpoint", cdpUrl.trim());
        } else if (profile != null) {
            liveAttach.put("attachMode", "PERSISTENT_PROFILE");
            liveAttach.put("profileName", profile.trim());
        }
        if (userDataDir != null) {
            liveAttach.put("userDataDir", userDataDir.trim());
        }
        if (allowNonLoopbackCdp) {
            liveAttach.put("allowNonLoopbackCdp", true);
        }
        if (attachConsentTimeoutMs != null) {
            liveAttach.put("attachConsentTimeoutMs", attachConsentTimeoutMs);
        }
        argsNode.set("liveAttachOptions", liveAttach);
        return copyOptionsWithArgs(source, Json.MAPPER.writeValueAsString(argsNode));
    }

    private static ToolOptions copyOptionsWithArgs(ToolOptions source, String argsJson) {
        ToolOptions copy = new ToolOptions();
        copy.json = source.json;
        copy.argsJson = argsJson;
        copy.stdioOk = source.stdioOk;
        copy.stateless = source.stateless;
        copy.compact = source.compact;
        copy.refsOnly = source.refsOnly;
        copy.sessionName = source.sessionName;
        copy.autoSession = source.autoSession;
        copy.headless = source.headless;
        copy.headed = source.headed;
        return copy;
    }

    private static int usageError(PrintWriter err, String message) {
        err.println(message);
        err.flush();
        return 2;
    }
}
