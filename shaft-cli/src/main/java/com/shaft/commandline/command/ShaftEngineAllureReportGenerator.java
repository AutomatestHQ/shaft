package com.shaft.commandline.command;

import com.shaft.dashboard.reporting.AllureReportGenerator;
import com.shaft.driver.SHAFT;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * {@link java.util.ServiceLoader} bridge wiring {@link SHAFT.Report#generateAllureReport(Path)} into
 * {@code shaft-dashboard}'s slim {@link AllureReportGenerator} SPI when running via {@code shaft-cli} (#8874).
 */
public final class ShaftEngineAllureReportGenerator implements AllureReportGenerator {

    /** Public no-arg constructor required by {@link java.util.ServiceLoader}. */
    public ShaftEngineAllureReportGenerator() {
    }

    @Override
    public int priority() {
        return 10;
    }

    @Override
    public Path generate(Path stagedResultsDir, Path outputDirectory, boolean singleFile) throws IOException {
        String prevSingle = System.getProperty("allure.singleFile");
        String prevOpen = System.getProperty("allure.automaticallyOpen");
        System.setProperty("allure.singleFile", String.valueOf(singleFile));
        System.setProperty("allure.automaticallyOpen", "false");
        try {
            Path generated = SHAFT.Report.generateAllureReport(stagedResultsDir);
            if (generated == null || !Files.isRegularFile(generated)) {
                throw new IOException("SHAFT.Report.generateAllureReport produced no report file");
            }
            Path normalizedOut = outputDirectory.toAbsolutePath().normalize();
            Files.createDirectories(normalizedOut);
            Path dest = normalizedOut.resolve("index.html");
            if (!generated.toAbsolutePath().normalize().equals(dest)) {
                Files.copy(generated, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            return dest;
        } finally {
            restoreProp("allure.singleFile", prevSingle);
            restoreProp("allure.automaticallyOpen", prevOpen);
        }
    }

    private static void restoreProp(String key, @Nullable String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }
}
