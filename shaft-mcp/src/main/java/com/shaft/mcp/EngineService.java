package com.shaft.mcp;

import com.shaft.driver.BrowserLiveAttachFacade;
import com.shaft.driver.SHAFT;
import com.shaft.properties.PropertyCatalog;
import com.shaft.tools.io.EngineReportingFacade;
import jakarta.annotation.PostConstruct;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

@Service
public class EngineService {
    private static final Logger logger = LoggerFactory.getLogger(EngineService.class);
    private final PlaywrightService playwrightService;
    private final @Nullable MobileService mobileService;
    private final McpEngineSessionState sessionState;

    /**
     * Creates the default engine service, wiring default {@link PlaywrightService} and
     * {@link MobileService} instances for direct Java callers and tests that construct this class
     * without Spring.
     */
    public EngineService() {
        this(new PlaywrightService(), new MobileService());
    }

    EngineService(PlaywrightService playwrightService) {
        this(playwrightService, new MobileService(), McpEngineSessionState.shared());
    }

    @Autowired
    EngineService(PlaywrightService playwrightService, MobileService mobileService) {
        this(playwrightService, mobileService, McpEngineSessionState.shared());
    }

    EngineService(
            PlaywrightService playwrightService,
            @Nullable MobileService mobileService,
            McpEngineSessionState sessionState) {
        this.playwrightService = playwrightService;
        this.mobileService = mobileService;
        this.sessionState = sessionState;
    }

    /**
     * Called by Spring after this bean is constructed.
     * Applies remote WebDriver configuration from the {@code REMOTE_DRIVER_ADDRESS}
     * environment variable so that ALL WebDriver instances — including those created
     * directly by tests without going through {@link #initializeDriver} — connect to
     * the remote Selenium Server rather than trying to launch a local browser.
     */
    @PostConstruct
    void configureRemoteExecution() {
        // Set default ReportPortal property to prevent NPE in shaft-engine
        if (System.getProperty("rp.enable") == null) {
            System.setProperty("rp.enable", "false");
        }
        McpEngineSessionState.configureRuntimePaths();

        // Configure remote WebDriver if REMOTE_DRIVER_ADDRESS environment variable is set.
        // SHAFT Engine uses a single "executionAddress" property:
        //   - "local"          → launch a browser on this machine
        //   - "<selenium URL>" → connect to an existing Selenium/Grid server
        // Setting REMOTE_DRIVER_ADDRESS to a Selenium Grid URL (e.g.
        // http://localhost:4444/wd/hub) makes SHAFT Engine connect remotely.
        // The env var is only applied when the system property is not already set,
        // so an explicit -DexecutionAddress=... JVM flag always takes precedence.
        String remoteDriverAddress = System.getenv("REMOTE_DRIVER_ADDRESS");
        if (remoteDriverAddress != null && !remoteDriverAddress.isEmpty()
                && System.getProperty("executionAddress") == null) {
            System.setProperty("executionAddress", remoteDriverAddress);
            logger.info("Remote WebDriver configured (address redacted for security)");
        }
    }

    /**
     * Initializes the WebDriver for the specified browser type, or another engine session when
     * {@code engine} selects one.
     *
     * @param targetBrowser The type of browser to initialize (e.g., CHROME, FIREFOX).
     * @param engine which engine to start; blank/omitted defaults to {@link ActiveEngine#WEB}.
     *               {@link ActiveEngine#PLAYWRIGHT} starts a SHAFT Playwright session instead of a
     *               WebDriver session. {@link ActiveEngine#MOBILE_NATIVE}/{@link ActiveEngine#MOBILE_WEB}
     *               start an Appium native or Chrome/Edge mobile-emulation session using
     *               {@code mobileOptions} (design doc amendment A9).
     * @param mobileOptions optional nested request carrying the union of the former
     *                      {@code mobile_initialize_native}/{@code mobile_initialize_web_emulation}
     *                      parameters; only read when {@code engine} is a mobile engine; unset fields
     *                      resolve from {@code SHAFT.Properties} exactly as those tools did
     */
    @SuppressWarnings("PMD.ExcessiveParameterList") // MCP @Tool parameters define the flat JSON tool schema.
    @Tool(name = "driver_initialize", description = "launches a web, Playwright, mobile, or desktop session with explicit headless/headed and multi-session support")
    public void initializeDriver(
            @ToolParam(required = false, description = "browser to launch on the WEB engine; blank/omitted "
                    + "defers to the configured targetBrowserName property (default chrome); PLAYWRIGHT/MOBILE "
                    + "engines resolve their own default independently")
            @Nullable BrowserType targetBrowser,
            @ToolParam(required = false) @Nullable ActiveEngine engine,
            @ToolParam(required = false) @Nullable McpMobileInitOptions mobileOptions,
            @ToolParam(required = false, description = "explicit headless mode; defaults to configured headlessExecution property") @Nullable Boolean headless,
            @ToolParam(required = false, description = "optional viewport dimensions such as 1440x900") @Nullable String viewport,
            @ToolParam(required = false, description = "optional CSS color scheme preference (light or dark)") @Nullable String colorScheme,
            @ToolParam(required = false, description = "optional locale tag such as en-US") @Nullable String locale,
            @ToolParam(required = false, description = "optional timezone ID such as UTC") @Nullable String timezoneId,
            @ToolParam(required = false, description = "enable W3C BiDi when supported (default true)") @Nullable Boolean bidi,
            @ToolParam(required = false, description = "record video frames for this session (default false)") @Nullable Boolean recordVideo,
            @ToolParam(required = false, description = "visible cursor, click ripples, and timing JSON for recorded demos") @Nullable Boolean demoOverlay,
            @ToolParam(required = false, description = "named session ID (defaults to 'default')") @Nullable String sessionId,
            @ToolParam(required = false, description = "optional live browser attach settings (CHROME_AUTO_CONNECT DevToolsActivePort WS, CDP_ENDPOINT, or PERSISTENT_PROFILE)") @Nullable McpLiveAttachOptions liveAttachOptions) {
        McpSessionRegistry.runInScope(sessionId, false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            boolean resolvedHeadless = headless != null ? headless : PropertyCatalog.webHeadlessExecution();
            configureSessionDefaults(session, targetBrowser, resolvedHeadless, viewport, colorScheme, locale,
                    timezoneId, bidi, recordVideo, demoOverlay);
            dispatchInitialize(session, targetBrowser, engine, mobileOptions, headless, resolvedHeadless, recordVideo,
                    demoOverlay, liveAttachOptions);
        });
    }

    /** Java-caller 12-argument convenience overload defaulting {@code liveAttachOptions} to {@code null}. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public void initializeDriver(
            @Nullable BrowserType targetBrowser,
            @Nullable ActiveEngine engine,
            @Nullable McpMobileInitOptions mobileOptions,
            @Nullable Boolean headless,
            @Nullable String viewport,
            @Nullable String colorScheme,
            @Nullable String locale,
            @Nullable String timezoneId,
            @Nullable Boolean bidi,
            @Nullable Boolean recordVideo,
            @Nullable Boolean demoOverlay,
            @Nullable String sessionId) {
        initializeDriver(targetBrowser, engine, mobileOptions, headless, viewport, colorScheme, locale, timezoneId,
                bidi, recordVideo, demoOverlay, sessionId, null);
    }

    /** Java-caller 11-argument convenience overload defaulting {@code demoOverlay} and {@code liveAttachOptions} to {@code null}. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public void initializeDriver(
            @Nullable BrowserType targetBrowser,
            @Nullable ActiveEngine engine,
            @Nullable McpMobileInitOptions mobileOptions,
            @Nullable Boolean headless,
            @Nullable String viewport,
            @Nullable String colorScheme,
            @Nullable String locale,
            @Nullable String timezoneId,
            @Nullable Boolean bidi,
            @Nullable Boolean recordVideo,
            @Nullable String sessionId) {
        initializeDriver(targetBrowser, engine, mobileOptions, headless, viewport, colorScheme, locale, timezoneId,
                bidi, recordVideo, null, sessionId, null);
    }

    private static void configureSessionDefaults(
            McpSessionContext session, @Nullable BrowserType targetBrowser, boolean resolvedHeadless,
            @Nullable String viewport, @Nullable String colorScheme, @Nullable String locale, @Nullable String timezoneId,
            @Nullable Boolean bidi, @Nullable Boolean recordVideo, @Nullable Boolean demoOverlay) {
        session.setExecutionMode(resolvedHeadless ? ExecutionMode.HEADLESS : ExecutionMode.HEADED);
        session.setBrowserType(targetBrowser);
        session.setViewport(viewport);
        session.setColorScheme(colorScheme);
        session.setLocale(locale);
        session.setTimezoneId(timezoneId);
        if (bidi != null) {
            session.setBidiEnabled(bidi);
        }
        if (recordVideo != null) {
            session.setRecordVideo(recordVideo);
        }
        if (demoOverlay != null) {
            session.setDemoOverlay(demoOverlay);
        }
    }

    private void dispatchInitialize(
            McpSessionContext session, @Nullable BrowserType targetBrowser, @Nullable ActiveEngine engine,
            @Nullable McpMobileInitOptions mobileOptions, @Nullable Boolean headless, boolean resolvedHeadless,
            @Nullable Boolean recordVideo, @Nullable Boolean demoOverlay,
            @Nullable McpLiveAttachOptions liveAttachOptions) {
        ActiveEngine resolvedEngine = engine == null ? ActiveEngine.WEB : engine;
        if (resolvedEngine == ActiveEngine.MOBILE_NATIVE || resolvedEngine == ActiveEngine.MOBILE_WEB) {
            launchMobileSession(resolvedEngine, mobileOptions, headless);
            return;
        }
        ResolvedLiveAttach liveAttach = resolveAndPersistLiveAttach(resolvedEngine, liveAttachOptions);
        if (liveAttach != null && liveAttach.mode().isLive()) {
            detachOrClosePriorDriver(session);
            McpSessionRegistry.persistDriverDescriptor(new McpSessionRegistry.ActiveDriverDescriptor(
                    session.sessionId, resolvedEngine.name(), McpSessionRegistry.ATTACH_MODE_LIVE,
                    null, null, liveAttach.cdpWsEndpoint(), null, null, System.currentTimeMillis()));
            session.setActiveDriverDescriptor(McpSessionRegistry.loadDriverDescriptor(session.sessionId));
            if (resolvedEngine != ActiveEngine.PLAYWRIGHT && resolvedEngine != ActiveEngine.WEB) {
                throw new IllegalArgumentException(
                        "LIVE_CHROME_AUTO_CONNECT and LIVE_CDP_ENDPOINT support WEB or PLAYWRIGHT engines, not "
                                + resolvedEngine + ".");
            }
            BrowserLiveAttachFacade.withLiveCdp(liveAttach.mode(), liveAttach.cdpWsEndpoint(), () ->
                    launchByEngine(session, resolvedEngine, targetBrowser, resolvedHeadless, recordVideo, demoOverlay));
            logger.info("Attached to live browser over CDP (engine: {}, mode: {}, sessionId: {})",
                    resolvedEngine.name(), liveAttach.mode().name(), session.sessionId);
            return;
        }
        runWithPersistentProfile(session, resolvedEngine, liveAttach, () -> launchByEngine(
                session, resolvedEngine, targetBrowser, resolvedHeadless, recordVideo, demoOverlay));
    }

    private void detachOrClosePriorDriver(McpSessionContext session) {
        if (session.activeEngine() == ActiveEngine.PLAYWRIGHT && session.playwrightDriver() != null) {
            playwrightService.quit();
        } else if (session.activeEngine() == ActiveEngine.DESKTOP) {
            session.stopXvfb();
        } else if (session.webDriver() != null) {
            sessionState.quitWebDriver();
        }
    }

    private void launchByEngine(
            McpSessionContext session,
            ActiveEngine resolvedEngine,
            @Nullable BrowserType targetBrowser,
            boolean resolvedHeadless,
            @Nullable Boolean recordVideo,
            @Nullable Boolean demoOverlay) {
        if (resolvedEngine == ActiveEngine.PLAYWRIGHT) {
            playwrightService.initialize(targetBrowser == null ? null : targetBrowser.name(), resolvedHeadless);
            if (Boolean.TRUE.equals(demoOverlay) || session.demoOverlay()) {
                playwrightService.enableDemoOverlay();
            }
            return;
        }
        if (resolvedEngine == ActiveEngine.DESKTOP) {
            McpEngineSessionState.ensureEngineInitialized();
            session.setActiveDesktopBackend(System.getProperty("os.name", "desktop"));
            McpEngineSessionState.setActiveEngine(ActiveEngine.DESKTOP);
            logger.info("Desktop session prepared (headless: {}, sessionId: {})", resolvedHeadless, session.sessionId);
            return;
        }
        launchWebSession(session, targetBrowser, resolvedHeadless, recordVideo);
    }

    private static void runWithPersistentProfile(
            McpSessionContext session,
            ActiveEngine resolvedEngine,
            @Nullable ResolvedLiveAttach liveAttach,
            Runnable launchAction) {
        Path profileDir = liveAttach == null ? null : liveAttach.persistentProfileDir();
        if (profileDir == null) {
            launchAction.run();
            return;
        }
        BrowserLiveAttachFacade.withPersistentUserDataDir(profileDir, launchAction);
        McpSessionRegistry.persistDriverDescriptor(new McpSessionRegistry.ActiveDriverDescriptor(
                session.sessionId, resolvedEngine.name(), BrowserLiveAttachFacade.AttachMode.PERSISTENT_PROFILE.name(),
                null, null, null, null, null, System.currentTimeMillis()));
    }

    private record ResolvedLiveAttach(
            BrowserLiveAttachFacade.AttachMode mode,
            @Nullable String cdpWsEndpoint,
            @Nullable Path persistentProfileDir,
            int attachConsentTimeoutMs) {
    }

    private static @Nullable ResolvedLiveAttach resolveAndPersistLiveAttach(
            ActiveEngine resolvedEngine, @Nullable McpLiveAttachOptions live) {
        if (live == null) {
            return null;
        }
        Integer attachConsentTimeoutMs = live.attachConsentTimeoutMs();
        int timeoutMs = attachConsentTimeoutMs == null
                ? BrowserLiveAttachFacade.DEFAULT_ATTACH_CONSENT_TIMEOUT_MS
                : BrowserLiveAttachFacade.validateAttachConsentTimeoutMs(attachConsentTimeoutMs);
        String rawMode = live.attachMode();
        if (rawMode == null || rawMode.isBlank()) {
            return null;
        }
        BrowserLiveAttachFacade.AttachMode mode = parseAttachMode(rawMode);
        if (mode == BrowserLiveAttachFacade.AttachMode.LAUNCH) {
            return null;
        }
        try {
            return switch (mode) {
                case LIVE_CHROME_AUTO_CONNECT -> persistAutoConnect(live, timeoutMs);
                case LIVE_CDP_ENDPOINT -> persistCdpEndpoint(live, timeoutMs);
                case PERSISTENT_PROFILE -> persistProfile(resolvedEngine, live, timeoutMs);
                case LAUNCH -> null;
            };
        } catch (IOException ioEx) {
            throw new IllegalStateException("Failed to resolve live browser attach settings: " + ioEx.getMessage(), ioEx);
        }
    }

    private static BrowserLiveAttachFacade.AttachMode parseAttachMode(String rawMode) {
        try {
            return BrowserLiveAttachFacade.AttachMode.valueOf(rawMode.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Unsupported attachMode: " + rawMode
                            + ". Use LAUNCH, LIVE_CHROME_AUTO_CONNECT, LIVE_CDP_ENDPOINT, or PERSISTENT_PROFILE.",
                    ex);
        }
    }

    private static ResolvedLiveAttach persistAutoConnect(McpLiveAttachOptions live, int timeoutMs)
            throws IOException {
        Optional<BrowserLiveAttachFacade.DevToolsActivePort> activePort =
                BrowserLiveAttachFacade.discoverDevToolsActivePort(live.userDataDir());
        if (activePort.isEmpty()) {
            throw new IllegalStateException(
                    "DevToolsActivePort file not found; enable remote debugging or supply liveAttachOptions.userDataDir.");
        }
        String wsUrl = activePort.get().webSocketUrl();
        return new ResolvedLiveAttach(BrowserLiveAttachFacade.AttachMode.LIVE_CHROME_AUTO_CONNECT, wsUrl, null, timeoutMs);
    }

    private static ResolvedLiveAttach persistCdpEndpoint(McpLiveAttachOptions live, int timeoutMs) {
        String cdpEndpoint = live.cdpEndpoint();
        if (cdpEndpoint == null || cdpEndpoint.isBlank()) {
            throw new IllegalArgumentException("cdpEndpoint is required for LIVE_CDP_ENDPOINT.");
        }
        URI endpoint = BrowserLiveAttachFacade.validateCdpEndpoint(
                cdpEndpoint, Boolean.TRUE.equals(live.allowNonLoopbackCdp()));
        String wsUrl = endpoint.toString();
        return new ResolvedLiveAttach(BrowserLiveAttachFacade.AttachMode.LIVE_CDP_ENDPOINT, wsUrl, null, timeoutMs);
    }

    private static ResolvedLiveAttach persistProfile(
            ActiveEngine resolvedEngine, McpLiveAttachOptions live, int timeoutMs)
            throws IOException {
        if (resolvedEngine != ActiveEngine.WEB) {
            throw new IllegalArgumentException(
                    "PERSISTENT_PROFILE is supported only for the WEB (Chromium) engine, not " + resolvedEngine + ".");
        }
        String profileName = live.profileName();
        if (profileName == null || profileName.isBlank()) {
            throw new IllegalArgumentException("profileName is required for PERSISTENT_PROFILE.");
        }
        Path profileDir = BrowserLiveAttachFacade.resolvePersistentProfileDir(profileName);
        return new ResolvedLiveAttach(BrowserLiveAttachFacade.AttachMode.PERSISTENT_PROFILE, null, profileDir, timeoutMs);
    }

    private void launchMobileSession(ActiveEngine resolvedEngine, @Nullable McpMobileInitOptions mobileOptions, @Nullable Boolean headless) {
        if (mobileService == null) {
            throw new IllegalStateException("driver_initialize cannot start a mobile session: no MobileService "
                    + "is wired (this indicates the shaft-mcp Spring context did not construct a MobileService bean).");
        }
        McpMobileInitOptions effective = mobileOptions == null ? McpMobileInitOptions.EMPTY : mobileOptions;
        if (headless != null && effective.headless() == null) {
            effective = new McpMobileInitOptions(
                    effective.targetUrl(), effective.browser(), effective.deviceName(),
                    effective.width(), effective.height(), effective.pixelRatio(),
                    effective.userAgent(), headless, effective.platformName(),
                    effective.appiumServerUrl(), effective.automationName(),
                    effective.platformVersion(), effective.udid(), effective.app(),
                    effective.appPackage(), effective.appActivity(), effective.bundleId(),
                    effective.attachMode(), effective.webDriverAgentUrl(), effective.usePreinstalledWDA(),
                    effective.systemPort(), effective.wdaLocalPort(), effective.chromedriverPort(),
                    effective.displayId());
        }
        if (resolvedEngine == ActiveEngine.MOBILE_NATIVE) {
            effective.initializeNative(mobileService);
        } else {
            effective.initializeWebEmulation(mobileService);
        }
    }

    private void launchWebSession(
            McpSessionContext session, @Nullable BrowserType targetBrowser, boolean resolvedHeadless, @Nullable Boolean recordVideo) {
        PropertyCatalog.setWebHeadlessExecution(resolvedHeadless);
        if (recordVideo != null) {
            PropertyCatalog.setDisableCache(false);
        }
        try {
            initializeConfiguredDriver(resolveBrowserName(targetBrowser), ActiveEngine.WEB);
            applyOptionalViewport(session);
        } catch (Exception e) {
            logger.error("Failed to initialize driver for browser: {}", targetBrowser, e);
            throw new IllegalStateException("Failed to initialize WebDriver: " + e.getMessage(), e);
        }
    }

    /**
     * Java-caller convenience overload matching the 3-argument signature.
     */
    public void initializeDriver(@Nullable BrowserType targetBrowser, @Nullable ActiveEngine engine, @Nullable McpMobileInitOptions mobileOptions) {
        initializeDriver(targetBrowser, engine, mobileOptions, null, null, null, null, null, null, null, null, null);
    }

    private static void applyOptionalViewport(McpSessionContext session) {
        String viewport = session.viewport();
        if (viewport == null || viewport.isBlank() || !viewport.contains("x")) {
            return;
        }
        String[] parts = viewport.toLowerCase(java.util.Locale.ROOT).split("x", 2);
        try {
            int width = Integer.parseInt(parts[0].trim());
            int height = Integer.parseInt(parts[1].trim());
            SHAFT.GUI.WebDriver active = session.webDriver();
            if (active != null && width > 0 && height > 0) {
                active.browser().setWindowSize(width, height);
            }
        } catch (RuntimeException ignored) {
            // Best-effort viewport sizing; keep initialization resilient.
        }
    }

    /**
     * Resolves the WEB-engine browser name to launch. An explicit {@code targetBrowser} always wins
     * and is written into {@code SHAFT.Properties.web.targetBrowserName} so downstream
     * engine bootstrap reads the same value; an omitted (null) {@code targetBrowser} defers entirely
     * to the already-configured {@code SHAFT.Properties.web.targetBrowserName} property (design doc Decision 3: optional
     * only because a deterministic default -- {@code @DefaultValue("chrome")} -- exists) instead of
     * overwriting it.
     *
     * @param targetBrowser the requested browser, or {@code null} to use the configured default
     * @return the browser name to launch
     */
    static String resolveBrowserName(@Nullable BrowserType targetBrowser) {
        if (targetBrowser == null) {
            return PropertyCatalog.webTargetBrowserName();
        }
        PropertyCatalog.setWebTargetBrowserName(targetBrowser.name());
        return targetBrowser.name();
    }

    /**
     * Java-caller convenience overload defaulting {@code engine} to {@link ActiveEngine#WEB}; not
     * an MCP tool.
     *
     * @param targetBrowser The type of browser to initialize (e.g., CHROME, FIREFOX).
     */
    public void initializeDriver(@Nullable BrowserType targetBrowser) {
        initializeDriver(targetBrowser, null, null);
    }

    void initializeConfiguredDriver(String sessionName) {
        initializeConfiguredDriver(sessionName, ActiveEngine.WEB);
    }

    void initializeConfiguredDriver(String sessionName, ActiveEngine engine) {
        sessionState.initializeConfiguredDriver(sessionName, engine);
    }

    /**
     * Quits whichever engine session is currently active (web, mobile, or Playwright), closing all
     * associated browser windows.
     */
    @Tool(name = "driver_quit", description = "closes whichever engine session (web, mobile, playwright, or desktop) is currently active")
    public void quitDriver() {
        McpSessionRegistry.runInScope(null, false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            if (session.isLiveAttach() || McpEngineSessionState.isLiveAttachedWebDriver(session.webDriver())) {
                // Detach in-memory handle without quitting the user's browser; preserve descriptor for rehydrate.
                session.setWebDriver(null);
                session.setPlaywrightDriver(null);
                session.setDetachedPlaywrightSession(null);
                McpEngineSessionState.setActiveEngine(ActiveEngine.NONE);
                logger.info("Detached live-attached session without quitting external browser (sessionId: {})",
                        session.sessionId);
                return;
            }
            if (session.activeEngine() == ActiveEngine.PLAYWRIGHT) {
                playwrightService.quit();
                return;
            }
            if (session.activeEngine() == ActiveEngine.DESKTOP) {
                session.stopXvfb();
                McpEngineSessionState.setActiveEngine(ActiveEngine.NONE);
                return;
            }
            sessionState.quitWebDriver();
        });
    }

    /** Switches the active web or Playwright session between HEADED and HEADLESS while preserving URL and storage state. */
    @Tool(name = "driver_switch_display_mode", description = "switches the active web or Playwright session between HEADED and HEADLESS while preserving URL and storage state")
    public java.util.Map<String, Object> switchDisplayMode(
            ExecutionMode executionMode,
            @ToolParam(required = false, description = "optional named session ID") @Nullable String sessionId) {
        if (executionMode == null) {
            throw new IllegalArgumentException("executionMode must be HEADED or HEADLESS.");
        }
        return McpSessionRegistry.runInScope(sessionId, false, () -> {
            McpSessionContext session = McpSessionRegistry.currentSession();
            boolean targetHeadless = executionMode == ExecutionMode.HEADLESS;
            ExecutionMode previousMode = session.executionMode();
            String preservedUrl;
            try {
                preservedUrl = restartForDisplayMode(session, targetHeadless);
            } catch (IOException ioEx) {
                throw new IllegalStateException("Failed to preserve storage state while switching display mode", ioEx);
            }
            session.setExecutionMode(executionMode);
            return java.util.Map.of(
                    "sessionId", session.sessionId,
                    "activeEngine", session.activeEngine().name(),
                    "previousMode", previousMode.name(),
                    "executionMode", session.executionMode().name(),
                    "preservedUrl", McpBrowserSecurityGuard.redactUrlIfEnabled(preservedUrl));
        });
    }

    private String restartForDisplayMode(McpSessionContext session, boolean targetHeadless) throws IOException {
        ActiveEngine currentEngine = session.activeEngine();
        SHAFT.GUI.Playwright pw = session.playwrightDriver();
        SHAFT.GUI.WebDriver wd = session.webDriver();
        if (currentEngine == ActiveEngine.PLAYWRIGHT && pw != null) {
            return restartPlaywrightDisplayMode(session, pw, targetHeadless);
        }
        if (currentEngine == ActiveEngine.WEB && wd != null) {
            return restartWebDisplayMode(session, wd, targetHeadless);
        }
        PropertyCatalog.setWebHeadlessExecution(targetHeadless);
        return "";
    }

    private String restartPlaywrightDisplayMode(
            McpSessionContext session, SHAFT.GUI.Playwright pw, boolean targetHeadless) throws IOException {
        String preservedUrl = pw.browser().getCurrentURL();
        Path tmp = Files.createTempFile("shaft-mcp-state-", ".json");
        tmp.toFile().deleteOnExit();
        pw.browser().storage().state().save(tmp.toString());
        BrowserType browserType = session.browserType();
        playwrightService.initialize(browserType == null ? null : browserType.name(), targetHeadless);
        SHAFT.GUI.Playwright restartedPw = session.playwrightDriver();
        if (restartedPw != null && Files.isRegularFile(tmp)) {
            restartedPw.browser().storage().state().load(tmp.toString());
            Files.deleteIfExists(tmp);
        }
        if (restartedPw != null && !preservedUrl.isBlank() && !"about:blank".equals(preservedUrl)) {
            restartedPw.browser().navigateToURL(preservedUrl);
        }
        return preservedUrl;
    }

    private String restartWebDisplayMode(
            McpSessionContext session, SHAFT.GUI.WebDriver wd, boolean targetHeadless) throws IOException {
        String preservedUrl = wd.browser().getCurrentURL();
        Path tmp = Files.createTempFile("shaft-mcp-web-state-", ".json");
        tmp.toFile().deleteOnExit();
        String storageStatePath = saveOptionalWebStorageState(wd, tmp);
        BrowserType browserType = session.browserType();
        quitDriver();
        PropertyCatalog.setWebHeadlessExecution(targetHeadless);
        initializeConfiguredDriver(resolveBrowserName(browserType), ActiveEngine.WEB);
        applyOptionalViewport(session);
        restoreOptionalWebStorageAndUrl(session.webDriver(), storageStatePath, preservedUrl);
        return preservedUrl;
    }

    private static String saveOptionalWebStorageState(SHAFT.GUI.WebDriver wd, Path tmp) {
        try {
            wd.browser().storage().state().save(tmp.toString());
            return tmp.toString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static void restoreOptionalWebStorageAndUrl(
            SHAFT.GUI.@Nullable WebDriver restartedWd, String storageStatePath, String preservedUrl) throws IOException {
        if (restartedWd == null) {
            return;
        }
        if (!storageStatePath.isBlank() && Files.isRegularFile(Path.of(storageStatePath))) {
            try {
                restartedWd.browser().storage().state().load(storageStatePath);
            } catch (RuntimeException ignored) {
                // Best-effort state restore.
            }
            Files.deleteIfExists(Path.of(storageStatePath));
        }
        if (!preservedUrl.isBlank() && !"about:blank".equals(preservedUrl)) {
            restartedWd.browser().navigateToURL(preservedUrl);
        }
    }

    /** Lists, creates, selects, closes, prunes, or rehydrates concurrent named MCP automation sessions. */
    @Tool(name = "driver_session_manage", description = "lists, creates, inspects, closes, prunes, or rehydrates concurrent named MCP automation sessions")
    public java.util.Map<String, Object> manageSessions(
            String action,
            @ToolParam(required = false, description = "target session ID") @Nullable String sessionId,
            @ToolParam(required = false, description = "idle TTL in seconds for newly created/updated session") @Nullable Integer idleTtlSeconds) {
        String normalizedAction = action == null ? "list" : action.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (normalizedAction) {
            case "list", "status" -> java.util.Map.of(
                    "activeSessionId", McpSessionRegistry.currentSessionId(),
                    "sessions", McpSessionRegistry.listSessions());
            case "create" -> summarizeManagedSession(McpSessionRegistry.session(sessionId), idleTtlSeconds, false);
            case "select", "use" -> summarizeManagedSession(McpSessionRegistry.selectSession(sessionId), idleTtlSeconds, true);
            case "close", "stop" -> closeManagedSession(sessionId);
            case "prune" -> java.util.Map.of(
                    "prunedCount", McpSessionRegistry.pruneExpired(),
                    "sessions", McpSessionRegistry.listSessions());
            case "rehydrate" -> rehydrateManagedSession(sessionId, idleTtlSeconds);
            default -> throw new IllegalArgumentException(
                    "Unsupported driver_session_manage action: " + action
                            + ". Use list, create, select, close, prune, or rehydrate.");
        };
    }

    private static java.util.Map<String, Object> closeManagedSession(@Nullable String sessionId) {
        String targetId = sessionId == null ? McpSessionRegistry.DEFAULT_SESSION_ID : sessionId;
        return java.util.Map.of(
                "sessionId", targetId,
                "closed", McpSessionRegistry.closeSession(sessionId));
    }

    private static java.util.Map<String, Object> rehydrateManagedSession(
            @Nullable String sessionId, @Nullable Integer idleTtlSeconds) {
        String targetId = (sessionId == null || sessionId.isBlank())
                ? McpSessionRegistry.DEFAULT_SESSION_ID
                : sessionId.trim();
        McpSessionContext rehydrated = McpSessionRegistry.rehydrateSession(targetId);
        if (rehydrated == null) {
            return java.util.Map.of("sessionId", targetId, "rehydrated", false);
        }
        java.util.Map<String, Object> summary = summarizeManagedSession(rehydrated, idleTtlSeconds, false);
        summary.put("rehydrated", true);
        McpSessionRegistry.ActiveDriverDescriptor descriptor = rehydrated.activeDriverDescriptor();
        if (descriptor != null) {
            summary.put("attachMode", descriptor.attachMode());
        }
        return summary;
    }

    private static java.util.Map<String, Object> summarizeManagedSession(
            McpSessionContext ctx, @Nullable Integer idleTtlSeconds, boolean selected) {
        if (idleTtlSeconds != null && idleTtlSeconds > 0) {
            ctx.setIdleTtl(java.time.Duration.ofSeconds(idleTtlSeconds));
        }
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        if (selected) {
            result.put("selected", true);
        }
        result.put("sessionId", ctx.sessionId);
        result.put("activeEngine", ctx.activeEngine().name());
        result.put("executionMode", ctx.executionMode().name());
        result.put("idleTtlSeconds", ctx.idleTtl().toSeconds());
        return result;
    }

    /** Searches registered SHAFT MCP tools by keyword or surface. */
    @Tool(name = "tools_search", description = "searches SHAFT MCP tools by keyword or surface (web, mobile, api, db, desktop, cli, triage, authoring)")
    public java.util.Map<String, Object> searchTools(
            @ToolParam(required = false, description = "search substring matched against tool name and description") String query,
            @ToolParam(required = false, description = "optional surface filter: web, mobile, api, db, desktop, cli, capture, doctor, healer, authoring") String surface,
            @ToolParam(required = false, description = "maximum results to return (default 20)") Integer limit) {
        return McpToolCatalogSearch.search(query, surface, limit == null ? 20 : limit);
    }

    /**
     * Generate a test report for the current session.
     * This method compiles and generates a detailed test report based on the actions performed during the session.
     * It utilizes SHAFT's reporting capabilities to create a comprehensive report that includes
     * information such as test steps, outcomes, screenshots, and logs.
     * The generated report is saved in a predefined location for easy access and review.
     * This method should be called at the end of the test session to ensure all actions are documented.
     */
    @Tool(name = "generate_test_report", description = "generates a test report for the current session")
    public void generateTestReport() {
        try {
            EngineReportingFacade.openAllureReportAfterExecution();
            logger.info("Test report generated successfully.");
        } catch (Exception e) {
            logger.error("Failed to generate test report.", e);
            throw e;
        }
    }

    /**
     * Get the source code of the current page.
     * This is a support method for the AI agent to better explore the page.
     * @return The HTML source code of the current page as a string.
     */
    public String getPageSource() {
        try {
            SHAFT.GUI.WebDriver driver = McpEngineSessionState.getDriver();
            String pageSource = driver.browser().getPageSource();
            logger.info("Retrieved page source for direct Java caller (content redacted from logs).");
            return pageSource;
        } catch (Exception e) {
            logger.error("Failed to retrieve page source.", e);
            throw e;
        }
    }
}
