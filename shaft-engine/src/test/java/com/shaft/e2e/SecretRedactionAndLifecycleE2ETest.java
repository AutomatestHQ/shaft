package com.shaft.e2e;

import com.shaft.api.RestActions;
import com.shaft.driver.SHAFT;
import com.shaft.listeners.internal.ExecutionFailureContext;
import com.shaft.properties.internal.Properties;
import com.shaft.tools.io.internal.ReportContext;
import com.shaft.tools.io.internal.ReportManagerHelper;
import com.shaft.tools.io.internal.ReportSecrets;
import com.shaft.validation.Validations;
import com.shaft.validation.internal.ValidationsHelper;
import com.sun.net.httpserver.HttpServer;
import io.qameta.allure.Allure;
import io.qameta.allure.AllureExternalKey;
import io.qameta.allure.AllureLifecycle;
import io.qameta.allure.FileSystemResultsWriter;
import io.qameta.allure.model.TestResult;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.EngineFilter;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end journey test verifying that real HTTP traffic keeps raw credentials on the wire
 * while Allure result JSON, attachments, and captured logs redact every secret sentinel, and
 * that JUnit lifecycle soft-verification failures are reported without leaking across tests.
 */
class SecretRedactionAndLifecycleE2ETest {
    private static final String SAMPLE_1 = "RAW_SAMPLE_KEY_991";
    private static final String SAMPLE_2 = "RAW_SAMPLE_TOK_992";
    private static final String SAMPLE_3 = "RAW_SAMPLE_HDR_993";
    private static final String SAMPLE_4 = "RAW_SAMPLE_CKI_994";
    private static final String SAMPLE_5 = "RAW_SAMPLE_PWD_995";
    private static final String SAMPLE_6 = "RAW_SAMPLE_SEC_996";
    private static final String SAMPLE_7 = "RAW_SAMPLE_ACC_997";

    private static final List<String> SENTINELS = List.of(
            SAMPLE_1, SAMPLE_2, SAMPLE_3, SAMPLE_4, SAMPLE_5, SAMPLE_6, SAMPLE_7);

    private static final AtomicReference<String> RECEIVED_QUERY = new AtomicReference<>();
    private static final AtomicReference<String> RECEIVED_AUTH = new AtomicReference<>();
    private static final AtomicReference<String> RECEIVED_COOKIE = new AtomicReference<>();
    private static final AtomicReference<String> RECEIVED_BODY = new AtomicReference<>();
    private static final List<String> CAPTURED_LOGS = new ArrayList<>();
    private static volatile String BASE_URL = "";

    @TempDir
    Path tempDir;

    @Test
    void realHttpRequestRedactsArtifactsWhilePreservingWireTrafficAndIsolatingLifecycleFailures() throws IOException {
        RECEIVED_QUERY.set(null);
        RECEIVED_AUTH.set(null);
        RECEIVED_COOKIE.set(null);
        RECEIVED_BODY.set(null);
        synchronized (CAPTURED_LOGS) {
            CAPTURED_LOGS.clear();
        }

        Path resultsDir = Files.createDirectories(tempDir.resolve("allure-results"));
        String originalResultsPath = SHAFT.Properties.paths.allureResults();
        int originalRetryCount = SHAFT.Properties.flags.retryMaximumNumberOfAttempts();
        AllureLifecycle originalLifecycle = Allure.getLifecycle();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/login", exchange -> {
            RECEIVED_QUERY.set(exchange.getRequestURI().getRawQuery());
            RECEIVED_AUTH.set(exchange.getRequestHeaders().getFirst("Authorization"));
            RECEIVED_COOKIE.set(exchange.getRequestHeaders().getFirst("Cookie"));
            RECEIVED_BODY.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] responseBytes = ("{\"status\":\"ok\",\"access_token\":\"" + SAMPLE_7 + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("Set-Cookie", "session=" + SAMPLE_4 + "; HttpOnly");
            exchange.sendResponseHeaders(200, responseBytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(responseBytes);
            }
        });
        server.start();

        try {
            BASE_URL = "http://127.0.0.1:" + server.getAddress().getPort();
            SHAFT.Properties.paths.set().allureResults(resultsDir + "/");
            SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);
            Allure.setLifecycle(new AllureLifecycle(new FileSystemResultsWriter(resultsDir)));

            TestExecutionSummary firstSummary = executeFixture(HttpAndAfterEachSoftFailureFixture.class);
            TestExecutionSummary classLifecycleSummary = executeFixture(BeforeAndAfterAllSoftFailureFixture.class);
            TestExecutionSummary cleanSummary = executeFixture(HealthyFollowUpFixture.class);

            // Wire traffic MUST remain completely raw and unmodified.
            assertNotNull(RECEIVED_QUERY.get());
            assertTrue(RECEIVED_QUERY.get().contains("api_key=" + SAMPLE_1), RECEIVED_QUERY.get());
            assertTrue(RECEIVED_QUERY.get().contains("token=" + SAMPLE_2), RECEIVED_QUERY.get());
            assertEquals("Bearer " + SAMPLE_3, RECEIVED_AUTH.get());
            assertNotNull(RECEIVED_COOKIE.get());
            assertTrue(RECEIVED_COOKIE.get().contains("session=" + SAMPLE_4), RECEIVED_COOKIE.get());
            assertNotNull(RECEIVED_BODY.get());
            assertTrue(RECEIVED_BODY.get().contains(SAMPLE_5), RECEIVED_BODY.get());
            assertTrue(RECEIVED_BODY.get().contains(SAMPLE_6), RECEIVED_BODY.get());
            assertTrue(RECEIVED_BODY.get().contains(SAMPLE_7), RECEIVED_BODY.get());

            // JUnit Launcher MUST report the @AfterEach soft failure accurately and keep the next test green.
            assertEquals(1, firstSummary.getTestsFailedCount(), () -> firstSummary.getFailures().toString());
            assertEquals(1, firstSummary.getTestsSucceededCount(), () -> firstSummary.getFailures().toString());

            // @BeforeAll and @AfterAll soft verification failures must fail the container without failing tests.
            assertEquals(2, classLifecycleSummary.getTestsSucceededCount(),
                    () -> classLifecycleSummary.getFailures().toString());
            assertEquals(1, classLifecycleSummary.getContainersFailedCount(),
                    () -> "Expected single container failure combining @BeforeAll/@AfterAll: " + classLifecycleSummary.getFailures());
            Throwable containerFailure = classLifecycleSummary.getFailures().getFirst().getException();
            assertTrue(String.valueOf(containerFailure.getMessage()).contains("beforeAll-actual"),
                    () -> "Expected @BeforeAll failure message, got: " + containerFailure.getMessage());
            assertTrue(java.util.Arrays.stream(containerFailure.getSuppressed())
                            .anyMatch(t -> String.valueOf(t.getMessage()).contains("afterAll-actual")),
                    () -> "Expected suppressed @AfterAll failure, got: " + java.util.Arrays.toString(containerFailure.getSuppressed()));

            // Subsequent test class MUST pass with zero leaked soft verification state.
            assertEquals(1, cleanSummary.getTestsSucceededCount(), () -> cleanSummary.getFailures().toString());
            assertEquals(0, cleanSummary.getTotalFailureCount(), () -> cleanSummary.getFailures().toString());

            // Verify Allure result JSON files and attachments exist and contain ZERO raw sentinel bytes.
            List<Path> generatedFiles;
            try (Stream<Path> walk = Files.walk(resultsDir)) {
                generatedFiles = walk.filter(Files::isRegularFile).toList();
            }
            assertFalse(generatedFiles.isEmpty(), "Allure results directory must contain generated files");
            assertTrue(generatedFiles.stream().anyMatch(p -> p.getFileName().toString().endsWith("-result.json")),
                    "Expected at least one Allure result JSON file");
            assertTrue(generatedFiles.stream().anyMatch(p -> !p.getFileName().toString().endsWith("-result.json")),
                    "Expected at least one Allure attachment file");

            StringBuilder combinedAllureArtifacts = new StringBuilder();
            for (Path file : generatedFiles) {
                combinedAllureArtifacts.append(file.getFileName()).append('\n')
                        .append(Files.readString(file, StandardCharsets.UTF_8)).append('\n');
            }
            String combinedLogs;
            synchronized (CAPTURED_LOGS) {
                combinedLogs = String.join("\n", CAPTURED_LOGS);
            }

            assertTrue(combinedAllureArtifacts.toString().contains("********"),
                    "Expected masked placeholder in generated Allure artifacts");
            for (String sentinel : SENTINELS) {
                assertFalse(combinedAllureArtifacts.toString().contains(sentinel),
                        "Raw secret leaked in Allure results/attachments: " + sentinel);
                assertFalse(combinedLogs.contains(sentinel),
                        "Raw secret leaked in captured logs: " + sentinel);
            }
        } finally {
            server.stop(0);
            Allure.setLifecycle(originalLifecycle);
            SHAFT.Properties.paths.set().allureResults(originalResultsPath);
            SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(originalRetryCount);
            ValidationsHelper.resetVerificationStateAfterFailing();
            ExecutionFailureContext.getAndClearPendingConfigFailure();
            ReportContext.clear();
            ReportSecrets.clear();
            Properties.clearForCurrentThread();
        }
    }

    private static TestExecutionSummary executeFixture(Class<?> fixtureClass) {
        LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectClass(fixtureClass))
                .filters(EngineFilter.includeEngines("junit-jupiter"))
                .configurationParameter("junit.jupiter.extensions.autodetection.enabled", "true")
                .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
                .build();
        SummaryGeneratingListener summaryListener = new SummaryGeneratingListener();
        LauncherFactory.create(LauncherConfig.builder()
                .enableLauncherSessionListenerAutoRegistration(false)
                .enableTestExecutionListenerAutoRegistration(false)
                .build()).execute(request, summaryListener);
        return summaryListener.getSummary();
    }

    // Non-@Nested static fixtures are invoked explicitly via DiscoverySelectors.selectClass (#8206).
    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    static class HttpAndAfterEachSoftFailureFixture {
        // assert-justified: launcher fixture executed via DiscoverySelectors; outer E2E test asserts wire data, Allure artifacts, and summary counts.
        @Test
        @Order(1)
        void sendsRawSecretsOverWireAndRedactsArtifacts() {
            var lifecycle = Allure.getLifecycle();
            String uuid = UUID.randomUUID().toString();
            AllureExternalKey testKey = AllureExternalKey.of(SecretRedactionAndLifecycleE2ETest.class, uuid);
            lifecycle.scheduleTest(testKey, new TestResult().setUuid(uuid).setName("sendsRawSecretsOverWire"));
            lifecycle.startTest(testKey);
            try {
                ReportContext.clear();
                ReportContext.setLogSink(line -> {
                    synchronized (CAPTURED_LOGS) {
                        CAPTURED_LOGS.add(line);
                    }
                });
                String body = "{\"password\":\"" + SAMPLE_5
                        + "\",\"secret\":\"" + SAMPLE_6
                        + "\",\"access_key\":\"" + SAMPLE_7 + "\"}";
                SHAFT.API api = new SHAFT.API(BASE_URL);
                api.post("/login")
                        .setUrlArguments("api_key=" + SAMPLE_1 + "&token=" + SAMPLE_2)
                        .addHeader("Authorization", "Bearer " + SAMPLE_3)
                        .addCookie("session", SAMPLE_4)
                        .setContentType(ContentType.JSON)
                        .setRequestBody(body)
                        .setTargetStatusCode(200)
                        .perform();
                // Trigger a report message + attachment log carrying raw request context.
                ReportManagerHelper.attach("text/plain", "diagnostic-dump",
                        "Authorization: Bearer " + SAMPLE_3 + "\nCookie: session=" + SAMPLE_4 + "\n" + body);
                ReportManagerHelper.attachTestLog("sendsRawSecretsOverWire",
                        String.join("\n", ReportContext.snapshotOutput()));
            } finally {
                lifecycle.stopTest(testKey);
                lifecycle.writeTest(testKey);
            }
        }

        @AfterEach
        void failSoftlyOnFirstTestOnly(org.junit.jupiter.api.TestInfo testInfo) {
            if (testInfo.getDisplayName().startsWith("sendsRawSecretsOverWire")) {
                Validations.verifyThat().object("afterEach-actual").isEqualTo("afterEach-expected").perform();
            }
        }

        @Test
        @Order(2)
        void healthySecondTestDoesNotInheritAfterEachSoftFailure() {
            Validations.assertThat().object("ok").isEqualTo("ok").perform();
        }
    }

    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    static class BeforeAndAfterAllSoftFailureFixture {
        @BeforeAll
        static void beforeAllSoftFail() {
            Validations.verifyThat().object("beforeAll-actual").isEqualTo("beforeAll-expected").perform();
        }

        @Test
        @Order(1)
        void firstTestStaysIsolated() {
            Validations.assertThat().object(ValidationsHelper.getVerificationErrorToForceFail()).isNull().perform();
        }

        @Test
        @Order(2)
        void secondTestStaysIsolated() {
            Validations.assertThat().object(ValidationsHelper.getVerificationErrorToForceFail()).isNull().perform();
        }

        @AfterAll
        static void afterAllSoftFail() {
            Validations.verifyThat().object("afterAll-actual").isEqualTo("afterAll-expected").perform();
        }
    }

    static class HealthyFollowUpFixture {
        @Test
        void passesCleanlyAfterLifecycleFailures() {
            Validations.assertThat().object(ValidationsHelper.getVerificationErrorToForceFail()).isNull().perform();
            Validations.assertThat().object(RestActions.ComparisonType.EQUALS).isEqualTo(RestActions.ComparisonType.EQUALS).perform();
        }
    }
}
