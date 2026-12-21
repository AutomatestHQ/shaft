package com.shaft.gui.internal.video;

import com.shaft.driver.SHAFT;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.mockito.Mockito.mock;

public class RecordManagerCoverageUnitTest {
    private boolean videoRecording;
    private String executionAddress;
    private boolean headlessExecution;

    @BeforeMethod(alwaysRun = true)
    public void beforeMethod() {
        videoRecording = SHAFT.Properties.visuals.videoParamsRecordVideo();
        executionAddress = SHAFT.Properties.platform.executionAddress();
        headlessExecution = SHAFT.Properties.web.headlessExecution();
    }

    @AfterMethod(alwaysRun = true)
    public void afterMethod() {
        SHAFT.Properties.visuals.set().videoParamsRecordVideo(videoRecording);
        SHAFT.Properties.platform.set().executionAddress(executionAddress);
        SHAFT.Properties.web.set().headlessExecution(headlessExecution);
    }

    @Test(description = "#6834: cloud providers record themselves, so Appium screen recording is never requested there")
    public void cloudProvidersRecordOnProviderSide() {
        Assert.assertTrue(RecordManager.recordsOnProviderSide("https://u:k@hub-cloud.browserstack.com/wd/hub"));
        Assert.assertTrue(RecordManager.recordsOnProviderSide("https://u:k@mobile-hub.lambdatest.com/wd/hub"));
        Assert.assertTrue(RecordManager.recordsOnProviderSide("https://ondemand.eu-central-1.saucelabs.com/wd/hub"));
        Assert.assertFalse(RecordManager.recordsOnProviderSide("http://127.0.0.1:4723"));
        Assert.assertFalse(RecordManager.recordsOnProviderSide("local"));
        Assert.assertFalse(RecordManager.recordsOnProviderSide(null));
    }

    @Test
    public void startVideoRecordingWithRemoteWebDriverShouldNotFallbackToDesktopRecorder() {
        SHAFT.Properties.visuals.set().videoParamsRecordVideo(true);
        SHAFT.Properties.platform.set().executionAddress("local");
        SHAFT.Properties.web.set().headlessExecution(false);

        WebDriver webDriver = mock(RemoteWebDriver.class);
        RecordManager.startVideoRecording(webDriver);

        InputStream videoRecordingInputStream = RecordManager.getVideoRecording();
        Assert.assertNull(videoRecordingInputStream,
                "Desktop recorder fallback should not start when a WebDriver instance is already provided.");
    }

    @Test(description = "sidecarRecording keeps a regular file and picks the first file inside a directory")
    public void sidecarRecordingResolvesFilesAndDirectories() throws Exception {
        Path file = Files.createTempFile("shaft-sidecar", ".mp4");
        Files.writeString(file, "clip", StandardCharsets.UTF_8);
        Assert.assertEquals(RecordManager.sidecarRecording(file), file);

        Path empty = Files.createTempDirectory("shaft-sidecar-empty");
        Assert.assertEquals(RecordManager.sidecarRecording(empty), empty);

        Path nested = Files.createTempDirectory("shaft-sidecar-nested");
        Files.createDirectories(nested.resolve("folder"));
        Assert.assertEquals(RecordManager.sidecarRecording(nested), nested);

        Path withFile = Files.createTempDirectory("shaft-sidecar-file");
        Path clip = withFile.resolve("clip.mp4");
        Files.writeString(clip, "clip", StandardCharsets.UTF_8);
        Assert.assertEquals(RecordManager.sidecarRecording(withFile), clip);

        Files.deleteIfExists(clip);
        Files.deleteIfExists(withFile);
        Files.deleteIfExists(nested.resolve("folder"));
        Files.deleteIfExists(nested);
        Files.deleteIfExists(empty);
        Files.deleteIfExists(file);
    }

    @Test(description = "sidecarRecording returns the directory when listing it fails")
    public void sidecarRecordingReturnsDirectoryWhenListingFails() throws Exception {
        Path locked = Files.createTempDirectory("shaft-sidecar-locked");
        File directory = locked.toFile();
        Assert.assertTrue(directory.setReadable(false, false));
        Assert.assertTrue(directory.setExecutable(false, false));
        try {
            Assert.assertEquals(RecordManager.sidecarRecording(locked), locked);
        } finally {
            directory.setReadable(true, false);
            directory.setExecutable(true, false);
            Files.deleteIfExists(locked);
        }
    }
}
