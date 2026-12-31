package com.shaft.test.unittests;

import com.shaft.tools.io.internal.CheckpointStatus;
import com.shaft.tools.io.internal.FailureReporter;
import com.shaft.tools.io.internal.ReportManagerHelper;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/**
 * Unit tests for {@link FailureReporter}.
 * Verifies the static utility methods {@code getRootCause()} and {@code fail()}.
 */
public class FailureReporterUnitTest {

    // ─── getRootCause ─────────────────────────────────────────────────────────

    @Test(description = "getRootCause: simple exception returns non-null, non-empty message")
    public void getRootCauseSimpleExceptionReturnsMessage() {
        Throwable cause = new IllegalArgumentException("bad input");
        String result = FailureReporter.getRootCause(cause);
        Assert.assertNotNull(result, "getRootCause must not return null");
        Assert.assertFalse(result.isBlank(), "getRootCause must not return blank string");
    }

    @Test(description = "getRootCause: result contains the exception class name")
    public void getRootCauseResultContainsClassName() {
        Throwable cause = new IllegalArgumentException("bad input");
        String result = FailureReporter.getRootCause(cause);
        Assert.assertTrue(result.contains("IllegalArgumentException"),
                "getRootCause result should contain the exception class name");
    }

    @Test(description = "getRootCause: result contains the exception message")
    public void getRootCauseResultContainsMessage() {
        Throwable cause = new RuntimeException("root message here");
        String result = FailureReporter.getRootCause(cause);
        Assert.assertTrue(result.contains("root message here"),
                "getRootCause result should contain the exception message");
    }

    @Test(description = "getRootCause: nested exception returns the root-cause message")
    public void getRootCauseNestedExceptionReturnsRootCauseMessage() {
        Throwable root = new IllegalStateException("the real cause");
        Throwable wrapper = new RuntimeException("wrapper", root);
        Throwable outer = new RuntimeException("outer", wrapper);
        String result = FailureReporter.getRootCause(outer);
        Assert.assertTrue(result.contains("the real cause"),
                "getRootCause should drill down to the innermost exception message");
        Assert.assertTrue(result.contains("IllegalStateException"),
                "getRootCause should include the root exception class name");
    }

    @Test(description = "getRootCause: exception with null message returns result with class name only")
    public void getRootCauseNullMessageExceptionReturnsClassNameOnly() {
        Throwable cause = new NullPointerException(); // message is null
        String result = FailureReporter.getRootCause(cause);
        Assert.assertNotNull(result, "getRootCause must not return null even when message is null");
        Assert.assertTrue(result.contains("NullPointerException"),
                "getRootCause with null message must still include the class name");
    }

    @Test(description = "getRootCause: result starts with ' Root cause: '")
    public void getRootCauseResultStartsWithExpectedPrefix() {
        Throwable cause = new Exception("test");
        String result = FailureReporter.getRootCause(cause);
        Assert.assertTrue(result.startsWith(" Root cause: "),
                "getRootCause result should start with ' Root cause: '");
    }

    // ─── fail(String) ─────────────────────────────────────────────────────────

    @Test(description = "fail(message): throws RuntimeException for regular message")
    public void failWithRegularMessageThrowsRuntimeException() {
        try {
            FailureReporter.fail("something went wrong");
            Assert.fail("Expected RuntimeException to be thrown");
        } catch (RuntimeException e) {
            Assert.assertTrue(e.getMessage().contains("something went wrong"),
                    "RuntimeException message should contain the original message");
        }
    }

    @Test(description = "fail(message): message containing 'assert' still throws RuntimeException — kind is explicit, never text-inferred")
    public void failWithAssertWordingStillThrowsRuntimeException() {
        try {
            FailureReporter.fail("assertion failed for element");
            Assert.fail("Expected RuntimeException to be thrown");
        } catch (RuntimeException e) {
            Assert.assertTrue(e.getMessage().contains("assertion failed"),
                    "RuntimeException message should contain the original message");
        }
    }

    // ─── failAssertion(String) ────────────────────────────────────────────────

    @Test(description = "failAssertion(message): throws AssertionError regardless of message wording")
    public void failAssertionThrowsAssertionError() {
        try {
            FailureReporter.failAssertion("expected value did not match");
            Assert.fail("Expected AssertionError to be thrown");
        } catch (AssertionError e) {
            Assert.assertTrue(e.getMessage().contains("expected value did not match"),
                    "AssertionError message should contain the original message");
        }
    }

    // ─── fail(Class<?>, String, Throwable) ────────────────────────────────────

    @Test(description = "fail(class, message, throwable): throws RuntimeException for regular message")
    public void failWithClassMessageAndThrowableThrowsRuntimeException() {
        Throwable rootCause = new IllegalStateException("root cause");
        try {
            FailureReporter.fail(FailureReporterUnitTest.class, "something went wrong", rootCause);
            Assert.fail("Expected RuntimeException to be thrown");
        } catch (RuntimeException e) {
            Assert.assertNotNull(e.getMessage(), "RuntimeException must carry a message");
        }
    }

    @Test(description = "fail(class, message, throwable): the attachment is named after the calling method")
    public void attachmentShouldBeNamedAfterTheCallingMethod() {
        Assert.assertEquals(attachmentTitles(FailureReporterUnitTest::openMissingReport),
                List.of("Failure reporter unit test - Open missing report"));
    }

    @Test(description = "fail(class, message, throwable): a failure inside a constructor is reported")
    public void failureInsideAConstructorShouldBeReported() {
        Assert.assertEquals(attachmentTitles(MissingReport::new), List.of("Failure reporter unit test - Init"));
    }

    @Test(description = "fail(null, message, throwable): the failure is reported without a class name")
    public void failureWithoutAClassShouldBeReported() {
        Assert.assertEquals(attachmentTitles(() -> openReport(null)), List.of("Open report"));
    }

    @Test(description = "fail(class, message, throwable): a caller is not skipped because of its name")
    public void attachmentShouldBeNamedAfterACallerWhoseNameLooksInternal() {
        Assert.assertEquals(attachmentTitles(FailureReporterUnitTest::failToOpenReport),
                List.of("Failure reporter unit test - Fail to open report"));
        Assert.assertEquals(attachmentTitles(FailureReporterUnitTest::getStackTrace),
                List.of("Failure reporter unit test - Get stack trace"));
    }

    @Test(description = "fail(class, message, throwable): a failure wrapper and a lambda are named after the method they are in")
    public void attachmentShouldBeNamedAfterTheMethodBehindAWrapperOrALambda() {
        Assert.assertEquals(attachmentTitles(FailureReporterUnitTest::closeReport),
                List.of("Failure reporter unit test - Close report"));
        Assert.assertEquals(attachmentTitles(FailureReporterUnitTest::createRemoteSession),
                List.of("Failure reporter unit test - Create remote session"));
        Assert.assertEquals(attachmentTitles(FailureReporterUnitTest::readEveryReport),
                List.of("Failure reporter unit test - Read every report"));
    }

    private static List<String> attachmentTitles(Assert.ThrowingRunnable failingAction) {
        List<String> titles = new ArrayList<>();
        try (MockedStatic<ReportManagerHelper> report = Mockito.mockStatic(ReportManagerHelper.class)) {
            report.when(() -> ReportManagerHelper.log(anyString(), anyList(), eq(CheckpointStatus.FAIL)))
                    .thenAnswer(call -> titles.add(call.<List<List<Object>>>getArgument(1).getFirst().getFirst().toString()));
            Assert.assertThrows(RuntimeException.class, failingAction);
        }
        return titles;
    }

    private static void openMissingReport() {
        FailureReporter.fail(FailureReporterUnitTest.class, "missing report", new IllegalStateException("not found"));
    }

    private static void openReport(Class<?> source) {
        FailureReporter.fail(source, "missing report", new IllegalStateException("not found"));
    }

    private static void failToOpenReport() {
        FailureReporter.fail(FailureReporterUnitTest.class, "missing report", new IllegalStateException("not found"));
    }

    private static void getStackTrace() {
        FailureReporter.fail(FailureReporterUnitTest.class, "missing report", new IllegalStateException("not found"));
    }

    private static void closeReport() {
        failAction();
    }

    private static void createRemoteSession() {
        failRemoteWebDriverInitialization();
    }

    private static void failRemoteWebDriverInitialization() {
        failAction();
    }

    private static void failAction() {
        FailureReporter.fail(FailureReporterUnitTest.class, "missing report", new IllegalStateException("not found"));
    }

    private static void readEveryReport() {
        List.of("report").forEach(report -> failAction());
    }

    private static class MissingReport {
        MissingReport() {
            FailureReporter.fail(FailureReporterUnitTest.class, "missing report", new IllegalStateException("not found"));
        }
    }

    @Test(description = "fail(class, message with assert, throwable): throws RuntimeException — kind is explicit, never text-inferred")
    public void failWithClassAndAssertWordingThrowsRuntimeException() {
        Throwable rootCause = new RuntimeException("inner");
        try {
            FailureReporter.fail(FailureReporterUnitTest.class, "assertion failed here", rootCause);
            Assert.fail("Expected RuntimeException to be thrown");
        } catch (RuntimeException e) {
            Assert.assertNotNull(e.getMessage());
        }
    }
}
