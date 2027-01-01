package com.shaft.dashboard.reporting;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Reflection-backed {@link AllureReportGenerator} SPI provider that bridges to
 * {@code com.shaft.driver.SHAFT$Report#generateAllureReport(Path)} whenever {@code shaft-engine}
 * is present on the runtime classpath, while keeping zero compile/runtime coupling for the slim
 * standalone {@code shaft-dashboard} JAR (#8874).
 */
public final class ShaftReflectiveAllureReportGenerator implements AllureReportGenerator {

    private static final String REPORT_CLASS = "com.shaft.driver.SHAFT$Report";

    /** Public no-arg constructor required by {@link java.util.ServiceLoader}. */
    public ShaftReflectiveAllureReportGenerator() {
    }

    @Override
    public boolean isAvailable() {
        return resolveGenerateMethod() != null;
    }

    @Override
    public Path generate(Path stagedResultsDir, Path outputDirectory, boolean singleFile) throws IOException {
        Method method = resolveGenerateMethod();
        if (method == null) {
            throw new IOException("SHAFT.Report.generateAllureReport(Path) is not on the classpath");
        }
        String prevSingle = System.getProperty("allure.singleFile");
        String prevOpen = System.getProperty("allure.automaticallyOpen");
        System.setProperty("allure.singleFile", String.valueOf(singleFile));
        System.setProperty("allure.automaticallyOpen", "false");
        try {
            Object raw = method.invoke(null, stagedResultsDir);
            if (!(raw instanceof Path generated) || !Files.isRegularFile(generated)) {
                throw new IOException("SHAFT.Report.generateAllureReport produced no report file");
            }
            Path normalizedOut = outputDirectory.toAbsolutePath().normalize();
            Files.createDirectories(normalizedOut);
            Path dest = normalizedOut.resolve("index.html");
            if (!generated.toAbsolutePath().normalize().equals(dest)) {
                Files.copy(generated, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            return dest;
        } catch (IllegalAccessException e) {
            throw new IOException("Unable to invoke SHAFT.Report.generateAllureReport", e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IOException("SHAFT.Report.generateAllureReport failed: " + cause.getMessage(), cause);
        } finally {
            restoreProp("allure.singleFile", prevSingle);
            restoreProp("allure.automaticallyOpen", prevOpen);
        }
    }

    private static @Nullable Method resolveGenerateMethod() {
        try {
            Class<?> reportCls = Class.forName(
                    REPORT_CLASS, false, ShaftReflectiveAllureReportGenerator.class.getClassLoader());
            return reportCls.getMethod("generateAllureReport", Path.class);
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
            return null;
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
