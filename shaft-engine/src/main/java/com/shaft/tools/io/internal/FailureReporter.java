package com.shaft.tools.io.internal;

import com.google.common.base.Throwables;
import com.shaft.tools.internal.support.JavaHelper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

public class FailureReporter {
    // helpers that only report a failure of the method that called them
    private static final Set<String> FAILURE_WRAPPERS = Set.of("failAction", "failRemoteWebDriverInitialization",
            "failShellAction", "failShellReadTimeout");

    public static void fail(Class<?> failedFileManager, String message, Throwable throwable) {
        String rootCause = getRootCause(throwable);

        String className = failedFileManager == null ? "" : failedFileManager.getName();
        if (!"com.shaft.gui.element.internal.ElementActionsHelper".equals(className)
                && !"com.shaft.gui.browser.internal.BrowserActionsHelper".equals(className)) {
            String title = JavaHelper.convertToSentenceCase(getFailedActionName());
            if (failedFileManager != null) {
                title = JavaHelper.convertToSentenceCase(failedFileManager.getSimpleName()) + " - " + title;
            }
            List<List<Object>> attachments = new ArrayList<>();
            List<Object> actualValueAttachment = Arrays.asList(title,
                    "Exception Stack Trace", ReportManagerHelper.formatStackTraceToLogEntry(throwable));
            attachments.add(actualValueAttachment);
            ReportManagerHelper.log(message + rootCause, attachments, CheckpointStatus.FAIL);
        }
        throw new RuntimeException(message + rootCause, throwable);
    }

    // the first caller that is neither this class nor a failure wrapper; a lambda is named after the method it was written in
    private static String getFailedActionName() {
        return StackWalker.getInstance().walk(frames -> frames
                .filter(frame -> !FailureReporter.class.getName().equals(frame.getClassName()))
                .map(frame -> frame.getMethodName().replaceFirst("^lambda\\$(.+)\\$\\d+$", "$1"))
                .filter(methodName -> !FAILURE_WRAPPERS.contains(methodName))
                .findFirst().orElse("fail"));
    }

    public static void fail(String message) {
        ReportManagerHelper.log(message, null, CheckpointStatus.FAIL);
        throw new RuntimeException(message);
    }

    /**
     * Reports a failed assertion checkpoint and throws an {@link AssertionError} so test
     * runners classify it as a test failure rather than an execution error. Use this for
     * assertion outcomes; use {@link #fail(String)} for execution failures — the exception
     * type is never inferred from the message text.
     *
     * @param message the assertion failure message
     */
    public static void failAssertion(String message) {
        ReportManagerHelper.log(message, null, CheckpointStatus.FAIL);
        throw new AssertionError(message);
    }

    public static String getRootCause(Throwable throwable) {
        var rootCause = Throwables.getRootCause(throwable);
        var rootCauseMessage = rootCause.getLocalizedMessage();
        if (rootCauseMessage != null)
            return " Root cause: \"" + rootCause.getClass().getName() + ": " + rootCauseMessage.split("\n", 2)[0] + "\"";
        return " Root cause: \"" + rootCause.getClass().getName() + "\"";
    }
}
