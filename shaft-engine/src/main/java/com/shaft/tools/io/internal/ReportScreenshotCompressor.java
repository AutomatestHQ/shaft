package com.shaft.tools.io.internal;

import com.shaft.properties.internal.Properties;
import com.shaft.tools.io.ReportManager;
import org.apache.logging.log4j.Level;
import org.json.JSONObject;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.plugins.jpeg.JPEGImageWriteParam;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.BitSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.util.Map.entry;

/** Pure-JDK report-boundary screenshot compressor for Allure, ReportPortal, and trace artifacts. */
public final class ReportScreenshotCompressor {
  static final int MIN_COMPRESS_BYTES = 4_096;
  static final int MAX_JPEG_AXIS_PX = 16_383;
  static final int TALL_MINOR_CAP_PX = 1_440;
  static final double TALL_ASPECT_RATIO = 2.5;
  private static final double FLAT_RUN_RATIO = 0.78;
  private static final int FLAT_MAX_BUCKETS = 320;
  private static final double PNG_PARITY = 1.10;
  private static final int GRID_SAMPLES = 64;
  private static final String JPEG_META = "javax_imageio_jpeg_image_1.0";
  private static final AtomicBoolean WEBP_WARNED = new AtomicBoolean(false);
  private static final Set<String> IMAGE_EXTS = Set.of(".png", ".jpg", ".jpeg", ".webp");
  private static final Set<String> IMAGE_CASES = Set.of("screenshot", "jpeg", "webp");
  private static final Map<String, String> PATH_MIMES = Map.ofEntries(
      entry(".png", "image/png"), entry(".jpg", "image/jpeg"), entry(".jpeg", "image/jpeg"),
      entry(".webp", "image/webp"), entry(".gif", "image/gif"), entry(".mp4", "video/mp4"),
      entry(".zip", "application/zip"), entry(".json", "application/json"), entry(".har", "application/json"),
      entry(".html", "text/html"), entry(".htm", "text/html"), entry(".mhtml", "multipart/related"));

  private ReportScreenshotCompressor() {
    throw new IllegalStateException("Utility class");
  }

  /** Immutable report-boundary screenshot payload with synchronized MIME type and file extension. */
  public static final class CompressedImage {
    private final byte[] bytes;
    private final String contentType;
    private final String fileExtension;
    private final int width;
    private final int height;
    private final boolean modified;

    /**
     * Creates a compressed image payload.
     *
     * @param bytes image bytes (defensively copied)
     * @param contentType MIME type
     * @param fileExtension canonical extension with leading dot
     * @param width image width in pixels, or {@code -1} when undecoded
     * @param height image height in pixels, or {@code -1} when undecoded
     * @param modified {@code true} when bytes were re-encoded smaller than input
     */
    public CompressedImage(byte[] bytes, String contentType, String fileExtension, int width, int height, boolean modified) {
      this.bytes = bytes == null ? new byte[0] : bytes.clone();
      this.contentType = contentType;
      this.fileExtension = fileExtension;
      this.width = width;
      this.height = height;
      this.modified = modified;
    }

    /** Returns a defensive copy of the image bytes. */
    public byte[] bytes() { return bytes.clone(); }
    /** Returns the resolved MIME type. */
    public String contentType() { return contentType; }
    /** Returns the resolved file extension with leading dot. */
    public String fileExtension() { return fileExtension; }
    /** Returns image width in pixels, or {@code -1} when undecoded. */
    public int width() { return width; }
    /** Returns image height in pixels, or {@code -1} when undecoded. */
    public int height() { return height; }
    /** Returns {@code true} when compression reduced payload size. */
    public boolean modified() { return modified; }

    /** Returns a Base64 data URI for inline embedding. */
    public String dataUri() {
      return "data:" + contentType + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    /**
     * Synchronizes an image filename extension to match the compressed codec when modified.
     *
     * @param name original filename
     * @return filename with updated extension when modified
     */
    public String syncExtension(String name) {
      if (!modified || name == null || name.isBlank()) return name;
      String lower = name.toLowerCase(Locale.ROOT);
      for (String ext : IMAGE_EXTS) {
        if (lower.endsWith(ext)) return name.substring(0, name.length() - ext.length()) + fileExtension;
      }
      return name;
    }
  }

  private record Profile(boolean alpha, boolean flat) {}

  private static final class Candidate {
    private final byte[] bytes;
    private final String mime;
    private final String ext;
    private final int width;
    private final int height;

    private Candidate(byte[] bytes, String mime, String ext, int width, int height) {
      this.bytes = bytes;
      this.mime = mime;
      this.ext = ext;
      this.width = width;
      this.height = height;
    }

    private byte[] bytes() { return bytes; }
    private String mime() { return mime; }
    private String ext() { return ext; }
    private int width() { return width; }
    private int height() { return height; }
  }

  @FunctionalInterface
  private interface WriterCall {
    IIOImage configure(ImageWriter writer, BufferedImage img, ImageWriteParam param);
  }

  static boolean isCompressibleCase(String c) {
    return c != null && IMAGE_CASES.contains(c);
  }

  static String caseForImagePath(String lowerPath) {
    if (lowerPath.endsWith(".webp")) return "webp";
    return lowerPath.endsWith(".png") ? "screenshot" : "jpeg";
  }

  static String mediaTypeForPath(String path) {
    int dot = path == null ? -1 : path.lastIndexOf('.');
    return dot < 0 ? "text/plain" : PATH_MIMES.getOrDefault(path.substring(dot).toLowerCase(Locale.ROOT), "text/plain");
  }

  static boolean hasScreenshotExtension(String path) {
    int dot = path == null ? -1 : path.lastIndexOf('.');
    return dot >= 0 && IMAGE_EXTS.contains(path.substring(dot).toLowerCase(Locale.ROOT));
  }

  public static String recordVisualDiffJson(String name, byte[] expected, byte[] actual, byte[] diff) {
    CompressedImage exp = compressIfEnabled(expected, "image/png", ".png");
    CompressedImage act = compressIfEnabled(actual, "image/png", ".png");
    CompressedImage df = (diff != null && diff.length > 0) ? compressIfEnabled(diff, "image/png", ".png") : null;
    TraceEventRecorder.recordVisualComparison(name, exp.bytes(), act.bytes(), df == null ? diff : df.bytes());
    JSONObject json = new JSONObject().put("expected", exp.dataUri()).put("actual", act.dataUri());
    if (df != null && df.bytes().length > 0) json.put("diff", df.dataUri());
    return json.toString();
  }

  public static String detectContentType(byte[] b) {
    return isJpeg(b) ? "image/jpeg" : (isWebp(b) ? "image/webp" : (isGif(b) ? "image/gif" : "image/png"));
  }

  @javax.annotation.Nullable
  static String sniffImageContentType(byte[] header) {
    if (isJpeg(header)) return "image/jpeg";
    if (isWebp(header)) return "image/webp";
    if (isGif(header)) return "image/gif";
    if (isPng(header)) return "image/png";
    return null;
  }

  public static String detectFileExtension(byte[] b) {
    return extForMime(detectContentType(b));
  }

  public static CompressedImage compressIfEnabled(byte[] bytes, String declaredMime, String declaredExt) {
    byte[] safe = bytes == null ? new byte[0] : bytes;
    String mime = normalizeMime(declaredMime, safe);
    String ext = normalizeExt(declaredExt, mime);
    if (!Properties.visuals.screenshotParamsCompressBeforeAttach()) {
      return new CompressedImage(safe, mime, ext, -1, -1, false);
    }
    return compress(safe, mime, ext, Properties.visuals.screenshotParamsCompressionFormat(),
        Properties.visuals.screenshotParamsCompressionQuality(),
        Properties.visuals.screenshotParamsCompressionMaxDimension());
  }

  public static CompressedImage compress(
      byte[] bytes, String declaredMime, String declaredExt, String mode, double quality, int maxDim) {
    byte[] safe = bytes == null ? new byte[0] : bytes;
    String mime = normalizeMime(declaredMime, safe);
    String ext = normalizeExt(declaredExt, mime);
    if (safe.length < MIN_COMPRESS_BYTES || isGif(safe)) return new CompressedImage(safe, mime, ext, -1, -1, false);
    BufferedImage src = decode(safe);
    if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) return new CompressedImage(safe, mime, ext, -1, -1, false);
    int[] dims = targetDims(src.getWidth(), src.getHeight(), maxDim);
    BufferedImage scaled = downscale(src, dims[0], dims[1]);
    Candidate out = encodeMode(src, scaled, normalizeMode(mode), clampQuality(quality));
    if (out == null || out.bytes() == null || out.bytes().length == 0 || out.bytes().length >= safe.length) {
      return new CompressedImage(safe, mime, ext, src.getWidth(), src.getHeight(), false);
    }
    return new CompressedImage(out.bytes(), out.mime(), out.ext(), out.width(), out.height(), true);
  }

  static int[] targetDims(int w, int h, int maxDim) {
    int major = Math.max(w, h);
    if (maxDim <= 0) return major <= MAX_JPEG_AXIS_PX ? new int[]{w, h} : scale(w, h, (double) MAX_JPEG_AXIS_PX / major);
    int minor = Math.min(w, h);
    if ((double) major / Math.max(1, minor) > TALL_ASPECT_RATIO) {
      int cap = Math.min(maxDim, TALL_MINOR_CAP_PX);
      return (minor <= cap && major <= MAX_JPEG_AXIS_PX) ? new int[]{w, h}
          : scale(w, h, Math.min(1.0, Math.min((double) cap / minor, (double) MAX_JPEG_AXIS_PX / major)));
    }
    return major <= maxDim ? new int[]{w, h} : scale(w, h, (double) maxDim / major);
  }

  private static int[] scale(int w, int h, double s) {
    return new int[]{Math.max(1, (int) Math.round(w * s)), Math.max(1, (int) Math.round(h * s))};
  }

  private static Candidate encodeMode(BufferedImage src, BufferedImage scaled, String mode, float q) {
    return switch (mode) {
      case "PNG" -> smallestPng(src, scaled);
      case "JPEG" -> encodeJpeg444(scaled, q);
      case "WEBP" -> encodeWebpOrAuto(src, scaled, q);
      default -> encodeAuto(src, scaled, q);
    };
  }

  private static Candidate smallestPng(BufferedImage src, BufferedImage scaled) {
    Candidate a = encodePngBest(scaled);
    if (src.getWidth() == scaled.getWidth() && src.getHeight() == scaled.getHeight()) return a;
    Candidate b = encodePngBest(src);
    return (a == null || (b != null && b.bytes().length <= a.bytes().length)) ? b : a;
  }

  private static Candidate encodeWebpOrAuto(BufferedImage src, BufferedImage scaled, float q) {
    Candidate webp = encodeWebp(scaled, q);
    if (webp != null) return webp;
    if (WEBP_WARNED.compareAndSet(false, true)) {
      ReportManager.logDiscrete("No ImageIO WebP writer SPI found; falling back to AUTO.", Level.DEBUG);
    }
    return encodeAuto(src, scaled, q);
  }

  private static Candidate encodeAuto(BufferedImage src, BufferedImage scaled, float q) {
    Profile p = analyze(src);
    if (p.alpha()) return smallestPng(src, scaled);
    if (!p.flat()) return encodeJpeg444(scaled, q);
    Candidate png = smallestPng(src, scaled);
    Candidate jpg = encodeJpeg444(scaled, q);
    return (png == null || (jpg != null && png.bytes().length > Math.round(jpg.bytes().length * PNG_PARITY))) ? jpg : png;
  }

  private static Profile analyze(BufferedImage img) {
    int w = img.getWidth(), h = img.getHeight();
    int sx = Math.max(1, w / GRID_SAMPLES), sy = Math.max(1, h / GRID_SAMPLES);
    boolean hasAlpha = img.getColorModel().hasAlpha();
    BitSet buckets = new BitSet(1 << 18);
    int comps = 0, runs = 0;
    for (int y = 0; y < h; y += sy) {
      int prev = -1;
      for (int x = 0; x < w; x += sx) {
        int argb = img.getRGB(x, y);
        if (hasAlpha && ((argb >>> 24) & 0xFF) < 255) return new Profile(true, false);
        int rgb = argb & 0x00FF_FFFF;
        buckets.set((((rgb >> 18) & 0x3F) << 12) | (((rgb >> 10) & 0x3F) << 6) | ((rgb >> 2) & 0x3F));
        if (prev >= 0) {
          comps++;
          if (rgb == prev) runs++;
        }
        prev = rgb;
      }
    }
    double ratio = comps == 0 ? 1.0 : (double) runs / comps;
    return new Profile(false, ratio >= FLAT_RUN_RATIO && buckets.cardinality() <= FLAT_MAX_BUCKETS);
  }

  private static BufferedImage downscale(BufferedImage src, int tw, int th) {
    if (src.getWidth() == tw && src.getHeight() == th) return src;
    int type = src.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
    BufferedImage cur = src;
    int cw = src.getWidth(), ch = src.getHeight();
    while (cw / 2 >= tw && ch / 2 >= th) {
      cw /= 2;
      ch /= 2;
      cur = resample(cur, cw, ch, type, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }
    return (cw == tw && ch == th) ? cur : resample(cur, tw, th, type, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
  }

  private static BufferedImage resample(BufferedImage src, int w, int h, int type, Object hint) {
    BufferedImage dst = new BufferedImage(w, h, type);
    Graphics2D g = dst.createGraphics();
    try {
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, hint);
      g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
      g.drawImage(src, 0, 0, w, h, null);
    } finally {
      g.dispose();
    }
    return dst;
  }

  private static BufferedImage toRgb(BufferedImage src) {
    if (src.getType() == BufferedImage.TYPE_INT_RGB) return src;
    BufferedImage rgb = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
    Graphics2D g = rgb.createGraphics();
    try {
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, src.getWidth(), src.getHeight());
      g.drawImage(src, 0, 0, null);
    } finally {
      g.dispose();
    }
    return rgb;
  }

  private static Candidate runWriter(
      Iterator<ImageWriter> writers, BufferedImage img, String mime, String ext, ImageWriteParam custom, WriterCall call) {
    if (!writers.hasNext()) return null;
    ImageWriter writer = writers.next();
    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
      writer.setOutput(ios);
      ImageWriteParam param = custom != null ? custom : writer.getDefaultWriteParam();
      writer.write(null, call.configure(writer, img, param), param);
      ios.flush();
      return new Candidate(baos.toByteArray(), mime, ext, img.getWidth(), img.getHeight());
    } catch (IOException | RuntimeException e) {
      return null;
    } finally {
      writer.dispose();
    }
  }

  private static Candidate encodeJpeg444(BufferedImage src, float quality) {
    if (src.getWidth() > MAX_JPEG_AXIS_PX || src.getHeight() > MAX_JPEG_AXIS_PX) return null;
    BufferedImage rgb = toRgb(src);
    JPEGImageWriteParam jp = new JPEGImageWriteParam(Locale.ROOT);
    jp.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
    jp.setCompressionQuality(quality);
    jp.setOptimizeHuffmanTables(true);
    jp.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
    return runWriter(ImageIO.getImageWritersByFormatName("jpeg"), rgb, "image/jpeg", ".jpg", jp,
        (w, im, p) -> new IIOImage(im, null, chroma444(w, im, p)));
  }

  private static IIOMetadata chroma444(ImageWriter writer, BufferedImage rgb, ImageWriteParam param) {
    try {
      IIOMetadata meta = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(rgb), param);
      if (meta == null || meta.isReadOnly()) return meta;
      Element tree = (Element) meta.getAsTree(JPEG_META);
      NodeList list = tree.getElementsByTagName("componentSpec");
      for (int i = 0; i < list.getLength(); i++) {
        Element c = (Element) list.item(i);
        c.setAttribute("HsamplingFactor", "1");
        c.setAttribute("VsamplingFactor", "1");
      }
      meta.setFromTree(JPEG_META, tree);
      return meta;
    } catch (IOException | RuntimeException ignored) {
      return null;
    }
  }

  private static Candidate encodePngBest(BufferedImage img) {
    return runWriter(ImageIO.getImageWritersByFormatName("png"), img, "image/png", ".png", null, (w, im, p) -> {
      if (p.canWriteCompressed()) {
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        p.setCompressionQuality(0.0f);
      }
      return new IIOImage(im, null, null);
    });
  }

  private static Candidate encodeWebp(BufferedImage img, float quality) {
    return runWriter(ImageIO.getImageWritersByMIMEType("image/webp"), img, "image/webp", ".webp", null, (w, im, p) -> {
      if (p.canWriteCompressed()) {
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        String[] types = p.getCompressionTypes();
        if (types != null && types.length > 0 && p.getCompressionType() == null) p.setCompressionType(types[0]);
        p.setCompressionQuality(quality);
      }
      return new IIOImage(im, null, null);
    });
  }

  private static BufferedImage decode(byte[] bytes) {
    try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
      return ImageIO.read(in);
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  private static String normalizeMode(String raw) {
    if (raw == null || raw.isBlank()) return "AUTO";
    return switch (raw.trim().toUpperCase(Locale.ROOT)) {
      case "JPG", "JPEG" -> "JPEG";
      case "PNG" -> "PNG";
      case "WEBP" -> "WEBP";
      default -> "AUTO";
    };
  }

  private static float clampQuality(double q) {
    return (Double.isNaN(q) || Double.isInfinite(q)) ? 0.82f : (float) Math.max(0.10, Math.min(1.00, q));
  }

  private static String normalizeMime(String declared, byte[] bytes) {
    if (isJpeg(bytes) || isWebp(bytes) || isGif(bytes) || isPng(bytes)) {
      return detectContentType(bytes);
    }
    return (declared != null && !declared.isBlank()) ? declared.trim().toLowerCase(Locale.ROOT) : detectContentType(bytes);
  }

  private static String normalizeExt(String ext, String mime) {
    if ("image/jpeg".equals(mime) || "image/webp".equals(mime) || "image/gif".equals(mime) || "image/png".equals(mime)) {
      return extForMime(mime);
    }
    if (ext != null && !ext.isBlank()) {
      String t = ext.trim();
      return t.startsWith(".") ? t : "." + t;
    }
    return extForMime(mime);
  }

  static String extForMime(String mime) {
    return switch (mime) {
      case "image/jpeg" -> ".jpg";
      case "image/webp" -> ".webp";
      case "image/gif" -> ".gif";
      default -> ".png";
    };
  }

  private static boolean isJpeg(byte[] b) {
    return b != null && b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
  }

  private static boolean isWebp(byte[] b) {
    return b != null && b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
        && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P';
  }

  private static boolean isGif(byte[] b) {
    return b != null && b.length >= 4 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8';
  }

  private static boolean isPng(byte[] b) {
    return b != null && b.length >= 8
        && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
        && b[4] == '\r' && b[5] == '\n' && b[6] == 0x1A && b[7] == '\n';
  }
}
