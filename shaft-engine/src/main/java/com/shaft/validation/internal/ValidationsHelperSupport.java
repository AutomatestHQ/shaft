package com.shaft.validation.internal;

import com.shaft.gui.browser.BrowserActions;
import com.shaft.tools.internal.support.JavaHelper;
import com.shaft.tools.io.ReportManager;
import com.shaft.tools.io.internal.AssertionEvidenceReporter;
import com.shaft.tools.io.internal.FlakeProfiler;
import com.shaft.tools.io.internal.ReportManagerHelper;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * Package-private assertion formatting and trace/attachment metadata helpers extracted from
 * {@link ValidationsHelper}.
 */
final class ValidationsHelperSupport {
    private static final String[] FRAMEWORK_PACKAGES = {
            "org.testng", "java.", "jdk.", "com.shaft.validation.internal",
            "com.shaft.validation", "com.shaft.tools", "com.shaft.driver", "com.shaft.gui"
    };
    private static final String[] GENERIC_TLDS = {"com", "org", "net", "java", "jdk"};

    private ValidationsHelperSupport() {
    }

    static String formatAssertionErrorWithAutoDetectedPackage(AssertionError error) {
        if (error == null) {
            return null;
        }
        for (StackTraceElement element : error.getStackTrace()) {
            String formatted = tryFormatStackElement(error, element);
            if (formatted != null) {
                return formatted;
            }
        }
        return null;
    }

    private static String tryFormatStackElement(AssertionError error, StackTraceElement element) {
        String className = element.getClassName();
        if (isFrameworkClass(className) || element.getLineNumber() <= 0) {
            return null;
        }
        int lastDotIndex = className.lastIndexOf('.');
        if (lastDotIndex <= 0) {
            return null;
        }
        String packageName = className.substring(0, lastDotIndex);
        String formatted = AssertionFailureFormatter.formatFailureWithStackTrace(error, packageName);
        if (formatted != null) {
            return formatted;
        }
        String firstSegment = packageName.split("\\.", 2)[0];
        String[] patterns = isGenericTld(firstSegment)
                ? new String[]{"tests", "test"}
                : new String[]{firstSegment, "tests", "test"};
        for (String pattern : patterns) {
            formatted = AssertionFailureFormatter.formatFailureWithStackTrace(error, pattern);
            if (formatted != null) {
                return formatted;
            }
        }
        return null;
    }

    private static boolean isFrameworkClass(String className) {
        for (String prefix : FRAMEWORK_PACKAGES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isGenericTld(String segment) {
        for (String tld : GENERIC_TLDS) {
            if (segment.equals(tld)) {
                return true;
            }
        }
        return false;
    }

    static void prepareTestDataAttachments(Object expected, Object actual, List<List<Object>> attachments) {
        attachments.add(Arrays.asList("Validation Test Data", "Expected Value", String.valueOf(expected)));
        attachments.add(Arrays.asList("Validation Test Data", "Actual Value", String.valueOf(actual)));
        ReportManager.logDiscrete("Expected and Actual values are attached.");
    }

    static void attachEvidenceCard(
            String validationCategoryString,
            boolean validationState,
            Object expected,
            Object actual,
            List<List<Object>> attachments) {
        String evidenceCard = AssertionEvidenceReporter.renderCard(
                validationCategoryString, validationState, expected, actual);
        if (!evidenceCard.isBlank()) {
            attachments.add(0, Arrays.asList("Assertion evidence", "assertion-evidence.html", evidenceCard));
        }
    }

    static void attachEvidenceWithProfiling(String validationCategoryString, List<List<Object>> attachments) {
        long profilerAttachmentStart = !attachments.isEmpty() && FlakeProfiler.isEnabled() ? System.nanoTime() : 0L;
        ReportManagerHelper.attach(attachments);
        if (profilerAttachmentStart != 0L) {
            FlakeProfiler.recordEvidenceCapture("report attachment", validationCategoryString,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - profilerAttachmentStart));
        }
    }

    static Map<String, String> traceMetadata(
            com.shaft.tools.io.internal.CheckpointType checkpointType,
            By locator,
            Object expected,
            Object actual) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("checkpointType", checkpointType.name().toLowerCase(Locale.ROOT));
        metadata.put("expected", truncateForTrace(expected));
        metadata.put("actual", truncateForTrace(actual));
        if (locator != null) {
            metadata.put("locator", JavaHelper.formatLocatorToString(locator));
        }
        return metadata;
    }

    private static String truncateForTrace(Object value) {
        String text = String.valueOf(value);
        return text.length() <= 500 ? text : text.substring(0, 500) + "… [truncated]";
    }

    static List<String> summarizeAttachments(List<List<Object>> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return List.of();
        }
        List<String> summaries = new ArrayList<>();
        for (List<Object> attachment : attachments) {
            if (attachment == null || attachment.isEmpty()) {
                continue;
            }
            String description = String.valueOf(attachment.getFirst());
            String name = attachment.size() > 1 ? String.valueOf(attachment.get(1)) : "";
            Object payload = attachment.size() > 2 ? attachment.get(2) : null;
            summaries.add(description + (name.isBlank() ? "" : " - " + name) + payloadSize(payload));
        }
        return summaries;
    }

    private static final Map<String, BiFunction<ValidationsHelper, WebDriver, String>> BROWSER_ATTRIBUTE_READERS =
            Map.ofEntries(
                    Map.entry("currenturl", (h, d) -> new BrowserActions(d, true).getCurrentURL()),
                    Map.entry("pageurl", (h, d) -> new BrowserActions(d, true).getCurrentURL()),
                    Map.entry("windowurl", (h, d) -> new BrowserActions(d, true).getCurrentURL()),
                    Map.entry("url", (h, d) -> new BrowserActions(d, true).getCurrentURL()),
                    Map.entry("pagesource", (h, d) -> new BrowserActions(d, true).getPageSource()),
                    Map.entry("windowsource", (h, d) -> new BrowserActions(d, true).getPageSource()),
                    Map.entry("source", (h, d) -> new BrowserActions(d, true).getPageSource()),
                    Map.entry("title", (h, d) -> new BrowserActions(d, true).getCurrentWindowTitle()),
                    Map.entry("windowtitle", (h, d) -> new BrowserActions(d, true).getCurrentWindowTitle()),
                    Map.entry("pagetitle", (h, d) -> new BrowserActions(d, true).getCurrentWindowTitle()),
                    Map.entry("alerttext", (h, d) -> new BrowserActions(d, true).getAlertText()),
                    Map.entry("alert", (h, d) -> new BrowserActions(d, true).getAlertText()),
                    Map.entry("dialogtext", (h, d) -> new BrowserActions(d, true).getAlertText()),
                    Map.entry("text", ValidationsHelper::getPageText),
                    Map.entry("pagetext", ValidationsHelper::getPageText),
                    Map.entry("windowtext", ValidationsHelper::getPageText),
                    Map.entry("textdirection", ValidationsHelper::getPageTextDirection),
                    Map.entry("pagedirection", ValidationsHelper::getPageTextDirection),
                    Map.entry("windowdirection", ValidationsHelper::getPageTextDirection),
                    Map.entry("textalignment", ValidationsHelper::getPageTextAlignmentDirection),
                    Map.entry("pagealignment", ValidationsHelper::getPageTextAlignmentDirection),
                    Map.entry("windowalignment", ValidationsHelper::getPageTextAlignmentDirection),
                    Map.entry("textorientation", ValidationsHelper::getPageTextOrientationDirection),
                    Map.entry("pageorientation", ValidationsHelper::getPageTextOrientationDirection),
                    Map.entry("windoworientation", ValidationsHelper::getPageTextOrientationDirection),
                    Map.entry("textdisplaystyle", ValidationsHelper::getPageTextDisplayStyleDirection),
                    Map.entry("pagedisplaystyle", ValidationsHelper::getPageTextDisplayStyleDirection),
                    Map.entry("windowdisplaystyle", ValidationsHelper::getPageTextDisplayStyleDirection),
                    Map.entry("windowhandle", (h, d) -> new BrowserActions(d, true).getWindowHandle()),
                    Map.entry("pagehandle", (h, d) -> new BrowserActions(d, true).getWindowHandle()),
                    Map.entry("pagehndle", (h, d) -> new BrowserActions(d, true).getWindowHandle()),
                    Map.entry("handle", (h, d) -> new BrowserActions(d, true).getWindowHandle()),
                    Map.entry("windowposition", (h, d) -> new BrowserActions(d, true).getWindowPosition()),
                    Map.entry("pageposition", (h, d) -> new BrowserActions(d, true).getWindowPosition()),
                    Map.entry("position", (h, d) -> new BrowserActions(d, true).getWindowPosition()),
                    Map.entry("windowsize", (h, d) -> new BrowserActions(d, true).getWindowSize()),
                    Map.entry("pagesize", (h, d) -> new BrowserActions(d, true).getWindowSize()),
                    Map.entry("size", (h, d) -> new BrowserActions(d, true).getWindowSize()),
                    Map.entry("browsingcontextcount", (h, d) -> String.valueOf(d.getWindowHandles().size())),
                    Map.entry("windowcount", (h, d) -> String.valueOf(d.getWindowHandles().size())),
                    Map.entry("pagecount", (h, d) -> String.valueOf(d.getWindowHandles().size())));

    static String readBrowserAttribute(ValidationsHelper helper, WebDriver driver, String attribute) {
        BiFunction<ValidationsHelper, WebDriver, String> reader =
                BROWSER_ATTRIBUTE_READERS.get(attribute.toLowerCase(Locale.ROOT));
        return reader == null ? "" : reader.apply(helper, driver);
    }

    private static String payloadSize(Object payload) {
        if (payload instanceof byte[] bytes) {
            return " (" + bytes.length + " bytes)";
        }
        if (payload instanceof CharSequence text) {
            return " (" + text.length() + " chars)";
        }
        return "";
    }
}
