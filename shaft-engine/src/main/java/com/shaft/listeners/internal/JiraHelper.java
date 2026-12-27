package com.shaft.listeners.internal;

import com.shaft.properties.internal.Properties;
import com.shaft.tools.internal.tms.XrayIntegrationHelper;
import com.shaft.tools.io.internal.ReportManagerHelper;
import com.shaft.tools.io.internal.FailureTraceReporter;
import io.qameta.allure.*;
import org.testng.IInvokedMethod;
import org.testng.ITestNGMethod;
import org.testng.ITestResult;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.List;

import static com.shaft.tools.internal.tms.XrayIntegrationHelper.createIssue;
import static com.shaft.tools.internal.tms.XrayIntegrationHelper.link2Tickets;

public class JiraHelper {
    public static void reportExecutionStatusToJira() {
        if (Properties.jira.isEnabled() && Properties.jira.reportTestCasesExecution()) {
            try {
                var reportPath = Properties.jira.reportPath();
                if (reportPath.contains("testng-results.xml")) {
                    XrayIntegrationHelper.importTestNGResults(reportPath);
                } else if (reportPath.contains("cucumber.json")) {
                    XrayIntegrationHelper.importCucumberResults(reportPath);
                } else if (reportPath.endsWith(".xml") || reportPath.contains("junit")) {
                    XrayIntegrationHelper.importJunitResults(reportPath);
                }

                XrayIntegrationHelper.renameTestExecutionSuit(Properties.jira.executionName(),
                        Properties.jira.executionDescription());

            } catch (Exception e) {
                ReportManagerHelper.logDiscrete(e);
            }
        }
    }

    /**
     * The method is to update testng-results.xml with the required data to integrate with xray plugin
     * The Method uses Epic, Feature, Story and Test allure annotations' values.
     *
     * @see Allure
     */
    public static void prepareTestResultAttributes(IInvokedMethod method, ITestResult testResult) {
        if (method.isTestMethod()) {
            Method javaMethod = javaMethod(method);
            if (javaMethod == null) {
                return;
            }
            if (annotationPresent(method, Feature.class))
                testResult.setAttribute("requirement", javaMethod.getAnnotation(Feature.class).value());
            if (annotationPresent(method, Epic.class))
                testResult.setAttribute("requirement", javaMethod.getAnnotation(Epic.class).value());
            if (annotationPresent(method, Story.class))
                testResult.setAttribute("requirement", javaMethod.getAnnotation(Story.class).value());
            if (annotationPresent(method, TmsLink.class))
                testResult.setAttribute("test", javaMethod.getAnnotation(TmsLink.class).value());
            //TO-DO: testResult.setAttribute("labels", method.getTestMethod().getConstructorOrMethod().getMethod().getAnnotation().labels());
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean annotationPresent(IInvokedMethod method, Class<?> clazz) {
        Method javaMethod = javaMethod(method);
        return javaMethod != null && javaMethod.isAnnotationPresent((Class<? extends Annotation>) clazz);
    }

    private static @org.jspecify.annotations.Nullable Method javaMethod(IInvokedMethod method) {
        if (method.getTestMethod() == null || method.getTestMethod().getConstructorOrMethod() == null) {
            return null;
        }
        return method.getTestMethod().getConstructorOrMethod().getMethod();
    }

    private static @org.jspecify.annotations.Nullable Method javaMethod(@org.jspecify.annotations.Nullable ITestNGMethod method) {
        if (method == null || method.getConstructorOrMethod() == null) {
            return null;
        }
        return method.getConstructorOrMethod().getMethod();
    }

    /**
     * is called in afterInvocation() to report bugs in case of failure and if the integration is enabled
     */
    public static void reportBugsToJIRA(List<String> attachments, String logText, ITestResult iTestResult, ITestNGMethod iTestNGMethod) {
        if (!iTestResult.isSuccess()
                && Properties.jira.isEnabled()
                && Properties.jira.reportBugs()) {
            String bugID = createIssue(attachments, ReportManagerHelper.getTestMethodName(),
                    FailureTraceReporter.redactInvocationText(logText));
            Method javaMethod = javaMethod(iTestNGMethod);
            if (bugID != null
                    && iTestNGMethod != null && iTestNGMethod.isTest() && javaMethod != null && javaMethod.isAnnotationPresent(TmsLink.class))
                link2Tickets(bugID, javaMethod.getAnnotation(TmsLink.class).value());
        }
    }

    /**
     * Reports a failed runner-neutral test to Jira when bug reporting is enabled.
     *
     * @param attachments failed test attachments
     * @param logText execution log
     * @param info runner-neutral test metadata
     */
    public static void reportBugsToJIRA(List<String> attachments, String logText, TestExecutionInfo info) {
        if (info != null
                && info.throwable() != null
                && Properties.jira.isEnabled()
                && Properties.jira.reportBugs()) {
            String bugID = createIssue(attachments, ReportManagerHelper.getTestMethodName(),
                    FailureTraceReporter.redactInvocationText(logText));
            Method method = info.method();
            if (bugID != null && method != null) {
                TmsLink tmsLink = method.getAnnotation(TmsLink.class);
                if (tmsLink != null) {
                    link2Tickets(bugID, tmsLink.value());
                }
            }
        }
    }
}
