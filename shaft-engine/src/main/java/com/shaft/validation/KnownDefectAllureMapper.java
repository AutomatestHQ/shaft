package com.shaft.validation;

import io.qameta.allure.Allure;

/**
 * Maps known-defect states onto Allure labels without attaching page source.
 */
final class KnownDefectAllureMapper {
    private KnownDefectAllureMapper() {
        throw new IllegalStateException("Utility class");
    }

    static void attach(String defectId, KnownDefectResult result) {
        try {
            Allure.label("knownDefectId", defectId == null ? "" : defectId);
            Allure.label("knownDefectState", result == null ? "" : result.name());
        } catch (RuntimeException ignored) {
            // Allure may be absent in hermetic unit tests.
        }
    }
}
