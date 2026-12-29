package com.shaft.listeners;

import com.shaft.driver.SHAFT;
import com.shaft.listeners.internal.ExecutionFailureContext;
import com.shaft.properties.internal.Properties;
import com.shaft.validation.internal.ValidationsHelper;
import io.qameta.allure.Issue;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.EngineFilter;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;
import org.opentest4j.TestAbortedException;

import java.lang.reflect.Method;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JunitExtensionLifecycleTest {
    private final JunitExtension extension = new JunitExtension();
    private final int originalRetryCount = SHAFT.Properties.flags.retryMaximumNumberOfAttempts();
    private final boolean originalSkipLinkedIssues = SHAFT.Properties.flags.skipTestsWithLinkedIssues();

    @AfterEach
    void cleanup() {
        SHAFT.Properties.flags.set()
                .retryMaximumNumberOfAttempts(originalRetryCount)
                .skipTestsWithLinkedIssues(originalSkipLinkedIssues);
        ValidationsHelper.resetVerificationStateAfterFailing();
        ExecutionFailureContext.getAndClearPendingConfigFailure();
        JunitListener.clearRecordedFailures();
        Properties.clearForCurrentThread();
    }

    @Test
    void afterTestExecutionShouldFailJunitTestWhenSoftVerificationFailed() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);
        ExtensionContext context = mock(ExtensionContext.class);
        when(context.getExecutionException()).thenReturn(Optional.empty());

        SHAFT.Validations.verifyThat().object("actual").isEqualTo("expected").perform();

        assertThrows(AssertionError.class, () -> extension.afterTestExecution(context));
    }

    @Test
    void beforeEachShouldAbortTestsLinkedToOpenIssuesWhenFlagIsEnabled() throws Exception {
        SHAFT.Properties.flags.set().skipTestsWithLinkedIssues(true);
        Method method = JunitExtensionLifecycleTest.class.getDeclaredMethod("linkedIssueFixture");
        ExtensionContext context = mock(ExtensionContext.class);
        when(context.getTestMethod()).thenReturn(Optional.of(method));

        TestAbortedException thrown = assertThrows(TestAbortedException.class, () -> extension.beforeEach(context));

        assertEquals("Skipping Test as it's expected to fail due to open issue: [SHAFT-123]", thrown.getMessage());
    }

    @Test
    void lifecycleFailureHandlerShouldExposeConfigFailureToAllureListener() throws Throwable {
        ExtensionContext context = mock(ExtensionContext.class);
        RuntimeException failure = new RuntimeException("setup failed");

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> extension.handleBeforeEachMethodExecutionException(context, failure));

        assertSame(failure, thrown);
        assertSame(failure, ExecutionFailureContext.getAndClearPendingConfigFailure());
    }

    @Test
    void handleTestExecutionExceptionShouldRethrowOriginalFailureWhenRetriesAreDisabled() throws Throwable {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);
        AssertionError failure = new AssertionError("first attempt");
        ExtensionContext context = mockExtensionContext("handleTestExecutionExceptionShouldRethrowOriginalFailureWhenRetriesAreDisabled");

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> extension.handleTestExecutionException(context, failure));

        assertSame(failure, thrown);
    }

    @Test
    void junitLauncherShouldRetryWithFreshBeforeEachAndAfterEachLifecycle() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(1);
        LauncherRetryFixture.reset();

        TestExecutionSummary summary = executeFixture(LauncherRetryFixture.class);

        assertEquals(2, LauncherRetryFixture.attempts.get());
        assertEquals(2, LauncherRetryFixture.beforeEachCalls.get());
        assertEquals(2, LauncherRetryFixture.afterEachCalls.get());
        assertEquals(0, summary.getFailures().size(), () -> summary.getFailures().toString());
        assertTrue(summary.getTestsSucceededCount() > 0);
    }

    @Test
    void junitLauncherShouldKeepOuterSessionStateIsolatedFromRetryLifecycle() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(1);
        OuterSessionStateRetryFixture.reset();

        TestExecutionSummary summary = executeFixture(OuterSessionStateRetryFixture.class);

        assertEquals(2, OuterSessionStateRetryFixture.attempts.get());
        assertEquals(0, summary.getFailures().size(), () -> summary.getFailures().toString());
        assertEquals(2, summary.getTestsSucceededCount());
    }

    @Test
    void junitLauncherShouldReportRetryFailureWhenRetriesAreExhausted() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(1);
        ExhaustedLauncherRetryFixture.reset();

        TestExecutionSummary summary = executeFixture(ExhaustedLauncherRetryFixture.class);

        assertEquals(2, ExhaustedLauncherRetryFixture.attempts.get());
        assertEquals(2, ExhaustedLauncherRetryFixture.beforeEachCalls.get());
        assertEquals(2, ExhaustedLauncherRetryFixture.afterEachCalls.get());
        assertEquals(1, summary.getFailures().size());
        assertEquals("retry attempt", summary.getFailures().get(0).getException().getMessage());
    }

    @Test
    void junitLauncherShouldRetryWithoutInvocationInterceptorChainFailure() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(1);
        LauncherRetryFixture.reset();

        TestExecutionSummary summary = executeFixture(LauncherRetryFixture.class);

        assertEquals(2, LauncherRetryFixture.attempts.get());
        assertEquals(0, summary.getFailures().size(), () -> summary.getFailures().toString());
        assertTrue(summary.getTestsSucceededCount() > 0);
    }

    @Test
    void junitLauncherShouldReportSoftVerificationFailureInsideTimeout() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);

        TestExecutionSummary summary = executeFixture(SoftFailureInsideTimeoutFixture.class);

        assertEquals(1, summary.getTestsFailedCount());
    }

    @Test
    void junitLauncherShouldReportSoftVerificationFailureInAfterEach() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);

        TestExecutionSummary summary = executeFixture(SoftFailureInAfterEachFixture.class);

        assertEquals(1, summary.getTestsFailedCount());
    }

    @Test
    void softVerificationFailureInFailedSetupShouldNotFailTheNextTest() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);

        TestExecutionSummary summary = executeFixture(SoftFailureInFailedSetupFixture.class);

        assertEquals(1, summary.getFailures().size(), () -> summary.getFailures().toString());
        assertEquals("setup failed", summary.getFailures().get(0).getException().getMessage());
        assertEquals(1, summary.getTestsSucceededCount());
    }

    @Test
    void softVerificationFailureShouldBeRetried() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(1);
        SoftFailureRetryFixture.attempts.set(0);

        TestExecutionSummary summary = executeFixture(SoftFailureRetryFixture.class);

        assertEquals(2, SoftFailureRetryFixture.attempts.get());
        assertEquals(1, summary.getTestsFailedCount());
    }

    @Test
    void softVerificationFailureShouldNotReplaceTheExceptionOfTheTest() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);

        TestExecutionSummary summary = executeFixture(SoftFailureThenExceptionFixture.class);

        assertEquals("test failed", summary.getFailures().get(0).getException().getMessage());
    }

    @Test
    void junitLauncherShouldReportSoftVerificationFailureInBeforeAllWithoutLeaking() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);

        TestExecutionSummary summary = executeFixture(SoftFailureInBeforeAllFixture.class);
        TestExecutionSummary followUp = executeFixture(HealthyFollowUpClassFixture.class);

        assertEquals(1, summary.getTestsSucceededCount(), () -> summary.getFailures().toString());
        assertEquals(1, summary.getContainersFailedCount(), () -> summary.getFailures().toString());
        assertEquals(0, followUp.getTotalFailureCount(), () -> followUp.getFailures().toString());
        assertEquals(1, followUp.getTestsSucceededCount());
    }

    @Test
    void junitLauncherShouldReportSoftVerificationFailureInAfterAllWithoutLeaking() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);

        TestExecutionSummary summary = executeFixture(SoftFailureInAfterAllFixture.class);
        TestExecutionSummary followUp = executeFixture(HealthyFollowUpClassFixture.class);

        assertEquals(1, summary.getTestsSucceededCount(), () -> summary.getFailures().toString());
        assertEquals(1, summary.getContainersFailedCount(), () -> summary.getFailures().toString());
        assertEquals(0, followUp.getTotalFailureCount(), () -> followUp.getFailures().toString());
        assertEquals(1, followUp.getTestsSucceededCount());
    }

    @Test
    void softVerificationFailureInFailedBeforeAllShouldNotLeakToNextClass() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);

        TestExecutionSummary summary = executeFixture(SoftFailureInFailedBeforeAllFixture.class);
        TestExecutionSummary followUp = executeFixture(HealthyFollowUpClassFixture.class);

        assertEquals(1, summary.getFailures().size(), () -> summary.getFailures().toString());
        assertEquals("beforeAll failed", summary.getFailures().get(0).getException().getMessage());
        assertEquals(0, followUp.getTotalFailureCount(), () -> followUp.getFailures().toString());
        assertEquals(1, followUp.getTestsSucceededCount());
    }

    @Test
    void interceptBeforeAllMethodCapturesAndIsolatesSoftFailureDirectly() throws Throwable {
        JunitExtension extension = new JunitExtension();
        ExtensionContext context = org.mockito.Mockito.mock(ExtensionContext.class);
        ExtensionContext.Store store = org.mockito.Mockito.mock(ExtensionContext.Store.class);
        java.util.Map<Object, Object> backing = new java.util.HashMap<>();
        org.mockito.Mockito.when(context.getStore(org.mockito.Mockito.any())).thenReturn(store);
        org.mockito.Mockito.doAnswer(inv -> {
            backing.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(store).put(org.mockito.Mockito.any(), org.mockito.Mockito.any());
        org.mockito.Mockito.when(store.remove(org.mockito.Mockito.any())).thenAnswer(inv -> backing.remove(inv.getArgument(0)));
        org.mockito.Mockito.when(store.remove(org.mockito.Mockito.any(), org.mockito.Mockito.any(Class.class)))
                .thenAnswer(inv -> ((Class<?>) inv.getArgument(1)).cast(backing.remove(inv.getArgument(0))));

        extension.interceptBeforeAllMethod(
                () -> {
                    SHAFT.Validations.verifyThat().object("direct-beforeAll-actual")
                            .isEqualTo("direct-beforeAll-expected").perform();
                    return null;
                },
                null,
                context);

        assertNull(ValidationsHelper.getVerificationErrorToForceFail());
        AssertionError thrown = assertThrows(AssertionError.class, () -> {
            org.mockito.Mockito.when(context.getExecutionException()).thenReturn(Optional.empty());
            extension.afterAll(context);
        });
        assertTrue(thrown.getMessage().contains("direct-beforeAll-actual"));
    }

    @Test
    void interceptAfterAllMethodIsolatesAndPreservesSoftFailureAcrossMultipleAfterAllMethods() throws Throwable {
        JunitExtension extension = new JunitExtension();
        ExtensionContext context = org.mockito.Mockito.mock(ExtensionContext.class);
        ExtensionContext.Store store = org.mockito.Mockito.mock(ExtensionContext.Store.class);
        java.util.Map<Object, Object> backing = new java.util.HashMap<>();
        org.mockito.Mockito.when(context.getStore(org.mockito.Mockito.any())).thenReturn(store);
        org.mockito.Mockito.doAnswer(inv -> {
            backing.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(store).put(org.mockito.Mockito.any(), org.mockito.Mockito.any());
        org.mockito.Mockito.when(store.get(org.mockito.Mockito.any(), org.mockito.Mockito.any(Class.class)))
                .thenAnswer(inv -> ((Class<?>) inv.getArgument(1)).cast(backing.get(inv.getArgument(0))));
        org.mockito.Mockito.when(store.remove(org.mockito.Mockito.any())).thenAnswer(inv -> backing.remove(inv.getArgument(0)));
        org.mockito.Mockito.when(store.remove(org.mockito.Mockito.any(), org.mockito.Mockito.any(Class.class)))
                .thenAnswer(inv -> ((Class<?>) inv.getArgument(1)).cast(backing.remove(inv.getArgument(0))));

        extension.interceptAfterAllMethod(
                () -> {
                    SHAFT.Validations.verifyThat().object("afterAll-first-actual")
                            .isEqualTo("afterAll-first-expected").perform();
                    return null;
                },
                null,
                context);
        assertNull(ValidationsHelper.getVerificationErrorToForceFail());

        IllegalStateException hardFailure = assertThrows(IllegalStateException.class, () ->
                extension.interceptAfterAllMethod(
                        () -> {
                            assertNull(ValidationsHelper.getVerificationErrorToForceFail());
                            throw new IllegalStateException("afterAll-second-boom");
                        },
                        null,
                        context));
        assertEquals("afterAll-second-boom", hardFailure.getMessage());
        assertEquals(1, hardFailure.getSuppressed().length);
        assertTrue(hardFailure.getSuppressed()[0].getMessage().contains("afterAll-first-actual"));
    }

    @Test
    void junitLauncherShouldReportSoftVerificationFailureInBeforeAllWhenAllTestsAreDisabled() {
        SHAFT.Properties.flags.set().retryMaximumNumberOfAttempts(0);

        TestExecutionSummary summary = executeFixture(SoftFailureInBeforeAllWithDisabledTestFixture.class);
        TestExecutionSummary followUp = executeFixture(HealthyFollowUpClassFixture.class);

        assertEquals(1, summary.getContainersFailedCount(), () -> summary.getFailures().toString());
        assertEquals(1, summary.getTestsSkippedCount(), () -> summary.getFailures().toString());
        assertEquals(0, followUp.getTotalFailureCount(), () -> followUp.getFailures().toString());
        assertEquals(1, followUp.getTestsSucceededCount());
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

    @Issue("SHAFT-123")
    private void linkedIssueFixture() {
        // Used by reflection.
    }

    private static ExtensionContext mockExtensionContext(String displayName) {
        ExtensionContext context = mock(ExtensionContext.class);
        when(context.getRequiredTestClass()).thenAnswer(invocation -> JunitExtensionLifecycleTest.class);
        when(context.getUniqueId()).thenReturn("[engine:junit-jupiter]/[class:com.shaft.listeners.JunitExtensionLifecycleTest]/[method:" + displayName + "()]");
        when(context.getDisplayName()).thenReturn(displayName);
        return context;
    }

    // Non-@Nested static fixtures are invoked explicitly via DiscoverySelectors.selectClass
    // so full-suite Surefire scans do not execute intentional failure fixtures standalone (#8206).
    static class SoftFailureInsideTimeoutFixture {
        @Test
        @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
        void failsSoftly() {
            SHAFT.Validations.verifyThat().object("actual").isEqualTo("expected").perform();
        }
    }

    static class SoftFailureInAfterEachFixture {
        @AfterEach
        void failsSoftly() {
            SHAFT.Validations.verifyThat().object("actual").isEqualTo("expected").perform();
        }

        @Test
        void passes() {
        }
    }

    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    static class SoftFailureInFailedSetupFixture {
        @BeforeEach
        void setup(TestInfo testInfo) {
            if (testInfo.getDisplayName().startsWith("first")) {
                SHAFT.Validations.verifyThat().object("actual").isEqualTo("expected").perform();
                throw new IllegalStateException("setup failed");
            }
        }

        @Test
        @Order(1)
        void first() {
        }

        @Test
        @Order(2)
        void second() {
        }
    }

    static class SoftFailureRetryFixture {
        static final AtomicInteger attempts = new AtomicInteger();

        @Test
        void failsSoftly() {
            attempts.incrementAndGet();
            SHAFT.Validations.verifyThat().object("actual").isEqualTo("expected").perform();
        }
    }

    static class SoftFailureThenExceptionFixture {
        @Test
        void failsSoftlyThenThrows() {
            SHAFT.Validations.verifyThat().object("actual").isEqualTo("expected").perform();
            throw new IllegalStateException("test failed");
        }
    }

    static class LauncherRetryFixture {
        static final AtomicInteger attempts = new AtomicInteger();
        static final AtomicInteger beforeEachCalls = new AtomicInteger();
        static final AtomicInteger afterEachCalls = new AtomicInteger();

        static void reset() {
            attempts.set(0);
            beforeEachCalls.set(0);
            afterEachCalls.set(0);
        }

        @BeforeEach
        void setup() {
            beforeEachCalls.incrementAndGet();
        }

        @AfterEach
        void teardown() {
            afterEachCalls.incrementAndGet();
        }

        // assert-justified: nested launcher fixture invoked via DiscoverySelectors.selectClass; outer test asserts retry summary.
        @Test
        void failsOnceThenPasses() {
            int currentAttempt = attempts.incrementAndGet();
            if (currentAttempt == 1) {
                throw new AssertionError("first attempt");
            }
            assertEquals(2, currentAttempt);
            assertEquals(2, beforeEachCalls.get(), "retry should run with a fresh setup call");
            assertEquals(1, afterEachCalls.get(), "failed attempt teardown should run before retry");
        }
    }

    static class ExhaustedLauncherRetryFixture {
        static final AtomicInteger attempts = new AtomicInteger();
        static final AtomicInteger beforeEachCalls = new AtomicInteger();
        static final AtomicInteger afterEachCalls = new AtomicInteger();

        static void reset() {
            attempts.set(0);
            beforeEachCalls.set(0);
            afterEachCalls.set(0);
        }

        @BeforeEach
        void setup() {
            beforeEachCalls.incrementAndGet();
        }

        @AfterEach
        void teardown() {
            afterEachCalls.incrementAndGet();
        }

        // assert-justified: nested launcher fixture invoked via DiscoverySelectors.selectClass; outer test asserts exhausted retry failure.
        @Test
        void alwaysFails() {
            int currentAttempt = attempts.incrementAndGet();
            if (currentAttempt == 2) {
                assertEquals(2, beforeEachCalls.get(), "retry should run with a fresh setup call");
                assertEquals(1, afterEachCalls.get(), "failed attempt teardown should run before retry");
                throw new AssertionError("retry attempt");
            }
            throw new AssertionError("first attempt");
        }
    }

    @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
    static class OuterSessionStateRetryFixture {
        static final AtomicInteger attempts = new AtomicInteger();

        static void reset() {
            attempts.set(0);
        }

        @BeforeAll
        static void setupClass() {
            SHAFT.Properties.web.set().baseURL("https://class-session.example");
        }

        // assert-justified: nested launcher fixture invoked via DiscoverySelectors.selectClass; outer test asserts state retention.
        @Test
        @Order(1)
        void failsOnceThenPasses() {
            int currentAttempt = attempts.incrementAndGet();
            assertEquals("https://class-session.example", SHAFT.Properties.web.baseURL());
            if (currentAttempt == 1) {
                throw new AssertionError("first attempt");
            }
            assertEquals(2, currentAttempt);
        }

        // assert-justified: nested launcher fixture invoked via DiscoverySelectors.selectClass; outer test asserts state retention.
        @Test
        @Order(2)
        void classSessionStateSurvivesRetryLifecycle() {
            assertEquals("https://class-session.example", SHAFT.Properties.web.baseURL());
        }
    }

    static class SoftFailureInBeforeAllFixture {
        @BeforeAll
        static void failsSoftly() {
            SHAFT.Validations.verifyThat().object("beforeAll-actual").isEqualTo("beforeAll-expected").perform();
        }

        @Test
        void passesWithoutLeak() {
            assertNull(ValidationsHelper.getVerificationErrorToForceFail());
        }
    }

    static class SoftFailureInAfterAllFixture {
        @Test
        void passes() {
        }

        @AfterAll
        static void failsSoftly() {
            SHAFT.Validations.verifyThat().object("afterAll-actual").isEqualTo("afterAll-expected").perform();
        }
    }

    static class SoftFailureInFailedBeforeAllFixture {
        @BeforeAll
        static void failsSoftlyThenThrows() {
            SHAFT.Validations.verifyThat().object("beforeAll-actual").isEqualTo("beforeAll-expected").perform();
            throw new IllegalStateException("beforeAll failed");
        }

        @Test
        void neverRuns() {
        }
    }

    static class SoftFailureInBeforeAllWithDisabledTestFixture {
        @BeforeAll
        static void failsSoftly() {
            SHAFT.Validations.verifyThat().object("beforeAll-disabled-actual").isEqualTo("beforeAll-disabled-expected").perform();
        }

        // assert-justified: nested launcher fixture verifying @BeforeAll soft failure surfaces even when all tests are @Disabled.
        @Disabled("deliberately disabled to prove @BeforeAll failure does not rely on @BeforeEach")
        @Test
        void skippedTest() {
        }
    }

    static class HealthyFollowUpClassFixture {
        @Test
        void passesCleanly() {
            assertNull(ValidationsHelper.getVerificationErrorToForceFail());
        }
    }
}
