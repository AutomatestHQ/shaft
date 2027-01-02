package com.shaft.tools.io.internal;

import com.shaft.properties.internal.Properties;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

public class ProgressBarLoggerCoverageUnitTest {

    @AfterMethod(alwaysRun = true)
    public void cleanup() {
        Properties.clearForCurrentThread();
        System.clearProperty("cucumber.ansi-colors.disabled");
        Thread.interrupted();
    }

    @Test
    public void shouldUseAnsiColorsWhenCucumberAnsiDisabledShouldReturnFalse() {
        System.setProperty("cucumber.ansi-colors.disabled", "true");

        Assert.assertFalse(ProgressBarLogger.shouldUseAnsiColors());
    }

    @Test
    public void shouldUseAnsiColorsWhenNotDisabledShouldMatchConsoleAvailability() {
        System.setProperty("cucumber.ansi-colors.disabled", "false");

        Assert.assertEquals(ProgressBarLogger.shouldUseAnsiColors(), System.console() != null);
    }

    @Test
    public void progressAnsiColorShouldUseCaliberProgressAccent() {
        Assert.assertEquals(ProgressBarLogger.progressAnsiColor(), "\u001b[36;1m");
        Assert.assertFalse(ProgressBarLogger.progressAnsiColor().contains("[31"));
    }

    @Test
    public void constructorTaskAndCloseShouldCoverNormalProgressPath() {
        ProgressBarLogger logger = new ProgressBarLogger("normal-progress-path", 1);
        try {
            logger.task.run();
            Assert.assertNotNull(logger.pb);
        } finally {
            logger.close();
        }
    }

    @Test
    public void constructorTaskAndCloseShouldCoverInterruptedProgressPath() {
        ProgressBarLogger logger = new ProgressBarLogger("interrupted-progress-path", 2);
        logger.close();

        Thread.currentThread().interrupt();
        logger.task.run();
        Assert.assertNotNull(logger.pb);
    }

    @Test
    public void defaultConstructorShouldInitializeAndClose() {
        ProgressBarLogger logger = new ProgressBarLogger("default-constructor-coverage");
        logger.close();
    }

    @Test
    public void adaptiveProgressRendererShouldEmitDec2026AndKeepFixedPercentageColumnWidth() {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        java.io.PrintStream out = new java.io.PrintStream(buffer, true, java.nio.charset.StandardCharsets.UTF_8);
        AdaptiveProgressRenderer.TerminalEnvironment env = new AdaptiveProgressRenderer.TerminalEnvironment(
                true, "xterm-ghostty", null, null, null, false, 100, java.nio.charset.StandardCharsets.UTF_8);
        AdaptiveProgressRenderer renderer = new AdaptiveProgressRenderer(
                "Caliber progress", "tty", "modern", 76, env, out, (lvl, msg) -> {});

        String frame5 = renderer.formatTtyFrame(5_000L, 100, 1);
        String frame10 = renderer.formatTtyFrame(10_000L, 100, 2);
        String frame99 = renderer.formatTtyFrame(99_000L, 100, 3);
        Assert.assertTrue(frame5.contains("  5%"), frame5);
        Assert.assertTrue(frame10.contains(" 10%"), frame10);
        Assert.assertTrue(frame99.contains(" 99%"), frame99);

        renderer.renderTick(10_000L, 100, 2);
        String emitted = buffer.toString(java.nio.charset.StandardCharsets.UTF_8);
        Assert.assertTrue(emitted.startsWith(CaliberTerminalTheme.DEC_SYNC_START), emitted);
        Assert.assertTrue(emitted.endsWith(CaliberTerminalTheme.DEC_SYNC_END), emitted);
    }
}
