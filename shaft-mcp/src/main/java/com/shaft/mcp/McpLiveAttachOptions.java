package com.shaft.mcp;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Optional nested live browser attachment settings accepted by {@code driver_initialize}.
 * All fields are optional; omit or pass {@link #EMPTY} to launch a standard owned browser session.
 *
 * @param attachMode             attachment mode: {@code LAUNCH}, {@code LIVE_CHROME_AUTO_CONNECT},
 *                               {@code LIVE_CDP_ENDPOINT}, or {@code PERSISTENT_PROFILE}
 * @param cdpEndpoint            explicit CDP endpoint URI when {@code attachMode} is {@code LIVE_CDP_ENDPOINT}
 * @param userDataDir            optional Chromium user data directory for {@code DevToolsActivePort} discovery
 * @param profileName            persistent profile name when {@code attachMode} is {@code PERSISTENT_PROFILE}
 * @param allowNonLoopbackCdp    explicit opt-in to allow non-loopback CDP hosts (default {@code false})
 * @param attachConsentTimeoutMs timeout in milliseconds waiting for interactive browser attach consent
 */
public record McpLiveAttachOptions(
        @ToolParam(required = false, description = "LAUNCH, LIVE_CHROME_AUTO_CONNECT, LIVE_CDP_ENDPOINT, or PERSISTENT_PROFILE")
        @Nullable String attachMode,
        @ToolParam(required = false, description = "explicit CDP endpoint URI for LIVE_CDP_ENDPOINT")
        @Nullable String cdpEndpoint,
        @ToolParam(required = false, description = "optional Chromium user data directory for DevToolsActivePort discovery")
        @Nullable String userDataDir,
        @ToolParam(required = false, description = "persistent profile name for PERSISTENT_PROFILE")
        @Nullable String profileName,
        @ToolParam(required = false, description = "allow non-loopback CDP endpoints (default false)")
        @Nullable Boolean allowNonLoopbackCdp,
        @ToolParam(required = false, description = "timeout in ms waiting for interactive attach consent")
        @Nullable Integer attachConsentTimeoutMs) {

    /** Every field unset; equivalent to omitting {@code liveAttachOptions} entirely. */
    public static final McpLiveAttachOptions EMPTY = new McpLiveAttachOptions(
            null, null, null, null, null, null);
}
