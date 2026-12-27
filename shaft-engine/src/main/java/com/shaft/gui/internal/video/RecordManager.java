package com.shaft.gui.internal.video;

import com.shaft.properties.internal.Properties;
import com.shaft.tools.io.internal.RuntimeGuiBridge;
import com.shaft.gui.driver.MobileRecordingOptions;
import com.shaft.gui.mobile.internal.MobileRecordingState;
import com.shaft.tools.io.ReportManager;
import com.shaft.tools.io.internal.ReportManagerHelper;
import com.shaft.tools.io.internal.SingleFileArtifactGuardrails;
import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.android.AndroidStartScreenRecordingOptions;
import io.appium.java_client.ios.IOSDriver;
import io.appium.java_client.AppiumDriver;
import io.appium.java_client.ios.IOSStartScreenRecordingOptions;
import org.apache.commons.io.FileUtils;
import org.openqa.selenium.WebDriver;
import com.shaft.gui.capabilities.internal.LiveSessionSupport;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Orchestrates SHAFT video recording for desktop browsers and Appium native sessions.
 *
 * <p>Desktop recording is delegated through {@link DesktopVideoRecordingProvider}; Android and iOS recording remain
 * driver-native so mobile users do not need the optional desktop video implementation.</p>
 */
public class RecordManager {
    private static final String MISSING_DESKTOP_PROVIDER_MESSAGE = "Desktop video recording is enabled, but no provider "
            + "is available. Add io.github.shafthq:shaft-video to the test runtime dependencies.";
    private static final ThreadLocal<WebDriver> videoDriver = new ThreadLocal<>();
    private static final java.util.concurrent.atomic.AtomicBoolean providerVideoNoticeLogged =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static final ThreadLocal<Boolean> isRecordingStarted = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<String> lastSavedVideoPath = ThreadLocal.withInitial(() -> "");

    private RecordManager() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Starts Appium-native recording for mobile execution or falls back to desktop recording for local desktop drivers.
     *
     * @param driver the active WebDriver instance, or {@code null} to request desktop recording directly
     */
    @SuppressWarnings("SpellCheckingInspection")
    public static void startVideoRecording(WebDriver driver) {
        lastSavedVideoPath.remove();
        if (Properties.visuals.videoParamsRecordVideo()
                && !isRecordingStarted.get()
                && driver != null
                && RuntimeGuiBridge.isMobileNativeExecution()) {
            if (recordsOnProviderSide(Properties.platform.executionAddress())) {
                if (!providerVideoNoticeLogged.getAndSet(true)) {
                    ReportManager.logDiscrete("Skipping Appium screen recording: the cloud provider records the session "
                            + "video itself; use the provider session video (videoParams_recordVideo is local-Appium only).");
                }
                return;
            }
            videoDriver.set(driver);
            try {
                String scale = Properties.reporting == null ? "540:960" : Properties.reporting.mobileVideoScale();
                int bitrate = Properties.reporting == null ? 1_000_000 : Math.max(250_000, Properties.reporting.mobileVideoBitrate());
                if (driver instanceof AndroidDriver androidDriver) {
                    String size = SingleFileArtifactGuardrails.normalizeAndroidVideoSize(scale);
                    MobileRecordingState.start(androidDriver, MobileRecordingState.Owner.AUTOMATIC,
                            MobileRecordingOptions.MAX_RESULT_BYTES,
                            () -> androidDriver.startRecordingScreen(new AndroidStartScreenRecordingOptions()
                                    .withVideoSize(size).withBitRate(bitrate)
                                    .withTimeLimit(Duration.ofMinutes(30))));
                } else if (driver instanceof IOSDriver iosDriver) {
                    String iosScale = SingleFileArtifactGuardrails.normalizeIosVideoScale(scale);
                    MobileRecordingState.start(iosDriver, MobileRecordingState.Owner.AUTOMATIC,
                            MobileRecordingOptions.MAX_RESULT_BYTES,
                            () -> iosDriver.startRecordingScreen(new IOSStartScreenRecordingOptions()
                                    .withVideoType("libx264")
                                    .withVideoQuality(IOSStartScreenRecordingOptions.VideoQuality.MEDIUM)
                                    .withVideoScale(iosScale)
                                    .withTimeLimit(Duration.ofMinutes(30))));
                } else {
                    videoDriver.remove();
                    return;
                }
                ReportManager.logDiscrete("Started device screen recording.");
                isRecordingStarted.set(true);
            } catch (RuntimeException exception) {
                videoDriver.remove();
                ReportManager.logDiscrete("Could not start device screen recording.");
            }
        } else if (driver == null || shouldFallbackToDesktopRecorder(driver)) {
            startVideoRecording();
        }
    }

    /**
     * Cloud providers (BrowserStack, LambdaTest, Sauce Labs) record every session themselves and reject
     * Appium's {@code startRecordingScreen} (#6834).
     */
    static boolean recordsOnProviderSide(String executionAddress) {
        String address = executionAddress == null ? "" : executionAddress.toLowerCase(java.util.Locale.ROOT);
        return address.contains("browserstack") || address.contains("lambdatest") || address.contains("saucelabs");
    }

    private static boolean shouldFallbackToDesktopRecorder(WebDriver driver) {
        return driver != null
                && Properties.platform.executionAddress().equals("local")
                && !Properties.web.headlessExecution()
                && !LiveSessionSupport.isRemoteOrAppiumSession(driver);
    }

    /**
     * Starts desktop screen recording when video recording is enabled for local non-headless execution.
     *
     * @throws IllegalStateException when desktop recording is requested but no desktop provider is available
     */
    public static void startVideoRecording() {
        if (shouldRecordDesktop()) {
            DesktopVideoRecordingProvider provider = DesktopVideoRecordingProviderRegistry.findProvider()
                    .orElseThrow(() -> new IllegalStateException(MISSING_DESKTOP_PROVIDER_MESSAGE));
            if (!provider.isRecording()) {
                provider.startRecording();
            }
        }
    }

    private static boolean shouldRecordDesktop() {
        return Properties.visuals.videoParamsRecordVideo()
                && Properties.platform.executionAddress().equals("local")
                && !Properties.web.headlessExecution();
    }

    /**
     * Attaches an existing video recording file to the current report.
     *
     * @param pathToRecording path to the recording file; {@code null} is ignored
     */
    public static void attachVideoRecording(Path pathToRecording) {
        if (pathToRecording != null) {
            String testMethodName = ReportManagerHelper.getTestMethodName();
            try {
                if (Files.isRegularFile(pathToRecording)) {
                    if (!SingleFileArtifactGuardrails.shouldSuppressPassingVideo()) {
                        int maxMb = Properties.reporting == null ? 5 : Properties.reporting.singleFileMaxVideoMb();
                        SingleFileArtifactGuardrails.attachMediaWithSingleFileBudget("Video Recording", testMethodName, pathToRecording, maxMb);
                    }
                } else {
                    try (InputStream in = Files.newInputStream(pathToRecording)) {
                        ReportManagerHelper.attach("Video Recording", testMethodName, in);
                    }
                }
            } catch (IOException e) {
                ReportManagerHelper.logDiscrete(e);
            }
            com.shaft.tools.io.edl.MediaAcceptanceSidecar.write(pathToRecording, java.util.List.of());
            if (!com.shaft.tools.io.edl.MediaAcceptanceSidecar.ptsAccepted(pathToRecording, 30.0)) {
                ReportManager.logDiscrete("Video PTS sidecar failed the monotonicity gate.");
            }
            runOptionalFailureVideoPostProcess(pathToRecording, testMethodName);
        }
    }

    private static void runOptionalFailureVideoPostProcess(Path pathToRecording, String testMethodName) {
        if (!Boolean.getBoolean(FailureVideoEvidencePostProcessor.ENABLED_PROPERTY)
                || ReportManagerHelper.isCurrentTestPassed()) {
            return;
        }
        Path parent = pathToRecording.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            return;
        }
        try {
            new FailureVideoEvidencePostProcessor().processFailureVideo(
                    pathToRecording, parent, testMethodName, -1.0, null);
        } catch (IOException | RuntimeException e) {
            ReportManagerHelper.logDiscrete(e);
        }
    }

    /**
     * Stops the active recording, if any, and attaches it to the current report.
     */
    public static void attachVideoRecording() {
        lastSavedVideoPath.remove();
        InputStream recording = getVideoRecording();
        if (recording == null) return;
        try (InputStream stream = recording) {
            String saved = SingleFileArtifactGuardrails.saveAndAttachVideoStream(stream, ReportManagerHelper.getTestMethodName());
            if (!saved.isEmpty()) lastSavedVideoPath.set(saved);
        } catch (IOException e) {
            ReportManagerHelper.logDiscrete(e);
        }
    }

    /**
     * Stops the active recording (or reuses the recording materialized by {@link #attachVideoRecording()}) and returns its path.
     *
     * @return recording file path, or empty string when none is active or retained
     */
    public static String getVideoRecordingFilePath() {
        String saved = lastSavedVideoPath.get();
        if (saved != null && !saved.isEmpty()) {
            lastSavedVideoPath.remove();
            com.shaft.tools.io.edl.MediaAcceptanceSidecar.write(sidecarRecording(Path.of(saved)), java.util.List.of());
            return saved;
        }
        InputStream recording = getVideoRecording();
        if (recording == null) return "";
        try {
            String tempFilePath = "target/tempVideoFile/";
            FileUtils.copyInputStreamToFile(recording, new File(tempFilePath));
            com.shaft.tools.io.edl.MediaAcceptanceSidecar.write(sidecarRecording(Path.of(tempFilePath)), java.util.List.of());
            return tempFilePath;
        } catch (IOException e) {
            ReportManagerHelper.logDiscrete(e);
            return "";
        }
    }

    static Path sidecarRecording(Path written) {
        if (!Files.isDirectory(written)) {
            return written;
        }
        try (var files = Files.list(written)) {
            return files.filter(Files::isRegularFile).findFirst().orElse(written);
        } catch (IOException ignored) {
            return written;
        }
    }

    /**
     * Stops the active desktop or Appium-native recording and returns its bytes.
     *
     * @return an input stream for the recording, or {@code null} when no recording is active or available
     */
    public static InputStream getVideoRecording() {
        InputStream desktopRecording = getDesktopVideoRecording();
        if (desktopRecording != null) {
            return desktopRecording;
        }

        InputStream inputStream = null;
        if (videoDriver.get() != null) {
            WebDriver activeDriver = videoDriver.get();
            boolean retainAutomaticOwnership = false;
            try {
                if (activeDriver instanceof AndroidDriver androidDriver) {
                    inputStream = new ByteArrayInputStream(MobileRecordingState.stop(androidDriver,
                            MobileRecordingState.Owner.AUTOMATIC, androidDriver::stopRecordingScreen));
                } else if (activeDriver instanceof IOSDriver iosDriver) {
                    inputStream = new ByteArrayInputStream(MobileRecordingState.stop(iosDriver,
                            MobileRecordingState.Owner.AUTOMATIC, iosDriver::stopRecordingScreen));
                }
            } catch (RuntimeException e) {
                if (activeDriver instanceof AppiumDriver appiumDriver) {
                    retainAutomaticOwnership = MobileRecordingState.isActive(
                            appiumDriver, MobileRecordingState.Owner.AUTOMATIC);
                }
                ReportManager.logDiscrete("Could not stop device screen recording. The command may not be supported on this device.");
                ReportManagerHelper.logDiscrete(e);
            }
            if (!retainAutomaticOwnership) {
                videoDriver.remove();
                isRecordingStarted.remove();
            }
        }
        return inputStream;
    }

    /** Clears automatic recording handles only when they belong to the driver being torn down. */
    public static void clearVideoRecordingState(WebDriver driver) {
        if (videoDriver.get() == driver) {
            videoDriver.remove();
            isRecordingStarted.remove();
            lastSavedVideoPath.remove();
        }
    }

    static void resetForTesting() {
        videoDriver.remove();
        isRecordingStarted.remove();
        lastSavedVideoPath.remove();
    }

    private static InputStream getDesktopVideoRecording() {
        if (!Properties.visuals.videoParamsRecordVideo()) {
            return null;
        }

        return DesktopVideoRecordingProviderRegistry.findProvider()
                .filter(DesktopVideoRecordingProvider::isRecording)
                .map(provider -> provider.stopRecording(
                        ReportManagerHelper.isCurrentTestPassed(),
                        System.currentTimeMillis() + "_" + ReportManagerHelper.getTestMethodName()))
                .orElse(null);
    }
}
