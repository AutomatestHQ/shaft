package com.shaft.validation;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Non-blocking four-state known-defect flip assertions. Failures are recorded rather than
 * thrown so Allure and execution summaries can surface {@link KnownDefectResult#DEFECT_FIXED}.
 */
public final class KnownDefectAssertions {
    private static final ThreadLocal<AtomicReference<KnownDefectResult>> LAST =
            ThreadLocal.withInitial(AtomicReference::new);

    /**
     * Evaluates a boolean condition against an expected-defect flag.
     *
     * @param conditionMet whether the product assertion currently holds
     * @param defectExpected whether a known defect is expected to make the condition fail
     * @param defectId stable defect identifier recorded in Allure metadata
     * @return the four-state result
     */
    public KnownDefectResult evaluate(boolean conditionMet, boolean defectExpected, String defectId) {
        Objects.requireNonNull(defectId, "defectId");
        KnownDefectResult result;
        if (conditionMet && !defectExpected) {
            result = KnownDefectResult.PASS;
        } else if (!conditionMet && defectExpected) {
            result = KnownDefectResult.KNOWN_DEFECT;
        } else if (conditionMet) {
            result = KnownDefectResult.DEFECT_FIXED;
        } else {
            result = KnownDefectResult.FAIL;
        }
        LAST.get().set(result);
        KnownDefectAllureMapper.attach(defectId, result);
        return result;
    }

    /**
     * Returns the most recent known-defect result recorded on this thread.
     *
     * @return the most recent result on this thread, or {@code null} when none was recorded
     */
    public static KnownDefectResult lastResult() {
        return LAST.get().get();
    }

    /** Clears the thread-local last result. Visible for tests. */
    public static void resetForTests() {
        LAST.remove();
    }

    /**
     * Builds Allure metadata for a known-defect result.
     *
     * @param defectId stable defect identifier
     * @param result four-state outcome
     * @return Allure-safe metadata map with no DOM or locator text
     */
    public static Map<String, String> allureMetadata(String defectId, KnownDefectResult result) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("knownDefectId", defectId == null ? "" : defectId);
        metadata.put("knownDefectState", result == null ? "" : result.name());
        return metadata;
    }
}
