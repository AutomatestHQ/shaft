package com.shaft.listeners;

import com.shaft.properties.internal.Properties;
import com.shaft.validation.internal.ValidationsHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.testng.Assert;
import org.testng.TestListenerAdapter;
import org.testng.TestNG;

class TestNgLifecycleSoftVerificationTest {

    @AfterEach
    void cleanup() {
        ValidationsHelper.resetVerificationStateAfterFailing();
        JunitListener.clearDelegatedCounts();
        Properties.clearForCurrentThread();
    }

    @Test
    void afterMethodSoftFailureFailsConfigWithoutLeakingToNextTest() {
        TestListenerAdapter adapter = runSuite(TestNgLifecycleFixtures.AfterMethodSoftFailureFixture.class);

        Assert.assertEquals(adapter.getConfigurationFailures().size(), 1,
                "Config failures: " + adapter.getConfigurationFailures());
        Assert.assertEquals(adapter.getPassedTests().size(), 2,
                "Failed tests: " + adapter.getFailedTests());
        Assert.assertTrue(adapter.getFailedTests().isEmpty(),
                "Expected no leaked test failures: " + adapter.getFailedTests());
        Assert.assertNull(ValidationsHelper.getVerificationErrorToForceFail());
    }

    @Test
    void beforeMethodSoftFailureAndExceptionPreservesOriginalExceptionAndDoesNotLeak() {
        TestListenerAdapter adapter = runSuite(TestNgLifecycleFixtures.BeforeMethodSoftFailureAndThrowFixture.class);

        Assert.assertEquals(adapter.getConfigurationFailures().size(), 1);
        Assert.assertEquals(adapter.getConfigurationFailures().getFirst().getThrowable().getMessage(),
                "beforeMethod boom");
        Assert.assertNull(ValidationsHelper.getVerificationErrorToForceFail());
    }

    @Test
    void suiteAndClassLifecycleSoftFailuresArePropagated() {
        TestListenerAdapter suiteAdapter = runSuite(TestNgLifecycleFixtures.SuiteAndClassAfterSoftFailureFixture.class);

        Assert.assertEquals(suiteAdapter.getConfigurationFailures().size(), 2,
                "Expected @AfterClass and @AfterSuite soft failures: " + suiteAdapter.getConfigurationFailures());
        java.util.List<String> failedMethods = suiteAdapter.getConfigurationFailures().stream()
                .map(result -> result.getMethod().getMethodName()).toList();
        Assert.assertTrue(failedMethods.contains("afterClass"), failedMethods.toString());
        Assert.assertTrue(failedMethods.contains("afterSuite"), failedMethods.toString());
        Assert.assertNull(ValidationsHelper.getVerificationErrorToForceFail());
    }

    @Test
    void beforeSuiteSoftFailureIsPropagated() {
        TestListenerAdapter beforeAdapter = runSuite(TestNgLifecycleFixtures.BeforeSuiteSoftFailureFixture.class);

        Assert.assertEquals(beforeAdapter.getConfigurationFailures().size(), 1,
                "Expected @BeforeSuite soft failure: " + beforeAdapter.getConfigurationFailures());
        Assert.assertEquals(beforeAdapter.getConfigurationFailures().getFirst().getMethod().getMethodName(),
                "beforeSuite");
        Assert.assertNull(ValidationsHelper.getVerificationErrorToForceFail());
    }

    @Test
    void beforeClassSoftFailureIsPropagated() {
        TestListenerAdapter beforeAdapter = runSuite(TestNgLifecycleFixtures.BeforeClassSoftFailureFixture.class);

        Assert.assertEquals(beforeAdapter.getConfigurationFailures().size(), 1,
                "Expected @BeforeClass soft failure: " + beforeAdapter.getConfigurationFailures());
        Assert.assertEquals(beforeAdapter.getConfigurationFailures().getFirst().getMethod().getMethodName(),
                "beforeClass");
        Assert.assertNull(ValidationsHelper.getVerificationErrorToForceFail());
    }

    @Test
    void standaloneFixtureDiscoveryOutsideProgrammaticRunDoesNotPoisonSuite() {
        TestNG testng = new TestNG();
        testng.setUseDefaultListeners(false);
        testng.setVerbose(0);
        TestListenerAdapter adapter = new TestListenerAdapter();
        testng.addListener(adapter);
        testng.addListener(new TestNGListener(() -> { }, () -> { }));
        testng.setTestClasses(new Class<?>[]{
                TestNgLifecycleFixtures.BeforeSuiteSoftFailureFixture.class,
                TestNgLifecycleFixtures.BeforeClassSoftFailureFixture.class,
                TestNgLifecycleFixtures.BeforeMethodSoftFailureAndThrowFixture.class,
                TestNgLifecycleFixtures.AfterMethodSoftFailureFixture.class,
                TestNgLifecycleFixtures.SuiteAndClassAfterSoftFailureFixture.class
        });
        testng.run();

        Assert.assertTrue(adapter.getConfigurationFailures().isEmpty(),
                "Standalone discovery must not fail configurations: " + adapter.getConfigurationFailures());
        Assert.assertTrue(adapter.getFailedTests().isEmpty(),
                "Standalone discovery must not fail tests: " + adapter.getFailedTests());
        Assert.assertNull(ValidationsHelper.getVerificationErrorToForceFail());
    }

    private static TestListenerAdapter runSuite(Class<?> fixtureClass) {
        TestNG testng = new TestNG();
        testng.setUseDefaultListeners(false);
        testng.setVerbose(0);
        TestListenerAdapter adapter = new TestListenerAdapter();
        testng.addListener(adapter);
        testng.addListener(new TestNGListener(() -> { }, () -> { }));
        testng.setTestClasses(new Class<?>[]{fixtureClass});
        TestNgLifecycleFixtures.runProgrammatically(testng::run);
        return adapter;
    }
}
