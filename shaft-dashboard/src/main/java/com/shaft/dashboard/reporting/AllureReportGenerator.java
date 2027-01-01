package com.shaft.dashboard.reporting;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Optional {@link java.util.ServiceLoader} SPI for generating an Allure HTML report from a staged
 * {@code allure-results} directory without requiring {@code shaft-engine} on the slim dashboard classpath.
 */
public interface AllureReportGenerator {

    /**
     * Returns whether this generator can run in the current JVM environment.
     *
     * @return {@code true} if available
     */
    default boolean isAvailable() {
        return true;
    }

    /**
     * Selection priority when multiple {@link AllureReportGenerator} providers are available
     * (higher wins).
     *
     * @return priority score (default {@code 0})
     */
    default int priority() {
        return 0;
    }

    /**
     * Generates an Allure HTML report into {@code outputDirectory} from {@code stagedResultsDir}.
     *
     * @param stagedResultsDir directory containing staged Allure result files
     * @param outputDirectory  target directory where {@code index.html} should be written
     * @param singleFile       whether to produce a single-file HTML report
     * @return path to the generated HTML report file
     * @throws IOException if report generation fails
     */
    Path generate(Path stagedResultsDir, Path outputDirectory, boolean singleFile) throws IOException;
}
