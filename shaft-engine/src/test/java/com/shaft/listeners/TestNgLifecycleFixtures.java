package com.shaft.listeners;

import com.shaft.driver.SHAFT;
import com.shaft.validation.internal.ValidationsHelper;
import org.testng.Assert;
import org.testng.ITestResult;
import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.AfterSuite;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.BeforeSuite;
import org.testng.annotations.Test;

import java.lang.reflect.Method;

/**
 * Programmatic TestNG lifecycle fixtures invoked exclusively by {@link TestNgLifecycleSoftVerificationTest}.
 * Excluded from {@code GLOBAL_TESTING_SCOPE} and guarded by {@link #PROGRAMMATIC_RUN} so Surefire's
 * {@code testng-engine} can never poison unrelated suites if discovered outside programmatic runs.
 */
final class TestNgLifecycleFixtures {

    private static final ThreadLocal<Boolean> PROGRAMMATIC_RUN = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private TestNgLifecycleFixtures() {
    }

    static void runProgrammatically(Runnable action) {
        boolean previous = Boolean.TRUE.equals(PROGRAMMATIC_RUN.get());
        PROGRAMMATIC_RUN.set(Boolean.TRUE);
        try {
            action.run();
        } finally {
            if (previous) {
                PROGRAMMATIC_RUN.set(Boolean.TRUE);
            } else {
                PROGRAMMATIC_RUN.remove();
            }
        }
    }

    private static boolean isProgrammaticRun() {
        return Boolean.TRUE.equals(PROGRAMMATIC_RUN.get());
    }

    public static class AfterMethodSoftFailureFixture {
        @AfterMethod
        public void tearDown(Method method) {
            if (!isProgrammaticRun()) {
                return;
            }
            if ("first".equals(method.getName())) {
                SHAFT.Validations.verifyThat().object("after-actual").isEqualTo("after-expected").perform();
            }
        }

        // assert-justified: programmatic TestNG fixture; outer test asserts passed/config-failure counts.
        @Test(priority = 1)
        public void first() {
        }

        @Test(priority = 2)
        public void second() {
            if (!isProgrammaticRun()) {
                return;
            }
            Assert.assertNull(ValidationsHelper.getVerificationErrorToForceFail());
        }
    }

    public static class BeforeMethodSoftFailureAndThrowFixture {
        @BeforeMethod
        public void setup(ITestResult result) {
            if (!isProgrammaticRun()) {
                return;
            }
            SHAFT.Validations.verifyThat().object("setup-actual").isEqualTo("setup-expected").perform();
            throw new IllegalStateException("beforeMethod boom");
        }

        // assert-justified: programmatic TestNG fixture; outer test asserts original setup exception is preserved.
        @Test
        public void skippedBecauseSetupThrew() {
        }
    }

    public static class SuiteAndClassAfterSoftFailureFixture {
        // assert-justified: programmatic TestNG fixture; outer test asserts @AfterClass/@AfterSuite config failures.
        @Test
        public void passes() {
        }

        @AfterClass(alwaysRun = true)
        public void afterClass() {
            if (!isProgrammaticRun()) {
                return;
            }
            SHAFT.Validations.verifyThat().object("afterClass-actual").isEqualTo("afterClass-expected").perform();
        }

        @AfterSuite(alwaysRun = true)
        public void afterSuite() {
            if (!isProgrammaticRun()) {
                return;
            }
            SHAFT.Validations.verifyThat().object("afterSuite-actual").isEqualTo("afterSuite-expected").perform();
        }
    }

    public static class BeforeSuiteSoftFailureFixture {
        @BeforeSuite(alwaysRun = true)
        public void beforeSuite() {
            if (!isProgrammaticRun()) {
                return;
            }
            SHAFT.Validations.verifyThat().object("beforeSuite-actual").isEqualTo("beforeSuite-expected").perform();
        }

        // assert-justified: programmatic TestNG fixture; outer test asserts @BeforeSuite config failure.
        @Test
        public void testBody() {
        }
    }

    public static class BeforeClassSoftFailureFixture {
        @BeforeClass(alwaysRun = true)
        public void beforeClass() {
            if (!isProgrammaticRun()) {
                return;
            }
            SHAFT.Validations.verifyThat().object("beforeClass-actual").isEqualTo("beforeClass-expected").perform();
        }

        // assert-justified: programmatic TestNG fixture; outer test asserts @BeforeClass config failure.
        @Test
        public void testBody() {
        }
    }
}
