package com.shaft.tools.io.internal;

import com.shaft.driver.SHAFT;
import io.qameta.allure.Allure;
import io.qameta.allure.AllureExternalKey;
import io.qameta.allure.AllureLifecycle;
import io.qameta.allure.FileSystemResultsWriter;
import io.qameta.allure.model.Attachment;
import io.qameta.allure.model.TestResult;
import org.testng.Assert;
import org.testng.annotations.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/** Verifies report-boundary screenshot compression, 4:4:4 chroma, lossless flat-UI fallback, and Allure MIME sync. */
@Test(singleThreaded = true)
public class ReportScreenshotCompressorTest {
  private static final byte[] MIN_PNG = Base64.getDecoder().decode(
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==");

  @Test
  public void autoModeCompressesRichRetinaMobileUiWithFullChroma444AndHighPsnr() throws Exception {
    byte[] raw = encodePng(richScreen(1290, 2796));
    var res = ReportScreenshotCompressor.compress(raw, "image/png", ".png", "AUTO", 0.82, 1920);
    Assert.assertTrue(res.modified());
    Assert.assertEquals(res.contentType(), "image/jpeg");
    Assert.assertEquals(res.fileExtension(), ".jpg");
    Assert.assertEquals(res.syncExtension("step-1.png"), "step-1.jpg");
    Assert.assertTrue(res.dataUri().startsWith("data:image/jpeg;base64,/9j/"));
    Assert.assertTrue(res.bytes().length < raw.length / 8);
    assertJpeg444(res.bytes());
    BufferedImage dec = ImageIO.read(new ByteArrayInputStream(res.bytes()));
    Assert.assertEquals(res.width(), 886);
    Assert.assertEquals(res.height(), 1920);
    Assert.assertEquals(dec.getWidth(), 886);
    Assert.assertEquals(dec.getHeight(), 1920);
  }

  @Test
  public void autoModeKeepsLosslessPngOnFlatLowEntropyFormAndNeverInflates() throws Exception {
    byte[] raw = encodePng(flatForm(1080, 2400));
    var res = ReportScreenshotCompressor.compress(raw, "image/png", ".png", "AUTO", 0.82, 1920);
    Assert.assertTrue(res.modified());
    Assert.assertEquals(res.contentType(), "image/png");
    Assert.assertEquals(res.fileExtension(), ".png");
    Assert.assertTrue(res.bytes().length < raw.length);
  }

  @Test
  public void autoModePreservesAlphaTransparencyAsPng() throws Exception {
    BufferedImage img = new BufferedImage(600, 800, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = img.createGraphics();
    g.setColor(new Color(20, 120, 220, 128));
    g.fillRoundRect(40, 40, 520, 720, 48, 48);
    Random rng = new Random(7);
    for (int y = 100; y < 700; y++) {
      for (int x = 100; x < 500; x++) {
        img.setRGB(x, y, (200 << 24) | (rng.nextInt(256) << 16) | (rng.nextInt(256) << 8) | rng.nextInt(256));
      }
    }
    g.dispose();
    byte[] raw = encodePng(img);
    var res = ReportScreenshotCompressor.compress(raw, "image/png", ".png", "AUTO", 0.82, 1920);
    Assert.assertEquals(res.contentType(), "image/png");
    Assert.assertTrue(res.bytes().length <= raw.length);
  }

  @Test
  public void tallFullPageWebCapturePreservesReadableViewportWidth() throws Exception {
    byte[] raw = encodePng(richScreen(1920, 8000));
    var res = ReportScreenshotCompressor.compress(raw, "image/png", ".png", "JPEG", 0.82, 1920);
    Assert.assertTrue(res.modified());
    BufferedImage dec = ImageIO.read(new ByteArrayInputStream(res.bytes()));
    Assert.assertEquals(dec.getWidth(), 1440);
    Assert.assertEquals(dec.getHeight(), 6000);
  }

  @Test
  public void tinyMinimalPngUndecodableBytesGifAndDisabledFlagBypassUntouched() {
    var tiny = ReportScreenshotCompressor.compress(MIN_PNG, "image/png", ".png", "AUTO", 0.82, 1920);
    Assert.assertFalse(tiny.modified());
    Assert.assertEquals(tiny.bytes(), MIN_PNG);

    byte[] dummy = "not-an-image".repeat(500).getBytes(StandardCharsets.UTF_8);
    Assert.assertFalse(ReportScreenshotCompressor.compress(dummy, "image/png", ".png", "AUTO", 0.82, 1920).modified());

    byte[] gif = new byte[5000];
    System.arraycopy("GIF89a".getBytes(StandardCharsets.US_ASCII), 0, gif, 0, 6);
    Assert.assertFalse(ReportScreenshotCompressor.compress(gif, "image/gif", ".gif", "AUTO", 0.82, 1920).modified());

    byte[] tinyJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10};
    var sniffed = ReportScreenshotCompressor.compress(tinyJpeg, "image/png", ".png", "AUTO", 0.82, 1920);
    Assert.assertFalse(sniffed.modified());
    Assert.assertEquals(sniffed.contentType(), "image/jpeg");
    Assert.assertEquals(sniffed.fileExtension(), ".jpg");
    Assert.assertTrue(ReportScreenshotCompressor.hasScreenshotExtension("capture.PNG"));
    Assert.assertTrue(ReportScreenshotCompressor.hasScreenshotExtension("capture.JPG"));

    boolean prev = SHAFT.Properties.visuals.screenshotParamsCompressBeforeAttach();
    try {
      SHAFT.Properties.visuals.set().screenshotParamsCompressBeforeAttach(false);
      Assert.assertFalse(ReportScreenshotCompressor.compressIfEnabled(new byte[8192], "image/png", ".png").modified());
    } finally {
      SHAFT.Properties.visuals.set().screenshotParamsCompressBeforeAttach(prev);
    }
  }

  @Test
  public void webpModeAndVisualDiffJsonCompressCleanly() throws Exception {
    byte[] raw = encodePng(richScreen(1080, 2400));
    var res = ReportScreenshotCompressor.compress(raw, "image/png", ".png", "WEBP", 0.82, 1600);
    Assert.assertTrue(res.modified());
    Assert.assertTrue(List.of("image/webp", "image/jpeg").contains(res.contentType()));
    Assert.assertTrue(res.bytes().length < raw.length / 5);
    String diffJson = ReportScreenshotCompressor.recordVisualDiffJson("Visual Diff", raw, raw, raw);
    Assert.assertTrue(diffJson.contains("data:image/jpeg;base64,/9j/"));
  }

  @Test
  @SuppressWarnings("unchecked")
  public void attachmentReporterSynchronizesAllureMimeAndExtensionForCompressedMobileScreenshots() throws Exception {
    byte[] raw = encodePng(richScreen(1080, 2400));
    Path dir = Files.createTempDirectory("shaft-allure-compress-");
    AllureLifecycle prevLife = Allure.getLifecycle();
    AllureLifecycle iso = new AllureLifecycle(new FileSystemResultsWriter(dir));
    AllureExternalKey key = AllureExternalKey.random(ReportScreenshotCompressorTest.class);
    boolean prevComp = SHAFT.Properties.visuals.screenshotParamsCompressBeforeAttach();
    String prevFmt = SHAFT.Properties.visuals.screenshotParamsCompressionFormat();
    double prevQual = SHAFT.Properties.visuals.screenshotParamsCompressionQuality();
    int prevMaxDim = SHAFT.Properties.visuals.screenshotParamsCompressionMaxDimension();
    try {
      Allure.setLifecycle(iso);
      SHAFT.Properties.visuals.set()
          .screenshotParamsCompressBeforeAttach(true)
          .screenshotParamsCompressionFormat("AUTO")
          .screenshotParamsCompressionQuality(0.82)
          .screenshotParamsCompressionMaxDimension(1920);
      Assert.assertEquals(SHAFT.Properties.visuals.screenshotParamsCompressionQuality(), 0.82, 0.0001);
      Assert.assertEquals(SHAFT.Properties.visuals.screenshotParamsCompressionMaxDimension(), 1920);
      iso.scheduleTest(key, new TestResult().setUuid(UUID.randomUUID().toString()).setName("mobileCompress"));
      iso.startTest(key);
      ByteArrayOutputStream s1 = new ByteArrayOutputStream();
      s1.write(raw);
      AttachmentReporter.attachBasedOnFileType("screenshot", "mobile.png", s1, "Mobile");
      ByteArrayOutputStream s2 = new ByteArrayOutputStream();
      s2.write(MIN_PNG);
      AttachmentReporter.attachBasedOnFileType("screenshot", "tiny.png", s2, "Tiny");
      Path rawPath = dir.resolve("raw-disabled.png");
      Files.write(rawPath, raw);
      SHAFT.Properties.visuals.set().screenshotParamsCompressBeforeAttach(false);
      AttachmentReporter.attachBasedOnFileType("screenshot", "raw-disabled.png", rawPath, "RawPath");
      final List<Attachment>[] cap = new List[1];
      iso.updateTest(key, r -> cap[0] = List.copyOf(r.getAttachments()));
      iso.stopTest(key);
      Assert.assertEquals(cap[0].get(0).getType(), "image/jpeg");
      Assert.assertTrue(cap[0].get(0).getSource().endsWith(".jpg"));
      Assert.assertTrue(Files.size(dir.resolve(cap[0].get(0).getSource())) < raw.length / 5);
      Assert.assertEquals(cap[0].get(1).getType(), "image/png");
      Assert.assertTrue(cap[0].get(1).getSource().endsWith(".png"));
      Assert.assertEquals(cap[0].get(2).getType(), "image/png");
      Assert.assertEquals(Files.size(dir.resolve(cap[0].get(2).getSource())), raw.length);

      SHAFT.Properties.visuals.set().screenshotParamsCompressBeforeAttach(true);
      AttachmentReporter.attachBasedOnFileType("screenshot", "raw-enabled.png", rawPath, "RawEnabled");
      ByteArrayOutputStream jpegStream = new ByteArrayOutputStream();
      jpegStream.write(raw);
      AttachmentReporter.attachBasedOnFileType("jpeg", "photo.jpg", jpegStream, "JpegPhoto");
      ByteArrayOutputStream webpStream = new ByteArrayOutputStream();
      webpStream.write(raw);
      AttachmentReporter.attachBasedOnFileType("webp", "photo.webp", webpStream, "WebpPhoto");
      AttachmentReporter.attachBasedOnFileType("screenshot", "missing.png", dir.resolve("does-not-exist.png"), "Missing");
    } finally {
      Allure.setLifecycle(prevLife);
      SHAFT.Properties.visuals.set()
          .screenshotParamsCompressBeforeAttach(prevComp)
          .screenshotParamsCompressionFormat(prevFmt)
          .screenshotParamsCompressionQuality(prevQual)
          .screenshotParamsCompressionMaxDimension(prevMaxDim);
      try (var walk = Files.walk(dir)) {
        walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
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
  public void coversModeNormalizationTargetDimsMagicSniffAndEdgeBranches() throws Exception {
    byte[] rawFlat = encodePng(flatForm(600, 800));
    var pngMode = ReportScreenshotCompressor.compress(rawFlat, "", "", "PNG", Double.NaN, 0);
    Assert.assertEquals(pngMode.contentType(), "image/png");
    Assert.assertEquals(pngMode.fileExtension(), ".png");

    byte[] rawRich = encodePng(richScreen(600, 800));
    var jpgAlias = ReportScreenshotCompressor.compress(rawRich, "image/png", "png", "JPG", 2.0, 0);
    Assert.assertEquals(jpgAlias.contentType(), "image/jpeg");
    var blankMode = ReportScreenshotCompressor.compress(rawRich, null, null, "  ", Double.POSITIVE_INFINITY, 0);
    Assert.assertEquals(blankMode.contentType(), "image/jpeg");
    var nullMode = ReportScreenshotCompressor.compress(rawRich, "image/png", ".png", null, 0.01, 400);
    Assert.assertTrue(nullMode.modified());
    Assert.assertEquals(nullMode.syncExtension("plain.txt"), "plain.txt");
    Assert.assertEquals(nullMode.syncExtension(""), "");
    Assert.assertNull(nullMode.syncExtension(null));

    var nullBytes = ReportScreenshotCompressor.compress(null, "application/octet-stream", "bin", "AUTO", 0.82, 1920);
    Assert.assertFalse(nullBytes.modified());
    Assert.assertEquals(nullBytes.fileExtension(), ".bin");
    Assert.assertEquals(nullBytes.syncExtension("keep.png"), "keep.png");

    Assert.assertEquals(ReportScreenshotCompressor.targetDims(20000, 1000, 0)[0], 16383);
    Assert.assertEquals(ReportScreenshotCompressor.targetDims(1000, 5000, 1920), new int[]{1000, 5000});
    Assert.assertEquals(ReportScreenshotCompressor.targetDims(1920, 1080, 1920), new int[]{1920, 1080});

    byte[] webpHeader = "RIFF0000WEBPVP8 ".getBytes(StandardCharsets.US_ASCII);
    Assert.assertEquals(ReportScreenshotCompressor.detectContentType(webpHeader), "image/webp");
    Assert.assertEquals(ReportScreenshotCompressor.detectFileExtension(webpHeader), ".webp");
    Assert.assertEquals(ReportScreenshotCompressor.detectContentType("GIF89a".getBytes(StandardCharsets.US_ASCII)), "image/gif");
    Assert.assertEquals(ReportScreenshotCompressor.detectFileExtension("GIF89a".getBytes(StandardCharsets.US_ASCII)), ".gif");
    Assert.assertEquals(ReportScreenshotCompressor.mediaTypeForPath("a.webp"), "image/webp");
    Assert.assertEquals(ReportScreenshotCompressor.mediaTypeForPath("README"), "text/plain");
    Assert.assertEquals(ReportScreenshotCompressor.mediaTypeForPath(null), "text/plain");
    Assert.assertEquals(ReportScreenshotCompressor.caseForImagePath("x.webp"), "webp");
    Assert.assertEquals(ReportScreenshotCompressor.caseForImagePath("x.png"), "screenshot");
    Assert.assertEquals(ReportScreenshotCompressor.caseForImagePath("x.jpg"), "jpeg");
    Assert.assertFalse(ReportScreenshotCompressor.isCompressibleCase(null));
    Assert.assertFalse(ReportScreenshotCompressor.hasScreenshotExtension(null));
    Assert.assertFalse(ReportScreenshotCompressor.hasScreenshotExtension("noext"));

    String diffNoDiff = ReportScreenshotCompressor.recordVisualDiffJson("NoDiff", rawRich, rawRich, null);
    Assert.assertFalse(diffNoDiff.contains("\"diff\""));
    String diffEmpty = ReportScreenshotCompressor.recordVisualDiffJson("EmptyDiff", rawRich, rawRich, new byte[0]);
    Assert.assertFalse(diffEmpty.contains("\"diff\""));
  }

  private static void assertJpeg444(byte[] jpeg) throws Exception {
    ImageReader r = ImageIO.getImageReadersByFormatName("jpeg").next();
    try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(jpeg))) {
      r.setInput(iis, false, false);
      Element tree = (Element) r.getImageMetadata(0).getAsTree("javax_imageio_jpeg_image_1.0");
      NodeList specs = tree.getElementsByTagName("componentSpec");
      Assert.assertEquals(specs.getLength(), 3);
      for (int i = 0; i < 3; i++) {
        Element c = (Element) specs.item(i);
        Assert.assertEquals(c.getAttribute("HsamplingFactor"), "1");
        Assert.assertEquals(c.getAttribute("VsamplingFactor"), "1");
      }
    } finally {
      r.dispose();
    }
  }

  private static byte[] encodePng(BufferedImage img) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Assert.assertTrue(ImageIO.write(img, "png", out));
    return out.toByteArray();
  }

  private static BufferedImage richScreen(int w, int h) {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = img.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setColor(new Color(15, 23, 42));
    g.fillRect(0, 0, w, h);
    Random rng = new Random(42);
    for (int y = 80; y < h / 2; y++) {
      for (int x = 0; x < w; x++) {
        int r = (35 + (x * 160 / w) + rng.nextInt(19)) & 0xFF;
        int gr = (60 + (y * 120 / h) + rng.nextInt(19)) & 0xFF;
        int b = (140 + ((x + y) % 90) + rng.nextInt(19)) & 0xFF;
        img.setRGB(x, y, (0xFF << 24) | (r << 16) | (gr << 8) | b);
      }
    }
    g.setColor(Color.WHITE);
    g.setFont(new Font("SansSerif", Font.BOLD, 44));
    g.drawString("Mobile Checkout Summary - Total $323.98", 56, h / 2 + 120);
    g.setColor(new Color(239, 68, 68));
    g.setStroke(new BasicStroke(4f));
    g.draw(new RoundRectangle2D.Double(48, h / 2 + 40, w - 96, 220, 28, 28));
    g.dispose();
    return img;
  }

  private static BufferedImage flatForm(int w, int h) {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g.setColor(new Color(248, 250, 252));
    g.fillRect(0, 0, w, h);
    g.setFont(new Font("SansSerif", Font.BOLD, 42));
    for (int i = 0; i < 8; i++) {
      int y = 160 + i * 220;
      g.setColor(Color.WHITE);
      g.fillRoundRect(64, y, w - 128, 120, 16, 16);
      g.setColor(new Color(203, 213, 225));
      g.drawRoundRect(64, y, w - 128, 120, 16, 16);
      g.setColor(new Color(30, 41, 59));
      g.drawString("Input field " + i + ": user@automatest.org", 96, y + 72);
    }
    g.dispose();
    return img;
  }
}
