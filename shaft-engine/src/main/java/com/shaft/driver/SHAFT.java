package com.shaft.driver;

import com.fasterxml.jackson.core.type.TypeReference;
import com.shaft.api.RequestBuilder;
import com.shaft.api.RestActions;
import com.shaft.cli.FileActions;
import com.shaft.cli.SshConnectionOptions;
import com.shaft.cli.TerminalActions;
import com.shaft.db.DatabaseActions;
import com.shaft.driver.internal.DriverFactory.DriverFactoryHelper;
import com.shaft.driver.internal.WizardHelpers;
import com.shaft.gui.browser.BrowserActions;
import com.shaft.gui.capabilities.AutomationCapabilities;
import com.shaft.gui.capabilities.internal.AutomationCapabilityResolver;
import com.shaft.gui.driver.BrowserActionsContract;
import com.shaft.gui.driver.ShaftLocator;
import com.shaft.gui.element.AlertActions;
import com.shaft.gui.element.AsyncElementActions;
import com.shaft.gui.element.TouchActions;
import com.shaft.gui.element.internal.Actions;
import com.shaft.gui.internal.natural.NaturalActionExecutor;
import com.shaft.gui.internal.natural.PlaywrightNaturalActionExecutor;
import com.shaft.gui.mobile.MobileActions;
import com.shaft.tools.io.*;
import com.shaft.tools.io.internal.HttpContractRecorder;
import com.shaft.tools.io.internal.ReportManagerHelper;
import com.shaft.validation.internal.RestValidationsBuilder;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import org.openqa.selenium.MutableCapabilities;

import java.io.InputStream;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * The main entry point for the SHAFT test automation framework.
 *
 * <p>SHAFT provides a unified, fluent API for automating Web, Mobile, API, CLI,
 * and Database interactions through nested static classes: {@link GUI}, {@link API},
 * {@link Auth}, {@link Contracts}, {@link CLI}, {@link DB}, {@link Validations},
 * {@link TestData}, {@link Properties}, {@link Infrastructure}, and {@link Report}.</p>
 *
 * @see <a href="https://docs.automatest.org/">SHAFT User Guide</a>
 * @see GUI.WebDriver
 * @see API
 */
@SuppressWarnings("unused")
public class SHAFT {

    /**
     * Contains GUI-related subsystems for web and mobile test automation.
     *
     * @see WebDriver
     * @see Playwright
     * @see SikuliX
     * @see Locator
     */
    public static class GUI {

        /**
         * Shared GUI session contract implemented by Selenium/Appium WebDriver and
         * Playwright sessions.
         */
        public interface Driver extends com.shaft.gui.driver.DriverContract {
            @Override
            Driver act(String intent, Object... args);
        }

        /**
         * Manages a Selenium/Appium WebDriver session and exposes fluent actions
         * for browser navigation, element interaction, touch gestures, alert
         * handling, and assertions.
         *
         * @see <a href="https://docs.automatest.org/">SHAFT User Guide</a>
         */
        public static class WebDriver implements Driver {
            DriverFactoryHelper helper;
            DriverFactory factory = new DriverFactory();

            /** Creates a new WebDriver session using the configured browser type. */
            public WebDriver() {
                helper = com.shaft.driver.internal.BrowserSessionReuse.reusable();
                if (helper == null) {
                    helper = factory.getHelper();
                    com.shaft.driver.internal.BrowserSessionReuse.register(helper);
                } else {
                    factory.setHelper(helper);
                }
            }

            /**
             * Creates a new WebDriver session with the specified driver type.
             *
             * @param driverType the type of driver to create
             */
            public WebDriver(DriverFactory.DriverType driverType) {
                helper = factory.getHelper(driverType);
            }

            /**
             * Creates a new WebDriver session with the specified driver type and capabilities.
             *
             * @param driverType          the type of driver to create
             * @param mutableCapabilities custom capabilities to merge into the session
             */
            public WebDriver(DriverFactory.DriverType driverType, MutableCapabilities mutableCapabilities) {
                helper = factory.getHelper(driverType, mutableCapabilities);
            }

            /**
             * Wraps an existing Selenium WebDriver instance for use with SHAFT's fluent API.
             *
             * @param driver an already-initialized Selenium WebDriver instance
             */
            public WebDriver(org.openqa.selenium.WebDriver driver) {
                helper = factory.getHelper(driver);
            }

            @Override
            public AutomationCapabilities capabilities() {
                return AutomationCapabilityResolver.forWebDriver(helper == null ? null : helper.getDriver());
            }

            /** Terminates the current WebDriver session and releases its resources. */
            @Override
            public void quit() {
                if (helper != null && !com.shaft.driver.internal.BrowserSessionReuse.resetInsteadOfQuit(helper))
                    helper.closeDriver();
                if (factory != null)
                    factory.setHelper(null);
                helper = null;
                factory = null;
            }

            /** Returns element actions scoped to this driver session. */
            @Override
            public Actions element() {
                return new Actions(helper);
            }

            /** Returns touch gesture actions scoped to this driver session. */
            @Override
            public TouchActions touch() {
                return new TouchActions(helper);
            }

            /** Returns categorized native-mobile actions scoped to this driver session. */
            @Override
            public MobileActions mobile() {
                return new MobileActions(this);
            }

            /** Returns browser actions scoped to this driver session. */
            @Override
            public BrowserActions browser() {
                return new BrowserActions(helper);
            }

            /**
             * Performs an enabled natural-language browser, element, or touch action.
             *
             * @param intent the natural-language action intent
             * @param args   optional action arguments referenced by the intent
             * @return this driver instance for fluent chaining
             */
            @Override
            public WebDriver act(String intent, Object... args) {
                NaturalActionExecutor.perform(helper, intent, args);
                return this;
            }

            /** Returns alert actions scoped to this driver session. */
            @Override
            public AlertActions alert() {
                return new AlertActions(helper);
            }

            /** Starts building a hard assertion for this driver session. */
            @Override
            public WizardHelpers.WebDriverAssertions assertThat() {
                return new WizardHelpers.WebDriverAssertions(helper);
            }

            /** Starts building a soft verification for this driver session. */
            @Override
            public WizardHelpers.WebDriverVerifications verifyThat() {
                return new WizardHelpers.WebDriverVerifications(helper);
            }

            /**
             * Returns the underlying Selenium WebDriver instance, applying event-firing
             * decoration for local non-remote drivers when true-native mode is disabled.
             */
            @Override
            public org.openqa.selenium.WebDriver getDriver() {
                return ShaftWebDriverSupport.decorateDriver(
                        helper.getDriver(), SHAFT.Properties.flags.enableTrueNativeMode());
            }

            /** Returns an async-actions entry point scoped to this driver session. */
            public Async async() {
                return new Async();
            }

            /** Provides asynchronous element actions that run without blocking the calling thread. */
            public class Async {
                /** Returns an asynchronous element actions object. */
                public AsyncElementActions element() {
                    return new AsyncElementActions(helper);
                }
            }
        }

        /**
         * Manages a Microsoft Playwright browser session and exposes SHAFT GUI
         * browser actions, element actions, alert helpers, and assertions.
         */
        public static class Playwright implements Driver {
            private com.shaft.gui.playwright.internal.PlaywrightSession session;

            /** Starts a Playwright session using the configured browser. */
            public Playwright() {
                session = ShaftPlaywrightSupport.create();
            }

            /** Wraps an existing Playwright page in a SHAFT Playwright session. */
            public Playwright(com.microsoft.playwright.Page page) {
                session = ShaftPlaywrightSupport.attach(page);
            }

            /** Wraps an existing Playwright instance, browser, context, and page. */
            public Playwright(com.microsoft.playwright.Playwright playwright,
                              com.microsoft.playwright.Browser browser,
                              com.microsoft.playwright.BrowserContext browserContext,
                              com.microsoft.playwright.Page page) {
                session = ShaftPlaywrightSupport.attach(playwright, browser, browserContext, page);
            }

            @Override
            public AutomationCapabilities capabilities() {
                return AutomationCapabilityResolver.forPlaywright(session);
            }

            @Override
            public void quit() {
                ShaftPlaywrightSupport.quit(session);
                session = null;
            }

            @Override
            public com.shaft.gui.playwright.element.ElementActions element() {
                return new com.shaft.gui.playwright.element.ElementActions(session);
            }

            @Override
            public TouchActions touch() {
                throw new UnsupportedOperationException("TouchActions are Appium/WebDriver-specific and are not available through the Playwright backend.");
            }

            @Override
            public com.shaft.gui.playwright.browser.BrowserActions browser() {
                return new com.shaft.gui.playwright.browser.BrowserActions(session);
            }

            @Override
            public Playwright act(String intent, Object... args) {
                PlaywrightNaturalActionExecutor.perform(session, intent, args);
                return this;
            }

            @Override
            public com.shaft.gui.playwright.element.AlertActions alert() {
                return new com.shaft.gui.playwright.element.AlertActions(session);
            }

            @Override
            public com.shaft.gui.playwright.validation.PlaywrightDriverAssertions assertThat() {
                return new com.shaft.gui.playwright.validation.PlaywrightDriverAssertions(session);
            }

            @Override
            public com.shaft.gui.playwright.validation.PlaywrightDriverVerifications verifyThat() {
                return new com.shaft.gui.playwright.validation.PlaywrightDriverVerifications(session);
            }

            @Override
            public com.microsoft.playwright.Page getDriver() {
                return session.page();
            }

            @Override
            public com.microsoft.playwright.Page getNativeDriver() {
                return session.page();
            }

            @Override
            public com.microsoft.playwright.BrowserContext getNativeContext() {
                return session.browserContext();
            }

            /** Returns the underlying Playwright instance. */
            public com.microsoft.playwright.Playwright getPlaywright() {
                return session.playwright();
            }
        }

        /**
         * Entry point for optional SikuliX image-based desktop automation.
         *
         * <p>Requires {@code io.github.shafthq:shaft-sikulix}; without it SHAFT throws
         * a dependency-specific {@link IllegalStateException}.</p>
         */
        public static class SikuliX {
            private static final String DRIVER_CLASS = "com.shaft.sikulix.SikuliDriver";
            private static final String ACTIONS_CLASS = "com.shaft.gui.element.SikuliActions";
            private final Object driver;
            private final SikuliActions screenActions;

            /**
             * Creates SikuliX actions for the current desktop screen.
             *
             * @throws IllegalStateException when {@code shaft-sikulix} is missing
             */
            public SikuliX() {
                driver = null;
                screenActions = new SikuliActions(newInstance(ACTIONS_CLASS));
            }

            /**
             * Attaches to an opened desktop application window by name or partial name.
             *
             * @param applicationName name or partial name of the target application window
             * @throws IllegalStateException when {@code shaft-sikulix} is missing
             */
            public SikuliX(String applicationName) {
                driver = newInstance(DRIVER_CLASS, new Class<?>[]{String.class}, applicationName);
                screenActions = null;
            }

            /** Creates a SikuliX driver attached to an opened desktop application window. */
            public static SikuliX getInstance(String applicationName) {
                return new SikuliX(applicationName);
            }

            /** Closes the attached desktop application window. */
            public void quit() {
                if (driver != null) {
                    invoke(driver, "quit");
                }
            }

            /** Returns a SikuliX action facade. */
            public SikuliActions element() {
                return driver == null ? screenActions : new SikuliActions(invoke(driver, "element"));
            }

            /** Returns the native SikuliX app handle, or {@code null} for screen-only actions. */
            public Object getDriver() {
                return driver == null ? null : invoke(driver, "getDriver");
            }

            /** Reflection-backed wrapper for optional SikuliX element actions. */
            public static class SikuliActions {
                private final Object delegate;

                private SikuliActions(Object delegate) {
                    this.delegate = delegate;
                }

                /** Clicks the target image path. */
                public SikuliActions click(String pathToTargetElementImage) {
                    invoke(delegate, "click", new Class<?>[]{String.class}, pathToTargetElementImage);
                    return this;
                }

                /** Clicks the target image bytes. */
                public SikuliActions click(byte[] targetElement) {
                    invoke(delegate, "click", new Class<?>[]{byte[].class}, targetElement);
                    return this;
                }

                /** Clicks the on-screen text matched by OCR. */
                public SikuliActions click(com.shaft.gui.ocr.OcrTarget target) {
                    invoke(delegate, "click", new Class<?>[]{com.shaft.gui.ocr.OcrTarget.class}, target);
                    return this;
                }

                /** Types text into the target image region. */
                public SikuliActions type(String pathToTargetElementImage, String text) {
                    invoke(delegate, "type", new Class<?>[]{String.class, String.class}, pathToTargetElementImage, text);
                    return this;
                }

                /** Types text into the target image bytes region. */
                public SikuliActions type(byte[] targetElement, String text) {
                    invoke(delegate, "type", new Class<?>[]{byte[].class, String.class}, targetElement, text);
                    return this;
                }

                /** Appends text into the target image region. */
                public SikuliActions typeAppend(String pathToTargetElementImage, String text) {
                    invoke(delegate, "typeAppend", new Class<?>[]{String.class, String.class}, pathToTargetElementImage, text);
                    return this;
                }

                /** Appends text into the target image bytes region. */
                public SikuliActions typeAppend(byte[] targetElement, String text) {
                    invoke(delegate, "typeAppend", new Class<?>[]{byte[].class, String.class}, targetElement, text);
                    return this;
                }

                /** Types sensitive text into the target image region. */
                public SikuliActions typeSecure(String pathToTargetElementImage, String text) {
                    invoke(delegate, "typeSecure", new Class<?>[]{String.class, String.class}, pathToTargetElementImage, text);
                    return this;
                }

                /** Types sensitive text into the target image bytes region. */
                public SikuliActions typeSecure(byte[] targetElement, String text) {
                    invoke(delegate, "typeSecure", new Class<?>[]{byte[].class, String.class}, targetElement, text);
                    return this;
                }

                /** Reads text from the target image region. */
                public String getText(String pathToTargetElementImage) {
                    return String.valueOf(invoke(delegate, "getText", new Class<?>[]{String.class}, pathToTargetElementImage));
                }

                /** Reads text from the target image bytes region. */
                public String getText(byte[] targetElement) {
                    return String.valueOf(invoke(delegate, "getText", new Class<?>[]{byte[].class}, targetElement));
                }

                /** Moves the mouse over the target image path. */
                public SikuliActions hover(String pathToTargetElementImage) {
                    invoke(delegate, "hover", new Class<?>[]{String.class}, pathToTargetElementImage);
                    return this;
                }

                /** Moves the mouse over the target image bytes. */
                public SikuliActions hover(byte[] targetElement) {
                    invoke(delegate, "hover", new Class<?>[]{byte[].class}, targetElement);
                    return this;
                }

                /** Hovers over the on-screen text matched by OCR. */
                public SikuliActions hover(com.shaft.gui.ocr.OcrTarget target) {
                    invoke(delegate, "hover", new Class<?>[]{com.shaft.gui.ocr.OcrTarget.class}, target);
                    return this;
                }

                /** Double-clicks the target image path. */
                public SikuliActions doubleClick(String pathToTargetElementImage) {
                    invoke(delegate, "doubleClick", new Class<?>[]{String.class}, pathToTargetElementImage);
                    return this;
                }

                /** Double-clicks the target image bytes. */
                public SikuliActions doubleClick(byte[] targetElement) {
                    invoke(delegate, "doubleClick", new Class<?>[]{byte[].class}, targetElement);
                    return this;
                }

                /** Double-clicks the on-screen text matched by OCR. */
                public SikuliActions doubleClick(com.shaft.gui.ocr.OcrTarget target) {
                    invoke(delegate, "doubleClick", new Class<?>[]{com.shaft.gui.ocr.OcrTarget.class}, target);
                    return this;
                }

                /** Right-clicks the target image path. */
                public SikuliActions rightClick(String pathToTargetElementImage) {
                    invoke(delegate, "rightClick", new Class<?>[]{String.class}, pathToTargetElementImage);
                    return this;
                }

                /** Right-clicks the target image bytes. */
                public SikuliActions rightClick(byte[] targetElement) {
                    invoke(delegate, "rightClick", new Class<?>[]{byte[].class}, targetElement);
                    return this;
                }

                /** Drags one target image path to another target image path. */
                public SikuliActions dragAndDrop(String pathToDraggableElementImage, String pathToTargetElementImage) {
                    invoke(delegate, "dragAndDrop", new Class<?>[]{String.class, String.class}, pathToDraggableElementImage, pathToTargetElementImage);
                    return this;
                }

                /** Drags one target image bytes to another target image bytes. */
                public SikuliActions dragAndDrop(byte[] draggableElement, byte[] targetElement) {
                    invoke(delegate, "dragAndDrop", new Class<?>[]{byte[].class, byte[].class}, draggableElement, targetElement);
                    return this;
                }
            }

            private static Object newInstance(String className, Object... args) {
                return SikuliReflectionSupport.newInstance(className, args);
            }

            private static Object newInstance(String className, Class<?>[] parameterTypes, Object... args) {
                return SikuliReflectionSupport.newInstance(className, parameterTypes, args);
            }

            private static Object invoke(Object target, String methodName) {
                return SikuliReflectionSupport.invoke(target, methodName);
            }

            private static Object invoke(Object target, String methodName, Class<?>[] parameterTypes, Object... args) {
                return SikuliReflectionSupport.invoke(target, methodName, parameterTypes, args);
            }
        }

        /**
         * Entry point for building element locators using SHAFT's fluent
         * {@link com.shaft.gui.internal.locator.Locator Locator} API.
         */
        public static class Locator extends com.shaft.gui.internal.locator.Locator {
            /** Portable ROLE locator (native {@link ShaftLocator}) for #5821/#5835. */
            public static ShaftLocator role(String role, String accessibleName) {
                return ShaftLocator.role(role, accessibleName);
            }

            /** Portable accessible-name locator (native {@link ShaftLocator}) for #5821/#5835. */
            public static ShaftLocator accessibleName(String accessibleName) {
                return ShaftLocator.accessibleName(accessibleName);
            }
        }
    }

    /**
     * Manages a REST API session and exposes a fluent interface for building
     * and executing HTTP, GraphQL, and gRPC requests.
     *
     * @see RequestBuilder
     * @see <a href="https://docs.automatest.org/">SHAFT User Guide &ndash; API Testing</a>
     */
    @SuppressWarnings("deprecation")
    public static class API {
        private final RestActions session;

        /** Creates a new API session pointing at the given base service URI. */
        public API(String serviceURI) {
            session = new RestActions(serviceURI, this);
        }

        /** Creates a new API session seeded with cookies from a browser storage-state JSON file. */
        public API(String serviceURI, String storageStatePath) {
            session = new RestActions(serviceURI, this);
            session.importCookiesFromStorageState(storageStatePath);
        }

        /** Wraps an existing {@link RestActions} session for continued use. */
        public API(RestActions existingSession) {
            session = existingSession;
        }

        /** Factory method equivalent to {@code new API(serviceURI)}. */
        public static API getInstance(String serviceURI) {
            return new API(serviceURI);
        }

        /** Starts a stub-free gRPC client for unary calls with JSON requests and responses. */
        public static com.shaft.api.GrpcActions grpc(String target) {
            return new com.shaft.api.GrpcActions(target);
        }

        /** Starts a stub-free gRPC client on a caller-managed channel (TLS, in-process). */
        public static com.shaft.api.GrpcActions grpc(io.grpc.Channel channel) {
            return new com.shaft.api.GrpcActions(channel);
        }

        /** Builds a GET request for the specified service endpoint. */
        public RequestBuilder get(String serviceName) {
            return session.buildNewRequest(serviceName, RestActions.RequestType.GET);
        }

        /** Builds a POST request for the specified service endpoint. */
        public RequestBuilder post(String serviceName) {
            return session.buildNewRequest(serviceName, RestActions.RequestType.POST);
        }

        /** Builds a fluent GraphQL request targeting {@code endpoint}. */
        public com.shaft.api.GraphQlRequestBuilder graphql(String endpoint) {
            return new com.shaft.api.GraphQlRequestBuilder(this, endpoint);
        }

        /** Builds a PATCH request for the specified service endpoint. */
        public RequestBuilder patch(String serviceName) {
            return session.buildNewRequest(serviceName, RestActions.RequestType.PATCH);
        }

        /** Builds a DELETE request for the specified service endpoint. */
        public RequestBuilder delete(String serviceName) {
            return session.buildNewRequest(serviceName, RestActions.RequestType.DELETE);
        }

        /** Builds a PUT request for the specified service endpoint. */
        public RequestBuilder put(String serviceName) {
            return session.buildNewRequest(serviceName, RestActions.RequestType.PUT);
        }

        /** Builds a HEAD request for the specified service endpoint. */
        public RequestBuilder head(String serviceName) {
            return session.buildNewRequest(serviceName, RestActions.RequestType.HEAD);
        }

        /** Builds an OPTIONS request for the specified service endpoint. */
        public RequestBuilder options(String serviceName) {
            return session.buildNewRequest(serviceName, RestActions.RequestType.OPTIONS);
        }

        /** Builds a GraphQL POST request containing only the supplied query. */
        public RequestBuilder sendGraphQlRequest(String serviceName, String query) {
            return sendGraphQlRequest(serviceName, query, null, null);
        }

        /** Builds a GraphQL POST request with query and variables. */
        public RequestBuilder sendGraphQlRequest(String serviceName, String query, Object variables) {
            return sendGraphQlRequest(serviceName, query, variables, null);
        }

        /** Builds a GraphQL POST request with query, variables, and fragment. */
        public RequestBuilder sendGraphQlRequest(String serviceName, String query, Object variables, String fragment) {
            return post(serviceName)
                    .setContentType(ContentType.JSON)
                    .setRequestBody(ShaftGraphQlSupport.buildRequestBody(query, variables, fragment));
        }

        /** Adds a persistent header sent with every subsequent request in this session. */
        public void addHeader(String key, String value) {
            session.addHeaderVariable(key, value);
        }

        /** Adds a persistent cookie sent with every subsequent request in this session. */
        public void addCookie(String key, String value) {
            session.addCookieVariable(key, value);
        }

        /** Imports all browser cookies into this API session. */
        public API importCookiesFrom(BrowserActionsContract browserActions) {
            return importCookiesFrom(browserActions, null, null);
        }

        /** Imports browser cookies matching optional exact domain and path filters. */
        public API importCookiesFrom(BrowserActionsContract browserActions, String domainFilter, String pathFilter) {
            Objects.requireNonNull(browserActions, "browserActions");
            session.importCookiesFrom(browserActions.getAllCookies(), domainFilter, pathFilter);
            return this;
        }

        /** Exports all cookies from this API session into the given browser session. */
        public API exportCookiesTo(BrowserActionsContract browserActions) {
            return exportCookiesTo(browserActions, null, null);
        }

        /** Exports API session cookies matching optional exact domain and path filters. */
        public API exportCookiesTo(BrowserActionsContract browserActions, String domainFilter, String pathFilter) {
            Objects.requireNonNull(browserActions, "browserActions");
            session.getCookies().values().stream()
                    .filter(cookie -> ShaftCookieExportSupport.matchesCookieFilter(cookie, domainFilter, pathFilter))
                    .forEach(cookie -> browserActions.addCookie(cookie.getName(), cookie.hasValue() ? cookie.getValue() : ""));
            return this;
        }

        /** Returns an immutable snapshot of cookies attached to this API session. */
        public Map<String, io.restassured.http.Cookie> getCookies() {
            return session.getCookies();
        }

        /** Returns an immutable snapshot of headers attached to this API session. */
        public Map<String, String> getHeaders() {
            return session.getHeaders();
        }

        /** Starts building a hard assertion against the last API response. */
        public RestValidationsBuilder assertThatResponse() {
            return com.shaft.validation.Validations.assertThat().response(session.getResponse());
        }

        /** Starts building a soft verification against the last API response. */
        public RestValidationsBuilder verifyThatResponse() {
            return com.shaft.validation.Validations.verifyThat().response(session.getResponse());
        }

        /** Returns the raw REST Assured {@link Response} from the most recent request. */
        public Response getResponse() {
            return session.getResponse();
        }

        /** Returns the response body of the most recent request as a string. */
        public String getResponseBody() {
            return RestActions.getResponseBody(session.getResponse());
        }

        /** Maps the most recent JSON response body to the requested Java type. */
        public <T> T getResponseAs(Class<T> responseType) {
            return RestActions.getResponseAs(session.getResponse(), responseType);
        }

        /** Maps the most recent JSON array response body to a list of the requested Java type. */
        public <T> List<T> getResponseAsList(Class<T> elementType) {
            return RestActions.getResponseAsList(session.getResponse(), elementType);
        }

        /** Maps the most recent JSON response body to a generic Java type. */
        public <T> T getResponseAs(TypeReference<T> typeReference) {
            return RestActions.getResponseAs(session.getResponse(), typeReference);
        }

        /** Convenience alias for {@link #getResponseAs(Class)}. */
        public <T> T getBodyAs(Class<T> responseType) {
            return getResponseAs(responseType);
        }

        /** Convenience alias for {@link #getResponseAs(TypeReference)}. */
        public <T> T getBodyAs(TypeReference<T> typeReference) {
            return getResponseAs(typeReference);
        }

        /** Returns the HTTP status code of the most recent response. */
        public int getResponseStatusCode() {
            return RestActions.getResponseStatusCode(session.getResponse());
        }

        /** Returns the response time in milliseconds for the most recent request. */
        public long getResponseTime() {
            return RestActions.getResponseTime(session.getResponse());
        }

        /** Extracts a value from the most recent JSON response using a JSONPath expression. */
        public String getResponseJSONValue(String jsonPath) {
            return RestActions.getResponseJSONValue(session.getResponse(), jsonPath);
        }

        /** Extracts a list of values from the most recent JSON response using a JSONPath expression. */
        public List<Object> getResponseJSONValueAsList(String jsonPath) {
            return RestActions.getResponseJSONValueAsList(session.getResponse(), jsonPath);
        }

        /** Extracts a value from the most recent XML response using an XPath expression. */
        public String getResponseXMLValue(String xmlPath) {
            return RestActions.getResponseXMLValue(session.getResponse(), xmlPath);
        }

        /** Extracts a list of values from the most recent XML response using an XPath expression. */
        public List<Object> getResponseXMLValueAsList(String xmlPath) {
            return RestActions.getResponseXMLValueAsList(session.getResponse(), xmlPath);
        }
    }

    /**
     * Playwright-style cached-authentication helper: runs a login {@code flow} once per {@code name}
     * and caches the resulting browser storage state (cookies + {@code localStorage}) under
     * {@link com.shaft.properties.internal.Paths#authCache()} with per-name serialization.
     *
     * @see com.shaft.gui.browser.BrowserActions#saveStorageState(String)
     * @see com.shaft.properties.internal.Web#storageStatePath()
     */
    public static class Auth {
        private static final java.util.concurrent.atomic.AtomicReference<FlowRunner> FLOW_RUNNER =
                new java.util.concurrent.atomic.AtomicReference<>((flow, path) -> {
                    GUI.WebDriver driver = new GUI.WebDriver();
                    try {
                        flow.accept(driver);
                        driver.browser().saveStorageState(path);
                    } finally {
                        driver.quit();
                    }
                });

        /** Package-private seam allowing unit tests to stub cache-miss driver execution. */
        @FunctionalInterface
        interface FlowRunner {
            void run(Consumer<GUI.WebDriver> flow, String path);
        }

        static FlowRunner flowRunner() {
            return FLOW_RUNNER.get();
        }

        static void flowRunner(FlowRunner runner) {
            FLOW_RUNNER.set(Objects.requireNonNull(runner, "runner"));
        }

        private Auth() {
            throw new IllegalStateException("Utility class");
        }

        /** Returns the JSON storage-state cache file path for {@code name}. */
        public static String stateFile(String name) {
            return ShaftAuthSupport.stateFile(SHAFT.Properties.paths.authCache(), name);
        }

        /**
         * Runs {@code flow} once per {@code name} and caches its storage state, or reuses
         * an already-cached state on subsequent calls.
         */
        public static String setup(String name, Consumer<GUI.WebDriver> flow) {
            Objects.requireNonNull(flow, "flow");
            String path = stateFile(name);
            return ShaftAuthSupport.setup(name, path, flow, (loginFlow, targetPath) -> flowRunner().run(loginFlow, targetPath));
        }
    }

    /** Controls current-thread HTTP contract recording and validation for browser and API traffic. */
    public static class Contracts {
        private Contracts() {
            throw new IllegalStateException("Utility class");
        }

        /** Starts recording selected browser and SHAFT API HTTP traffic for the current thread. */
        public static void startRecording(String contractFilePath, String... urlContains) {
            HttpContractRecorder.startRecording(contractFilePath, urlContains);
        }

        /** Writes the recorded HTTP contract and clears recording mode for the current thread. */
        public static void stopRecording() {
            HttpContractRecorder.stopRecording();
        }

        /** Starts hard-assert validation against a recorded HTTP contract for the current thread. */
        public static void startAssertMode(String contractFilePath, String... urlContains) {
            HttpContractRecorder.startAssertMode(contractFilePath, urlContains);
        }

        /** Starts soft-verify validation against a recorded HTTP contract for the current thread. */
        public static void startVerifyMode(String contractFilePath, String... urlContains) {
            HttpContractRecorder.startVerifyMode(contractFilePath, urlContains);
        }

        /** Clears HTTP contract validation mode for the current thread. */
        public static void stopValidation() {
            HttpContractRecorder.stopValidation();
        }
    }

    /** Provides access to command-line and file-system operations. */
    public static class CLI {
        private CLI() {
            throw new IllegalStateException("Utility class");
        }

        /** Creates a new terminal actions instance for executing shell commands. */
        public static TerminalActions terminal() {
            return new TerminalActions();
        }

        /** Creates a reusable remote SSH terminal actions instance. */
        public static TerminalActions remoteTerminal(String sshHostName, int sshPortNumber, String sshUsername,
                                                     String sshKeyFileFolderName, String sshKeyFileName) {
            return remoteTerminal(sshHostName, sshPortNumber, sshUsername, sshKeyFileFolderName, sshKeyFileName, false);
        }

        /** Creates a reusable remote SSH terminal with optional live output logging. */
        public static TerminalActions remoteTerminal(String sshHostName, int sshPortNumber, String sshUsername,
                                                     String sshKeyFileFolderName, String sshKeyFileName, boolean verbose) {
            return TerminalActions.getRemoteInstance(sshHostName, sshPortNumber, sshUsername,
                    sshKeyFileFolderName, sshKeyFileName, verbose);
        }

        /** Creates a reusable remote terminal from validated {@link SshConnectionOptions}. */
        public static TerminalActions remoteTerminal(SshConnectionOptions options) {
            return TerminalActions.getRemoteInstance(options);
        }

        /** Creates a new file actions instance for file-system operations. */
        public static FileActions file() {
            return new FileActions();
        }
    }

    /**
     * Provides database connectivity and query execution.
     *
     * @see DatabaseActions
     */
    public static class DB extends DatabaseActions {

        /** Creates a new database connection using a custom JDBC connection string. */
        public DB(String customConnectionString) {
            super(customConnectionString);
        }

        /** Creates a new database helper backed by a JDBC URL and optional credentials. */
        public DB(String jdbcUrl, String username, String password) {
            super(jdbcUrl, username, password);
        }

        /** Creates a new database helper backed by an existing {@link javax.sql.DataSource}. */
        public DB(javax.sql.DataSource dataSource) {
            super(dataSource);
        }

        /** Factory method creating a database helper from a JDBC URL and optional credentials. */
        public static DB fromJdbcUrl(String jdbcUrl, String username, String password) {
            return new DB(jdbcUrl, username, password);
        }

        /** Factory method creating a database helper backed by an existing {@link javax.sql.DataSource}. */
        public static DB fromDataSource(javax.sql.DataSource dataSource) {
            return new DB(dataSource);
        }

        /** Creates a new database connection using individual connection parameters. */
        public DB(DatabaseActions.DatabaseType databaseType, String ip, String port, String name, String username, String password) {
            super(databaseType, ip, port, name, username, password);
        }

        /** Factory method for creating a database connection from individual parameters. */
        public static DB getInstance(DatabaseActions.DatabaseType databaseType, String ip, String port, String name, String username, String password) {
            return new DB(databaseType, ip, port, name, username, password);
        }

        /** Factory method for creating a database connection with a custom JDBC URL. */
        public static DB getInstance(String customConnectionString) {
            return new DB(customConnectionString);
        }

        /** Converts the entire {@link ResultSet} into a string representation. */
        public static String getResult(ResultSet resultSet) {
            return DatabaseActions.getResult(resultSet);
        }

        /** Extracts the values of a specific column from the result set. */
        public static String getColumn(ResultSet resultSet, String columnName) {
            return DatabaseActions.getColumn(resultSet, columnName);
        }

        /** Retrieves a row matching the specified column value. */
        public static String getRow(ResultSet resultSet, String columnName, String knownCellValue) {
            return DatabaseActions.getRow(resultSet, columnName, knownCellValue);
        }

        /** Returns the total number of rows in the result set. */
        public static int getRowCount(ResultSet resultSet) {
            return DatabaseActions.getRowCount(resultSet);
        }
    }

    /** Provides standalone hard-assertion and soft-verification builders. */
    public static class Validations {
        private Validations() {
            throw new IllegalStateException("Utility class");
        }

        /** Starts building a hard assertion that fails immediately on mismatch. */
        public static WizardHelpers.StandaloneAssertions assertThat() {
            return new WizardHelpers.StandaloneAssertions();
        }

        /** Starts building a soft verification collected at the end of the test. */
        public static WizardHelpers.StandaloneVerifications verifyThat() {
            return new WizardHelpers.StandaloneVerifications();
        }
    }

    /** Provides test data readers for JSON, Excel, CSV, and YAML files. */
    public static class TestData {
        /** Reads test data from JSON files. */
        public static class JSON extends JSONFileManager {
            /** Creates a JSON test-data reader for the target file path. */
            public JSON(String jsonFilePath) {
                super(jsonFilePath);
            }

            /** Factory method for creating a JSON test-data reader. */
            public static JSONFileManager getInstance(String jsonFilePath) {
                return new JSONFileManager(jsonFilePath);
            }
        }

        /** Reads test data from Microsoft Excel files. */
        public static class EXCEL extends ExcelFileManager {
            /** Creates an Excel test-data reader for the target file path. */
            public EXCEL(String excelFilePath) {
                super(excelFilePath);
            }

            /** Factory method for creating an Excel test-data reader. */
            public static ExcelFileManager getInstance(String excelFilePath) {
                return new ExcelFileManager(excelFilePath);
            }
        }

        /** Reads test data from CSV files. */
        public static class CSV extends CSVFileManager {
            /** Creates a CSV test-data reader for the target file path. */
            public CSV(String csvFilePath) {
                super(csvFilePath);
            }

            /** Factory method for creating a CSV test-data reader. */
            public static CSVFileManager getInstance(String csvFilePath) {
                return new CSVFileManager(csvFilePath);
            }
        }

        /** Reads test data from YAML files. */
        public static class YAML extends YAMLFileManager {
            /** Creates a YAML test-data reader for the target file path. */
            public YAML(String yamlFilePath) {
                super(yamlFilePath);
            }

            /** Factory method for creating a YAML test-data reader. */
            public static YAMLFileManager getInstance(String yamlFilePath) {
                return new YAMLFileManager(yamlFilePath);
            }
        }
    }

    /**
     * Exposes SHAFT's runtime configuration properties.
     *
     * @see com.shaft.properties.internal.Properties
     */
    public static class Properties extends com.shaft.properties.internal.Properties {
    }

    /**
     * Plans, diagnoses, verifies, and explicitly provisions SHAFT-owned local infrastructure.
     * Mutation always requires an exact {@link com.shaft.infrastructure.SetupApproval} for the plan.
     */
    public static final class Infrastructure {
        private Infrastructure() {
            throw new IllegalStateException("Utility class");
        }

        /** Returns the catalog of setup providers SHAFT can manage. */
        public static com.shaft.infrastructure.SetupCatalog catalog() {
            return service().catalog();
        }

        /** Checks the configured setup and reports problems without changing anything. */
        public static com.shaft.infrastructure.SetupReport doctor() {
            return doctor(options());
        }

        /** Checks the setup for the given options and reports problems without changing anything. */
        public static com.shaft.infrastructure.SetupReport doctor(com.shaft.infrastructure.SetupOptions options) {
            return service().doctor(options);
        }

        /** Reports the current state of the configured setup. */
        public static com.shaft.infrastructure.SetupReport status() {
            return status(options());
        }

        /** Reports the current state of the setup for the given options. */
        public static com.shaft.infrastructure.SetupReport status(com.shaft.infrastructure.SetupOptions options) {
            return service().status(options);
        }

        /** Reports the current state of the selected setup components. */
        public static com.shaft.infrastructure.SetupReport status(com.shaft.infrastructure.SetupOptions options,
                                                                  com.shaft.infrastructure.SetupSelection selection) {
            return service().status(options, selection);
        }

        /** Reports the current state of the setup needed for the given Android request. */
        public static com.shaft.infrastructure.SetupReport status(com.shaft.infrastructure.SetupOptions options,
                                                                  com.shaft.infrastructure.AndroidSetupRequest request) {
            return service().status(options, request);
        }

        /** Plans the changes needed to reach the configured setup without applying them. */
        public static com.shaft.infrastructure.SetupPlan plan() {
            return plan(options());
        }

        /** Plans the changes needed for the given options without applying them. */
        public static com.shaft.infrastructure.SetupPlan plan(com.shaft.infrastructure.SetupOptions options) {
            return service().plan(options);
        }

        /** Plans the changes needed for the selected setup components without applying them. */
        public static com.shaft.infrastructure.SetupPlan plan(com.shaft.infrastructure.SetupOptions options,
                                                              com.shaft.infrastructure.SetupSelection selection) {
            return service().plan(options, selection);
        }

        /** Plans the changes needed for the given Android request without applying them. */
        public static com.shaft.infrastructure.SetupPlan plan(com.shaft.infrastructure.SetupOptions options,
                                                              com.shaft.infrastructure.AndroidSetupRequest request) {
            return service().plan(options, request);
        }

        /** Verifies that the configured setup is installed and healthy. */
        public static com.shaft.infrastructure.SetupReport verify() {
            return verify(options());
        }

        /** Verifies that the setup for the given options is installed and healthy. */
        public static com.shaft.infrastructure.SetupReport verify(com.shaft.infrastructure.SetupOptions options) {
            return service().verify(options);
        }

        /** Verifies that the selected setup components are installed and healthy. */
        public static com.shaft.infrastructure.SetupReport verify(com.shaft.infrastructure.SetupOptions options,
                                                                  com.shaft.infrastructure.SetupSelection selection) {
            return service().verify(options, selection);
        }

        /** Verifies that the setup for the given Android request is installed and healthy. */
        public static com.shaft.infrastructure.SetupReport verify(com.shaft.infrastructure.SetupOptions options,
                                                                  com.shaft.infrastructure.AndroidSetupRequest request) {
            return service().verify(options, request);
        }

        /** Installs an approved setup plan using current options. */
        public static com.shaft.infrastructure.SetupReceipt install(
                com.shaft.infrastructure.SetupPlan plan, com.shaft.infrastructure.SetupApproval approval)
                throws java.io.IOException {
            return install(plan, approval, options());
        }

        /** Installs an approved setup plan with the given options. */
        public static com.shaft.infrastructure.SetupReceipt install(
                com.shaft.infrastructure.SetupPlan plan, com.shaft.infrastructure.SetupApproval approval,
                com.shaft.infrastructure.SetupOptions options) throws java.io.IOException {
            return service().install(plan, approval, options);
        }

        /** Installs an approved setup plan for the selected components. */
        public static com.shaft.infrastructure.SetupReceipt install(
                com.shaft.infrastructure.SetupPlan plan, com.shaft.infrastructure.SetupApproval approval,
                com.shaft.infrastructure.SetupOptions options,
                com.shaft.infrastructure.SetupSelection selection) throws java.io.IOException {
            return service().install(plan, approval, options, selection);
        }

        /** Installs an approved setup plan for the given Android request. */
        public static com.shaft.infrastructure.SetupReceipt install(
                com.shaft.infrastructure.SetupPlan plan, com.shaft.infrastructure.SetupApproval approval,
                com.shaft.infrastructure.SetupOptions options,
                com.shaft.infrastructure.AndroidSetupRequest request) throws java.io.IOException {
            return service().install(plan, approval, options, request);
        }

        /** Installs an approved setup plan if needed and starts its managed services. */
        public static com.shaft.infrastructure.ManagedEnvironment start(
                com.shaft.infrastructure.SetupPlan plan, com.shaft.infrastructure.SetupApproval approval)
                throws java.io.IOException {
            return start(plan, approval, options());
        }

        /** Installs an approved setup plan if needed and starts its services with the given options. */
        public static com.shaft.infrastructure.ManagedEnvironment start(
                com.shaft.infrastructure.SetupPlan plan, com.shaft.infrastructure.SetupApproval approval,
                com.shaft.infrastructure.SetupOptions options) throws java.io.IOException {
            return service().start(plan, approval, options);
        }

        /** Installs an approved setup plan if needed and starts its services for an Android request. */
        public static com.shaft.infrastructure.ManagedEnvironment start(
                com.shaft.infrastructure.SetupPlan plan, com.shaft.infrastructure.SetupApproval approval,
                com.shaft.infrastructure.SetupOptions options,
                com.shaft.infrastructure.AndroidSetupRequest request) throws java.io.IOException {
            return service().start(plan, approval, options, request);
        }

        /** Builds setup options from the current {@code infrastructure.*} properties. */
        public static com.shaft.infrastructure.SetupOptions options() {
            return com.shaft.tools.internal.support.InfrastructureOptions.current();
        }

        private static com.shaft.infrastructure.InfrastructureSetupService service() {
            return com.shaft.infrastructure.InfrastructureSetupService.builtIn();
        }
    }

    /** Utility class for emitting log messages and attaching artifacts to the Allure report. */
    public static class Report {
        private Report() {
            throw new IllegalStateException("Utility class");
        }

        /** Logs a discrete message to the execution log file without creating a report step. */
        public static void log(String message) {
            ReportManager.logDiscrete(message);
        }

        /** Logs a message as a visible step in the Allure execution report. */
        public static void report(String message) {
            ReportManager.log(message);
        }

        /** Logs a visible Allure report step with the exact provided status. */
        public static void report(String message, io.qameta.allure.model.Status stepStatus) {
            ReportManager.log(message, stepStatus);
        }

        /** Attaches a string artifact to the Allure report. */
        public static void attach(String attachmentType, String attachmentName, String attachmentContent) {
            ReportManagerHelper.attach(attachmentType, attachmentName, attachmentContent);
        }

        /** Attaches a binary artifact stream to the Allure report. */
        public static void attach(String attachmentType, String attachmentName, InputStream attachmentContent) {
            ReportManagerHelper.attach(attachmentType, attachmentName, attachmentContent);
        }

        /**
         * Rebuilds SHAFT's Allure report from an existing results directory without running tests,
         * using the managed Allure 3 CLI and {@code allure.*} settings. Out-of-process launchers
         * must use {@link com.shaft.tools.io.AllureReportLaunch} and {@link com.shaft.tools.io.AllureHtmlChrome}.
         *
         * @param resultsDirectory existing Allure results directory
         * @return the generated HTML report path
         * @throws IllegalArgumentException when {@code resultsDirectory} is not an existing directory
         * @throws IllegalStateException    when the Allure CLI could not be resolved or produced no report
         */
        public static java.nio.file.Path generateAllureReport(java.nio.file.Path resultsDirectory) {
            return com.shaft.tools.io.internal.AllureManager.generateReport(resultsDirectory);
        }
    }
}
