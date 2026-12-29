package com.shaft.tools.io.internal;

import com.shaft.driver.SHAFT;
import com.shaft.driver.internal.DriverFactory.DriverFactoryHelper;
import com.shaft.gui.internal.image.AnimatedGifManager;
import com.shaft.gui.internal.video.RecordManager;
import com.shaft.listeners.internal.RetryAnalyzer;
import com.shaft.properties.internal.Properties;
import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.android.AndroidStartScreenRecordingOptions;
import io.appium.java_client.ios.IOSDriver;
import io.appium.java_client.ios.IOSStartScreenRecordingOptions;
import io.qameta.allure.model.Status;
import org.mockito.ArgumentCaptor;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests for {@link SingleFileArtifactGuardrails} across GIFs, Appium videos, and page snapshots. */
@Test(singleThreaded = true)
public class SingleFileArtifactGuardrailsTest {
  private Path tempDir;

  @BeforeMethod(alwaysRun = true)
  public void setUp() throws Exception {
    tempDir = Files.createTempDirectory("shaft-singlefile-guardrails-");
    Properties.clearForCurrentThread();
    ReportContext.clear();
  }

  @AfterMethod(alwaysRun = true)
  public void tearDown() throws Exception {
    AnimatedGifManager.markRetryAutoEnabled(false);
    AnimatedGifManager.attachAnimatedGif();
    Properties.clearForCurrentThread();
    ReportContext.clear();
    if (tempDir != null && Files.exists(tempDir)) {
      try (var walk = Files.walk(tempDir)) {
        walk.sorted(Comparator.reverseOrder()).forEach(p -> {
          try {
            Files.deleteIfExists(p);
          } catch (Exception ignored) {
            // cleanup
          }
        });
      }
    }
  }

  @Test
  public void actionPageSnapshotPolicyHonorsNeverEvenOnFailure() {
    SHAFT.Properties.visuals.set().whenToTakePageSourceSnapshot("Never");
    Assert.assertFalse(SingleFileArtifactGuardrails.shouldCaptureActionPageSnapshot(Boolean.FALSE));
    Assert.assertFalse(SingleFileArtifactGuardrails.shouldCaptureActionPageSnapshot(Boolean.TRUE));
    SHAFT.Properties.visuals.set().whenToTakePageSourceSnapshot("FailuresOnly");
    Assert.assertTrue(SingleFileArtifactGuardrails.shouldCaptureActionPageSnapshot(Boolean.FALSE));
    Assert.assertFalse(SingleFileArtifactGuardrails.shouldCaptureActionPageSnapshot(Boolean.TRUE));
    SHAFT.Properties.visuals.set().whenToTakePageSourceSnapshot("Always");
    Assert.assertTrue(SingleFileArtifactGuardrails.shouldCaptureActionPageSnapshot(Boolean.TRUE));
    Assert.assertTrue(SingleFileArtifactGuardrails.shouldCaptureActionPageSnapshot(Boolean.FALSE));
  }

  @Test
  public void stackTraceFilterRejectsPageSnapshotsAndBinaryStreams() {
    Assert.assertTrue(SingleFileArtifactGuardrails.isStackTraceAttachment(
        List.of("Exception Stack Trace", "AssertionError", "java.lang.AssertionError: boom")));
    Assert.assertFalse(SingleFileArtifactGuardrails.isStackTraceAttachment(
        List.of("Page Source XML", "Tap", "<?xml version='1.0'?><hierarchy/>")));
    Assert.assertFalse(SingleFileArtifactGuardrails.isStackTraceAttachment(
        List.of("Page Snapshot", "Verify", "From: <Saved by Blink>\r\n")));
    Assert.assertFalse(SingleFileArtifactGuardrails.isStackTraceAttachment(
        List.of("Screenshot", "step-1", new ByteArrayInputStream(new byte[]{1, 2}))));
  }

  @Test
  public void guardPageSnapshotClassifiesMhtmlHtmlAndAppiumXmlAndTruncatesInSingleFileMode() throws Exception {
    SHAFT.Properties.allure.set().singleFile(true);
    SHAFT.Properties.reporting.set().pageSnapshotMaxKb(1);
    var androidXml = SingleFileArtifactGuardrails.guardPageSnapshot(
        "<?xml version='1.0' encoding='UTF-8'?><hierarchy>" + "<node text='item'/>".repeat(120) + "</hierarchy>",
        "tapCheckout");
    try {
      Assert.assertEquals(androidXml.attachmentType(), "Page Source XML");
      Assert.assertEquals(androidXml.logLabel(), "page XML");
      Assert.assertEquals(androidXml.fileExtension(), ".xml");
      Assert.assertTrue(androidXml.truncated());
      Assert.assertTrue(androidXml.inlineContent().contains("<!-- [SHAFT single-file guardrail]"));
      Assert.assertFalse(androidXml.sidecarPath().isEmpty());
    } finally {
      if (!androidXml.sidecarPath().isEmpty()) {
        Files.deleteIfExists(Path.of(androidXml.sidecarPath()));
      }
    }

    byte[] euro = "€".getBytes(StandardCharsets.UTF_8);
    Assert.assertEquals(SingleFileArtifactGuardrails.utf8Prefix(euro, 3), "€");
    Assert.assertEquals(SingleFileArtifactGuardrails.utf8Prefix(euro, 2), "");
    byte[] mixed = "a€b".getBytes(StandardCharsets.UTF_8);
    Assert.assertEquals(SingleFileArtifactGuardrails.utf8Prefix(mixed, 4), "a€");
    Assert.assertEquals(SingleFileArtifactGuardrails.utf8Prefix(mixed, 3), "a");
    Assert.assertEquals(SingleFileArtifactGuardrails.utf8Prefix(mixed, 5), "a€b");

    var iosXml = SingleFileArtifactGuardrails.guardPageSnapshot(
        "<AppiumAUT><XCUIElementTypeApplication name='Shop'/></AppiumAUT>", "tapPay");
    Assert.assertEquals(iosXml.attachmentType(), "Page Source XML");
    Assert.assertFalse(iosXml.truncated());

    var html = SingleFileArtifactGuardrails.guardPageSnapshot("<!DOCTYPE html><html><body>ok</body></html>", "open");
    Assert.assertEquals(html.attachmentType(), "Page HTML");
    Assert.assertEquals(html.logLabel(), "page HTML");

    var mhtml = SingleFileArtifactGuardrails.guardPageSnapshot("From: <Saved by Blink>\r\n", "mhtml");
    Assert.assertEquals(mhtml.attachmentType(), "Page Snapshot");
    Assert.assertEquals(mhtml.logLabel(), "page snapshot");
  }

  @Test
  public void oversizedMediaExternalizesToCompactHtmlSidecarOnlyWhenSingleFileIsTrue() throws Exception {
    Path bigMp4 = tempDir.resolve("session.mp4");
    Files.write(bigMp4, new byte[2 * 1024 * 1024]);
    ReportContext.clear();

    SHAFT.Properties.allure.set().singleFile(true);
    Assert.assertTrue(SingleFileArtifactGuardrails.attachMediaWithSingleFileBudget("Video Recording", "flow", bigMp4, 1));
    SHAFT.Properties.allure.set().singleFile(false);
    Assert.assertFalse(SingleFileArtifactGuardrails.attachMediaWithSingleFileBudget("Video Recording", "flow2", bigMp4, 1));

    var rec = ReportContext.snapshotAttachments();
    Assert.assertEquals(rec.size(), 2);
    Assert.assertEquals(rec.get(0).contentType(), "text/html");
    Assert.assertTrue(rec.get(0).description().contains("Sidecar Reference"));
    Assert.assertTrue(rec.get(0).sizeBytes() > 0 && rec.get(0).sizeBytes() < 2048L);
    Assert.assertEquals(rec.get(1).contentType(), "video/mp4");
  }

  @Test
  public void animatedGifDeduplicatesIdleFramesCapsRingBufferAndSuppressesRetryPass() throws Exception {
    Path videoDir = tempDir.resolve("videos");
    SHAFT.Properties.paths.set().video(videoDir.toAbsolutePath().toString());
    SHAFT.Properties.allure.set().singleFile(true);
    SHAFT.Properties.visuals.set().createAnimatedGif(true).screenshotParamsWatermark(false).animatedGifFrameDelay(80);
    SHAFT.Properties.reporting.set().animatedGifMaxFrames(6).singleFileMaxGifMb(4);

    Color[] colors = {Color.RED, Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW,
        Color.CYAN, Color.MAGENTA, Color.ORANGE, Color.PINK, Color.GRAY};
    for (int i = 0; i < colors.length; i++) {
      AnimatedGifManager.startOrAppendToAnimatedGif(makePng(1200, 2000, colors[i], i / 2));
    }
    String gifPath = AnimatedGifManager.attachAnimatedGif();
    Assert.assertFalse(gifPath.isEmpty());
    int frames;
    try (var iis = ImageIO.createImageInputStream(Path.of(gifPath).toFile())) {
      var reader = ImageIO.getImageReadersBySuffix("gif").next();
      reader.setInput(iis, false);
      frames = reader.getNumImages(true);
      BufferedImage first = reader.read(0);
      Assert.assertTrue(Math.max(first.getWidth(), first.getHeight()) <= 960);
      reader.dispose();
    }
    Assert.assertTrue(frames >= 2 && frames <= 6);

    SHAFT.Properties.visuals.set().createAnimatedGif(false);
    SHAFT.Properties.flags.set().forceCaptureSupportingEvidenceOnRetry(true);
    RetryAnalyzer.enableSupportingEvidenceCaptureForRetryAttempt();
    RetryAnalyzer.activateSupportingEvidenceCaptureForRetryAttempt();
    try {
      ReportContext.setStatus(Status.PASSED);
      AnimatedGifManager.startOrAppendToAnimatedGif(makePng(200, 300, Color.BLUE, 1));
      Assert.assertEquals(AnimatedGifManager.attachAnimatedGif(), "");
    } finally {
      RetryAnalyzer.restoreSupportingEvidenceCaptureForRetryAttempt();
    }
  }

  @Test
  public void appiumRecordManagerAppliesIosVideoScaleAndSuppressesPassingVideoByDefault() {
    RuntimeGuiBridge.registerDriverAccess(() -> null, () -> true, () -> false, () -> false);
    try {
      SHAFT.Properties.visuals.set().videoParamsRecordVideo(true);
      SHAFT.Properties.reporting.set()
          .mobileVideoScale("540:960")
          .mobileVideoBitrate(1_000_000)
          .videoAttachOnPass(false)
          .singleFileMaxVideoMb(5);
      Assert.assertEquals(SHAFT.Properties.reporting.singleFileMaxVideoMb(), 5);

      IOSDriver ios = mock(IOSDriver.class);
      when(ios.stopRecordingScreen()).thenReturn(Base64.getEncoder().encodeToString("mp4".getBytes(StandardCharsets.UTF_8)));
      RecordManager.startVideoRecording(ios);
      ArgumentCaptor<IOSStartScreenRecordingOptions> iosCap = ArgumentCaptor.forClass(IOSStartScreenRecordingOptions.class);
      verify(ios).startRecordingScreen(iosCap.capture());
      Assert.assertEquals(String.valueOf(iosCap.getValue().build().get("videoScale")), "540:960");

      ReportContext.setStatus(Status.PASSED);
      RecordManager.attachVideoRecording();
      verify(ios).stopRecordingScreen();
      Assert.assertEquals(RecordManager.getVideoRecordingFilePath(), "");

      AndroidDriver and = mock(AndroidDriver.class);
      when(and.stopRecordingScreen()).thenReturn(Base64.getEncoder().encodeToString("mp4".getBytes(StandardCharsets.UTF_8)));
      RecordManager.startVideoRecording(and);
      ArgumentCaptor<AndroidStartScreenRecordingOptions> andCap = ArgumentCaptor.forClass(AndroidStartScreenRecordingOptions.class);
      verify(and).startRecordingScreen(andCap.capture());
      Map<String, Object> built = andCap.getValue().build();
      Assert.assertEquals(String.valueOf(built.get("videoSize")), "540x960");
      Assert.assertEquals(((Number) built.get("bitRate")).intValue(), 1_000_000);

      SHAFT.Properties.paths.set().video(tempDir.resolve("failed-videos").toAbsolutePath().toString());
      ReportContext.setStatus(Status.FAILED);
      RecordManager.attachVideoRecording();
      String saved = RecordManager.getVideoRecordingFilePath();
      Assert.assertFalse(saved.isEmpty());
      Assert.assertTrue(Files.isRegularFile(Path.of(saved)));
    } finally {
      RuntimeGuiBridge.registerDriverAccess(
          DriverFactoryHelper::getActiveDriver,
          DriverFactoryHelper::isMobileNativeExecution,
          DriverFactoryHelper::isMobileWebExecution,
          DriverFactoryHelper::isNotMobileExecution);
    }
  }

  @Test
  public void coversGuardrailEdgeCasesUnboundedGifAndScaleNormalization() throws Exception {
    Assert.assertFalse(SingleFileArtifactGuardrails.isStackTraceAttachment(null));
    Assert.assertFalse(SingleFileArtifactGuardrails.isStackTraceAttachment(List.of("Exception", "OnlyTwo")));
    Assert.assertFalse(SingleFileArtifactGuardrails.isStackTraceAttachment(List.of("Exception", "Empty", "")));
    Assert.assertFalse(SingleFileArtifactGuardrails.isStackTraceAttachment(java.util.Arrays.asList(null, "x", "trace")));

    Assert.assertEquals(SingleFileArtifactGuardrails.normalizeAndroidVideoSize(null), "540x960");
    Assert.assertEquals(SingleFileArtifactGuardrails.normalizeAndroidVideoSize("invalid"), "540x960");
    Assert.assertEquals(SingleFileArtifactGuardrails.normalizeAndroidVideoSize("720:1280"), "720x1280");
    Assert.assertEquals(SingleFileArtifactGuardrails.normalizeIosVideoScale("720x1280"), "720:1280");

    SHAFT.Properties.allure.set().singleFile(true);
    Assert.assertEquals(SingleFileArtifactGuardrails.effectiveActionDomBudgetBytes(50L * 1024 * 1024),
        SingleFileArtifactGuardrails.SINGLE_FILE_TRACE_DOM_CAP_BYTES);
    SHAFT.Properties.allure.set().singleFile(false);
    Assert.assertEquals(SingleFileArtifactGuardrails.effectiveActionDomBudgetBytes(50L * 1024 * 1024),
        50L * 1024 * 1024);

    Assert.assertFalse(SingleFileArtifactGuardrails.guardPageSnapshot(null, null).truncated());
    Assert.assertFalse(SingleFileArtifactGuardrails.guardPageSnapshot("", "empty").truncated());
    SHAFT.Properties.allure.set().singleFile(true);
    SHAFT.Properties.reporting.set().pageSnapshotMaxKb(0);
    Assert.assertFalse(SingleFileArtifactGuardrails.guardPageSnapshot("plain text body", "zero").truncated());

    SHAFT.Properties.reporting.set().pageSnapshotMaxKb(1);
    var plainTrunc = SingleFileArtifactGuardrails.guardPageSnapshot("x".repeat(2048), "!!!".repeat(20) + "a".repeat(60));
    try {
      Assert.assertEquals(plainTrunc.attachmentType(), "Page Source");
      Assert.assertTrue(plainTrunc.truncated());
      Assert.assertFalse(plainTrunc.inlineContent().contains("<!--"));
    } finally {
      if (!plainTrunc.sidecarPath().isEmpty()) {
        Files.deleteIfExists(Path.of(plainTrunc.sidecarPath()));
      }
    }
    var mhtml = SingleFileArtifactGuardrails.guardPageSnapshot("Content-Type: multipart/related; boundary=x", "mhtml2");
    Assert.assertEquals(mhtml.attachmentType(), "Page Snapshot");

    Path smallMp4 = tempDir.resolve("clip.mp4");
    Files.write(smallMp4, new byte[128]);
    Assert.assertTrue(SingleFileArtifactGuardrails.attachMediaWithSingleFileBudget("Video Recording", null, smallMp4, 0));
    Assert.assertFalse(SingleFileArtifactGuardrails.attachMediaWithSingleFileBudget("Video Recording", "unlimited", smallMp4, -1));

    Path gifDir = tempDir.resolve("gif-edges");
    SHAFT.Properties.paths.set().video(gifDir.toAbsolutePath().toString());
    SHAFT.Properties.visuals.set().createAnimatedGif(true).screenshotParamsWatermark(false);
    SHAFT.Properties.reporting.set().animatedGifMaxFrames(0).singleFileMaxGifMb(4);
    AnimatedGifManager.startOrAppendToAnimatedGif(makePng(300, 400, Color.RED, 1));
    AnimatedGifManager.startOrAppendToAnimatedGif(makePng(300, 400, Color.BLUE, 2));
    String unboundedGif = AnimatedGifManager.attachAnimatedGif();
    Assert.assertFalse(unboundedGif.isEmpty());
    Assert.assertEquals(AnimatedGifManager.attachAnimatedGif(), "");

    SHAFT.Properties.reporting.set().animatedGifMaxFrames(1);
    AnimatedGifManager.startOrAppendToAnimatedGif(makePng(300, 400, Color.GREEN, 1));
    AnimatedGifManager.startOrAppendToAnimatedGif(makePng(300, 400, Color.YELLOW, 2));
    String singleFrameGif = AnimatedGifManager.attachAnimatedGif();
    Assert.assertFalse(singleFrameGif.isEmpty());
  }

  private static byte[] makePng(int w, int h, Color base, int idx) throws Exception {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setColor(base);
    g.fillRect(0, 0, w, h);
    g.setColor(Color.WHITE);
    g.fillRect(40, (idx * 180) % Math.max(1, h - 120), w - 80, 100);
    g.dispose();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(img, "png", out);
    return out.toByteArray();
  }
}
